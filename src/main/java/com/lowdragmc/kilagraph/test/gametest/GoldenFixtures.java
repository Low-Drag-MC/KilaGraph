package com.lowdragmc.kilagraph.test.gametest;

import com.lowdragmc.kilagraph.Kilagraph;
import com.lowdragmc.kilagraph.test.gametest.blueprint.VectorGoldenGameTest;
import com.lowdragmc.kilagraph.test.gametest.rendertypegraph.ShaderGoldenGameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.RegisterGameTestsEvent;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * What an earlier release answered, stored in files that are not in the jar. Only this repo's own runs name their
 * directory ({@code kilagraph.golden.dir}, see build.gradle); in a mod that depends on KilaGraph the tests
 * reading them are not registered.
 */
@EventBusSubscriber(modid = Kilagraph.MODID, bus = EventBusSubscriber.Bus.MOD)
public final class GoldenFixtures {
    private static final String DIR = System.getProperty("kilagraph.golden.dir");

    private GoldenFixtures() {
    }

    @SubscribeEvent
    public static void registerTests(RegisterGameTestsEvent event) {
        if (DIR == null) return;
        event.register(VectorGoldenGameTest.class);
        event.register(ShaderGoldenGameTest.class);
    }

    public static boolean capturing() {
        return Boolean.getBoolean("kilagraph.golden.capture");
    }

    public static Path fixture(String name) {
        return Path.of(DIR, name);
    }

    public static void write(GameTestHelper helper, Path file, CompoundTag tag) {
        try {
            Files.createDirectories(file.getParent());
            NbtIo.writeCompressed(tag, file);
        } catch (IOException e) {
            helper.fail("could not write " + file + ": " + e);
        }
    }

    public static CompoundTag read(GameTestHelper helper, Path file) {
        try {
            return NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap());
        } catch (IOException e) {
            helper.fail("could not read " + file + ": " + e);
            return null;
        }
    }

    public static void report(GameTestHelper helper, List<String> failures, String what) {
        if (failures.isEmpty()) {
            helper.succeed();
            return;
        }
        StringBuilder sb = new StringBuilder(failures.size() + " of " + what + " differ:");
        for (int i = 0; i < Math.min(8, failures.size()); i++) sb.append("\n").append(failures.get(i));
        helper.fail(sb.toString());
    }
}
