package com.lowdragmc.kilagraph.test.gametest.blueprint;

import com.lowdragmc.kilagraph.blueprint.BlueprintGraph;
import com.lowdragmc.kilagraph.blueprint.nodes.compare.NotEqualsNode;
import com.lowdragmc.kilagraph.blueprint.nodes.exec.EntryNode;
import com.lowdragmc.kilagraph.blueprint.nodes.exec.SetVarNode;
import com.lowdragmc.kilagraph.blueprint.nodes.list.ListContainsNode;
import com.lowdragmc.kilagraph.blueprint.nodes.list.ListIndexOfNode;
import com.lowdragmc.kilagraph.blueprint.nodes.list.ListRemoveNode;
import com.lowdragmc.kilagraph.blueprint.nodes.logic.EqualsNode;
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
import com.lowdragmc.kilagraph.graph.util.INodeDescription;
import com.lowdragmc.kilagraph.blueprint.nodes.quaternion.QuaternionNodes;
import com.lowdragmc.kilagraph.blueprint.nodes.vector.VectorGeometryNodes;
import com.lowdragmc.lowdraglib2.Platform;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.ICustomNodeModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.node.BlockNode;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.node.Node;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.type.TypeHandle;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.type.TypeHandleHelpers;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.type.TypeHandles;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.variable.VariableKind;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.GraphElementModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.constant.TypeConstant;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.ConstantNodeModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.NodeModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.NodeOption;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.PortModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.variable.VariableDeclarationModelBase;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.FloatTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector2d;
import org.joml.Vector2f;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.joml.Vector4d;
import org.joml.Vector4f;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import com.lowdragmc.kilagraph.test.gametest.KGGameTests;
import net.minecraft.core.Holder;
import net.minecraft.gametest.framework.TestData;
import net.minecraft.gametest.framework.TestEnvironmentDefinition;
import net.neoforged.neoforge.event.RegisterGameTestsEvent;

import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.addBlock;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.addNode;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.addRegisteredNode;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.assertEq;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.assertTrue;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.callNode;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.dataVar;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.execVar;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.load;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.newGraph;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.pin;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.save;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.setInputConstant;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.setOption;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.subgraphOf;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.valueSource;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.varNode;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.wire;

/**
 * Double vectors: positions far from the origin that a float cannot hold.
 *
 * <p>{@link VectorGoldenGameTest} holds the float side to what it was; this file checks what is new.</p>
 */
public final class DoubleVectorGameTest {
    private static final String A_FAR_POSITION_STAYS_EXACT_THROUGH_THE_VECTOR_NODES = "double_vector_a_far_position_stays_exact_through_the_vector_nodes";
    private static final String A_POSITION_BLOCK_READS_A_FAR_ENTITY_AT_ITS_PRECISION = "double_vector_a_position_block_reads_a_far_entity_at_its_precision";
    private static final String FAR_SCALARS_STAY_WHOLE_IN_THE_DOUBLE_PATH = "double_vector_far_scalars_stay_whole_in_the_double_path";
    private static final String EVERY_VECTOR_NODE_ANSWERS_IN_DOUBLE_WHAT_IT_ANSWERS_IN_FLOAT = "double_vector_every_vector_node_answers_in_double_what_it_answers_in_float";
    private static final String A_DOUBLE_SURVIVES_A_SAVE_AND_A_FLOAT_IS_WRITTEN_AS_BEFORE = "double_vector_a_double_survives_a_save_and_a_float_is_written_as_before";
    private static final String A_VECTOR_VARIABLE_OR_CONSTANT_NODE_KEEPS_ANY_WIDTH_THROUGH_A_SAVE = "double_vector_a_vector_variable_or_constant_node_keeps_any_width_through_a_save";
    private static final String ANY_VECTOR_CONNECTS_TO_ANY_VECTOR_ACROSS_PRECISION = "double_vector_any_vector_connects_to_any_vector_across_precision";
    private static final String SWITCHING_PRECISION_KEEPS_CONSTANTS_AND_WIRES = "double_vector_switching_precision_keeps_constants_and_wires";
    private static final String THE_SAME_VECTOR_IS_EQUAL_ACROSS_PRECISION = "double_vector_the_same_vector_is_equal_across_precision";
    private static final String A_POSITION_NODE_STARTS_DOUBLE_WHEN_PLACED_AND_KEEPS_WHAT_WAS_SAVED = "double_vector_a_position_node_starts_double_when_placed_and_keeps_what_was_saved";
    private static final String POSITION_NODES_READ_AND_ANSWER_FAR_POSITIONS_WHOLE = "double_vector_position_nodes_read_and_answer_far_positions_whole";
    private static final String A_FAR_POSITION_TYPED_INTO_A_MINECRAFT_NODE_STAYS_WHOLE = "double_vector_a_far_position_typed_into_a_minecraft_node_stays_whole";
    private static final String SET_VARIABLE_STORES_THE_DECLARED_TYPE = "double_vector_set_variable_stores_the_declared_type";
    private static final String A_SUBGRAPH_PARAMETER_HOLDS_ITS_DECLARED_PRECISION = "double_vector_a_subgraph_parameter_holds_its_declared_precision";
    private static final String SUBGRAPH_NUMBER_PARAMETERS_HOLD_THEIR_DECLARED_TYPE = "double_vector_subgraph_number_parameters_hold_their_declared_type";
    private static final String AN_EXEC_SUBGRAPH_CALL_BINDS_THE_DECLARED_NUMBER_TYPE = "double_vector_an_exec_subgraph_call_binds_the_declared_number_type";
    private static final String COERCE_CONVERTS_BETWEEN_PRECISIONS_AT_THE_SAME_WIDTH_ONLY = "double_vector_coerce_converts_between_precisions_at_the_same_width_only";

