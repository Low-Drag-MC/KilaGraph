package com.lowdragmc.kilagraph.test.gametest.rendertypegraph;

import com.lowdragmc.kilagraph.Kilagraph;
import com.lowdragmc.kilagraph.editor.RenderTypeGraphResource;
import com.lowdragmc.kilagraph.rendertype.RenderTypeGraph;
import com.lowdragmc.kilagraph.rendertype.RenderTypeGraph.Settings.BlendMode;
import com.lowdragmc.kilagraph.rendertype.RenderTypeGraph.Settings.ShadingModel;
import com.lowdragmc.kilagraph.rendertype.RenderTypeGraphTypes;
import com.lowdragmc.kilagraph.rendertype.compiler.CompiledShaderGraph;
import com.lowdragmc.kilagraph.rendertype.compiler.CompiledSurface;
import com.lowdragmc.kilagraph.rendertype.compiler.FragmentOutputs;
import com.lowdragmc.kilagraph.rendertype.compiler.GlslType;
import com.lowdragmc.kilagraph.rendertype.compiler.ShaderExpr;
import com.lowdragmc.kilagraph.rendertype.compiler.ShaderGraphCompiler;
import com.lowdragmc.kilagraph.rendertype.compiler.StageError;
import com.lowdragmc.kilagraph.rendertype.iris.PackSurfaceInjector;
import com.lowdragmc.kilagraph.rendertype.nodes.fragment.FragmentAlphaBlock;
import com.lowdragmc.kilagraph.rendertype.nodes.fragment.FragmentAlphaDiscardBlock;
import com.lowdragmc.kilagraph.rendertype.nodes.fragment.FragmentBaseColorBlock;
import com.lowdragmc.kilagraph.rendertype.nodes.fragment.FragmentNormalBlock;
import com.lowdragmc.kilagraph.rendertype.nodes.fragment.FragmentRefractionBlock;
import com.lowdragmc.kilagraph.rendertype.nodes.fragment.FragmentSmoothnessBlock;
import com.lowdragmc.kilagraph.rendertype.nodes.input.NormalNode;
import com.lowdragmc.kilagraph.rendertype.nodes.input.basic.Vec3Node;
import com.lowdragmc.kilagraph.rendertype.nodes.input.basic.Vec4Node;
import com.lowdragmc.kilagraph.rendertype.nodes.input.vertex.VertexAttributeInputNode;
import com.lowdragmc.kilagraph.rendertype.nodes.logic.RenderEnvironmentSwitchNode;
import com.lowdragmc.kilagraph.rendertype.nodes.scene.SceneColorNode;
import com.lowdragmc.kilagraph.rendertype.nodes.scene.SceneDepthNode;
import com.lowdragmc.kilagraph.rendertype.nodes.vertex.VertexModelPositionBlock;
import com.lowdragmc.kilagraph.rendertype.nodes.vertex.VertexPositionBlock;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.graph.GraphLogger;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.type.TypeHandles;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.variable.VariableKind;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.SpawnFlags;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.graph.CustomGraphModelImpl;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.ContextNodeModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.NodeModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.PortModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.SubgraphNodeModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.variable.VariableDeclarationModelBase;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.variable.VariableScope;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import org.joml.Vector2f;
import org.joml.Vector3f;

import java.util.List;

import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.addBlock;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.addNode;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.addRegisteredNode;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.assertEq;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.assertFalse;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.assertTrue;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.setInputConstant;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.setOption;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.subgraphOf;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.wire;

/**
 * The Refraction block and the program {@link ShaderGraphCompiler#compileRefraction()} builds from it: what it writes
 * in each mode, that the surface's own programs know nothing of it, and what the editor says about it.
 */
@GameTestHolder(Kilagraph.MODID)
public final class RefractionGameTest {
    private static final String OFFSET = FragmentOutputs.REFRACTION_OFFSET_2D;
    private static final String IOR = FragmentOutputs.REFRACTION_IOR;
    private static final String PIXEL_NORMAL = FragmentOutputs.REFRACTION_PIXEL_NORMAL;
    private static final List<String> MODES = List.of(OFFSET, IOR, PIXEL_NORMAL);
    private static final String SCENE_COLOR_ERROR = "rendertypegraph.error.refraction_scene_color";
    private static final String UNLIT_WARNING = "rendertypegraph.warn.surface_block_unlit";

    private RefractionGameTest() {}

    private static CompiledShaderGraph compile(RenderTypeGraph graph) {
        return new ShaderGraphCompiler(graph).compile();
    }

    private static CompiledSurface surface(RenderTypeGraph graph) {
        return new ShaderGraphCompiler(graph).compileSurface();
    }

    private static CompiledShaderGraph refraction(RenderTypeGraph graph) {
        return new ShaderGraphCompiler(graph).compileRefraction();
    }

