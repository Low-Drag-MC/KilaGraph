package com.lowdragmc.kilagraph.rendertype.iris;

import com.lowdragmc.kilagraph.mixin.iris.BlendModeOverrideAccessor;
import com.lowdragmc.kilagraph.mixin.iris.IrisRenderingPipelineAccessor;
import com.lowdragmc.kilagraph.rendertype.iris.PackBlends.Factors;
import com.mojang.logging.LogUtils;
import net.irisshaders.iris.gl.blending.BlendMode;
import net.irisshaders.iris.gl.blending.BlendModeOverride;
import net.irisshaders.iris.pipeline.IrisRenderingPipeline;
import net.irisshaders.iris.pipeline.programs.ShaderKey;
import net.irisshaders.iris.shaderpack.materialmap.WorldRenderingSettings;
import net.irisshaders.iris.shaderpack.properties.ProgramDirectives;
import net.minecraft.client.renderer.ShaderInstance;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.opengl.GL20;
import org.slf4j.Logger;

import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.BiPredicate;

/**
 * What the pack in use says of its own programs, which decides the ones a surface is drawn with. Read from what Iris
 * parsed of the pack and linked of it, its options applied, once per pipeline; no pack is known by its name.
 *
 * <p>Render thread. Links against Iris: only touch it when Iris is installed.</p>
 */
final class PackPrograms {

    /**
     * How a surface that is lit and blends is drawn.
     *
     * @param waits whether that is once the pack starts on what is see-through ({@link PackTranslucentsEvent}), not
     *              with the entities
     */
    record Route(PackProgramKey program, boolean waits) {}

    /** Both routes of one program, made once: asked for on every draw. */
    private record Routes(Route atOnce, Route waiting) {}

    private static final Logger LOGGER = LogUtils.getLogger();

    // the answers in the pipeline whose serial this is
    private static final Map<ShaderKey, Boolean> REPLACES = new EnumMap<>(ShaderKey.class);
    private static final Map<ShaderKey, Routes> SEE_THROUGH = new EnumMap<>(ShaderKey.class);
    @Nullable
    private static PackGlow glow;
    @Nullable
    private static Boolean overlaysGlow;
    private static int serial;

    private PackPrograms() {}

    /**
     * Whether the pack draws {@code key}'s program in the place of what is there, by the blend it gives the program or
     * Iris does, rather than adding to it. False with no pack, and for a program drawn with the draw's own blend.
     */
    static boolean replaces(ShaderKey key) {
        IrisRenderingPipeline pipeline = PackVariants.pipeline();
        if (pipeline == null) return false;
        validate(pipeline);
        return REPLACES.computeIfAbsent(key, k -> declares(pipeline, k, false,
                (directives, b) -> PackBlends.covers(directives.getDrawBuffers(), b.whole(), b.perBuffer())));
    }

    /**
     * Whether what the pack's glowing eyes' program draws goes into a layer the pack lays over the surface later, which
     * hides that as far as the layer's alpha says ({@link PackBlends#overlays}). False with no pack.
     */
    static boolean overlaysGlow() {
        IrisRenderingPipeline pipeline = PackVariants.pipeline();
        if (pipeline == null) return false;
        validate(pipeline);
        if (overlaysGlow == null) {
            int[] surface = buffers(pipeline, ShaderKey.ENTITIES_SOLID);
            overlaysGlow = declares(pipeline, ShaderKey.ENTITIES_EYES, false, (directives, b) ->
                    PackBlends.overlays(surface, directives.getDrawBuffers(), b.whole(), b.perBuffer()));
        }
        return overlaysGlow;
    }

    /** See {@link PackSurface#glow}. {@link PackGlow#UNTOLD} with no pack. */
    static PackGlow glow() {
        IrisRenderingPipeline pipeline = PackVariants.pipeline();
        if (pipeline == null) return PackGlow.UNTOLD;
        validate(pipeline);
        if (glow == null) {
            ShaderInstance entity = pipeline.getShaderMap().getShader(ShaderKey.ENTITIES_SOLID);
            glow = PackGlow.of(replaces(ShaderKey.ENTITIES_EYES), buffers(pipeline, ShaderKey.ENTITIES_SOLID),
                    buffers(pipeline, ShaderKey.ENTITIES_EYES),
                    entity == null ? Set.of() : ActiveUniforms.samplers(entity.getId()).keySet(),
                    entity != null && GL20.glGetUniformLocation(entity.getId(), "nightVision") >= 0);
        }
        return glow;
    }

