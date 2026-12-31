package com.lowdragmc.kilagraph.test.gametest.rendertypegraph;

import com.lowdragmc.kilagraph.Kilagraph;
import com.lowdragmc.kilagraph.editor.RenderTypeGraphResource;
import com.lowdragmc.kilagraph.rendertype.RenderTypeGraph;
import com.lowdragmc.kilagraph.rendertype.RenderTypeGraph.Settings.BlendMode;
import com.lowdragmc.kilagraph.rendertype.RenderTypeGraph.Settings.ShadingModel;
import com.lowdragmc.kilagraph.rendertype.RenderTypeGraphTypes;
import com.lowdragmc.kilagraph.rendertype.compiler.CompiledShaderGraph;
import com.lowdragmc.kilagraph.rendertype.compiler.CompiledSurface;
import com.lowdragmc.kilagraph.rendertype.compiler.GlslType;
import com.lowdragmc.kilagraph.rendertype.compiler.ShaderExpr;
import com.lowdragmc.kilagraph.rendertype.compiler.ShaderGraphCompiler;
import com.lowdragmc.kilagraph.rendertype.compiler.ShaderStage;
import com.lowdragmc.kilagraph.rendertype.compiler.WorldValue;
import com.lowdragmc.kilagraph.rendertype.format.KGVertexElements;
import com.lowdragmc.kilagraph.rendertype.format.VertexFormatPresets;
import com.lowdragmc.kilagraph.rendertype.iris.PackSurfaceBuiltins;
import com.lowdragmc.kilagraph.rendertype.iris.PackSurfaceInjector;
import com.lowdragmc.kilagraph.rendertype.nodes.fog.ApplyFogNode;
import com.lowdragmc.kilagraph.rendertype.nodes.fragment.FragmentAlphaBlock;
import com.lowdragmc.kilagraph.rendertype.nodes.fragment.FragmentAlphaDiscardBlock;
import com.lowdragmc.kilagraph.rendertype.nodes.fragment.FragmentEmissionBlock;
import com.lowdragmc.kilagraph.rendertype.nodes.fragment.FragmentEmissivenessBlock;
import com.lowdragmc.kilagraph.rendertype.nodes.fragment.FragmentMetallicBlock;
import com.lowdragmc.kilagraph.rendertype.nodes.fragment.FragmentNormalBlock;
import com.lowdragmc.kilagraph.rendertype.nodes.fragment.FragmentSmoothnessBlock;
import com.lowdragmc.kilagraph.rendertype.nodes.input.VertexColorNode;
import com.lowdragmc.kilagraph.rendertype.nodes.input.basic.Vec3Node;
import com.lowdragmc.kilagraph.rendertype.nodes.input.fragment.FrontFacingNode;
import com.lowdragmc.kilagraph.rendertype.nodes.input.fragment.SphericalDistanceFragmentInputNode;
import com.lowdragmc.kilagraph.rendertype.nodes.input.vertex.VertexAttributeInputNode;
import com.lowdragmc.kilagraph.rendertype.nodes.vertex.VaryingCustomVec4Block;
import com.lowdragmc.kilagraph.rendertype.nodes.lighting.MixLightNode;
import com.lowdragmc.kilagraph.rendertype.nodes.logic.BranchNode;
import com.lowdragmc.kilagraph.rendertype.nodes.logic.RenderEnvironmentSwitchNode;
import com.lowdragmc.kilagraph.rendertype.nodes.scene.SceneColorNode;
import com.lowdragmc.kilagraph.rendertype.nodes.scene.WorldEnvironmentNode;
import com.lowdragmc.kilagraph.rendertype.nodes.vertex.VertexModelNormalBlock;
import com.lowdragmc.kilagraph.rendertype.nodes.vertex.VertexModelPositionBlock;
import com.lowdragmc.kilagraph.rendertype.nodes.vertex.VertexPositionBlock;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.graph.GraphLogger;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.SpawnFlags;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.graph.CustomGraphModelImpl;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.NodeModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.type.TypeHandles;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.variable.VariableKind;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.SubgraphNodeModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.variable.VariableDeclarationModelBase;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.variable.VariableScope;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import org.joml.Vector2f;
import org.joml.Vector4f;

