package com.lowdragmc.kilagraph.test.gametest.blueprint;

import com.lowdragmc.kilagraph.Kilagraph;
import com.lowdragmc.kilagraph.blueprint.BlueprintGraph;
import com.lowdragmc.kilagraph.blueprint.nodes.mc.entity.EntityInfoBlocks;
import com.lowdragmc.kilagraph.blueprint.nodes.mc.entity.EntityInfoNode;
import com.lowdragmc.kilagraph.blueprint.nodes.mc.geometry.AabbNodes;
import com.lowdragmc.kilagraph.blueprint.nodes.mc.geometry.BlockPosNodes;
import com.lowdragmc.kilagraph.blueprint.nodes.vector.VectorConvertNodes;
import com.lowdragmc.kilagraph.blueprint.nodes.vector.VectorNodes;
import com.lowdragmc.kilagraph.blueprint.nodes.vector.VectorMathNodes;
import com.lowdragmc.kilagraph.graph.exec.EvalContext;
import com.lowdragmc.kilagraph.graph.exec.GraphExecutor;
import com.lowdragmc.kilagraph.graph.type.KGTypeHandles;
import com.lowdragmc.kilagraph.graph.type.VectorPrecision;
import com.lowdragmc.kilagraph.graph.type.Vectors;
import com.lowdragmc.lowdraglib2.Platform;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.node.Node;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.type.TypeHandle;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.type.TypeHandles;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.variable.VariableKind;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.GraphElementModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.NodeModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.NodeOption;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.PortModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.variable.VariableDeclarationModelBase;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import org.joml.Vector2d;
import org.joml.Vector2f;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.joml.Vector4d;
import org.joml.Vector4f;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Random;

import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.addBlock;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.addNode;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.addRegisteredNode;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.assertEq;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.assertTrue;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.newGraph;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.setInputConstant;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.setOption;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.valueSource;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.wire;

/**
 * Double vectors (doc 91 §13): positions far from the origin that a float cannot hold.
 *
 * <p>The float side is held to what it was by {@link VectorGoldenGameTest}; this file checks what is
 * new — that a double goes through whole, that the double paths answer what the float ones would
 * for the same numbers, that a save keeps a double, and that a position node placed today starts at
 * double while one saved before keeps float.</p>
 */
@GameTestHolder(Kilagraph.MODID)
public final class DoubleVectorGameTest {

    /** Past 2^24, where a float has no fractional part left — and past 8.4M, where it has none at the half. */
    private static final double FAR_X = 20_000_000.5;
    private static final double FAR_Z = -29_999_999.5;

    private DoubleVectorGameTest() {
    }

    // ---- exactness

    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
    public static void aFarPositionStaysExactThroughTheVectorNodes(GameTestHelper helper) {
        BlueprintGraph g = newGraph();
        NodeModel make = addNode(g, VectorNodes.Make.class);
        setOption(make, VectorPrecision.OPTION, VectorPrecision.DOUBLE);
        setInputConstant(make, "x", FAR_X);
        setInputConstant(make, "y", 64.25);
        setInputConstant(make, "z", FAR_Z);
        NodeModel add = addNode(g, VectorNodes.Add.class);
        wire(g, add.getInputsById().get("a"), make.getOutputsById().get("out"));
        setInputConstant(add, "b", new Vector3d(0.25, 0, 0.125));
        NodeModel split = addNode(g, VectorNodes.Break.class);
        wire(g, split.getInputsById().get("in"), add.getOutputsById().get("out"));

        assertEq(helper, "x through Make, Add and Break", 20_000_000.75, eval(g, split, "x"));
        assertEq(helper, "y", 64.25, eval(g, split, "y"));
        assertEq(helper, "z", -29_999_999.375, eval(g, split, "z"));

        // and the same graph in float cannot: the half and the quarter are gone at this distance
        setOption(make, VectorPrecision.OPTION, VectorPrecision.FLOAT);
        setInputConstant(add, "b", new Vector3f(0.25f, 0, 0.125f));
        Object x = eval(g, split, "x");
        assertTrue(helper, "float x is a Float, got " + x, x instanceof Float);
        assertTrue(helper, "float x loses the fraction, got " + x, ((Float) x).doubleValue() != 20_000_000.75);
        helper.succeed();
    }

