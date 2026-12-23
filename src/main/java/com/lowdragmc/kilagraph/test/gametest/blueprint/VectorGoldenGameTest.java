package com.lowdragmc.kilagraph.test.gametest.blueprint;

import com.lowdragmc.kilagraph.blueprint.BlueprintGraph;
import com.lowdragmc.kilagraph.blueprint.nodes.mc.action.EntityActionNodes;
import com.lowdragmc.kilagraph.blueprint.nodes.mc.entity.EntityInfoBlocks;
import com.lowdragmc.kilagraph.blueprint.nodes.mc.entity.EntityInfoNode;
import com.lowdragmc.kilagraph.blueprint.nodes.mc.entity.NearestEntityNode;
import com.lowdragmc.kilagraph.blueprint.nodes.mc.entity.PlayerInfoNode;
import com.lowdragmc.kilagraph.blueprint.nodes.mc.gameplay.DamageSourceNodes;
import com.lowdragmc.kilagraph.blueprint.nodes.mc.geometry.AabbNodes;
import com.lowdragmc.kilagraph.blueprint.nodes.mc.geometry.BlockPosNodes;
import com.lowdragmc.kilagraph.blueprint.nodes.mc.world.RaycastEntityNode;
import com.lowdragmc.kilagraph.blueprint.nodes.mc.world.WorldQueryNodes;
import com.lowdragmc.kilagraph.graph.exec.GraphExecutor;
import com.lowdragmc.kilagraph.graph.type.KGTypeHandles;
import com.lowdragmc.kilagraph.graph.type.Vectors;
import com.lowdragmc.kilagraph.graph.util.INodeDescription;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.node.Node;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.type.TypeHandles;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.variable.VariableKind;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.constant.Constant;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.constant.TypeConstant;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.BlockNodeModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.ContextNodeModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.ICustomNodeModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.NodeModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.NodeOption;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.PortModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.variable.VariableDeclarationModelBase;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.wire.WireModel;
import com.mojang.logging.LogUtils;
import net.minecraft.core.HolderLookup;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import org.joml.Quaternionf;
import org.joml.Vector2f;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import com.lowdragmc.kilagraph.test.gametest.KGGameTests;
import net.minecraft.core.Holder;
import net.minecraft.gametest.framework.TestData;
import net.minecraft.gametest.framework.TestEnvironmentDefinition;
import net.neoforged.neoforge.event.RegisterGameTestsEvent;

import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.addBlock;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.addNode;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.addRegisteredNode;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.dataVar;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.load;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.newGraph;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.save;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.setOption;

/**
 * What the vector, quaternion and geometry nodes answered, and how a graph of them was saved, in
 * v26.1.0.18 — the release before double vectors.
 *
 * <p>The fixtures under {@code src/test/resources/kilagraph/golden} were written by that release's
 * code ({@code -Dkilagraph.golden.capture=true}). Every case is replayed from its stored inputs, not
 * regenerated, and compared bit for bit: a node given only float vectors must answer exactly what it
 * always did, and a graph saved before must load with the same wires, constants and options, its
 * constants re-saving to the same bytes.</p>
 */
public final class VectorGoldenGameTest {
    private static final String NODES_ANSWER_AS_BEFORE = "vector_golden_nodes_answer_as_before";
    private static final String SAVED_GRAPH_LOADS = "vector_golden_saved_graph_loads";
    private static final String SAVED_POSITION_NODES_LOAD = "vector_golden_saved_position_nodes_load";

    public static void registerFunctions() {
        KGGameTests.registerFunction(NODES_ANSWER_AS_BEFORE, VectorGoldenGameTest::nodesAnswerAsBefore);
        KGGameTests.registerFunction(SAVED_GRAPH_LOADS, VectorGoldenGameTest::savedGraphLoads);
        KGGameTests.registerFunction(SAVED_POSITION_NODES_LOAD, VectorGoldenGameTest::savedPositionNodesLoad);
    }

    public static void register(RegisterGameTestsEvent event, Holder<TestEnvironmentDefinition<?>> environment) {
        KGGameTests.registerFunctionTest(event, NODES_ANSWER_AS_BEFORE, KGGameTests.functionKey(NODES_ANSWER_AS_BEFORE),
                KGGameTests.defaultTestData(environment, 400));
        KGGameTests.registerFunctionTest(event, SAVED_GRAPH_LOADS, KGGameTests.functionKey(SAVED_GRAPH_LOADS),
                KGGameTests.defaultTestData(environment, 400));
        KGGameTests.registerFunctionTest(event, SAVED_POSITION_NODES_LOAD, KGGameTests.functionKey(SAVED_POSITION_NODES_LOAD),
                KGGameTests.defaultTestData(environment, 400));
    }

