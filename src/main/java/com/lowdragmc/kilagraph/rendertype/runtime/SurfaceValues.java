package com.lowdragmc.kilagraph.rendertype.runtime;

import com.lowdragmc.kilagraph.rendertype.compiler.KGSamplerGl;
import org.jetbrains.annotations.Nullable;

/**
 * A material's values as a shader pack's program takes them, by the GLSL name the graph reads each through.
 * {@link KGMaterialValues} is KilaGraph's own; a host with a material system of its own gives its values through this.
 *
 * <p>Asked on every draw, for what the program reads: answer from what is already worked out. The graph's defaults come
 * from here too, for whatever a material does not set.</p>
 */
public interface SurfaceValues {

    /** The components of {@code uniform}, or null for zeros. Not modified. */
    float @Nullable [] value(String uniform);

    /** The GL id of the texture {@code sampler} samples. */
    int texture(String sampler);

    /** How {@code sampler} filters and wraps its texture. */
    KGSamplerGl.GlSampler sampling(String sampler);
}