    public static void registerFunctions() {
        KGGameTests.registerFunction(A_FAR_POSITION_STAYS_EXACT_THROUGH_THE_VECTOR_NODES, DoubleVectorGameTest::aFarPositionStaysExactThroughTheVectorNodes);
        KGGameTests.registerFunction(A_POSITION_BLOCK_READS_A_FAR_ENTITY_AT_ITS_PRECISION, DoubleVectorGameTest::aPositionBlockReadsAFarEntityAtItsPrecision);
        KGGameTests.registerFunction(FAR_SCALARS_STAY_WHOLE_IN_THE_DOUBLE_PATH, DoubleVectorGameTest::farScalarsStayWholeInTheDoublePath);
        KGGameTests.registerFunction(EVERY_VECTOR_NODE_ANSWERS_IN_DOUBLE_WHAT_IT_ANSWERS_IN_FLOAT, DoubleVectorGameTest::everyVectorNodeAnswersInDoubleWhatItAnswersInFloat);
        KGGameTests.registerFunction(A_DOUBLE_SURVIVES_A_SAVE_AND_A_FLOAT_IS_WRITTEN_AS_BEFORE, DoubleVectorGameTest::aDoubleSurvivesASaveAndAFloatIsWrittenAsBefore);
        KGGameTests.registerFunction(A_VECTOR_VARIABLE_OR_CONSTANT_NODE_KEEPS_ANY_WIDTH_THROUGH_A_SAVE, DoubleVectorGameTest::aVectorVariableOrConstantNodeKeepsAnyWidthThroughASave);
        KGGameTests.registerFunction(ANY_VECTOR_CONNECTS_TO_ANY_VECTOR_ACROSS_PRECISION, DoubleVectorGameTest::anyVectorConnectsToAnyVectorAcrossPrecision);
        KGGameTests.registerFunction(SWITCHING_PRECISION_KEEPS_CONSTANTS_AND_WIRES, DoubleVectorGameTest::switchingPrecisionKeepsConstantsAndWires);
        KGGameTests.registerFunction(THE_SAME_VECTOR_IS_EQUAL_ACROSS_PRECISION, DoubleVectorGameTest::theSameVectorIsEqualAcrossPrecision);
        KGGameTests.registerFunction(A_POSITION_NODE_STARTS_DOUBLE_WHEN_PLACED_AND_KEEPS_WHAT_WAS_SAVED, DoubleVectorGameTest::aPositionNodeStartsDoubleWhenPlacedAndKeepsWhatWasSaved);
        KGGameTests.registerFunction(POSITION_NODES_READ_AND_ANSWER_FAR_POSITIONS_WHOLE, DoubleVectorGameTest::positionNodesReadAndAnswerFarPositionsWhole);
        KGGameTests.registerFunction(A_FAR_POSITION_TYPED_INTO_A_MINECRAFT_NODE_STAYS_WHOLE, DoubleVectorGameTest::aFarPositionTypedIntoAMinecraftNodeStaysWhole);
        KGGameTests.registerFunction(SET_VARIABLE_STORES_THE_DECLARED_TYPE, DoubleVectorGameTest::setVariableStoresTheDeclaredType);
        KGGameTests.registerFunction(A_SUBGRAPH_PARAMETER_HOLDS_ITS_DECLARED_PRECISION, DoubleVectorGameTest::aSubgraphParameterHoldsItsDeclaredPrecision);
        KGGameTests.registerFunction(SUBGRAPH_NUMBER_PARAMETERS_HOLD_THEIR_DECLARED_TYPE, DoubleVectorGameTest::subgraphNumberParametersHoldTheirDeclaredType);
        KGGameTests.registerFunction(AN_EXEC_SUBGRAPH_CALL_BINDS_THE_DECLARED_NUMBER_TYPE, DoubleVectorGameTest::anExecSubgraphCallBindsTheDeclaredNumberType);
        KGGameTests.registerFunction(COERCE_CONVERTS_BETWEEN_PRECISIONS_AT_THE_SAME_WIDTH_ONLY, DoubleVectorGameTest::coerceConvertsBetweenPrecisionsAtTheSameWidthOnly);
    }

    public static void register(RegisterGameTestsEvent event, Holder<TestEnvironmentDefinition<?>> environment) {
        TestData<Holder<TestEnvironmentDefinition<?>>> d = KGGameTests.defaultTestData(environment);
        for (String p : new String[]{
                A_FAR_POSITION_STAYS_EXACT_THROUGH_THE_VECTOR_NODES, A_POSITION_BLOCK_READS_A_FAR_ENTITY_AT_ITS_PRECISION, FAR_SCALARS_STAY_WHOLE_IN_THE_DOUBLE_PATH,
                A_DOUBLE_SURVIVES_A_SAVE_AND_A_FLOAT_IS_WRITTEN_AS_BEFORE, A_VECTOR_VARIABLE_OR_CONSTANT_NODE_KEEPS_ANY_WIDTH_THROUGH_A_SAVE, ANY_VECTOR_CONNECTS_TO_ANY_VECTOR_ACROSS_PRECISION,
                SWITCHING_PRECISION_KEEPS_CONSTANTS_AND_WIRES, THE_SAME_VECTOR_IS_EQUAL_ACROSS_PRECISION, A_POSITION_NODE_STARTS_DOUBLE_WHEN_PLACED_AND_KEEPS_WHAT_WAS_SAVED, POSITION_NODES_READ_AND_ANSWER_FAR_POSITIONS_WHOLE,
                A_FAR_POSITION_TYPED_INTO_A_MINECRAFT_NODE_STAYS_WHOLE, SET_VARIABLE_STORES_THE_DECLARED_TYPE, A_SUBGRAPH_PARAMETER_HOLDS_ITS_DECLARED_PRECISION,
                SUBGRAPH_NUMBER_PARAMETERS_HOLD_THEIR_DECLARED_TYPE, AN_EXEC_SUBGRAPH_CALL_BINDS_THE_DECLARED_NUMBER_TYPE, COERCE_CONVERTS_BETWEEN_PRECISIONS_AT_THE_SAME_WIDTH_ONLY
        }) {
            KGGameTests.registerFunctionTest(event, p, KGGameTests.functionKey(p), d);
        }
        KGGameTests.registerFunctionTest(event, EVERY_VECTOR_NODE_ANSWERS_IN_DOUBLE_WHAT_IT_ANSWERS_IN_FLOAT, KGGameTests.functionKey(EVERY_VECTOR_NODE_ANSWERS_IN_DOUBLE_WHAT_IT_ANSWERS_IN_FLOAT),
                KGGameTests.defaultTestData(environment, 1200));
    }

