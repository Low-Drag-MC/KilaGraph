package com.lowdragmc.kilagraph.mixin.iris;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.lowdragmc.kilagraph.rendertype.iris.IrisPrograms;
import com.mojang.renderpearl.api.GpuFormat;
import net.irisshaders.iris.backend.IrisRenderPass;
import net.irisshaders.iris.pipeline.IrisRenderPipeline;
import net.irisshaders.iris.pipeline.programs.ExtendedShader;
import net.irisshaders.iris.pipeline.transform.PatchShaderType;
import net.irisshaders.iris.samplers.ProgramSamplers;
import net.irisshaders.iris.targets.WorldRenderTargets;
import net.irisshaders.iris.uniforms.buffer.DrawUniforms;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.Map;

/**
 * Runs KilaGraph's surfaces inside the shaderpack programs its geometry is drawn with (see {@link IrisPrograms}).
 * Applied only with Iris ({@link IrisMixinPlugin}), which also checks that {@link #kilagraph$provideBlocks} landed:
 * without it a draw of an injected program would lack our blocks, and Iris fails it.
 */
@Mixin(value = ExtendedShader.class, remap = false)
public abstract class MixinExtendedShader {

    @Shadow
    private Map<String, Object> drawResources;

    @Unique
    private List<String> kilagraph$blocks;

    @WrapOperation(method = "<init>", at = @At(value = "INVOKE",
            target = "Lnet/irisshaders/iris/pipeline/transform/WorldShaderTransformer;patchMatrices(Ljava/util/Map;Z)Ljava/util/Map;"))
    private Map<PatchShaderType, String> kilagraph$inject(Map<PatchShaderType, String> sources, boolean intensity,
                                                          Operation<Map<PatchShaderType, String>> original,
                                                          @Local(argsOnly = true) String name) {
        return IrisPrograms.inject(name, original.call(sources, intensity));
    }

    @WrapOperation(method = "<init>", at = @At(value = "INVOKE",
            target = "Lnet/irisshaders/iris/samplers/ProgramSamplers;finish()V"))
    private void kilagraph$register(ProgramSamplers samplers, Operation<Void> original, @Local DrawUniforms uniforms) {
        kilagraph$blocks = IrisPrograms.register((ExtendedShader) (Object) this, samplers, uniforms, () -> drawResources);
        original.call(samplers);
    }

    @Inject(method = "apply", at = @At("HEAD"))
    private void kilagraph$provideBlocks(IrisRenderPass context, IrisRenderPipeline override, WorldRenderTargets.Phase phase,
                                         GpuFormat depthFormat, Map<String, Object> resources, ByteBuffer pushConstants,
                                         long tick, long frame, CallbackInfo ci) {
        if (kilagraph$blocks != null) IrisPrograms.provideBlocks(kilagraph$blocks, resources);
    }

    @WrapOperation(method = "apply", at = @At(value = "INVOKE",
            target = "Lnet/irisshaders/iris/uniforms/CommonUniforms;writeDrawUniforms(Lnet/irisshaders/iris/uniforms/buffer/DrawUniforms;)V"))
    private void kilagraph$selectSurface(DrawUniforms uniforms, Operation<Void> original,
                                         @Local(argsOnly = true) IrisRenderPipeline override) {
        original.call(uniforms);
        IrisPrograms.selectSurface(uniforms, override);
    }
}
