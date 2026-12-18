package com.lowdragmc.kilagraph.test.gametest.rendertypegraph;

import com.lowdragmc.kilagraph.Kilagraph;
import com.lowdragmc.kilagraph.rendertype.RenderTypeGraph;
import com.lowdragmc.kilagraph.rendertype.compiler.CompiledShaderGraph;
import com.lowdragmc.kilagraph.rendertype.compiler.GlslType;
import com.lowdragmc.kilagraph.rendertype.compiler.ShaderGraphCompiler;
import com.lowdragmc.kilagraph.rendertype.nodes.fragment.FragmentEmissionBlock;
import com.lowdragmc.kilagraph.rendertype.nodes.input.PositionNode;
import com.lowdragmc.kilagraph.rendertype.nodes.input.TiledWorldPositionNode;
import com.lowdragmc.kilagraph.rendertype.nodes.math.vector.TransformNode;
import com.lowdragmc.kilagraph.rendertype.nodes.vertex.VertexModelPositionBlock;
import com.lowdragmc.kilagraph.rendertype.runtime.KGShaderManifest;
import com.lowdragmc.lowdraglib2.Platform;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.node.Node;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.NodeModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.NodeOption;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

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
 * The shader side of doc 91 §13.3: the camera-relative space on Position and Transform, and the Tiled World
 * Position node with its integer camera uniform. What the old options compile to is held byte for byte by
 * {@link ShaderGoldenGameTest}; the arithmetic far from the origin by {@code FarPositionPrecisionTest}.
 */
@GameTestHolder(Kilagraph.MODID)
public final class FarPositionShaderGameTest {