    private static RenderTypeGraph lit(RenderTypeGraph graph) {
        graph.setSettings(graph.getSettings().withShadingModel(ShadingModel.LIT));
        return graph;
    }

    /** A graph whose fragment stage has no blocks yet. */
    private static RenderTypeGraph bare() {
        RenderTypeGraph graph = new RenderTypeGraph();
        graph.graphModel.deleteElements(List.copyOf(((ContextNodeModel) graph.getFragmentStageModel()).getBlocks()));
        return graph;
    }

    /** A graph of a host that refracts. */
    private static RenderTypeGraph hosted(BlendMode blend) {
        RenderTypeGraph graph = new RenderTypeGraph() {
            @Override
            protected boolean drawsRefraction() {
                return true;
            }
        };
        var s = graph.getSettings();
        graph.setSettings(new RenderTypeGraph.Settings(s.vertexFormatElements(), s.vertexFormatMode(), blend,
                s.depthTest(), s.depthWrite(), s.cull(), s.outputTarget(), s.affectsOutline(), s.sortOnUpload(),
                s.shadingModel()));
        return graph;
    }

    private static NodeModel refractionBlock(RenderTypeGraph graph, String mode) {
        NodeModel block = addBlock(graph, graph.getFragmentStageModel(), FragmentRefractionBlock.class);
        setOption(block, "mode", mode);
        return block;
    }

    /** The pin a mode's value goes into. */
    private static PortModel valuePin(NodeModel refraction, String mode) {
        return refraction.getInputsById().get(mode.equals(OFFSET) ? "offset" : mode.equals(IOR) ? "ior" : "strength");
    }

    private static PortModel depthBias(NodeModel refraction) {
        return refraction.getInputsById().get("depthBias");
    }

    private static NodeModel normalBlock(RenderTypeGraph graph, String space, float x, float y, float z) {
        NodeModel normal = addBlock(graph, graph.getFragmentStageModel(), FragmentNormalBlock.class);
        setOption(normal, "space", space);
        setInputConstant(normal, "normal", new Vector3f(x, y, z));
        return normal;
    }

    private static PortModel sceneColor(RenderTypeGraph graph) {
        return addRegisteredNode(graph, SceneColorNode.class).getOutputsById().get("out");
    }

    private static PortModel sceneDepth(RenderTypeGraph graph) {
        return addRegisteredNode(graph, SceneDepthNode.class).getOutputsById().get("out");
    }

    private static PortModel exposedFloat(RenderTypeGraph graph, String name, float value) {
        var variable = (VariableDeclarationModelBase) graph.graphModel.createVariable(
                name, TypeHandles.FLOAT, value, VariableKind.INPUT);
        variable.setScope(VariableScope.EXPOSED);
        return graph.graphModel.createVariableNode(variable, new Vector2f(), null, null).getOutputPort();
    }

    private static GraphLogger checked(RenderTypeGraph graph) {
        var log = new GraphLogger();
        graph.onGraphChanged(log);
        return log;
    }

    private static long count(GraphLogger log, String key, NodeModel context) {
        return log.getEntries().stream().filter(entry -> entry.context() == context
                && entry.message().getContents() instanceof TranslatableContents t && t.getKey().equals(key)).count();
    }

    // ---- the program ------------------------------------------------------------------------

    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
    public static void noBlockNoProgram(GameTestHelper helper) {
        assertEq(helper, "unlit", null, refraction(new RenderTypeGraph()));
        assertEq(helper, "lit", null, refraction(lit(new RenderTypeGraph())));
        helper.succeed();
    }

    /** The offset, scaled by the zoom: one screen height at a field of view of 70 is an offset of 1. */
    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
    public static void theOffsetsProgram(GameTestHelper helper) {
        RenderTypeGraph graph = new RenderTypeGraph();
        NodeModel block = refractionBlock(graph, OFFSET);
        setInputConstant(block, "offset", new Vector2f(0.25f, -0.5f));
        setInputConstant(block, "depthBias", 0.75f);
        // not read in this mode
        normalBlock(graph, "world", 0.5f, 0f, 0.75f);
        CompiledShaderGraph compiled = refraction(graph);
        assertEq(helper, "the fragment stage", """
                #version 330

                #moj_import <kilagraph:kg_scene.glsl>

                uniform mat4 ProjMat;
                uniform mat4 kg_IProjMat;


                out vec4 fragColor;

                void main() {
                    vec2 f_0 = (vec2(0.25, -0.5) * (ProjMat[1][1] * 0.70020754));
                    vec4 kg_refraction = vec4(f_0, 0.75, kg_eye_depth(gl_FragCoord.z, kg_IProjMat) + 0.75);
                    fragColor = kg_refraction;
                }
                """, compiled.fragmentSource());
        assertFalse(helper, "no error", compiled.hasStageErrors());
        double tan35 = Math.tan(Math.toRadians(35));
        assertEq(helper, "one screen height at the default field of view", 1f, (float) (0.70020754 / tan35), 1e-6f);
        helper.succeed();
    }

