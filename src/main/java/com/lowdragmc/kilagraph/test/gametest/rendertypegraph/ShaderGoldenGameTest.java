package com.lowdragmc.kilagraph.test.gametest.rendertypegraph;

import com.lowdragmc.kilagraph.graph.util.INodeDescription;
import com.lowdragmc.kilagraph.rendertype.RenderTypeGraph;
import com.lowdragmc.kilagraph.rendertype.compiler.CompiledShaderGraph;
import com.lowdragmc.kilagraph.rendertype.compiler.CurveGlsl;
import com.lowdragmc.kilagraph.rendertype.compiler.FogGlsl;
import com.lowdragmc.kilagraph.rendertype.compiler.GradientGlsl;
import com.lowdragmc.kilagraph.rendertype.compiler.InjectionSnippet;
import com.lowdragmc.kilagraph.rendertype.compiler.LightGlsl;
import com.lowdragmc.kilagraph.rendertype.compiler.ShaderGraphCompiler;
import com.lowdragmc.kilagraph.rendertype.compiler.StageError;
import com.lowdragmc.kilagraph.rendertype.nodes.fragment.FragmentEmissionBlock;
import com.lowdragmc.kilagraph.rendertype.nodes.vertex.VertexModelPositionBlock;
import com.lowdragmc.kilagraph.rendertype.runtime.ShaderUniformBlock;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.node.BlockNode;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.node.ContextNode;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.node.Node;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.node.NodeAttribute;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.ICustomNodeModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.NodeModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.NodeOption;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.PortModel;
import com.mojang.logging.LogUtils;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.ByteTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.FloatTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import com.lowdragmc.kilagraph.test.gametest.KGGameTests;
import net.minecraft.core.Holder;
import net.minecraft.gametest.framework.TestData;
import net.minecraft.gametest.framework.TestEnvironmentDefinition;
import net.neoforged.neoforge.event.RegisterGameTestsEvent;

import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.addBlock;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.addNode;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.setOption;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.wire;

/**
 * The GLSL every shader node produced in {@link #RELEASE}, the release before the camera-relative position
 * space and the tiled world position node.
 *
 * <p>The fixture was written by that release's code ({@code -Dkilagraph.golden.capture=true}): every
 * node, under every combination of its choice and boolean options, each output wired once into the
 * fragment emission and once into the vertex position. Each stored case is rebuilt from its stored
 * node id, options and port — new options and nodes are not in it — and its vertex and fragment GLSL,
 * the uniform blocks its pipeline binds, the snippet an Iris shaderpack is given and its stage errors must come out byte for byte as
 * they did. Each node's pins under each combination are kept too, so a pin added to an old node fails even
 * where the old outputs' GLSL is unchanged.</p>
 */
public final class ShaderGoldenGameTest {
    private static final String NODES_COMPILE_AS_BEFORE = "shader_golden_nodes_compile_as_before";

    public static void registerFunctions() {
        KGGameTests.registerFunction(NODES_COMPILE_AS_BEFORE, ShaderGoldenGameTest::nodesCompileAsBefore);
    }

    public static void register(RegisterGameTestsEvent event, Holder<TestEnvironmentDefinition<?>> environment) {
        KGGameTests.registerFunctionTest(event, NODES_COMPILE_AS_BEFORE, KGGameTests.functionKey(NODES_COMPILE_AS_BEFORE),
                KGGameTests.defaultTestData(environment, 2400));
    }

    private static final Logger LOGGER = LogUtils.getLogger();
    /** The release whose code wrote the fixture. Every Minecraft version generates its own GLSL, so each branch
     *  keeps a fixture of its own last release. */
    private static final String RELEASE = "v26_1_0_18";
    private static final String FILE = "shader_glsl_" + RELEASE + ".nbt";
    /** Past this many option combinations a node is varied one option at a time instead. */
    private static final int MAX_COMBOS = 128;
    private static final String FRAGMENT = "fsh";
    private static final String VERTEX = "vsh";
    /** A node uid, raw or as an identifier; the underscores before it too, since an identifier made from
     *  a uid that starts with a digit gets an extra one ({@code kg_expr__1f3a…} but {@code kg_expr_af3a…}). */
    private static final Pattern UID = Pattern.compile(
            "_*[0-9a-f]{8}[_-][0-9a-f]{4}[_-][0-9a-f]{4}[_-][0-9a-f]{4}[_-][0-9a-f]{12}");