    /** The release whose code wrote the fixtures: the last one before double vectors. */
    private static final String RELEASE = "v26_1_0_18";
    private static final String EVAL_FILE = "vector_eval_" + RELEASE + ".nbt";
    private static final String GRAPH_FILE = "vector_graph_" + RELEASE + ".nbt";
    private static final String MC_GRAPH_FILE = "mc_position_graph_" + RELEASE + ".nbt";
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final int SETS_PER_VARIANT = 16;
    private static final List<String> PACKAGES = List.of(
            "com.lowdragmc.kilagraph.blueprint.nodes.vector.",
            "com.lowdragmc.kilagraph.blueprint.nodes.quaternion.",
            "com.lowdragmc.kilagraph.blueprint.nodes.mc.geometry.");
    private static final List<String> MASKS = List.of("zyx", "xxyy", "wzyx", "x", "yw");

    private VectorGoldenGameTest() {
    }

    public static void nodesAnswerAsBefore(GameTestHelper helper) {
        Path file = goldenDir().resolve(EVAL_FILE);
        if (capturing()) {
            write(helper, file, captureEval());
            helper.succeed();
            return;
        }
        CompoundTag golden = read(helper, file);
        if (golden == null) return;
        ListTag cases = golden.getListOrEmpty("cases");
        List<String> failures = new ArrayList<>();
        for (int i = 0; i < cases.size(); i++) {
            CompoundTag c = cases.getCompoundOrEmpty(i);
            CompoundTag actual = replay(c);
            if (!c.getCompoundOrEmpty("outputs").equals(actual)) {
                failures.add(c.getStringOr("node", "") + " " + c.getCompoundOrEmpty("options") + " in " + c.getCompoundOrEmpty("inputs")
                        + ": expected " + c.getCompoundOrEmpty("outputs") + ", got " + actual);
            }
        }
        if (cases.isEmpty()) failures.add("no cases in " + file);
        report(helper, failures, cases.size() + " cases");
    }

    public static void savedGraphLoads(GameTestHelper helper) {
        HolderLookup.Provider provider = helper.getLevel().registryAccess();
        Path file = goldenDir().resolve(GRAPH_FILE);
        if (capturing()) {
            write(helper, file, captureGraph(provider));
            helper.succeed();
            return;
        }
        compareGraph(helper, provider, file);
    }

    /**
     * The Minecraft nodes whose position pin became a definition of its own: a graph saved before must
     * come back with the same pins in the same order and type, its wires and constants intact, and the
     * new precision option reading float — save the position inputs, now double ({@link #DOUBLE_SINCE}).
     */
    public static void savedPositionNodesLoad(GameTestHelper helper) {
        HolderLookup.Provider provider = helper.getLevel().registryAccess();
        Path file = goldenDir().resolve(MC_GRAPH_FILE);
        if (capturing()) {
            write(helper, file, captureMcGraph(provider));
            helper.succeed();
            return;
        }
        compareGraph(helper, provider, file);
    }

    private static void compareGraph(GameTestHelper helper, HolderLookup.Provider provider, Path file) {
        CompoundTag golden = read(helper, file);
        if (golden == null) return;
        BlueprintGraph g = newGraph();
        load(g.graphModel, golden.getCompoundOrEmpty("graph"), provider);
        CompoundTag actual = describe(g, provider);
        CompoundTag expected = golden.getCompoundOrEmpty("expected");
        List<String> failures = new ArrayList<>();
        for (String key : expected.keySet()) {
            Tag want = expected.get(key);
            Tag got = actual.get(key);
            if (want instanceof CompoundTag w && got instanceof CompoundTag a && w.contains("ports")
                    && g.graphModel.getModel(UUID.fromString(key.substring(0, key.indexOf(' ')))) instanceof NodeModel node
                    && node instanceof ICustomNodeModel custom
                    && DOUBLE_SINCE.get(custom.getNode().getClass()) instanceof List<String> ports) {
                a = a.copy();
                want = widened(w, a, node, ports, provider, key, failures);
                got = a;
            }
            if (want instanceof CompoundTag w && got instanceof CompoundTag a && w.contains("options")) {
                got = withoutAddedOptions(w, a, key, failures);
            }
            if (!want.equals(got)) {
                failures.add(key + ": expected " + want + ", got " + got);
            }
        }
        for (String key : actual.keySet()) {
            if (!expected.contains(key)) failures.add(key + ": not in the saved graph");
        }
        LOGGER.info("[KGGolden] {}: {} nodes, {} wires, {} variables", file.getFileName(),
                expected.keySet().size() - 2, expected.getListOrEmpty("wires").size(),
                expected.getCompoundOrEmpty("variables").size());
        report(helper, failures, expected.keySet().size() + " entries");
    }

