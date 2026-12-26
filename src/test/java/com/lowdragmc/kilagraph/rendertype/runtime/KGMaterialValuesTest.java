package com.lowdragmc.kilagraph.rendertype.runtime;

import com.lowdragmc.kilagraph.rendertype.RenderTypeGraph.Settings;
import com.lowdragmc.kilagraph.rendertype.RenderTypeGraphTypes.Sampler2DValue;
import com.lowdragmc.kilagraph.rendertype.RenderTypeGraphTypes.SamplerAddress;
import com.lowdragmc.kilagraph.rendertype.RenderTypeGraphTypes.SamplerFilter;
import com.lowdragmc.kilagraph.rendertype.compiler.CompiledShaderGraph;
import com.lowdragmc.kilagraph.rendertype.compiler.CompiledSurface;
import com.lowdragmc.kilagraph.rendertype.compiler.GlslType;
import com.lowdragmc.kilagraph.rendertype.compiler.MaterialUniformLayout;
import com.lowdragmc.kilagraph.rendertype.compiler.SamplerDefault;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A graph's values in its own program and in its build for a shader pack, which reads what the program may not and may
 * have another name for what both read.
 */
class KGMaterialValuesTest {

    private static final SamplerDefault DIRT = sampler("block/dirt");
    private static final SamplerDefault STONE = sampler("block/stone");

    private static SamplerDefault sampler(String path) {
        return new SamplerDefault(ResourceLocation.withDefaultNamespace(path), SamplerFilter.LINEAR,
                SamplerAddress.REPEAT, true);
    }

    /** The variables "Shared" (both builds) and "Vanilla", and the texture "Skin". */
    private static CompiledShaderGraph program(float shared) {
        var layout = new MaterialUniformLayout();
        layout.addField("kg_Shared", GlslType.FLOAT);
        layout.addField("kg_Vanilla", GlslType.FLOAT);
        layout.addSampler("kg_Skin");
        return new CompiledShaderGraph("", "", layout, Map.of(), List.of(), Settings.defaults(),
                Map.of("kg_Shared", new float[]{shared}, "kg_Vanilla", new float[]{2f}), Map.of("kg_Skin", DIRT),
                fields("Shared", "kg_Shared", "Vanilla", "kg_Vanilla"), Map.of("Skin", "kg_Skin"),
                false, false, false, false, List.of(), false);
    }

    /** "Shared", under another name, and "Pack"; the textures "Skin" and "PackSkin". */
    private static CompiledSurface surface(float shared) {
        var layout = new MaterialUniformLayout();
        layout.addField("kg_Shared_1", GlslType.FLOAT);
        layout.addField("kg_Pack", GlslType.FLOAT);
        layout.addSampler("kg_Skin");
        layout.addSampler("kg_PackSkin");
        return new CompiledSurface("", "", List.of(), List.of(), List.of(), Map.of(), Map.of(), Map.of(), Map.of(),
                layout, Map.of("kg_Shared_1", new float[]{shared}, "kg_Pack", new float[]{3f}),
                Map.of("kg_Skin", DIRT, "kg_PackSkin", STONE), fields("Shared", "kg_Shared_1", "Pack", "kg_Pack"),
                Map.of("Skin", "kg_Skin", "PackSkin", "kg_PackSkin"), Settings.defaults(), List.of(), List.of(),
                false, false, false, false, false, false, false, false, false);
    }

    private static Map<String, MaterialUniformLayout.Field> fields(String... namesAndUniforms) {
        Map<String, MaterialUniformLayout.Field> out = new LinkedHashMap<>();
        for (int i = 0; i < namesAndUniforms.length; i += 2) {
            out.put(namesAndUniforms[i], new MaterialUniformLayout.Field(namesAndUniforms[i + 1], GlslType.FLOAT));
        }
        return out;
    }

    private static KGMaterialValues pack(KGMaterialValues values) {
        return (KGMaterialValues) values.surfaceValues();
    }

    @Test
    void eachBuildStartsWithItsOwnDefaults() {
        var values = new KGMaterialValues(program(1f), surface(1f));
        assertArrayEquals(new float[]{2f}, values.value("kg_Vanilla"));
        assertNull(values.value("kg_Pack"));
        assertArrayEquals(new float[]{3f}, pack(values).value("kg_Pack"));
        assertNull(pack(values).value("kg_Vanilla"));
        assertEquals(STONE, pack(values).samplers().get("kg_PackSkin"));
        assertFalse(values.samplers().containsKey("kg_PackSkin"));
    }

    @Test
    void aVariableIsSetInEveryBuildThatReadsIt() {
        var values = new KGMaterialValues(program(1f), surface(1f));
        assertTrue(values.setUniform("Shared", 7f));
        assertArrayEquals(new float[]{7f}, values.value("kg_Shared"));
        assertArrayEquals(new float[]{7f}, pack(values).value("kg_Shared_1"));
        assertTrue(values.setUniform("Pack", 8f), "read by the pack's build alone");
        assertArrayEquals(new float[]{8f}, pack(values).value("kg_Pack"));
        assertTrue(values.setUniform("Vanilla", 9f), "read by the program alone");
        assertFalse(values.setUniform("Nobody", 1f));

        var gold = ResourceLocation.withDefaultNamespace("block/gold_block");
        assertTrue(values.setTexture("PackSkin", gold));
        assertEquals(new SamplerDefault(gold, SamplerFilter.LINEAR, SamplerAddress.REPEAT, true),
                pack(values).samplers().get("kg_PackSkin"), "the graph's own filter and wrap");
        // unlike the graph's: nearest, clamped
        var pixels = Sampler2DValue.defaultValue().withLocation(gold.toString());
        assertTrue(values.setSampler("Skin", pixels));
        assertEquals(SamplerDefault.of(pixels), values.samplers().get("kg_Skin"));
        assertEquals(SamplerDefault.of(pixels), pack(values).samplers().get("kg_Skin"));
    }

    @Test
    void aUniformSetByItsNameIsSetInThePacksBuildUnderItsNameThere() {
        var values = new KGMaterialValues(program(1f), surface(1f));
        values.setUniformField("kg_Shared", 7f);
        assertArrayEquals(new float[]{7f}, values.value("kg_Shared"));
        assertArrayEquals(new float[]{7f}, pack(values).value("kg_Shared_1"));
        // the pack's build has another variable under this name, or none
        values.setUniformField("kg_Pack", 8f);
        assertArrayEquals(new float[]{3f}, pack(values).value("kg_Pack"));
        values.setUniformField("kg_Vanilla", 9f);
        assertNull(pack(values).value("kg_Vanilla"));
    }

    @Test
    void editedDefaultsReachBothBuilds() {
        var values = new KGMaterialValues(program(1f), surface(1f));
        values.bakeDefaults(program(4f));
        values.bakeDefaults(surface(5f));
        assertArrayEquals(new float[]{4f}, values.value("kg_Shared"));
        assertArrayEquals(new float[]{5f}, pack(values).value("kg_Shared_1"));
    }

    @Test
    void theValuesOfOneBuildAreTheirOwnSurface() {
        var program = new KGMaterialValues(program(1f));
        assertSame(program, program.surfaceValues());
        var surface = new KGMaterialValues(surface(1f));
        assertSame(surface, surface.surfaceValues());
        assertTrue(surface.setUniform("Pack", 6f));
        assertArrayEquals(new float[]{6f}, surface.value("kg_Pack"));
    }
}
