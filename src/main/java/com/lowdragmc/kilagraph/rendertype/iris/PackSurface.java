package com.lowdragmc.kilagraph.rendertype.iris;

import com.lowdragmc.kilagraph.rendertype.compiler.CompiledSurface;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.logging.LogUtils;
import net.irisshaders.iris.Iris;
import net.irisshaders.iris.pipeline.IrisRenderingPipeline;
import net.irisshaders.iris.pipeline.programs.ShaderKey;
import net.irisshaders.iris.pipeline.transform.PatchShaderType;
import net.irisshaders.iris.vertices.IrisVertexFormats;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * A {@link CompiledSurface} drawn through the shader pack's own programs: for each {@link PackProgramKey} a variant of
 * the pack's program with the graph's vertex code at the top of its {@code main()} and its surface standing in for
 * the textures the pack reads ({@link PackSurfaceInjector}), so the pack lights, shadows and post-processes it like
 * its own geometry.
 *
 * <p>Make one per compiled surface and keep it with it. {@link #program} never waits: the first call starts the
 * build and returns null until the variant is linked (draw the way you draw without a pack meanwhile); after that
 * it is cached until Iris replaces its pipeline (a pack or option change), and a variant that cannot be built stays
 * null for that pipeline, with the reason in {@link #status}. {@link #release} it when the surface is replaced (the
 * graph was edited) or goes: the variants stay until the last surface with the same content is released, or until
 * Iris replaces its pipeline.</p>
 *
 * <p>Render thread only. Links against Iris: only touch it when Iris is installed ({@code LDLib2.isIrisLoaded()}).</p>
 */
public final class PackSurface {

    private static final Logger LOGGER = LogUtils.getLogger();
    // bump when the injection changes, so no program built by an older one is reused under the same name
    private static final String VERSION = "kilagraph:pack_surface/3";
    // the vertex attributes Iris's patch renames to iris_<name>
    private static final Set<String> IRIS_RENAMED = Set.of("Position", "Color", "UV0", "UV1", "UV2", "Normal");

    private static final PackVariantCache<PackProgramKey, PackSurfaceProgram.Created> PROGRAMS =
            new PackVariantCache<>();
    // unreleased surfaces by content hash: the variants of a hash are freed when the last one is released
    private static final Map<Long, Integer> USERS = new HashMap<>();

    private final CompiledSurface surface;
    private final PackSurfaceOutput output;
    @Nullable
    private final PackSurfaceInjector injector;
    @Nullable
    private final String unsupported;
    private final long hash;
    private final boolean ownBlend;
    // by the key's index, as the answers are
    private final PackVariantSpec[] specs = new PackVariantSpec[PackProgramKey.COUNT];
    // the final answers for each key (a program, or why there is none) in the pipeline whose serial this is: a host asks
    // several times per draw, and only a build still running needs asking about again
    private final PackSurfaceProgram.Created[] answers = new PackSurfaceProgram.Created[PackProgramKey.COUNT];
    private int answersSerial;
    private boolean released;

    private PackSurface(CompiledSurface surface, PackSurfaceOutput output, @Nullable PackSurfaceInjector injector,
                        @Nullable String unsupported, long hash, boolean ownBlend) {
        this.surface = surface;
        this.output = output;
        this.injector = injector;
        this.unsupported = unsupported;
        this.hash = hash;
        this.ownBlend = ownBlend;
        if (unsupported == null) USERS.merge(hash, 1, Integer::sum);
    }

    /** Its programs draw the surface, with the pack's blend. */
    public static PackSurface of(CompiledSurface surface) {
        return of(surface, false);
    }

    /** Its programs draw the surface. See {@link #of(CompiledSurface, PackSurfaceOutput, boolean)}. */
    public static PackSurface of(CompiledSurface surface, boolean ownBlend) {
        return of(surface, PackSurfaceOutput.SURFACE, ownBlend);
    }

    /**
     * Reads the surface's {@code #moj_import}s from the resource manager.
     *
     * @param output   what the pack is given as the surface; one surface drawn both ways takes one of these each
     * @param ownBlend whether the programs outside the shadow pass draw with the blend the draw sets up, rather than
     *                 the one the pack (or Iris, for the kind of program) gives them: additive, for the glowing eyes
     *                 an unlit surface is drawn with. The shadow pass keeps the pack's.
     */
    public static PackSurface of(CompiledSurface surface, PackSurfaceOutput output, boolean ownBlend) {
        return of(surface, output, ownBlend, PackSurface::readInclude);
    }

    /** @param includes the source of a {@code #moj_import} path ({@code minecraft:fog.glsl}); throws if none */
    public static PackSurface of(CompiledSurface surface, PackSurfaceOutput output, boolean ownBlend,
                                 Function<String, String> includes) {
        RenderSystem.assertOnRenderThread();
        String unsupported = PackSurfaceInjector.unsupportedReason(surface);
        if (unsupported != null) return new PackSurface(surface, output, null, unsupported, 0, ownBlend);
        StringBuilder content = new StringBuilder(VERSION).append('\n').append(surface.contentHash()).append('\n')
                .append(output).append('\n').append(ownBlend ? "own blend" : "pack blend").append('\n');
        try {
            var injector = new PackSurfaceInjector(surface, path -> {
                String source = includes.apply(path);
                content.append(path).append('\n').append(source).append('\0');
                return source;
            });
            return new PackSurface(surface, output, injector, null, PackVariantNames.hash64(content), ownBlend);
        } catch (RuntimeException e) {
            return new PackSurface(surface, output, null, "cannot inline the graph's includes: " + e.getMessage(), 0,
                    ownBlend);
        }
    }

    /**
     * Done with this surface: when no other surface with the same content is left, its variants are freed (outside
     * any draw). Nothing can be asked of it after.
     */
    public void release() {
        RenderSystem.assertOnRenderThread();
        if (released) return;
        released = true;
        Arrays.fill(answers, null);
        if (unsupported != null) return;
        if (USERS.merge(hash, -1, Integer::sum) > 0) return;
        USERS.remove(hash);
        PROGRAMS.remove(hash, Iris.getPipelineManager().getVersionCounterForSodiumShaderReload());
        PackVariants.release(hash);
    }

    /**
     * Moves every time a variant's program is deleted because its last surface was {@linkplain #release released}. GL
     * hands a deleted program's name out again, so what a host keeps by program name is stale once this moves, as it is
     * once Iris replaces its pipelines.
     */
    public static int releases() {
        return PackVariants.releases();
    }

    /**
     * Whether the pack in use puts what its glowing eyes' program draws in the place of what is there, rather than
     * adding it: one whose buffers hold data yet to be lit. A {@link PackSurfaceOutput#EMISSION} pass would black out
     * there what it only faintly glows over, so a host draws {@link PackSurfaceOutput#SURFACE_AND_EMISSION} instead.
     * False with no pack. Render thread.
     */
    public static boolean replacesUnderGlow() {
        return PackPrograms.replaces(ShaderKey.ENTITIES_EYES);
    }

    /**
     * How a host has the pack in use make a surface glow in its emission colour, by what the pack's programs read and
     * write. What {@link PackGlow#UNTOLD} leaves to the host is a colour it adds itself, over the frame the pack has
     * lit: a program of the pack would show it lit, dark at night. That with no pack. Render thread.
     */
    public static PackGlow glow() {
        return PackPrograms.glow();
    }

    /** Forgets the programs of past pipelines. Once a frame, from {@code PackVariantFrames}. */
    static void validate() {
        PROGRAMS.validate(Iris.getPipelineManager().getVersionCounterForSodiumShaderReload());
    }

    public CompiledSurface surface() {
        return surface;
    }

    /** Why no pack can draw this surface at all, or null. */
    @Nullable
    public String unsupportedReason() {
        return unsupported;
    }

    /**
     * The program to draw this surface with under {@code key} in the current pipeline, or null while it is being
     * built or when it cannot be (see {@link #status}). Starts the build. Render thread.
     */
    @Nullable
    public PackSurfaceProgram program(PackProgramKey key) {
        PackSurfaceProgram.Created answer = answer(key);
        return answer == null ? null : answer.program();
    }

    /** {@link #program(PackProgramKey)} for the program Iris draws under {@code key}. */
    @Nullable
    public PackSurfaceProgram program(ShaderKey key) {
        return program(PackProgramKey.of(key));
    }

    /**
     * Whether there is to be no program for {@code key} in the current pipeline, so a host draws the surface another
     * way rather than wait for it. Starts the build. Render thread.
     */
    public boolean failed(PackProgramKey key) {
        if (unsupported != null) return true;
        PackSurfaceProgram.Created answer = answer(key);
        return answer != null && answer.program() == null;
    }

    /** The program, or that there is none; null while it is being built, and with no pack. */
    @Nullable
    private PackSurfaceProgram.Created answer(PackProgramKey key) {
        if (unsupported != null) return null;
        checkLive();
        var pipelines = Iris.getPipelineManager();
        if (!(pipelines.getPipelineNullable() instanceof IrisRenderingPipeline pipeline)) return null;
        int serial = PROGRAMS.table(pipeline, pipelines.getVersionCounterForSodiumShaderReload()).serial();
        if (serial != answersSerial) {
            Arrays.fill(answers, null);
            answersSerial = serial;
        }
        PackSurfaceProgram.Created answer = answers[key.index()];
        if (answer == null) {
            PackVariant variant = PackVariants.request(key, spec(key));
            if (variant.ready()) {
                answer = created(variant, key);
            } else if (variant.status() == PackVariant.Status.FAILED) {
                answer = new PackSurfaceProgram.Created(null, variant.error());
            } else {
                return null;
            }
            answers[key.index()] = answer;
        }
        return answer;
    }

    private void checkLive() {
        if (released) throw new IllegalStateException("the pack surface was released");
    }

    /**
     * {@link #program}, building the variant now if needed and waiting for the compiler. Render thread, never between
     * a shader's {@code apply()} and {@code clear()}.
     */
    @Nullable
    public PackSurfaceProgram await(PackProgramKey key) {
        if (unsupported != null) return null;
        PackVariant variant = PackVariants.get(key, spec(key));
        return variant.ready() ? created(variant, key).program() : null;
    }

    /** {@link #await(PackProgramKey)} for the program Iris draws under {@code key}. */
    @Nullable
    public PackSurfaceProgram await(ShaderKey key) {
        return await(PackProgramKey.of(key));
    }

    /** {@link #status(PackProgramKey)} for the program Iris draws under {@code key}. */
    public PackVariant status(ShaderKey key) {
        return status(PackProgramKey.of(key));
    }

    /** Where the variant for {@code key} is, and why it failed if it did. Starts the build. Render thread. */
    public PackVariant status(PackProgramKey key) {
        if (unsupported != null) {
            return new PackVariant(PackVariant.Status.FAILED, null, "", unsupported, PackVariantTimings.NONE);
        }
        PackVariant variant = PackVariants.request(key, spec(key));
        if (!variant.ready()) return variant;
        String error = created(variant, key).error();
        return error == null ? variant
                : new PackVariant(PackVariant.Status.FAILED, null, variant.name(), error, variant.timings());
    }

    private PackSurfaceProgram.Created created(PackVariant variant, PackProgramKey key) {
        var pipelines = Iris.getPipelineManager();
        var table = PROGRAMS.table(Objects.requireNonNull(pipelines.getPipelineNullable()),
                pipelines.getVersionCounterForSodiumShaderReload());
        PackSurfaceProgram.Created created = table.get(hash, key);
        if (created == null) {
            created = PackSurfaceProgram.create(Objects.requireNonNull(variant.shader()), surface, key.isShadow());
            if (created.error() != null) {
                LOGGER.warn("[KilaGraph] pack variant {} cannot draw its surface: {}", variant.name(), created.error());
            }
            table.put(hash, key, created);
        }
        return created;
    }

    private PackVariantSpec spec(PackProgramKey key) {
        checkLive();
        PackVariantSpec spec = specs[key.index()];
        if (spec == null) {
            Set<String> attributes = attributes(key.setup());
            PackSurfaceInjector injector = Objects.requireNonNull(this.injector);
            PackSurfaceOutput output = this.output;
            spec = new PackVariantSpec(hash, key.isShadow(),
                    stages -> rewrite(injector, output, key, stages, attributes), ownBlend && !key.isShadow());
            specs[key.index()] = spec;
        }
        return spec;
    }

    private static Map<PatchShaderType, String> rewrite(PackSurfaceInjector injector, PackSurfaceOutput output,
                                                        PackProgramKey key, Map<PatchShaderType, String> stages,
                                                        Set<String> attributes) {
        if (stages.get(PatchShaderType.TESS_CONTROL) != null || stages.get(PatchShaderType.TESS_EVAL) != null) {
            throw new IllegalStateException("the pack's program has tessellation stages");
        }
        String geometry = stages.get(PatchShaderType.GEOMETRY);
        String packVertex = Objects.requireNonNull(stages.get(PatchShaderType.VERTEX));
        String packFragment = Objects.requireNonNull(stages.get(PatchShaderType.FRAGMENT));
        String flash = null;
        if (key.terrainAsEntity()) {
            packVertex = PackTerrainAsEntity.vertex(packVertex);
            flash = PackTerrainAsEntity.unreadFlash(packFragment);
        }
        stages.put(PatchShaderType.VERTEX,
                injector.vertex(packVertex, attributes, geometry != null, output, key.isShadow()).source());
        if (geometry != null) stages.put(PatchShaderType.GEOMETRY, injector.geometry(geometry).source());
        var fragment = injector.fragment(packFragment, output, flash);
        if (!fragment.residualReads().isEmpty()) {
            LOGGER.debug("[KilaGraph] pack reads left on its own textures: {}", fragment.residualReads());
        }
        stages.put(PatchShaderType.FRAGMENT, fragment.source());
        return stages;
    }

    /**
     * The attributes the key's program is drawn with, as the patched source names them. Drawing the level with a pack,
     * Iris draws three vanilla formats with extended ones ({@code MixinVertexFormat}): entity id, mid texture
     * coordinate, tangent.
     */
    private static Set<String> attributes(ShaderKey key) {
        VertexFormat format = key.getVertexFormat();
        if (format == DefaultVertexFormat.NEW_ENTITY) format = IrisVertexFormats.ENTITY;
        else if (format == DefaultVertexFormat.BLOCK) format = IrisVertexFormats.TERRAIN;
        else if (format == DefaultVertexFormat.POSITION_COLOR_TEX_LIGHTMAP) format = IrisVertexFormats.GLYPH;
        Set<String> out = new LinkedHashSet<>();
        for (String name : format.getElementAttributeNames()) {
            out.add(IRIS_RENAMED.contains(name) ? "iris_" + name : name);
        }
        return out;
    }

    private static String readInclude(String path) {
        ResourceLocation location = ResourceLocation.parse(path);
        ResourceLocation file = ResourceLocation.fromNamespaceAndPath(location.getNamespace(),
                "shaders/include/" + location.getPath());
        try (BufferedReader reader = Minecraft.getInstance().getResourceManager().getResourceOrThrow(file)
                .openAsReader()) {
            return reader.lines().collect(Collectors.joining("\n"));
        } catch (IOException e) {
            throw new UncheckedIOException(file.toString(), e);
        }
    }
}