    private ShaderGoldenGameTest() {
    }

    public static void nodesCompileAsBefore(GameTestHelper helper) {
        Path file = goldenDir().resolve(FILE);
        if (capturing()) {
            List<String> problems = new ArrayList<>();
            CompoundTag captured = capture(problems);
            if (!problems.isEmpty()) {
                report(helper, problems, "captured cases (not written)");
                return;
            }
            write(helper, file, captured);
            helper.succeed();
            return;
        }
        CompoundTag golden = read(helper, file);
        if (golden == null) return;
        Map<String, Class<? extends Node>> byId = nodesById();
        ListTag cases = golden.getListOrEmpty("cases");
        List<String> failures = new ArrayList<>();
        int compiled = 0;
        Set<String> compiledNodes = new HashSet<>();
        for (int i = 0; i < cases.size(); i++) {
            CompoundTag c = cases.getCompoundOrEmpty(i);
            if (c.getCompoundOrEmpty("result").contains("fsh")) {
                compiled++;
                compiledNodes.add(c.getStringOr("node", ""));
            }
            Class<? extends Node> cls = byId.get(c.getStringOr("node", ""));
            if (cls == null) {
                failures.add(c.getStringOr("node", "") + ": node is gone");
                continue;
            }
            CompoundTag actual = compileCase(cls, c.getCompoundOrEmpty("options"), c.getStringOr("port", ""), c.getStringOr("target", ""));
            CompoundTag expected = corrected(c.getCompoundOrEmpty("result"));
            if (!expected.equals(actual)) failures.add(caseName(c) + ": " + firstDifference(expected, actual));
        }
        // a fixture of mostly incompatible or failed cases would compare nothing
        if (compiled < 500 || compiledNodes.size() < 100) {
            failures.add("only " + compiled + " compiled cases over " + compiledNodes.size() + " nodes in " + file);
        }
        if (!compiledNodes.containsAll(List.of("rt_position", "rt_transform", "rt_camera", "rt_globals_ubo"))) {
            failures.add("the position and camera nodes are missing from " + file + ": " + compiledNodes);
        }
        // every pin of every node, in order: an output added to an old node shows up here even when the GLSL of
        // the old outputs does not change
        ListTag pins = golden.getListOrEmpty("ports");
        for (int i = 0; i < pins.size(); i++) {
            CompoundTag p = pins.getCompoundOrEmpty(i);
            Class<? extends Node> cls = byId.get(p.getStringOr("node", ""));
            if (cls == null) continue;
            String actual = ports(cls, p.getCompoundOrEmpty("options"));
            if (!p.getStringOr("ports", "").equals(actual)) {
                failures.add(p.getStringOr("node", "") + " " + p.getCompoundOrEmpty("options") + ": pins were\n"
                        + p.getStringOr("ports", "") + "now\n" + actual);
            }
        }
        if (pins.size() < 100) failures.add("only " + pins.size() + " pin lists in " + file);
        LOGGER.info("[KGGolden] shader: {} cases, {} compiled over {} nodes", cases.size(), compiled, compiledNodes.size());
        report(helper, failures, cases.size() + " cases");
    }

    private static final Map<String, List<String>> INCLUDED = Map.of(
            "fog.glsl", List.of(FogGlsl.FN_LINEAR_FOG_VALUE, FogGlsl.FN_TOTAL_FOG_VALUE, FogGlsl.FN_APPLY_FOG,
                    FogGlsl.FN_FOG_SPHERICAL_DISTANCE, FogGlsl.FN_FOG_CYLINDRICAL_DISTANCE),
            "light.glsl", List.of(LightGlsl.FN_COMPUTE_LIGHT, LightGlsl.FN_MIX_LIGHT_SEPARATE, LightGlsl.FN_MIX_LIGHT));

    /**
     * The two things the release got wrong, both GLSL that did not compile. Its shaderpack snippets used the gradient
     * and curve structs in places without declaring them, and a stage importing {@code fog.glsl} or {@code light.glsl}
     * could define that include's functions a second time.
     */
    private static CompoundTag corrected(CompoundTag result) {
        String injection = result.getStringOr("injection", "");
        for (var struct : Map.of("KG_Gradient", GradientGlsl.STRUCT, "KG_Curve", CurveGlsl.STRUCT).entrySet()) {
            if (injection.contains(struct.getKey()) && !injection.contains("struct " + struct.getKey())) {
                injection = struct.getValue() + "\n" + injection;
            }
        }
        CompoundTag out = result.copy();
        if (result.contains("injection")) out.putString("injection", injection);
        for (String stage : List.of("vsh", "fsh")) {
            String source = result.getStringOr(stage, "");
            for (var include : INCLUDED.entrySet()) {
                if (!source.contains("#moj_import <minecraft:" + include.getKey() + ">")) continue;
                for (String fn : include.getValue()) source = source.replace(fn + "\n", "");
                out.putString(stage, source);
            }
        }
        return out;
    }

