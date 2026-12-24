package com.lowdragmc.kilagraph.mixin.iris;

import com.mojang.renderpearl.frontend.FrontendRenderPipeline;
import net.irisshaders.iris.pipeline.programs.ExtendedShader;
import net.irisshaders.iris.targets.WorldRenderTargets;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Map;

/** What a pack program keeps per pipeline drawn with it, until the pack reloads (see {@code IrisPrograms.release}). */
@Mixin(value = ExtendedShader.class, remap = false)
public interface ExtendedShaderAccessor {

    @Accessor("overrides")
    Map<ExtendedShader.OverrideKey, FrontendRenderPipeline> kilagraph$overrides();

    @Accessor("variants")
    Map<WorldRenderTargets.Phase, ExtendedShader.Variant> kilagraph$variants();
}
