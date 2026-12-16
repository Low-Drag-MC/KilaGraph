package com.lowdragmc.kilagraph.mixin.iris;

import net.irisshaders.iris.pipeline.IrisRenderingPipeline;
import net.irisshaders.iris.pipeline.programs.ShaderKey;
import net.irisshaders.iris.shaderpack.programs.ProgramFallbackResolver;
import net.irisshaders.iris.shaderpack.programs.ProgramSource;
import net.minecraft.client.renderer.ShaderInstance;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

import java.io.IOException;
import java.util.Optional;
import java.util.Set;

/**
 * The pipeline's own program factories, used by {@code PackVariants} to build a variant of a pack program. The
 * shader they return is added to the pipeline's {@code loadedShaders}, so Iris destroys it with the pipeline.
 */
@Mixin(value = IrisRenderingPipeline.class, remap = false)
public interface IrisRenderingPipelineAccessor {

    @Invoker("createShader")
    ShaderInstance kilagraph$createShader(String name, Optional<ProgramSource> source, ShaderKey key) throws IOException;

    /** Throws if the pipeline has no shadow targets; check {@code hasShadowRenderTargets()} first. */
    @Invoker("createShadowShader")
    ShaderInstance kilagraph$createShadowShader(String name, Optional<ProgramSource> source, ShaderKey key) throws IOException;

    /** Not thread-safe (memoises into a plain map): render thread only. */
    @Accessor("resolver")
    ProgramFallbackResolver kilagraph$resolver();

    /** What the pipeline closes when it is destroyed; a variant freed before that is taken out of it first. */
    @Accessor("loadedShaders")
    Set<ShaderInstance> kilagraph$loadedShaders();
}
