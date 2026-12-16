package com.lowdragmc.kilagraph.rendertype.iris;

import net.minecraft.client.renderer.ShaderInstance;
import org.jetbrains.annotations.Nullable;

/**
 * A pack variant, or why there is none yet.
 *
 * @param shader the variant, only when {@link Status#READY}. Owned by Iris: never close it.
 * @param name   the program name; empty when {@link Status#UNAVAILABLE}
 * @param error  why it is not ready
 */
public record PackVariant(Status status, @Nullable ShaderInstance shader, String name, @Nullable String error,
                          PackVariantTimings timings) {

    public enum Status {
        /** The driver is compiling it; {@link PackVariants#pump} links it once that is done. Draw the old way. */
        PENDING,
        /** Built and linked. */
        READY,
        /** Cannot be built for this pipeline. Cached: not retried until Iris replaces the pipeline. */
        FAILED,
        /** Nothing to build against: no shader pack, or the Iris hooks are missing. Not cached. */
        UNAVAILABLE
    }

    public boolean ready() {
        return status == Status.READY;
    }
}
