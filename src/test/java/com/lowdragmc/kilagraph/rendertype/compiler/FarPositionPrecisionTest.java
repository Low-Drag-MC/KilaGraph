package com.lowdragmc.kilagraph.rendertype.compiler;

import com.lowdragmc.kilagraph.rendertype.nodes.input.TiledWorldPositionNode;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The shader math of the Tiled World Position node and the camera-relative position, replayed on the CPU in
 * the same float operations, in the same order, as the GLSL they compile to — far from the origin, where the
 * absolute world position the old path builds has no fractional bits left.
 *
 * <p>The camera is fed as {@code KGTransformUniforms} uploads it: {@code CameraBlockPos} = {@code floor(cam)} as
 * an integer, {@code CameraOffset} = {@code (float) (floor(cam) - cam)}, the vertex arriving as a float
 * camera-relative offset.</p>
 */
class FarPositionPrecisionTest {

    /** Near 13M, the first odd block a float cannot hold (16,777,217), the world border, and their mirrors. */
    private static final double[] CAMERAS = {
            13_000_000.37, 16_777_217.5, 16_777_217.123, 29_999_999.9, -29_999_999.75, -16_777_217.25,
            -13_000_000.5, 0.5, -0.5, 1023.999, -1024.0
    };
    private static final float[] OFFSETS = {0f, 0.25f, -0.75f, 100.125f, -511.5f, 0.003f, 255.875f};
    private static final int[] SIZES = {1, 7, 16, 1000, 1024, 4096};

    /**
     * How the GPU divides: correctly rounded, through a reciprocal (what drivers commonly do), or a full ulp
     * below or above the true quotient — the worst GLSL allows a division to be, as far as the floor goes.
     */
    private enum Division { EXACT, RECIPROCAL, ULP_BELOW, ULP_ABOVE }

    @Test
    void theTiledPositionIsExactAtEveryDistance() {
        for (Division division : Division.values()) {
            for (double camera : CAMERAS) {
                for (float rel : OFFSETS) {
                    for (int size : SIZES) {
                        check(camera, rel, size, division);
                    }
                }
            }
        }
    }

    /** Values where the quotient lands on a whole tile, which is where an inexact division bites. */
    @Test
    void aDivisionAnUlpOffStaysInTheTile() {
        for (Division division : Division.values()) {
            for (int size : new int[]{3, 7, 1000, 1024}) {
                for (int k = -3; k <= 3; k++) {
                    for (double camera : new double[]{k * size + 0.0, 16_777_216.0 + k * size, -29_999_000.0 + k * size}) {
                        check(camera, 0f, size, division);
                    }
                }
            }
        }
    }

    private static void check(double camera, float rel, int size, Division division) {
        double world = camera + rel;
        float[] got = tiled(camera, rel, size, division);
        double tolerance = 4 * Math.ulp((float) (size + Math.abs(rel) + 1));
        String at = "camera " + camera + " + " + rel + ", size " + size + ", " + division;
        assertTrue(got[0] >= 0f && got[0] < size, at + ": position " + got[0] + " out of [0, size)");
        double fraction = world - Math.floor(world);
        double gotFraction = got[0] - Math.floor(got[0]);
        double apart = Math.abs(fraction - gotFraction);
        assertTrue(Math.min(apart, 1 - apart) <= tolerance, at + ": position " + got[0] + " keeps the fraction "
                + fraction);
        // the tile is a float, built from the camera's tile: whole and exact while both are under 2^24, i.e.
        // everywhere for a size of 2 or more
        if (Math.abs(world / size) < 16_777_216 && Math.abs(Math.floor(camera) / size) < 16_777_216) {
            assertEquals(Math.floor(got[1]), got[1], 0, at + ": tile " + got[1] + " is whole");
            // tile * size + position is the world position, exactly (no wrap ambiguity this way)
            assertEquals(world, (double) got[1] * size + got[0], tolerance, at);
        } else {
            assertEquals(1, size, at + ": only a size of 1 has tiles past 2^24");
        }
    }

