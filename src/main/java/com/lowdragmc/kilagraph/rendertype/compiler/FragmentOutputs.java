package com.lowdragmc.kilagraph.rendertype.compiler;

import org.jetbrains.annotations.Nullable;

/**
 * Accumulates the fragment stage's semantic outputs as the fragment blocks compile. The compiler
 * assembles the final {@code fragColor} / discard logic from these.
 *
 * <p>The surface fields after {@link #alphaDiscardCutoff} are read only by a {@linkplain
 * com.lowdragmc.kilagraph.rendertype.RenderTypeGraph.Settings.ShadingModel#LIT lit} graph: by the lighting
 * added after it without a shader pack, and by a pack's programs, which take them in the LabPBR encoding.
 * Null = the block is absent, and the surface takes the default written beside each.</p>
 */
public final class FragmentOutputs {
    /** Base color rgb (vec3). Null means "untouched" (defaults to white). */
    @Nullable public ShaderExpr baseColor;
    /** Alpha (float). Null means "untouched" (defaults to 1.0). */
    @Nullable public ShaderExpr alpha;
    /** Emission rgb (vec3), added on top of base color. Null means none. */
    @Nullable public ShaderExpr emission;
    /** Alpha discard cutoff (float). When set, {@code if (alpha < cutoff) discard;} is emitted. */
    @Nullable public ShaderExpr alphaDiscardCutoff;

    /** Surface normal (vec3) in {@link #normalSpace}. Null = the mesh's own, (0, 0, 1) in tangent space. */
    @Nullable public ShaderExpr normal;
    /** The space {@link #normal} is written in: {@code tangent}, {@code object} or {@code world}. */
    public String normalSpace = NORMAL_TANGENT;
    /** Perceptual smoothness 0..1 (float). Null = 0. */
    @Nullable public ShaderExpr smoothness;
    /** Metallic 0..1 (float). Null = 0, a non-metal. */
    @Nullable public ShaderExpr metallic;
    /** Ambient occlusion 0..1 (float). Null = 1, none. */
    @Nullable public ShaderExpr ao;
    /** Parallax height 0..1 (float). Null = 1, the surface itself. */
    @Nullable public ShaderExpr height;
    /** Porosity 0..1 (float). Null = 0. */
    @Nullable public ShaderExpr porosity;
    /** Subsurface scattering 0..1 (float). Null = 0. Shares porosity's channel and wins over it. */
    @Nullable public ShaderExpr sss;
    /**
     * Glow strength 0..1 (float), the colour being the base colour's. Null = taken from {@link #emission}: its
     * brightest channel.
     */
    @Nullable public ShaderExpr emissiveness;

    public static final String NORMAL_TANGENT = "tangent";
    public static final String NORMAL_OBJECT = "object";
    public static final String NORMAL_WORLD = "world";
}
