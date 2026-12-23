package com.lowdragmc.kilagraph.mixin.client;

import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import it.unimi.dsi.fastutil.objects.ReferenceArrayList;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Lets a pass have more colour attachments than the builder accepts (see {@code KGPassLayouts}). */
@Mixin(RenderPassLayout.Builder.Subpass.class)
public interface SubpassBuilderAccessor {
    @Accessor("colorAttachments")
    ReferenceArrayList<RenderPassLayout.Builder.@Nullable Attachment> kilagraph$getColorAttachments();
}