    /**
     * Every vector node, fed the same numbers as floats and as doubles, answers the same thing — in
     * double where it promises to. This is what catches a double path copied wrong from its float one.
     */
    @GameTest(template = "empty", timeoutTicks = 400)
    @PrefixGameTestTemplate(false)
    public static void everyVectorNodeAnswersInDoubleWhatItAnswersInFloat(GameTestHelper helper) {
        Random rnd = new Random(0x91_0091L);
        List<String> failures = new ArrayList<>();
        int compared = 0;
        for (Class<? extends Node> cls : vectorNodes()) {
            for (int s = 0; s < 24; s++) {
                BlueprintGraph gf = newGraph();
                BlueprintGraph gd = newGraph();
                NodeModel nf = addNode(gf, cls);
                NodeModel nd = addNode(gd, cls);
                // Make and ToVec answer in the precision they are set to, not the one that arrives
                boolean hasPrecision = option(nd, VectorPrecision.OPTION) != null;
                if (hasPrecision) setOption(nd, VectorPrecision.OPTION, VectorPrecision.DOUBLE);
                boolean anyVector = false;
                for (PortModel in : nf.getInputsByDisplayOrder()) {
                    if (in.getPortId().startsWith(NodeOption.PORT_ID_PREFIX)) continue;
                    TypeHandle h = in.getDataTypeHandle();
                    if (h.equals(TypeHandles.EXECUTION_FLOW)) continue;
                    if (KGTypeHandles.isVector(h)) {
                        int width = h.equals(KGTypeHandles.VECTOR) ? 2 + rnd.nextInt(3)
                                : h.equals(KGTypeHandles.VEC2) ? 2 : h.equals(KGTypeHandles.VEC4) ? 4 : 3;
                        float[] v = new float[width];
                        for (int i = 0; i < width; i++) v[i] = (rnd.nextFloat() * 2f - 1f) * 20f;
                        setInputConstant(nf, in.getPortId(), Vectors.carrier(v));
                        double[] d = new double[width];
                        for (int i = 0; i < width; i++) d[i] = v[i];
                        setInputConstant(nd, in.getPortId(), Vectors.carrierD(d));
                        anyVector = true;
                    } else if (h.resolve() == Float.class) {
                        float f = rnd.nextFloat() * 2f;
                        setInputConstant(nf, in.getPortId(), f);
                        boolean doublePin = nd.getInputsById().get(in.getPortId()).getDataTypeHandle().resolve() == Double.class;
                        setInputConstant(nd, in.getPortId(), doublePin ? (Object) (double) f : f);
                    } else if (h.resolve() == Integer.class) {
                        int i = rnd.nextInt(4);
                        setInputConstant(nf, in.getPortId(), i);
                        setInputConstant(nd, in.getPortId(), i);
                    }
                }
                if (!anyVector && !hasPrecision) break;
                boolean fixedFloat = fixedFloatOutputs(cls);
                for (PortModel out : nf.getOutputsByDisplayOrder()) {
                    Object f = evaluate(gf, out);
                    Object d = evaluate(gd, nd.getOutputsById().get(out.getPortId()));
                    String problem = compare(f, d, fixedFloat);
                    compared++;
                    if (problem != null) failures.add(cls.getSimpleName() + "." + out.getPortId() + ": " + problem);
                }
            }
        }
        assertTrue(helper, "compared something", compared > 100);
        if (!failures.isEmpty()) {
            helper.fail(failures.size() + " of " + compared + " differ, first: "
                    + String.join("\n", failures.subList(0, Math.min(6, failures.size()))));
            return;
        }
        helper.succeed();
    }