    /** The index of refraction bends by the normal seen from the camera. */
    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
    public static void theIndexOfRefractionsProgram(GameTestHelper helper) {
        RenderTypeGraph graph = new RenderTypeGraph();
        NodeModel block = refractionBlock(graph, IOR);
        setInputConstant(block, "ior", 1.5f);
        setInputConstant(block, "depthBias", 0.75f);
        normalBlock(graph, "world", 0.5f, 0f, 0.75f);
        assertEq(helper, "the fragment stage", """
                #version 330

                #moj_import <kilagraph:kg_scene.glsl>

                uniform mat4 ProjMat;
                uniform mat4 kg_IViewMat;
                uniform mat4 kg_IProjMat;


                out vec4 fragColor;

                void main() {
                    vec3 f_0 = (transpose(mat3(kg_IViewMat)) * normalize(vec3(0.5, 0.0, 0.75)));
                    vec2 f_1 = (f_0.xy * (0.25 * ProjMat[1][1] * (1.5 - 1.0)));
                    vec4 kg_refraction = vec4(f_1, 0.75, kg_eye_depth(gl_FragCoord.z, kg_IProjMat) + 0.75);
                    fragColor = kg_refraction;
                }
                """, refraction(graph).fragmentSource());
        helper.succeed();
    }

    /** The pixel normal offset bends by how far the Normal block's normal is from the mesh's. */
    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
    public static void thePixelNormalOffsetsProgram(GameTestHelper helper) {
        RenderTypeGraph graph = new RenderTypeGraph();
        NodeModel block = refractionBlock(graph, PIXEL_NORMAL);
        setInputConstant(block, "strength", 1.5f);
        setInputConstant(block, "depthBias", 0.75f);
        normalBlock(graph, "world", 0.5f, 0f, 0.75f);
        assertEq(helper, "the fragment stage", """
                #version 330

                #moj_import <kilagraph:kg_scene.glsl>

                uniform mat4 ProjMat;
                uniform mat4 kg_IViewMat;
                uniform mat4 ModelViewMat;
                uniform mat4 kg_IProjMat;

                in vec3 kg_objectNormal;

                out vec4 fragColor;

                void main() {
                    vec3 f_0 = (transpose(mat3(kg_IViewMat)) * normalize(vec3(0.5, 0.0, 0.75)));
                    vec3 f_1 = (transpose(mat3(kg_IViewMat)) * normalize(mat3(kg_IViewMat) * mat3(ModelViewMat) * kg_objectNormal));
                    vec2 f_2 = ((f_1.xy - f_0.xy) * (0.25 * ProjMat[1][1] * (1.5 - 1.0)));
                    vec4 kg_refraction = vec4(f_2, 0.75, kg_eye_depth(gl_FragCoord.z, kg_IProjMat) + 0.75);
                    fragColor = kg_refraction;
                }
                """, refraction(graph).fragmentSource());
        helper.succeed();
    }

    /** A block as it is added bends nothing, and without a Normal block the mesh's normal is the surface's. */
    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
    public static void theDefaultsBendNothing(GameTestHelper helper) {
        RenderTypeGraph offset = new RenderTypeGraph();
        addBlock(offset, offset.getFragmentStageModel(), FragmentRefractionBlock.class);
        String fsh = refraction(offset).fragmentSource();
        assertTrue(helper, "a zero offset is the default mode: " + fsh, fsh.contains("(vec2(0.0, 0.0) * "));
        assertTrue(helper, "no depth bias", fsh.contains("vec4(f_0, 0.0, kg_eye_depth(gl_FragCoord.z, kg_IProjMat) + 0.0)"));
        for (String mode : List.of(IOR, PIXEL_NORMAL)) {
            RenderTypeGraph graph = new RenderTypeGraph();
            refractionBlock(graph, mode);
            String source = refraction(graph).fragmentSource();
            assertTrue(helper, mode + ": " + source, source.contains("(1.0 - 1.0)") && source.contains("kg_objectNormal"));
        }
        RenderTypeGraph flat = new RenderTypeGraph();
        refractionBlock(flat, PIXEL_NORMAL);
        String[] lines = refraction(flat).fragmentSource().lines().filter(l -> l.contains("transpose("))
                .map(l -> l.substring(l.indexOf('='))).toArray(String[]::new);
        assertEq(helper, "two normals to compare", 2, lines.length);
        assertEq(helper, "which are the same", lines[0], lines[1]);
        helper.succeed();
    }