    private FarPositionShaderGameTest() {
    }

    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
    public static void cameraRelativeNeverAddsTheCamera(GameTestHelper helper) {
        for (String target : new String[]{"fsh", "vsh"}) {
            CompiledShaderGraph c = compile(PositionNode.class, "out", target, "space", "camera_relative");
            String glsl = target.equals("fsh") ? c.fragmentSource() : c.vertexSource();
            assertFalse(helper, target + ": no stage error", c.hasStageErrors());
            assertTrue(helper, target + ": un-rotates the view position", glsl.contains("kg_IViewMat * vec4("));
            assertFalse(helper, target + ": no camera block", c.builtinUniforms().containsKey("kg_CameraBlockPos"));
            assertFalse(helper, target + ": no camera offset", c.builtinUniforms().containsKey("kg_CameraOffset"));
        }
        // and absolute world still adds it
        CompiledShaderGraph world = compile(PositionNode.class, "out", "fsh", "space", "world");
        assertTrue(helper, "world adds the camera", world.builtinUniforms().containsKey("kg_CameraBlockPos"));
        helper.succeed();
    }

    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
    public static void transformToAndFromCameraRelativeIsARotationOnly(GameTestHelper helper) {
        for (String type : new String[]{"position", "direction", "normal"}) {
            CompiledShaderGraph to = compile(TransformNode.class, "out", "fsh", "from", "object", "to", "camera_relative", "type", type);
            assertTrue(helper, type + " to camera relative un-rotates", to.fragmentSource().contains("kg_IViewMat * "));
            assertFalse(helper, type + " to camera relative adds no camera", to.builtinUniforms().containsKey("kg_CameraBlockPos"));
            CompiledShaderGraph from = compile(TransformNode.class, "out", "fsh", "from", "camera_relative", "to", "view", "type", type);
            assertTrue(helper, type + " from camera relative rotates", from.fragmentSource().contains("kg_ViewMat * "));
            assertFalse(helper, type + " from camera relative takes no camera off", from.builtinUniforms().containsKey("kg_CameraBlockPos"));
        }
        // world <-> camera relative: the camera position is the only difference
        CompiledShaderGraph worldToRel = compile(TransformNode.class, "out", "fsh", "from", "world", "to", "camera_relative", "type", "position");
        assertTrue(helper, "world to camera relative takes the camera off", worldToRel.builtinUniforms().containsKey("kg_CameraBlockPos"));
        CompiledShaderGraph same = compile(TransformNode.class, "out", "fsh", "from", "camera_relative", "to", "camera_relative", "type", "position");
        assertFalse(helper, "camera relative to itself is a pass-through", same.builtinUniforms().containsKey("kg_IViewMat"));
        helper.succeed();
    }

    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
    public static void tiledPositionReadsTheIntegerCameraBlock(GameTestHelper helper) {
        for (String target : new String[]{"fsh", "vsh"}) {
            for (String port : new String[]{"position", "tile"}) {
                CompiledShaderGraph c = compile(TiledWorldPositionNode.class, port, target);
                String glsl = target.equals("fsh") ? c.fragmentSource() : c.vertexSource();
                String at = port + " -> " + target;
                assertFalse(helper, at + ": no stage error", c.hasStageErrors());
                assertEq(helper, at + ": an ivec3 uniform", GlslType.IVEC3, c.builtinUniforms().get("kg_CameraBlockPosInt"));
                assertTrue(helper, at + ": declared as ivec3", glsl.contains("uniform ivec3 kg_CameraBlockPosInt;"));
                assertFalse(helper, at + ": not the float block", c.builtinUniforms().containsKey("kg_CameraBlockPos"));
                // the whole formula, statement by statement: FarPositionPrecisionTest emulates exactly this
                Matcher m = TILED.matcher(glsl);
                if (!m.find()) {
                    helper.fail(at + ": the tiled position is not emitted as expected:\n" + glsl);
                    return;
                }
                String relative = m.group(3);
                assertTrue(helper, at + ": the vertex's own part is camera-relative, got " + relative,
                        relative.contains("IViewMat") && !relative.contains("kg_Camera"));
                String out = port.equals("position")
                        ? "(" + m.group(5) + " - " + m.group(6) + " * 1024.0)"
                        : "(vec3(" + m.group(1) + " / 1024 - 32769) + " + m.group(4) + " + " + m.group(6) + ")";
                assertTrue(helper, at + ": the output is " + out, glsl.contains(out));
                String manifest = KGShaderManifest.json(c, "t");
                assertTrue(helper, at + ": the manifest makes it an int uniform of 3, got " + manifest, manifest.contains(
                        "{ \"name\": \"kg_CameraBlockPosInt\", \"type\": \"int\", \"count\": 3, \"values\": [ 0, 0, 0 ] }"));
            }
        }
        CompiledShaderGraph tiny = compile(TiledWorldPositionNode.class, "position", "fsh", "size", 0);
        assertTrue(helper, "a size of 0 compiles as 1", tiny.fragmentSource().contains(" % 1)"));
        CompiledShaderGraph huge = compile(TiledWorldPositionNode.class, "position", "fsh", "size", Integer.MAX_VALUE);
        assertTrue(helper, "a huge size compiles as the largest", huge.fragmentSource().contains(" % " + TiledWorldPositionNode.MAX_SIZE + ")"));
        helper.succeed();
    }

    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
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
        CompoundTag saved = g.graphModel.serializeNBT(provider);
        RenderTypeGraph loaded = new RenderTypeGraph();
        loaded.graphModel.deserializeNBT(provider, saved);
        assertEq(helper, "space", "camera_relative", option((NodeModel) loaded.graphModel.getModel(position.getUid()), "space"));
        assertEq(helper, "from", "camera_relative", option((NodeModel) loaded.graphModel.getModel(transform.getUid()), "from"));
        assertEq(helper, "to", "camera_relative", option((NodeModel) loaded.graphModel.getModel(transform.getUid()), "to"));
        assertEq(helper, "size", 64, option((NodeModel) loaded.graphModel.getModel(tiled.getUid()), "size"));
        helper.succeed();
    }

    /** The tiled position at size 1024: block, local, whole tiles, rest, the step back. */
    private static final Pattern TILED = Pattern.compile(
            "ivec3 (\\w+) = kg_CameraBlockPosInt \\+ ivec3\\(33555456\\);\\s*"
                    + "vec3 (\\w+) = vec3\\(\\1 % 1024\\) - kg_CameraOffset \\+ (.+);\\s*"
                    + "vec3 (\\w+) = floor\\(\\2 / 1024\\.0\\);\\s*"
                    + "vec3 (\\w+) = \\2 - \\4 \\* 1024\\.0;\\s*"
                    + "vec3 (\\w+) = step\\(1024\\.0, \\5\\) \\+ step\\(0\\.0, \\5\\) - 1\\.0;");

    /** {@code node.port} wired into the fragment emission or the vertex position, compiled. */
    private static CompiledShaderGraph compile(Class<? extends Node> cls, String port, String target, Object... options) {
        RenderTypeGraph graph = new RenderTypeGraph();
        boolean vertex = target.equals("vsh");
        NodeModel sink = vertex
                ? addBlock(graph, graph.getVertexStageModel(), VertexModelPositionBlock.class)
                : addBlock(graph, graph.getFragmentStageModel(), FragmentEmissionBlock.class);
        NodeModel node = addNode(graph, cls);
        for (int i = 0; i < options.length; i += 2) setOption(node, (String) options[i], options[i + 1]);
        wire(graph, sink.getInputsById().get(vertex ? "position" : "color"), node.getOutputsById().get(port));
        return new ShaderGraphCompiler(graph).compile();
    }

    private static Object option(NodeModel node, String id) {
        for (NodeOption o : node.getNodeOptions()) {
            if (o.id.equals(id)) return node.getInputConstantsById().get(o.portModel.getUniqueName()).getValue();
        }
        return null;
    }
}
