package com.lowdragmc.kilagraph.rendertype.iris;

/**
 * Where a variant's build time went, in nanoseconds.
 *
 * @param patchNanos   Iris's {@code TransformPatcher.patchVanilla}; normally an LRU hit, since the sources are the
 *                     pack program's own
 * @param rewriteNanos the spec's vertex and fragment rewrites
 * @param totalNanos   the whole {@code createShader} call
 */
public record PackVariantTimings(long patchNanos, long rewriteNanos, long totalNanos) {

    public static final PackVariantTimings NONE = new PackVariantTimings(0, 0, 0);

    /** Everything else in the create call: GL compile and link, and Iris's uniform / sampler setup. */
    public long compileNanos() {
        return Math.max(0, totalNanos - patchNanos - rewriteNanos);
    }
}