    /** The Normal block is read in the space it names, in an unlit graph as in a lit one. */
    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
    public static void theNormalBlockIsReadInItsSpace(GameTestHelper helper) {
        for (RenderTypeGraph graph : List.of(new RenderTypeGraph(), lit(new RenderTypeGraph()))) {
            NodeModel block = refractionBlock(graph, IOR);
            NodeModel normal = normalBlock(graph, "tangent", 0.5f, 0f, 0.75f);
            String tangent = refraction(graph).fragmentSource();
            assertTrue(helper, "tangent, through the uv frame",
                    tangent.contains("kg_tangentFrameFromUv") && tangent.contains("vec3(0.5, 0.0, 0.75)"));
            setOption(normal, "space", "object");
            String object = refraction(graph).fragmentSource();
            assertTrue(helper, "object", !object.contains("kg_tangentFrameFromUv") && object.contains("vec3(0.5, 0.0, 0.75)"));
            setOption(block, "mode", OFFSET);
            assertFalse(helper, "and not in a mode that does not bend by it",
                    refraction(graph).fragmentSource().contains("vec3(0.5, 0.0, 0.75)"));
        }
        helper.succeed();
    }

    /** With several blocks the last counts, as with every fragment block; the others are not compiled. */
    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
    public static void theLastBlockCounts(GameTestHelper helper) {
        RenderTypeGraph graph = new RenderTypeGraph();
        wire(graph, valuePin(refractionBlock(graph, IOR), IOR), sceneColor(graph));
        setInputConstant(refractionBlock(graph, OFFSET), "offset", new Vector2f(0.25f, 0f));
        CompiledShaderGraph compiled = refraction(graph);
        assertTrue(helper, "the last's offset", compiled.fragmentSource().contains("vec2(0.25, 0.0)"));
        assertFalse(helper, "nothing of the first", compiled.usesSceneColor() || compiled.hasStageErrors());
        helper.succeed();
    }

    // ---- the vertex stage -------------------------------------------------------------------

    /** The two programs are drawn over one another and their depths compared, so they place the vertex alike. */
    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
    public static void theVertexIsPlacedAsTheSurfacesIs(GameTestHelper helper) {
        for (String placed : List.of("mesh", "Position", "glPosition")) {
            for (String mode : MODES) {
                // the surface reads the mesh's normal and nothing else, which is what a bend by the normal reads
                RenderTypeGraph same = bare();
                place(same, placed);
                NodeModel color = addBlock(same, same.getFragmentStageModel(), FragmentBaseColorBlock.class);
                if (!mode.equals(OFFSET)) {
                    wire(same, color.getInputsById().get("color"),
                            addNode(same, NormalNode.class).getOutputsById().get("out"));
                }
                refractionBlock(same, mode);
                String expected = compile(same).vertexSource();
                assertEq(helper, placed + ", " + mode + ": the same source", expected, refraction(same).vertexSource());
                assertEq(helper, placed + ": moved", placed.equals("Position"), expected.contains("kg_vertexPos"));

                // where the surface reads more, only what is handed on to the fragment stage differs
                RenderTypeGraph other = new RenderTypeGraph();
                place(other, placed);
                refractionBlock(other, mode);
                assertEq(helper, placed + ", " + mode + ": the same statements", placement(compile(other).vertexSource()),
                        placement(refraction(other).vertexSource()));
            }
        }
        helper.succeed();
    }

    private static void place(RenderTypeGraph graph, String how) {
        if (how.equals("Position")) {
            NodeModel block = addBlock(graph, graph.getVertexStageModel(), VertexModelPositionBlock.class);
            NodeModel to = addNode(graph, Vec3Node.class);
            setInputConstant(to, "y", 0.3125f);
            wire(graph, block.getInputsById().get("position"), to.getOutputsById().get("out"));
        } else if (how.equals("glPosition")) {
            NodeModel block = addBlock(graph, graph.getVertexStageModel(), VertexPositionBlock.class);
            NodeModel to = addNode(graph, Vec4Node.class);
            setInputConstant(to, "y", 0.3125f);
            wire(graph, block.getInputsById().get("position"), to.getOutputsById().get("out"));
        }
    }

    /** The statements that place the vertex where {@link #place} says; temps are numbered by how many came before. */
    private static List<String> placement(String vsh) {
        return vsh.lines().filter(line -> line.contains("gl_Position = ") || line.contains("vec3 kg_vertexPos = ")
                || line.contains("0.3125")).map(line -> line.replaceAll("\\bv_\\d+\\b", "v_N")).toList();
    }

    // ---- the surface knows nothing of it ----------------------------------------------------

