package com.lowdragmc.kilagraph.mixin.iris;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.lowdragmc.kilagraph.rendertype.iris.PackVariantRequest;
import com.mojang.blaze3d.shaders.Shader;
import net.minecraft.client.renderer.ShaderInstance;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Hands the program {@code PackVariants} linked in the background to the {@code ShaderInstance} Iris builds for the
 * variant, in place of a program Iris would create and link on the render thread. Every other shader is built as
 * before.
 *
 * <p>The driver does most of its work in the link: up to a second on the render thread for a large pack's entity
 * program. Linking once in the background and letting Iris link the same program again was tried first, counting on
 * the driver's shader cache for the second link; measured cold, the second link is answered from the cache only some of
 * the time (design doc 85, batch 2 results).</p>
 */
@Mixin(ShaderInstance.class)
public abstract class ShaderInstanceMixin {

    // The ResourceLocation constructor; the String one delegates to it. getName() is set by then.
    @WrapOperation(
            method = "<init>(Lnet/minecraft/server/packs/resources/ResourceProvider;Lnet/minecraft/resources/ResourceLocation;Lcom/mojang/blaze3d/vertex/VertexFormat;)V",
            at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/shaders/ProgramManager;createProgram()I"))
    private int kilagraph$adoptVariantProgram(Operation<Integer> original) {
        // every ShaderInstance comes through here: a subclass's getName() may not be ready to be asked yet
        if (!PackVariantRequest.active()) return original.call();
        int program = PackVariantRequest.adopt(((ShaderInstance) (Object) this).getName());
        return program != 0 ? program : original.call();
    }

    @WrapOperation(
            method = "<init>(Lnet/minecraft/server/packs/resources/ResourceProvider;Lnet/minecraft/resources/ResourceLocation;Lcom/mojang/blaze3d/vertex/VertexFormat;)V",
            at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/shaders/ProgramManager;linkShader(Lcom/mojang/blaze3d/shaders/Shader;)V"))
    private void kilagraph$keepAdoptedLink(Shader shader, Operation<Void> original) {
        // the program checked too: another mod wrapping createProgram may have given this one a fresh program
        if (PackVariantRequest.active()
                && PackVariantRequest.adopted(((ShaderInstance) (Object) this).getName(), shader.getId())) {
            // Linked already, from these stages, bound as this constructor just bound them (a linked program ignores
            // new bindings until it is linked again). The stages go back on, as a linked shader's are.
            shader.attachToProgram();
        } else {
            original.call(shader);
        }
    }
}