    // ---- capture

    private static CompoundTag capture(List<String> problems) {
        ListTag cases = new ListTag();
        ListTag pins = new ListTag();
        for (var entry : nodesById().entrySet()) {
            Class<? extends Node> cls = entry.getValue();
            for (CompoundTag options : optionCombinations(cls)) {
                CompoundTag p = new CompoundTag();
                p.putString("node", entry.getKey());
                p.put("options", options);
                p.putString("ports", ports(cls, options));
                pins.add(p);
                for (String port : outputPorts(cls, options)) {
                    for (String target : List.of(FRAGMENT, VERTEX)) {
                        CompoundTag result = compileCase(cls, options, port, target);
                        // a fixture is only worth keeping if the compiler is deterministic for it
                        CompoundTag again = compileCase(cls, options, port, target);
                        CompoundTag c = new CompoundTag();
                        c.putString("node", entry.getKey());
                        c.put("options", options);
                        c.putString("port", port);
                        c.putString("target", target);
                        c.put("result", result);
                        if (!result.equals(again)) {
                            problems.add(caseName(c) + " is not deterministic: " + firstDifference(result, again));
                        }
                        cases.add(c);
                    }
                }
            }
        }
        CompoundTag root = new CompoundTag();
        root.put("cases", cases);
        root.put("ports", pins);
        return root;
    }

    /** The node's pins but its options', in display order, each with its type. */
    private static String ports(Class<? extends Node> cls, CompoundTag options) {
        NodeModel model = addNode(new RenderTypeGraph(), cls);
        applyOptions(model, options);
        StringBuilder sb = new StringBuilder();
        for (PortModel p : model.getInputsByDisplayOrder()) {
            if (p.getPortId().startsWith(NodeOption.PORT_ID_PREFIX)) continue;
            sb.append("in ").append(p.getPortId()).append(' ').append(p.getDataTypeHandle().getIdentification()).append('\n');
        }
        for (PortModel p : model.getOutputsByDisplayOrder()) {
            sb.append("out ").append(p.getPortId()).append(' ').append(p.getDataTypeHandle().getIdentification()).append('\n');
        }
        return sb.toString();
    }

    /** Every combination of the node's choice and boolean options; other options keep their default. */
    private static List<CompoundTag> optionCombinations(Class<? extends Node> cls) {
        NodeModel model = addNode(new RenderTypeGraph(), cls);
        Node node = model instanceof ICustomNodeModel custom ? custom.getNode() : null;
        Map<String, List<Tag>> axes = new LinkedHashMap<>();
        for (NodeOption o : model.getNodeOptions()) {
            Tag def = toTag(optionValue(model, o));
            List<Tag> axis = new ArrayList<>();
            List<String> choices = node instanceof INodeDescription d ? d.optionChoices(o.id) : List.of();
            if (!choices.isEmpty()) {
                for (String choice : choices) axis.add(StringTag.valueOf(choice));
            } else if (def instanceof ByteTag) {
                axis.add(ByteTag.ZERO);
                axis.add(ByteTag.ONE);
            } else if (def != null) {
                axis.add(def);
            }
            if (!axis.isEmpty()) axes.put(o.id, axis);
        }
        long product = 1;
        for (List<Tag> axis : axes.values()) product *= axis.size();
        List<CompoundTag> out = new ArrayList<>();
        if (product <= MAX_COMBOS) {
            out.add(new CompoundTag());
            for (var axis : axes.entrySet()) {
                List<CompoundTag> next = new ArrayList<>();
                for (CompoundTag partial : out) {
                    for (Tag value : axis.getValue()) {
                        CompoundTag c = partial.copy();
                        c.put(axis.getKey(), value.copy());
                        next.add(c);
                    }
                }
                out = next;
            }
            return out;
        }
        CompoundTag defaults = new CompoundTag();
        for (var axis : axes.entrySet()) defaults.put(axis.getKey(), axis.getValue().get(0).copy());
        out.add(defaults);
        for (var axis : axes.entrySet()) {
            for (Tag value : axis.getValue().subList(1, axis.getValue().size())) {
                CompoundTag c = defaults.copy();
                c.put(axis.getKey(), value.copy());
                out.add(c);
            }
        }
        return out;
    }