    /** The surface's own programs are the same with the block and without, whatever its inputs read. */
    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
    public static void theSurfacesProgramsAreUntouched(GameTestHelper helper) {
        for (RenderTypeGraph graph : List.of(new RenderTypeGraph(), lit(new RenderTypeGraph()))) {
            normalBlock(graph, "tangent", 0.5f, 0f, 0.75f);
            CompiledShaderGraph program = compile(graph);
            CompiledSurface surface = surface(graph);
            for (String mode : MODES) {
                NodeModel block = refractionBlock(graph, mode);
                wire(graph, valuePin(block, mode), sceneDepth(graph));
                wire(graph, depthBias(block), exposedFloat(graph, "bias " + mode, 0.5f));

                CompiledShaderGraph program2 = compile(graph);
                assertEq(helper, mode + ": the program's vsh", program.vertexSource(), program2.vertexSource());
                assertEq(helper, mode + ": the program's fsh", program.fragmentSource(), program2.fragmentSource());
                assertEq(helper, mode + ": its variables", program.uniformFields(), program2.uniformFields());
                assertEq(helper, mode + ": its builtins", program.builtinUniforms(), program2.builtinUniforms());
                assertFalse(helper, mode + ": it reads no scene", program2.usesSceneDepth());

                CompiledSurface surface2 = surface(graph);
                assertEq(helper, mode + ": the surface's vsh", surface.vertexSource(), surface2.vertexSource());
                assertEq(helper, mode + ": the surface's fsh", surface.fragmentSource(), surface2.fragmentSource());
                assertEq(helper, mode + ": its variables", surface.uniformFields(), surface2.uniformFields());
                assertFalse(helper, mode + ": nor does it read the scene", surface2.usesSceneDepth());
                assertEq(helper, mode + ": a pack draws it", null, PackSurfaceInjector.unsupportedReason(surface2));

                CompiledShaderGraph refraction = refraction(graph);
                assertTrue(helper, mode + ": the offset does", refraction.usesSceneDepth()
                        && refraction.layout().samplers().contains(ShaderGraphCompiler.SCENE_DEPTH_SAMPLER));
                assertFalse(helper, mode + ": which is no error", refraction.hasStageErrors());
            }
        }
        helper.succeed();
    }

    /** A host finds the offset's variables as it does the surface's: by name, one uniform each whoever reads them. */
    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
    public static void theOffsetsVariablesKeepTheirNames(GameTestHelper helper) {
        RenderTypeGraph graph = lit(new RenderTypeGraph());
        NodeModel block = refractionBlock(graph, IOR);
        PortModel own = exposedFloat(graph, "bend", 1.25f);
        PortModel shared = exposedFloat(graph, "shared", 0.5f);
        wire(graph, valuePin(block, IOR), own);
        wire(graph, depthBias(block), shared);
        NodeModel smoothness = addBlock(graph, graph.getFragmentStageModel(), FragmentSmoothnessBlock.class);
        wire(graph, smoothness.getInputsById().get("smoothness"), shared);

        CompiledShaderGraph refraction = refraction(graph);
        var bend = refraction.uniformFields().get("bend");
        assertTrue(helper, "one only the offset reads", bend != null);
        assertTrue(helper, "is declared", refraction.fragmentSource().contains("uniform float " + bend.name() + ";"));
        assertEq(helper, "with its default", 1.25f, refraction.uniformDefaults().get(bend.name())[0], 0f);
        assertFalse(helper, "and is not the surface's", surface(graph).uniformFields().containsKey("bend"));
        assertEq(helper, "one both read is one uniform", surface(graph).uniformFields().get("shared"),
                refraction.uniformFields().get("shared"));

        wire(graph, addBlock(graph, graph.getFragmentStageModel(), FragmentAlphaBlock.class).getInputsById().get("alpha"), own);
        assertEq(helper, "the name the surface gives it too", bend, surface(graph).uniformFields().get("bend"));
        assertEq(helper, "and the program", bend, compile(graph).uniformFields().get("bend"));

        RenderTypeGraph clash = new RenderTypeGraph();
        wire(clash, valuePin(refractionBlock(clash, IOR), IOR), exposedFloat(clash, "refraction", 1.25f));
        assertFalse(helper, "not the name of the program's own result",
                refraction(clash).uniformFields().get("refraction").name().equals("kg_refraction"));
        helper.succeed();
    }

    // ---- holes, and the host's epilogue -----------------------------------------------------