    /**
     * The Minecraft nodes' position inputs, double pins since v26.1.0.18 so that a far
     * position typed in stays whole. Their nodes already read them as {@code Vector3d}.
     */
    static final Map<Class<? extends Node>, List<String>> DOUBLE_SINCE = Map.of(
            NearestEntityNode.class, List.of("center"),
            EntityActionNodes.TeleportEntity.class, List.of("pos"),
            DamageSourceNodes.Make.class, List.of("position"),
            AabbNodes.FromCorners.class, List.of("a", "b"),
            AabbNodes.Around.class, List.of("center"),
            AabbNodes.Contains.class, List.of("point"),
            BlockPosNodes.FromVector.class, List.of("in"),
            RaycastEntityNode.class, List.of("from", "to"),
            WorldQueryNodes.RaycastBlock.class, List.of("from", "to"));

    /**
     * What a saved node with {@link #DOUBLE_SINCE} inputs should load as: those pins at VEC3D, each saved
     * float constant now the {@code Vector3d} of exactly its value. Checked here, then taken out of both
     * sides ({@code actual} in place) so the rest of the node is compared as saved.
     */
    private static CompoundTag widened(CompoundTag expected, CompoundTag actual, NodeModel node, List<String> ports,
                                       HolderLookup.Provider provider, String key, List<String> failures) {
        String vec3 = KGTypeHandles.VEC3.getIdentification();
        String vec3d = KGTypeHandles.VEC3D.getIdentification();
        CompoundTag out = expected.copy();
        ListTag pins = new ListTag();
        for (Tag pin : expected.getListOrEmpty("ports")) {
            String text = pin.asString().orElseThrow();
            for (String port : ports) {
                if (text.equals("in " + port + " " + vec3)) text = "in " + port + " " + vec3d;
            }
            pins.add(StringTag.valueOf(text));
        }
        out.put("ports", pins);
        CompoundTag savedConstants = out.getCompoundOrEmpty("constants");
        CompoundTag loadedConstants = actual.getCompoundOrEmpty("constants");
        for (String port : ports) {
            if (!savedConstants.contains(port)) continue;
            Constant saved = TypeConstant.deserializeConstant(savedConstants.getCompoundOrEmpty(port), provider);
            PortModel pin = node.getInputsById().get(port);
            Constant loaded = pin == null ? null : node.getInputConstantsById().get(pin.getUniqueName());
            Object was = saved == null ? null : saved.getValue();
            Object now = loaded == null ? null : loaded.getValue();
            if (!(was instanceof Vector3f) || !(now instanceof Vector3d) || !now.equals(Vectors.convert(was, Vector3d.class))
                    || !KGTypeHandles.VEC3D.equals(loaded.getTypeHandle())) {
                failures.add(key + ": " + port + " saved as " + was + " loaded as " + now + " ("
                        + (loaded == null ? null : loaded.getTypeHandle().getIdentification()) + ")");
            }
            savedConstants.remove(port);
            loadedConstants.remove(port);
        }
        return out;
    }

    /**
     * {@code actual} with the options added since v26.1.0.18 taken out, once each is checked to have
     * loaded as {@link #ADDED_OPTIONS} says. Anything else extra stays in and fails the comparison.
     */
    private static CompoundTag withoutAddedOptions(CompoundTag expected, CompoundTag actual, String key,
                                                   List<String> failures) {
        CompoundTag options = actual.getCompoundOrEmpty("options").copy();
        CompoundTag before = expected.getCompoundOrEmpty("options");
        for (var added : ADDED_OPTIONS.entrySet()) {
            String id = added.getKey();
            if (before.contains(id) || !options.contains(id)) continue;
            if (!encode(added.getValue()).equals(options.getCompoundOrEmpty(id))) {
                failures.add(key + ": option " + id + " loaded as " + options.getCompoundOrEmpty(id)
                        + ", expected " + encode(added.getValue()));
            }
            options.remove(id);
        }
        CompoundTag out = actual.copy();
        out.put("options", options);
        return out;
    }

    // ---- capture

