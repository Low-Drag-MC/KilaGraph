package com.lowdragmc.kilagraph.rendertype.runtime;

import com.lowdragmc.kilagraph.rendertype.iris.IrisCompat;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.AddressMode;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.minecraft.client.Minecraft;
import org.jetbrains.annotations.Nullable;

/**
 * Owns copies of the opaque scene's colour + depth, for the Scene Color / Scene Depth nodes. You cannot
 * sample the main render target while it is the active attachment (feedback loop), so {@link #capture()}
 * copies the main colour + depth into textures we own — taken at the opaque&rarr;translucent boundary
 * (see {@code LevelRendererMixin}) so translucent materials sample "the opaque scene behind them", exactly
 * like Unity's opaque texture.
 *
 * <p><b>Gated.</b> Capture only runs while at least one live {@link RenderTypeGraphMaterial} needs it:
 * such materials {@link #acquire()} on build and {@link #release()} on close. When the count drops to
 * zero the textures are freed. All methods run on the render thread.</p>
 */
public final class SceneCaptureManager {

    public static final SceneCaptureManager INSTANCE = new SceneCaptureManager();

    private final Copy color = new Copy("KilaGraph/SceneColor"), depth = new Copy("KilaGraph/SceneDepth");
    private int users;
    @Nullable private GpuSampler sampler;
    private long irisColorCaptures;

    private SceneCaptureManager() {}

    /** A material that needs scene colour/depth registers here so {@link #capture()} starts running. */
    public void acquire() {
        users++;
    }

    /** Balance {@link #acquire()}; when no material needs the capture anymore, free the textures. */
    public void release() {
        if (users > 0) users--;
        if (users == 0) {
            color.close();
            depth.close();
        }
    }

    /** Whether any live material needs the capture (so the mixin should run it). */
    public boolean isNeeded() {
        return users > 0;
    }

    /** How many captures took their colour from a shaderpack's target rather than Minecraft's (diagnostics). */
    public long irisColorCaptures() {
        return irisColorCaptures;
    }

    /**
     * Copy the main render target's colour + depth into our owned textures. No-op if nobody needs it or the
     * main target isn't ready. Called by {@code LevelRendererMixin} after opaque geometry, before translucent, with no
     * render pass open.
     */
    public void capture() {
        if (users <= 0) return;
        RenderTarget main = Minecraft.getInstance().gameRenderer.mainRenderTarget();
        GpuTexture mainColor = main.getColorTexture();
        GpuTexture mainDepth = main.getDepthTexture();
        if (mainColor == null || mainDepth == null) return;
        // A shaderpack draws the world's colour into a target of its own, but its depth into Minecraft's.
        GpuTexture packColor = IrisCompat.worldColorTexture();
        if (packColor != null) irisColorCaptures++;
        color.copy(packColor != null ? packColor : mainColor);
        depth.copy(mainDepth);
    }

    /** The captured colour view, or {@code null} before the first capture (binders fall back to a placeholder). */
    @Nullable
    public GpuTextureView colorView() {
        return color.view;
    }

    /** The captured depth view, or {@code null} before the first capture. */
    @Nullable
    public GpuTextureView depthView() {
        return depth.view;
    }

    /** A clamp-to-edge, nearest sampler for reading the captured textures (point-sampled screen lookups). */
    public GpuSampler sampler() {
        if (sampler == null) {
            sampler = RenderSystem.getSamplerCache().getSampler(
                    AddressMode.CLAMP_TO_EDGE, AddressMode.CLAMP_TO_EDGE,
                    FilterMode.NEAREST, FilterMode.NEAREST, false);
        }
        return sampler;
    }

    /** A copy of a texture's first level, in a texture of the same size and format (a copy can't convert). */
    private static final class Copy {
        private final String label;
        @Nullable private GpuTexture texture;
        @Nullable private GpuTextureView view;

        private Copy(String label) {
            this.label = label;
        }

        private void copy(GpuTexture source) {
            int width = source.getWidth(0), height = source.getHeight(0);
            if (texture == null || texture.getFormat() != source.getFormat()
                    || texture.getWidth(0) != width || texture.getHeight(0) != height) {
                close();
                var device = RenderSystem.getDevice();
                texture = device.createTexture(label, GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING,
                        source.getFormat(), width, height, 1, 1);
                view = device.createTextureView(texture);
            }
            RenderSystem.getDevice().createCommandEncoder()
                    .copyTextureToTexture(source, texture, 0, 0, 0, 0, 0, width, height);
        }

        private void close() {
            if (view != null) view.close();
            if (texture != null) texture.close();
            view = null;
            texture = null;
        }
    }
}