    /** Clear glass still bends; only an Alpha Discard block cuts holes, by the alpha the surface has. */
    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
    public static void onlyAlphaDiscardCutsHoles(GameTestHelper helper) {
        RenderTypeGraph graph = bare();
        refractionBlock(graph, OFFSET);
        NodeModel alpha = addBlock(graph, graph.getFragmentStageModel(), FragmentAlphaBlock.class);
        setInputConstant(alpha, "alpha", 0.05f);
        String clear = refraction(graph).fragmentSource();
        assertFalse(helper, "alpha alone does nothing: " + clear, clear.contains("discard") || clear.contains("0.05"));

        NodeModel cut = addBlock(graph, graph.getFragmentStageModel(), FragmentAlphaDiscardBlock.class);
        setInputConstant(cut, "cutoff", 0.25f);
        String holes = refraction(graph).fragmentSource();
        int discard = holes.indexOf("    float kg_alpha = 0.05;\n    if (kg_alpha < 0.25) discard;\n");
        assertTrue(helper, "cut before anything is written: " + holes,
                discard > 0 && discard < holes.indexOf("fragColor = "));

        RenderTypeGraph opaque = bare();
        refractionBlock(opaque, OFFSET);
        addBlock(opaque, opaque.getFragmentStageModel(), FragmentAlphaDiscardBlock.class);
        assertTrue(helper, "without an Alpha block alpha is 1",
                refraction(opaque).fragmentSource().contains("float kg_alpha = 1.0;"));
        helper.succeed();
    }

    /** A host's cutoff for the surface does not run here; what it adds to this program goes before the output. */
    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
    public static void theHostHasAnEpilogueOfItsOwnHere(GameTestHelper helper) {
        RenderTypeGraph graph = new RenderTypeGraph();
        refractionBlock(graph, IOR);
        class Host extends ShaderGraphCompiler {
            Host() {
                super(graph);
            }

            @Override
            protected ShaderExpr defaultClipPosition() {
                return new ShaderExpr("host_clip(" + modelPosition().code() + ")", GlslType.VEC4);
            }

            @Override
            protected String fragmentEpilogue() {
                return "    if (kg_alpha < 0.1) discard;\n";
            }

            @Override
            protected String refractionEpilogue() {
                return "    kg_refraction.xy *= " + useBuiltinUniform("host_strength", GlslType.FLOAT) + ";\n";
            }
        }
        CompiledShaderGraph compiled = new Host().compileRefraction();
        String fsh = compiled.fragmentSource();
        assertFalse(helper, "not the surface's", fsh.contains("discard") || fsh.contains("kg_alpha"));
        int own = fsh.indexOf("kg_refraction.xy *= host_strength;");
        assertTrue(helper, "its own: " + fsh, own > fsh.indexOf("vec4 kg_refraction = ")
                && own < fsh.indexOf("fragColor = kg_refraction;") && own > 0);
        assertTrue(helper, "whose uniform is declared", fsh.contains("uniform float host_strength;")
                && compiled.builtinUniforms().containsKey("host_strength"));
        assertTrue(helper, "the host places the vertex in both",
                compiled.vertexSource().contains("gl_Position = host_clip(")
                        && new Host().compile().vertexSource().contains("gl_Position = host_clip("));
        assertFalse(helper, "and the surface has nothing of it",
                new Host().compile().fragmentSource().contains("host_strength"));
        helper.succeed();
    }

    /** The host draws this program under a pack too, so the switch takes the side for Minecraft's own renderer. */
    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
    public static void theEnvironmentSwitchTakesTheVanillaSide(GameTestHelper helper) {
        RenderTypeGraph graph = new RenderTypeGraph();
        NodeModel sw = addNode(graph, RenderEnvironmentSwitchNode.class);
        wire(graph, sw.getInputsById().get("vanilla"), exposedFloat(graph, "vanilla side", 1.25f));
        wire(graph, sw.getInputsById().get("shaderPack"), exposedFloat(graph, "pack side", 1.5f));
        wire(graph, valuePin(refractionBlock(graph, IOR), IOR), sw.getOutputsById().get("out"));
        var fields = refraction(graph).uniformFields().keySet();
        assertTrue(helper, "got " + fields, fields.contains("vanilla side") && !fields.contains("pack side"));
        helper.succeed();
    }

    // ---- what the editor says ---------------------------------------------------------------

