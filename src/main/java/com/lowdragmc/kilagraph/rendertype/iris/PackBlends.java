package com.lowdragmc.kilagraph.rendertype.iris;

import org.jetbrains.annotations.Nullable;
import org.lwjgl.opengl.GL11;

import java.util.Map;

/**
 * What a program's blending comes to in each buffer it writes, from what its pack declares
 * ({@code blend.<program>} and {@code blend.<program>.<buffer>} in {@code shaders.properties}). No Iris types, so the
 * rules are unit-testable.
 */
final class PackBlends {

    record Factors(int source, int destination) {

        static final Factors OFF = new Factors(GL11.GL_ONE, GL11.GL_ZERO);

        boolean replaces() {
            return source == GL11.GL_ONE && destination == GL11.GL_ZERO;
        }

        boolean adds() {
            return destination == GL11.GL_ONE;
        }
    }

    private PackBlends() {}

    /**
     * The blend {@code buffer} is written with.
     *
     * @param whole     the program's, null when it is left to the draw
     * @param perBuffer those of single buffers, over the program's
     * @return null when it is left to the draw
     */
    @Nullable
    static Factors of(int buffer, @Nullable Factors whole, Map<Integer, Factors> perBuffer) {
        Factors own = perBuffer.get(buffer);
        return own != null ? own : whole;
    }

    /**
     * Whether the program's colour goes over what is there rather than being added to it. Of the buffers it writes, the
     * first is the colour's.
     *
     * @param drawn the buffers it writes
     */
    static boolean covers(int[] drawn, @Nullable Factors whole, Map<Integer, Factors> perBuffer) {
        Factors colour = drawn.length == 0 ? whole : of(drawn[0], whole, perBuffer);
        return colour != null && !colour.adds();
    }

    /**
     * Whether the program's colour goes into a layer of its own, which the pack lays over the lit surface later: in it
     * the colour is added as it is, whatever its alpha, and that alpha is how much of the surface the layer hides.
     *
     * @param surface the buffers a surface is written to, its colour's first
     * @param drawn   those the program writes
     */
    static boolean overlays(int[] surface, int[] drawn, @Nullable Factors whole, Map<Integer, Factors> perBuffer) {
        if (surface.length == 0 || drawn.length == 0 || drawn[0] == surface[0]) return false;
        Factors colour = of(drawn[0], whole, perBuffer);
        return colour != null && colour.adds() && colour.source() == GL11.GL_ONE;
    }

    /**
     * Whether what the program draws can show what is behind it: some buffer it writes is blended. Any of them, as the
     * one a colour is in is the pack's own business (its sixth, in some).
     *
     * @param drawn the buffers it writes
     */
    static boolean showsThrough(int[] drawn, @Nullable Factors whole, Map<Integer, Factors> perBuffer) {
        for (int buffer : drawn) {
            Factors factors = of(buffer, whole, perBuffer);
            if (factors == null || !factors.replaces()) return true;
        }
        return false;
    }
}
