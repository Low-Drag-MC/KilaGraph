package com.lowdragmc.kilagraph.rendertype.iris;

import net.irisshaders.iris.Iris;
import net.irisshaders.iris.pipeline.WorldRenderingPipeline;
import net.irisshaders.iris.shaderpack.programs.ProgramSet;
import org.jetbrains.annotations.Nullable;

/**
 * How the shader pack that is on changes the world: read by {@code KGWorldValues}, so a graph sees the pack's sun and
 * dries when the pack's ground does. Links against Iris: only touch it when Iris is installed.
 */
public final class PackWorld {

    private PackWorld() {}

    /** How far the pack tilts the sun's path, in degrees; 0 when no pack is on. */
    public static float sunPathRotation() {
        WorldRenderingPipeline pipeline = Iris.getPipelineManager().getPipelineNullable();
        return pipeline == null ? 0f : pipeline.getSunPathRotation();
    }

    /** The half-lives (tenths of a second) things get wet and dry with under the pack, or null when none is on. */
    public static float @Nullable [] wetnessHalfLives() {
        if (Iris.getPipelineManager().getPipelineNullable() == null) return null;
        ProgramSet programs = Iris.getCurrentPack().map(pack -> pack.getProgramSet(Iris.getCurrentDimension()))
                .orElse(null);
        if (programs == null) return null;
        var directives = programs.getPackDirectives();
        return new float[]{directives.getWetnessHalfLife(), directives.getDrynessHalfLife()};
    }
}
