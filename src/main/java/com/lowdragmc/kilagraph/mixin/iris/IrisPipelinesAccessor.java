package com.lowdragmc.kilagraph.mixin.iris;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import net.irisshaders.iris.pipeline.IrisPipelines;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Map;

/** Iris has no way to take an assignment back, and compiles every assigned pipeline again with each change. */
@Mixin(value = IrisPipelines.class, remap = false)
public interface IrisPipelinesAccessor {

    @Accessor("coreShaderMap")
    static Map<RenderPipeline, ?> kilagraph$main() {
        throw new AssertionError();
    }

    @Accessor("coreShaderMapShadow")
    static Map<RenderPipeline, ?> kilagraph$shadow() {
        throw new AssertionError();
    }

    @Accessor("coreShaderVariants")
    static Map<RenderPipeline, ?> kilagraph$variants() {
        throw new AssertionError();
    }
}