    private static CompoundTag captureEval() {
        Random rnd = new Random(0x91_0019L);
        ListTag cases = new ListTag();
        for (Class<? extends Node> cls : nodeClasses()) {
            for (CompoundTag variant : variants(cls)) {
                for (int s = 0; s < SETS_PER_VARIANT; s++) {
                    BlueprintGraph g = newGraph();
                    NodeModel node = addNode(g, cls);
                    applyOptions(node, variant);
                    CompoundTag inputs = new CompoundTag();
                    for (PortModel in : dataInputs(node)) {
                        Object value = randomFor(in, rnd);
                        if (value != null && node.getInputConstantsById().get(in.getUniqueName()) != null) {
                            inputs.put(in.getPortId(), encode(value));
                        }
                    }
                    CompoundTag c = new CompoundTag();
                    c.putString("node", cls.getName());
                    c.put("options", variant);
                    c.put("inputs", inputs);
                    applyInputs(node, inputs);
                    c.put("outputs", outputs(g, node));
                    cases.add(c);
                }
            }
        }
        CompoundTag root = new CompoundTag();
        root.put("cases", cases);
        return root;
    }

    private static CompoundTag replay(CompoundTag c) {
        Class<? extends Node> cls = nodeClass(c.getStringOr("node", ""));
        if (cls == null) {
            CompoundTag missing = new CompoundTag();
            missing.putString("!", "no class " + c.getStringOr("node", ""));
            return missing;
        }
        BlueprintGraph g = newGraph();
        NodeModel node = addNode(g, cls);
        // As the node was in v26.1.0.18: an option added since then holds the value a graph saved
        // before it reads back — which savedGraphLoads checks is what a load gives.
        CompoundTag added = new CompoundTag();
        for (var option : ADDED_OPTIONS.entrySet()) {
            if (hasOption(node, option.getKey())) added.put(option.getKey(), encode(option.getValue()));
        }
        applyOptions(node, added);
        applyOptions(node, c.getCompoundOrEmpty("options"));
        applyInputs(node, c.getCompoundOrEmpty("inputs"));
        return outputs(g, node);
    }

    /**
     * Options added after v26.1.0.18, and what a graph saved before one existed reads it back as. Named
     * rather than referenced, so this file still compiles against v26.1.0.18 to capture with.
     */
    private static final Map<String, Object> ADDED_OPTIONS = Map.of("precision", "FLOAT");

    private static boolean hasOption(NodeModel node, String id) {
        for (NodeOption o : node.getNodeOptions()) {
            if (o.id.equals(id)) return true;
        }
        return false;
    }

    private static CompoundTag captureGraph(HolderLookup.Provider provider) {
        Random rnd = new Random(0x91_0020L);
        BlueprintGraph g = newGraph();
        List<NodeModel> nodes = new ArrayList<>();
        for (Class<? extends Node> cls : nodeClasses()) {
            NodeModel node = addRegisteredNode(g, cls);
            List<CompoundTag> variants = variants(cls);
            // the first variant that changes something, so a saved option is exercised too
            applyOptions(node, variants.get(variants.size() > 1 ? 1 : 0));
            for (PortModel in : dataInputs(node)) {
                Object value = randomFor(in, rnd);
                Constant constant = node.getInputConstantsById().get(in.getUniqueName());
                if (value != null && constant != null) constant.setValue(value);
            }
            nodes.add(node);
        }
        // a chain of vector wires, so the load has wires between vector pins to recover
        for (int i = 0; i + 1 < nodes.size(); i++) {
            PortModel out = firstVector(nodes.get(i).getOutputsByDisplayOrder());
            PortModel in = firstVector(dataInputs(nodes.get(i + 1)));
            if (out != null && in != null && g.graphModel.isCompatiblePort(out, in)) {
                g.graphModel.createWire(in, out);
            }
        }
        var m = g.graphModel;
        dataVar(m, "v2", Vector2f.class, new Vector2f(-29_999_999f, 0.125f), VariableKind.LOCAL);
        dataVar(m, "v3", Vector3f.class, new Vector3f(1.5f, -16_777_216f, 3e-7f), VariableKind.LOCAL);
        dataVar(m, "v4", Vector4f.class, new Vector4f(1f, 2f, 3f, 4f), VariableKind.LOCAL);
        dataVar(m, "q", Quaternionf.class, new Quaternionf().rotateXYZ(0.3f, -1.2f, 2f), VariableKind.LOCAL);

        CompoundTag root = new CompoundTag();
        root.put("graph", save(m, provider));
        // described from a reload rather than from the graph in hand: what is compared later is a
        // reload, and the two must be read the same way
        BlueprintGraph reloaded = newGraph();
        load(reloaded.graphModel, root.getCompoundOrEmpty("graph"), provider);
        root.put("expected", describe(reloaded, provider));
        return root;
    }

