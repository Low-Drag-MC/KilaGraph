package com.lowdragmc.kilagraph.test.gametest.rendertypegraph;

import com.lowdragmc.kilagraph.rendertype.RenderTypeGraph;
import com.lowdragmc.kilagraph.rendertype.compiler.CompiledShaderGraph;
import com.lowdragmc.kilagraph.rendertype.compiler.InjectionSnippet;
import com.lowdragmc.kilagraph.rendertype.compiler.ShaderGraphCompiler;
import com.lowdragmc.kilagraph.rendertype.nodes.fragment.FragmentEmissionBlock;
import com.lowdragmc.kilagraph.rendertype.nodes.input.PositionNode;
import com.lowdragmc.kilagraph.rendertype.nodes.input.TiledWorldPositionNode;
import com.lowdragmc.kilagraph.rendertype.nodes.math.vector.TransformNode;
import com.lowdragmc.kilagraph.rendertype.nodes.vertex.VertexModelPositionBlock;
import com.lowdragmc.kilagraph.rendertype.runtime.KGTransformUniforms;
import com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers;
import com.lowdragmc.kilagraph.test.gametest.KGGameTests;
import com.lowdragmc.lowdraglib2.Platform;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.node.Node;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.NodeModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.NodeOption;
import net.minecraft.core.Holder;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.TestEnvironmentDefinition;
import net.minecraft.nbt.CompoundTag;
import net.neoforged.neoforge.event.RegisterGameTestsEvent;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.addBlock;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.addNode;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.addRegisteredNode;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.assertEq;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.assertFalse;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.assertTrue;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.setOption;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.wire;

/**
 * Shader positions far from the world's origin: the camera-relative space on Position and Transform, and the Tiled
 * World Position node with its integer camera block — in the graph's own program and in what an Iris shaderpack is
 * given. What the old options compile to is held byte for byte by {@link ShaderGoldenGameTest}; the arithmetic by
 * {@code FarPositionPrecisionTest}.
 */
public final class FarPositionShaderGameTest {
    private static final String NEVER_ADDS_THE_CAMERA = "far_position_camera_relative_never_adds_the_camera";
    private static final String TRANSFORM_IS_A_ROTATION = "far_position_transform_camera_relative_is_a_rotation";
    private static final String TILED_READS_THE_INTEGER_BLOCK = "far_position_tiled_reads_the_integer_camera_block";
    private static final String CHOICES_SURVIVE_A_SAVE = "far_position_new_choices_survive_a_save";

    public static void registerFunctions() {
        KGGameTests.registerFunction(NEVER_ADDS_THE_CAMERA, FarPositionShaderGameTest::cameraRelativeNeverAddsTheCamera);
        KGGameTests.registerFunction(TRANSFORM_IS_A_ROTATION, FarPositionShaderGameTest::transformToAndFromCameraRelativeIsARotationOnly);
        KGGameTests.registerFunction(TILED_READS_THE_INTEGER_BLOCK, FarPositionShaderGameTest::tiledPositionReadsTheIntegerCameraBlock);
        KGGameTests.registerFunction(CHOICES_SURVIVE_A_SAVE, FarPositionShaderGameTest::theNewChoicesSurviveASave);
    }

    public static void register(RegisterGameTestsEvent event, Holder<TestEnvironmentDefinition<?>> environment) {
        var data = KGGameTests.defaultTestData(environment);
        for (String test : new String[]{NEVER_ADDS_THE_CAMERA, TRANSFORM_IS_A_ROTATION, TILED_READS_THE_INTEGER_BLOCK, CHOICES_SURVIVE_A_SAVE}) {
            KGGameTests.registerFunctionTest(event, test, KGGameTests.functionKey(test), data);
        }
    }

    private static final String CAMERA_BLOCK = KGTransformUniforms.accessor("CameraBlockPos");
    private static final String CAMERA_OFFSET = KGTransformUniforms.accessor("CameraOffset");
    private static final String VIEW = KGTransformUniforms.accessor("ViewMat") + " * ";
    private static final String UNROTATE = KGTransformUniforms.accessor("IViewMat") + " * ";
    /** The view position un-rotated: how the camera-relative position is built, whatever the view position is. */
    private static final String UNROTATED = "(mat3(" + KGTransformUniforms.accessor("IViewMat") + ") * ";

    private FarPositionShaderGameTest() {
    }

    public static void cameraRelativeNeverAddsTheCamera(GameTestHelper helper) {
        for (boolean vertex : new boolean[]{false, true}) {
            for (var stage : stages(helper, compile(PositionNode.class, "out", vertex, "space", "camera_relative"), vertex).entrySet()) {
                assertTrue(helper, stage.getKey() + ": un-rotates the view position", stage.getValue().contains(UNROTATED));
                assertFalse(helper, stage.getKey() + ": no camera block", stage.getValue().contains(CAMERA_BLOCK));
                assertFalse(helper, stage.getKey() + ": no camera offset", stage.getValue().contains(CAMERA_OFFSET));
            }
            // and absolute world still adds it
            for (var stage : stages(helper, compile(PositionNode.class, "out", vertex, "space", "world"), vertex).entrySet()) {
                assertTrue(helper, stage.getKey() + ": world adds the camera", stage.getValue()
                        .contains(" + (vec3(" + CAMERA_BLOCK + ") - " + CAMERA_OFFSET + "))"));
            }
        }
        helper.succeed();
    }