    /** Past 2^24, where a float has no fractional part left — and past 8.4M, where it has none at the half. */
    private static final double FAR_X = 20_000_000.5;
    private static final double FAR_Z = -29_999_999.5;

    private DoubleVectorGameTest() {
    }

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

        // the same graph in float
        setOption(make, VectorPrecision.OPTION, VectorPrecision.FLOAT);
        setInputConstant(add, "b", new Vector3f(0.25f, 0, 0.125f));
        Object x = eval(g, split, "x");
        assertTrue(helper, "float x is a Float, got " + x, x instanceof Float);
        assertTrue(helper, "float x loses the fraction, got " + x, ((Float) x).doubleValue() != 20_000_000.75);
        helper.succeed();
    }

    public static void aPositionBlockReadsAFarEntityAtItsPrecision(GameTestHelper helper) {
        Entity pig = EntityTypes.PIG.create(helper.getLevel(), EntitySpawnReason.TRIGGERED);
        if (pig == null) {
            helper.fail("no pig");
            return;
        }
        pig.setPos(FAR_X + 0.3, 64.7, FAR_Z - 0.1);
        for (Class<? extends BlockNode> cls : List.of(EntityInfoBlocks.Position.class, EntityInfoBlocks.EyePosition.class)) {
            Vec3 at = cls == EntityInfoBlocks.Position.class ? pig.position() : pig.getEyePosition();
            for (VectorPrecision precision : VectorPrecision.values()) {
                BlueprintGraph g = newGraph();
                NodeModel info = addNode(g, EntityInfoNode.class);
                setInputConstant(info, "target", pig);
                NodeModel block = addBlock(g, info, cls);
                setOption(block, VectorPrecision.OPTION, precision);
                Object value = new GraphExecutor(g).evaluate(block.getOutputsById().get("value"), Object.class);
                Object expected = precision == VectorPrecision.DOUBLE
                        ? new Vector3d(at.x, at.y, at.z)
                        : new Vector3f((float) at.x, (float) at.y, (float) at.z);
                assertEq(helper, cls.getSimpleName() + " " + precision, expected, value);
            }
        }
        helper.succeed();
    }

    /**
     * The bounds, step or scale that go with a far position are far too. At 20,000,000 a float steps by 2, so
     * a narrowed 1-block range would be read 2 or 4 blocks wide.
     */
    public static void farScalarsStayWholeInTheDoublePath(GameTestHelper helper) {
        double lo = 20_000_000.25;
        double hi = 20_000_001.25;
        assertEq(helper, "Clamp to far bounds", 20_000_001.25,
                x(far(VectorMathNodes.Clamp.class, "in", new Vector3d(20_000_003.5, lo, lo), "min", lo, "max", hi)));
        assertEq(helper, "Wrap into far bounds", 20_000_001.0,
                x(far(VectorMathNodes.Wrap.class, "in", new Vector3d(20_000_002.0, lo, lo), "min", lo, "max", hi)));
        // these two scale by step / length, so the last bit may round; a narrowed step is off by 0.5
        assertNear(helper, "ClampLength to a far length", 20_000_000.5,
                x(far(VectorGeometryNodes.ClampLength.class, "in", new Vector3d(30_000_000, 0, 0), "min", 0d, "max", 20_000_000.5)));
        assertNear(helper, "MoveTowards by a far step", 20_000_000.5,
                x(far(VectorGeometryNodes.MoveTowards.class, "from", new Vector3d(), "to", new Vector3d(30_000_000, 0, 0),
                        "maxDelta", 20_000_000.5)));
        assertEq(helper, "Scale by a far factor", 20_000_000.5,
                x(far(VectorNodes.Scale.class, "in", new Vector3d(1, 0, 0), "scale", 20_000_000.5)));
        assertEq(helper, "Lerp by a double t", 33_554_432 * 0.1,
                x(far(VectorNodes.Lerp.class, "a", new Vector3d(), "b", new Vector3d(33_554_432, 0, 0), "t", 0.1)));
        assertEq(helper, "NearlyEquals with an epsilon a float rounds up", false,
                far(VectorGeometryNodes.NearlyEquals.class, "a", new Vector3d(FAR_X, 0, 0), "b", new Vector3d(FAR_X - 0.25, 0, 0),
                        "epsilon", 0.2499999999));
        assertEq(helper, "a far position rotated by the identity", new Vector3d(FAR_X, 64.25, FAR_Z),
                far(QuaternionNodes.RotateVector.class, "in", new Vector3d(FAR_X, 64.25, FAR_Z)));
        // half a turn about y is exact in float too (0, 1, 0, 0): only the double path keeps the fractions
        assertEq(helper, "a far position turned half about y", new Vector3d(-FAR_X, 64.25, -FAR_Z),
                far(QuaternionNodes.RotateVector.class, "q", new Quaternionf(0f, 1f, 0f, 0f),
                        "in", new Vector3d(FAR_X, 64.25, FAR_Z)));
        helper.succeed();
    }

    /** {@code cls}'s {@code out}, with each named input fed its value through a wire of the value's own type. */
    private static Object far(Class<? extends Node> cls, Object... inputs) {
        BlueprintGraph g = newGraph();
        NodeModel node = addNode(g, cls);
        for (int i = 0; i < inputs.length; i += 2) {
            Object value = inputs[i + 1];
            wire(g, node.getInputsById().get((String) inputs[i]),
                    valueSource(g.graphModel, "v" + i, value.getClass(), value));
        }
        return eval(g, node, "out");
    }

    private static Object x(Object vector) {
        return vector instanceof Vector3d v ? (Object) v.x : "not a Vector3d: " + vector;
    }

    private static void assertNear(GameTestHelper helper, String label, double expected, Object actual) {
        assertTrue(helper, label + ": expected " + expected + ", got " + actual,
                actual instanceof Double d && Math.abs(d - expected) < 1e-6);
    }

    /** Catches a double path that differs from the float one it mirrors. */
    public static void everyVectorNodeAnswersInDoubleWhatItAnswersInFloat(GameTestHelper helper) {
        Random rnd = new Random(0x91_0091L);
        List<String> failures = new ArrayList<>();
        int compared = 0;
        for (Class<? extends Node> cls : vectorNodes()) {
            for (Map.Entry<String, Object> variant : variants(cls)) {
                for (int s = 0; s < 24; s++) {
                    BlueprintGraph gf = newGraph();
                    BlueprintGraph gd = newGraph();
                    NodeModel nf = addNode(gf, cls);
                    NodeModel nd = addNode(gd, cls);
                    // Make and ToVec answer in the precision they are set to, not the one that arrives
                    boolean hasPrecision = option(nd, VectorPrecision.OPTION) != null;
                    if (hasPrecision) {
                        setOption(nf, VectorPrecision.OPTION, VectorPrecision.FLOAT);
                        setOption(nd, VectorPrecision.OPTION, VectorPrecision.DOUBLE);
                    }
                    if (variant != null) {
                        setOption(nf, variant.getKey(), variant.getValue());
                        setOption(nd, variant.getKey(), variant.getValue());
                    }
                    if (!fillInputs(nf, nd, s, rnd) && !hasPrecision) break;
                    boolean fixedFloat = fixedFloatOutputs(cls);
                    for (PortModel out : nf.getOutputsByDisplayOrder()) {
                        Object f = evaluate(gf, out);
                        Object d = evaluate(gd, nd.getOutputsById().get(out.getPortId()));
                        String problem = compare(f, d, fixedFloat);
                        if (problem != null && cls == VectorGeometryNodes.AngleBetween.class
                                && (s % 6 == 3 || s % 6 == 4)) {
                            // Parallel or opposite inputs: the true angle is known, and acos near ±1
                            // turns float's last-bit rounding into hundredths of a degree. The double
                            // answer has to be at least as close to the truth, not close to float.
                            problem = noFurtherFrom(s % 6 == 3 ? 0d : 180d, f, d);
                        }
                        compared++;
                        if (problem != null) {
                            failures.add(cls.getSimpleName() + (variant == null ? "" : " " + variant) + " set " + s
                                    + "." + out.getPortId() + ": " + problem);
                        }
                    }
                }
            }
        }
        assertTrue(helper, "compared something", compared > 1000);
        if (!failures.isEmpty()) {
            helper.fail(failures.size() + " of " + compared + " differ, first: "
                    + String.join("\n", failures.subList(0, Math.min(6, failures.size()))));
            return;
        }
        helper.succeed();
    }

    public static void aDoubleSurvivesASaveAndAFloatIsWrittenAsBefore(GameTestHelper helper) {
        var provider = Platform.getFrozenRegistry();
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

        CompoundTag saved = save(g.graphModel, provider);
        BlueprintGraph loaded = newGraph();
        load(loaded.graphModel, saved, provider);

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

    /**
     * A VECTOR variable's initial value and a VECTOR constant node are read back with nothing but the type,
     * so any width, and double, has to survive on the codec registered for the type.
     */
    public static void aVectorVariableOrConstantNodeKeepsAnyWidthThroughASave(GameTestHelper helper) {
        var provider = Platform.getFrozenRegistry();
        BlueprintGraph g = newGraph();
        Map<String, Object> values = Map.of(
                "v2", new Vector2f(1.5f, -2.25f),
                "v3", new Vector3f(1.5f, -2.25f, 3.125f),
                "v4", new Vector4f(1.5f, -2.25f, 3.125f, 4f),
                "v3d", new Vector3d(FAR_X, 64.25, FAR_Z));
        values.forEach((name, value) -> g.graphModel.createVariable(name, KGTypeHandles.VECTOR, value, VariableKind.LOCAL));
        var c4 = g.graphModel.createConstantNode("c4", new Vector2f(0, 0), KGTypeHandles.VECTOR, new Vector4f(9, 8, 7, 6));
        var c2d = g.graphModel.createConstantNode("c2d", new Vector2f(0, 0), KGTypeHandles.VECTOR, new Vector2d(FAR_X, FAR_Z));

        CompoundTag saved = save(g.graphModel, provider);
        BlueprintGraph loaded = newGraph();
        load(loaded.graphModel, saved, provider);

        int seen = 0;
        for (VariableDeclarationModelBase v : loaded.graphModel.getGraphVariableModels()) {
            if (!values.containsKey(v.getName())) continue;
            seen++;
            var init = v.getInitializationModel();
            assertTrue(helper, v.getName() + " lost its initial value", init != null && !init.isDeserializeFailed());
            assertEq(helper, v.getName() + " initial value", values.get(v.getName()), init.getValue());
            assertEq(helper, v.getName() + " read by a node", values.get(v.getName()),
                    evaluate(loaded, varNode(loaded.graphModel, v).getOutputPort()));
        }
        assertEq(helper, "variables read back", values.size(), seen);
        for (var c : List.of(Map.entry(c4, (Object) new Vector4f(9, 8, 7, 6)), Map.entry(c2d, (Object) new Vector2d(FAR_X, FAR_Z)))) {
            var node = (ConstantNodeModel) loaded.graphModel.getModel(c.getKey().getNodeModel().getUid());
            assertTrue(helper, "constant node lost its value", node.getConstant() != null && !node.getConstant().isDeserializeFailed());
            assertEq(helper, "constant node value", c.getValue(), node.getConstant().getValue());
            assertEq(helper, "constant node read by a node", c.getValue(), evaluate(loaded, node.getOutputPort()));
        }
        g.graphModel.createVariable("unwritten", KGTypeHandles.VECTOR, new Vector2f(3, 4), VariableKind.OUTPUT);
        assertEq(helper, "an output nothing writes", new Vector2f(3, 4), new GraphExecutor(g).runOutputs().get("unwritten"));

        // the form every saved graph already has
        var v3 = new TypeConstant();
        v3.init(KGTypeHandles.VECTOR);
        v3.setValue(new Vector3f(1.5f, -2.25f, 3.125f));
        var legacy = new ListTag();
        for (float f : new float[]{1.5f, -2.25f, 3.125f}) legacy.add(FloatTag.valueOf(f));
        assertEq(helper, "a Vector3 is written as three floats", legacy, TypeConstant.serializeConstant(v3, provider).get("value"));
        var tag = new CompoundTag();
        tag.putString("type", KGTypeHandles.VECTOR.getIdentification());
        var two = new ListTag();
        two.add(FloatTag.valueOf(1.5f));
        two.add(FloatTag.valueOf(-2.25f));
        tag.put("value", two);
        var read = TypeConstant.deserializeConstant(tag, provider);
        assertTrue(helper, "a two-float VECTOR tag reads on the type alone",
                read != null && !read.isDeserializeFailed() && new Vector2f(1.5f, -2.25f).equals(read.getValue()));
        helper.succeed();
    }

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

    public static void theSameVectorIsEqualAcrossPrecision(GameTestHelper helper) {
        List<Object[]> equal = List.of(
                new Object[]{new Vector2f(1.5f, -2), new Vector2d(1.5, -2)},
                new Object[]{new Vector3f(1.5f, 64, -2.25f), new Vector3d(1.5, 64, -2.25)},
                new Object[]{new Vector4f(1, 2, 3, 0.1f), new Vector4d(1, 2, 3, 0.1f)});
        List<Object[]> different = List.of(
                new Object[]{new Vector3f(1.5f, 64, 0), new Vector3d(1.5, 64, 1e-9)},
                new Object[]{new Vector3f((float) FAR_X, 0, 0), new Vector3d(FAR_X, 0, 0)},
                new Object[]{new Vector2f(1, 2), new Vector3d(1, 2, 0)},
                new Object[]{1f, new Vector3d(1, 0, 0)});
        for (boolean same : new boolean[]{true, false}) {
            for (Object[] pair : same ? equal : different) {
                for (boolean swap : new boolean[]{false, true}) {
                    Object a = pair[swap ? 1 : 0], b = pair[swap ? 0 : 1];
                    String at = a.getClass().getSimpleName() + a + " and " + b.getClass().getSimpleName() + b;
                    assertEq(helper, at + ": Equals", same, far(EqualsNode.class, "in1", a, "in2", b));
                    assertEq(helper, at + ": Not Equals", !same, far(NotEqualsNode.class, "a", a, "b", b));
                    List<Object> list = List.of("first", a);
                    assertEq(helper, at + ": List Contains", same, inList(ListContainsNode.class, list, b));
                    assertEq(helper, at + ": List Index Of", same ? 1 : -1, inList(ListIndexOfNode.class, list, b));
                    assertEq(helper, at + ": List Remove", same ? List.of("first") : list, inList(ListRemoveNode.class, list, b));
                }
            }
        }
        assertEq(helper, "a whole number is found whatever its type", 1, inList(ListIndexOfNode.class, List.of(4, 5), 5f));
        helper.succeed();
    }

    private static Object inList(Class<? extends Node> cls, List<Object> list, Object value) {
        BlueprintGraph g = newGraph();
        NodeModel node = addNode(g, cls);
        wire(g, node.getInputsById().get("list"), valueSource(g.graphModel, "list", List.class, list));
        wire(g, node.getInputsById().get("value"), valueSource(g.graphModel, "value", value.getClass(), value));
        return eval(g, node, "out");
    }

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

        CompoundTag saved = save(g.graphModel, provider);
        BlueprintGraph loaded = newGraph();
        load(loaded.graphModel, saved, provider);
        assertEq(helper, "DOUBLE loads as DOUBLE", VectorPrecision.DOUBLE,
                option((NodeModel) loaded.graphModel.getModel(placed.getUid()), VectorPrecision.OPTION));
        assertEq(helper, "FLOAT loads as FLOAT", VectorPrecision.FLOAT,
                option((NodeModel) loaded.graphModel.getModel(keptFloat.getUid()), VectorPrecision.OPTION));
        assertEq(helper, "the block loads as DOUBLE", VectorPrecision.DOUBLE,
                option((NodeModel) loaded.graphModel.getModel(block.getUid()), VectorPrecision.OPTION));

        var copy = g.graphModel.copyElements(List.of(keptFloat), provider);
        List<GraphElementModel> pasted = g.graphModel.pasteElements(copy, new Vector2f(40, 40));
        assertEq(helper, "one node pasted", 1, pasted.size());
        assertEq(helper, "a pasted FLOAT node stays FLOAT", VectorPrecision.FLOAT,
                option((NodeModel) pasted.get(0), VectorPrecision.OPTION));
        helper.succeed();
    }

    public static void positionNodesReadAndAnswerFarPositionsWhole(GameTestHelper helper) {
        BlueprintGraph g = newGraph();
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

        NodeModel to = addRegisteredNode(g, BlockPosNodes.ToVector.class);
        setInputConstant(to, "in", new BlockPos(29_999_999, 64, -29_999_999));
        assertEq(helper, "far block centre", new Vector3d(29_999_999.5, 64.5, -29_999_998.5),
                evaluate(g, to.getOutputsById().get("out")));
        setOption(to, VectorPrecision.OPTION, VectorPrecision.FLOAT);
        Object narrowed = evaluate(g, to.getOutputsById().get("out"));
        assertTrue(helper, "at FLOAT the old Vector3f, got " + narrowed, narrowed instanceof Vector3f);
        helper.succeed();
    }

    public static void aFarPositionTypedIntoAMinecraftNodeStaysWhole(GameTestHelper helper) {
        var provider = Platform.getFrozenRegistry();
        // a float holds neither: x would round to 20000002 and z to -20000000
        Vector3d far = new Vector3d(20_000_001.5, 64.75, -20_000_000.5);
        BlueprintGraph g = newGraph();
        List<NodeModel> placed = new ArrayList<>();
        for (var entry : VectorGoldenGameTest.DOUBLE_SINCE.entrySet()) {
            NodeModel node = addRegisteredNode(g, entry.getKey());
            for (String port : entry.getValue()) {
                assertEq(helper, entry.getKey().getSimpleName() + "." + port, KGTypeHandles.VEC3D,
                        node.getInputsById().get(port).getDataTypeHandle());
                setInputConstant(node, port, new Vector3d(far));
            }
            placed.add(node);
        }

        BlueprintGraph loaded = newGraph();
        load(loaded.graphModel, save(g.graphModel, provider), provider);
        NodeModel fromVector = null;
        for (NodeModel node : placed) {
            var reloaded = (NodeModel) loaded.graphModel.getModel(node.getUid());
            Class<?> type = ((ICustomNodeModel) reloaded).getNode().getClass();
            for (String port : VectorGoldenGameTest.DOUBLE_SINCE.get(type)) {
                assertEq(helper, type.getSimpleName() + "." + port + " after a save", far,
                        reloaded.getInputConstantsById().get(port).getValue());
            }
            if (type == BlockPosNodes.FromVector.class) fromVector = reloaded;
        }
        assertTrue(helper, "the block position node was placed", fromVector != null);
        assertEq(helper, "the block holding it", new BlockPos(20_000_001, 64, -20_000_001),
                evaluate(loaded, fromVector.getOutputsById().get("out")));
        helper.succeed();
    }

    public static void setVariableStoresTheDeclaredType(GameTestHelper helper) {
        BlueprintGraph g = newGraph();
        NodeModel far = addNode(g, VectorNodes.Make.class);
        setOption(far, VectorPrecision.OPTION, VectorPrecision.DOUBLE);
        setInputConstant(far, "x", FAR_X);
        setInputConstant(far, "y", 64.25);
        setInputConstant(far, "z", FAR_Z);
        NodeModel near = addNode(g, VectorNodes.Make.class);
        setInputConstant(near, "x", 1.5f);
        setInputConstant(near, "y", 2.25f);
        setInputConstant(near, "z", 3.125f);
        NodeModel two = addNode(g, VectorNodes.Make2.class);
        setInputConstant(two, "x", 1.5f);
        setInputConstant(two, "y", 2.25f);
        NodeModel four = addNode(g, VectorNodes.Make4.class);
        setOption(four, VectorPrecision.OPTION, VectorPrecision.DOUBLE);
        setInputConstant(four, "x", FAR_X);
        setInputConstant(four, "y", 2d);
        setInputConstant(four, "z", 3d);
        setInputConstant(four, "w", 4d);
        NodeModel farLength = lengthOf(g, far);
        NodeModel doubleLength = lengthOf(g, makeX(g, VectorPrecision.DOUBLE, 2.7));
        NodeModel floatLength = lengthOf(g, makeX(g, VectorPrecision.FLOAT, 5.9f));
        NodeModel textLength = lengthOf(g, makeX(g, VectorPrecision.DOUBLE, 2.5));

        Map<String, Map.Entry<TypeHandle, PortModel>> sets = new LinkedHashMap<>();
        sets.put("asFloat", Map.entry(KGTypeHandles.VEC3, out(far)));
        sets.put("asDouble", Map.entry(KGTypeHandles.VEC3D, out(near)));
        sets.put("anyVector", Map.entry(KGTypeHandles.VECTOR, out(far)));
        sets.put("widened", Map.entry(KGTypeHandles.VEC3, out(two)));
        sets.put("narrowed", Map.entry(KGTypeHandles.VEC2, out(four)));
        sets.put("asFloatNumber", Map.entry(TypeHandles.FLOAT, out(farLength)));
        sets.put("asDoubleNumber", Map.entry(TypeHandles.DOUBLE, out(farLength)));
        sets.put("asInt", Map.entry(TypeHandles.INT, out(doubleLength)));
        sets.put("asLong", Map.entry(TypeHandles.LONG, out(floatLength)));
        sets.put("asText", Map.entry(TypeHandles.STRING, out(textLength)));
        // a declared class outside the numeric lane, fed from the lane
        sets.put("asShort", Map.entry(TypeHandleHelpers.fromType(Short.class), out(doubleLength)));
        // a number published as an object rather than in the numeric lane
        sets.put("fromObjectLane", Map.entry(TypeHandles.INT, valueSource(g.graphModel, "boxedSource", Double.class, 9.9)));

        NodeModel entry = addNode(g, EntryNode.class);
        PortModel next = entry.getOutputsById().get("next");
        for (var target : sets.entrySet()) {
            var declared = target.getValue().getKey();
            var variable = (VariableDeclarationModelBase) g.graphModel.createVariable(
                    target.getKey(), declared, declared.getDefaultValue(), VariableKind.LOCAL);
            NodeModel set = addNode(g, SetVarNode.class);
            SetVarNode.prefill(set, variable);
            wire(g, set.getInputsById().get("value"), target.getValue().getValue());
            wire(g, set.getInputsById().get("trigger"), next);
            next = set.getOutputsById().get("next");
        }

        for (boolean cells : new boolean[]{true, false}) {
            GraphExecutor exec = new GraphExecutor(g);
            exec.setOptimisationEnabled(GraphExecutor.Opt.VARIABLE_CELLS, cells);
            exec.executeFrom(entry);
            var store = exec.getEnvironment().variables();
            String mode = cells ? " (cells)" : " (no cells)";
            double farLen = Math.sqrt(FAR_X * FAR_X + 64.25 * 64.25 + FAR_Z * FAR_Z);
            assertEq(helper, "a Vector3 variable set from double math holds floats" + mode,
                    new Vector3f((float) FAR_X, 64.25f, (float) FAR_Z), store.get("asFloat"));
            assertEq(helper, "a Vector3D variable set from float math holds doubles" + mode,
                    new Vector3d(1.5, 2.25, 3.125), store.get("asDouble"));
            assertEq(helper, "a VECTOR variable keeps the double" + mode, new Vector3d(FAR_X, 64.25, FAR_Z),
                    store.get("anyVector"));
            assertEq(helper, "a Vector3 variable set from a Vector2 is zero-filled" + mode,
                    new Vector3f(1.5f, 2.25f, 0f), store.get("widened"));
            assertEq(helper, "a Vector2 variable set from a double Vector4 keeps the first two as floats" + mode,
                    new Vector2f((float) FAR_X, 2f), store.get("narrowed"));
            assertEq(helper, "a Float variable set from a double holds a Float" + mode, (float) farLen,
                    store.get("asFloatNumber"));
            assertEq(helper, "a Double variable keeps the double whole" + mode, farLen, store.get("asDoubleNumber"));
            assertEq(helper, "an Int variable set from 2.7 holds 2" + mode, 2, store.get("asInt"));
            assertEq(helper, "a Long variable set from 5.9f holds 5" + mode, 5L, store.get("asLong"));
            assertEq(helper, "a String variable holds the number's text" + mode, "2.5", store.get("asText"));
            assertEq(helper, "a Short variable set from 2.7 holds 2" + mode, (short) 2, store.get("asShort"));
            assertEq(helper, "an Int variable set from a boxed 9.9 holds 9" + mode, 9, store.get("fromObjectLane"));
        }
        helper.succeed();
    }

    private static PortModel out(NodeModel node) {
        return node.getOutputsById().get("out");
    }

    private static NodeModel makeX(BlueprintGraph g, VectorPrecision precision, Object x) {
        NodeModel make = addNode(g, VectorNodes.Make.class);
        setOption(make, VectorPrecision.OPTION, precision);
        setInputConstant(make, "x", x);
        return make;
    }

    private static NodeModel lengthOf(BlueprintGraph g, NodeModel vector) {
        NodeModel length = addNode(g, VectorNodes.Length.class);
        wire(g, length.getInputsById().get("in"), vector.getOutputsById().get("out"));
        return length;
    }

    public static void aSubgraphParameterHoldsItsDeclaredPrecision(GameTestHelper helper) {
        BlueprintGraph g = newGraph();
        var fn = subgraphOf(g.graphModel);
        var param = (VariableDeclarationModelBase) fn.createVariable(
                "p", KGTypeHandles.VEC3, new Vector3f(), VariableKind.INPUT);
        // a VECTOR output keeps whatever it is handed, so it shows what the parameter held
        var result = (VariableDeclarationModelBase) fn.createVariable(
                "r", KGTypeHandles.VECTOR, new Vector3f(), VariableKind.OUTPUT);
        fn.createWire(varNode(fn, result).getInputPort(), varNode(fn, param).getOutputPort());

        NodeModel far = addNode(g, VectorNodes.Make.class);
        setOption(far, VectorPrecision.OPTION, VectorPrecision.DOUBLE);
        setInputConstant(far, "x", FAR_X);
        setInputConstant(far, "y", 64.25);
        setInputConstant(far, "z", FAR_Z);
        var call = callNode(g.graphModel, fn, "f");
        wire(g, call.getInputsById().get(pin(param)), far.getOutputsById().get("out"));

        assertEq(helper, "the parameter held floats", new Vector3f((float) FAR_X, 64.25f, (float) FAR_Z),
                evaluate(g, call.getOutputsById().get(pin(result))));
        helper.succeed();
    }

    public static void subgraphNumberParametersHoldTheirDeclaredType(GameTestHelper helper) {
        BlueprintGraph g = newGraph();
        var fn = subgraphOf(g.graphModel);
        var asFloat = (VariableDeclarationModelBase) fn.createVariable("f", TypeHandles.FLOAT, 0f, VariableKind.INPUT);
        // a Number output keeps whatever it is handed, so it shows what the parameter held
        var held = (VariableDeclarationModelBase) fn.createVariable(
                "held", TypeHandleHelpers.fromType(Number.class), null, VariableKind.OUTPUT);
        fn.createWire(varNode(fn, held).getInputPort(), varNode(fn, asFloat).getOutputPort());
        var whole = (VariableDeclarationModelBase) fn.createVariable("d", TypeHandles.DOUBLE, 0d, VariableKind.INPUT);
        var asInt = (VariableDeclarationModelBase) fn.createVariable("i", TypeHandles.INT, 0, VariableKind.OUTPUT);
        fn.createWire(varNode(fn, asInt).getInputPort(), varNode(fn, whole).getOutputPort());

        NodeModel length = lengthOf(g, makeX(g, VectorPrecision.DOUBLE, 2.7));
        var call = callNode(g.graphModel, fn, "f");
        wire(g, call.getInputsById().get(pin(asFloat)), length.getOutputsById().get("out"));
        wire(g, call.getInputsById().get(pin(whole)), length.getOutputsById().get("out"));

        Object f = evaluate(g, call.getOutputsById().get(pin(held)));
        assertTrue(helper, "a Float parameter bound a double holds a Float, got " + f,
                f instanceof Float v && v == (float) Math.sqrt(2.7 * 2.7));
        assertEq(helper, "an Int output written a double leaves as an Integer", 2,
                evaluate(g, call.getOutputsById().get(pin(asInt))));
        helper.succeed();
    }

    public static void anExecSubgraphCallBindsTheDeclaredNumberType(GameTestHelper helper) {
        BlueprintGraph g = newGraph();
        var fn = subgraphOf(g.graphModel);
        var execIn = execVar(fn, "execIn", VariableKind.INPUT);
        var execOut = execVar(fn, "execOut", VariableKind.OUTPUT);
        var asFloat = dataVar(fn, "f", float.class, 0f, VariableKind.INPUT);
        var held = (VariableDeclarationModelBase) fn.createVariable(
                "held", TypeHandleHelpers.fromType(Number.class), null, VariableKind.OUTPUT);
        // inner: execIn -> held = f -> execOut
        NodeModel setHeld = addNode(fn.getGraph(), SetVarNode.class);
        SetVarNode.prefill(setHeld, held);
        fn.createWire(setHeld.getInputsById().get("value"), varNode(fn, asFloat).getOutputPort());
        fn.createWire(setHeld.getInputsById().get("trigger"), varNode(fn, execIn).getOutputPort());
        fn.createWire(varNode(fn, execOut).getInputPort(), setHeld.getOutputsById().get("next"));

        var call = callNode(g.graphModel, fn, "f");
        wire(g, call.getInputsById().get(pin(asFloat)), out(lengthOf(g, makeX(g, VectorPrecision.DOUBLE, 2.7))));
        NodeModel entry = addNode(g, EntryNode.class);
        wire(g, call.getInputsById().get(pin(execIn)), entry.getOutputsById().get("next"));
        var result = (VariableDeclarationModelBase) g.graphModel.createVariable(
                "result", TypeHandleHelpers.fromType(Number.class), null, VariableKind.LOCAL);
        NodeModel setResult = addNode(g, SetVarNode.class);
        SetVarNode.prefill(setResult, result);
        wire(g, setResult.getInputsById().get("value"), call.getOutputsById().get(pin(held)));
        wire(g, setResult.getInputsById().get("trigger"), call.getOutputsById().get(pin(execOut)));

        GraphExecutor exec = new GraphExecutor(g);
        exec.executeFrom(entry);
        Object f = exec.getEnvironment().variables().get("result");
        assertTrue(helper, "the Float parameter held a Float, got " + f,
                f instanceof Float v && v == (float) Math.sqrt(2.7 * 2.7));
        helper.succeed();
    }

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

    private static List<Class<? extends Node>> vectorNodes() {
        List<Class<? extends Node>> out = new ArrayList<>();
        for (Class<? extends Node> cls : BlueprintGraph.NODE_REGISTRY.getNodeClasses()) {
            if (cls.getName().startsWith("com.lowdragmc.kilagraph.blueprint.nodes.vector.")
                    || cls.getName().startsWith("com.lowdragmc.kilagraph.blueprint.nodes.quaternion.")) {
                out.add(cls);
            }
        }
        out.sort(Comparator.comparing(Class::getName));
        return out;
    }

    /** The default, then each value of each option on its own. */
    private static List<Map.Entry<String, Object>> variants(Class<? extends Node> cls) {
        List<Map.Entry<String, Object>> out = new ArrayList<>();
        out.add(null);
        NodeModel node = addNode(newGraph(), cls);
        Node user = node instanceof ICustomNodeModel custom ? custom.getNode() : null;
        for (NodeOption o : node.getNodeOptions()) {
            if (o.id.equals(VectorPrecision.OPTION)) continue;
            Class<?> type = o.portModel.getDataTypeHandle().resolve() instanceof Class<?> c ? c : Object.class;
            List<String> choices = user instanceof INodeDescription d ? d.optionChoices(o.id) : List.of();
            List<Object> values = new ArrayList<>();
            if (type.isEnum()) {
                values.addAll(List.of(type.getEnumConstants()));
            } else if (!choices.isEmpty()) {
                values.addAll(choices);
            } else if (type == Integer.class || type == int.class) {
                for (int i = 0; i <= 4; i++) values.add(i);
            } else if (type == Boolean.class || type == boolean.class) {
                values.add(false);
                values.add(true);
            } else if (type == String.class) {
                values.addAll(List.of("zyx", "xxyy", "wzyx", "x", "yw"));
            }
            for (Object v : values) out.add(Map.entry(o.id, v));
        }
        return out;
    }

    /**
     * The same inputs on both nodes, as floats on one and as doubles on the other; false when the node takes
     * no vector. {@code set} picks the shape: random, zero vectors, all equal, parallel, opposite, or zero and
     * tiny numbers.
     */
    private static boolean fillInputs(NodeModel nf, NodeModel nd, int set, Random rnd) {
        int mode = set % 6;
        float[] first = null;
        boolean anyVector = false;
        for (PortModel in : nf.getInputsByDisplayOrder()) {
            String id = in.getPortId();
            if (id.startsWith(NodeOption.PORT_ID_PREFIX)) continue;
            TypeHandle h = in.getDataTypeHandle();
            if (h.equals(TypeHandles.EXECUTION_FLOW) || nf.getInputConstantsById().get(id) == null) continue;
            if (KGTypeHandles.isVector(h)) {
                int width = h.equals(KGTypeHandles.VECTOR) ? 2 + rnd.nextInt(3)
                        : h.equals(KGTypeHandles.VEC2) ? 2 : h.equals(KGTypeHandles.VEC4) ? 4 : 3;
                float[] v = new float[width];
                for (int i = 0; i < width; i++) {
                    float r = (rnd.nextFloat() * 2f - 1f) * 20f;
                    boolean shaped = first != null && i < first.length;
                    v[i] = switch (mode) {
                        case 1 -> 0f;
                        case 2 -> shaped ? first[i] : r;
                        case 3 -> shaped ? first[i] * 2.5f : r;
                        case 4 -> shaped ? -first[i] : r;
                        default -> r;
                    };
                }
                if (first == null) first = v.clone();
                setInputConstant(nf, id, Vectors.carrier(v));
                double[] d = new double[width];
                for (int i = 0; i < width; i++) d[i] = v[i];
                setInputConstant(nd, id, Vectors.carrierD(d));
                anyVector = true;
            } else if (h.resolve() == Float.class) {
                float f = mode == 5 ? (rnd.nextBoolean() ? 0f : 1e-7f) : rnd.nextFloat() * 2f;
                setInputConstant(nf, id, f);
                PortModel dIn = nd.getInputsById().get(id);
                boolean doublePin = dIn != null && dIn.getDataTypeHandle().resolve() == Double.class;
                setInputConstant(nd, id, doublePin ? (Object) (double) f : f);
            } else if (h.resolve() == Integer.class) {
                int i = rnd.nextInt(4);
                setInputConstant(nf, id, i);
                setInputConstant(nd, id, i);
            } else if (h.equals(KGTypeHandles.QUAT)) {
                Quaternionf q = new Quaternionf().rotateXYZ(rnd.nextFloat() * 6f - 3f, rnd.nextFloat() * 6f - 3f,
                        rnd.nextFloat() * 6f - 3f);
                setInputConstant(nf, id, new Quaternionf(q));
                setInputConstant(nd, id, new Quaternionf(q));
            }
        }
        return anyVector;
    }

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
        if (f instanceof Quaternionf q) {
            if (!(d instanceof Quaternionf p)) return "a quaternion should stay a Quaternionf, got " + d;
            return near(q.x, p.x) && near(q.y, p.y) && near(q.z, p.z) && near(q.w, p.w) ? null
                    : "expected ~" + q + ", got " + p;
        }
        return f == null ? (d == null ? null : "expected null, got " + d) : "unexpected output " + f;
    }

    /** Null when {@code d} is a Double no further from {@code truth} than {@code f}, else what is wrong. */
    private static String noFurtherFrom(double truth, Object f, Object d) {
        if (!(f instanceof Float ff) || !(d instanceof Double dd)) return "expected a Float and a Double, got " + f + ", " + d;
        return Math.abs(dd - truth) <= Math.abs(ff - truth) ? null
                : "expected no further from " + truth + " than " + ff + ", got " + dd;
    }

    private static boolean near(float f, double d) {
        if (Float.isNaN(f) || Double.isNaN(d)) return Float.isNaN(f) && Double.isNaN(d);
        if (Float.isInfinite(f) || Double.isInfinite(d)) return f == d;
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
