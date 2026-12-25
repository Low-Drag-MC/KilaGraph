package com.lowdragmc.kilagraph.rendertype.iris;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Pins what a pack's water program is given to draw an entity; the sources are shaped like Iris 1.8's output. */
class PackTerrainAsEntityTest {

    private static final String WATER_FSH = """
            #version 330 core
            uniform vec4 iris_ColorModulator;
            in vec4 entityColor;
            in vec4 iris_vertexColor;
            layout(location = 0) out vec4 iris_FragData0;
            uniform sampler2D gtexture;
            in vec2 texCoord;
            in vec4 glColor;
            void main() {
            \tfloat iris_vertexColorAlpha = iris_vertexColor.a;
            \tvec4 color = texture(gtexture, texCoord) * glColor;
            \tiris_FragData0 = color;
            }
            """;

    @Test
    void theBlockIsOneThePackDoesNotKnow() {
        String patched = """
                #version 330 core
                in vec3 iris_Position;
                in vec4 mc_Entity;
                layout(location = 11) in vec3 at_midBlock;
                in vec4 at_tangent;
                void main() {
                \tif (mc_Entity.x == 10001) gl_Position = vec4(at_midBlock, 1.0);
                }
                """;
        String source = PackTerrainAsEntity.vertex(patched);
        assertTrue(source.contains("const vec4 mc_Entity = vec4(vec4(-1.0, -1.0, 0.0, 1.0));"), source);
        assertTrue(source.contains("const vec3 at_midBlock = vec3(vec4(0.0));"), source);
        assertFalse(PackSurfaceInjector.declares(source, "mc_Entity"));
        assertFalse(PackSurfaceInjector.declares(source, "at_midBlock"));
        assertTrue(PackSurfaceInjector.declares(source, "at_tangent"));
        assertTrue(source.contains("if (mc_Entity.x == 10001)"));
    }

    @Test
    void theTintIsAppliedOnceWhateverThePackReadsOfIt() {
        String vertex = PackTerrainAsEntity.texturedVertex("""
                #version 330 core
                uniform vec4 iris_ColorModulator;
                in vec4 iris_Color;
                in vec4 mc_Entity;
                out vec4 iris_vertexColor;
                out vec4 glColor;
                void main() {
                \tiris_vertexColor = iris_Color;
                \tglColor = vec4((iris_Color * iris_ColorModulator).rgb, iris_ColorModulator.a);
                }
                """);
        assertTrue(vertex.contains("glColor = vec4((vec4(1.0) * vec4(1.0)).rgb, vec4(1.0).a);"), vertex);
        assertTrue(vertex.contains("iris_vertexColor = iris_Color;"), vertex);
        assertTrue(vertex.contains("in vec4 iris_Color;"), vertex);
        assertTrue(vertex.contains("const vec4 mc_Entity"), vertex);

        String fragment = PackTerrainAsEntity.fragment(WATER_FSH.replace("* glColor;", "* iris_ColorModulator;"));
        assertTrue(fragment.contains("vec4 color = kgv_readAlbedo(texCoord) * vec4(1.0);"), fragment);
        assertTrue(fragment.contains("uniform vec4 iris_ColorModulator;"), fragment);
    }

    @Test
    void aFlashThePackMakesNothingOfIsFound() {
        assertEquals("entityColor", PackTerrainAsEntity.unreadFlash(WATER_FSH));
        assertEquals("entityColorGS",
                PackTerrainAsEntity.unreadFlash(WATER_FSH.replace("in vec4 entityColor;", "in vec4 entityColorGS;")));
    }

    @Test
    void aFlashThePackAppliesIsLeftToIt() {
        String applied = WATER_FSH.replace("\tiris_FragData0 = color;",
                "\tcolor.rgb = mix(color.rgb, entityColor.rgb, entityColor.a);\n\tiris_FragData0 = color;");
        assertNull(PackTerrainAsEntity.unreadFlash(applied));
        assertFalse(PackTerrainAsEntity.fragment(applied).contains("mix(kgv_color.rgb"));
        assertNull(PackTerrainAsEntity.unreadFlash(WATER_FSH.replace("in vec4 entityColor;\n", "")));
    }

    @Test
    void theTexturedEntityIsTintedFlashedAndCut() {
        String source = PackTerrainAsEntity.fragment(WATER_FSH);
        assertTrue(source.contains("vec4 color = kgv_readAlbedo(texCoord) * glColor;"), source);
        int tinted = source.indexOf("texture(kgv_albedo, kgv_uv) * iris_ColorModulator * iris_vertexColor;");
        int cut = source.indexOf("kgv_hole = kgv_color.a < 0.1 ? 1 : 0;");
        int flashed = source.indexOf("kgv_color.rgb = mix(kgv_color.rgb, entityColor.rgb, entityColor.a);");
        assertTrue(tinted > 0 && tinted < cut && cut < flashed, source);
        assertTrue(source.contains("void kgv_packMain() {"), source);
        assertTrue(source.contains("if (kgv_hole == 1) discard;"), source);
        // once: the pack's is renamed
        assertEquals(source.indexOf("void main()"), source.lastIndexOf("void main()"));
    }
}