    private static final Vector3f FAR = new Vector3f(29_999_999f, -64.5f, -16_777_216f);

    private static CompoundTag captureMcGraph(HolderLookup.Provider provider) {
        BlueprintGraph g = newGraph();
        NodeModel entityInfo = addRegisteredNode(g, EntityInfoNode.class);
        NodeModel feet = addBlock(g, entityInfo, EntityInfoBlocks.Position.class);
        NodeModel eyes = addBlock(g, entityInfo, EntityInfoBlocks.EyePosition.class);
        addBlock(g, entityInfo, EntityInfoBlocks.LookDirection.class);
        addBlock(g, entityInfo, EntityInfoBlocks.Velocity.class);
        NodeModel playerInfo = addRegisteredNode(g, PlayerInfoNode.class);
        NodeModel playerFeet = addBlock(g, playerInfo, EntityInfoBlocks.Position.class);
        addBlock(g, playerInfo, EntityInfoBlocks.EyePosition.class);

        NodeModel nearest = addRegisteredNode(g, NearestEntityNode.class);
        NodeModel rayEntity = addRegisteredNode(g, RaycastEntityNode.class);
        NodeModel rayBlock = addRegisteredNode(g, WorldQueryNodes.RaycastBlock.class);
        NodeModel sourceInfo = addRegisteredNode(g, DamageSourceNodes.Info.class);
        NodeModel makeSource = addRegisteredNode(g, DamageSourceNodes.Make.class);
        NodeModel teleport = addRegisteredNode(g, EntityActionNodes.TeleportEntity.class);
        NodeModel center = addRegisteredNode(g, AabbNodes.Center.class);
        NodeModel toVector = addRegisteredNode(g, BlockPosNodes.ToVector.class);
        NodeModel corners = addRegisteredNode(g, AabbNodes.FromCorners.class);

        // every position output feeds a position input, so each wire has to find its pins again
        link(g, feet, "value", nearest, "center");
        link(g, eyes, "value", rayEntity, "from");
        link(g, rayBlock, "point", rayEntity, "to");
        link(g, playerFeet, "value", rayBlock, "from");
        link(g, center, "center", rayBlock, "to");
        link(g, sourceInfo, "position", makeSource, "position");
        link(g, rayEntity, "point", teleport, "pos");
        link(g, toVector, "out", corners, "a");
        link(g, sourceInfo, "position", corners, "b");

        // and the same nodes again with nothing wired, holding far constants of their own
        NodeModel nearest2 = addRegisteredNode(g, NearestEntityNode.class);
        constant(nearest2, "center", FAR);
        constant(nearest2, "radius", 12.5);
        NodeModel rayEntity2 = addRegisteredNode(g, RaycastEntityNode.class);
        constant(rayEntity2, "from", FAR);
        constant(rayEntity2, "to", new Vector3f(FAR).add(0.5f, 3f, -7f));
        NodeModel rayBlock2 = addRegisteredNode(g, WorldQueryNodes.RaycastBlock.class);
        constant(rayBlock2, "from", new Vector3f(-1.25f, 70f, 3e-7f));
        constant(rayBlock2, "to", FAR);
        NodeModel makeSource2 = addRegisteredNode(g, DamageSourceNodes.Make.class);
        constant(makeSource2, "position", FAR);
        constant(makeSource2, "usePosition", true);
        NodeModel teleport2 = addRegisteredNode(g, EntityActionNodes.TeleportEntity.class);
        constant(teleport2, "pos", new Vector3f(16_777_217f, 0.125f, -29_999_999f));
        NodeModel toVector2 = addRegisteredNode(g, BlockPosNodes.ToVector.class);
        constant(toVector2, "center", false);

        CompoundTag root = new CompoundTag();
        root.put("graph", save(g.graphModel, provider));
        BlueprintGraph reloaded = newGraph();
        load(reloaded.graphModel, root.getCompoundOrEmpty("graph"), provider);
        root.put("expected", describe(reloaded, provider));
        return root;
    }

    private static void link(BlueprintGraph g, NodeModel from, String out, NodeModel to, String in) {
        PortModel o = from.getOutputsById().get(out);
        PortModel i = to.getInputsById().get(in);
        if (o == null || i == null) {
            throw new IllegalStateException("no pin " + (o == null ? out : in) + " for " + from + " -> " + to);
        }
        if (!g.graphModel.isCompatiblePort(o, i)) {
            throw new IllegalStateException(out + " does not fit " + in);
        }
        g.graphModel.createWire(i, o);
    }

