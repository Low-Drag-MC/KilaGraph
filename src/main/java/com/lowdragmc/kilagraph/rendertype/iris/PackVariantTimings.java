package com.lowdragmc.kilagraph.rendertype.iris;

/**
 * Where a variant's build time went, in nanoseconds.
 *
 * @param patchNanos         Iris's {@code TransformPatcher.patchVanilla} when the build started; normally an LRU hit,
 *                           since the sources are the pack program's own
 * @param rewriteNanos       the spec's rewrite, on a background thread unless the build was waited for
 * @param submitNanos        handing the vertex and fragment stages to the driver, and starting the background link;
 *                           with parallel compile the driver compiles and links them on its own threads, so this is
 *                           all the render thread pays for them
 * @param waitNanos          from the start of the build to the start of the link (wall time; the frames in between
 *                           run)
 * @param linkNanos          the synchronous {@code createShader} call: Iris's program setup, and the link unless it
 *                           was done in the background
 * @param linkedInBackground whether Iris took the program linked in the background instead of linking one: not when
 *                           the driver has no parallel compile, the pack's program has a geometry or tessellation
 *                           stage (Iris compiles those itself), or the background link failed
 */
public record PackVariantTimings(long patchNanos, long rewriteNanos, long submitNanos, long waitNanos,
                                 long linkNanos, boolean linkedInBackground) {

    public static final PackVariantTimings NONE = new PackVariantTimings(0, 0, 0, 0, 0, false);

    /** What the render thread spent on the build, over all the frames it touched, when it was not waited for. */
    public long blockingNanos() {
        return patchNanos + submitNanos + linkNanos;
    }
}
