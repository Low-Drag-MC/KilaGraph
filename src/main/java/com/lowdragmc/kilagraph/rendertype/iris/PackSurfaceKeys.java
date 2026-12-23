package com.lowdragmc.kilagraph.rendertype.iris;

import net.irisshaders.iris.Iris;
import net.irisshaders.iris.pathways.HandRenderer;
import net.irisshaders.iris.pipeline.IrisRenderingPipeline;
import net.irisshaders.iris.pipeline.WorldRenderingPhase;
import net.irisshaders.iris.pipeline.programs.ShaderKey;
import net.irisshaders.iris.shadows.ShadowRenderer;
import net.irisshaders.iris.vertices.ImmediateState;
import org.jetbrains.annotations.Nullable;

/**
 * Which of a pack's programs a surface is drawn with, and when. Picked as Iris picks one for vanilla's entity shaders
 * ({@code MixinGameRenderer}), by the pass being drawn, then by how the surface is lit and blended; but in a pack that
 * draws its entities solid whatever their alpha, what blends takes the program of its water (in the hands, of a
 * see-through block held in one), and waits for the pack to come to that ({@link #waiting}).
 *
 * <p>An opaque surface and a cut-out one take the same program: the surface discards below its own cutoff, so the
 * pack's cut has nothing left to do.</p>
 *
 * <p>Render thread. Links against Iris: only touch it when Iris is installed.</p>
 */
public final class PackSurfaceKeys {

    /** What a surface wants of the pack. */
    public enum Kind {
        /** Lit, and covering what is behind it. */
        LIT,
        /** Lit, and blended over what is behind it. */
        LIT_TRANSLUCENT,
        /** Shown in its own colour: the program of vanilla's glowing eyes, which no light reaches. */
        UNLIT
    }

    /** Where the pack is drawing, as far as its entity programs differ. */
    enum Pass {
        LEVEL, BLOCK_ENTITIES, HAND_SOLID, HAND_TRANSLUCENT, SHADOW, SHADOW_BLOCK_ENTITIES
    }

    private PackSurfaceKeys() {}

    /** The program to draw a surface of {@code kind} with now, or null where the pack draws nothing with its own. */
    @Nullable
    public static PackProgramKey current(Kind kind) {
        Pass pass = pass();
        if (pass == null) return null;
        ShaderKey key = key(pass, kind);
        PackPrograms.Route route = route(pass, kind);
        // before the pack lights what is opaque, its water's program would write what the pack has yet to start on
        return route == null || beforeTranslucents() ? PackProgramKey.of(key) : route.program();
    }

    /**
     * The program a surface of {@code kind} asked for now is to be drawn with later in the frame, at
     * {@link PackTranslucentsEvent}: drawn now, with {@link #current}'s, the pack would have it cover what is behind
     * it, or draws its own entities of that kind then. Null for one to draw now.
     */
    @Nullable
    public static PackProgramKey waiting(Kind kind) {
        if (kind != Kind.LIT_TRANSLUCENT || !PackTranslucentsEvent.comes()) return null;
        Pass pass = pass();
        PackPrograms.Route route = pass == null ? null : route(pass, kind);
        return route != null && route.waits() && beforeTranslucents() ? route.program() : null;
    }

    /** The program a surface of {@code kind} is drawn with in the level, for building it before it is drawn. */
    public static PackProgramKey level(Kind kind) {
        PackPrograms.Route route = route(Pass.LEVEL, kind);
        return route == null ? PackProgramKey.of(key(Pass.LEVEL, kind)) : route.program();
    }

    /** Whether that is later in the frame than it is asked for ({@link #waiting}). */
    public static boolean waitsInLevel(Kind kind) {
        PackPrograms.Route route = route(Pass.LEVEL, kind);
        return route != null && route.waits() && PackTranslucentsEvent.comes();
    }

    /** The program a surface is drawn into the shadow map with, for building it before it is drawn. */
    public static PackProgramKey shadow() {
        return PackProgramKey.of(key(Pass.SHADOW, Kind.LIT));
    }

    /** What the pack says of drawing {@code kind} in {@code pass}; null where it has no say, and with no pack. */
    @Nullable
    private static PackPrograms.Route route(Pass pass, Kind kind) {
        if (kind != Kind.LIT_TRANSLUCENT) return null;
        PackProgramKey water = switch (pass) {
            case LEVEL, BLOCK_ENTITIES -> PackProgramKey.WATER_AS_ENTITY;
            case HAND_SOLID -> PackProgramKey.of(key(Pass.HAND_TRANSLUCENT, kind));
            case HAND_TRANSLUCENT, SHADOW, SHADOW_BLOCK_ENTITIES -> null;
        };
        IrisRenderingPipeline pipeline = water == null ? null : PackVariants.pipeline();
        return pipeline == null ? null : PackPrograms.seeThrough(pipeline, key(pass, kind), water);
    }

    private static boolean beforeTranslucents() {
        return Iris.getPipelineManager().getPipelineNullable() instanceof IrisRenderingPipeline pipeline
                && pipeline.isBeforeTranslucent;
    }

    static ShaderKey key(Pass pass, Kind kind) {
        return switch (pass) {
            case SHADOW -> ShaderKey.SHADOW_ENTITIES_CUTOUT;
            case SHADOW_BLOCK_ENTITIES -> ShaderKey.SHADOW_BLOCK;
            // unlit is the eyes' program in every pass but the shadow's, block entities and hands included (whose own
            // programs would light it): no alpha cut but zero, so a soft edge keeps its fade
            case LEVEL -> switch (kind) {
                case LIT -> ShaderKey.ENTITIES_SOLID;
                case LIT_TRANSLUCENT -> ShaderKey.ENTITIES_TRANSLUCENT;
                case UNLIT -> ShaderKey.ENTITIES_EYES;
            };
            case BLOCK_ENTITIES -> switch (kind) {
                case LIT -> ShaderKey.BLOCK_ENTITY_DIFFUSE;
                case LIT_TRANSLUCENT -> ShaderKey.BE_TRANSLUCENT;
                case UNLIT -> ShaderKey.ENTITIES_EYES;
            };
            case HAND_SOLID -> kind == Kind.UNLIT ? ShaderKey.ENTITIES_EYES : ShaderKey.HAND_CUTOUT_DIFFUSE;
            case HAND_TRANSLUCENT -> kind == Kind.UNLIT ? ShaderKey.ENTITIES_EYES : ShaderKey.HAND_WATER_DIFFUSE;
        };
    }

    @Nullable
    private static Pass pass() {
        if (ImmediateState.bypass) return null;
        if (!(Iris.getPipelineManager().getPipelineNullable() instanceof IrisRenderingPipeline pipeline)) return null;
        boolean blockEntities = pipeline.getPhase() == WorldRenderingPhase.BLOCK_ENTITIES;
        if (ShadowRenderer.ACTIVE) return blockEntities ? Pass.SHADOW_BLOCK_ENTITIES : Pass.SHADOW;
        // only while the level is drawn into its main target: a target of a mod's own gets the mod's programs
        if (!pipeline.shouldOverrideShaders()) return null;
        if (HandRenderer.INSTANCE.isActive()) {
            return HandRenderer.INSTANCE.isRenderingSolid() ? Pass.HAND_SOLID : Pass.HAND_TRANSLUCENT;
        }
        return blockEntities ? Pass.BLOCK_ENTITIES : Pass.LEVEL;
    }
}