    // ---- saving

    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
    public static void aDoubleSurvivesASaveAndAFloatIsWrittenAsBefore(GameTestHelper helper) {
        var provider = Platform.getFrozenRegistry();
        // the codec: a float vector is still a bare list, so no saved graph changes a byte
        Tag f = Vectors.CODEC.encodeStart(NbtOps.INSTANCE, new Vector3f(1.5f, 2f, 3f)).getOrThrow();
        assertTrue(helper, "a float vector is written as a list, got " + f, f instanceof ListTag);
        Tag d = Vectors.CODEC.encodeStart(NbtOps.INSTANCE, new Vector3d(FAR_X, 64.25, FAR_Z)).getOrThrow();
        assertTrue(helper, "a double vector is written as {d: [...]}, got " + d,
                d instanceof CompoundTag c && c.get("d") instanceof ListTag);
        assertEq(helper, "the double decodes whole", new Vector3d(FAR_X, 64.25, FAR_Z),
                Vectors.CODEC.parse(NbtOps.INSTANCE, d).getOrThrow());
        assertEq(helper, "the float decodes as before", new Vector3f(1.5f, 2f, 3f),
                Vectors.CODEC.parse(NbtOps.INSTANCE, f).getOrThrow());

        BlueprintGraph g = newGraph();
        NodeModel mul = addRegisteredNode(g, VectorMathNodes.Multiply.class);
        setInputConstant(mul, "a", new Vector3d(FAR_X, 64.25, FAR_Z));
        setInputConstant(mul, "b", new Vector2d(-16_777_217.5, 0.125));
        NodeModel make = addRegisteredNode(g, VectorNodes.Make4.class);
        setOption(make, VectorPrecision.OPTION, VectorPrecision.DOUBLE);
        setInputConstant(make, "w", FAR_Z);
        // by handle, as the editor's type list makes them; by Class would give LDLib2's plain Vector3d type
        g.graphModel.createVariable("far", KGTypeHandles.VEC3D, new Vector3d(FAR_X, -64, FAR_Z), VariableKind.LOCAL);
        g.graphModel.createVariable("far4", KGTypeHandles.VEC4D, new Vector4d(FAR_X, 1, 2, FAR_Z), VariableKind.LOCAL);

        CompoundTag saved = g.graphModel.serializeNBT(provider);
        BlueprintGraph loaded = newGraph();
        loaded.graphModel.deserializeNBT(provider, saved);

        NodeModel mul2 = (NodeModel) loaded.graphModel.getModel(mul.getUid());
        NodeModel make2 = (NodeModel) loaded.graphModel.getModel(make.getUid());
        assertEq(helper, "a VECTOR constant holding a Vector3d", new Vector3d(FAR_X, 64.25, FAR_Z),
                mul2.getInputConstantsById().get("a").getValue());
        assertEq(helper, "a VECTOR constant holding a Vector2d", new Vector2d(-16_777_217.5, 0.125),
                mul2.getInputConstantsById().get("b").getValue());
        assertEq(helper, "Make4 kept DOUBLE", VectorPrecision.DOUBLE, option(make2, VectorPrecision.OPTION));
        assertEq(helper, "a Double pin constant", FAR_Z, make2.getInputConstantsById().get("w").getValue());
        assertEq(helper, "and Make4 answers it whole", new Vector4d(0, 0, 0, FAR_Z),
                evaluate(loaded, make2.getOutputsById().get("out")));
        for (VariableDeclarationModelBase v : loaded.graphModel.getGraphVariableModels()) {
            Object value = v.getInitializationModel() == null ? null : v.getInitializationModel().getValue();
            if (v.getName().equals("far")) {
                assertEq(helper, "VEC3D variable type", KGTypeHandles.VEC3D, v.getDataTypeHandle());
                assertEq(helper, "VEC3D variable value", new Vector3d(FAR_X, -64, FAR_Z), value);
            } else if (v.getName().equals("far4")) {
                assertEq(helper, "VEC4D variable type", KGTypeHandles.VEC4D, v.getDataTypeHandle());
                assertEq(helper, "VEC4D variable value", new Vector4d(FAR_X, 1, 2, FAR_Z), value);
            }
        }
        helper.succeed();
    }

