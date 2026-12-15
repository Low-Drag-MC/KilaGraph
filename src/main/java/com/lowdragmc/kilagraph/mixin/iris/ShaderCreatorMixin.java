package com.lowdragmc.kilagraph.mixin.iris;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.lowdragmc.kilagraph.rendertype.iris.PackVariantRequest;
import it.unimi.dsi.fastutil.objects.Object2ObjectMap;
import net.irisshaders.iris.gl.blending.AlphaTest;
import net.irisshaders.iris.gl.state.ShaderAttributeInputs;
import net.irisshaders.iris.gl.texture.TextureType;
import net.irisshaders.iris.helpers.Tri;
import net.irisshaders.iris.pipeline.programs.ShaderCreator;
import net.irisshaders.iris.pipeline.transform.PatchShaderType;
import net.irisshaders.iris.shaderpack.texture.TextureStage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.util.Map;

/**
 * Rewrites the patched source of a program {@code PackVariants} is building. Every other program Iris builds
 * passes through untouched. Rewriting after Iris's patch means one dialect: {@code #version 330+ core}, Iris's
 * attribute names, and {@code texture2D}/{@code gcolor} already normalised.
 */
@Mixin(value = ShaderCreator.class, remap = false)
public abstract class ShaderCreatorMixin {

    @WrapOperation(method = "create", at = @At(value = "INVOKE", target = "Lnet/irisshaders/iris/pipeline/transform/TransformPatcher;patchVanilla(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Lnet/irisshaders/iris/gl/blending/AlphaTest;ZZLnet/irisshaders/iris/gl/state/ShaderAttributeInputs;Lit/unimi/dsi/fastutil/objects/Object2ObjectMap;)Ljava/util/Map;"))
    private static Map<PatchShaderType, String> kilagraph$rewriteVariant(
            String name, String vertex, String geometry, String tessControl, String tessEval, String fragment,
            AlphaTest alpha, boolean isLines, boolean hasChunkOffset, ShaderAttributeInputs inputs,
            Object2ObjectMap<Tri<String, TextureType, TextureStage>, String> textureMap,
            Operation<Map<PatchShaderType, String>> original) {
        PackVariantRequest request = PackVariantRequest.claim(name);
        if (request == null) {
            return original.call(name, vertex, geometry, tessControl, tessEval, fragment, alpha, isLines,
                    hasChunkOffset, inputs, textureMap);
        }
        long start = System.nanoTime();
        // Usually a TransformPatcher LRU hit: the sources are the pack program's own.
        Map<PatchShaderType, String> patched = original.call(name, vertex, geometry, tessControl, tessEval, fragment,
                alpha, isLines, hasChunkOffset, inputs, textureMap);
        return request.rewrite(patched, System.nanoTime() - start);
    }
}
