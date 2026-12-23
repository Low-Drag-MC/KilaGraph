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

    /** The factors of a blend's colour. */
    record Factors(int source, int destination) {

        static final Factors OFF = new Factors(GL11.GL_ONE, GL11.GL_ZERO);

        /** What is drawn takes the place of what is there. */
        boolean replaces() {
            return source == GL11.GL_ONE && destination == GL11.GL_ZERO;
        }

        /** What is drawn is added to what is there. */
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