    // ---- wires and the option

    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
    public static void anyVectorConnectsToAnyVectorAcrossPrecision(GameTestHelper helper) {
        BlueprintGraph g = newGraph();
        List<PortModel> outs = new ArrayList<>();
        for (var cls : List.of(VectorNodes.Make2.class, VectorNodes.Make.class, VectorNodes.Make4.class)) {
            for (var p : VectorPrecision.values()) {
                NodeModel n = addNode(g, cls);
                setOption(n, VectorPrecision.OPTION, p);
                outs.add(n.getOutputsById().get("out"));
            }
        }
        outs.add(addNode(g, VectorNodes.Add.class).getOutputsById().get("out"));
        List<PortModel> ins = List.of(
                addNode(g, VectorNodes.Add.class).getInputsById().get("a"),
                addNode(g, VectorNodes.Cross.class).getInputsById().get("a"),
                addNode(g, BlockPosNodes.FromVector.class).getInputsById().get("in"));
        for (PortModel out : outs) {
            for (PortModel in : ins) {
                assertTrue(helper, out.getDataTypeHandle().getIdentification() + " -> "
                        + in.getDataTypeHandle().getIdentification(), g.graphModel.isCompatiblePort(out, in));
            }
        }
        helper.succeed();
    }

    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
    public static void switchingPrecisionKeepsConstantsAndWires(GameTestHelper helper) {
        BlueprintGraph g = newGraph();
        NodeModel make = addRegisteredNode(g, VectorNodes.Make.class);
        assertEq(helper, "Make starts at FLOAT", VectorPrecision.FLOAT, option(make, VectorPrecision.OPTION));
        assertEq(helper, "Make out at FLOAT", KGTypeHandles.VEC3, make.getOutputsById().get("out").getDataTypeHandle());
        setInputConstant(make, "x", 1.5f);
        NodeModel add = addRegisteredNode(g, VectorNodes.Add.class);
        wire(g, add.getInputsById().get("a"), make.getOutputsById().get("out"));

        setOption(make, VectorPrecision.OPTION, VectorPrecision.DOUBLE);
        assertEq(helper, "Make out at DOUBLE", KGTypeHandles.VEC3D, make.getOutputsById().get("out").getDataTypeHandle());
        assertEq(helper, "x pin at DOUBLE", TypeHandles.DOUBLE, make.getInputsById().get("x").getDataTypeHandle());
        assertEq(helper, "the typed 1.5 carried over", 1.5, make.getInputConstantsById().get("x").getValue());
        assertTrue(helper, "the wire survives the switch",
                add.getInputsById().get("a").getConnectedPorts().contains(make.getOutputsById().get("out")));
        assertEq(helper, "Add answers double", new Vector3d(1.5, 0, 0), evaluate(g, add.getOutputsById().get("out")));

        setOption(make, VectorPrecision.OPTION, VectorPrecision.FLOAT);
        assertEq(helper, "and back to a Float", 1.5f, make.getInputConstantsById().get("x").getValue());
        assertTrue(helper, "the wire survives the switch back",
                add.getInputsById().get("a").getConnectedPorts().contains(make.getOutputsById().get("out")));

        NodeModel toVec = addRegisteredNode(g, VectorConvertNodes.ToVec3.class);
        setInputConstant(toVec, "fill", 2.5f);
        setInputConstant(toVec, "in", new Vector2d(FAR_X, 1));
        setOption(toVec, VectorPrecision.OPTION, VectorPrecision.DOUBLE);
        assertEq(helper, "ToVec3 fill carried over", 2.5, toVec.getInputConstantsById().get("fill").getValue());
        assertEq(helper, "ToVec3 at DOUBLE", new Vector3d(FAR_X, 1, 2.5), evaluate(g, toVec.getOutputsById().get("out")));
        helper.succeed();
    }

