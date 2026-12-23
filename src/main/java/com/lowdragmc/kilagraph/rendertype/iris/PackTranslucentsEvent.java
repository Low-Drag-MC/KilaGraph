package com.lowdragmc.kilagraph.rendertype.iris;

import net.neoforged.bus.api.Event;
import net.neoforged.neoforge.common.NeoForge;
import org.jetbrains.annotations.ApiStatus;

/**
 * Posted on NeoForge's event bus as a shader pack, having lit what is opaque, starts on what is see-through in the
 * level: before the first of it, its water, is drawn. Once a frame, while a pack draws the level. What
 * {@link PackSurfaceKeys#waiting} said should wait is drawn now, with the program it named.
 *
 * <p>NeoForge has no stage here: {@code AFTER_BLOCK_ENTITIES} comes before the pack lights what is opaque, and
 * {@code AFTER_TRANSLUCENT_BLOCKS} after the water that should be seen in front of what waited.</p>
 *
 * <p>No Iris types: a listener can be registered without Iris, and never hears it.</p>
 */
public final class PackTranslucentsEvent extends Event {

    private static boolean posted;

    private PackTranslucentsEvent() {}

    /** From Iris's pipeline, by mixin. */
    @ApiStatus.Internal
    public static void post() {
        posted = true;
        NeoForge.EVENT_BUS.post(new PackTranslucentsEvent());
    }

    /** Whether it has been posted at all: on an Iris the mixin misses it never is, and nothing may wait for it. */
    static boolean comes() {
        return posted;
    }
}
