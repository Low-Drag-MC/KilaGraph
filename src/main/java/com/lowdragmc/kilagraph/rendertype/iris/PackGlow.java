package com.lowdragmc.kilagraph.rendertype.iris;

import java.util.Set;

/**
 * How the pack in use is told of the emission colour of a surface it lights, so that it glows there as the pack's own
 * lamps do: {@link PackSurface#glow}. No Iris types, so the rule is unit-testable.
 */
public enum PackGlow {
    /** With the surface, as its material ({@link PackSurfaceOutput#SURFACE_AND_EMISSION}). */
    IN_SURFACE,
    /** Over the surface, through its glowing eyes' program ({@link PackSurfaceOutput#EMISSION}). */
    OVER_SURFACE,
    /** Not at all: to the pack it would be more of the surface's own colour. Left to the host to add, once it is lit. */
    UNTOLD;

    /**
     * @param replaces    whether the pack puts what its glowing eyes' program draws in the place of what is there
     * @param surface     the buffers its entity program writes, in order: the first is its colour's
     * @param eyes        those its glowing eyes' program writes
     * @param samplers    what its entity program samples, its options applied
     * @param nightVision whether that reads how well the player sees in the dark, of use only to what works out light:
     *                    where nothing casts a shadow (the Nether, shadows turned off) a pack lights by no shadow map
     */
    static PackGlow of(boolean replaces, int[] surface, int[] eyes, Set<String> samplers, boolean nightVision) {
        // the surface goes under what replaces it, so only its material can say that it glows
        if (replaces) return samplers.contains("specular") ? IN_SURFACE : UNTOLD;
        // it lights what it draws as it draws it, and what is added to that is light
        if (nightVision || samplers.stream().anyMatch(PackGlow::isLight)) return OVER_SURFACE;
        // else it lights the buffers later, by what they say of the surface: a program that adds to the colour in them
        // and leaves the rest as it was has only given the surface another colour
        boolean recolours = eyes.length > 0 && surface.length > eyes.length && eyes[0] == surface[0];
        return recolours ? UNTOLD : OVER_SURFACE;
    }

    /** The names Iris gives a shadow map (each of them and its colours) and vanilla's lightmap. */
    private static boolean isLight(String sampler) {
        return sampler.startsWith("shadow") || sampler.equals("watershadow") || sampler.equals("lightmap");
    }
}