    private static int[] buffers(IrisRenderingPipeline pipeline, ShaderKey key) {
        return ((IrisRenderingPipelineAccessor) pipeline).kilagraph$resolver().resolve(key.getProgram())
                .map(source -> source.getDirectives().getDrawBuffers())
                .orElse(new int[0]);
    }

    /**
     * How what is lit and blends is drawn where Iris would draw it with {@code key}'s program. With that program if the
     * pack blends it. Many packs do not: what is opaque they light later, from buffers that hold one surface a pixel,
     * and an entity drawn into those covers what is behind it whatever its alpha. What they draw see-through is their
     * water, after that, and a surface drawn as it is shows what is behind it. Not in every pack: where entities do
     * blend, the water's program would add its waves and reflections to a plain see-through surface for nothing. The
     * same of the hands, where a pack has a program for a see-through block held in one.
     *
     * @param water the pack's program for what is see-through there
     */
    static Route seeThrough(IrisRenderingPipeline pipeline, ShaderKey key, PackProgramKey water) {
        validate(pipeline);
        Routes routes = SEE_THROUGH.get(key);
        if (routes == null) {
            // what Iris draws with where the pack has no program at all blends as the draw does
            boolean blends = declares(pipeline, key, true,
                    (directives, b) -> PackBlends.showsThrough(directives.getDrawBuffers(), b.whole(), b.perBuffer()));
            // its own: what Iris falls back to is the program of what is opaque there
            boolean has = ((IrisRenderingPipelineAccessor) pipeline).kilagraph$resolver().has(water.source());
            PackProgramKey program = blends || !has ? PackProgramKey.of(key) : water;
            routes = new Routes(new Route(program, false), new Route(program, true));
            SEE_THROUGH.put(key, routes);
        }
        // a pack can have Iris hold back its see-through entities until then, not the hands
        boolean waits = routes.waiting().program() == water
                || water.terrainAsEntity() && WorldRenderingSettings.INSTANCE.shouldSeparateEntityDraws();
        return waits ? routes.waiting() : routes.atOnce();
    }

    private static void validate(IrisRenderingPipeline pipeline) {
        int now = PackVariants.serial(pipeline);
        if (now == serial) return;
        REPLACES.clear();
        SEE_THROUGH.clear();
        glow = null;
        overlaysGlow = null;
        serial = now;
    }

    private record Blends(@Nullable Factors whole, Map<Integer, Factors> perBuffer) {}

    /** Asks {@code question} of the program Iris draws {@code key} with; {@code none} where the pack has none for it. */
    private static boolean declares(IrisRenderingPipeline pipeline, ShaderKey key, boolean none,
                                    BiPredicate<ProgramDirectives, Blends> question) {
        return ((IrisRenderingPipelineAccessor) pipeline).kilagraph$resolver().resolve(key.getProgram())
                .map(source -> question.test(source.getDirectives(), blends(source.getDirectives(), key)))
                .orElse(none);
    }

    private static Blends blends(ProgramDirectives directives, ShaderKey key) {
        Map<Integer, Factors> perBuffer = new HashMap<>();
        for (var buffer : directives.getBufferBlendOverrides()) {
            perBuffer.put(buffer.index(), factors(buffer.blendMode()));
        }
        BlendModeOverride whole = directives.getBlendModeOverride().orElse(key.getProgram().getBlendModeOverride());
        if (whole == null) return new Blends(null, perBuffer);
        if (!(whole instanceof BlendModeOverrideAccessor access)) {
            LOGGER.warn("[KilaGraph] cannot read the blend of {} (unsupported Iris version?): left to the draw", key);
            return new Blends(null, perBuffer);
        }
        return new Blends(factors(access.kilagraph$blendMode()), perBuffer);
    }

    private static Factors factors(@Nullable BlendMode mode) {
        return mode == null ? Factors.OFF : new Factors(mode.srcRgb(), mode.dstRgb());
    }
}
