package com.lowdragmc.kilagraph.rendertype.iris;

/** What a pack's program is given as the surface it draws. No Iris types. */
public enum PackSurfaceOutput {
    /** The surface: its colour, normal and material, for the pack to light (or to show as it is, unlit). */
    SURFACE,
    /**
     * The surface's emission colour alone, as the colour, and nothing where it is black: drawn over {@link #SURFACE} by
     * a host that adds the glow itself, through a program no light reaches (the glowing eyes'). For a glow in a colour
     * of its own, which a pack's own emission cannot have.
     */
    EMISSION
}