    // ---- position nodes: double when placed, as saved when loaded

    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
    public static void aPositionNodeStartsDoubleWhenPlacedAndKeepsWhatWasSaved(GameTestHelper helper) {
        var provider = Platform.getFrozenRegistry();
        BlueprintGraph g = newGraph();
        NodeModel placed = addRegisteredNode(g, AabbNodes.Center.class);
        assertEq(helper, "a placed node starts DOUBLE", VectorPrecision.DOUBLE, option(placed, VectorPrecision.OPTION));
        assertEq(helper, "its centre is VEC3D", KGTypeHandles.VEC3D, placed.getOutputsById().get("center").getDataTypeHandle());
        List<String> order = new ArrayList<>();
        for (PortModel p : placed.getOutputsByDisplayOrder()) order.add(p.getPortId());
        assertEq(helper, "outputs keep their order", List.of("center", "xSize", "ySize", "zSize"), order);

        NodeModel keptFloat = addRegisteredNode(g, AabbNodes.Center.class);
        setOption(keptFloat, VectorPrecision.OPTION, VectorPrecision.FLOAT);

        NodeModel context = addRegisteredNode(g, EntityInfoNode.class);
        NodeModel block = addBlock(g, context, EntityInfoBlocks.Position.class);
        assertEq(helper, "a placed block starts DOUBLE", VectorPrecision.DOUBLE, option(block, VectorPrecision.OPTION));
        assertEq(helper, "its value is VEC3D", KGTypeHandles.VEC3D, block.getOutputsById().get("value").getDataTypeHandle());

        CompoundTag saved = g.graphModel.serializeNBT(provider);
        BlueprintGraph loaded = newGraph();
        loaded.graphModel.deserializeNBT(provider, saved);
        assertEq(helper, "DOUBLE loads as DOUBLE", VectorPrecision.DOUBLE,
                option((NodeModel) loaded.graphModel.getModel(placed.getUid()), VectorPrecision.OPTION));
        assertEq(helper, "FLOAT loads as FLOAT", VectorPrecision.FLOAT,
                option((NodeModel) loaded.graphModel.getModel(keptFloat.getUid()), VectorPrecision.OPTION));
        assertEq(helper, "the block loads as DOUBLE", VectorPrecision.DOUBLE,
                option((NodeModel) loaded.graphModel.getModel(block.getUid()), VectorPrecision.OPTION));

        // a paste is a load too: a FLOAT node stays FLOAT
        var copy = g.graphModel.copyElements(List.of(keptFloat), provider);
        List<GraphElementModel> pasted = g.graphModel.pasteElements(copy, new Vector2f(40, 40));
        assertEq(helper, "one node pasted", 1, pasted.size());
        assertEq(helper, "a pasted FLOAT node stays FLOAT", VectorPrecision.FLOAT,
                option((NodeModel) pasted.get(0), VectorPrecision.OPTION));
        helper.succeed();
    }

    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
    public static void positionNodesReadAndAnswerFarPositionsWhole(GameTestHelper helper) {
        BlueprintGraph g = newGraph();
        // a VEC3 position input fed a double: BlockPos.containing on the whole value
        NodeModel from = addNode(g, BlockPosNodes.FromVector.class);
        wire(g, from.getInputsById().get("in"),
                valueSource(g.graphModel, "p", Vector3d.class, new Vector3d(FAR_X, 64.75, -20_000_000.5)));
        assertEq(helper, "block containing a far point", new BlockPos(20_000_000, 64, -20_000_001),
                evaluate(g, from.getOutputsById().get("out")));

        NodeModel corners = addNode(g, AabbNodes.FromCorners.class);
        wire(g, corners.getInputsById().get("a"),
                valueSource(g.graphModel, "a", Vector3d.class, new Vector3d(FAR_X, 0, FAR_Z)));
        wire(g, corners.getInputsById().get("b"),
                valueSource(g.graphModel, "b", Vector3d.class, new Vector3d(FAR_X + 1, 2, FAR_Z + 1)));
        assertEq(helper, "a far box keeps its half-block corners",
                new AABB(FAR_X, 0, FAR_Z, FAR_X + 1, 2, FAR_Z + 1), evaluate(g, corners.getOutputsById().get("out")));

        // a placed BlockPos→vector answers the centre of a far block whole
        NodeModel to = addRegisteredNode(g, BlockPosNodes.ToVector.class);
        setInputConstant(to, "in", new BlockPos(29_999_999, 64, -29_999_999));
        assertEq(helper, "far block centre", new Vector3d(29_999_999.5, 64.5, -29_999_998.5),
                evaluate(g, to.getOutputsById().get("out")));
        setOption(to, VectorPrecision.OPTION, VectorPrecision.FLOAT);
        Object narrowed = evaluate(g, to.getOutputsById().get("out"));
        assertTrue(helper, "at FLOAT the old Vector3f, got " + narrowed, narrowed instanceof Vector3f);
        helper.succeed();
    }

    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
    public static void coerceConvertsBetweenPrecisionsAtTheSameWidthOnly(GameTestHelper helper) {
        assertEq(helper, "3d -> 3f", new Vector3f(1.5f, 2f, 3f),
                EvalContext.coerce(new Vector3d(1.5, 2, 3), Vector3f.class));
        assertEq(helper, "3f -> 3d exactly", new Vector3d(0.1f, 2f, 3f),
                EvalContext.coerce(new Vector3f(0.1f, 2f, 3f), Vector3d.class));
        assertEq(helper, "2f -> 2d", new Vector2d(1, 2), EvalContext.coerce(new Vector2f(1, 2), Vector2d.class));
        assertEq(helper, "4d -> 4f", new Vector4f(1, 2, 3, 4), EvalContext.coerce(new Vector4d(1, 2, 3, 4), Vector4f.class));
        assertTrue(helper, "no width change", EvalContext.coerce(new Vector2d(1, 2), Vector3f.class) == null);
        assertTrue(helper, "no width change the other way", EvalContext.coerce(new Vector3f(), Vector4d.class) == null);
        float[] narrowed = Vectors.components(new Vector3d(1.25, 2, 3));
        assertEq(helper, "components narrows a double vector", 3, narrowed.length);
        assertEq(helper, "components x", 1.25f, narrowed[0], 0f);
        helper.succeed();
    }