    private static List<String> outputPorts(Class<? extends Node> cls, CompoundTag options) {
        NodeModel model = addNode(new RenderTypeGraph(), cls);
        applyOptions(model, options);
        List<String> ids = new ArrayList<>();
        for (PortModel p : model.getOutputsByDisplayOrder()) ids.add(p.getPortId());
        return ids;
    }

    // ---- one case

    private static CompoundTag compileCase(Class<? extends Node> cls, CompoundTag options, String port, String target) {
        CompoundTag r = new CompoundTag();
        try {
            RenderTypeGraph graph = new RenderTypeGraph();
            boolean vertex = VERTEX.equals(target);
            NodeModel sink = vertex
                    ? addBlock(graph, graph.getVertexStageModel(), VertexModelPositionBlock.class)
                    : addBlock(graph, graph.getFragmentStageModel(), FragmentEmissionBlock.class);
            PortModel in = sink.getInputsById().get(vertex ? "position" : "color");
            NodeModel node = addNode(graph, cls);
            applyOptions(node, options);
            PortModel out = node.getOutputsById().get(port);
            if (out == null) {
                r.putString("missing", port);
                return r;
            }
            if (!graph.graphModel.isCompatiblePort(out, in)) {
                r.putString("incompatible", out.getDataTypeHandle().getIdentification());
                return r;
            }
            wire(graph, in, out);
            CompiledShaderGraph c = new ShaderGraphCompiler(graph).compile();
            Map<String, String> fields = new LinkedHashMap<>();
            fields.put("vsh", c.vertexSource());
            fields.put("fsh", c.fragmentSource());
            // what the pipeline declares and the material binds
            fields.put("blocks", "minecraft=" + c.builtinUniforms() + " kilagraph="
                    + c.uniformBlocks().stream().map(ShaderUniformBlock::uboName).sorted().toList());
            fields.put("injection", injection(c.injectionSnippet()));
            fields.put("stageErrors", c.stageErrors().stream().map(StageError::message).sorted().toList().toString());
            fields.put("settings", String.valueOf(c.settings()));
            fields.put("fields", c.layout().fields().toString() + c.layout().samplers());
            fields.put("samplerDefaults", c.samplerDefaults().toString());
            fields.put("flags", "overlay=" + c.usesOverlay() + " lightmap=" + c.usesLightmap()
                    + " sceneColor=" + c.usesSceneColor() + " sceneDepth=" + c.usesSceneDepth()
                    + " tangentDegraded=" + c.tangentBasisDegraded() + " missing=" + c.missingAttributes());
            // node uids are fresh each build and show up in names like kg_tex_<uid>: number them in order
            Map<String, String> uids = new LinkedHashMap<>();
            fields.forEach((k, v) -> r.putString(k, numberUids(v, uids)));
        } catch (Exception e) {
            r.putString("exception", e.getClass().getName());
        }
        return r;
    }

    /** What an Iris shaderpack's entity program is given, or none when the graph can't run there. */
    private static String injection(InjectionSnippet snippet) {
        if (snippet == null) return "none";
        return String.join("\n", snippet.declarationUnits()) + "\n--functions\n" + String.join("\n", snippet.functions())
                + "\n--body\n" + snippet.body() + "\n--args\n" + snippet.surfaceArgs()
                + "\n--vertex\n" + String.join("\n", snippet.vertexFunctions())
                + "\n" + snippet.vertexPositionBody() + "\n" + snippet.vertexPositionExpr()
                + "\n" + snippet.vertexNormalBody() + "\n" + snippet.vertexNormalExpr()
                + "\n--flags geometry=" + snippet.usesGeometry() + " sceneDepth=" + snippet.usesSceneDepth()
                + " samplers=" + snippet.samplerDefaults()
                + " blocks=" + snippet.uniformBlocks().stream().map(ShaderUniformBlock::uboName).sorted().toList();
    }

