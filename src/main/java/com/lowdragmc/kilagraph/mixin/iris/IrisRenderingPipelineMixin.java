package com.lowdragmc.kilagraph.mixin.iris;

import com.lowdragmc.kilagraph.rendertype.iris.PackTranslucentsEvent;
import net.irisshaders.iris.pipeline.IrisRenderingPipeline;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Says when a pack has lit what is opaque and starts on what is see-through, which only the pipeline knows. */
@Mixin(value = IrisRenderingPipeline.class, remap = false)
public abstract class IrisRenderingPipelineMixin {

    @Inject(method = "beginTranslucents", at = @At("RETURN"))
    private void kilagraph$beginTranslucents(CallbackInfo ci) {
        PackTranslucentsEvent.post();
    }
}
