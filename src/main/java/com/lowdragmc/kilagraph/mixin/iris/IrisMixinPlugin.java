package com.lowdragmc.kilagraph.mixin.iris;

import com.mojang.logging.LogUtils;
import net.neoforged.fml.loading.LoadingModList;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.slf4j.Logger;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Set;

/**
 * Gates the {@code kilagraph.iris.mixins.json} config so its Iris-targeting mixins are only applied when
 * Iris (or its Forge fork Oculus) is actually present. Without this guard, Mixin would error trying to
 * transform a class that isn't on the classpath. References no Iris type itself.
 *
 * <p>The config is {@code required:false} / {@code defaultRequire:0}: if a future Iris version renames a
 * target class or injection point, the mixin silently doesn't land instead of hard-crashing startup. The
 * runtime detects that and degrades loudly — see {@link #providesBlocks} and {@code IrisCompat}'s {@code seamDead}.</p>
 */
public class IrisMixinPlugin implements IMixinConfigPlugin {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** Static because the mixin service instantiates the plugin, not us. */
    private static volatile boolean providesBlocks;

    private boolean irisLoaded;

    @Override
    public void onLoad(String mixinPackage) {
        irisLoaded = detectIris();
        LOGGER.info("[KilaGraph][Iris] mixin plugin loaded, irisDetected={}", irisLoaded);
    }

    /** Robust detection: prefer the FML mod list, but fall back to a classpath probe in case the mod list
     *  isn't populated yet at mixin-bootstrap time. */
    @SuppressWarnings("removal") // LoadingModList.get() is the documented early-bootstrap accessor
    private static boolean detectIris() {
        try {
            boolean inModList = LoadingModList.get().getMods().stream()
                    .anyMatch(m -> "iris".equals(m.getModId()) || "oculus".equals(m.getModId()));
            if (inModList) return true;
        } catch (Throwable ignored) {
            // mod list not ready — fall through to the classpath probe
        }
        try {
            Class.forName("net.irisshaders.iris.api.v0.IrisApi", false,
                    IrisMixinPlugin.class.getClassLoader());
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        // Kill-switch: read the property directly (this runs at mixin-bootstrap; must not load IrisCompat,
        // which reads the same property for the runtime paths).
        if (!irisLoaded || Boolean.getBoolean("kilagraph.iris.disabled")) return false;
        LOGGER.debug("[KilaGraph][Iris] shouldApplyMixin {} -> {}", mixinClassName, targetClassName);
        return true;
    }

    /** Whether a shaderpack program's draws are given the uniform blocks our surfaces declare: Iris fails one that
     *  lacks any, so nothing may be injected otherwise. */
    public static boolean providesBlocks() {
        return providesBlocks;
    }

    @Override public String getRefMapperConfig() { return null; }
    @Override public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {}
    @Override public List<String> getMixins() { return null; }
    @Override public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
        if (!mixinClassName.endsWith("MixinExtendedShader")) return;
        // An injection point that isn't found leaves the handler uncalled.
        for (MethodNode method : targetClass.methods) {
            if (!method.name.equals("apply")) continue;
            for (AbstractInsnNode insn : method.instructions) {
                if (insn instanceof MethodInsnNode call && call.name.contains("kilagraph$provideBlocks")) providesBlocks = true;
            }
        }
    }
}
