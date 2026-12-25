package com.lowdragmc.kilagraph.rendertype.iris;

import net.irisshaders.iris.pipeline.transform.PatchShaderType;

import java.util.Map;
import java.util.function.UnaryOperator;

/**
 * What a pack variant changes in the pack's program. The rewrite receives a mutable copy of the sources after
 * Iris's own patch ({@code #version 330+ core}, Iris's names), one entry per stage the program has, and returns the
 * sources to build; throwing fails the variant. It runs on a background thread (on the render thread when a build is
 * waited for, or when the sources Iris patches at link time are not the ones the variant was compiled from, which runs
 * it a second time), so it must be pure and touch nothing but its argument and immutable state.
 *
 * @param hash     64-bit hash of everything the rewrite depends on (see {@link PackVariantNames#hash64}) but what the
 *                 pack in use decides alone. It names the program and keys the cache, which is one pipeline's: there,
 *                 equal hashes must mean identical rewrites.
 * @param shadow   whether this spec is meant for a shadow key; must match the key it is built for
 * @param rewrite  the rewrite of the patched stages
 * @param ownBlend whether the program draws with the blend in place when it is applied (the draw's own) rather than
 *                 the ones the pack sets for it or for single buffers, or Iris for its kind (additive, for the glowing
 *                 eyes); a buffer the pack never blends stays that way. Part of what {@code hash} covers.
 */
public record PackVariantSpec(long hash, boolean shadow, UnaryOperator<Map<PatchShaderType, String>> rewrite,
                              boolean ownBlend) {

    /**
     * Draws an entity with the texture that is bound and nothing of a graph's, as the pack's own programs for entities
     * do: for a program of its for blocks ({@link PackProgramKey#WATER_AS_ENTITY}). Never {@linkplain
     * PackVariants#release released}: there is one of these a pack.
     */
    public static final PackVariantSpec TEXTURED_ENTITY =
            perStage(PackVariantNames.hash64("kilagraph:textured_entity"), false,
                    PackTerrainAsEntity::texturedVertex, PackTerrainAsEntity::fragment);

    /** A spec whose program takes the pack's blend. */
    public PackVariantSpec(long hash, boolean shadow, UnaryOperator<Map<PatchShaderType, String>> rewrite) {
        this(hash, shadow, rewrite, false);
    }

    /** A spec that rewrites the vertex and fragment stages, each on its own, and leaves any other stage alone. */
    public static PackVariantSpec perStage(long hash, boolean shadow, UnaryOperator<String> vertex,
                                           UnaryOperator<String> fragment) {
        return new PackVariantSpec(hash, shadow, stages -> {
            stages.computeIfPresent(PatchShaderType.VERTEX, (type, source) -> vertex.apply(source));
            stages.computeIfPresent(PatchShaderType.FRAGMENT, (type, source) -> fragment.apply(source));
            return stages;
        });
    }
}
