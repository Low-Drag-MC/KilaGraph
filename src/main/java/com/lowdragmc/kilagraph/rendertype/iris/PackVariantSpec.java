package com.lowdragmc.kilagraph.rendertype.iris;

import java.util.function.UnaryOperator;

/**
 * What a pack variant changes in the pack's program. Both rewrites receive the source after Iris's own patch
 * ({@code #version 330+ core}, Iris's names) and run on the render thread inside Iris's program build; throwing
 * fails the variant.
 *
 * @param hash     stable 64-bit hash of everything the rewrites depend on (see {@link PackVariantNames#hash64}).
 *                 It keys the cache and names the program: equal hashes must mean identical rewrites.
 * @param shadow   whether this spec is meant for a shadow key; must match the key it is built for
 * @param vertex   rewrite of the patched vertex source
 * @param fragment rewrite of the patched fragment source
 */
public record PackVariantSpec(long hash, boolean shadow, UnaryOperator<String> vertex, UnaryOperator<String> fragment) {
}