    // ---- helpers

    private static List<Class<? extends Node>> vectorNodes() {
        List<Class<? extends Node>> out = new ArrayList<>();
        for (Class<? extends Node> cls : BlueprintGraph.NODE_REGISTRY.getNodeClasses()) {
            if (cls.getName().startsWith("com.lowdragmc.kilagraph.blueprint.nodes.vector.")) out.add(cls);
        }
        out.sort(Comparator.comparing(Class::getName));
        return out;
    }

    /** Nodes whose vector and number outputs are float pins and stay float whatever arrives. */
    private static boolean fixedFloatOutputs(Class<? extends Node> cls) {
        return cls == VectorNodes.Cross.class || cls == VectorNodes.YawBetween.class
                || cls.getSimpleName().equals("RotateAxis") || cls.getSimpleName().equals("ToRotation");
    }

    /** Null when {@code d} is what {@code f} becomes in double, else what is wrong. */
    private static String compare(Object f, Object d, boolean fixedFloat) {
        if (f instanceof Boolean || f instanceof Integer) {
            return f.equals(d) ? null : "expected " + f + ", got " + d;
        }
        if (f instanceof Float ff) {
            if (fixedFloat ? !(d instanceof Float) : !(d instanceof Double)) {
                return "a number from double input should be " + (fixedFloat ? "Float" : "Double") + ", got " + d;
            }
            return near(ff, ((Number) d).doubleValue()) ? null : "expected ~" + ff + ", got " + d;
        }
        if (f instanceof Vector2f || f instanceof Vector3f || f instanceof Vector4f) {
            if (fixedFloat ? !(d instanceof Vector3f) : !Vectors.isDouble(d)) {
                return "a vector from double input should be " + (fixedFloat ? "a Vector3f" : "double") + ", got " + d;
            }
            float[] a = Vectors.components(f);
            double[] b = Vectors.componentsD(d);
            if (a.length != b.length) return "width " + a.length + " became " + b.length;
            for (int i = 0; i < a.length; i++) {
                if (!near(a[i], b[i])) return "expected ~" + f + ", got " + d;
            }
            return null;
        }
        return f == null ? (d == null ? null : "expected null, got " + d) : "unexpected output " + f;
    }

    private static boolean near(float f, double d) {
        return Math.abs(f - d) <= 1e-3 * Math.max(1d, Math.abs(d));
    }

    private static Object eval(BlueprintGraph g, NodeModel node, String out) {
        return evaluate(g, node.getOutputsById().get(out));
    }

    private static Object evaluate(BlueprintGraph g, PortModel port) {
        return new GraphExecutor(g).evaluate(port, Object.class);
    }

    private static Object option(NodeModel node, String id) {
        for (NodeOption o : node.getNodeOptions()) {
            if (o.id.equals(id)) return node.getInputConstantsById().get(o.portModel.getUniqueName()).getValue();
        }
        return null;
    }
}
