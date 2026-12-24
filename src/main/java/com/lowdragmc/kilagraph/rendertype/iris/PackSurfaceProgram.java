package com.lowdragmc.kilagraph.rendertype.iris;

import com.lowdragmc.kilagraph.rendertype.compiler.CompiledSurface;
import com.lowdragmc.kilagraph.rendertype.compiler.CurveGlsl;
import com.lowdragmc.kilagraph.rendertype.compiler.GlslType;
import com.lowdragmc.kilagraph.rendertype.compiler.GradientGlsl;
import com.lowdragmc.kilagraph.rendertype.compiler.MaterialUniformLayout;
import com.lowdragmc.kilagraph.rendertype.compiler.WorldValue;
import com.lowdragmc.kilagraph.rendertype.runtime.KGBuiltinUniforms;
import com.lowdragmc.kilagraph.rendertype.runtime.KGSamplerBinder;
import com.lowdragmc.kilagraph.rendertype.runtime.KGWorldValues;
import com.lowdragmc.kilagraph.rendertype.runtime.SurfaceValues;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import net.irisshaders.iris.gl.IrisRenderSystem;
import net.irisshaders.iris.shadows.ShadowRenderer;
import net.irisshaders.iris.uniforms.CapturedRenderingState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ShaderInstance;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL31;
import org.lwjgl.system.MemoryStack;

