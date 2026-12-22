package com.lowdragmc.kilagraph.rendertype.iris;

/** What a pack's program is given as the surface it draws. No Iris types. */
public enum PackSurfaceOutput {
    /**
     * The surface: its colour, normal and material, for the pack to light (or to show as it is, unlit). Not its
     * emission colour, which is left to the host.
     */
    SURFACE,
    /**
     * The surface with its emission colour in it: its own colour gives way to the glow's the stronger that is, and the
     * pack is told to make it glow (LabPBR). One draw, and the pack's say how bright it is, or whether it glows at all.
     */
    SURFACE_AND_EMISSION,
    /**
     * The surface's emission colour alone, as the colour, and nothing where it is black: drawn over {@link #SURFACE} by
     * a host that adds the glow itself, through a program no light reaches (the glowing eyes'). Not in a pack that
     * draws that program in the place of what is under it ({@link PackSurface#replacesUnderGlow}).
     */
    EMISSION
}
