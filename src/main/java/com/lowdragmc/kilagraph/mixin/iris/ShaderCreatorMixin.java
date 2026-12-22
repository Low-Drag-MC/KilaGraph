package com.lowdragmc.kilagraph.mixin.iris;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.lowdragmc.kilagraph.rendertype.iris.PackVariantRequest;
import it.unimi.dsi.fastutil.objects.Object2ObjectMap;
import net.irisshaders.iris.gl.blending.AlphaTest;
import net.irisshaders.iris.gl.blending.BlendModeOverride;
import net.irisshaders.iris.gl.blending.BufferBlendInformation;
import net.irisshaders.iris.gl.state.ShaderAttributeInputs;
import net.irisshaders.iris.gl.texture.TextureType;
import net.irisshaders.iris.helpers.Tri;
import net.irisshaders.iris.pipeline.programs.ShaderCreator;
import net.irisshaders.iris.pipeline.transform.PatchShaderType;
import net.irisshaders.iris.shaderpack.properties.ProgramDirectives;
import net.irisshaders.iris.shaderpack.texture.TextureStage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

import java.util.List;
import java.util.Map;

/**
 * Rewrites the patched source of a program {@code PackVariants} is building, and leaves out the pack's blends when it
 * draws with the draw's own. Every other program Iris builds passes through untouched. Rewriting after Iris's patch
 * means one dialect: {@code #version 330+ core}, Iris's attribute names, and {@code texture2D}/{@code gcolor} already
 * normalised.
 */
@Mixin(value = ShaderCreator.class, remap = false)
public abstract class ShaderCreatorMixin {

    @WrapOperation(method = "create", at = @At(value = "INVOKE", target = "Lnet/irisshaders/iris/pipeline/transform/TransformPatcher;patchVanilla(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Lnet/irisshaders/iris/gl/blending/AlphaTest;ZZLnet/irisshaders/iris/gl/state/ShaderAttributeInputs;Lit/unimi/dsi/fastutil/objects/Object2ObjectMap;)Ljava/util/Map;"))
    private static Map<PatchShaderType, String> kilagraph$rewriteVariant(
            String name, String vertex, String geometry, String tessControl, String tessEval, String fragment,
            AlphaTest alpha, boolean isLines, boolean hasChunkOffset, ShaderAttributeInputs inputs,
            Object2ObjectMap<Tri<String, TextureType, TextureStage>, String> textureMap,
            Operation<Map<PatchShaderType, String>> original) {
        // Usually a TransformPatcher LRU hit: the sources are the pack program's own.
        Map<PatchShaderType, String> patched = original.call(name, vertex, geometry, tessControl, tessEval, fragment,
                alpha, isLines, hasChunkOffset, inputs, textureMap);
        PackVariantRequest request = PackVariantRequest.claim(name);
        return request == null ? patched : request.rewrite(patched);
    }

    /**
     * No program blend for a variant that draws with the draw's own. Done here because a draw through a
     * {@code RenderType} has no step between the program's {@code apply()}, which sets this blend, and the draw.
     */
    @ModifyVariable(method = "create", at = @At("STORE"))
    private static BlendModeOverride kilagraph$ownBlend(BlendModeOverride blend, @Local(argsOnly = true) String name) {
        PackVariantRequest request = PackVariantRequest.claim(name);
        return request == null ? blend : request.blend(blend);
    }

    /** The same for the blends the pack gives single buffers, a list of their own set by the same {@code apply()}. */
    @WrapOperation(method = "create", at = @At(value = "INVOKE", target = "Lnet/irisshaders/iris/shaderpack/properties/ProgramDirectives;getBufferBlendOverrides()Ljava/util/List;"))
    private static List<BufferBlendInformation> kilagraph$ownBufferBlends(
            ProgramDirectives directives, Operation<List<BufferBlendInformation>> original,
            @Local(argsOnly = true) String name) {
        List<BufferBlendInformation> blends = original.call(directives);
        PackVariantRequest request = PackVariantRequest.claim(name);
        return request == null ? blends : request.bufferBlends(blends);
    }
}
