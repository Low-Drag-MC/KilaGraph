package com.lowdragmc.kilagraph.rendertype.iris;

import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.common.NeoForge;

/**
 * At the start of each frame (outside any draw): links the pack variants the driver has finished compiling, and
 * forgets what belonged to a pipeline Iris replaced.
 */
public final class PackVariantFrames {

    private PackVariantFrames() {}

    /** Client only, and only with Iris installed. */
    public static void init() {
        NeoForge.EVENT_BUS.addListener(PackVariantFrames::onFrame);
    }

    private static void onFrame(RenderFrameEvent.Pre event) {
        PackVariants.pump();
        PackSurface.validate();
    }
}
