package com.lowdragmc.kilagraph.rendertype;

import com.lowdragmc.kilagraph.rendertype.RenderTypeGraph.Settings;
import com.lowdragmc.kilagraph.rendertype.RenderTypeGraph.Settings.VertexFormatMode;
import com.lowdragmc.kilagraph.rendertype.format.VertexFormatPresets;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SettingsShaderPackTest {

    @Test
    void packsDrawOnlyTheEntityFormatAsTrianglesOrQuads() {
        Settings defaults = Settings.defaults();
        assertTrue(defaults.drawableByShaderPacks());
        for (VertexFormatMode mode : List.of(VertexFormatMode.QUADS, VertexFormatMode.TRIANGLES)) {
            assertTrue(withFormat(defaults, VertexFormatPresets.ENTITY, mode).drawableByShaderPacks(), mode.name());
        }
        // Iris leaves the tangent and middle texture coordinate of a strip unfilled; a pack's entity program does not
        // widen lines the way the line program does
        for (VertexFormatMode mode : List.of(VertexFormatMode.TRIANGLE_STRIP, VertexFormatMode.LINES,
                VertexFormatMode.LINE_STRIP)) {
            Settings settings = withFormat(defaults, VertexFormatPresets.ENTITY, mode);
            assertFalse(settings.drawableByShaderPacks(), mode.name());
            assertTrue(settings.hasEntityVertexFormat(), mode.name());
        }
        // the pack's entity programs bind the entity format's attributes in its order
        assertFalse(withFormat(defaults, VertexFormatPresets.BLOCK, VertexFormatMode.QUADS).hasEntityVertexFormat());
        assertFalse(withFormat(defaults, VertexFormatPresets.BLOCK, VertexFormatMode.QUADS).drawableByShaderPacks());
        assertFalse(withFormat(defaults, VertexFormatPresets.POSITION_COLOR_TEX, VertexFormatMode.QUADS)
                .drawableByShaderPacks());
        assertFalse(withFormat(defaults, List.of("position", "color", "uv0", "uv1", "uv2"), VertexFormatMode.QUADS)
                .drawableByShaderPacks());
        // the order the elements are listed in does not matter: the settings sort them
        assertTrue(withFormat(defaults, List.of("normal", "uv2", "uv1", "uv0", "color", "position"),
                VertexFormatMode.TRIANGLES).drawableByShaderPacks());
    }

    private static Settings withFormat(Settings s, List<String> elements, VertexFormatMode mode) {
        return new Settings(elements, mode, s.blend(), s.depthTest(), s.depthWrite(), s.cull(), s.outputTarget(),
                s.affectsOutline(), s.sortOnUpload(), s.shadingModel());
    }
}
