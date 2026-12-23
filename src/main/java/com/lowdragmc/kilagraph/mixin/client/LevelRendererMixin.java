package com.lowdragmc.kilagraph.mixin.client;

import com.lowdragmc.kilagraph.Kilagraph;
import com.lowdragmc.kilagraph.rendertype.runtime.SceneCaptureManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.textures.FilterMode;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LevelTargetBundle;
import net.minecraft.client.renderer.RenderPassLayouts;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Optional;
import java.util.OptionalDouble;

/**
 * Takes the scene capture ({@link SceneCaptureManager}) at the opaque&rarr;translucent boundary. Copying the main
 * target needs no render pass open on it:
 * <ul>
 *   <li>with improved transparency the solid pass has closed when {@code executeOit} starts;</li>
 *   <li>with classic transparency the solid and translucent draws share one pass, so it is split: closed before
 *       the translucent draws (the caller's own close is then a no-op), captured, and continued in a pass on the
 *       same targets, closed when they are done.</li>
 * </ul>
 * Nothing changes while no material samples the scene. Should a capture fail, the frame goes on without it
 * (logged once).
 */
@Mixin(LevelRenderer.class)
public class LevelRendererMixin {

    @Shadow
    @Final
    private LevelTargetBundle targets;

    @Unique
    private static boolean kilagraph$captureFailed;

    @Unique
    private @Nullable RenderPass kilagraph$translucentPass;

    @Unique
    private static void kilagraph$capture() {
        try {
            SceneCaptureManager.INSTANCE.capture();
        } catch (RuntimeException e) {
            if (!kilagraph$captureFailed) {
                kilagraph$captureFailed = true;
                Kilagraph.LOGGER.error("[KilaGraph] scene capture failed (logged once)", e);
            }
        }
    }

    @ModifyVariable(method = "executeClassicTransparency", at = @At("HEAD"), argsOnly = true)
    private RenderPass kilagraph$captureBeforeTranslucent(RenderPass renderPass) {
        if (!SceneCaptureManager.INSTANCE.isNeeded()) return renderPass;
        renderPass.close();
        kilagraph$capture(); // doesn't throw: the translucent draws still need their pass
        var main = Minecraft.getInstance().gameRenderer.mainRenderTarget();
        RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(
                () -> "Main (after scene capture)", RenderPassLayouts.COLOR_DEPTH, main.getColorTextureView(),
                Optional.empty(), main.getDepthTextureView(), OptionalDouble.empty());
        // What the pass it continues had bound.
        RenderSystem.bindDefaultUniforms(pass);
        pass.setUniform("WaterMaskSampler", targets.waterMask.get().getColorTextureView(),
                RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
        kilagraph$translucentPass = pass;
        return pass;
    }

    @Inject(method = "executeClassicTransparency", at = @At("RETURN"))
    private void kilagraph$closeTranslucentPass(CallbackInfo ci) {
        if (kilagraph$translucentPass != null) {
            kilagraph$translucentPass.close();
            kilagraph$translucentPass = null;
        }
    }

    @Inject(method = "executeOit", at = @At("HEAD"))
    private void kilagraph$captureBeforeOit(CallbackInfo ci) {
        kilagraph$capture();
    }
}
