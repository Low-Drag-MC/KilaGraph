package com.lowdragmc.kilagraph.rendertype.runtime;

import com.lowdragmc.kilagraph.mixin.client.SubpassBuilderAccessor;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import net.minecraft.client.renderer.RenderPassLayouts;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/** The layouts of KilaGraph's own render passes, in the formats of the textures they draw into. */
public final class KGPassLayouts {

    private KGPassLayouts() {}

    /** A pass into one {@code color} attachment, and a {@code depth} one unless that is null. */
    public static RenderPassLayout of(GpuFormat color, @Nullable GpuFormat depth) {
        if (color == GpuFormat.RGBA8_UNORM && depth == null) return RenderPassLayouts.COLOR_ONLY;
        if (color == GpuFormat.RGBA8_UNORM && depth == GpuFormat.D32_FLOAT) return RenderPassLayouts.COLOR_DEPTH;
        return depth == null ? RenderPassLayout.simple("KilaGraph", color) : RenderPassLayout.simple("KilaGraph", color, depth);
    }

    /**
     * A pass into the {@code colors} attachments, by location — null where the pass has none — then a {@code depth}
     * one unless that is null. The attachments keep this order. Up to 8 colours: the layout builder stops at 5, but
     * both backends take as many as the device does, which is 8 on desktop GPUs.
     */
    public static RenderPassLayout of(List<@Nullable GpuFormat> colors, @Nullable GpuFormat depth) {
        RenderPassLayout.Builder layout = RenderPassLayout.builder("KilaGraph colour targets");
        RenderPassLayout.Builder.Subpass subpass = layout.withSubpass("KilaGraph colour targets");
        var attachments = ((SubpassBuilderAccessor) subpass).kilagraph$getColorAttachments();
        for (GpuFormat color : colors) attachments.add(color == null ? null : layout.withAttachment(color));
        if (depth != null) subpass.withDepthAttachment(layout.withAttachment(depth));
        return layout.build();
    }
}