    public static void transformToAndFromCameraRelativeIsARotationOnly(GameTestHelper helper) {
        for (boolean vertex : new boolean[]{false, true}) {
            for (String type : new String[]{"position", "direction", "normal"}) {
                for (var stage : stages(helper, compile(TransformNode.class, "out", vertex, "from", "object", "to", "camera_relative", "type", type), vertex).entrySet()) {
                    String at = type + " to camera relative, " + stage.getKey();
                    assertTrue(helper, at + ": un-rotates", stage.getValue().contains(UNROTATE));
                    assertFalse(helper, at + ": adds no camera", stage.getValue().contains(CAMERA_BLOCK));
                }
                for (var stage : stages(helper, compile(TransformNode.class, "out", vertex, "from", "camera_relative", "to", "view", "type", type), vertex).entrySet()) {
                    String at = type + " from camera relative, " + stage.getKey();
                    assertTrue(helper, at + ": rotates", stage.getValue().contains(VIEW));
                    assertFalse(helper, at + ": takes no camera off", stage.getValue().contains(CAMERA_BLOCK));
                }
            }
            // world <-> camera relative: the camera position is the only difference
            for (var stage : stages(helper, compile(TransformNode.class, "out", vertex, "from", "world", "to", "camera_relative", "type", "position"), vertex).entrySet()) {
                assertTrue(helper, "world to camera relative, " + stage.getKey() + ": takes the camera off",
                        stage.getValue().contains(" - vec4((vec3(" + CAMERA_BLOCK + ") - " + CAMERA_OFFSET + "), 0.0)"));
            }
            for (var stage : stages(helper, compile(TransformNode.class, "out", vertex, "from", "camera_relative", "to", "camera_relative", "type", "position"), vertex).entrySet()) {
                assertFalse(helper, "camera relative to itself, " + stage.getKey() + ": is a pass-through",
                        stage.getValue().contains(UNROTATE) || stage.getValue().contains(VIEW));
            }
        }
        helper.succeed();
    }

    public static void tiledPositionReadsTheIntegerCameraBlock(GameTestHelper helper) {
        assertTrue(helper, "the block is an integer in the uniform block",
                KGTransformUniforms.declareGlsl().contains("ivec3 CameraBlockPos;"));
        for (boolean vertex : new boolean[]{false, true}) {
            for (String port : new String[]{"position", "tile"}) {
                CompiledShaderGraph c = compile(TiledWorldPositionNode.class, port, vertex);
                assertTrue(helper, port + ": the pipeline binds the block", c.uniformBlocks().contains(KGTransformUniforms.BLOCK));
                for (var stage : stages(helper, c, vertex).entrySet()) {
                    String at = port + " -> " + stage.getKey(), glsl = stage.getValue();
                    // the whole formula, statement by statement: FarPositionPrecisionTest emulates exactly this
                    Matcher m = TILED.matcher(glsl);
                    if (!m.find()) {
                        helper.fail(at + ": the tiled position is not emitted as expected:\n" + glsl);
                        return;
                    }
                    String relative = m.group(3);
                    assertTrue(helper, at + ": the vertex's own part is camera-relative, got " + relative,
                            relative.startsWith(UNROTATED) && !relative.contains("Camera"));
                    String out = port.equals("position")
                            ? "(" + m.group(5) + " - " + m.group(6) + " * 1024.0)"
                            : "(vec3(" + m.group(1) + " / 1024 - 32769) + " + m.group(4) + " + " + m.group(6) + ")";
                    assertTrue(helper, at + ": the output is " + out + ", got\n" + glsl, glsl.contains(out));
                    assertFalse(helper, at + ": the block never becomes a float whole", glsl.contains("vec3(" + CAMERA_BLOCK));
                }
            }
        }
        String tiny = compile(TiledWorldPositionNode.class, "position", false, "size", 0).fragmentSource();
        assertTrue(helper, "a size of 0 compiles as 1", tiny.contains(" % 1)"));
        String huge = compile(TiledWorldPositionNode.class, "position", false, "size", Integer.MAX_VALUE).fragmentSource();
        assertTrue(helper, "a huge size compiles as the largest", huge.contains(" % " + TiledWorldPositionNode.MAX_SIZE + ")"));

        // the node's own preview has neither camera nor vertex stage: the preview mesh's position, wrapped
        RenderTypeGraph graph = new RenderTypeGraph();
        NodeModel node = addNode(graph, TiledWorldPositionNode.class);
        String preview = new ShaderGraphCompiler(graph).compilePreview(node.getOutputsById().get("position")).fragmentSource();
        assertTrue(helper, "the preview wraps the mesh", preview.contains("mod(vPos, 1024.0)"));
        assertFalse(helper, "the preview has no camera", preview.contains(CAMERA_BLOCK));
        helper.succeed();
    }

