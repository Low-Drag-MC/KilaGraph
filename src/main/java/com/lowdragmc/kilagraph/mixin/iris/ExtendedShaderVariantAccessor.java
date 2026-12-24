package com.lowdragmc.kilagraph.mixin.iris;

import net.irisshaders.iris.backend.GraphicsPipeline;
import net.irisshaders.iris.pipeline.programs.ExtendedShader;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Map;

@Mixin(value = ExtendedShader.Variant.class, remap = false)
public interface ExtendedShaderVariantAccessor {

    @Accessor("pipelines")
    Map<ExtendedShader.PipelineKey, GraphicsPipeline> kilagraph$pipelines();
}