import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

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
 * The shading model and the shader-pack build of a graph: a lit graph's own program lights and fogs its outputs
 * the vanilla way, {@link ShaderGraphCompiler#compileSurface()} turns the graph into functions a pack's program
 * calls, and the nodes that depend on the environment follow the compile they are in. Pins the generated source;
 * whether it links inside a pack's program is checked in game.
 */
@GameTestHolder(Kilagraph.MODID)
public final class SurfaceCompilerGameTest {

    private SurfaceCompilerGameTest() {}

    private static RenderTypeGraph lit(RenderTypeGraph graph) {
        graph.setSettings(graph.getSettings().withShadingModel(ShadingModel.LIT));
        return graph;
    }

    private static CompiledShaderGraph compile(RenderTypeGraph graph) {
        return new ShaderGraphCompiler(graph).compile();
    }

    private static CompiledSurface surface(RenderTypeGraph graph) {
        return new ShaderGraphCompiler(graph).compileSurface();
    }

    private static NodeModel emissionFrom(RenderTypeGraph graph, NodeModel source, String port) {
        NodeModel emission = addBlock(graph, graph.getFragmentStageModel(), FragmentEmissionBlock.class);
        wire(graph, emission.getInputsById().get("color"), source.getOutputsById().get(port));
        return emission;
    }

    private static NodeModel vec3(RenderTypeGraph graph, float x, float y, float z) {
        NodeModel node = addNode(graph, Vec3Node.class);
        setInputConstant(node, "x", x);
        setInputConstant(node, "y", y);
        setInputConstant(node, "z", z);
        return node;
    }

    // ---- settings ---------------------------------------------------------------------------

    /** Every graph that existed before the choice was unlit, whether built in code, by the old constructor or
     *  loaded from a save without the key; a lit graph saves and loads as lit. */
    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
    public static void shadingModelDefaultsToUnlitAndSaves(GameTestHelper helper) {
        var defaults = RenderTypeGraph.Settings.defaults();
        assertEq(helper, "defaults are unlit", ShadingModel.UNLIT, defaults.shadingModel());
        var old = new RenderTypeGraph.Settings(defaults.vertexFormatElements(), defaults.vertexFormatMode(),
                defaults.blend(), defaults.depthTest(), defaults.depthWrite(), defaults.cull(),
                defaults.outputTarget(), defaults.affectsOutline(), defaults.sortOnUpload());
        assertEq(helper, "the pre-shading-model constructor is unlit", ShadingModel.UNLIT, old.shadingModel());
        assertTrue(helper, "withShadingModel(LIT) is lit", defaults.withShadingModel(ShadingModel.LIT).isLit());
        assertEq(helper, "withShadingModel keeps the rest", uncommonSettings(ShadingModel.LIT),
                uncommonSettings(ShadingModel.UNLIT).withShadingModel(ShadingModel.LIT));

        RenderTypeGraph graph = lit(new RenderTypeGraph());
        CompoundTag tag = RenderTypeGraphResource.INSTANCE.serializeGraph(graph);
        RenderTypeGraph restored = RenderTypeGraphResource.INSTANCE.deserializeGraph(tag);
        assertEq(helper, "a lit graph loads lit", ShadingModel.LIT, restored.getSettings().shadingModel());

        CompoundTag settings = tag.getCompound("settings");
        assertTrue(helper, "the settings tag carries the shading model", settings.contains("shadingModel"));
        settings.remove("shadingModel");
        RenderTypeGraph legacy = RenderTypeGraphResource.INSTANCE.deserializeGraph(tag);
        assertEq(helper, "a save without the key loads unlit", ShadingModel.UNLIT,
                legacy.getSettings().shadingModel());
        helper.succeed();
    }

    /** Nothing in it is a default. */
    private static RenderTypeGraph.Settings uncommonSettings(ShadingModel shading) {
        var defaults = RenderTypeGraph.Settings.defaults();
        return new RenderTypeGraph.Settings(VertexFormatPresets.BLOCK,
                RenderTypeGraph.Settings.VertexFormatMode.TRIANGLES, BlendMode.ADDITIVE,
                RenderTypeGraph.Settings.DepthTest.ALWAYS, !defaults.depthWrite(), !defaults.cull(),
                RenderTypeGraph.Settings.OutputTarget.WEATHER, !defaults.affectsOutline(), !defaults.sortOnUpload(),
                shading);
    }

    // ---- the lit program (no shader pack) ---------------------------------------------------

    /** Unlit is the compile it always was: no lighting after the outputs, and Vertex Color's Auto is Mix Light. */
    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
    public static void unlitGraphIsNotLitAfterItsOutputs(GameTestHelper helper) {
        RenderTypeGraph auto = new RenderTypeGraph();
        CompiledShaderGraph compiled = compile(auto);
        assertFalse(helper, "no lightmap varying of the lit model", compiled.fragmentSource().contains("kg_lightmapColor"));
        assertTrue(helper, "the default graph lights its vertex colour itself (in the vsh)",
                compiled.vertexSource().contains("minecraft_mix_light("));

        RenderTypeGraph explicit = new RenderTypeGraph();
        NodeModel vc = addNode(explicit, VertexColorNode.class);
        setOption(vc, "mode", VertexColorNode.MODE_MIX_LIGHT);
        emissionFrom(explicit, vc, "out");
        RenderTypeGraph viaAuto = new RenderTypeGraph();
        emissionFrom(viaAuto, addNode(viaAuto, VertexColorNode.class), "out");
        CompiledShaderGraph a = compile(explicit);
        CompiledShaderGraph b = compile(viaAuto);
        assertEq(helper, "Auto compiles as Mix Light in an unlit graph (vsh)",
                withoutNodeIds(a.vertexSource()), withoutNodeIds(b.vertexSource()));
        assertEq(helper, "Auto compiles as Mix Light in an unlit graph (fsh)",
                withoutNodeIds(a.fragmentSource()), withoutNodeIds(b.fragmentSource()));
        helper.succeed();
    }

    /** Texture uniforms are named after their node's random id, so two builds of one graph differ only there. */
    private static String withoutNodeIds(String source) {
        return source.replaceAll("kg_tex_[0-9a-f_]{36}", "kg_tex_ID");
    }

    /**
     * A lit graph is lit like a vanilla entity after its outputs: the lightmap at the vertex times the two
     * directional lights (0.6 each, 0.4 ambient) on the surface normal, then fogged; emission is added after, as much
     * of it as the fog leaves.
     */
    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
    public static void litGraphIsLitAndFoggedAfterItsOutputs(GameTestHelper helper) {
        RenderTypeGraph graph = lit(new RenderTypeGraph());
        emissionFrom(graph, vec3(graph, 0.25f, 0.5f, 0.75f), "out");
        CompiledShaderGraph compiled = compile(graph);
        String vsh = compiled.vertexSource();
        String fsh = compiled.fragmentSource();
        assertTrue(helper, "the vsh samples the lightmap into a varying",
                vsh.contains("kg_lightmapColor = minecraft_sample_lightmap(Sampler2, UV2)"));
        assertTrue(helper, "the fsh reads it", fsh.contains("in vec4 kg_lightmapColor;"));
        assertTrue(helper, "both directional lights", fsh.contains("dot(Light0_Direction, ")
                && fsh.contains("dot(Light1_Direction, "));
        assertTrue(helper, "0.6 per light, 0.4 ambient", fsh.contains(" * 0.6)") && fsh.contains(" + 0.4)"));
        assertTrue(helper, "then vanilla fog", fsh.contains("linear_fog(vec4("));
        assertTrue(helper, "the lightmap is bound", compiled.usesLightmap());
        int fog = fsh.lastIndexOf("linear_fog(vec4(");
        int emission = fsh.indexOf("kg_baseColor += ");
        assertTrue(helper, "emission is added after the lighting and fog", emission > fog && fog >= 0);
        int faded = fsh.indexOf(" * linear_fog_fade(");
        assertTrue(helper, "the fog fades the emission", faded >= 0);
        String name = fsh.substring(fsh.lastIndexOf("vec3 ", faded) + 5, fsh.lastIndexOf(" = ", faded));
        assertTrue(helper, "what is left of it is what is added", fsh.contains("kg_baseColor += " + name + ";"));
        helper.succeed();
    }

    /** The Normal block is what the lit program lights with, turned into world space from the space it names. */
    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
    public static void litProgramLightsWithTheNormalBlock(GameTestHelper helper) {
        for (String space : List.of("tangent", "object", "world")) {
            RenderTypeGraph graph = lit(new RenderTypeGraph());
            NodeModel normal = addBlock(graph, graph.getFragmentStageModel(), FragmentNormalBlock.class);
            setOption(normal, "space", space);
            wire(graph, normal.getInputsById().get("normal"), vec3(graph, 0.0f, 0.5f, 0.75f).getOutputsById().get("out"));
            String fsh = compile(graph).fragmentSource();
            assertTrue(helper, space + ": the block's value reaches the lighting", fsh.contains("vec3(0.0, 0.5, 0.75)"));
            switch (space) {
                case "tangent" -> assertTrue(helper, "tangent is turned through the uv frame",
                        fsh.contains("kg_tangentFrameFromUv"));
                case "object" -> assertTrue(helper, "object is turned into world through the view",
                        fsh.contains("kg_IViewMat") && !fsh.contains("kg_tangentFrameFromUv"));
                default -> assertFalse(helper, "world needs no frame", fsh.contains("kg_tangentFrameFromUv"));
            }
        }
        helper.succeed();
    }

    // ---- what depends on the shading model --------------------------------------------------

    /** In a lit graph Vertex Color's Auto is the raw colour; picking a lighting mode there is reported. */
    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
    public static void vertexColorFollowsTheShadingModel(GameTestHelper helper) {
        RenderTypeGraph auto = lit(new RenderTypeGraph());
        NodeModel autoNode = addNode(auto, VertexColorNode.class);
        emissionFrom(auto, autoNode, "out");
        var autoCompiler = new ShaderGraphCompiler(auto);
        CompiledShaderGraph autoCompiled = autoCompiler.compile();
        // the default network's own Vertex Color is Auto too, so no mix_light anywhere
        assertFalse(helper, "Auto is not lit in a lit graph", autoCompiled.vertexSource().contains("minecraft_mix_light(")
                || autoCompiled.fragmentSource().contains("minecraft_mix_light("));
        assertFalse(helper, "Auto is not reported", autoCompiler.selfLightingNodes().contains(autoNode.getUid()));

        RenderTypeGraph mix = lit(new RenderTypeGraph());
        NodeModel mixNode = addNode(mix, VertexColorNode.class);
        setOption(mixNode, "mode", VertexColorNode.MODE_MIX_LIGHT);
        emissionFrom(mix, mixNode, "out");
        var mixCompiler = new ShaderGraphCompiler(mix);
        assertTrue(helper, "Mix Light is still Mix Light (in the vsh)", mixCompiler.compile().vertexSource()
                .contains("minecraft_mix_light("));
        assertTrue(helper, "and reported as lighting twice", mixCompiler.selfLightingNodes().contains(mixNode.getUid()));

        RenderTypeGraph unlit = new RenderTypeGraph();
        NodeModel unlitNode = addNode(unlit, MixLightNode.class);
        emissionFrom(unlit, unlitNode, "litColor");
        var unlitCompiler = new ShaderGraphCompiler(unlit);
        unlitCompiler.compile();
        assertTrue(helper, "nothing is reported in an unlit graph", unlitCompiler.selfLightingNodes().isEmpty());
        helper.succeed();
    }

    /** The editor's checks: lighting twice in a lit graph, surface blocks in an unlit one, the clip-space block. */
    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
    public static void graphChecksReportShadingModelMistakes(GameTestHelper helper) {
        RenderTypeGraph litGraph = lit(new RenderTypeGraph());
        NodeModel fog = addRegisteredNode(litGraph, ApplyFogNode.class);
        emissionFrom(litGraph, fog, "out");
        var litLog = new GraphLogger();
        litGraph.onGraphChanged(litLog);
        assertTrue(helper, "Apply Fog in a lit graph is reported on the node",
                hasEntry(litLog, "rendertypegraph.warn.lights_twice", fog));

        RenderTypeGraph unlitGraph = new RenderTypeGraph();
        NodeModel smoothness = addBlock(unlitGraph, unlitGraph.getFragmentStageModel(), FragmentSmoothnessBlock.class);
        NodeModel position = addBlock(unlitGraph, unlitGraph.getVertexStageModel(), VertexPositionBlock.class);
        var unlitLog = new GraphLogger();
        unlitGraph.onGraphChanged(unlitLog);
        assertTrue(helper, "a surface block in an unlit graph is reported",
                hasEntry(unlitLog, "rendertypegraph.warn.surface_block_unlit", smoothness));
        assertTrue(helper, "the clip-space position block is reported as not drawn with a pack",
                hasEntry(unlitLog, "rendertypegraph.warn.shader_pack_unsupported", position));
        assertFalse(helper, "nothing lights twice in an unlit graph",
                hasEntry(unlitLog, "rendertypegraph.warn.lights_twice", null));

        RenderTypeGraph clean = lit(new RenderTypeGraph());
        addBlock(clean, clean.getFragmentStageModel(), FragmentSmoothnessBlock.class);
        var cleanLog = new GraphLogger();
        clean.onGraphChanged(cleanLog);
        assertFalse(helper, "a surface block in a lit graph is fine",
                hasEntry(cleanLog, "rendertypegraph.warn.surface_block_unlit", null));
        // The default graph set lit: its Vertex Color is Auto (fine), its fog sits in a subgraph node.
        long twice = cleanLog.getEntries().stream().filter(e -> isKey(e, "rendertypegraph.warn.lights_twice")).count();
        assertEq(helper, "only the default graph's fog lights twice", 1, (int) twice);
        assertTrue(helper, "reported on the subgraph node the user sees", cleanLog.getEntries().stream()
                .anyMatch(e -> isKey(e, "rendertypegraph.warn.lights_twice") && e.context() instanceof SubgraphNodeModel));
        helper.succeed();
    }

    /** What keeps a graph from being drawn under a pack is said in the editor, and not of a graph that is drawn. */
    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
    public static void graphChecksSayWhatNoPackDraws(GameTestHelper helper) {
        String format = "rendertypegraph.warn.shader_pack_vertex_format";
        String primitive = "rendertypegraph.warn.shader_pack_primitive";
        String scene = "rendertypegraph.warn.shader_pack_scene";
        var fine = checked(new RenderTypeGraph());
        for (String key : List.of(format, primitive, scene)) {
            assertFalse(helper, key + " of the default graph", hasEntry(fine, key, null));
        }

        RenderTypeGraph block = new RenderTypeGraph();
        block.setSettings(uncommonSettings(ShadingModel.LIT));
        var blockLog = checked(block);
        assertTrue(helper, "another vertex format", hasEntry(blockLog, format, null) && !hasEntry(blockLog, primitive, null));

        RenderTypeGraph lines = new RenderTypeGraph();
        var s = lines.getSettings();
        lines.setSettings(new RenderTypeGraph.Settings(s.vertexFormatElements(),
                RenderTypeGraph.Settings.VertexFormatMode.LINES, s.blend(), s.depthTest(), s.depthWrite(), s.cull(),
                s.outputTarget(), s.affectsOutline(), s.sortOnUpload(), s.shadingModel()));
        var linesLog = checked(lines);
        assertTrue(helper, "another primitive", hasEntry(linesLog, primitive, null) && !hasEntry(linesLog, format, null));

        RenderTypeGraph reader = new RenderTypeGraph();
        emissionFrom(reader, addNode(reader, SceneColorNode.class), "out");
        assertTrue(helper, "one that reads the scene", hasEntry(checked(reader), scene, null));
        RenderTypeGraph hosted = new RenderTypeGraph() {
            @Override
            public boolean drawnWithShaderPackPrograms() {
                return true;
            }

            @Override
            protected boolean drawsSceneReadersUnderShaderPacks() {
                return true;
            }
        };
        emissionFrom(hosted, addNode(hosted, SceneColorNode.class), "out");
        addBlock(hosted, hosted.getVertexStageModel(), VertexPositionBlock.class);
        var hostedLog = checked(hosted);
        assertFalse(helper, "unless its host draws it", hasEntry(hostedLog, scene, null));
        assertTrue(helper, "a host's graph drawn with the pack's programs is checked for them",
                hasEntry(hostedLog, "rendertypegraph.warn.shader_pack_unsupported", null));

        RenderTypeGraph ownProgram = new RenderTypeGraph() {};
        emissionFrom(ownProgram, addNode(ownProgram, SceneColorNode.class), "out");
        assertFalse(helper, "a host's graph that says nothing is drawn with its own program",
                hasEntry(checked(ownProgram), scene, null));
        helper.succeed();
    }

    /** A node in the wrong stage is reported whichever side of the switch it is on, and once if on both. */
    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
    public static void misplacedNodesAreReportedInEitherEnvironment(GameTestHelper helper) {
        for (List<String> sides : List.of(List.of("vanilla"), List.of("shaderPack"), List.of("vanilla", "shaderPack"))) {
            RenderTypeGraph graph = new RenderTypeGraph();
            NodeModel attribute = addRegisteredNode(graph, VertexAttributeInputNode.class);
            NodeModel sw = addNode(graph, RenderEnvironmentSwitchNode.class);
            for (String side : sides) {
                wire(graph, sw.getInputsById().get(side), attribute.getOutputsById().get("out"));
            }
            emissionFrom(graph, sw, "out");
            assertEq(helper, "on " + sides, 1, (int) checked(graph).getEntries().stream()
                    .filter(e -> isKey(e, "rendertypegraph.error.stage_affinity") && e.context() == attribute).count());
        }
        helper.succeed();
    }

    private static GraphLogger checked(RenderTypeGraph graph) {
        var log = new GraphLogger();
        graph.onGraphChanged(log);
        return log;
    }

    private static boolean isKey(GraphLogger.Entry entry, String key) {
        return entry.message().getContents() instanceof TranslatableContents t && t.getKey().equals(key);
    }

    /** Whether {@code log} has an entry with the translation {@code key} (on {@code context}, when not null). */
    private static boolean hasEntry(GraphLogger log, String key, NodeModel context) {
        for (var entry : log.getEntries()) {
            if (isKey(entry, key) && (context == null || entry.context() == context)) {
                return true;
            }
        }
        return false;
    }

    // ---- the surface (shader pack) ----------------------------------------------------------

    /**
     * The surface is two functions and the globals they share, not a program: the pack's program sets the
     * {@code kg_in_*} inputs, calls {@code kg_vertex()} and {@code kg_surface()}, and lights what comes back.
     */
    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
    public static void surfaceIsFunctionsForAPacksProgram(GameTestHelper helper) {
        RenderTypeGraph graph = lit(new RenderTypeGraph());
        NodeModel smoothness = addBlock(graph, graph.getFragmentStageModel(), FragmentSmoothnessBlock.class);
        setInputConstant(smoothness, "smoothness", 0.625f);
        addBlock(graph, graph.getFragmentStageModel(), FragmentMetallicBlock.class);
        CompiledSurface surface = surface(graph);
        String vsh = surface.vertexSource();
        String fsh = surface.fragmentSource();

        assertFalse(helper, "no version line, the program has its own", vsh.contains("#version") || fsh.contains("#version"));
        assertFalse(helper, "no main()", vsh.contains("void main(") || fsh.contains("void main("));
        assertTrue(helper, "vertex function", vsh.contains("void kg_vertex() {"));
        assertTrue(helper, "it hands back position and normal",
                vsh.contains("kg_outPosition = ") && vsh.contains("kg_outNormal = "));
        assertFalse(helper, "it does not place the vertex itself", vsh.contains("gl_Position"));
        assertFalse(helper, "no chunk offset (vanilla terrain's own)", vsh.contains("ModelOffset"));
        assertTrue(helper, "it reads the program's position", surface.vertexInputs().containsKey("kg_in_Position"));
        assertEq(helper, "as a vec3", "vec3", surface.vertexInputs().get("kg_in_Position"));
        assertTrue(helper, "inputs are plain globals the program sets", vsh.contains("vec3 kg_in_Position;"));
        assertFalse(helper, "no attribute declarations", vsh.contains("in vec3 Position;"));

        assertTrue(helper, "surface function", fsh.contains("kg_Surface kg_surface() {") && fsh.contains("return kg_s;"));
        assertTrue(helper, "the struct is declared", fsh.contains("struct kg_Surface {"));
        assertFalse(helper, "nothing written to the screen", fsh.contains("fragColor"));
        assertFalse(helper, "no vanilla lighting", fsh.contains("Light0_Direction") || fsh.contains("kg_lightmapColor"));
        assertTrue(helper, "the smoothness block's value", fsh.contains("kg_s.smoothness = 0.625;"));
        assertTrue(helper, "an absent block's default", fsh.contains("kg_s.ao = 1.0;"));
        for (String varying : surface.varyings().keySet()) {
            assertTrue(helper, "varying " + varying + " is the graph's own", varying.startsWith("kg_v_"));
        }
        assertTrue(helper, "the default network's uv crosses as a varying", !surface.varyings().isEmpty());
        assertEq(helper, "drawable", null, PackSurfaceInjector.unsupportedReason(surface));
        assertEq(helper, "the same graph hashes the same", surface.contentHash(), surface(graph).contentHash());
        assertFalse(helper, "an unlit one is another, whatever its source", surface(new RenderTypeGraph()).contentHash()
                .equals(surface(lit(new RenderTypeGraph())).contentHash()));
        helper.succeed();
    }

    /** A variable named as something the generated source declares is still read as the variable. */
    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
    public static void variablesKeepOffTheCompilersNames(GameTestHelper helper) {
        for (String name : List.of("alpha", "s", "surface", "Time")) {
            RenderTypeGraph graph = lit(new RenderTypeGraph());
            exposedFloat(graph, name, 0.5f);
            CompiledSurface surface = surface(graph);
            String uniform = "kg_" + name + "_1";
            assertEq(helper, "the uniform of '" + name + "'", uniform, surface.uniformFields().get(name).name());
            assertTrue(helper, "it is declared", surface.fragmentSource().contains("uniform float " + uniform + ";"));
        }
        // names the compiler makes up as it goes: the world's values, the varyings, the inputs, baked curves
        for (String name : List.of("World rain", "v scale", "in UV0", "curve 0", "grad 12")) {
            RenderTypeGraph graph = lit(new RenderTypeGraph());
            exposedFloat(graph, name, 0.5f);
            assertEq(helper, "the uniform of '" + name + "'", "kg_var_" + name.replace(' ', '_'),
                    surface(graph).uniformFields().get(name).name());
        }
        // names of no letter GLSL knows all come down to the same, and a doubled underscore is GLSL's own
        RenderTypeGraph graph = lit(new RenderTypeGraph());
        for (String name : List.of("\u65cb\u81c2", "\u914d\u8272")) exposedFloat(graph, name, 0.5f);
        var fields = surface(graph).uniformFields();
        assertEq(helper, "each has a uniform", 2L, fields.values().stream().map(field -> field.name()).distinct().count());
        for (var field : fields.values()) assertFalse(helper, "'" + field.name() + "' is a name GLSL takes", field.name().contains("__"));
        helper.succeed();
    }

    /** An exposed variable driving the surface's smoothness. */
    private static VariableDeclarationModelBase exposedFloat(RenderTypeGraph graph, String name, float value) {
        var variable = (VariableDeclarationModelBase) graph.graphModel.createVariable(
                name, TypeHandles.FLOAT, value, VariableKind.INPUT);
        variable.setScope(VariableScope.EXPOSED);
        var node = graph.graphModel.createVariableNode(variable, new Vector2f(), null, null);
        NodeModel smoothness = addBlock(graph, graph.getFragmentStageModel(), FragmentSmoothnessBlock.class);
        wire(graph, smoothness.getInputsById().get("smoothness"), node.getOutputPort());
        return variable;
    }

    /** An unlit graph's colour is final, emission included, and it hands no surface on. */
    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
    public static void unlitSurfaceHandsOnFinalColour(GameTestHelper helper) {
        RenderTypeGraph graph = new RenderTypeGraph();
        emissionFrom(graph, vec3(graph, 0.25f, 0.5f, 0.75f), "out");
        addBlock(graph, graph.getFragmentStageModel(), FragmentSmoothnessBlock.class);
        String fsh = surface(graph).fragmentSource();
        // node outputs are hoisted into temps, so the value and its use are on different lines
        assertTrue(helper, "emission goes into the albedo",
                fsh.contains("vec3(0.25, 0.5, 0.75)") && fsh.contains("kg_baseColor += "));
        assertTrue(helper, "no glow handed on", fsh.contains("kg_s.emission = 0.0;")
                && fsh.contains("kg_s.emissionColor = vec3(0.0);"));
        assertTrue(helper, "surface blocks are not read", fsh.contains("kg_s.smoothness = 0.0;"));

        RenderTypeGraph litGraph = lit(new RenderTypeGraph());
        emissionFrom(litGraph, vec3(litGraph, 0.25f, 0.5f, 0.75f), "out");
        String litFsh = surface(litGraph).fragmentSource();
        assertFalse(helper, "a lit graph keeps emission out of the albedo", litFsh.contains("kg_baseColor += "));
        assertTrue(helper, "and hands it on as the glow colour", litFsh.contains("vec3(0.25, 0.5, 0.75)")
                && litFsh.contains("kg_s.emissionColor = ") && !litFsh.contains("kg_s.emissionColor = vec3(0.0);"));
        assertTrue(helper, "its strength from the brightest channel", litFsh.contains("kg_s.emission = max(")
                && !surface(litGraph).setsEmissiveness());
        NodeModel strength = addBlock(litGraph, litGraph.getFragmentStageModel(), FragmentEmissivenessBlock.class);
        setInputConstant(strength, "emissiveness", 0.375f);
        assertTrue(helper, "unless Emissiveness says",
                surface(litGraph).fragmentSource().contains("kg_s.emission = 0.375;")
                        && surface(litGraph).setsEmissiveness());
        helper.succeed();
    }

    /** What a host is told of an emission that is not a glow; the graph's own program knows no difference. */
    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
    public static void emissionCanBeAskedForAsItIs(GameTestHelper helper) {
        RenderTypeGraph graph = lit(new RenderTypeGraph());
        NodeModel block = emissionFrom(graph, vec3(graph, 0.25f, 0.5f, 0.75f), "out");
        CompiledSurface glow = surface(graph);
        String own = compile(graph).fragmentSource();
        assertFalse(helper, "a glow unless it is asked for", glow.emissionAsIs());

        setOption(block, FragmentEmissionBlock.OPTION, FragmentEmissionBlock.AS_IS);
        CompiledSurface asIs = surface(graph);
        assertTrue(helper, "told to the host", asIs.emissionAsIs() && asIs.emitsColor());
        assertEq(helper, "with the same colour", glow.fragmentSource(), asIs.fragmentSource());
        assertEq(helper, "and nothing else without a pack", own, compile(graph).fragmentSource());

        RenderTypeGraph unlit = new RenderTypeGraph();
        setOption(emissionFrom(unlit, vec3(unlit, 0.25f, 0.5f, 0.75f), "out"),
                FragmentEmissionBlock.OPTION, FragmentEmissionBlock.AS_IS);
        assertFalse(helper, "an unlit graph has no glow of its own", surface(unlit).emissionAsIs());
        helper.succeed();
    }

    /**
     * A normal handed to the pack is in tangent space; turning one given in another space uses the program's
     * own tangent with the bitangent the way packs build theirs, {@code cross(T, N) * w}.
     */
    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
    public static void surfaceNormalUsesTheProgramsTangent(GameTestHelper helper) {
        RenderTypeGraph graph = lit(new RenderTypeGraph());
        NodeModel normal = addBlock(graph, graph.getFragmentStageModel(), FragmentNormalBlock.class);
        setOption(normal, "space", "world");
        wire(graph, normal.getInputsById().get("normal"), vec3(graph, 0.0f, 1.0f, 0.0f).getOutputsById().get("out"));
        CompiledSurface surface = surface(graph);
        String fsh = surface.fragmentSource();
        assertEq(helper, "the program's tangent is an input", "vec4", surface.vertexInputs().get("kg_in_Tangent"));
        assertTrue(helper, "carried to the fragment", surface.vertexSource().contains("kg_v_kg_objectTangent = kg_in_Tangent;"));
        assertTrue(helper, "bitangent as packs build it",
                fsh.contains("(cross(") && fsh.contains("sign(kg_v_kg_objectTangent.w)"));
        assertFalse(helper, "no derived frame", fsh.contains("kg_tangentFrameFromUv") || fsh.contains("kg_tangentFrameFromNormal"));

        RenderTypeGraph tangent = lit(new RenderTypeGraph());
        NodeModel tangentNormal = addBlock(tangent, tangent.getFragmentStageModel(), FragmentNormalBlock.class);
        wire(tangent, tangentNormal.getInputsById().get("normal"), vec3(tangent, 0.0f, 0.5f, 0.75f).getOutputsById().get("out"));
        CompiledSurface tangentSurface = surface(tangent);
        String tangentFsh = tangentSurface.fragmentSource();
        assertTrue(helper, "a tangent-space normal goes straight through", tangentFsh.contains("vec3(0.0, 0.5, 0.75)")
                && tangentFsh.contains("kg_s.normal = normalize(f_") && !tangentFsh.contains("cross("));
        assertFalse(helper, "and needs no tangent", tangentSurface.vertexInputs().containsKey("kg_in_Tangent"));
        helper.succeed();
    }

    /** Every attribute read goes through the compiler, so in a surface it is one of the inputs the program sets. */
    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
    public static void surfaceReadsEveryAttributeFromTheProgram(GameTestHelper helper) {
        RenderTypeGraph graph = new RenderTypeGraph();
        NodeModel attribute = addNode(graph, VertexAttributeInputNode.class);
        setOption(attribute, "element", "color");
        NodeModel varying = addBlock(graph, graph.getVertexStageModel(), VaryingCustomVec4Block.class);
        wire(graph, varying.getInputsById().get("value"), attribute.getOutputsById().get("out"));
        NodeModel distance = addNode(graph, SphericalDistanceFragmentInputNode.class);
        NodeModel mix = addNode(graph, Vec3Node.class);
        wire(graph, mix.getInputsById().get("x"), distance.getOutputsById().get("out"));
        NodeModel emission = addBlock(graph, graph.getFragmentStageModel(), FragmentEmissionBlock.class);
        wire(graph, emission.getInputsById().get("color"), varying.getOutputsById().get("value"));
        NodeModel alpha = addBlock(graph, graph.getFragmentStageModel(), FragmentAlphaBlock.class);
        wire(graph, alpha.getInputsById().get("alpha"), mix.getOutputsById().get("out"));

        CompiledSurface surface = surface(graph);
        String vsh = surface.vertexSource();
        assertTrue(helper, "the attribute node reads the program's colour", vsh.contains(" = kg_in_Color;"));
        assertFalse(helper, "never a raw attribute name", vsh.matches("(?s).*[^_]Color;.*"));
        assertTrue(helper, "the fog distance reads the program's position",
                vsh.contains("fog_distance(kg_in_Position, 0)"));
        String program = compile(graph).vertexSource();
        assertTrue(helper, "the fog-distance node uses 1.21.1's fog_distance",
                program.contains("fog_distance(") && !program.contains("fog_spherical_distance"));
        helper.succeed();
    }

    /** The clip-space position block has nothing to drive in a pack's program: the surface says it is unsupported. */
    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
    public static void clipSpacePositionIsUnsupportedInASurface(GameTestHelper helper) {
        RenderTypeGraph graph = new RenderTypeGraph();
        NodeModel position = addBlock(graph, graph.getVertexStageModel(), VertexPositionBlock.class);
        CompiledSurface surface = surface(graph);
        assertTrue(helper, "listed", surface.unsupportedBlocks().contains(position.getUid()));
        assertTrue(helper, "not drawable", PackSurfaceInjector.unsupportedReason(surface) != null);
        assertFalse(helper, "never written", surface.vertexSource().contains("gl_Position"));
        helper.succeed();
    }

    /** What the Position and Normal blocks make of the vertex is what the pack's program is given in its place. */
    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
    public static void surfaceHandsOnAMovedVertex(GameTestHelper helper) {
        CompiledSurface still = surface(lit(new RenderTypeGraph()));
        assertTrue(helper, "the mesh's own", still.vertexSource().contains("kg_outPosition = kg_in_Position;")
                && still.vertexSource().contains("kg_outNormal = kg_in_Normal;"));
        assertFalse(helper, "nothing moved", still.displacesPosition() || still.displacesNormal());

        RenderTypeGraph graph = lit(new RenderTypeGraph());
        NodeModel position = addBlock(graph, graph.getVertexStageModel(), VertexModelPositionBlock.class);
        wire(graph, position.getInputsById().get("position"), vec3(graph, 0.25f, 0.5f, 0.75f).getOutputsById().get("out"));
        NodeModel normal = addBlock(graph, graph.getVertexStageModel(), VertexModelNormalBlock.class);
        wire(graph, normal.getInputsById().get("normal"), vec3(graph, 0.0f, 0.625f, 0.0f).getOutputsById().get("out"));
        CompiledSurface moved = surface(graph);
        String vsh = moved.vertexSource();
        assertTrue(helper, "both moved", moved.displacesPosition() && moved.displacesNormal());
        assertTrue(helper, "by the blocks", vsh.contains("vec3(0.25, 0.5, 0.75)") && vsh.contains("vec3(0.0, 0.625, 0.0)"));
        assertFalse(helper, "not the mesh's own", vsh.contains("kg_outPosition = kg_in_Position;")
                || vsh.contains("kg_outNormal = kg_in_Normal;"));
        helper.succeed();
    }

    /** An opaque surface hands the pack an alpha of 1, but cuts by its own first. */
    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
    public static void anOpaqueSurfaceIsCutByItsOwnAlpha(GameTestHelper helper) {
        RenderTypeGraph graph = lit(new RenderTypeGraph());
        NodeModel alpha = addBlock(graph, graph.getFragmentStageModel(), FragmentAlphaBlock.class);
        setInputConstant(alpha, "alpha", 0.25f);
        NodeModel discard = addBlock(graph, graph.getFragmentStageModel(), FragmentAlphaDiscardBlock.class);
        setInputConstant(discard, "cutoff", 0.375f);
        String fsh = surface(graph).fragmentSource();
        int cut = fsh.indexOf("if (kg_alpha < 0.375) discard;");
        assertTrue(helper, "cut, then handed on: " + fsh, cut > fsh.indexOf("float kg_alpha = 0.25;")
                && cut < fsh.indexOf("kg_s.alpha = 1.0;") && cut > 0);
        helper.succeed();
    }

    /** A host's object can be scaled unevenly: its normals turn into the world by the inverse transpose. */
    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
    public static void anObjectSpaceNormalTurnsByTheInverseTranspose(GameTestHelper helper) {
        RenderTypeGraph graph = lit(new RenderTypeGraph());
        NodeModel normal = addBlock(graph, graph.getFragmentStageModel(), FragmentNormalBlock.class);
        setOption(normal, "space", "object");
        class Host extends ShaderGraphCompiler {
            Host() {
                super(graph);
            }

            @Override
            protected ShaderExpr viewToObjectMatrix() {
                return new ShaderExpr("host_viewToObject", GlslType.MAT4);
            }
        }
        assertTrue(helper, "in the program", new Host().compile().fragmentSource()
                .contains("transpose(mat3(host_viewToObject))"));
        assertTrue(helper, "in the surface", new Host().compileSurface().fragmentSource()
                .contains("transpose(mat3(host_viewToObject))"));
        helper.succeed();
    }

    /** The Normal block's space saves by its name; one no version knows is read as tangent. */
    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
    public static void theNormalBlocksSpaceSaves(GameTestHelper helper) {
        for (String space : List.of("tangent", "object", "world", "sideways")) {
            RenderTypeGraph graph = lit(new RenderTypeGraph());
            NodeModel normal = addBlock(graph, graph.getFragmentStageModel(), FragmentNormalBlock.class);
            setOption(normal, "space", space);
            wire(graph, normal.getInputsById().get("normal"),
                    addRegisteredNode(graph, Vec3Node.class).getOutputsById().get("out"));
            RenderTypeGraph loaded = RenderTypeGraphResource.INSTANCE.deserializeGraph(
                    RenderTypeGraphResource.INSTANCE.serializeGraph(graph));
            assertEq(helper, space + " after a save", withoutNodeIds(compile(graph).fragmentSource()),
                    withoutNodeIds(compile(loaded).fragmentSource()));
            assertEq(helper, space + " through the uv frame", space.equals("tangent") || space.equals("sideways"),
                    compile(loaded).fragmentSource().contains("kg_tangentFrameFromUv"));
        }
        helper.succeed();
    }

    /** Every built-in value any node reads, whatever its options, has a source in a pack's program: without one a
     *  graph with that node gets no variant and is not drawn. */
    @GameTest(template = "empty", timeoutTicks = 2400)
    @PrefixGameTestTemplate(false)
    public static void everyNodesBuiltinsHaveASourceUnderAPack(GameTestHelper helper) {
        Set<String> read = new TreeSet<>();
        Set<String> missing = new TreeSet<>();
        for (var entry : ShaderGoldenGameTest.nodesById().entrySet()) {
            for (CompoundTag options : ShaderGoldenGameTest.optionCombinations(entry.getValue())) {
                for (String port : ShaderGoldenGameTest.outputPorts(entry.getValue(), options)) {
                    for (boolean vertex : new boolean[]{false, true}) {
                        RenderTypeGraph graph = new RenderTypeGraph();
                        NodeModel node = addNode(graph, entry.getValue());
                        ShaderGoldenGameTest.applyOptions(node, options);
                        NodeModel sink = vertex
                                ? addBlock(graph, graph.getVertexStageModel(), VertexModelPositionBlock.class)
                                : addBlock(graph, graph.getFragmentStageModel(), FragmentEmissionBlock.class);
                        var in = sink.getInputsById().get(vertex ? "position" : "color");
                        var out = node.getOutputsById().get(port);
                        if (out == null || !graph.graphModel.isCompatiblePort(out, in)) continue;
                        wire(graph, in, out);
                        CompiledSurface surface = surface(graph);
                        for (var builtins : List.of(surface.vertexBuiltins(), surface.fragmentBuiltins())) {
                            for (String name : builtins.keySet()) {
                                read.add(name);
                                if (PackSurfaceBuiltins.get(name) == null) missing.add(entry.getKey() + " reads " + name);
                            }
                        }
                    }
                }
            }
        }
        assertTrue(helper, "no source for " + missing, missing.isEmpty());
        // the walk reached the nodes that read the camera and the matrices
        assertTrue(helper, "read only " + read, read.containsAll(List.of("ModelViewMat", "ProjMat", "GameTime",
                "kg_IViewMat", "kg_CameraBlockPos", "kg_CameraBlockPosInt", "kg_CameraOffset")));
        helper.succeed();
    }

    // ---- what depends on the environment ----------------------------------------------------

    /** The switch compiles only the side of the environment it is compiled for. */
    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
    public static void renderEnvironmentSwitchPicksAtCompile(GameTestHelper helper) {
        RenderTypeGraph graph = new RenderTypeGraph();
        NodeModel sw = addNode(graph, RenderEnvironmentSwitchNode.class);
        wire(graph, sw.getInputsById().get("vanilla"), vec3(graph, 0.125f, 0.125f, 0.125f).getOutputsById().get("out"));
        wire(graph, sw.getInputsById().get("shaderPack"), vec3(graph, 0.875f, 0.875f, 0.875f).getOutputsById().get("out"));
        emissionFrom(graph, sw, "out");
        String program = compile(graph).fragmentSource();
        String pack = surface(graph).fragmentSource();
        String beside = new ShaderGraphCompiler(graph).besideShaderPack().compile().fragmentSource();
        assertTrue(helper, "vanilla side in the program", program.contains("0.125") && !program.contains("0.875"));
        assertTrue(helper, "pack side in the surface", pack.contains("0.875") && !pack.contains("0.125"));
        assertTrue(helper, "and in a program drawn over it", beside.contains("0.875") && !beside.contains("0.125"));
        assertTrue(helper, "which is a program still", beside.contains("void main()"));
        helper.succeed();
    }

    /** Inside a shader function too, so a node that lights only the side for vanilla lights nothing under a pack. */
    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
    public static void renderEnvironmentSwitchWorksInAFunction(GameTestHelper helper) {
        RenderTypeGraph graph = lit(new RenderTypeGraph());
        CustomGraphModelImpl inner = subgraphOf(graph.graphModel);
        NodeModel light = addRegisteredNode(inner, MixLightNode.class);
        NodeModel plain = addNode(inner, Vec3Node.class);
        setInputConstant(plain, "x", 0.875f);
        NodeModel sw = addNode(inner, RenderEnvironmentSwitchNode.class);
        inner.createWire(sw.getInputsById().get("vanilla"), light.getOutputsById().get("litColor"));
        inner.createWire(sw.getInputsById().get("shaderPack"), plain.getOutputsById().get("out"));
        var out = (VariableDeclarationModelBase) inner.createVariable("out", RenderTypeGraphTypes.VEC4, new Vector4f(),
                VariableKind.OUTPUT);
        inner.createWire(inner.createVariableNode(out, new Vector2f(), null, null).getInputPort(),
                sw.getOutputsById().get("out"));
        var call = graph.graphModel.createNodeWithType(SubgraphNodeModel.class, "fn", new Vector2f(), null,
                n -> n.setLocalSubgraph(inner), SpawnFlags.DEFAULT);
        call.defineNode();
        emissionFrom(graph, call, out.getUid().toString());

        var program = new ShaderGraphCompiler(graph);
        assertFalse(helper, "the pack's side is not in the program", program.compile().fragmentSource().contains("0.875"));
        assertTrue(helper, "which says there is another side", program.dependsOnEnvironment());
        assertTrue(helper, "whose side lights", program.selfLightingNodes().contains(light.getUid()));
        var pack = new ShaderGraphCompiler(graph);
        assertTrue(helper, "it is in the surface", pack.compileSurface().fragmentSource().contains("0.875"));
        assertFalse(helper, "where nothing lights", pack.selfLightingNodes().contains(light.getUid()));

        var log = new GraphLogger();
        graph.onGraphChanged(log);
        assertTrue(helper, "marked on the function the user sees", log.getEntries().stream()
                .anyMatch(e -> isKey(e, "rendertypegraph.warn.lights_twice") && e.context() == call));
        helper.succeed();
    }

    /** With a pack, Apply Fog passes the colour through: the pack fogs what it draws. */
    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
    public static void applyFogPassesThroughUnderAPack(GameTestHelper helper) {
        RenderTypeGraph graph = new RenderTypeGraph();
        NodeModel fog = addNode(graph, ApplyFogNode.class);
        emissionFrom(graph, fog, "out");
        assertTrue(helper, "fogged in the program", compile(graph).fragmentSource().contains("linear_fog("));
        assertFalse(helper, "not in the surface", surface(graph).fragmentSource().contains("linear_fog("));
        helper.succeed();
    }

    /** Front Facing asks the compiler, so a host that draws back faces as front can answer for them. */
    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
    public static void frontFacingIsTheHostsAnswer(GameTestHelper helper) {
        RenderTypeGraph graph = new RenderTypeGraph();
        NodeModel branch = addNode(graph, BranchNode.class);
        wire(graph, branch.getInputsById().get("predicate"), addNode(graph, FrontFacingNode.class).getOutputsById().get("out"));
        emissionFrom(graph, branch, "out");
        assertTrue(helper, "gl_FrontFacing by default", compile(graph).fragmentSource().contains("gl_FrontFacing"));
        String hosted = new ShaderGraphCompiler(graph) {
            @Override
            protected ShaderExpr frontFacing() {
                return new ShaderExpr("host_seenFront", GlslType.BOOL);
            }
        }.compile().fragmentSource();
        assertTrue(helper, "the host's answer", hosted.contains("host_seenFront") && !hosted.contains("gl_FrontFacing"));
        helper.succeed();
    }

    /** Each value of World Environment has its own port type and uniform, the same one in both environments. */
    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
    public static void worldEnvironmentReadsOneUniform(GameTestHelper helper) {
        for (WorldValue value : WorldValue.values()) {
            RenderTypeGraph graph = new RenderTypeGraph();
            NodeModel node = addNode(graph, WorldEnvironmentNode.class);
            setOption(node, "value", value.id());
            var out = node.getOutputsById().get("out");
            assertEq(helper, value + ": the port has the value's type", value.type(), GlslType.of(out.getDataTypeHandle()));
            emissionFrom(graph, node, "out");
            CompiledShaderGraph program = compile(graph);
            CompiledSurface surface = surface(graph);
            assertEq(helper, value + ": the program's uniform", value.type(), program.builtinUniforms().get(value.uniform()));
            assertEq(helper, value + ": the surface's", value.type(), surface.fragmentBuiltins().get(value.uniform()));
            assertTrue(helper, value + ": and no other", program.builtinUniforms().keySet().stream()
                    .filter(name -> name.startsWith(WorldValue.UNIFORM_PREFIX)).count() == 1);
        }
        helper.succeed();
    }

    /** Each stage is a source of its own, so each lists what it reads. */
    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
    public static void worldEnvironmentIsReadInEitherStage(GameTestHelper helper) {
        String uniform = WorldValue.SUN_DIRECTION.uniform();
        RenderTypeGraph graph = new RenderTypeGraph();
        NodeModel node = addNode(graph, WorldEnvironmentNode.class);
        NodeModel position = addBlock(graph, graph.getVertexStageModel(), VertexModelPositionBlock.class);
        wire(graph, position.getInputsById().get("position"), node.getOutputsById().get("out"));
        CompiledSurface vertexOnly = surface(graph);
        assertTrue(helper, "the vertex stage's", vertexOnly.vertexBuiltins().containsKey(uniform)
                && !vertexOnly.fragmentBuiltins().containsKey(uniform));
        emissionFrom(graph, node, "out");
        CompiledSurface both = surface(graph);
        assertTrue(helper, "both stages'", both.vertexBuiltins().containsKey(uniform)
                && both.fragmentBuiltins().containsKey(uniform));
        CompiledShaderGraph program = compile(graph);
        assertTrue(helper, "declared in both of the program's", program.vertexSource().contains("uniform vec3 " + uniform)
                && program.fragmentSource().contains("uniform vec3 " + uniform));
        helper.succeed();
    }

    // ---- what the pack is handed ----------------------------------------------------------------

    /** An opaque graph's alpha shows nothing, so a pack that discards below 0.1 must not get it; a blended one's is
     *  what it is drawn with. */
    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
    public static void onlyABlendedSurfaceHandsItsAlphaOn(GameTestHelper helper) {
        for (BlendMode blend : List.of(BlendMode.OPAQUE, BlendMode.TRANSLUCENT, BlendMode.ADDITIVE)) {
            RenderTypeGraph graph = lit(new RenderTypeGraph());
            var s = graph.getSettings();
            graph.setSettings(new RenderTypeGraph.Settings(s.vertexFormatElements(), s.vertexFormatMode(), blend,
                    s.depthTest(), s.depthWrite(), s.cull(), s.outputTarget(), s.affectsOutline(), s.sortOnUpload())
                    .withShadingModel(s.shadingModel()));
            String fsh = surface(graph).fragmentSource();
            assertTrue(helper, blend + ": " + fsh, fsh.contains(blend == BlendMode.OPAQUE
                    ? "kg_s.alpha = 1.0;" : "kg_s.alpha = kg_alpha;"));
        }
        helper.succeed();
    }

    /** The surface says whether it has an emission colour at all, so a host can skip the pass that draws it. */
    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
    public static void surfaceSaysWhetherItEmits(GameTestHelper helper) {
        RenderTypeGraph dark = lit(new RenderTypeGraph());
        assertFalse(helper, "no Emission block", surface(dark).emitsColor());
        RenderTypeGraph glowing = lit(new RenderTypeGraph());
        emissionFrom(glowing, vec3(glowing, 0.25f, 0.5f, 0.75f), "out");
        assertTrue(helper, "with one", surface(glowing).emitsColor());
        RenderTypeGraph unlit = new RenderTypeGraph();
        emissionFrom(unlit, vec3(unlit, 0.25f, 0.5f, 0.75f), "out");
        assertFalse(helper, "an unlit graph's is in its colour", surface(unlit).emitsColor());
        helper.succeed();
    }

    /** A host whose vertices are laid out its own way: it declares its data, reads the program's inputs in its own
     *  code, places the vertex in the program's space, and draws the emission itself. */
    @GameTest(template = "empty")
    @PrefixGameTestTemplate(false)
    public static void hostAddsItsOwnDataToASurface(GameTestHelper helper) {
        RenderTypeGraph graph = lit(new RenderTypeGraph());
        emissionFrom(graph, vec3(graph, 0.25f, 0.5f, 0.75f), "out");
        class Host extends ShaderGraphCompiler {
            Host(RenderTypeGraph graph) {
                super(graph);
            }

            @Override
            protected String hostPrelude(ShaderStage stage) {
                return stage == ShaderStage.VERTEX ? "uniform samplerBuffer host_Rows;\nvec3 host_normal;\n"
                        : "uniform float host_Cutoff;\n";
            }

            @Override
            protected Collection<String> hostSamplers() {
                return List.of("host_Rows");
            }

            @Override
            protected String vertexPrologue() {
                return "    host_normal = " + attributeRef(KGVertexElements.get("normal")) + ";\n";
            }

            @Override
            protected ShaderExpr surfacePosition() {
                return new ShaderExpr("host_place(kg_in_Position)", GlslType.VEC3);
            }

            @Override
            protected ShaderExpr surfaceVertexNormal() {
                return new ShaderExpr("host_normal", GlslType.VEC3);
            }

            @Override
            protected String fragmentEpilogue() {
                return "    if (kg_alpha < host_Cutoff) discard;\n";
            }

            @Override
            protected String surfaceAlpha() {
                return "max(kg_alpha, host_Cutoff)";
            }

            @Override
            protected boolean hostDrawsEmission() {
                return true;
            }
        }
        CompiledSurface surface = new Host(graph).compileSurface();
        String vsh = surface.vertexSource();
        String fsh = surface.fragmentSource();
        assertEq(helper, "its sampler is listed", List.of("host_Rows"), surface.hostSamplers());
        assertTrue(helper, "its declarations", vsh.contains("uniform samplerBuffer host_Rows;")
                && fsh.contains("uniform float host_Cutoff;"));
        assertEq(helper, "an input only its own code reads is one the program sets", "vec3",
                surface.vertexInputs().get("kg_in_Normal"));
        assertTrue(helper, "declared before the code that reads it",
                vsh.indexOf("vec3 kg_in_Normal;") < vsh.indexOf("host_normal = kg_in_Normal;"));
        assertTrue(helper, "it places the vertex", vsh.contains("kg_outPosition = host_place(kg_in_Position);")
                && vsh.contains("kg_outNormal = host_normal;"));
        assertTrue(helper, "it cuts before the surface is handed on",
                fsh.indexOf("host_Cutoff) discard;") < fsh.indexOf("kg_s.albedo = ")
                        && fsh.contains("kg_s.alpha = max(kg_alpha, host_Cutoff);"));
        assertTrue(helper, "the pack makes nothing glow", fsh.contains("kg_s.emission = 0.0;")
                && !fsh.contains("kg_s.emissionColor = vec3(0.0);"));
        assertFalse(helper, "another surface than without the host",
                surface.contentHash().equals(surface(graph).contentHash()));
        helper.succeed();
    }
}
