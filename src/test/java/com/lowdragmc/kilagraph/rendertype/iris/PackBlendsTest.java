package com.lowdragmc.kilagraph.rendertype.iris;

import com.lowdragmc.kilagraph.rendertype.iris.PackBlends.Factors;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Pins what of a pack's blend declarations lets an entity show what is behind it: the shapes real packs declare. */
class PackBlendsTest {

    private static final Factors OVER = new Factors(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
    private static final Factors PREMULTIPLIED = new Factors(GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA);
    private static final Factors ADDED = new Factors(GL11.GL_SRC_ALPHA, GL11.GL_ONE);
    private static final Factors MULTIPLIED = new Factors(GL11.GL_DST_COLOR, GL11.GL_ZERO);

    @Test
    void nothingDeclaredIsTheDrawsOwn() {
        assertTrue(PackBlends.showsThrough(new int[] {0, 3, 6}, null, Map.of()));
    }

    @Test
    void offForAllShowsNothing() {
        assertFalse(PackBlends.showsThrough(new int[] {0, 1, 2, 4}, Factors.OFF, Map.of()));
        assertFalse(PackBlends.showsThrough(new int[] {0, 1}, new Factors(GL11.GL_ONE, GL11.GL_ZERO), Map.of()));
    }

    @Test
    void oneBufferBlendedOverOffShows() {
        assertTrue(PackBlends.showsThrough(new int[] {6, 7, 3}, Factors.OFF, Map.of(6, OVER)));
        assertTrue(PackBlends.showsThrough(new int[] {3, 13}, Factors.OFF, Map.of(13, PREMULTIPLIED)));
        assertTrue(PackBlends.showsThrough(new int[] {0}, Factors.OFF, Map.of(0, ADDED)));
        assertTrue(PackBlends.showsThrough(new int[] {0}, Factors.OFF, Map.of(0, MULTIPLIED)));
    }

    @Test
    void aBufferItDoesNotWriteHasNoSay() {
        assertFalse(PackBlends.showsThrough(new int[] {1, 8, 15}, Factors.OFF, Map.of(2, OVER)));
    }

    @Test
    void everyBufferOffOneByOneShowsNothing() {
        assertFalse(PackBlends.showsThrough(new int[] {1, 2}, null, Map.of(1, Factors.OFF, 2, Factors.OFF)));
        assertTrue(PackBlends.showsThrough(new int[] {1, 2, 3}, null, Map.of(1, Factors.OFF, 2, Factors.OFF)));
    }

    @Test
    void aBuffersOwnBlendGoesOverThePrograms() {
        assertEquals(OVER, PackBlends.of(6, Factors.OFF, Map.of(6, OVER)));
        assertEquals(Factors.OFF, PackBlends.of(7, Factors.OFF, Map.of(6, OVER)));
    }

    /** The colour is in the first buffer written; what the others do with theirs is no answer. */
    @Test
    void aGlowCoversByTheBlendOfItsFirstBuffer() {
        assertTrue(PackBlends.covers(new int[] {3, 0}, ADDED, Map.of(3, OVER)));
        assertFalse(PackBlends.covers(new int[] {0, 3}, ADDED, Map.of(3, OVER)));
        assertTrue(PackBlends.covers(new int[] {0}, Factors.OFF, Map.of()));
        assertFalse(PackBlends.covers(new int[] {0}, Factors.OFF, Map.of(0, ADDED)));
        assertFalse(PackBlends.covers(new int[] {0}, null, Map.of()), "left to the draw");
        assertTrue(PackBlends.covers(new int[0], OVER, Map.of()));
    }

    @Test
    void aGlowAddedAsItIsToABufferOfItsOwnIsALayer() {
        Factors asItIs = new Factors(GL11.GL_ONE, GL11.GL_ONE);
        int[] surface = {1, 8, 15};
        assertTrue(PackBlends.overlays(surface, new int[] {2}, asItIs, Map.of()));
        assertTrue(PackBlends.overlays(new int[] {1, 8, 15, 2}, new int[] {2}, Factors.OFF, Map.of(2, asItIs)));
        assertFalse(PackBlends.overlays(surface, new int[] {1}, asItIs, Map.of()), "added to the surface's colour");
        assertFalse(PackBlends.overlays(surface, new int[] {2}, ADDED, Map.of()), "its alpha is how bright it is");
        assertFalse(PackBlends.overlays(surface, new int[] {2}, OVER, Map.of()));
        assertFalse(PackBlends.overlays(surface, new int[] {2}, null, Map.of()), "left to the draw");
        assertFalse(PackBlends.overlays(new int[0], new int[] {2}, asItIs, Map.of()));
        assertFalse(PackBlends.overlays(surface, new int[0], asItIs, Map.of()));
    }
}