    /** Nothing the program reads may be the scene's colour; the error is on the block and leaves the surface alone. */
    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
    public static void sceneColorIsAnErrorOnTheBlock(GameTestHelper helper) {
        for (String mode : MODES) {
            RenderTypeGraph graph = new RenderTypeGraph();
            NodeModel block = refractionBlock(graph, mode);
            wire(graph, valuePin(block, mode), sceneColor(graph));
            expectSceneColorError(helper, mode + ", the value", graph, block);

            RenderTypeGraph biased = new RenderTypeGraph();
            NodeModel biasedBlock = refractionBlock(biased, mode);
            wire(biased, depthBias(biasedBlock), sceneColor(biased));
            expectSceneColorError(helper, mode + ", the depth bias", biased, biasedBlock);

            RenderTypeGraph byNormal = new RenderTypeGraph();
            NodeModel byNormalBlock = refractionBlock(byNormal, mode);
            NodeModel normal = addBlock(byNormal, byNormal.getFragmentStageModel(), FragmentNormalBlock.class);
            wire(byNormal, normal.getInputsById().get("normal"), sceneColor(byNormal));
            if (mode.equals(OFFSET)) {
                assertFalse(helper, "a normal the mode does not read", refraction(byNormal).hasStageErrors());
            } else {
                expectSceneColorError(helper, mode + ", the normal", byNormal, byNormalBlock);
            }
        }

        RenderTypeGraph inFunction = new RenderTypeGraph();
        CustomGraphModelImpl inner = subgraphOf(inFunction.graphModel);
        var out = (VariableDeclarationModelBase) inner.createVariable("out", RenderTypeGraphTypes.VEC3, new Vector3f(),
                VariableKind.OUTPUT);
        inner.createWire(inner.createVariableNode(out, new Vector2f(), null, null).getInputPort(),
                addRegisteredNode(inner, SceneColorNode.class).getOutputsById().get("out"));
        var call = inFunction.graphModel.createNodeWithType(SubgraphNodeModel.class, "fn", new Vector2f(), null,
                n -> n.setLocalSubgraph(inner), SpawnFlags.DEFAULT);
        call.defineNode();
        NodeModel block = refractionBlock(inFunction, OFFSET);
        wire(inFunction, valuePin(block, OFFSET), call.getOutputsById().get(out.getUid().toString()));
        expectSceneColorError(helper, "in a function", inFunction, block);

        // the colour may read it, and alpha where nothing is cut by it
        RenderTypeGraph fine = new RenderTypeGraph();
        NodeModel fineBlock = refractionBlock(fine, OFFSET);
        NodeModel alpha = addBlock(fine, fine.getFragmentStageModel(), FragmentAlphaBlock.class);
        wire(fine, alpha.getInputsById().get("alpha"), sceneColor(fine));
        assertFalse(helper, "alpha does not reach the program", refraction(fine).hasStageErrors());
        assertEq(helper, "and nothing is reported", 0, (int) count(checked(fine), SCENE_COLOR_ERROR, fineBlock));
        addBlock(fine, fine.getFragmentStageModel(), FragmentAlphaDiscardBlock.class);
        expectSceneColorError(helper, "the alpha holes are cut by", fine, fineBlock);
        helper.succeed();
    }

    private static void expectSceneColorError(GameTestHelper helper, String what, RenderTypeGraph graph, NodeModel block) {
        List<StageError> errors = refraction(graph).stageErrors();
        assertTrue(helper, what + ": got " + errors, errors.size() == 1 && errors.getFirst().nodeUid().equals(block.getUid()));
        String message = errors.getFirst().message();
        assertTrue(helper, what + ": a message in words, got " + message,
                message.contains("Scene Color") && !message.contains("ANY"));
        assertFalse(helper, what + ": the surface compiles", compile(graph).hasStageErrors());
        GraphLogger log = checked(graph);
        assertEq(helper, what + ": reported once, on the block", 1, (int) count(log, SCENE_COLOR_ERROR, block));
        assertTrue(helper, what + ": as an error", log.getEntries().stream()
                .anyMatch(e -> e.context() == block && e.level() == GraphLogger.Level.ERROR));
    }

    /** What only the offset reaches is checked as the rest of the graph is. */
    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
    public static void whatOnlyTheOffsetReachesIsChecked(GameTestHelper helper) {
        RenderTypeGraph graph = new RenderTypeGraph();
        NodeModel attribute = addRegisteredNode(graph, VertexAttributeInputNode.class);
        wire(graph, depthBias(refractionBlock(graph, OFFSET)), attribute.getOutputsById().get("out"));
        assertEq(helper, "a node of the vertex stage", 1,
                (int) count(checked(graph), "rendertypegraph.error.stage_affinity", attribute));

        RenderTypeGraph reader = hosted(BlendMode.TRANSLUCENT);
        NodeModel block = refractionBlock(reader, OFFSET);
        wire(reader, valuePin(block, OFFSET), sceneDepth(reader));
        assertTrue(helper, "the scene's depth is no reason for a warning", checked(reader).getEntries().stream()
                .noneMatch(e -> e.context() == block || e.message().getContents() instanceof TranslatableContents t
                        && t.getKey().equals("rendertypegraph.warn.shader_pack_scene")));
        helper.succeed();
    }