    private static String numberUids(String text, Map<String, String> uids) {
        Matcher m = UID.matcher(text);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String raw = m.group();
            String key = raw.replaceFirst("^_+", "").replace('-', '_');
            String id = uids.computeIfAbsent(key, k -> "uid" + uids.size());
            m.appendReplacement(sb, raw.startsWith("_") ? "_" + id : id);
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static void applyOptions(NodeModel model, CompoundTag options) {
        for (String id : options.keySet()) setOption(model, id, fromTag(options.get(id)));
    }

    // ---- helpers

    /** The shader nodes a material graph offers, by registered id. Stage blocks and contexts are the sinks, not cases. */
    private static Map<String, Class<? extends Node>> nodesById() {
        Map<String, Class<? extends Node>> out = new TreeMap<>();
        List<Class<? extends Node>> classes = new ArrayList<>(RenderTypeGraph.NODE_REGISTRY.getNodeClasses());
        classes.sort(Comparator.comparing(Class::getName));
        for (Class<? extends Node> cls : classes) {
            if (BlockNode.class.isAssignableFrom(cls) || ContextNode.class.isAssignableFrom(cls)) continue;
            NodeAttribute attr = cls.getAnnotation(NodeAttribute.class);
            out.put(attr != null ? attr.name() : cls.getName(), cls);
        }
        return out;
    }

    private static Object optionValue(NodeModel model, NodeOption o) {
        var constant = model.getInputConstantsById().get(o.portModel.getUniqueName());
        return constant == null ? null : constant.getValue();
    }

    private static Tag toTag(Object value) {
        if (value instanceof String s) return StringTag.valueOf(s);
        if (value instanceof Boolean b) return ByteTag.valueOf(b);
        if (value instanceof Integer i) return IntTag.valueOf(i);
        if (value instanceof Float f) return FloatTag.valueOf(f);
        if (value instanceof Double d) return DoubleTag.valueOf(d);
        return null;
    }

    private static Object fromTag(Tag tag) {
        if (tag instanceof StringTag s) return s.value();
        if (tag instanceof ByteTag b) return b.value() != 0;
        if (tag instanceof IntTag i) return i.value();
        if (tag instanceof FloatTag f) return f.value();
        if (tag instanceof DoubleTag d) return d.value();
        throw new IllegalArgumentException("option value " + tag);
    }

    private static String caseName(CompoundTag c) {
        return c.getStringOr("node", "") + " " + c.getCompoundOrEmpty("options") + " ." + c.getStringOr("port", "") + " -> " + c.getStringOr("target", "");
    }

    private static String firstDifference(CompoundTag expected, CompoundTag actual) {
        for (String key : expected.keySet()) {
            Tag want = expected.get(key);
            Tag got = actual.get(key);
            if (want.equals(got)) continue;
            if (want instanceof StringTag w && got instanceof StringTag g) {
                String a = w.value();
                String b = g.value();
                int i = 0;
                while (i < a.length() && i < b.length() && a.charAt(i) == b.charAt(i)) i++;
                int from = Math.max(0, i - 60);
                return key + " differs at " + i + ": expected ..." + a.substring(from, Math.min(a.length(), i + 80))
                        + "... got ..." + b.substring(from, Math.min(b.length(), i + 80)) + "...";
            }
            return key + ": expected " + want + ", got " + got;
        }
        for (String key : actual.keySet()) {
            if (!expected.contains(key)) return "unexpected " + key + " = " + actual.get(key);
        }
        return "equal";
    }

    private static boolean capturing() {
        return Boolean.getBoolean("kilagraph.golden.capture");
    }

    /** The project's own fixtures, found from the run directory up. */
    private static Path goldenDir() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null && !Files.exists(dir.resolve("settings.gradle"))) dir = dir.getParent();
        return (dir == null ? Path.of("") : dir).resolve("src/test/resources/kilagraph/golden");
    }

    private static void write(GameTestHelper helper, Path file, CompoundTag tag) {
        try {
            Files.createDirectories(file.getParent());
            NbtIo.writeCompressed(tag, file);
        } catch (IOException e) {
            helper.fail("could not write " + file + ": " + e);
        }
    }

    private static CompoundTag read(GameTestHelper helper, Path file) {
        try {
            return NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap());
        } catch (IOException e) {
            helper.fail("could not read " + file + ": " + e);
            return null;
        }
    }

    private static void report(GameTestHelper helper, List<String> failures, String what) {
        if (failures.isEmpty()) {
            helper.succeed();
            return;
        }
        StringBuilder sb = new StringBuilder(failures.size() + " of " + what + " differ:");
        for (int i = 0; i < Math.min(8, failures.size()); i++) sb.append("\n").append(failures.get(i));
        helper.fail(sb.toString());
    }
}
