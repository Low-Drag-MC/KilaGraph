package com.lowdragmc.kilagraph.mixin.iris;

import com.lowdragmc.kilagraph.rendertype.iris.PackSurfaceProgram;
import net.irisshaders.iris.pipeline.programs.ExtendedShader;
import net.minecraft.client.renderer.ShaderInstance;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Puts a pack variant's material sampler objects back on their units each time Iris sets the variant up for a draw.
 *
 * <p>Iris's batched entity rendering sets a render type up once and then draws each of its buffer segments through
 * {@code apply()}, the draw and {@code clear()}; a type gets another segment when it is asked for again after more
 * than 32 other types in one batch. {@code clear()} takes every sampler object off, so without this every segment
 * after the first samples the material's textures with the textures' own filter and wrap.</p>
 */
@Mixin(value = ExtendedShader.class, remap = false)
public abstract class ExtendedShaderMixin {

    @Inject(method = "apply", at = @At("TAIL"))
    private void kilagraph$rebindMaterialSamplers(CallbackInfo ci) {
        PackSurfaceProgram.applied((ShaderInstance) (Object) this);
    }
}
