package com.lowdragmc.kilagraph.rendertype.iris;

import com.lowdragmc.kilagraph.rendertype.compiler.CompiledSurface;
import com.lowdragmc.kilagraph.rendertype.compiler.GlslType;
import com.lowdragmc.kilagraph.rendertype.compiler.ShaderStage;
import com.lowdragmc.kilagraph.rendertype.iris.PackSamplerRewriter.Role;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Puts a graph compiled for a pack's program ({@link CompiledSurface}) into one of the pack's programs, as Iris has
 * patched it: {@code #version 330} or later, Iris's attribute and uniform names, the pack's macros already expanded.
 * Pure string work with no Iris or GL types.
 *
 * <p>Vertex stage: {@code main()} starts with {@value #VERTEX_HOST}{@code ()}, which sets the graph's inputs from the
 * program's attributes and runs {@code kg_vertex()}; when the graph moves the vertex or turns its normal, the pack's
 * reads of the position / normal attribute read the graph's results instead. The pack's vertex colour and colour
 * modulator read 1: the graph sees the real vertex colour, as data, and applies {@code ColorModulator} itself. What no
 * light reaches, an unlit surface or a glow, is at full light to the pack in the same way, except in a shadow program,
 * and at its own to the graph.</p>
 *
 * <p>Fragment stage: {@code main()} starts with {@value #SURFACE_HOST}{@code ()}, which evaluates the surface once;
 * then the pack's reads of its albedo / normal-map / specular-map samplers return the surface's values, the maps
 * encoded LabPBR. A pixel the graph discards has an alpha of 0 for the pack, as a texture's hole has, and goes after
 * the pack's code: gone before it, the pixels beside it would have no derivatives left to take there. The code a shadow
 * program needs is the same, so its vertex is placed exactly where the gbuffer program places it.</p>
 *
 * <p>The graph's code goes at the end of each stage, where everything the pack declares is in scope; only forward
 * declarations and missing attribute inputs go after the header. The built-in names the graph uses
 * ({@code ModelViewMat}, {@code fog_distance}, ...) are {@code #define}d onto Iris's uniforms, our own uniforms and
 * renamed copies of the includes for the graph's code alone, so nothing of the pack's can collide with them.</p>
 */
public final class PackSurfaceInjector {

    public static final String VERTEX_HOST = "kg_vertexHost";
    public static final String SURFACE_HOST = "kg_surfaceHost";
    public static final String HOST_POSITION = "kg_hostPosition";
    public static final String HOST_NORMAL = "kg_hostNormal";
    /** What the pack's texture reads call instead, by role. */
    public static final Map<Role, String> READS = readFunctions();
    /** Starts the forward declarations a variant adds after the header. */
    public static final String MARKER = "// KilaGraph surface";

    /** The program attribute each vertex input of a surface is set from, by vertex element attribute name. */
    private static final Map<String, Attribute> ATTRIBUTES = Map.of(
            "Position", new Attribute("iris_Position", "vec3"),
            "Color", new Attribute("iris_Color", "vec4"),
            "UV0", new Attribute("iris_UV0", "vec2"),
            "UV1", new Attribute("iris_UV1", "ivec2"),
            "UV2", new Attribute("iris_UV2", "ivec2"),
            "Normal", new Attribute("iris_Normal", "vec3"),
            "Tangent", new Attribute("at_tangent", "vec4"));
    /** Set for a pixel the graph discards. */
    private static final String CUT = "kgv_cut";
    /** The pack's {@code main()}, where one of ours calls it. */
    static final String PACK_MAIN = "kgv_packMain";
    private static final String INCLUDE_PREFIX = "kgi_";
    private static final Pattern MAIN = Pattern.compile("(?m)^[ \\t]*void\\s+main\\s*\\(\\s*(?:void\\s*)?\\)\\s*\\{");
    private static final Pattern DECLARATION = Pattern.compile("^\\s*(?:layout\\s*\\([^)]*\\)\\s*)?"
            + "(?:(?:flat|smooth|noperspective|centroid|highp|mediump|lowp|const)\\s+)*"
            + "(?:in|out|uniform|attribute|varying)\\s+\\w+\\s+[^=;]*;?\\s*$");

    private record Attribute(String name, String type) {}

    /**
     * @param source        the rewritten stage
     * @param sites         texture reads redirected, per role (fragment stage only)
     * @param clones        pack functions copied to take the sampler away, as {@code "copy <- original"}
     * @param residualReads reads of the roles' samplers still left, by the call they are in (fragment stage only)
     */
    public record Result(String source, Map<Role, Integer> sites, List<String> clones,
                         Map<String, Integer> residualReads) {}

    private final CompiledSurface surface;
    private final String vertexIncludes;
    private final String fragmentIncludes;
    private final Set<String> vertexIncludeFunctions = new LinkedHashSet<>();
    private final Set<String> fragmentIncludeFunctions = new LinkedHashSet<>();

    /**
     * @param includes the source of a {@code #moj_import} path ({@code minecraft:fog.glsl}); throws if there is none
     * @throws IllegalArgumentException if no pack program can draw the surface
     */
    public PackSurfaceInjector(CompiledSurface surface, Function<String, String> includes) {
        String unsupported = unsupportedReason(surface);
        if (unsupported != null) throw new IllegalArgumentException(unsupported);
        this.surface = surface;
        this.vertexIncludes = inlineIncludes(surface.vertexIncludes(), includes, vertexIncludeFunctions);
        this.fragmentIncludes = inlineIncludes(surface.fragmentIncludes(), includes, fragmentIncludeFunctions);
    }

    /** Why no pack program can draw {@code surface}, or null if one can. */
    @Nullable
    public static String unsupportedReason(CompiledSurface surface) {
        if (!surface.stageErrors().isEmpty()) return "the graph does not compile";
        if (!surface.unsupportedBlocks().isEmpty()) return "the graph places the vertex in clip space";
        if (surface.usesSceneColor() || surface.usesSceneDepth()) return "the graph reads the scene colour or depth";
        for (String input : surface.vertexInputs().keySet()) {
            if (!ATTRIBUTES.containsKey(input.substring(CompiledSurface.INPUT_PREFIX.length()))) {
                return "a pack's program has no attribute for the graph's input " + input;
            }
        }
        for (var builtins : List.of(surface.vertexBuiltins(), surface.fragmentBuiltins())) {
            for (String name : builtins.keySet()) {
                if (PackSurfaceBuiltins.get(name) == null) return "a pack's program has no source for " + name;
            }
        }
        return null;
    }

    /** The vertex stage of a variant drawing the {@linkplain PackSurfaceOutput#SURFACE surface}, not into a shadow map. */
    public Result vertex(String patched, Set<String> attributes, boolean geometry) {
        return vertex(patched, attributes, geometry, PackSurfaceOutput.SURFACE, false);
    }

    /**
     * The vertex stage of a variant.
     *
     * @param patched    the pack program's vertex stage as Iris patched it
     * @param attributes the attributes the program's vertex format binds, by name ({@code iris_Position},
     *                   {@code at_tangent}, ...): an input the pack does not declare is declared if it is one of these
     * @param geometry   whether the program has a geometry stage, which then hands the varyings on ({@link #geometry})
     * @param output     what the pack is given as the surface
     * @param shadow     whether it is a shadow program, which reads the real light: a pack may take what is at full
     *                   light there for a lamp, and put it among the lights it traces
     * @throws IllegalArgumentException if the stage has no single {@code main()}, or the format lacks an input
     */
    public Result vertex(String patched, Set<String> attributes, boolean geometry, PackSurfaceOutput output,
                         boolean shadow) {
        String source = patched;
        if (!shadow && (!surface.settings().isLit() || output == PackSurfaceOutput.EMISSION)) {
            source = renameReads(source, "iris_UV2", "ivec2(240)");
        }
        if (surface.displacesPosition()) source = renameReads(source, "iris_Position", HOST_POSITION + "()");
        if (surface.displacesNormal()) source = renameReads(source, "iris_Normal", HOST_NORMAL + "()");
        requireInFunctions(source, List.of(HOST_POSITION, HOST_NORMAL));
        source = renameReads(source, "iris_Color", "vec4(1.0)");
        source = renameReads(source, "iris_ColorModulator", "vec4(1.0)");
        source = callAtTopOfMain(source, VERTEX_HOST + "();");

        StringBuilder header = new StringBuilder(MARKER).append('\n');
        header.append("void ").append(VERTEX_HOST).append("();\n");
        if (surface.displacesPosition()) header.append("vec3 ").append(HOST_POSITION).append("();\n");
        if (surface.displacesNormal()) header.append("vec3 ").append(HOST_NORMAL).append("();\n");
        StringBuilder inputs = new StringBuilder();
        for (var input : surface.vertexInputs().entrySet()) {
            Attribute attribute = ATTRIBUTES.get(input.getKey().substring(CompiledSurface.INPUT_PREFIX.length()));
            if (!declares(patched, attribute.name())) {
                if (!attributes.contains(attribute.name())) {
                    throw new IllegalArgumentException("the program's vertex format has no " + attribute.name());
                }
                header.append("in ").append(attribute.type()).append(' ').append(attribute.name()).append(";\n");
            }
            inputs.append("    ").append(input.getKey()).append(" = ").append(input.getValue()).append('(')
                    .append(attribute.name()).append(");\n");
        }

        StringBuilder definitions = new StringBuilder();
        List<String> defined = openDefinitions(definitions, surface.vertexBuiltins(), vertexIncludeFunctions, patched);
        if (geometry) {
            // the geometry stage takes them in as arrays and writes the fragment stage's under the graph's names
            for (var varying : surface.varyings().entrySet()) {
                definitions.append("#define ").append(varying.getKey()).append(' ')
                        .append(geometryInput(varying.getKey())).append('\n');
                definitions.append("out ").append(varying.getValue().glsl()).append(' ')
                        .append(geometryInput(varying.getKey())).append(";\n");
                defined.add(varying.getKey());
            }
        } else {
            definitions.append(surface.varyingDeclarations(ShaderStage.VERTEX));
        }
        definitions.append(vertexIncludes);
        definitions.append(surface.vertexSource());
        definitions.append("void ").append(VERTEX_HOST).append("() {\n").append(inputs)
                .append("    ").append(CompiledSurface.VERTEX_FUNCTION).append("();\n}\n");
        if (surface.displacesPosition()) {
            definitions.append("vec3 ").append(HOST_POSITION).append("() { return ")
                    .append(CompiledSurface.OUT_POSITION).append("; }\n");
        }
        if (surface.displacesNormal()) {
            definitions.append("vec3 ").append(HOST_NORMAL).append("() { return ")
                    .append(CompiledSurface.OUT_NORMAL).append("; }\n");
        }
        closeDefinitions(definitions, defined);
        return new Result(PackSamplerRewriter.inject(source, header.toString(), definitions.toString()),
                Map.of(), List.of(), Map.of());
    }

    /**
     * The geometry stage of a variant, between a {@link #vertex} built with {@code geometry} and the
     * {@link #fragment}: each vertex it emits gets the graph's varyings of the input vertex its {@code gl_Position}
     * was last set from, the first {@code [index]} in that assignment ({@code gl_in[2].gl_Position},
     * {@code offsets[i]}), or of the last such vertex when an assignment has no index.
     */
    public Result geometry(String patched) {
        BitSet comments = PackSamplerRewriter.comments(patched);
        StringBuilder source = new StringBuilder(patched.length() + 256);
        Matcher m = Pattern.compile("(?<![\\w.])(gl_Position\\s*=(?!=)\\s*)([^;]*);|(?<![\\w.])EmitVertex\\s*\\(\\s*\\)")
                .matcher(patched);
        int copied = 0;
        while (m.find()) {
            if (comments.get(m.start())) continue;
            source.append(patched, copied, m.start());
            if (m.group(1) != null) {
                String index = firstSubscript(m.group(2));
                if (index != null) {
                    source.append(m.group(1)).append(GEOMETRY_AT).append('(').append(m.group(2)).append(", int(")
                            .append(index).append("));");
                } else {
                    source.append(m.group());
                }
            } else {
                source.append(GEOMETRY_EMIT).append("()");
            }
            copied = m.end();
        }
        source.append(patched, copied, patched.length());

        StringBuilder header = new StringBuilder(MARKER).append('\n');
        StringBuilder copies = new StringBuilder();
        for (var varying : surface.varyings().entrySet()) {
            String type = varying.getValue().glsl();
            header.append("in ").append(type).append(' ').append(geometryInput(varying.getKey())).append("[];\n");
            header.append(varying.getValue().requiresFlat() ? "flat out " : "out ").append(type).append(' ')
                    .append(varying.getKey()).append(";\n");
            copies.append("    ").append(varying.getKey()).append(" = ").append(geometryInput(varying.getKey()))
                    .append("[kg_gsVertex];\n");
        }
        header.append("int kg_gsVertex = 0;\n");
        header.append("vec4 ").append(GEOMETRY_AT).append("(vec4 kgv_position, int kgv_vertex);\n");
        header.append("void ").append(GEOMETRY_EMIT).append("();\n");
        String definitions = MARKER + "\n"
                + "vec4 " + GEOMETRY_AT + "(vec4 kgv_position, int kgv_vertex) {\n"
                + "    kg_gsVertex = kgv_vertex;\n    return kgv_position;\n}\n"
                + "void " + GEOMETRY_EMIT + "() {\n" + copies + "    EmitVertex();\n}\n";
        return new Result(PackSamplerRewriter.inject(source.toString(), header.toString(), definitions),
                Map.of(), List.of(), Map.of());
    }

    private static final String GEOMETRY_AT = "kg_gsAt";
    private static final String GEOMETRY_EMIT = "kg_emitVertex";

    /** What is inside the first {@code [...]} of {@code expression}, brackets nested in it included; or null. */
    @Nullable
    static String firstSubscript(String expression) {
        int open = expression.indexOf('[');
        if (open < 0) return null;
        int depth = 0;
        for (int i = open; i < expression.length(); i++) {
            char c = expression.charAt(i);
            if (c == '[') depth++;
            else if (c == ']' && --depth == 0) {
                String index = expression.substring(open + 1, i).trim();
                return index.isEmpty() ? null : index;
            }
        }
        return null;
    }

    /** The name a varying leaves the vertex stage under when a geometry stage hands it on. */
    private static String geometryInput(String varying) {
        return varying.replaceFirst("^kg_v_", "kg_vv_");
    }

    /** The fragment stage of a variant drawing the {@linkplain PackSurfaceOutput#SURFACE surface}. */
    public Result fragment(String patched) {
        return fragment(patched, PackSurfaceOutput.SURFACE);
    }

    /** {@link #fragment(String, PackSurfaceOutput, String, boolean)} for a program that needs nothing of the two last. */
    public Result fragment(String patched, PackSurfaceOutput output) {
        return fragment(patched, output, null, false);
    }

    /**
     * The fragment stage of a variant.
     *
     * @param patched  the pack program's fragment stage as Iris patched it
     * @param output   what the pack is given as the surface
     * @param flash    the {@code vec4} of the program's to flash the surface's colour with, by its alpha
     *                 ({@link PackTerrainAsEntity#unreadFlash}), or null for none
     * @param overlaid whether the program draws a glow into a layer that hides the surface under it as far as its alpha
     *                 says ({@link PackPrograms#overlaysGlow})
     * @throws IllegalArgumentException if the stage has no single {@code main()}
     */
    public Result fragment(String patched, PackSurfaceOutput output, @Nullable String flash, boolean overlaid) {
        boolean emission = output == PackSurfaceOutput.EMISSION;
        var forwarded = PackSamplerRewriter.forwardSamplerArguments(patched, READS.keySet());
        var redirect = PackSamplerRewriter.redirect(forwarded.source(), READS);
        requireInFunctions(redirect.source(), READS.values());
        String source = renameReads(redirect.source(), "iris_ColorModulator", "vec4(1.0)");
        Map<String, Integer> residual = PackSamplerRewriter.residualReads(source, READS.keySet());
        String graph = renameReads(surface.fragmentSource(), "discard", CUT + " = true");
        // only then: a program that may discard has no early depth test
        boolean cuts = emission || !graph.equals(surface.fragmentSource());
        source = cuts ? renameMain(source, PACK_MAIN) : callAtTopOfMain(source, SURFACE_HOST + "();");

        StringBuilder header = new StringBuilder(MARKER).append('\n');
        header.append("void ").append(SURFACE_HOST).append("();\n");
        READS.values().forEach(function -> header.append(PackSamplerRewriter.forwardDeclarations(function)));

        StringBuilder definitions = new StringBuilder();
        List<String> defined = openDefinitions(definitions, surface.fragmentBuiltins(), fragmentIncludeFunctions,
                patched);
        definitions.append(fragmentIncludes);
        definitions.append(surface.varyingDeclarations(ShaderStage.FRAGMENT));
        if (cuts) definitions.append("bool ").append(CUT).append(" = false;\n");
        definitions.append(graph);
        definitions.append(CompiledSurface.STRUCT_NAME).append(" kg_s;\n");
        definitions.append("void ").append(SURFACE_HOST).append("() {\n    kg_s = ")
                .append(CompiledSurface.SURFACE_FUNCTION).append("();\n");
        if (output != PackSurfaceOutput.SURFACE) {
            definitions.append("    vec3 kgv_glow = max(kg_s.emissionColor, vec3(0.0));\n")
                    .append("    float kgv_strength = max(kgv_glow.r, max(kgv_glow.g, kgv_glow.b));\n");
        }
        if (emission) {
            // black adds nothing to the colour, but a pack writes its other buffers for every pixel drawn
            definitions.append("    if (kgv_strength < 1.0 / 512.0) ").append(CUT).append(" = true;\n");
            // a glow hides nothing, but a pack drops what is under vanilla's cutout alpha of 0.1
            if (overlaid) definitions.append("    kg_s.alpha = min(kg_s.alpha, 0.11);\n");
        } else if (output == PackSurfaceOutput.SURFACE_AND_EMISSION) {
            // LabPBR's strength is a linear one, a colour is not; near black the glow has no hue left to give
            definitions.append("    float kgv_share = ").append(surface.setsEmissiveness()
                            ? "sqrt(clamp(kg_s.emission, 0.0, 1.0)) * min(kgv_strength * 32.0, 1.0)"
                            : "min(kgv_strength, 1.0)").append(";\n");
            // it glows in the albedo's colour, so that turns into the glow's well before all of it glows: what is left
            // of a white one would glow white
            definitions.append("    kg_s.albedo = mix(kg_s.albedo, kgv_glow / max(kgv_strength, 1.0e-4), ")
                    .append("kgv_share * (2.0 - kgv_share));\n");
            if (!surface.setsEmissiveness()) definitions.append("    kg_s.emission = kgv_share * kgv_share;\n");
        }
        if (flash != null) definitions.append(PackTerrainAsEntity.flashed("kg_s.albedo", flash));
        if (cuts) definitions.append("    if (").append(CUT).append(") kg_s.alpha = 0.0;\n");
        definitions.append("}\n");
        definitions.append("vec4 ").append(READS.get(Role.ALBEDO)).append("(vec2 kgv_uv) {\n")
                .append("    return vec4(kg_s.").append(emission ? "emissionColor" : "albedo")
                .append(", kg_s.alpha);\n}\n");
        // LabPBR: normal xy in 0..1 with AO and height; smoothness, F0 (metal = 255), porosity or SSS, emission < 255
        definitions.append("vec4 ").append(READS.get(Role.NORMALS)).append("(vec2 kgv_uv) {\n")
                .append("    return vec4(normalize(kg_s.normal).xy * 0.5 + 0.5, kg_s.ao, kg_s.height);\n}\n");
        definitions.append("vec4 ").append(READS.get(Role.SPECULAR)).append("(vec2 kgv_uv) {\n")
                .append("    float kgv_b = kg_s.sss > 0.0 ? (65.0 + clamp(kg_s.sss, 0.0, 1.0) * 190.0) / 255.0\n")
                .append("            : clamp(kg_s.porosity, 0.0, 1.0) * (64.0 / 255.0);\n")
                .append("    float kgv_gloss = clamp(kg_s.smoothness, 0.0, 1.0);\n")
                // none at all reads as no specular map does, which packs older than LabPBR tell by a green of 0
                .append("    float kgv_f0 = kg_s.metallic >= 0.5 ? 1.0 : min(kgv_gloss, 0.04);\n")
                .append("    return vec4(kgv_gloss, kgv_f0, kgv_b,\n")
                .append("            min(clamp(kg_s.emission, 0.0, 1.0), 254.0 / 255.0));\n}\n");
        READS.values().forEach(function -> definitions.append(PackSamplerRewriter.argumentOverloads(function)));
        closeDefinitions(definitions, defined);
        if (cuts) {
            definitions.append("void main() {\n    ").append(SURFACE_HOST).append("();\n    ").append(PACK_MAIN)
                    .append("();\n    if (").append(CUT).append(") discard;\n}\n");
        }
        return new Result(PackSamplerRewriter.inject(source, header.toString(), definitions.toString()),
                redirect.sites(), forwarded.clones(), residual);
    }

    // ---- definitions ---------------------------------------------------------------------------

    /**
     * Opens a stage's definitions: the {@code #define}s that point the graph's built-in and include function names at
     * their sources, and the uniforms those need that {@code patched} does not declare. Returns the defined names.
     */
    private static List<String> openDefinitions(StringBuilder sb, Map<String, GlslType> builtins,
                                                Set<String> includeFunctions, String patched) {
        sb.append(MARKER).append('\n');
        List<String> defined = new ArrayList<>();
        StringBuilder uniforms = new StringBuilder();
        Set<String> declared = new HashSet<>();
        for (String name : builtins.keySet()) {
            var builtin = PackSurfaceBuiltins.get(name);
            if (builtin == null) throw new IllegalArgumentException("a pack's program has no source for " + name);
            if (builtin.renamed()) {
                sb.append("#define ").append(name).append(' ').append(builtin.glsl()).append('\n');
                defined.add(name);
            }
            boolean needsDeclaration = switch (builtin.source()) {
                case IRIS -> !declaresUniform(patched, builtin.glsl());
                case BOUND -> true;
                case CONSTANT -> false;
            };
            if (needsDeclaration && declared.add(builtin.glsl())) {
                uniforms.append("uniform ").append(builtin.type().glsl()).append(' ').append(builtin.glsl())
                        .append(";\n");
            }
        }
        for (String function : includeFunctions) {
            sb.append("#define ").append(function).append(' ').append(INCLUDE_PREFIX).append(function).append('\n');
            defined.add(function);
        }
        sb.append(uniforms);
        return defined;
    }

    private static void closeDefinitions(StringBuilder sb, List<String> defined) {
        for (String name : defined) sb.append("#undef ").append(name).append('\n');
    }

    /**
     * The includes' code, each once, without {@code #version} lines and with nested imports inlined in place.
     * Collects the functions they define into {@code functions}.
     */
    private static String inlineIncludes(List<String> paths, Function<String, String> includes,
                                         Set<String> functions) {
        StringBuilder sb = new StringBuilder();
        Set<String> seen = new HashSet<>();
        for (String path : paths) inline(path, includes, seen, sb);
        functions.addAll(PackSamplerRewriter.definedFunctions(sb.toString()));
        return sb.toString();
    }

    private static final Pattern IMPORT = Pattern.compile("^\\s*#\\s*moj_import\\s*<([^>]+)>");

    private static void inline(String path, Function<String, String> includes, Set<String> seen, StringBuilder sb) {
        if (!seen.add(path)) return;
        String source = includes.apply(path);
        for (String line : source.split("\\R", -1)) {
            if (line.trim().startsWith("#version")) continue;
            Matcher m = IMPORT.matcher(line);
            if (m.find()) {
                inline(m.group(1), includes, seen, sb);
                continue;
            }
            sb.append(line).append('\n');
        }
    }

    // ---- pack source edits ---------------------------------------------------------------------

    /** Inserts {@code statement} as the first statement of the stage's {@code main()}. */
    static String callAtTopOfMain(String source, String statement) {
        int at = mainOf(source).end();
        return source.substring(0, at) + "\n\t" + statement + source.substring(at);
    }

    /** Gives the stage's {@code main()} another name, for one of ours to call it by. */
    static String renameMain(String source, String name) {
        MatchResult main = mainOf(source);
        return source.substring(0, main.start()) + "void " + name + "() {" + source.substring(main.end());
    }

    /** Where the stage's {@code main()} is defined, up to its opening brace. */
    private static MatchResult mainOf(String source) {
        BitSet comments = PackSamplerRewriter.comments(source);
        Matcher m = MAIN.matcher(source);
        MatchResult main = null;
        while (m.find()) {
            if (comments.get(m.start())) continue;
            if (main != null) throw new IllegalArgumentException("the stage defines main() more than once");
            main = m.toMatchResult();
        }
        if (main == null) throw new IllegalArgumentException("the stage has no main()");
        return main;
    }

    /**
     * Replaces each read of {@code identifier} with {@code replacement}: every use but its declarations and comments.
     */
    static String renameReads(String source, String identifier, String replacement) {
        Matcher m = Pattern.compile("(?<![\\w.])" + Pattern.quote(identifier) + "(?!\\w)").matcher(source);
        BitSet comments = null;
        StringBuilder out = null;
        int copied = 0;
        while (m.find()) {
            if (comments == null) comments = PackSamplerRewriter.comments(source);
            if (comments.get(m.start()) || onDeclarationLine(source, m.start())) continue;
            if (out == null) out = new StringBuilder(source.length() + 64);
            out.append(source, copied, m.start()).append(replacement);
            copied = m.end();
        }
        if (out == null) return source;
        return out.append(source, copied, source.length()).toString();
    }

    /** The graph is evaluated as {@code main()} starts: a global initialized with what it gives would get nothing. */
    private static void requireInFunctions(String source, Collection<String> functions) {
        if (PackSamplerRewriter.callsAtFileScope(source, functions)) {
            throw new IllegalArgumentException("the program initializes a global with what the graph stands in for");
        }
    }

    private static boolean onDeclarationLine(String source, int at) {
        int start = source.lastIndexOf('\n', at - 1) + 1;
        int end = source.indexOf('\n', at);
        String line = source.substring(start, end < 0 ? source.length() : end);
        return DECLARATION.matcher(line).matches();
    }

    /** Whether {@code source} declares an input attribute {@code name}. */
    static boolean declares(String source, String name) {
        return Pattern.compile("(?m)^\\s*(?:layout\\s*\\([^)]*\\)\\s*)?(?:in|attribute)\\s+\\w+\\s+"
                + Pattern.quote(name) + "\\s*;").matcher(source).find();
    }

    /** Whether {@code source} declares a uniform {@code name}. */
    static boolean declaresUniform(String source, String name) {
        return Pattern.compile("(?m)^\\s*(?:layout\\s*\\([^)]*\\)\\s*)?uniform\\s+\\w+\\s+(?:[^;]*,\\s*)?"
                + Pattern.quote(name) + "\\s*[,;\\[]").matcher(source).find();
    }

    private static Map<Role, String> readFunctions() {
        Map<Role, String> reads = new EnumMap<>(Role.class);
        reads.put(Role.ALBEDO, "kg_readAlbedo");
        reads.put(Role.NORMALS, "kg_readNormals");
        reads.put(Role.SPECULAR, "kg_readSpecular");
        return Collections.unmodifiableMap(reads);
    }
}
