package com.lowdragmc.kilagraph.mixin.iris;

import net.irisshaders.iris.gl.blending.BlendMode;
import net.irisshaders.iris.gl.blending.BlendModeOverride;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** The blend a program is drawn with: Iris applies it, and says nowhere what it is. */
@Mixin(value = BlendModeOverride.class, remap = false)
public interface BlendModeOverrideAccessor {

    /** Null for no blending. */
    @Nullable
    @Accessor("blendMode")
    BlendMode kilagraph$blendMode();
}