    private static void constant(NodeModel node, String port, Object value) {
        Constant c = node.getInputConstantsById().get(port);
        if (c == null) throw new IllegalStateException("no constant " + port + " on " + node);
        c.setValue(value);
    }

    // ---- describing a loaded graph

    private static CompoundTag describe(BlueprintGraph g, HolderLookup.Provider provider) {
        CompoundTag out = new CompoundTag();
        List<NodeModel> nodes = new ArrayList<>();
        for (var n : g.graphModel.getNodeModels()) {
            if (!(n instanceof NodeModel nm) || !(nm instanceof ICustomNodeModel)) continue;
            nodes.add(nm);
            // a context's blocks are not top-level nodes
            if (nm instanceof ContextNodeModel context) {
                for (BlockNodeModel block : context.getBlocks()) {
                    if (!nodes.contains(block)) nodes.add(block);
                }
            }
        }
        nodes.sort(Comparator.comparing(n -> n.getUid().toString()));
        for (NodeModel node : nodes) {
            String key = node.getUid() + " " + ((ICustomNodeModel) node).getNode().getClass().getSimpleName();
            CompoundTag d = new CompoundTag();
            // every pin but the options', in display order with its type: what a wire or a reader finds
            ListTag ports = new ListTag();
            for (PortModel in : node.getInputsByDisplayOrder()) {
                if (in.getPortId().startsWith(NodeOption.PORT_ID_PREFIX)) continue;
                ports.add(StringTag.valueOf("in " + in.getPortId() + " " + in.getDataTypeHandle().getIdentification()));
            }
            for (PortModel o : node.getOutputsByDisplayOrder()) {
                ports.add(StringTag.valueOf("out " + o.getPortId() + " " + o.getDataTypeHandle().getIdentification()));
            }
            d.put("ports", ports);
            CompoundTag constants = new CompoundTag();
            for (PortModel in : dataInputs(node)) {
                Constant constant = node.getInputConstantsById().get(in.getUniqueName());
                if (constant != null) constants.put(in.getPortId(), TypeConstant.serializeConstant(constant, provider));
            }
            d.put("constants", constants);
            CompoundTag options = new CompoundTag();
            for (NodeOption option : node.getNodeOptions()) {
                Constant constant = node.getInputConstantsById().get(option.portModel.getUniqueName());
                options.put(option.id, encode(constant == null ? null : constant.getValue()));
            }
            d.put("options", options);
            d.put("outputs", outputs(g, node));
            out.put(key, d);
        }
        List<String> wires = new ArrayList<>();
        for (WireModel wire : g.graphModel.getWireModels()) {
            if (wire == null || wire.getFromPort() == null || wire.getToPort() == null) continue;
            wires.add(wire.getFromPort().getNodeModel().getUid() + ":" + wire.getFromPort().getPortId()
                    + " -> " + wire.getToPort().getNodeModel().getUid() + ":" + wire.getToPort().getPortId());
        }
        wires.sort(String::compareTo);
        ListTag wireTags = new ListTag();
        for (String w : wires) wireTags.add(StringTag.valueOf(w));
        out.put("wires", wireTags);
        CompoundTag variables = new CompoundTag();
        for (VariableDeclarationModelBase decl : g.graphModel.getGraphVariableModels()) {
            CompoundTag d = new CompoundTag();
            d.putString("type", decl.getDataTypeHandle().getIdentification());
            var init = decl.getInitializationModel();
            d.put("value", encode(init == null ? null : init.getValue()));
            variables.put(decl.getName(), d);
        }
        out.put("variables", variables);
        return out;
    }

    // ---- nodes, options, inputs

    private static List<Class<? extends Node>> nodeClasses() {
        List<Class<? extends Node>> out = new ArrayList<>();
        for (Class<? extends Node> cls : BlueprintGraph.NODE_REGISTRY.getNodeClasses()) {
            for (String p : PACKAGES) {
                if (cls.getName().startsWith(p)) out.add(cls);
            }
        }
        out.sort(Comparator.comparing(Class::getName));
        return out;
    }

    @SuppressWarnings("unchecked")
    private static Class<? extends Node> nodeClass(String name) {
        try {
            return (Class<? extends Node>) Class.forName(name);
        } catch (ClassNotFoundException e) {
            return null;
        }
    }