import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * A pack variant drawing a {@link CompiledSurface}, with what the variant needs beyond Iris's own setup: the
 * material's uniforms, its textures and the built-ins Iris has no uniform for.
 *
 * <p>Draw: {@link #bind} with the material's values before the shader's {@code apply()} (it makes the variant the
 * current program and binds the textures), then the shader's {@code clear()} (or {@link #unbind}) after the draw.
 * Uniforms are program state, so two materials sharing the graph each bind their own values before their own draw.
 * The values are the whole of it: the graph's defaults come from them ({@code KGMaterialValues} bakes them). Several
 * draws after one bind, each with its own {@code apply()} and {@code clear()} (Iris's batched rendering), keep the
 * textures' sampler objects: {@link #applied} puts them back.</p>
 *
 * <p>What a host's own code in the surface reads ({@code ShaderGraphCompiler.hostPrelude}) is the host's to set, after
 * {@link #bind}: its uniforms by {@link #uniformLocation}, its buffer textures by {@link #bindBufferTexture}. It keeps
 * the locations it looked up in {@link #hostState}.</p>
 *
 * <p>Texture units: the overlay and lightmap ({@code Sampler1} / {@code Sampler2}) read the units Iris binds them to
 * (1 and 2). The material's own textures take the top units, from {@code min(GL_MAX_TEXTURE_IMAGE_UNITS, 128) - 1}
 * down (Iris gives its own samplers 0..2 and then a dense run from 3 up; with Iris installed {@code GlStateManager}
 * tracks 128 units). A graph whose textures do not fit above the pack's gets no program.</p>
 */
public final class PackSurfaceProgram {

    // Iris: 0 = albedo, 1 = overlay, 2 = lightmap; its dynamic samplers count up from 3
    private static final int RESERVED_UNITS = 3;
    private static final int GLSTATE_TRACKED_UNITS = 128;
    // samplers Iris binds to the reserved units, so they take none of the run from 3
    private static final Set<String> RESERVED_SAMPLERS = Set.of("tex", "texture", "gtexture", "lightmap",
            "iris_overlay");

    private record Field(int location, GlslType type, String name) {}

    private record Member(int location, String field, int offset) {}

    private record Texture(String sampler, int unit) {}

    private record Bound(int location, String name, @Nullable WorldValue world) {}

    // the program bind() last gave a material's textures, for applied(); render thread
    @Nullable
    private static PackSurfaceProgram bound;
    private static final Matrix4f INVERSE = new Matrix4f();

    private final ShaderInstance shader;
    private final int program;
    private final boolean shadow;
    private final List<Field> fields = new ArrayList<>();
    private final List<Member> members = new ArrayList<>();
    private final List<Texture> textures = new ArrayList<>();
    private final List<Bound> builtins = new ArrayList<>();
    // the sampler object bind() put on each of the textures' units
    private int[] samplerObjects = new int[0];
    // the host's samplers (its own code's): it binds what they read
    private final Map<String, Integer> hostUnits = new LinkedHashMap<>();
    @Nullable
    private Object hostState;

    private PackSurfaceProgram(ShaderInstance shader, boolean shadow) {
        this.shader = shader;
        this.program = shader.getId();
        this.shadow = shadow;
    }

    /** A program, or why the surface cannot be drawn with the variant. */
    record Created(@Nullable PackSurfaceProgram program, @Nullable String error) {}

    /** Looks the variant's uniforms up and gives the material's samplers their units. */
    static Created create(ShaderInstance shader, CompiledSurface surface, boolean shadow) {
        RenderSystem.assertOnRenderThread();
        var out = new PackSurfaceProgram(shader, shadow);
        int program = out.program;
        for (MaterialUniformLayout.Field field : surface.layout().fields()) {
            switch (field.type()) {
                case SAMPLER2D -> { }
                case GRADIENT -> {
                    out.member(field.name(), ".header", 0);
                    for (int i = 0; i < GradientGlsl.MAX_KEYS; i++) {
                        out.member(field.name(), ".colors[" + i + "]", 4 + i * 4);
                        out.member(field.name(), ".alphas[" + i + "]", 4 + GradientGlsl.MAX_KEYS * 4 + i * 4);
                    }
                }
                case CURVE -> {
                    out.member(field.name(), ".header", 0);
                    for (int i = 0; i < CurveGlsl.MAX_SEGMENTS * 2; i++) {
                        out.member(field.name(), ".segments[" + i + "]", 4 + i * 4);
                    }
                }
                default -> {
                    int location = GlStateManager._glGetUniformLocation(program, field.name());
                    if (location != -1) out.fields.add(new Field(location, field.type(), field.name()));
                }
            }
        }
        Set<String> builtinNames = new LinkedHashSet<>(surface.vertexBuiltins().keySet());
        builtinNames.addAll(surface.fragmentBuiltins().keySet());
        for (String name : builtinNames) {
            PackSurfaceBuiltins.Builtin builtin = PackSurfaceBuiltins.get(name);
            if (builtin == null || builtin.source() != PackSurfaceBuiltins.Source.BOUND) continue;
            int location = GlStateManager._glGetUniformLocation(program, builtin.glsl());
            if (location != -1) out.builtins.add(new Bound(location, name, WorldValue.byUniform(name)));
        }

        List<String> own = new ArrayList<>();
        List<String> top = new ArrayList<>();
        for (String sampler : surface.layout().samplers()) {
            if (GlStateManager._glGetUniformLocation(program, sampler) == -1) continue;
            own.add(sampler);
            switch (sampler) {
                case "Sampler1" -> out.textures.add(new Texture(sampler, 1));
                case "Sampler2" -> out.textures.add(new Texture(sampler, 2));
                default -> top.add(sampler);
            }
        }
        List<String> host = new ArrayList<>();
        for (String sampler : surface.hostSamplers()) {
            if (GlStateManager._glGetUniformLocation(program, sampler) != -1) host.add(sampler);
        }
        int maxUnits = Math.min(GlStateManager._getInteger(GL20.GL_MAX_TEXTURE_IMAGE_UNITS), GLSTATE_TRACKED_UNITS);
        int packUnits = 0;
        for (Map.Entry<String, Integer> active : ActiveUniforms.samplers(program).entrySet()) {
            String name = active.getKey();
            if (!own.contains(name) && !host.contains(name) && !RESERVED_SAMPLERS.contains(name)) {
                packUnits += active.getValue();
            }
        }
        int needed = top.size() + host.size();
        if (RESERVED_UNITS + packUnits + needed > maxUnits) {
            return new Created(null, "not enough texture units: the pack's program takes "
                    + (RESERVED_UNITS + packUnits) + ", the material needs " + needed + " more, the driver has "
                    + maxUnits);
        }
        int unit = maxUnits - 1;
        for (String sampler : top) out.textures.add(new Texture(sampler, unit--));
        for (String sampler : host) out.hostUnits.put(sampler, unit--);
        out.samplerObjects = new int[out.textures.size()];

        // Sampler uniforms are program state: set once. Iris never sets ours (it queues only its own).
        int previous = GlStateManager._getInteger(GL20.GL_CURRENT_PROGRAM);
        GlStateManager._glUseProgram(program);
        for (Texture texture : out.textures) {
            GlStateManager._glUniform1i(GlStateManager._glGetUniformLocation(program, texture.sampler()), texture.unit());
        }
        out.hostUnits.forEach((sampler, on) ->
                GlStateManager._glUniform1i(GlStateManager._glGetUniformLocation(program, sampler), on));
        GlStateManager._glUseProgram(previous);
        return new Created(out, null);
    }

    private void member(String field, String suffix, int offset) {
        int location = GlStateManager._glGetUniformLocation(program, field + suffix);
        if (location != -1) members.add(new Member(location, field, offset));
    }

    /** The variant to draw with. Owned by Iris: never close it. */
    public ShaderInstance shader() {
        return shader;
    }

    /**
     * Makes the variant the current program and gives it {@code values}' uniforms and textures and the current
     * pass's built-ins. Render thread, before the shader's {@code apply()}.
     */
    public void bind(SurfaceValues values) {
        RenderSystem.assertOnRenderThread();
        GlStateManager._glUseProgram(program);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            // the values carry the graph's defaults, so nothing falls back here: a program is shared by every surface
            // with the same content, which need not have the same defaults
            for (Field field : fields) upload(field.location(), field.type(), values.value(field.name()), stack);
            String field = null;
            float[] v = null;
            for (Member member : members) {
                // a gradient's or curve's members follow one another: its value is asked for once
                if (!member.field().equals(field)) {
                    field = member.field();
                    v = values.value(field);
                }
                GL20.glUniform4f(member.location(), at(v, member.offset()), at(v, member.offset() + 1),
                        at(v, member.offset() + 2), at(v, member.offset() + 3));
            }
            for (Bound builtin : builtins) uploadBuiltin(builtin, stack);
        }
        bound = textures.isEmpty() ? null : this;
        for (int i = 0; i < textures.size(); i++) {
            Texture texture = textures.get(i);
            if (texture.unit() <= 2) continue; // Iris binds the overlay and lightmap in apply()
            // Iris's own binds: they keep GlStateManager's per-unit record right with and without DSA, and Iris's
            // clear() takes the sampler object off again
            IrisRenderSystem.bindTextureToUnit(GL11.GL_TEXTURE_2D, texture.unit(), values.texture(texture.sampler()));
            samplerObjects[i] = KGSamplerBinder.samplerObject(values.sampling(texture.sampler()));
            IrisRenderSystem.bindSamplerToUnit(texture.unit(), samplerObjects[i]);
        }
    }

    /** Where the variant has the uniform {@code name}, or -1. For what the host's own code declares; look it up once. */
    public int uniformLocation(String name) {
        return GlStateManager._glGetUniformLocation(program, name);
    }

    /**
     * What a host keeps with this program ({@link #uniformLocation}s it looked up), made by {@code make} the first time.
     * One host draws a surface, so there is one of them.
     */
    @SuppressWarnings("unchecked")
    public <T> T hostState(Function<PackSurfaceProgram, T> make) {
        if (hostState == null) hostState = make.apply(this);
        return (T) hostState;
    }

    /**
     * Puts the buffer texture {@code id} where the host's own {@code samplerBuffer} {@code sampler}
     * ({@code ShaderGraphCompiler.hostSamplers}) reads it; nothing when the variant does not read it. Another target
     * than the 2D textures Minecraft and Iris track, so it stays there and disturbs none of theirs.
     */
    public void bindBufferTexture(String sampler, int id) {
        Integer unit = hostUnits.get(sampler);
        if (unit == null) return;
        int active = GlStateManager._getActiveTexture();
        GlStateManager._activeTexture(GL13.GL_TEXTURE0 + unit);
        GL11.glBindTexture(GL31.GL_TEXTURE_BUFFER, id);
        GlStateManager._activeTexture(active);
    }

    /**
     * After a shader's {@code apply()}: if it is the variant {@link #bind} last bound, puts the material's sampler
     * objects back on their units. Iris's {@code clear()} after an earlier draw of the same set-up takes them off (its
     * batched rendering sets a render type up once for several draws); its record of each unit makes this free when
     * they are still on.
     */
    public static void applied(ShaderInstance shader) {
        PackSurfaceProgram program = bound;
        if (program == null || program.shader != shader) return;
        for (int i = 0; i < program.textures.size(); i++) {
            int unit = program.textures.get(i).unit();
            if (unit > 2) IrisRenderSystem.bindSamplerToUnit(unit, program.samplerObjects[i]);
        }
    }

    /** The programs of past pipelines went: {@link #applied} has none to look for. */
    static void forgetBound() {
        bound = null;
    }

    /**
     * Takes the sampler objects {@link #bind} put on the material's units off, for a host that draws without the
     * shader's {@code clear()} after. Render thread, after the draw.
     */
    public void unbind() {
        if (bound == this) bound = null;
        for (Texture texture : textures) {
            if (texture.unit() > 2) IrisRenderSystem.bindSamplerToUnit(texture.unit(), 0);
        }
    }

    private static void upload(int location, GlslType type, float @Nullable [] v, MemoryStack stack) {
        switch (type) {
            case FLOAT -> GL20.glUniform1f(location, at(v, 0));
            case INT, BOOL -> GL20.glUniform1i(location, (int) at(v, 0));
            case VEC2 -> GL20.glUniform2f(location, at(v, 0), at(v, 1));
            case VEC3 -> GL20.glUniform3f(location, at(v, 0), at(v, 1), at(v, 2));
            case VEC4 -> GL20.glUniform4f(location, at(v, 0), at(v, 1), at(v, 2), at(v, 3));
            case MAT4 -> {
                FloatBuffer buffer = stack.mallocFloat(16);
                for (int i = 0; i < 16; i++) buffer.put(i, at(v, i));
                GL20.glUniformMatrix4fv(location, false, buffer);
            }
            default -> { }
        }
    }

    private void uploadBuiltin(Bound builtin, MemoryStack stack) {
        int location = builtin.location();
        if (builtin.world() != null) {
            upload(location, builtin.world().type(), KGWorldValues.get(builtin.world()), stack);
            return;
        }
        switch (builtin.name()) {
            case "GameTime" -> GL20.glUniform1f(location, RenderSystem.getShaderGameTime());
            case "ScreenSize" -> {
                var window = Minecraft.getInstance().getWindow();
                GL20.glUniform2f(location, window.getWidth(), window.getHeight());
            }
            case "Light0_Direction" -> uniform(location, RenderSystem.shaderLightDirections[0]);
            case "Light1_Direction" -> uniform(location, RenderSystem.shaderLightDirections[1]);
            case "kg_Time" -> GL20.glUniform1f(location, KGBuiltinUniforms.timeSeconds());
            case "kg_ViewMat" -> matrix(location, viewMatrix(), stack);
            case "kg_IViewMat" -> matrix(location, viewMatrix().invert(INVERSE), stack);
            case "kg_CameraBlockPos" -> {
                var p = Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();
                GL20.glUniform3f(location, (float) Math.floor(p.x), (float) Math.floor(p.y), (float) Math.floor(p.z));
            }
            case "kg_CameraBlockPosInt" -> {
                var p = Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();
                GL20.glUniform3i(location, (int) Math.floor(p.x), (int) Math.floor(p.y), (int) Math.floor(p.z));
            }
            case "kg_CameraOffset" -> {
                var p = Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();
                GL20.glUniform3f(location, (float) (Math.floor(p.x) - p.x), (float) (Math.floor(p.y) - p.y),
                        (float) (Math.floor(p.z) - p.z));
            }
            default -> { }
        }
    }

    /**
     * The view of the pass this variant draws in: the shadow pass's, or the level's as Iris captured it. The hands' too:
     * Iris draws them with the camera's rotation in no matrix, so what stands in the world is behind the level's view,
     * which the same bobbing is in.
     */
    private Matrix4fc viewMatrix() {
        return shadow ? ShadowRenderer.MODELVIEW : CapturedRenderingState.INSTANCE.getGbufferModelView();
    }

    private static void uniform(int location, @Nullable Vector3f v) {
        if (v != null) GL20.glUniform3f(location, v.x, v.y, v.z);
    }

    private static void matrix(int location, Matrix4fc m, MemoryStack stack) {
        GL20.glUniformMatrix4fv(location, false, m.get(stack.mallocFloat(16)));
    }

    private static float at(float @Nullable [] v, int i) {
        return v != null && i < v.length ? v[i] : 0f;
    }

    /** The texture units the material's samplers read, by sampler name, for diagnostics. */
    public Map<String, Integer> textureUnits() {
        Map<String, Integer> out = new LinkedHashMap<>();
        for (Texture texture : textures) out.put(texture.sampler(), texture.unit());
        return out;
    }
}
