package com.lowdragmc.kilagraph.rendertype.iris;

import com.lowdragmc.kilagraph.rendertype.iris.PackSamplerRewriter.Role;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What a pack's program for blocks lacks to draw an entity, put into it as Iris has patched it for an entity's
 * vertices ({@link PackProgramKey#WATER_AS_ENTITY}). Pure string work with no Iris or GL types.
 *
 * <ul>
 *     <li>The block a vertex is of, which an entity's vertices do not say: one the pack does not list, as a block of
 *         a mod's is to it.</li>
 *     <li>The colour an entity is flashed with as it is hurt, which only a pack's entity programs apply, though Iris
 *         hands it to every program with an entity's vertices.</li>
 *     <li>The entity's own tint. A program for water may leave the vertices' colour unread, or read only parts of it:
 *         what else than the biome's blue would it hold.</li>
 * </ul>
 */
final class PackTerrainAsEntity {

    /** What the attributes of a block's vertices are where there is no block. */
    private static final Map<String, String> NO_BLOCK = Map.of(
            "mc_Entity", "vec4(-1.0, -1.0, 0.0, 1.0)",
            "at_midBlock", "vec4(0.0)");
    private static final String ALBEDO = "kgv_readAlbedo";
    private static final String ALBEDO_SAMPLER = "kgv_albedo";
    /** Whether the texture has a hole at the pixel, or -1 before the pack has read it. */
    private static final String HOLE = "kgv_hole";
    private static final String WHITE = "vec4(1.0)";

    private PackTerrainAsEntity() {}

    /** The vertex stage, told of no block. */
    static String vertex(String patched) {
        String source = patched;
        for (var attribute : NO_BLOCK.entrySet()) {
            Matcher m = Pattern.compile("(?m)^[ \\t]*(?:layout\\s*\\([^)]*\\)\\s*)?in\\s+(\\w+)\\s+"
                    + attribute.getKey() + "\\s*;").matcher(source);
            // a constant of the type the pack reads it as, which a vec4 converts to
            source = m.replaceAll(declared -> "const " + declared.group(1) + ' ' + attribute.getKey() + " = "
                    + declared.group(1) + '(' + attribute.getValue() + ");");
        }
        return source;
    }

    /**
     * The colour the entity is flashed with, a {@code vec4} the fragment stage {@code patched} takes in, when it makes
     * nothing of it; null when it applies it, or is handed none.
     */
    @Nullable
    static String unreadFlash(String patched) {
        String name = varying(patched, "entityColor");
        return name != null && PackSurfaceInjector.renameReads(patched, name, "").equals(patched) ? name : null;
    }

    /**
     * The vertex stage for a surface that is no graph's: the pack reads a white tint, {@link #fragment} applies the
     * real one. What Iris hands the fragment stage of the vertices' colour stays.
     */
    static String texturedVertex(String patched) {
        String source = PackSurfaceInjector.renameReads(vertex(patched), "iris_Color", WHITE);
        source = PackSurfaceInjector.renameReads(source, "iris_ColorModulator", WHITE);
        return Pattern.compile("(iris_vertexColor\\s*=\\s*)" + Pattern.quote(WHITE)).matcher(source)
                .replaceAll("$1iris_Color");
    }

    /**
     * The fragment stage drawing with the texture bound as the pack's own programs do, for a surface that is no
     * graph's: tinted, flashed, and cut where vanilla's see-through entities are, below a tenth. The pack's water has
     * no texture with holes in it, and would shine in them.
     */
    static String fragment(String patched) {
        Map<Role, String> reads = Map.of(Role.ALBEDO, ALBEDO);
        String source = PackSamplerRewriter.redirect(
                PackSamplerRewriter.forwardSamplerArguments(patched, reads.keySet()).source(), reads).source();
        source = PackSurfaceInjector.renameReads(source, "iris_ColorModulator", WHITE);
        source = PackSurfaceInjector.renameMain(source, PackSurfaceInjector.PACK_MAIN);
        String vertexColor = varying(patched, "iris_vertexColor");
        String flash = unreadFlash(patched);
        String declarations = PackSurfaceInjector.MARKER + "\n"
                // Iris does not know this one, so it stays on unit 0, where Iris binds the albedo
                + "uniform sampler2D " + ALBEDO_SAMPLER + ";\n"
                + PackSamplerRewriter.forwardDeclarations(ALBEDO);
        String definitions = "int " + HOLE + " = -1;\n"
                + "vec4 " + ALBEDO + "(vec2 kgv_uv) {\n"
                + "    vec4 kgv_color = texture(" + ALBEDO_SAMPLER + ", kgv_uv) * iris_ColorModulator"
                + (vertexColor == null ? "" : " * " + vertexColor) + ";\n"
                // by the first read: a later one may be of an average, or a step of a parallax
                + "    if (" + HOLE + " < 0) " + HOLE + " = kgv_color.a < 0.1 ? 1 : 0;\n"
                + (flash == null ? "" : flashed("kgv_color.rgb", flash))
                + "    return kgv_color;\n}\n"
                + PackSamplerRewriter.argumentOverloads(ALBEDO)
                + "void main() {\n    " + PackSurfaceInjector.PACK_MAIN + "();\n    if (" + HOLE + " == 1) discard;\n}\n";
        return PackSamplerRewriter.inject(source, declarations, definitions);
    }

    /** The statement that flashes {@code color} with {@code flash}, as packs do their entities. */
    static String flashed(String color, String flash) {
        return "    " + color + " = mix(" + color + ", " + flash + ".rgb, " + flash + ".a);\n";
    }

    /** The name the fragment stage takes {@code name} in by: Iris's own for what a stage in between handed on. */
    @Nullable
    private static String varying(String patched, String name) {
        for (String suffix : List.of("", "GS", "TES")) {
            if (PackSurfaceInjector.declares(patched, name + suffix)) return name + suffix;
        }
        return null;
    }
}
