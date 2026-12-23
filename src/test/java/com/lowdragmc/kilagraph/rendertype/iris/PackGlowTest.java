package com.lowdragmc.kilagraph.rendertype.iris;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Pins how a pack is told that a surface glows, by the shapes of the programs real packs have. */
class PackGlowTest {

    private static final int[] SURFACE = {0, 1, 2, 3};
    private static final int[] COLOUR = {0};

    @Test
    void whatReplacesTheSurfaceNeedsItsMaterialRead() {
        assertEquals(PackGlow.IN_SURFACE, PackGlow.of(true, SURFACE, SURFACE, Set.of("tex", "normals", "specular")));
        // its option for reading materials off
        assertEquals(PackGlow.UNTOLD, PackGlow.of(true, SURFACE, SURFACE, Set.of("tex", "iris_overlay")));
    }

    @Test
    void addedToWhatIsLitAlreadyIsLight() {
        assertEquals(PackGlow.OVER_SURFACE,
                PackGlow.of(false, SURFACE, COLOUR, Set.of("gtexture", "shadowtex0", "shadowtex1", "shadowcolor0")));
        assertEquals(PackGlow.OVER_SURFACE, PackGlow.of(false, SURFACE, COLOUR, Set.of("gtexture", "lightmap")));
    }

    @Test
    void addedToAColourYetToBeLitIsMoreOfThatColour() {
        assertEquals(PackGlow.UNTOLD,
                PackGlow.of(false, SURFACE, COLOUR, Set.of("gtexture", "iris_overlay", "normals", "specular")));
        assertEquals(PackGlow.UNTOLD, PackGlow.of(false, SURFACE, COLOUR, Set.of("tex")));
    }

    @Test
    void aBufferOfItsOwnOrAllOfThemTell() {
        // into the light rather than the colour, which some keep in the last of an entity's buffers
        assertEquals(PackGlow.OVER_SURFACE, PackGlow.of(false, new int[] {1, 8, 15, 2}, new int[] {2}, Set.of("tex")));
        assertEquals(PackGlow.OVER_SURFACE, PackGlow.of(false, SURFACE, SURFACE, Set.of("tex")));
        assertEquals(PackGlow.OVER_SURFACE, PackGlow.of(false, COLOUR, COLOUR, Set.of("tex")));
    }

    @Test
    void aProgramThatWritesNothingIsNoReason() {
        assertEquals(PackGlow.OVER_SURFACE, PackGlow.of(false, new int[0], new int[0], Set.of()));
    }
}
