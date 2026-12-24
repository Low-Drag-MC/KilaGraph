package com.lowdragmc.kilagraph.rendertype.iris;

import com.mojang.logging.LogUtils;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.slf4j.Logger;

/**
 * At the start of each frame (outside any draw): links the pack variants the driver has finished compiling, and
 * forgets what belonged to a pipeline Iris replaced.
 */
public final class PackVariantFrames {

    private static final Logger LOGGER = LogUtils.getLogger();

    private static boolean broken;

    private PackVariantFrames() {}

    /** Client only, and only with Iris installed. */
    public static void init() {
        NeoForge.EVENT_BUS.addListener(PackVariantFrames::onFrame);
    }

    private static void onFrame(RenderFrameEvent.Pre event) {
        if (broken) return;
        try {
            PackVariants.pump();
            PackSurface.validate();
        } catch (LinkageError e) {
            // an Iris whose internals moved: the game goes on without variants
            broken = true;
            LOGGER.error("[KilaGraph] nothing is drawn with the shader pack's programs: {}", e.toString());
        }
    }
}