    /** The block that bends nothing says why: whoever draws the graph does not refract, or the surface is opaque. */
    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
    public static void aBlockThatBendsNothingSaysSo(GameTestHelper helper) {
        String notDrawn = "rendertypegraph.warn.refraction_not_drawn";
        String opaque = "rendertypegraph.warn.refraction_opaque";
        for (String key : List.of(notDrawn, opaque)) {
            explained(helper, key);
        }
        RenderTypeGraph alone = new RenderTypeGraph();
        NodeModel unused = refractionBlock(alone, OFFSET);
        assertEq(helper, "drawn by nothing that refracts", 1, (int) count(checked(alone), notDrawn, unused));
        assertEq(helper, "with one reason given", 0, (int) count(checked(alone), opaque, unused));
        for (BlendMode blend : List.of(BlendMode.OPAQUE, BlendMode.TRANSLUCENT, BlendMode.ADDITIVE)) {
            RenderTypeGraph graph = hosted(blend);
            NodeModel block = refractionBlock(graph, OFFSET);
            GraphLogger log = checked(graph);
            assertEq(helper, blend + ": it is drawn", 0, (int) count(log, notDrawn, block));
            assertEq(helper, blend + ": opaque", blend == BlendMode.OPAQUE ? 1 : 0, (int) count(log, opaque, block));
        }
        helper.succeed();
    }

    /** An unlit graph has a use for the Normal block when it refracts by the normal, and for no other surface block. */
    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
    public static void theNormalBlockOfAnUnlitGraph(GameTestHelper helper) {
        RenderTypeGraph graph = new RenderTypeGraph();
        NodeModel normal = normalBlock(graph, "tangent", 0f, 0f, 1f);
        NodeModel smoothness = addBlock(graph, graph.getFragmentStageModel(), FragmentSmoothnessBlock.class);
        assertEq(helper, "no refraction: warned about", 1, (int) count(checked(graph), UNLIT_WARNING, normal));
        NodeModel block = refractionBlock(graph, OFFSET);
        for (String mode : MODES) {
            setOption(block, "mode", mode);
            GraphLogger log = checked(graph);
            assertEq(helper, mode + ": the Normal block", mode.equals(OFFSET) ? 1 : 0, (int) count(log, UNLIT_WARNING, normal));
            assertEq(helper, mode + ": the Smoothness block", 1, (int) count(log, UNLIT_WARNING, smoothness));
            assertEq(helper, mode + ": the Refraction block", 0, (int) count(log, UNLIT_WARNING, block));
        }
        helper.succeed();
    }

    // ---- the block --------------------------------------------------------------------------

    /** The mode decides the first pin and is saved with it; one no version knows is read as an offset. */
    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
    public static void theModeSaves(GameTestHelper helper) {
        for (String mode : List.of(OFFSET, IOR, PIXEL_NORMAL, "sideways")) {
            RenderTypeGraph graph = new RenderTypeGraph();
            NodeModel block = refractionBlock(graph, mode);
            String pin = mode.equals(IOR) ? "ior" : mode.equals(PIXEL_NORMAL) ? "strength" : "offset";
            assertEq(helper, mode + ": the pins", List.of(pin, "depthBias"),
                    block.getInputsByDisplayOrder().stream().map(PortModel::getPortId).toList());
            setInputConstant(block, pin, pin.equals("offset") ? new Vector2f(0.25f, 0.5f) : (Object) 1.25f);
            setInputConstant(block, "depthBias", 0.75f);
            RenderTypeGraph loaded = RenderTypeGraphResource.INSTANCE.deserializeGraph(
                    RenderTypeGraphResource.INSTANCE.serializeGraph(graph));
            String source = refraction(loaded).fragmentSource();
            assertEq(helper, mode + " after a save", refraction(graph).fragmentSource(), source);
            assertTrue(helper, mode + ": with its values, got " + source, source.contains("0.75")
                    && source.contains(pin.equals("offset") ? "vec2(0.25, 0.5)" : "(1.25 - 1.0)"));
        }
        helper.succeed();
    }

    /** Every mode and pin has a name and a line about it; that both languages have the same keys is tested apart. */
    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
    public static void theBlockIsExplained(GameTestHelper helper) {
        String base = "kg.node.rt_fragment_refraction.";
        RenderTypeGraph graph = new RenderTypeGraph();
        NodeModel block = refractionBlock(graph, OFFSET);
        assertEq(helper, "the modes", MODES, new FragmentRefractionBlock().optionChoices("mode"));
        for (String mode : MODES) {
            setOption(block, "mode", mode);
            explained(helper, base + "option.mode." + mode);
            explained(helper, base + "option.mode.tooltip." + mode);
            for (PortModel pin : block.getInputsByDisplayOrder()) {
                explained(helper, base + "in." + pin.getName());
                explained(helper, "kg.pin." + pin.getName());
            }
        }
        helper.succeed();
    }

    private static void explained(GameTestHelper helper, String key) {
        assertTrue(helper, key + " has a text", Language.getInstance().has(key));
    }
}
