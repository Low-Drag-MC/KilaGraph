package com.lowdragmc.kilagraph.rendertype.iris;

import com.lowdragmc.kilagraph.rendertype.RenderTypeGraph;
import com.lowdragmc.kilagraph.rendertype.compiler.CompiledSurface;
import com.lowdragmc.kilagraph.rendertype.runtime.SurfaceValues;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.logging.LogUtils;
import net.minecraft.client.renderer.ShaderInstance;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

/**
 * What a graph material's render type draws with while a shader pack draws the level: the variant of the program the
 * pack draws a vanilla entity with in the same pass ({@link PackSurfaceKeys}), so the pack lights, shadows and fogs it
 * like its own entities. Where it gets none (the variant is still being built, a surface no pack can draw), the
 * material's own program is used, which Iris lets write nothing there.
 *
 * <p>An unlit graph takes the glowing eyes' program with the render type's own blend rather than the eyes' additive
 * one.</p>
 *
 * <p>Render thread. Links against Iris: only touch it when Iris is installed.</p>
 */
@ApiStatus.Internal
public final class PackRenderType {

    private static final Logger LOGGER = LogUtils.getLogger();

    // why this Iris does not draw them, once it is known; render thread
    @Nullable
    private static String broken;

    private final CompiledSurface surface;
    private final PackSurfaceKeys.Kind kind;
    @Nullable
    private PackSurface pack;
    // the program the last shader() handed out, for the uniform step of the same draw
    @Nullable
    private PackSurfaceProgram drawing;
    private boolean released;

    public PackRenderType(CompiledSurface surface) {
        this.surface = surface;
        this.kind = kind(surface.settings());
    }

    static PackSurfaceKeys.Kind kind(RenderTypeGraph.Settings settings) {
        if (!settings.isLit()) return PackSurfaceKeys.Kind.UNLIT;
        return settings.blend() == RenderTypeGraph.Settings.BlendMode.OPAQUE ? PackSurfaceKeys.Kind.LIT
                : PackSurfaceKeys.Kind.LIT_TRANSLUCENT;
    }

    /**
     * The program to draw with now, or null for the material's own. The first call for a pass starts building its
     * variant.
     */
    @Nullable
    public ShaderInstance shader() {
        drawing = null;
        if (released || broken != null) return null;
        try {
            PackProgramKey key = PackSurfaceKeys.current(kind);
            if (key == null) return null;
            if (pack == null) {
                // one draw per render type: no pass of its own for the glow
                pack = PackSurface.of(surface, surface.emitsColor() ? PackSurfaceOutput.SURFACE_AND_EMISSION
                        : PackSurfaceOutput.SURFACE, kind == PackSurfaceKeys.Kind.UNLIT);
                String unsupported = pack.unsupportedReason();
                if (unsupported != null) {
                    LOGGER.warn("[KilaGraph] a render type is not drawn while a shader pack is on: {}", unsupported);
                }
            }
            drawing = pack.program(key);
        } catch (LinkageError e) {
            broken(e);
        }
        return drawing == null ? null : drawing.shader();
    }

    // an Iris whose internals moved: drawing the material must not throw every frame
    private void broken(LinkageError e) {
        drawing = null;
        broken = e.toString();
        LOGGER.error("[KilaGraph] render types draw with their own programs under shader packs: {}", broken);
    }

    /**
     * Gives the program {@link #shader} handed out the material's values, if it is the one about to draw. False when
     * the material's own program draws.
     */
    public boolean bind(SurfaceValues values) {
        PackSurfaceProgram program = drawing;
        drawing = null;
        if (program == null || RenderSystem.getShader() != program.shader()) return false;
        try {
            program.bind(values);
        } catch (LinkageError e) {
            broken(e);
        }
        return true;
    }

    /** Done: the variants go once no other surface with the same content uses them. */
    public void release() {
        if (released) return;
        released = true;
        drawing = null;
        if (pack != null) pack.release();
        pack = null;
    }
}