    /** The defaults, then each option moved on its own. */
    private static List<CompoundTag> variants(Class<? extends Node> cls) {
        List<CompoundTag> out = new ArrayList<>();
        out.add(new CompoundTag());
        NodeModel node = addNode(newGraph(), cls);
        Node user = ((ICustomNodeModel) node).getNode();
        for (NodeOption option : node.getNodeOptions()) {
            for (Object value : optionValues(user, option)) {
                CompoundTag v = new CompoundTag();
                v.put(option.id, encode(value));
                out.add(v);
            }
        }
        return out;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static List<Object> optionValues(Node user, NodeOption option) {
        Class<?> type = option.portModel.getDataTypeHandle().resolve() instanceof Class<?> c ? c : Object.class;
        List<String> choices = user instanceof INodeDescription d ? d.optionChoices(option.id) : List.of();
        List<Object> out = new ArrayList<>();
        if (type.isEnum()) {
            for (Object constant : type.getEnumConstants()) out.add(constant);
        } else if (!choices.isEmpty()) {
            out.addAll(choices);
        } else if (type == Integer.class || type == int.class) {
            for (int i = 0; i <= 4; i++) out.add(i);
        } else if (type == Boolean.class || type == boolean.class) {
            out.add(false);
            out.add(true);
        } else if (type == String.class) {
            out.addAll(MASKS);
        }
        return out;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void applyOptions(NodeModel node, CompoundTag options) {
        for (String id : options.keySet()) {
            NodeOption option = null;
            for (NodeOption o : node.getNodeOptions()) {
                if (o.id.equals(id)) option = o;
            }
            if (option == null) continue;
            Object value = decode(options.getCompoundOrEmpty(id));
            Class<?> type = option.portModel.getDataTypeHandle().resolve() instanceof Class<?> c ? c : Object.class;
            if (type.isEnum() && value instanceof String s) value = Enum.valueOf((Class) type, s);
            setOption(node, id, value);
        }
    }

    private static void applyInputs(NodeModel node, CompoundTag inputs) {
        for (PortModel in : dataInputs(node)) {
            if (!inputs.contains(in.getPortId())) continue;
            Constant constant = node.getInputConstantsById().get(in.getUniqueName());
            if (constant != null) constant.setValue(decode(inputs.getCompoundOrEmpty(in.getPortId())));
        }
    }

    private static List<PortModel> dataInputs(NodeModel node) {
        List<PortModel> out = new ArrayList<>();
        for (PortModel in : node.getInputsByDisplayOrder()) {
            if (in.getPortId().startsWith(NodeOption.PORT_ID_PREFIX)) continue;
            if (TypeHandles.EXECUTION_FLOW.equals(in.getDataTypeHandle())) continue;
            out.add(in);
        }
        return out;
    }

    private static PortModel firstVector(List<PortModel> ports) {
        for (PortModel p : ports) {
            var h = p.getDataTypeHandle();
            if (h.equals(KGTypeHandles.VECTOR) || h.equals(KGTypeHandles.VEC2) || h.equals(KGTypeHandles.VEC3)
                    || h.equals(KGTypeHandles.VEC4)) {
                return p;
            }
        }
        return null;
    }

    private static CompoundTag outputs(BlueprintGraph g, NodeModel node) {
        CompoundTag out = new CompoundTag();
        for (PortModel port : node.getOutputsByDisplayOrder()) {
            if (TypeHandles.EXECUTION_FLOW.equals(port.getDataTypeHandle())) continue;
            CompoundTag value;
            try {
                value = encode(new GraphExecutor(g).evaluate(port, Object.class));
            } catch (Throwable t) {
                value = new CompoundTag();
                value.putString("!", t.getClass().getSimpleName());
            }
            out.put(port.getPortId(), value);
        }
        return out;
    }

    private static Object randomFor(PortModel port, Random rnd) {
        var h = port.getDataTypeHandle();
        if (h.equals(KGTypeHandles.VECTOR)) {
            return switch (rnd.nextInt(3)) {
                case 0 -> new Vector2f(f(rnd), f(rnd));
                case 1 -> new Vector4f(f(rnd), f(rnd), f(rnd), f(rnd));
                default -> new Vector3f(f(rnd), f(rnd), f(rnd));
            };
        }
        if (h.equals(KGTypeHandles.VEC2)) return new Vector2f(f(rnd), f(rnd));
        if (h.equals(KGTypeHandles.VEC3)) return new Vector3f(f(rnd), f(rnd), f(rnd));
        if (h.equals(KGTypeHandles.VEC4)) return new Vector4f(f(rnd), f(rnd), f(rnd), f(rnd));
        if (h.equals(KGTypeHandles.QUAT)) {
            return new Quaternionf().rotateXYZ(rnd.nextFloat() * 7f - 3.5f, rnd.nextFloat() * 7f - 3.5f,
                    rnd.nextFloat() * 7f - 3.5f);
        }
        Object type = h.resolve();
        if (type == Float.class || type == float.class) return f(rnd);
        if (type == Double.class || type == double.class) return (double) f(rnd) * 1.0000001;
        if (type == Integer.class || type == int.class) return rnd.nextInt(6) - 1;
        if (type == Long.class || type == long.class) return (long) rnd.nextInt(1000);
        if (type == Boolean.class || type == boolean.class) return rnd.nextBoolean();
        return null;
    }

    private static final float[] SPECIAL = {0f, -0f, 1f, -1f, 0.5f, 1e-7f, -2f, 16_777_217f};

    private static float f(Random rnd) {
        return switch (rnd.nextInt(8)) {
            case 0 -> SPECIAL[rnd.nextInt(SPECIAL.length)];
            case 1 -> (rnd.nextFloat() * 2f - 1f) * 3e7f;
            case 2 -> (rnd.nextFloat() * 2f - 1f) * 1e-5f;
            default -> (rnd.nextFloat() * 2f - 1f) * 20f;
        };
    }

    // ---- bit-exact encoding

    private static CompoundTag encode(Object value) {
        CompoundTag t = new CompoundTag();
        switch (value) {
            case null -> t.putString("t", "null");
            case Float f -> {
                t.putString("t", "f");
                t.putInt("v", Float.floatToRawIntBits(f));
            }
            case Double d -> {
                t.putString("t", "d");
                t.putLong("v", Double.doubleToRawLongBits(d));
            }
            case Vector2f v -> {
                t.putString("t", "v2f");
                t.put("v", bits(v.x, v.y));
            }
            case Vector3f v -> {
                t.putString("t", "v3f");
                t.put("v", bits(v.x, v.y, v.z));
            }
            case Vector4f v -> {
                t.putString("t", "v4f");
                t.put("v", bits(v.x, v.y, v.z, v.w));
            }
            case Quaternionf q -> {
                t.putString("t", "q");
                t.put("v", bits(q.x, q.y, q.z, q.w));
            }
            case Integer i -> {
                t.putString("t", "i");
                t.putInt("v", i);
            }
            case Long l -> {
                t.putString("t", "l");
                t.putLong("v", l);
            }
            case Boolean b -> {
                t.putString("t", "b");
                t.putBoolean("v", b);
            }
            case String s -> {
                t.putString("t", "s");
                t.putString("v", s);
            }
            case Enum<?> e -> {
                t.putString("t", "s");
                t.putString("v", e.name());
            }
            default -> {
                t.putString("t", "x:" + value.getClass().getSimpleName());
                t.putString("v", value.toString());
            }
        }
        return t;
    }

    private static Object decode(CompoundTag t) {
        String type = t.getStringOr("t", "");
        return switch (type) {
            case "f" -> Float.intBitsToFloat(t.getIntOr("v", 0));
            case "d" -> Double.longBitsToDouble(t.getLongOr("v", 0L));
            case "v2f" -> {
                float[] v = floats(t);
                yield new Vector2f(v[0], v[1]);
            }
            case "v3f" -> {
                float[] v = floats(t);
                yield new Vector3f(v[0], v[1], v[2]);
            }
            case "v4f" -> {
                float[] v = floats(t);
                yield new Vector4f(v[0], v[1], v[2], v[3]);
            }
            case "q" -> {
                float[] v = floats(t);
                yield new Quaternionf(v[0], v[1], v[2], v[3]);
            }
            case "i" -> t.getIntOr("v", 0);
            case "l" -> t.getLongOr("v", 0L);
            case "b" -> t.getBooleanOr("v", false);
            case "s" -> t.getStringOr("v", "");
            default -> null;
        };
    }

    private static IntArrayTag bits(float... values) {
        int[] out = new int[values.length];
        for (int i = 0; i < values.length; i++) out[i] = Float.floatToRawIntBits(values[i]);
        return new IntArrayTag(out);
    }

    private static float[] floats(CompoundTag t) {
        int[] raw = t.getIntArray("v").orElseThrow();
        float[] out = new float[raw.length];
        for (int i = 0; i < raw.length; i++) out[i] = Float.intBitsToFloat(raw[i]);
        return out;
    }

    // ---- files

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