    @Test
    void theOldAbsolutePathIsWhatItFixes() {
        // the same vertex through world = (block - offset) + rel, then mod: a float cannot hold 16,777,217.5
        double camera = 16_777_217.5;
        float rel = 0.25f;
        int block = (int) Math.floor(camera);
        float offset = (float) (Math.floor(camera) - camera);
        float world = ((float) block - offset) + rel;
        float oldPosition = world - 1024f * (float) Math.floor(world / 1024f);
        double truth = Math.floorMod((long) Math.floor(camera + rel), 1024L) + ((camera + rel) - Math.floor(camera + rel));
        assertTrue(Math.abs(oldPosition - truth) > 0.4, "the old path is off by " + Math.abs(oldPosition - truth));
        float[] tiled = tiled(camera, rel, 1024, Division.EXACT);
        assertEquals(truth, tiled[0], 1e-3);

        // and a graph that took World and subtracted the camera again, for a camera-relative value, lost the
        // same quarter; the camera_relative space never adds the camera (its GLSL is pinned by a GameTest)
        float cam = (float) block - offset;
        float roundTrip = (rel + cam) - cam;
        assertTrue(Math.abs(roundTrip - rel) >= 0.25f, "far out World minus camera loses the quarter, got " + roundTrip);
    }

    @Test
    void theShiftNeverOverflowsAndKeepsTheBlockPositive() {
        List<Integer> sizes = new ArrayList<>(List.of(1, 2, 3, 7, 1000, 1023, 1024, 1025,
                TiledWorldPositionNode.MAX_SIZE - 1, TiledWorldPositionNode.MAX_SIZE));
        for (int p = 0; p <= 24; p++) sizes.add(1 << p);
        Random rnd = new Random(91);
        for (int i = 0; i < 2000; i++) sizes.add(1 + rnd.nextInt(TiledWorldPositionNode.MAX_SIZE));
        for (int size : sizes) {
            int tiles = TiledWorldPositionNode.shiftTiles(size);
            long shift = (long) size * tiles;
            assertEquals(shift, size * tiles, "size " + size + ": the shift fits an int");
            assertTrue(shift > 30_000_016L, "size " + size + ": the shift is past the world border");
            for (long block : new long[]{-30_000_016L, -29_999_999L, 0L, 29_999_999L, 30_000_016L}) {
                long shifted = block + shift;
                assertTrue(shifted > 0 && shifted < Integer.MAX_VALUE, "size " + size + ", block " + block);
            }
        }
    }

    @Test
    void theSizeIsClampedToWhatTheShiftAllows() {
        assertEquals(1, TiledWorldPositionNode.clampSize(0));
        assertEquals(1, TiledWorldPositionNode.clampSize(-5));
        assertEquals(1024, TiledWorldPositionNode.clampSize(1024));
        assertEquals(TiledWorldPositionNode.MAX_SIZE, TiledWorldPositionNode.clampSize(Integer.MAX_VALUE));
    }

    /**
     * One axis of the node's GLSL, statement by statement as {@code FarPositionShaderGameTest} pins it:
     * {@code [position, tile]}.
     */
    private static float[] tiled(double camera, float rel, int size, Division division) {
        int block = (int) Math.floor(camera);                 // kg_transforms.CameraBlockPos
        float offset = (float) (Math.floor(camera) - camera); // kg_transforms.CameraOffset
        int tiles = TiledWorldPositionNode.shiftTiles(size);
        int b = block + size * tiles;                         // ivec3 b = cam + ivec3(shift)
        float local = ((float) (b % size) - offset) + rel;    // vec3(b % size) - offset + rel
        float sizeF = (float) size;
        float quotient = switch (division) {
            case EXACT -> local / sizeF;
            case RECIPROCAL -> local * (1f / sizeF);
            case ULP_BELOW -> Math.nextDown(local / sizeF);
            case ULP_ABOVE -> Math.nextUp(local / sizeF);
        };
        float whole = (float) Math.floor(quotient);           // floor(local / size)
        float rest = local - whole * sizeF;                   // local - whole * size
        float step = (rest >= sizeF ? 1f : 0f) + (rest >= 0f ? 1f : 0f) - 1f; // step(size, rest) + step(0, rest) - 1
        float position = rest - step * sizeF;                 // rest - step * size
        float tile = ((float) (b / size - tiles) + whole) + step; // vec3(b / size - tiles) + whole + step
        return new float[]{position, tile};
    }
}
