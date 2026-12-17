package com.lowdragmc.kilagraph.rendertype.iris;

import com.lowdragmc.kilagraph.rendertype.RenderTypeGraph;
import com.lowdragmc.kilagraph.rendertype.compiler.CompiledSurface;
import com.lowdragmc.kilagraph.rendertype.runtime.KGMaterialValues;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.logging.LogUtils;
import net.irisshaders.iris.Iris;
import net.irisshaders.iris.pathways.HandRenderer;
import net.irisshaders.iris.pipeline.IrisRenderingPipeline;
import net.irisshaders.iris.pipeline.programs.ShaderKey;
import net.irisshaders.iris.shadows.ShadowRenderer;
import net.irisshaders.iris.vertices.ImmediateState;
import net.minecraft.client.renderer.ShaderInstance;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

/**
 * What a graph material's render type draws with while a shader pack draws the level: the variant of the program the
 * pack draws a vanilla entity with in the same pass, so the pack lights, shadows and fogs it like its own entities.
 * Where it gets none (the variant is still being built, the hand, a surface no pack can draw), the material's own
 * program is used, which Iris lets write nothing there.
 *
 * <p>The pass picks the program as Iris picks it for vanilla's entity shaders ({@code MixinGameRenderer}): the shadow
 * program in the shadow pass, otherwise the entity programs while the level is drawn into its main target. A lit
 * graph takes the solid program when opaque and the translucent one otherwise; an unlit one the glowing eyes, with
 * the render type's own blend rather than the eyes' additive one. Unlike Iris, a block entity's renderer drawing it
 * gets these entity programs too, not the pack's block programs (no variants are built from those yet).</p>
 *
 * <p>Render thread. Links against Iris: only touch it when Iris is installed.</p>
 */
@ApiStatus.Internal
public final class PackRenderType {

    private static final Logger LOGGER = LogUtils.getLogger();

    // why the pass cannot be told apart on this Iris, once it is known; render thread
    @Nullable
    private static String broken;

    private final CompiledSurface surface;
    private final boolean lit;
    private final RenderTypeGraph.Settings.BlendMode blend;
    @Nullable
    private PackSurface pack;
    // the program the last shader() handed out, for the uniform step of the same draw
    @Nullable
    private PackSurfaceProgram drawing;
    private boolean released;

    public PackRenderType(CompiledSurface surface) {
        this.surface = surface;
        this.lit = surface.settings().isLit();
        this.blend = surface.settings().blend();
    }

    /** The key Iris's programs are picked by, for a graph drawn in the shadow pass or the level. */
    static ShaderKey key(boolean shadowPass, boolean lit, RenderTypeGraph.Settings.BlendMode blend) {
        if (shadowPass) return ShaderKey.SHADOW_ENTITIES_CUTOUT;
        // vanilla's eyes render type gets ENTITIES_EYES: no alpha cut but zero, so a soft edge keeps its fade
        if (!lit) return ShaderKey.ENTITIES_EYES;
        return blend == RenderTypeGraph.Settings.BlendMode.OPAQUE ? ShaderKey.ENTITIES_SOLID
                : ShaderKey.ENTITIES_TRANSLUCENT;
    }

    /**
     * The program to draw with now, or null for the material's own. The first call for a pass starts building its
     * variant.
     */
    @Nullable
    public ShaderInstance shader() {
        drawing = null;
        if (released || broken != null) return null;
        ShaderKey key;
        try {
            key = currentKey();
        } catch (LinkageError e) {
            // an Iris whose internals moved: drawing the material must not throw every frame
            broken = e.toString();
            LOGGER.error("[KilaGraph] render types draw with their own programs under shader packs: {}", broken);
            return null;
        }
        if (key == null) return null;
        if (pack == null) pack = PackSurface.of(surface, !lit);
        drawing = pack.program(key);
        return drawing == null ? null : drawing.shader();
    }

    @Nullable
    private ShaderKey currentKey() {
        if (ImmediateState.bypass) return null;
        if (!(Iris.getPipelineManager().getPipelineNullable() instanceof IrisRenderingPipeline pipeline)) return null;
        if (ShadowRenderer.ACTIVE) return key(true, lit, blend);
        // the hand has programs of its own, which no variant is built from
        if (HandRenderer.INSTANCE.isActive() || !pipeline.shouldOverrideShaders()) return null;
        return key(false, lit, blend);
    }

    /**
     * Gives the program {@link #shader} handed out the material's values, if it is the one about to draw. False when
     * the material's own program draws.
     */
    public boolean bind(KGMaterialValues values) {
        if (drawing == null || RenderSystem.getShader() != drawing.shader()) return false;
        drawing.bind(values);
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