    public static void theNewChoicesSurviveASave(GameTestHelper helper) {
        var provider = Platform.getFrozenRegistry();
        RenderTypeGraph g = new RenderTypeGraph();
        NodeModel position = addRegisteredNode(g, PositionNode.class);
        setOption(position, "space", "camera_relative");
        NodeModel transform = addRegisteredNode(g, TransformNode.class);
        setOption(transform, "from", "camera_relative");
        setOption(transform, "to", "camera_relative");
        NodeModel tiled = addRegisteredNode(g, TiledWorldPositionNode.class);
        setOption(tiled, "size", 64);
        CompoundTag saved = KGGameTestHelpers.save(g.graphModel, provider);
        RenderTypeGraph loaded = new RenderTypeGraph();
        KGGameTestHelpers.load(loaded.graphModel, saved, provider);
        assertEq(helper, "space", "camera_relative", option((NodeModel) loaded.graphModel.getModel(position.getUid()), "space"));
        assertEq(helper, "from", "camera_relative", option((NodeModel) loaded.graphModel.getModel(transform.getUid()), "from"));
        assertEq(helper, "to", "camera_relative", option((NodeModel) loaded.graphModel.getModel(transform.getUid()), "to"));
        assertEq(helper, "size", 64, option((NodeModel) loaded.graphModel.getModel(tiled.getUid()), "size"));
        helper.succeed();
    }

    /** The tiled position at size 1024: block, local, whole tiles, rest, the step back. */
    private static final Pattern TILED = Pattern.compile(
            "ivec3 (\\w+) = " + Pattern.quote(CAMERA_BLOCK) + " \\+ ivec3\\(33555456\\);\\s*"
                    + "vec3 (\\w+) = vec3\\(\\1 % 1024\\) - " + Pattern.quote(CAMERA_OFFSET) + " \\+ (.+);\\s*"
                    + "vec3 (\\w+) = floor\\(\\2 / 1024\\.0\\);\\s*"
                    + "vec3 (\\w+) = \\2 - \\4 \\* 1024\\.0;\\s*"
                    + "vec3 (\\w+) = step\\(1024\\.0, \\5\\) \\+ step\\(0\\.0, \\5\\) - 1\\.0;");

    /** {@code node.port} wired into the fragment emission or the vertex position, compiled. */
    private static CompiledShaderGraph compile(Class<? extends Node> cls, String port, boolean vertex, Object... options) {
        RenderTypeGraph graph = new RenderTypeGraph();
        NodeModel sink = vertex
                ? addBlock(graph, graph.getVertexStageModel(), VertexModelPositionBlock.class)
                : addBlock(graph, graph.getFragmentStageModel(), FragmentEmissionBlock.class);
        NodeModel node = addNode(graph, cls);
        for (int i = 0; i < options.length; i += 2) setOption(node, (String) options[i], options[i + 1]);
        wire(graph, sink.getInputsById().get(vertex ? "position" : "color"), node.getOutputsById().get(port));
        return new ShaderGraphCompiler(graph).compile();
    }

    /** What the node became, by where it runs: the graph's own stage, and the same stage of a shaderpack's program. */
    private static Map<String, String> stages(GameTestHelper helper, CompiledShaderGraph c, boolean vertex) {
        String stage = vertex ? "vertex" : "fragment";
        assertFalse(helper, stage + ": no stage error", c.hasStageErrors());
        InjectionSnippet snippet = c.injectionSnippet();
        assertTrue(helper, stage + ": a shaderpack can run it", snippet != null && snippet.hasVertex() == vertex);
        assertTrue(helper, stage + ": with the block it needs", snippet.uniformBlocks().contains(KGTransformUniforms.BLOCK)
                || !c.uniformBlocks().contains(KGTransformUniforms.BLOCK));
        String injected = vertex
                ? snippet.vertexPositionBody() + "\n" + snippet.vertexPositionExpr()
                : snippet.body() + "\n" + snippet.surfaceArgs();
        assertFalse(helper, stage + ": nothing of a preview quad", injected.contains("vPos"));
        Map<String, String> out = new LinkedHashMap<>();
        out.put(stage, vertex ? c.vertexSource() : c.fragmentSource());
        out.put("shaderpack " + stage, injected);
        return out;
    }

    private static Object option(NodeModel node, String id) {
        for (NodeOption o : node.getNodeOptions()) {
            if (o.id.equals(id)) return node.getInputConstantsById().get(o.portModel.getUniqueName()).getValue();
        }
        return null;
    }
}
