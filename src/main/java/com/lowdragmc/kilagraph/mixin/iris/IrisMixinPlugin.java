package com.lowdragmc.kilagraph.mixin.iris;

import com.mojang.logging.LogUtils;
import net.neoforged.fml.loading.LoadingModList;
import org.objectweb.asm.tree.ClassNode;
import org.slf4j.Logger;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Set;

/**
 * Applies {@code kilagraph.iris.mixins.json} only when Iris is installed. Must not reference any Iris type.
 *
 * <p>The config is {@code required: false} with {@code defaultRequire: 0}: on an Iris whose internals moved, the
 * mixins miss instead of crashing, and {@code PackVariants} reports the feature unavailable (it checks that the
 * accessor landed and that the {@code patchVanilla} hook actually ran).</p>
 */
public class IrisMixinPlugin implements IMixinConfigPlugin {

    private static final Logger LOGGER = LogUtils.getLogger();

    private boolean irisLoaded;

    @Override
    public void onLoad(String mixinPackage) {
        // ModList does not exist yet at mixin bootstrap; LoadingModList does.
        var iris = LoadingModList.get().getModFileById("iris");
        irisLoaded = iris != null;
        if (irisLoaded) {
            LOGGER.info("[KilaGraph] Iris {} found, applying pack-variant mixins",
                    iris.getMods().isEmpty() ? "?" : iris.getMods().getFirst().getVersion());
        }
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        return irisLoaded;
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
    }

    @Override
    public List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }
}
