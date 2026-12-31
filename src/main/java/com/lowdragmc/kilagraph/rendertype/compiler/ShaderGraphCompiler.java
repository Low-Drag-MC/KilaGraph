package com.lowdragmc.kilagraph.rendertype.compiler;

import com.lowdragmc.kilagraph.rendertype.RenderTypeGraph;
import com.lowdragmc.kilagraph.rendertype.RenderTypeGraphTypes;
import com.lowdragmc.kilagraph.rendertype.format.KGVertexElement;
import com.lowdragmc.kilagraph.rendertype.format.KGVertexElements;
import com.lowdragmc.kilagraph.rendertype.format.VertexFormatPresets;
import com.lowdragmc.kilagraph.rendertype.nodes.fragment.FragmentAlphaBlock;
import com.lowdragmc.kilagraph.rendertype.nodes.fragment.FragmentAlphaDiscardBlock;
import com.lowdragmc.kilagraph.rendertype.nodes.fragment.FragmentNormalBlock;
import com.lowdragmc.kilagraph.rendertype.nodes.fragment.FragmentRefractionBlock;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.node.IConstantNode;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.node.IVariableNode;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.node.Node;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.type.TypeHandle;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.variable.IVariable;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.graph.CustomGraphModelImpl;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.AbstractNodeModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.BlockNodeModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.ContextNodeModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.ICustomNodeModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.NodeModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.PortModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.SubgraphNodeModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.variable.ModifierFlags;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.variable.VariableDeclarationModelBase;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.variable.VariableScope;
import com.mojang.logging.LogUtils;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

/**
 * Compiles a {@link RenderTypeGraph} into GLSL vertex/fragment sources plus the material uniform
 * layout. Demand-driven, mirroring {@code GraphExecutor}: starting from the fragment stage's
 * semantic blocks, the compiler pulls backward through the data graph, emitting hoisted temp
 * variables in dependency order.
 *
 * <p>Two stage scopes are maintained (vertex, fragment), each with its own body, temp counter and
 * memo cache. When fragment compilation reaches a vertex {@link IVaryingBlock}'s output, the
 * compiler treats it as a stage boundary: the varying is built once in the vertex scope and the
 * fragment scope receives a reference to the interpolated {@code in} variable.</p>
 */
public class ShaderGraphCompiler {

    private static final String GLSL_VERSION = "#version 330";

    /** Per-stage emission state. */
    private static final class StageScope {
        final String tempPrefix;
        final StringBuilder body = new StringBuilder();
        final Set<String> includes = new LinkedHashSet<>();
        /** 1.21.1: builtin / KG-managed values referenced in this stage, declared as individual
         *  {@code uniform <type> <name>;} in the prelude and bound per-draw by the runtime (no UBO). */
        final Map<String, GlslType> builtinUniforms = new LinkedHashMap<>();
        /** Global-scope helper function definitions for this stage, keyed by function name (first
         *  registration wins, so a same-named helper can't be redefined) and emitted in insertion order
         *  (a dependency registered first is declared first) before main(). */
        final Map<String, String> functions = new LinkedHashMap<>();
        final Map<PortModel, ShaderExpr> cache = new IdentityHashMap<>();
        final Set<AbstractNodeModel> visiting = Collections.newSetFromMap(new IdentityHashMap<>());
        int tempCounter;
        /** Whether this stage references the {@code KG_Gradient} struct (so its decl is emitted in the prelude). */
        boolean usesGradient;
        /** Whether this stage references the {@code KG_Curve} struct (so its decl is emitted in the prelude). */
        boolean usesCurve;
        /** Tangent basis per coordinate space, built at most once each per stage: deriving the object basis
         *  costs four screen-space derivatives and rotating it costs two mat3 multiplies per column, so every
         *  tangent-reading node in a stage shares one set of hoisted temps. */
        final Map<String, TangentBasis> tangentBases = new HashMap<>();

        StageScope(String tempPrefix) {
            this.tempPrefix = tempPrefix;
        }
    }

    private final RenderTypeGraph graph;
    private final StageScope vertex = new StageScope("v");
    private final StageScope fragment = new StageScope("f");
    private final MaterialUniformLayout layout = new MaterialUniformLayout();
    /** name -> type of varyings already built in the vertex shader. */
    private final Map<String, GlslType> varyings = new LinkedHashMap<>();
    /** Baked default values for EXPOSED variable uniforms: uniform field name -> std140 components. */
    private final Map<String, float[]> uniformDefaults = new LinkedHashMap<>();
    /** Baked default textures+params for Sampler2D samplers: sampler name -> {@link SamplerDefault}. */
    private final Map<String, SamplerDefault> samplerDefaults = new LinkedHashMap<>();
    /** EXPOSED variable display name -> its KG_Material field (name + type), for set-by-name uniform updates. */
    private final Map<String, MaterialUniformLayout.Field> variableUniformFields = new LinkedHashMap<>();
    /** Sampler2D variable display name -> its sampler uniform name, for set-by-name texture updates. */
    private final Map<String, String> variableSamplerNames = new LinkedHashMap<>();
    /** Variable declaration uid -> the sanitized, unique GLSL identifier chosen for it. */
    private final Map<UUID, String> variableNames = new HashMap<>();
    /** Texture node uid -> its allocated sampler uniform name. */
    private final Map<UUID, String> nodeSamplerNames = new HashMap<>();
    /** All GLSL identifiers already handed out to variables/constants, to keep them unique. */
    private final Set<String> usedVariableNames = new LinkedHashSet<>();
    /** Attribute names a node/block default referenced that aren't in the active vertex format (a safe
     *  constant was substituted) — surfaced as editor warnings so the user knows a default degraded. */
    private final Set<String> missingAttributes = new LinkedHashSet<>();
    /** Whether a tangent basis fell back to the normal-only approximation (no uv to anchor it, so it is
     *  useless for normal maps) — surfaced as an editor warning. See {@link #objectTangentBasis()}. */
    private boolean tangentBasisDegraded;

    /** Sampler name for an unconnected Sampler2D fallback — bound to the MC missing-texture. */
    public static final String MISSING_SAMPLER = "kg_MissingSampler";

    /**
     * What the compiler, the nodes and a pack's program with a graph in it name {@code kg_*} themselves: a variable
     * called {@code Time}, {@code alpha} or {@code surface} is not to be taken for one of them.
     */
    private static final Set<String> OWN_NAMES = Set.of(
            // built-in uniforms
            "kg_Time", "kg_ViewMat", "kg_IViewMat", "kg_IModelViewMat", "kg_IProjMat", "kg_CameraBlockPos",
            "kg_CameraBlockPosInt", "kg_CameraOffset", MISSING_SAMPLER,
            // what a stage computes or passes on
            "kg_baseColor", "kg_alpha", "kg_modelPos", "kg_objectNormal", "kg_objectTangent", "kg_vertexNormal",
            "kg_vertexPos", "kg_worldNormal", "kg_worldViewDir", "kg_vertexId", "kg_instanceId", "kg_lightmapColor",
            "kg_refraction",
            // a surface compile's, and the injector's
            "kg_Surface", "kg_s", "kg_surface", "kg_surfaceHost", "kg_vertex", "kg_vertexHost", "kg_outPosition",
            "kg_outNormal", "kg_hostPosition", "kg_hostNormal", "kg_readAlbedo", "kg_readNormals", "kg_readSpecular",
            "kg_gsAt", "kg_gsVertex", "kg_emitVertex",
            // functions
            "kg_gradientDefault", "kg_sampleGradient", "kg_curveDefault", "kg_sampleCurve", "kg_gradientDir",
            "kg_valueNoise", "kg_voronoi", "kg_voronoiRandom", "kg_dither", "kg_hsv2rgb", "kg_rgb2hsv",
            "kg_rgbToLms", "kg_lmsToRgb", "kg_parallaxOffset", "kg_parallaxOcclusion", "kg_sdRoundedPolygon",
            "kg_tangentFrameFromNormal", "kg_tangentFrameFromUv", "kg_camera_near", "kg_camera_far",
            "kg_eye_depth", "kg_eye_from_ndcz", "kg_linear01_depth");
    /** The names made up while compiling, beside {@link #OWN_NAMES}. */
    private static final Pattern OWN_PATTERN = Pattern.compile("kg_(?:(?:in|v|vv|World)_.*|(?:curve|grad)_\\d+)");
    /** Whether an OverlayTextureNode referenced {@code Sampler1} (so the pipeline must enable overlay). */
    private boolean usesOverlay;
    /** Whether a LightMapTextureNode referenced {@code Sampler2} (so the pipeline must enable lightmap). */
    private boolean usesLightmap;
    /** Whether a SceneColorNode referenced {@code KG_SceneColor} (the runtime must capture+bind scene colour). */
    private boolean usesSceneColor;
    /** Whether a SceneDepthNode referenced {@code KG_SceneDepth} (the runtime must capture+bind scene depth). */
    private boolean usesSceneDepth;

    private StageScope current;
    /** Preview mode: compile a single port onto a flat quad, substituting stage inputs with defaults. */
    private boolean preview;
    /** Editor whole-graph preview ({@code ShaderPreviewTool}): compiles the real graph, but screen-space
     *  defaults (see {@link #screenUv()}) map the whole capture onto the preview geometry rather than the
     *  panel's screen sub-rect, so the preview shows the entire scene. In-world rendering is unaffected. */
    private boolean editorPreview;
    private CompileTarget target = CompileTarget.PROGRAM;
    /** Vertex inputs a surface compile read through the default {@link #attributeRef}: attribute name -> GLSL type. */
    private final Map<String, String> surfaceVertexInputs = new LinkedHashMap<>();
    private boolean besideShaderPack;
    private boolean environmentAsked;
    /** Nodes reached that light or fog the colour themselves ({@link ShaderCompileContext#lightsItself()}). */
    private final Set<UUID> selfLightingNodes = new LinkedHashSet<>();
    /** GLSL name of the vertex stage's displaced model position ({@code kg_vertexPos}) when a driven
     *  Position block replaced the mesh position — {@link #modelPosition()} then returns it, so gl_Position,
     *  the fog distances, {@code kg_modelPos} and the view direction all follow. Null = identity (the block
     *  is absent/unconnected) and the emitted GLSL is byte-identical to before. */
    @Nullable private String displacedPosition;
    /** GLSL name of the displaced model normal ({@code kg_vertexNormal}); see {@link #modelNormal()}. */
    @Nullable private String displacedNormal;
    /** Stage-affinity violations found during traversal, keyed by node uid (first conflict per node). */
    private final Map<UUID, StageError> stageErrors = new LinkedHashMap<>();
    /**
     * Active subgraph-inlining bindings: one frame per nested {@link SubgraphNodeModel} we're inside,
     * mapping an inner READ-variable's declaration uid → the outer input expression bound to it.
     * The {@link IVariableNode} branch consults this so an inner READ variable resolves to its caller's
     * argument instead of the top-level const/uniform path.
     */
    private final Deque<Map<UUID, ShaderExpr>> bindingStack = new ArrayDeque<>();

    private static final Logger LOGGER = LogUtils.getLogger();

    /** Fixed render state for per-node previews: opaque, depth-tested, no cull (so the quad always shows). */
    public static final RenderTypeGraph.Settings PREVIEW_SETTINGS = new RenderTypeGraph.Settings(
            // Includes Normal so node previews carry a real surface normal (the preview meshes supply it),
            // letting Fresnel / normal nodes read real geometry like Unity — see meshNormal()'s preview branch.
            VertexFormatPresets.POSITION_COLOR_TEX_NORMAL,
            RenderTypeGraph.Settings.VertexFormatMode.QUADS,
            RenderTypeGraph.Settings.BlendMode.OPAQUE,
            RenderTypeGraph.Settings.DepthTest.LEQUAL,
            true, false,
            RenderTypeGraph.Settings.OutputTarget.MAIN,
            false, false);

    public ShaderGraphCompiler(RenderTypeGraph graph) {
        this.graph = graph;
    }

    // ---- public entry ------------------------------------------------------------------------

    /**
     * Mark this as an editor whole-graph preview compile (the {@link com.lowdragmc.kilagraph.rendertype.gui.ShaderPreviewTool}
     * cube/sphere). Screen-space defaults ({@link #screenUv()}, the unconnected UV of Scene Color/Depth) then map the
     * whole captured frame across the preview geometry's uv instead of the panel's screen sub-rect — otherwise the
     * preview would sample only the small on-screen rectangle it occupies. No effect on graphs that don't use a
     * screen-space default. Fluent: call before {@link #compile()}.
     */
    public ShaderGraphCompiler editorPreview() {
        this.editorPreview = true;
        return this;
    }

    /** Whether this is an editor whole-graph preview compile (see {@link #editorPreview()}). */
    protected boolean isEditorPreview() {
        return editorPreview;
    }

    /**
     * Compile {@link #compile() a program of its own} with what the graph has for shader packs: for a host that draws
     * part of the graph, its glow say, over what a pack's program drew of the rest. Fluent, before the compile.
     */
    public ShaderGraphCompiler besideShaderPack() {
        this.besideShaderPack = true;
        return this;
    }

    public enum CompileTarget {
        /** A whole program of KilaGraph's own (or its host's), lit and fogged by the vanilla rules. */
        PROGRAM,
        /** Functions a shader pack's program calls, the pack lighting and fogging what they return. */
        SURFACE
    }

    /**
     * Whether this compile builds a {@link CompiledSurface} for a shader pack's program rather than a program of
     * its own: what the graph reads comes from that program ({@link #attributeRef} defaults to {@code kg_in_*}
     * globals the program sets), its varyings are {@code kg_v_*}, and nothing lights or fogs, the pack does.
     */
    protected boolean isSurfaceTarget() {
        return target == CompileTarget.SURFACE;
    }

    boolean askShaderPackEnvironment() {
        environmentAsked = true;
        return besideShaderPack || isSurfaceTarget();
    }

    /**
     * Whether a node the last compile reached compiles differently in a shader pack's program and out of one: the
     * graph's other build may then read variables and textures this one does not.
     */
    public boolean dependsOnEnvironment() {
        return environmentAsked;
    }

    protected boolean isLit() {
        return graph.getSettings().isLit();
    }

    void noteSelfLighting(UUID node) {
        selfLightingNodes.add(node);
    }

    /**
     * The nodes the last compile reached that light or fog the colour themselves: in a {@linkplain #isLit() lit}
     * graph the colour gets lit twice, which the editor warns about. Empty for an unlit graph.
     */
    public Set<UUID> selfLightingNodes() {
        return isLit() ? Collections.unmodifiableSet(selfLightingNodes) : Set.of();
    }

    public CompiledShaderGraph compile() {
        ContextNodeModel vertexStage = asContext(graph.getVertexStageModel(), "vertex");
        ContextNodeModel fragmentStage = asContext(graph.getFragmentStageModel(), "fragment");
        compileVertexOutputs(vertexStage);

        // 1) Fragment stage: pull from each fragment semantic block. This lazily builds the
        //    varyings it depends on in the vertex scope.
        current = fragment;
        FragmentOutputs out = compileFragmentOutputs(fragmentStage, ShaderGraphCompiler::isSurfaceBlock);
        ShaderExpr litColor = isLit() ? vanillaLighting(out) : null;
        String emission = out.emission == null ? "" : addEmission(isLit() ? fadedByFog(out.emission) : out.emission);
        String epilogue = fragmentEpilogue();

        // 2) Vertex position (gl_Position).
        placeVertex(vertexStage);

        return program(assembleVertex(), assembleFragment(out, litColor, emission, epilogue));
    }

    /**
     * The Refraction block as a program of its own, null for a graph without one. Drawn over the same mesh it writes
     * {@code vec4(push, depthBias, eyeDepth + depthBias)}: the {@linkplain #refractionPush push} in screen heights, the
     * bias in blocks, and the surface's distance from the camera. A host adds up the pushes that overlap, keeps the
     * nearest depth and reads the finished picture that far away.
     *
     * <p>The vertex is placed by the very statements {@link #compile()} places it with, so that both programs give a
     * pixel the same depth; the varyings are those the offset reads. The other blocks compile only where the offset
     * needs them: Normal in a mode that bends by it, Alpha and Alpha Discard in a graph that cuts holes. Alpha alone
     * changes nothing, a clear surface still bends.</p>
     *
     * <p>Scene Depth may be read. Scene Color is a {@linkplain CompiledShaderGraph#stageErrors() stage error} on the
     * block: the program is drawn before the finished picture exists.</p>
     */
    @Nullable
    public CompiledShaderGraph compileRefraction() {
        ContextNodeModel vertexStage = asContext(graph.getVertexStageModel(), "vertex");
        ContextNodeModel fragmentStage = asContext(graph.getFragmentStageModel(), "fragment");
        FragmentRefractionBlock refraction = FragmentRefractionBlock.of(fragmentStage);
        if (refraction == null) return null;
        boolean cutsHoles = fragmentStage.getBlocks().stream()
                .anyMatch(b -> nodeOf(b) instanceof FragmentAlphaDiscardBlock);
        compileVertexOutputs(vertexStage);

        current = fragment;
        FragmentOutputs out = compileFragmentOutputs(fragmentStage, node -> node == refraction
                || node instanceof FragmentNormalBlock && refraction.readsNormal()
                || (node instanceof FragmentAlphaBlock || node instanceof FragmentAlphaDiscardBlock) && cutsHoles);
        ShaderExpr push = refractionPush(out);
        ShaderExpr eyeDepth = fragmentEyeDepth();
        if (usesSceneColor) {
            UUID uid = refraction.getNodeModel().getUid();
            stageErrors.put(uid, new StageError(uid, refraction.getDisplayName().getString(), ShaderStage.FRAGMENT,
                    StageAffinity.ANY, Component.translatable("rendertypegraph.error.refraction_scene_color")));
        }

        placeVertex(vertexStage);

        return program(assembleVertex(), assembleRefraction(out, push, eyeDepth));
    }

    /**
     * The graph as functions a shader pack's program calls, rather than a program of its own: {@code
     * void kg_vertex()} at the top of the program's vertex {@code main()}, after it set the {@code kg_in_*} inputs
     * from its own attributes, and {@code kg_Surface kg_surface()} at the top of its fragment {@code main()}. The
     * pack lights and fogs what they return; see {@link CompiledSurface}.
     *
     * <p>The clip-space Position block has nothing to drive here (the pack's program places the vertex): a graph with
     * one lists it in {@link CompiledSurface#unsupportedBlocks()}, and a host draws such a graph its own way.</p>
     */
    public CompiledSurface compileSurface() {
        target = CompileTarget.SURFACE;
        ContextNodeModel vertexStage = asContext(graph.getVertexStageModel(), "vertex");
        ContextNodeModel fragmentStage = asContext(graph.getFragmentStageModel(), "fragment");
        List<UUID> unsupported = new ArrayList<>();
        for (BlockNodeModel block : vertexStage.getBlocks()) {
            if (nodeOf(block) instanceof IVertexPositionBlock) {
                unsupported.add(block.getUid());
            }
        }
        compileVertexOutputs(vertexStage);

        current = fragment;
        FragmentOutputs out = compileFragmentOutputs(fragmentStage, ShaderGraphCompiler::isSurfaceBlock);
        String surface = surfaceFill(out, fragmentEpilogue());

        current = vertex;
        line(CompiledSurface.OUT_POSITION + " = " + convert(surfacePosition(), GlslType.VEC3).code() + ";");
        line(CompiledSurface.OUT_NORMAL + " = " + convert(surfaceVertexNormal(), GlslType.VEC3).code() + ";");

        String vertexSource = assembleSurfaceVertex();
        String fragmentSource = assembleSurfaceFragment(surface);
        return new CompiledSurface(
                vertexSource, fragmentSource, List.copyOf(hostSamplers()),
                List.copyOf(vertex.includes), List.copyOf(fragment.includes),
                ordered(vertex.builtinUniforms), ordered(fragment.builtinUniforms),
                ordered(surfaceVertexInputs), surfaceVaryings(),
                layout, new LinkedHashMap<>(uniformDefaults), new LinkedHashMap<>(samplerDefaults),
                new LinkedHashMap<>(variableUniformFields), new LinkedHashMap<>(variableSamplerNames),
                graph.getSettings(), new ArrayList<>(stageErrors.values()), List.copyOf(unsupported),
                usesOverlay, usesLightmap, usesSceneColor, usesSceneDepth, displacedPosition != null,
                displacedNormal != null, isLit() && out.emission != null, isLit() && out.emissiveness != null,
                isLit() && out.emissionAsIs);
    }

    /**
     * Step 0 of every compile: the vertex model outputs (the Unity-like Position / Normal blocks), into the vertex
     * scope.
     */
    private void compileVertexOutputs(ContextNodeModel vertexStage) {
        // 0) Vertex model outputs (the Unity-like Position/Normal blocks) — MUST run before the fragment
        //    pass: it sets displacedPosition/displacedNormal, and the fragment pass lazily emits varying
        //    assignments (kg_modelPos, kg_worldViewDir, fog distances, kg_objectNormal/kg_worldNormal)
        //    whose vsh defaults go through modelPosition()/modelNormal() and must see the displaced refs.
        //    The refs are set only AFTER both blocks emitted, so the blocks' own inputs read the ORIGINAL
        //    mesh values. Skipped entirely when the advanced glPosition block is present (its clip-space
        //    output owns the vertex stage; model-space blocks would be ambiguous under it).
        current = vertex;
        boolean legacyVertexBlock = vertexStage.getBlocks().stream()
                .anyMatch(b -> nodeOf(b) instanceof IVertexPositionBlock);
        if (!legacyVertexBlock) {
            VertexOutputs vout = new VertexOutputs();
            for (BlockNodeModel block : vertexStage.getBlocks()) {
                Node node = nodeOf(block);
                if (node instanceof IVertexOutputBlock vb) {
                    vb.emitVertex(new ShaderCompileContext(this, block), vout);
                }
            }
            if (vout.position != null) {
                line("vec3 kg_vertexPos = " + convert(vout.position, GlslType.VEC3).code() + ";");
                displacedPosition = "kg_vertexPos";
            }
            if (vout.normal != null) {
                line("vec3 kg_vertexNormal = " + convert(vout.normal, GlslType.VEC3).code() + ";");
                displacedNormal = "kg_vertexNormal";
            }
        } else if (vertexStage.getBlocks().stream().anyMatch(b -> nodeOf(b) instanceof IVertexOutputBlock)) {
            LOGGER.warn("[KilaGraph] graph has both the advanced glPosition block and the "
                    + "model-space Position/Normal blocks — glPosition wins; Position/Normal are ignored.");
        }
    }

    /** Step 1 of every compile: the outputs of the fragment blocks {@code wanted}, into the current (fragment) scope. */
    private FragmentOutputs compileFragmentOutputs(ContextNodeModel fragmentStage, Predicate<Node> wanted) {
        FragmentOutputs out = new FragmentOutputs();
        for (BlockNodeModel block : fragmentStage.getBlocks()) {
            Node node = nodeOf(block);
            if (node instanceof IFragmentOutputBlock fb && wanted.test(node)) {
                var ctx = new ShaderCompileContext(this, block);
                fb.emitFragment(ctx, out);
            }
        }
        return out;
    }

    /**
     * Whether the surface's own programs compile a block. Not the Refraction block: an offset reading the scene's
     * depth would otherwise make the surface a scene reader, which no pack's program can draw.
     */
    private static boolean isSurfaceBlock(Node node) {
        return !(node instanceof FragmentRefractionBlock);
    }

    /** Step 2 of a program: {@code gl_Position}, into the vertex scope. */
    private void placeVertex(ContextNodeModel vertexStage) {
        current = vertex;
        ShaderExpr position = null;
        for (BlockNodeModel block : vertexStage.getBlocks()) {
            Node node = nodeOf(block);
            if (node instanceof IVertexPositionBlock pb) {
                var ctx = new ShaderCompileContext(this, block);
                position = convert(pb.compilePosition(ctx), GlslType.VEC4);
                break;
            }
        }
        if (position == null) {
            position = defaultClipPosition();
        }
        line("gl_Position = " + position.code() + ";");
    }

    private CompiledShaderGraph program(String vsh, String fsh) {
        return new CompiledShaderGraph(vsh, fsh, layout, allBuiltinUniforms(),
                new ArrayList<>(stageErrors.values()), graph.getSettings(),
                new LinkedHashMap<>(uniformDefaults), new LinkedHashMap<>(samplerDefaults),
                new LinkedHashMap<>(variableUniformFields), new LinkedHashMap<>(variableSamplerNames),
                usesOverlay, usesLightmap, usesSceneColor, usesSceneDepth, new ArrayList<>(missingAttributes),
                tangentBasisDegraded);
    }

    /**
     * How far from its own place a pixel of the surface reads the finished picture, in screen heights (vec2; +x right,
     * +y up).
     *
     * <p>{@code ProjMat[1][1]} is the cotangent of half the vertical field of view, so zooming in enlarges the push
     * with the picture. {@code 0.70020754} is the tangent of 35 degrees: a 2D offset of 1 is one screen height at the
     * default field of view of 70. {@code 0.25} is a choice of looks, how strongly a normal bends.</p>
     */
    private ShaderExpr refractionPush(FragmentOutputs out) {
        String zoom = useBuiltinUniform("ProjMat", GlslType.MAT4) + "[1][1]";
        if (out.refractionMode.equals(FragmentOutputs.REFRACTION_OFFSET_2D)) {
            String offset = convert(out.refraction, GlslType.VEC2).code();
            return hoist(GlslType.VEC2, "(" + offset + " * (" + zoom + " * 0.70020754))");
        }
        String strength = "(" + convert(out.refraction, GlslType.FLOAT).code() + " - 1.0)";
        String bend = worldToView(worldSurfaceNormal(out)).code() + ".xy";
        if (out.refractionMode.equals(FragmentOutputs.REFRACTION_PIXEL_NORMAL)) {
            bend = "(" + worldToView(worldSpaceNormal()).code() + ".xy - " + bend + ")";
        }
        return hoist(GlslType.VEC2, "(" + bend + " * (0.25 * " + zoom + " * " + strength + "))");
    }

    private ShaderExpr worldToView(ShaderExpr direction) {
        return hoist(GlslType.VEC3, "(transpose(mat3(" + transformField("IViewMat", GlslType.MAT4).code() + ")) * "
                + direction.code() + ")");
    }

    /**
     * A lit graph's colour without a shader pack (rgb, fogged): its base colour lit as vanilla lights an entity — the
     * level's light at the vertex (the lightmap), times the two directional lights ({@code minecraft_mix_light}
     * written out: each light's facing, times 0.6, plus 0.4 ambient, at most 1) on the surface's world normal — then
     * vanilla's fog. Emission is added after, {@linkplain #fadedByFog faded} by the same fog.
     *
     * <p>Vertex colour is not in it: a lit graph reads vertex colour as data (the Vertex Color node's Auto mode gives
     * it raw) and multiplies it in where it wants it, and a shader pack does not multiply it in either.</p>
     *
     * <p>Each step its own temp, in the order and form the same chain built from nodes takes (Dot, Saturate, Add,
     * Multiply, Apply Fog), so a graph that wrote this lighting out by hand looks the same as lit.</p>
     */
    private ShaderExpr vanillaLighting(FragmentOutputs out) {
        ShaderExpr base = out.baseColor != null ? convert(out.baseColor, GlslType.VEC3)
                : new ShaderExpr("vec3(1.0)", GlslType.VEC3);
        ShaderExpr normal = hoist(GlslType.VEC3, worldSurfaceNormal(out).code());
        String light0 = useBuiltinUniform("Light0_Direction", GlslType.VEC3);
        String light1 = useBuiltinUniform("Light1_Direction", GlslType.VEC3);
        ShaderExpr facing0 = hoist(GlslType.FLOAT, "dot(" + light0 + ", " + normal.code() + ")");
        ShaderExpr facing1 = hoist(GlslType.FLOAT, "dot(" + light1 + ", " + normal.code() + ")");
        ShaderExpr lit0 = hoist(GlslType.FLOAT, "clamp(" + facing0.code() + ", 0.0, 1.0)");
        ShaderExpr lit1 = hoist(GlslType.FLOAT, "clamp(" + facing1.code() + ", 0.0, 1.0)");
        ShaderExpr both = hoist(GlslType.FLOAT, "(" + lit0.code() + " + " + lit1.code() + ")");
        ShaderExpr power = hoist(GlslType.FLOAT, "(" + both.code() + " * 0.6)");
        ShaderExpr ambient = hoist(GlslType.FLOAT, "(" + power.code() + " + 0.4)");
        ShaderExpr directional = hoist(GlslType.FLOAT, "clamp(" + ambient.code() + ", 0.0, 1.0)");
        ShaderExpr level = hoist(GlslType.VEC4, lightmapColor().code());
        ShaderExpr light = hoist(GlslType.VEC4, "(" + level.code() + " * " + directional.code() + ")");
        ShaderExpr lit = hoist(GlslType.VEC3, "(" + base.code() + " * (" + light.code() + ").xyz)");
        addInclude("minecraft:fog.glsl");
        ShaderExpr fogged = hoist(GlslType.VEC4, "linear_fog(vec4(" + lit.code() + ", 1.0), "
                + sphericalVertexDistance().code() + ", "
                + fogField("FogStart", GlslType.FLOAT).code() + ", "
                + fogField("FogEnd", GlslType.FLOAT).code() + ", "
                + fogField("FogColor", GlslType.VEC4).code() + ")");
        return new ShaderExpr("(" + fogged.code() + ").xyz", GlslType.VEC3);
    }

    /**
     * A lit graph's emission as it goes onto the fogged colour, which has the fog's own colour in it already: what is
     * left of it at that distance, as vanilla's glowing eyes do it. Added whole, a glowing surface far away would be
     * brighter than the fog that hides it.
     */
    private ShaderExpr fadedByFog(ShaderExpr emission) {
        addInclude("minecraft:fog.glsl");
        return hoist(GlslType.VEC3, "(" + convert(emission, GlslType.VEC3).code() + " * linear_fog_fade("
                + sphericalVertexDistance().code() + ", "
                + fogField("FogStart", GlslType.FLOAT).code() + ", "
                + fogField("FogEnd", GlslType.FLOAT).code() + "))");
    }

    /**
     * The level's light at the vertex, interpolated: {@code minecraft_sample_lightmap(Sampler2, UV2)} through the
     * {@code kg_lightmapColor} varying, as vanilla {@code block.vsh} samples it but without the vertex colour. White
     * without UV2.
     */
    private ShaderExpr lightmapColor() {
        return varyingInput("kg_lightmapColor", GlslType.VEC4,
                () -> {
                    if (!hasAttribute(KGVertexElements.UV2)) {
                        markMissingAttribute(KGVertexElements.UV2.attribName());
                        return new ShaderExpr("vec4(1.0)", GlslType.VEC4);
                    }
                    addInclude("minecraft:light.glsl");
                    layout.addSampler("Sampler2");
                    usesLightmap = true;
                    return new ShaderExpr("minecraft_sample_lightmap(Sampler2, "
                            + attributeRef(KGVertexElements.UV2) + ")", GlslType.VEC4);
                },
                new ShaderExpr("vec4(1.0)", GlslType.VEC4));
    }

    /** The Normal block's normal in world space, or the mesh's own without one; unit length. */
    private ShaderExpr worldSurfaceNormal(FragmentOutputs out) {
        if (out.normal == null) {
            return worldSpaceNormal();
        }
        ShaderExpr n = convert(out.normal, GlslType.VEC3);
        return normalized(switch (out.normalSpace) {
            case FragmentOutputs.NORMAL_TANGENT -> tangentToSpace("world", n);
            case FragmentOutputs.NORMAL_OBJECT -> objectNormalToWorld(n);
            default -> n;
        });
    }

    /** {@link #worldSurfaceNormal} in tangent space, as a shader pack is handed it. */
    private ShaderExpr tangentSurfaceNormal(FragmentOutputs out) {
        if (out.normal == null) {
            return new ShaderExpr("vec3(0.0, 0.0, 1.0)", GlslType.VEC3);
        }
        ShaderExpr n = convert(out.normal, GlslType.VEC3);
        return normalized(switch (out.normalSpace) {
            case FragmentOutputs.NORMAL_TANGENT -> n;
            case FragmentOutputs.NORMAL_OBJECT -> spaceToTangent("world", normalized(objectNormalToWorld(n)));
            default -> spaceToTangent("world", n);
        });
    }

    /** By the inverse transpose, through the host's object seams: a host's objects can be scaled unevenly. */
    private ShaderExpr objectNormalToWorld(ShaderExpr n) {
        return new ShaderExpr("(mat3(" + transformField("IViewMat", GlslType.MAT4).code() + ") * transpose(mat3("
                + viewToObjectMatrix().code() + ")) * " + n.code() + ")", GlslType.VEC3);
    }

    private static ShaderExpr normalized(ShaderExpr v) {
        return new ShaderExpr("normalize(" + v.code() + ")", GlslType.VEC3);
    }

    /**
     * The statements filling a surface compile's {@code kg_Surface kg_s} from the graph's outputs, in the fragment
     * scope. An unlit graph's colour is final: its emission goes into the albedo, and it hands no glow on. The
     * host's {@code epilogue} runs where it does in a program, before the colour is handed on.
     */
    private String surfaceFill(FragmentOutputs out, String epilogue) {
        boolean lit = isLit();
        ShaderExpr normal = lit ? tangentSurfaceNormal(out) : null;
        StringBuilder sb = new StringBuilder();
        String baseColor = out.baseColor != null ? out.baseColor.code() : "vec3(1.0)";
        sb.append("    vec3 kg_baseColor = ").append(baseColor).append(";\n");
        appendAlpha(sb, out);
        if (!lit && out.emission != null) {
            sb.append("    kg_baseColor += ").append(out.emission.code()).append(";\n");
        }
        appendAlphaDiscard(sb, out);
        sb.append(epilogue);
        sb.append("    kg_Surface kg_s;\n");
        sb.append("    kg_s.albedo = kg_baseColor;\n");
        sb.append("    kg_s.alpha = ").append(surfaceAlpha()).append(";\n");
        sb.append("    kg_s.normal = ").append(normal != null ? normal.code() : "vec3(0.0, 0.0, 1.0)").append(";\n");
        sb.append("    kg_s.smoothness = ").append(lit ? orDefault(out.smoothness, "0.0") : "0.0").append(";\n");
        sb.append("    kg_s.metallic = ").append(lit ? orDefault(out.metallic, "0.0") : "0.0").append(";\n");
        sb.append("    kg_s.ao = ").append(lit ? orDefault(out.ao, "1.0") : "1.0").append(";\n");
        sb.append("    kg_s.height = ").append(lit ? orDefault(out.height, "1.0") : "1.0").append(";\n");
        sb.append("    kg_s.porosity = ").append(lit ? orDefault(out.porosity, "0.0") : "0.0").append(";\n");
        sb.append("    kg_s.sss = ").append(lit ? orDefault(out.sss, "0.0") : "0.0").append(";\n");
        String emissionColor = lit && out.emission != null ? out.emission.code() : "vec3(0.0)";
        sb.append("    kg_s.emissionColor = ").append(emissionColor).append(";\n");
        String emission = !lit ? "0.0"
                : out.emissiveness != null ? out.emissiveness.code()
                : hostDrawsEmission() ? "0.0"
                : "max(kg_s.emissionColor.r, max(kg_s.emissionColor.g, kg_s.emissionColor.b))";
        sb.append("    kg_s.emission = ").append(emission).append(";\n");
        return sb.toString();
    }

    private static String orDefault(@Nullable ShaderExpr value, String fallback) {
        return value != null ? value.code() : fallback;
    }

    /**
     * The alpha a surface compile hands the pack, given the graph's final {@code kg_alpha}: 1 for an opaque graph, whose
     * alpha shows nothing. A pack's shadow, hand and block programs discard below 0.1 whatever is drawn with them, so
     * an opaque surface with a low alpha would lose its shadow, or vanish in the hand. A host whose materials choose the
     * blend overrides this.
     */
    protected String surfaceAlpha() {
        return graph.getSettings().blend() == RenderTypeGraph.Settings.BlendMode.OPAQUE ? "1.0" : "kg_alpha";
    }

    /**
     * Whether the host draws a lit surface's {@code emissionColor} itself, over what the pack lit (a program built for
     * {@code PackSurfaceOutput.EMISSION}). The strength the surface hands the pack is then the Emissiveness block's
     * alone: a pack can only make the surface glow in its own albedo's colour, which over the host's would be a second
     * glow. Default: no, so without that block the emission colour's brightest channel is the strength.
     */
    protected boolean hostDrawsEmission() {
        return false;
    }

    /**
     * Where a surface compile tells the pack's program the vertex is ({@link CompiledSurface#OUT_POSITION}), in the
     * space of that program's own position attribute. Default: {@link #modelPosition()}. A host whose attribute is in
     * another space than its {@link #modelPosition()} overrides this.
     */
    protected ShaderExpr surfacePosition() {
        return modelPosition();
    }

    /**
     * The normal a surface compile hands the pack's program ({@link CompiledSurface#OUT_NORMAL}), in the space of that
     * program's own normal attribute: see {@link #surfacePosition()}. Default: {@link #modelNormal()}.
     */
    protected ShaderExpr surfaceVertexNormal() {
        return modelNormal();
    }

    /**
     * The statement adding the Emission block's colour to {@code kg_baseColor}, the lit or plain colour of the graph's
     * own program; a surface compile hands it on apart. A host that also draws the glow alone writes it to do either,
     * by a uniform. Called where {@link #fragmentEpilogue()} is, for a graph with that block.
     */
    protected String addEmission(ShaderExpr emission) {
        return "    kg_baseColor += " + emission.code() + ";\n";
    }

    /**
     * Statements a host adds at the end of the fragment stage, before the colour is written (or the surface
     * returned), where {@code kg_baseColor} and {@code kg_alpha} hold the graph's colour: a discard below a cutoff
     * of the host's own, say. Called in the fragment scope after every block compiled, so uniforms it reads can be
     * declared with {@link #useBuiltinUniform}. Default: none.
     *
     * <p>Not part of {@link #compileRefraction()}: a cutoff that suits the surface's colour would keep nearly clear
     * glass from refracting.</p>
     */
    protected String fragmentEpilogue() {
        return "";
    }

    /**
     * Declarations a host adds to a stage that the graph's own cannot express (an include laying out the host's
     * per-draw data, buffer samplers, arrays, {@code #define}s), emitted after the graph's uniforms and varyings and
     * before its helper functions, in both the program and the surface compile. Default: none.
     *
     * <p>A surface's go into the pack's program with the graph's code, so they are named to collide with nothing of a
     * pack's (a prefix of the host's own), and its samplers are listed in {@link #hostSamplers()}.</p>
     */
    protected String hostPrelude(ShaderStage stage) {
        return "";
    }

    /**
     * The samplers {@link #hostPrelude} declares in a surface compile, of any type: each gets a texture unit in the
     * pack's program, which the host binds itself. Asked once both stages compiled. Default: none.
     */
    protected Collection<String> hostSamplers() {
        return List.of();
    }

    /**
     * Whether the fragment faces the camera (bool): {@code gl_FrontFacing}. A host that draws a back face as front
     * (to light it as the side seen) overrides this with what it knows.
     */
    protected ShaderExpr frontFacing() {
        return new ShaderExpr("gl_FrontFacing", GlslType.BOOL);
    }

    /**
     * Compile a single output port into a preview shader: a flat quad whose fragment colour is the
     * port's value (converted to vec4). Stage inputs that don't exist on a quad — vertex varyings,
     * mesh uv — are substituted with preview defaults; samplers and Minecraft UBOs work normally
     * because the preview is drawn through a real {@code RenderType} (so {@code bindDefaultUniforms}
     * applies). Used by per-node previews in the editor.
     */
    public CompiledShaderGraph compilePreview(PortModel outputPort) {
        preview = true;
        current = fragment;
        // The preview vsh provides Position + UV0 and passes uv through as vUv.
        // assemblePreviewVertex hardcodes `uniform mat4 ModelViewMat/ProjMat` and does `ProjMat*ModelViewMat*pos`;
        // register them here so KGShaderManifest declares them and ShaderInstance.setDefaultUniforms binds them —
        // otherwise they default to ZERO matrices and gl_Position collapses (the whole preview quad disappears).
        vertex.builtinUniforms.putIfAbsent("ModelViewMat", GlslType.MAT4);
        vertex.builtinUniforms.putIfAbsent("ProjMat", GlslType.MAT4);
        ShaderExpr value = previewValueOf(outputPort);
        if (value == null) value = new ShaderExpr("vec4(0.0)", GlslType.VEC4);
        // The preview quad is composited over the editor GUI by its alpha, so a value's alpha would control
        // visibility — a scalar broadcast (vec4(f)) makes alpha == the value, so a 0 vanishes instead of
        // showing black. Force opaque: take the value's rgb (scalars broadcast to grey) and append alpha 1,
        // matching Unity (a 0 previews as black). See NodeShaderPreview / ShaderPreviewTool.
        // A real vec4 (a texture sample / colour with alpha) is premultiplied (rgb * a) first: particle
        // textures carry their shape in alpha over a flat rgb (often pure white), so an opaque rgb-only
        // preview would show a featureless square — premultiplying shows the shape over black instead.
        ShaderExpr color;
        if (value.type() == GlslType.VEC4) {
            ShaderExpr v = hoist(GlslType.VEC4, value.code());
            color = new ShaderExpr("vec4(" + v.code() + ".rgb * " + v.code() + ".a, 1.0)", GlslType.VEC4);
        } else {
            color = new ShaderExpr("vec4(" + convert(value, GlslType.VEC3).code() + ", 1.0)", GlslType.VEC4);
        }

        String vsh = assemblePreviewVertex();
        String fsh = assemblePreviewFragment(color);
        return new CompiledShaderGraph(vsh, fsh, layout, allBuiltinUniforms(),
                new ArrayList<>(stageErrors.values()), PREVIEW_SETTINGS,
                new LinkedHashMap<>(uniformDefaults), new LinkedHashMap<>(samplerDefaults),
                new LinkedHashMap<>(variableUniformFields), new LinkedHashMap<>(variableSamplerNames),
                usesOverlay, usesLightmap, usesSceneColor, usesSceneDepth, new ArrayList<>(missingAttributes),
                tangentBasisDegraded);
    }

    /**
     * Resolve a port's value for preview. A varying-block output (e.g. TexCoord) has no ShaderNode to
     * evaluate; instead its preview value is its connected input compiled in the fragment scope, or —
     * when unconnected — the preview default for that varying (texcoord → quad uv).
     */
    @Nullable
    private ShaderExpr previewValueOf(PortModel outputPort) {
        Node owner = nodeOf(outputPort);
        if (owner instanceof IVaryingBlock vb
                && outputPort.getNodeModel() instanceof NodeModel nm) {
            // varying blocks expose a single input feeding the varying (same id family as the output)
            var inputs = nm.getInputsByDisplayOrder();
            if (!inputs.isEmpty() && inputs.getFirst().isConnected()) {
                return pullInput(inputs.getFirst(), vb.varyingType());
            }
            return previewVaryingDefault(vb.varyingName(), vb.varyingType());
        }
        return evaluateOutput(outputPort);
    }

    /** Default value for a vertex varying when previewing without a vertex stage. */
    private ShaderExpr previewVaryingDefault(String varyingName, GlslType type) {
        if ("uv0".equals(varyingName)) return new ShaderExpr("vUv", GlslType.VEC2);
        if ("vertexColor".equals(varyingName)) return new ShaderExpr("vec4(1.0)", GlslType.VEC4);
        return zero(type);
    }

    private static ShaderExpr zero(GlslType type) {
        return switch (type) {
            case FLOAT, INT, BOOL -> new ShaderExpr("0.0", type);
            case VEC2 -> new ShaderExpr("vec2(0.0)", GlslType.VEC2);
            case VEC3 -> new ShaderExpr("vec3(0.0)", GlslType.VEC3);
            case VEC4 -> new ShaderExpr("vec4(0.0)", GlslType.VEC4);
            case MAT4 -> new ShaderExpr("mat4(1.0)", GlslType.MAT4);
            case SAMPLER2D -> new ShaderExpr(MISSING_SAMPLER, GlslType.SAMPLER2D);
            // Defensive: GRADIENT/CURVE are opaque and never flow as varyings, so these are unreachable in practice.
            case GRADIENT -> new ShaderExpr("kg_gradientDefault()", GlslType.GRADIENT);
            case CURVE -> new ShaderExpr("kg_curveDefault()", GlslType.CURVE);
            case IVEC3 -> new ShaderExpr("ivec3(0)", GlslType.IVEC3);
        };
    }

    /** The interpolated primary mesh uv (UV0). See {@link #meshUv(RenderTypeGraphTypes.UvChannel)}. */
    protected ShaderExpr meshUv() {
        return meshUv(RenderTypeGraphTypes.UvChannel.UV0);
    }

    /**
     * The interpolated mesh uv for a given channel, routed through the {@code uv0}/{@code uv1}/{@code uv2}
     * varying (vsh default = that channel's vertex attribute). UV0 is a {@code vec2} attribute; UV1/UV2 are
     * Minecraft's overlay/lightmap {@code ivec2} coords, cast to {@code vec2}. If the chosen channel's
     * element isn't in the active format it falls back to UV0, then to {@code vec2(0.0)} (the "missing uv"
     * case). Preview (no vertex stage): UV0 is the quad's gradient uv ({@code vUv}); UV1/UV2 don't exist on
     * the preview mesh and are constant per draw, so they preview as a flat {@code vec2(0.0)} (a solid colour,
     * not a misleading gradient). Shared first-writer-wins with the matching varying block / fragment input.
     */
    protected ShaderExpr meshUv(RenderTypeGraphTypes.UvChannel channel) {
        ShaderExpr quadUv = new ShaderExpr("vUv", GlslType.VEC2);
        ShaderExpr flatUv = new ShaderExpr("vec2(0.0)", GlslType.VEC2);
        return switch (channel) {
            case UV0 -> varyingInput("uv0", GlslType.VEC2, () -> uvAttr(KGVertexElements.UV0, false), quadUv);
            case UV1 -> varyingInput("uv1", GlslType.VEC2, () -> uvAttr(KGVertexElements.UV1, true), flatUv);
            case UV2 -> varyingInput("uv2", GlslType.VEC2, () -> uvAttr(KGVertexElements.UV2, true), flatUv);
        };
    }

    /**
     * The interpolated <b>lit</b> vertex colour, routed through the {@code vertexColor} varying — the vsh
     * default applies vanilla per-vertex diffuse lighting ({@code minecraft_mix_light} of the {@code Normal}
     * + {@code Color} attributes), so an entity is lit out of the box with no lighting block placed. (Mix
     * light is vertex-only, hence a varying.) Missing Normal/Color degrade to up / white. Preview: white.
     */
    protected ShaderExpr litVertexColor() {
        return varyingInput("vertexColor", GlslType.VEC4,
                () -> {
                    addInclude("minecraft:light.glsl");
                    useBuiltinUniform("Light0_Direction", GlslType.VEC3);
                    useBuiltinUniform("Light1_Direction", GlslType.VEC3);
                    // modelNormal(): a driven Normal block re-lights the default shading too.
                    ShaderExpr normal = modelNormal();
                    ShaderExpr color = attribute(KGVertexElements.COLOR, GlslType.VEC4,
                            new ShaderExpr("vec4(1.0)", GlslType.VEC4));
                    return new ShaderExpr("minecraft_mix_light(Light0_Direction, Light1_Direction, "
                            + normal.code() + ", " + color.code() + ")", GlslType.VEC4);
                },
                new ShaderExpr("vec4(1.0)", GlslType.VEC4));
    }

    /** The interpolated <b>raw</b> (unlit) vertex colour — the {@code Color} attribute through the
     *  {@code rawColor} varying. Missing Color degrades to white. Preview: white. */
    protected ShaderExpr meshColor() {
        return varyingInput("rawColor", GlslType.VEC4,
                () -> attribute(KGVertexElements.COLOR, GlslType.VEC4, new ShaderExpr("vec4(1.0)", GlslType.VEC4)),
                new ShaderExpr("vec4(1.0)", GlslType.VEC4));
    }

    /**
     * Block-style vertex colour: {@code Color * sample_lightmap(Sampler2, UV2)} computed in the vertex stage
     * (the {@code blockColor} varying), exactly like vanilla {@code block.vsh}. Needs no Normal — the lighting
     * comes from the baked lightmap (UV2) rather than per-vertex diffuse. Declares {@code Sampler2} + flags
     * {@code usesLightmap} so the runtime binds the vanilla lightmap. Missing UV2 degrades to the raw Color
     * (unlit); missing Color degrades to white. Preview: white.
     */
    protected ShaderExpr blockVertexColor() {
        return varyingInput("blockColor", GlslType.VEC4,
                () -> {
                    ShaderExpr color = attribute(KGVertexElements.COLOR, GlslType.VEC4,
                            new ShaderExpr("vec4(1.0)", GlslType.VEC4));
                    if (!hasAttribute(KGVertexElements.UV2)) {
                        markMissingAttribute(KGVertexElements.UV2.attribName());
                        return color; // no lightmap coords -> unlit colour
                    }
                    addInclude("minecraft:light.glsl");
                    layout.addSampler("Sampler2"); // declare `uniform sampler2D Sampler2`
                    usesLightmap = true;           // bind the vanilla lightmap, skip the placeholder
                    return new ShaderExpr(color.code() + " * minecraft_sample_lightmap(Sampler2, "
                            + attributeRef(KGVertexElements.UV2) + ")", GlslType.VEC4);
                },
                new ShaderExpr("vec4(1.0)", GlslType.VEC4));
    }

    /** A uv channel's vsh value: the attribute (cast {@code vec2(...)} for the ivec2 UV1/UV2), else a
     *  fallback to UV0, else {@code vec2(0.0)} — recording the missing attribute for editor warnings. */
    protected ShaderExpr uvAttr(KGVertexElement element, boolean integer) {
        if (hasAttribute(element)) {
            String ref = integer ? "vec2(" + attributeRef(element) + ")" : attributeRef(element);
            return new ShaderExpr(ref, GlslType.VEC2);
        }
        markMissingAttribute(element.attribName());
        if (element != KGVertexElements.UV0 && hasAttribute(KGVertexElements.UV0)) {
            return new ShaderExpr(attributeRef(KGVertexElements.UV0), GlslType.VEC2);
        }
        return new ShaderExpr("vec2(0.0)", GlslType.VEC2);
    }

    /**
     * The interpolated world-space surface normal, routed through the {@code kg_worldNormal} varying — the
     * default Unity-like fallback for an unconnected {@code normal} port. The vsh writes the {@code Normal}
     * attribute transformed object&rarr;world ({@code mat3(IViewMat · ModelViewMat) · Normal}); a missing
     * {@code Normal} element degrades to object +Y. Interpolation isn't unit-length, so consumers should
     * renormalize. Preview: the real interpolated {@code vNormal} (the preview mesh carries a Normal
     * attribute, see {@code PREVIEW_SETTINGS}) — exact on every preview geometry, like Unity's sphere
     * preview. Registers DynamicTransforms + KG_Transforms.
     */
    protected ShaderExpr meshNormal() {
        return varyingInput("kg_worldNormal", GlslType.VEC3,
                () -> {
                    String mv = useBuiltinUniform("ModelViewMat", GlslType.MAT4);
                    // modelNormal(): a driven Normal block feeds the world normal (Fresnel etc.) too.
                    ShaderExpr n = modelNormal();
                    ShaderExpr iView = transformField("IViewMat", GlslType.MAT4); // view -> world (rotation)
                    return new ShaderExpr("normalize(mat3(" + iView.code() + ") * mat3(" + mv + ") * "
                            + n.code() + ")", GlslType.VEC3);
                },
                // The preview mesh's own (object-space) normal, interpolated. The preview camera looks down
                // an axis so object space ≈ view space here, and meshViewDir's +Z preview default is the
                // matching view direction — so dot(normal, viewDir) is correct on sphere/cube/custom alike.
                new ShaderExpr("vNormal", GlslType.VEC3));
    }

    /**
     * The interpolated world-space view direction (surface&rarr;camera), routed through the
     * {@code kg_worldViewDir} varying — the default Unity-like fallback for an unconnected {@code viewDir}
     * port. In view space the camera sits at the origin, so the direction is {@code -viewPos}; rotating that
     * into world via {@code IViewMat} suffices because the camera's world translation cancels in
     * {@code (cameraPos - worldPos)}. Consumers should renormalize after interpolation. Preview: {@code +Z}
     * (looking straight at the quad). Registers DynamicTransforms + KG_Transforms.
     */
    protected ShaderExpr meshViewDir() {
        return varyingInput("kg_worldViewDir", GlslType.VEC3,
                () -> {
                    String mv = useBuiltinUniform("ModelViewMat", GlslType.MAT4);
                    ShaderExpr iView = transformField("IViewMat", GlslType.MAT4); // view -> world (rotation)
                    String viewPos = "(" + mv + " * vec4(" + modelPosition().code() + ", 1.0)).xyz";
                    return new ShaderExpr("normalize(mat3(" + iView.code() + ") * (-" + viewPos + "))",
                            GlslType.VEC3);
                },
                new ShaderExpr("vec3(0.0, 0.0, 1.0)", GlslType.VEC3));
    }

    /**
     * The interpolated <b>model-space</b> vertex position {@code (Position + ModelOffset)}, routed through
     * the {@code kg_modelPos} varying — the default fallback for an unconnected {@code position}/{@code coords}
     * port. Fragment-safe (vsh writes it, fsh reads the interpolated value). Wire a Transform node for world
     * space. Preview: {@code vec3(0.0)}.
     */
    protected ShaderExpr meshPosition() {
        return varyingInput("kg_modelPos", GlslType.VEC3, this::modelPosition,
                new ShaderExpr("vec3(0.0)", GlslType.VEC3));
    }

    /**
     * The interpolated {@code sphericalVertexDistance} varying — vanilla's spherical fog distance of the
     * model position. The vsh default ({@code fog_spherical_distance((Position + ModelOffset))}) is only used
     * if no varying block already wrote {@code sphericalVertexDistance} (first-writer-wins).
     */
    protected ShaderExpr sphericalVertexDistance() {
        return varyingInput("sphericalVertexDistance", GlslType.FLOAT,
                () -> {
                    addInclude("minecraft:fog.glsl");
                    return new ShaderExpr("fog_distance(" + modelPosition().code() + ", 0)", GlslType.FLOAT);
                },
                new ShaderExpr("0.0", GlslType.FLOAT));
    }

    /** The interpolated {@code cylindricalVertexDistance} varying (vanilla's cylindrical fog distance). See
     *  {@link #sphericalVertexDistance()}. */
    protected ShaderExpr cylindricalVertexDistance() {
        return varyingInput("cylindricalVertexDistance", GlslType.FLOAT,
                () -> {
                    addInclude("minecraft:fog.glsl");
                    return new ShaderExpr("fog_distance(" + modelPosition().code() + ", 1)", GlslType.FLOAT);
                },
                new ShaderExpr("0.0", GlslType.FLOAT));
    }

    /** A raw Minecraft {@code Fog} UBO field accessor (e.g. {@code FogColor}, {@code FogEnvironmentalStart}),
     *  registering the fog include + builtin UBO so the field resolves. Mirrors {@code FogUboNode}. */
    ShaderExpr fogField(String name, GlslType type) {
        // 1.21.1 fog is individual uniforms (FogStart/FogEnd/FogColor/FogShape). Modern environmental/
        // render-distance fog fields don't exist here; nodes referencing them are handled in the fog pass.
        return new ShaderExpr(useBuiltinUniform(name, type), type);
    }

    /**
     * The model-space vertex position Minecraft actually transforms: {@code Position + ModelOffset}. The
     * offset is a per-draw {@code DynamicTransforms} uniform — zero unless set, but block/terrain rendering
     * sets it to the section offset (see vanilla {@code block.vsh}). Including it matches vanilla and is
     * harmless when unused, so it's the correct default for {@code gl_Position} and fog distances. Adds the
     * {@code dynamictransforms.glsl} import to the current (vertex) stage.
     */
    protected ShaderExpr modelPosition() {
        // A driven Position block replaces the mesh position for the WHOLE vsh — gl_Position, the fog
        // distances, kg_modelPos and the view direction all read this single seam.
        if (displacedPosition != null) return new ShaderExpr(displacedPosition, GlslType.VEC3);
        if (isSurfaceTarget()) {
            // the host program's position is where it draws the vertex; a chunk offset is vanilla terrain's own
            return new ShaderExpr(attributeRef(KGVertexElements.POSITION), GlslType.VEC3);
        }
        useBuiltinUniform("ModelOffset", GlslType.VEC3);
        return new ShaderExpr("(" + attributeRef(KGVertexElements.POSITION) + " + ModelOffset)", GlslType.VEC3);
    }

    /** Whether a driven Position block replaced the mesh position (see {@link #modelPosition()}). */
    protected boolean isPositionDisplaced() {
        return displacedPosition != null;
    }

    /** Whether a driven Normal block replaced the mesh normal (see {@link #modelNormal()}). */
    protected boolean isNormalDisplaced() {
        return displacedNormal != null;
    }

    /**
     * {@code gl_Position} when no position block drives it: the standard MVP transform of {@link #modelPosition()}
     * (matching block.vsh, which transforms Position + ModelOffset). A host whose own shaders draw the same geometry
     * overrides this to emit the exact expression they use: a pass drawn over this one with an EQUAL depth test only
     * lands when both programs compute gl_Position the same way, and GLSL only promises that for identical code.
     */
    protected ShaderExpr defaultClipPosition() {
        useBuiltinUniform("ProjMat", GlslType.MAT4);
        useBuiltinUniform("ModelViewMat", GlslType.MAT4);
        return new ShaderExpr("ProjMat * ModelViewMat * vec4(" + modelPosition().code() + ", 1.0)", GlslType.VEC4);
    }

    /**
     * The model-space normal every consumer reads (the lit vertex colour, the world-normal varying, the
     * Normal node's object-space source): the displaced {@code kg_vertexNormal} when a driven Normal block
     * set one, else the raw {@code Normal} attribute (a missing element degrades to object +Y).
     */
    protected ShaderExpr modelNormal() {
        if (displacedNormal != null) return new ShaderExpr(displacedNormal, GlslType.VEC3);
        return attribute(KGVertexElements.NORMAL, GlslType.VEC3,
                new ShaderExpr("vec3(0.0, 1.0, 0.0)", GlslType.VEC3));
    }

    /**
     * The object-space mesh normal as a stage-agnostic input (the Normal node's source): the raw
     * {@link #modelNormal()} in the vertex stage, the interpolated {@code kg_objectNormal} varying in the
     * fragment stage, the preview quad's {@code vNormal} in previews.
     */
    protected ShaderExpr objectNormal() {
        return varyingInput("kg_objectNormal", GlslType.VEC3, this::modelNormal,
                new ShaderExpr("vNormal", GlslType.VEC3));
    }

    // ---- coordinate-space seams (Position/Normal nodes dispatch to these) ---------------------
    // The Position/Normal input nodes read a space through these seams instead of hardcoding
    // "object->world is the ModelView/IView matrix". The base is the vanilla model: the vertex input IS
    // object space, and world/view are derived by matrix. A pipeline whose vertices arrive in a different
    // space (e.g. a subclass whose mesh position is already world, and whose object->world transform is not
    // a matrix) overrides whichever seams it needs — see Photon's PhotonShaderCompiler.

    /**
     * The <b>object&rarr;view</b> matrix. The default is Minecraft's per-draw {@code ModelViewMat}, which
     * only holds for the vanilla model where the vertex input IS object space and the draw's model matrix is
     * baked into the pose. A pipeline whose object&rarr;world lives somewhere else — GPU instancing, where
     * each instance carries its own rotate/scale/translate and the vertices reach the shader already in
     * (camera-relative) world space — overrides this to fold that per-instance matrix in; see Photon's
     * {@code PhotonShaderCompiler}.
     * <p>
     * This is the seam the {@code Transform} node's object endpoint (and, through it, its tangent endpoint)
     * and {@link #objectSpaceViewDir()} read, so "object" means the same thing there as it does at the
     * {@link #objectSpacePosition()} / {@link #objectSpaceNormal()} seams. Deliberately NOT used by
     * {@link #viewSpacePosition()} and the normal seams: those are already overridden wholesale by such
     * pipelines, and routing them here would double-apply the instance matrix on a subclass whose
     * {@link #objectNormal()} is not object-space.
     */
    protected ShaderExpr objectToViewMatrix() {
        return new ShaderExpr(useBuiltinUniform("ModelViewMat", GlslType.MAT4), GlslType.MAT4);
    }

    /** The <b>view&rarr;object</b> matrix — the inverse of {@link #objectToViewMatrix()}. Default:
     *  KilaGraph's precomputed {@code IModelViewMat}. */
    protected ShaderExpr viewToObjectMatrix() {
        return transformField("IModelViewMat", GlslType.MAT4);
    }

    /** Object/model-space vertex position (the space the vertices were authored in). Base: the interpolated
     *  mesh position ({@link #meshPosition()}) — the Position node's "Object" output. */
    protected ShaderExpr objectSpacePosition() {
        return meshPosition();
    }

    /** Eye/view-space vertex position ({@code ModelViewMat · object}) — the Position node's "View" output. */
    protected ShaderExpr viewSpacePosition() {
        ShaderExpr obj = objectSpacePosition();
        String mv = useBuiltinUniform("ModelViewMat", GlslType.MAT4);
        return new ShaderExpr("(" + mv + " * vec4(" + obj.code() + ", 1.0)).xyz", GlslType.VEC3);
    }

    /** Absolute world-space vertex position: object→view, un-rotated view→world via {@code IViewMat}, plus the
     *  camera's world position (MC renders camera-relative) — the Position node's "World" output. */
    protected ShaderExpr worldSpacePosition() {
        ShaderExpr obj = objectSpacePosition();
        String mv = useBuiltinUniform("ModelViewMat", GlslType.MAT4);
        String iView = transformField("IViewMat", GlslType.MAT4).code();
        String cameraPos = cameraWorldPos().code();
        return new ShaderExpr("((" + iView + " * " + mv + " * vec4(" + obj.code() + ", 1.0)).xyz + "
                + cameraPos + ")", GlslType.VEC3);
    }

    /**
     * World-space vertex position relative to the camera: world axes, camera at the origin — the view position
     * un-rotated by {@code IViewMat}, without the camera position added. Every number in it is small, so unlike
     * {@link #worldSpacePosition()} it stays exact far from the world origin (a float has no fractional bits
     * past 16,777,216). The Position node's "World (camera relative)" output. Built on
     * {@link #viewSpacePosition()}, so a pipeline that overrides that seam gets this one consistent with it.
     */
    protected ShaderExpr cameraRelativeWorldPosition() {
        String iView = transformField("IViewMat", GlslType.MAT4).code();
        return new ShaderExpr("(" + iView + " * vec4(" + viewSpacePosition().code() + ", 1.0)).xyz", GlslType.VEC3);
    }

    /** Object/model-space surface normal (normalized). Base: the {@link #objectNormal()} varying — the Normal
     *  node's "Object" output. */
    protected ShaderExpr objectSpaceNormal() {
        return new ShaderExpr("normalize(" + objectNormal().code() + ")", GlslType.VEC3);
    }

    /** Eye/view-space surface normal ({@code mat3(ModelViewMat) · object}, normalized) — the Normal node's
     *  "View" output. */
    protected ShaderExpr viewSpaceNormal() {
        ShaderExpr obj = objectNormal();
        String mv = useBuiltinUniform("ModelViewMat", GlslType.MAT4);
        return new ShaderExpr("normalize(mat3(" + mv + ") * " + obj.code() + ")", GlslType.VEC3);
    }

    /** World-space surface normal ({@code mat3(IViewMat · ModelViewMat) · object}, normalized) — the Normal
     *  node's "World" output. */
    protected ShaderExpr worldSpaceNormal() {
        ShaderExpr obj = objectNormal();
        String mv = useBuiltinUniform("ModelViewMat", GlslType.MAT4);
        String iView = transformField("IViewMat", GlslType.MAT4).code();
        return new ShaderExpr("normalize(mat3(" + iView + ") * mat3(" + mv + ") * " + obj.code() + ")",
                GlslType.VEC3);
    }

    // ---- tangent basis seam (Tangent/Bitangent nodes + the tangent space of Position/ViewDir/Transform) ----
    // Minecraft has no tangent vertex attribute, so unlike the position/normal seams this one *derives* its
    // basis. Three tiers, best first: a real per-vertex tangent when some mod put one in the format, the uv's
    // own cotangent frame from screen-space derivatives (fragment stage — the tier that makes normal maps
    // land the right way round), and an arbitrary-but-stable basis built from the normal alone.

    /**
     * The <b>object-space</b> tangent basis — the single source the per-space {@link #tangentBasis(String)}
     * rotates, mirroring how {@link #objectNormal()} is the single source of the normal seams. Memoised per
     * stage: the columns are hoisted temps, so N readers share one derivation.
     */
    protected TangentBasis objectTangentBasis() {
        return tangentBasis("object");
    }

    private TangentBasis buildObjectTangentBasis() {
        ShaderExpr n = hoist(GlslType.VEC3, objectSpaceNormal().code());

        // Tier 0: the host program's own tangent. A shader pack decodes the normal it is handed with it, so a normal
        // turned into tangent space has to be turned with the same frame.
        TangentBasis host = hostTangentBasis(n);
        if (host != null) {
            return host;
        }

        // Tier 1: a real per-vertex tangent. Nothing registers one by default (see KGVertexElements#tangent);
        // this is the seam a mod supplying its own geometry hooks into by registering the element.
        KGVertexElement element = KGVertexElements.tangent();
        if (element != null && hasAttribute(element)) {
            ShaderExpr raw = objectTangentAttribute(element);
            // vec4 tangents carry the bitangent handedness in w (the glTF/Unity convention); a vec3 one has
            // no handedness, so it is right-handed. sign() rather than a bare multiply: w is ±1 by contract,
            // but it rides a smooth varying into the fragment stage and must not scale B if it drifts.
            boolean hasHandedness = "vec4".equals(element.glslType());
            String t3 = hasHandedness ? raw.code() + ".xyz" : raw.code();
            String sign = hasHandedness ? " * sign(" + raw.code() + ".w)" : "";
            // Gram-Schmidt against N. Interpolating a per-vertex tangent across a triangle leaves it neither
            // unit-length nor perpendicular to the (also interpolated) normal, and a skewed T makes
            // cross(N, T) shorter than unit — so re-orthogonalise before building B, as every engine does.
            ShaderExpr t = hoist(GlslType.VEC3,
                    "normalize(" + t3 + " - " + n.code() + " * dot(" + n.code() + ", " + t3 + "))");
            ShaderExpr b = hoist(GlslType.VEC3, "(cross(" + n.code() + ", " + t.code() + ")" + sign + ")");
            return new TangentBasis(t, b, n);
        }
        return meshTangentBasis(n, this::tangentFramePosition);
    }

    /**
     * A tangent frame around the unit normal {@code n} for a mesh with no tangents: along the mesh uv, from the
     * screen-space gradients of {@code position}, which is in {@code n}'s space; in the vertex stage, or without a uv,
     * one turned any way round the normal. A host whose space for a {@link #buildTangentBasis} is not the object's
     * calls it with that space's normal and position, asked for only where it is read.
     */
    protected TangentBasis meshTangentBasis(ShaderExpr n, Supplier<ShaderExpr> position) {
        ShaderExpr t = hoist(GlslType.VEC3, "vec3(0.0)");
        ShaderExpr b = hoist(GlslType.VEC3, "vec3(0.0)");
        addFunction(TangentGlsl.FROM_NORMAL_NAME, TangentGlsl.FROM_NORMAL); // the uv frame's fallback: first

        // Tier 2: the uv's cotangent frame. Needs screen-space derivatives (fragment stage — a preview is one
        // too, compilePreview emits only a fragment scope) and a uv to anchor the rotation; without a uv the
        // frame would be degenerate, so fall through to tier 3.
        if (isFragmentStage() && hasAttribute(KGVertexElements.UV0)) {
            addFunction(TangentGlsl.FROM_UV_NAME, TangentGlsl.FROM_UV);
            line(TangentGlsl.FROM_UV_NAME + "(" + n.code() + ", " + position.get().code() + ", "
                    + meshUv().code() + ", " + t.code() + ", " + b.code() + ");");
            return new TangentBasis(t, b, n);
        }

        // Tier 3: the normal alone — the vertex stage (no derivatives), or a format with no uv. The frame is
        // orthonormal and stable, but its rotation around the normal is arbitrary: it has no relation to the
        // uv layout, so anything uv-anchored (a normal map, parallax) comes out wrong. Flag it — silently
        // handing back a basis that only *looks* right is the worst outcome. A missing uv is additionally
        // reported through the usual substituted-attribute channel.
        tangentBasisDegraded = true;
        if (!hasAttribute(KGVertexElements.UV0)) markMissingAttribute(KGVertexElements.UV0.attribName());
        line(TangentGlsl.FROM_NORMAL_NAME + "(" + n.code() + ", " + t.code() + ", " + b.code() + ");");
        return new TangentBasis(t, b, n);
    }

    /**
     * The tangent frame of the program the graph runs in, around the object-space normal {@code n}, or null to derive
     * one. In a surface compile: the host's {@code kg_in_Tangent} (xyz, handedness in w, in the vertex input's
     * space): see {@link #packTangentBasis}.
     */
    @Nullable
    private TangentBasis hostTangentBasis(ShaderExpr n) {
        if (!isSurfaceTarget()) {
            return null;
        }
        return packTangentBasis(n, varyingInput("kg_objectTangent", GlslType.VEC4,
                () -> new ShaderExpr(surfaceTangentInput(), GlslType.VEC4),
                new ShaderExpr("vec4(1.0, 0.0, 0.0, 1.0)", GlslType.VEC4)));
    }

    /**
     * The tangent of the program a surface is compiled for, as a vertex input: {@code kg_in_Tangent}, a vec4 (xyz not
     * unit length, the bitangent's handedness in w), in the space of its normal attribute.
     */
    protected String surfaceTangentInput() {
        String name = CompiledSurface.INPUT_PREFIX + KGVertexElements.TANGENT_ATTRIB_NAME;
        surfaceVertexInputs.putIfAbsent(name, "vec4");
        return name;
    }

    /**
     * The frame of the unit normal {@code n} and a vec4 {@code tangent} as shader packs build theirs from Iris's {@code
     * at_tangent}, the bitangent {@code cross(T, N) * w}: a normal turned into it is the one the pack reads back.
     */
    protected TangentBasis packTangentBasis(ShaderExpr n, ShaderExpr tangent) {
        ShaderExpr t = hoist(GlslType.VEC3, "normalize(" + tangent.code() + ".xyz - " + n.code() + " * dot("
                + n.code() + ", " + tangent.code() + ".xyz))");
        ShaderExpr b = hoist(GlslType.VEC3,
                "(cross(" + t.code() + ", " + n.code() + ") * sign(" + tangent.code() + ".w))");
        return new TangentBasis(t, b, n);
    }

    /** The raw object-space tangent as a stage-agnostic input: the attribute in the vsh, a {@code
     *  kg_objectTangent} varying in the fsh. Only reached when the active format actually has the element. */
    private ShaderExpr objectTangentAttribute(KGVertexElement element) {
        GlslType type = "vec4".equals(element.glslType()) ? GlslType.VEC4 : GlslType.VEC3;
        ShaderExpr fallback = new ShaderExpr(type.glsl() + "(1.0, 0.0, 0.0"
                + (type == GlslType.VEC4 ? ", 1.0)" : ")"), type);
        return varyingInput("kg_objectTangent", type, () -> attribute(element, type, fallback), fallback);
    }

    /** The position whose screen-space gradient anchors the cotangent frame: the object-space surface point,
     *  or — in a per-node preview, where {@link #meshPosition()} is a constant — the preview quad's {@code
     *  vPos}, so previews of a normal-map graph show a real basis instead of the degenerate fallback. */
    private ShaderExpr tangentFramePosition() {
        return preview ? new ShaderExpr("vPos", GlslType.VEC3) : objectSpacePosition();
    }

    /**
     * The tangent basis expressed in {@code space} ({@code "object"}/{@code "view"}/{@code "world"}) — the
     * object basis rotated by the same matrices the normal seams use, which keeps the frame orthonormal
     * (Minecraft's matrices are pure rotations). A per-node preview has no meaningful camera, so every space
     * yields the object basis — matching how the Normal/Position nodes preview.
     *
     * <p>Every column is a hoisted temp, memoised per stage <em>and</em> space. That matters: the callers
     * that convert a vector read all three columns in one expression, so an inlined rotation would repeat
     * its {@code mat3 · mat3} chain three times per conversion.</p>
     */
    protected TangentBasis tangentBasis(String space) {
        // The preview quad has no meaningful camera, so its every space is the object basis — share the memo
        // slot too, or the same three temps would be hoisted once per space asked for.
        String key = preview ? "object" : space;
        TangentBasis cached = current.tangentBases.get(key);
        if (cached != null) return cached;

        TangentBasis basis = buildTangentBasis(key);
        current.tangentBases.put(key, basis);
        return basis;
    }

    /**
     * Builds {@link #tangentBasis}'s frame for a space, the first time the stage asks for it. The default turns the
     * object's by the draw's matrices; a host whose object&rarr;world is not in them overrides it for the spaces it
     * reaches another way.
     */
    protected TangentBasis buildTangentBasis(String space) {
        return switch (space) {
            case "view" -> rotate(objectTangentBasis(), this::rotateObjectToView);
            case "world" -> rotate(objectTangentBasis(), this::rotateObjectToWorld);
            default /* object */ -> buildObjectTangentBasis();
        };
    }

    /** Rotate every column of a basis by {@code rotation}, hoisting each so downstream readers share them. */
    protected TangentBasis rotate(TangentBasis basis, UnaryOperator<ShaderExpr> rotation) {
        return new TangentBasis(
                hoist(GlslType.VEC3, rotation.apply(basis.tangent()).code()),
                hoist(GlslType.VEC3, rotation.apply(basis.bitangent()).code()),
                hoist(GlslType.VEC3, rotation.apply(basis.normal()).code()));
    }

    /** A tangent-space vector expressed in {@code space}: {@code T·v.x + B·v.y + N·v.z}. */
    protected ShaderExpr tangentToSpace(String space, ShaderExpr v) {
        TangentBasis basis = tangentBasis(space);
        ShaderExpr in = hoist(GlslType.VEC3, v.code());
        return new ShaderExpr("(" + basis.tangent().code() + " * " + in.code() + ".x + "
                + basis.bitangent().code() + " * " + in.code() + ".y + "
                + basis.normal().code() + " * " + in.code() + ".z)", GlslType.VEC3);
    }

    /** A vector in {@code space} expressed in tangent space: {@code vec3(dot(v,T), dot(v,B), dot(v,N))}. The
     *  transpose stands in for the inverse — exact for an orthonormal frame, the standard approximation
     *  otherwise (a skewed uv layout makes T and B non-orthogonal). */
    protected ShaderExpr spaceToTangent(String space, ShaderExpr v) {
        TangentBasis basis = tangentBasis(space);
        ShaderExpr in = hoist(GlslType.VEC3, v.code());
        return new ShaderExpr("vec3(dot(" + in.code() + ", " + basis.tangent().code() + "), dot("
                + in.code() + ", " + basis.bitangent().code() + "), dot("
                + in.code() + ", " + basis.normal().code() + "))", GlslType.VEC3);
    }

    /** Rotate an object-space direction into view space (the rotation {@link #viewSpaceNormal()} uses). */
    private ShaderExpr rotateObjectToView(ShaderExpr v) {
        String mv = useBuiltinUniform("ModelViewMat", GlslType.MAT4);
        return new ShaderExpr("(mat3(" + mv + ") * " + v.code() + ")", GlslType.VEC3);
    }

    /** Rotate an object-space direction into world space (the rotation {@link #worldSpaceNormal()} uses). */
    private ShaderExpr rotateObjectToWorld(ShaderExpr v) {
        String mv = useBuiltinUniform("ModelViewMat", GlslType.MAT4);
        String iView = transformField("IViewMat", GlslType.MAT4).code();
        return new ShaderExpr("(mat3(" + iView + ") * mat3(" + mv + ") * " + v.code() + ")", GlslType.VEC3);
    }

    /** View-space surface&rarr;camera direction (<b>unnormalized</b>; its length is the distance to the
     *  camera): the camera sits at the view-space origin, so it is simply {@code -viewSpacePosition()} —
     *  the View Direction node's "View" output. Derived from {@link #viewSpacePosition()} so a subclass that
     *  overrides the position seams gets a consistent view direction for free. */
    protected ShaderExpr viewSpaceViewDir() {
        return new ShaderExpr("(-" + viewSpacePosition().code() + ")", GlslType.VEC3);
    }

    /** Object-space surface&rarr;camera direction: the view-space direction rotated view&rarr;object by
     *  {@link #viewToObjectMatrix()} (default {@code IModelViewMat}; MC's matrices are pure rotations, so the
     *  {@code mat3} preserves length) — the View Direction node's "Object" output. Goes through the seam so it
     *  agrees with the Position/Normal/Transform object endpoints on a pipeline whose object&rarr;world is
     *  per-instance rather than the draw pose. */
    protected ShaderExpr objectSpaceViewDir() {
        String iModelView = viewToObjectMatrix().code();
        return new ShaderExpr("(mat3(" + iModelView + ") * " + viewSpaceViewDir().code() + ")", GlslType.VEC3);
    }

    /** World-space surface&rarr;camera direction: the view-space direction rotated view&rarr;world by
     *  {@code IViewMat} — the View Direction node's "World" output. */
    protected ShaderExpr worldSpaceViewDir() {
        String iView = transformField("IViewMat", GlslType.MAT4).code();
        return new ShaderExpr("(mat3(" + iView + ") * " + viewSpaceViewDir().code() + ")", GlslType.VEC3);
    }

    /** The element keys actually declared as {@code in} attributes in the current compile: the graph's
     *  composed vertex format, or — in preview — the fixed preview vsh's {@code Position}+{@code UV0}. */
    private Set<String> availableAttributes() {
        if (preview) return Set.of(KGVertexElements.POSITION.key(), KGVertexElements.UV0.key());
        return new HashSet<>(graph.getSettings().vertexFormatElements());
    }

    /** Whether this is a per-node preview compile (single fragment quad; no real vertex stage). */
    protected boolean isPreview() {
        return preview;
    }

    /** Whether the current emission scope is the fragment stage — i.e. whether screen-space derivatives
     *  ({@code dFdx}/{@code dFdy}) are legal here. See {@link #objectTangentBasis()}. */
    protected boolean isFragmentStage() {
        return current == fragment;
    }

    /** Whether the given vertex element is declared in the active vertex format (so its raw {@code in}
     *  attribute can be referenced without producing an undefined-variable shader). */
    protected boolean hasAttribute(KGVertexElement element) {
        return availableAttributes().contains(element.key());
    }

    /**
     * The GLSL expression that reads a raw vertex attribute in the vertex stage. Default: the element's
     * {@code in} attribute name. A subclass whose vertex inputs come from somewhere other than raw
     * attributes (e.g. an instanced/struct layout declared by an include) overrides this to route every
     * attribute read through its own source.
     */
    protected String attributeRef(KGVertexElement element) {
        if (isSurfaceTarget()) {
            // set by the host program from its own attributes before kg_vertex(); see CompiledSurface#vertexInputs
            String name = CompiledSurface.INPUT_PREFIX + element.attribName();
            surfaceVertexInputs.putIfAbsent(name, element.glslType());
            return name;
        }
        return element.attribName();
    }

    /**
     * A raw vertex-attribute reference (e.g. {@code Color}) when its element is in the active vertex
     * format, else {@code fallback} — so a node/block <em>default</em> that references an attribute the
     * user removed degrades to a safe constant instead of emitting undefined-variable GLSL (which the GPU
     * rejects). Records the substituted attribute so the editor can warn about the degraded default.
     */
    protected ShaderExpr attribute(KGVertexElement element, GlslType type, ShaderExpr fallback) {
        if (hasAttribute(element)) return new ShaderExpr(attributeRef(element), type);
        missingAttributes.add(element.attribName());
        return fallback;
    }

    /** Record that a referenced attribute is absent from the format (for callers that build the ref
     *  themselves, e.g. an explicit attribute node that casts {@code ivec2 → vec2}). */
    protected void markMissingAttribute(String attribName) {
        missingAttributes.add(attribName);
    }

    /**
     * Read a fixed interpolated varying whose vsh source is {@code vshDefault}. In preview (no vertex stage)
     * returns {@code previewDefault}. In the <b>vertex</b> stage the value is the raw source itself — this is
     * what lets stage-agnostic input nodes (UV/Color/Position/Normal/…) read raw vertex attributes directly in
     * the vsh instead of round-tripping through a varying, subsuming {@code VertexAttributeInputNode}. In the
     * <b>fragment</b> stage it declares + assigns the varying with {@code vshDefault} (unless a vertex varying
     * block already built it — first writer wins) and returns a reference to it. Used by
     * {@code FragmentInputNode}s and {@link #meshUv()}.
     */
    protected ShaderExpr varyingInput(String name, GlslType type,
                            Supplier<ShaderExpr> vshDefault, ShaderExpr previewDefault) {
        if (preview) return previewDefault;
        if (current == vertex) return convert(vshDefault.get(), type);
        ensureVaryingWithDefault(name, type, vshDefault);
        return new ShaderExpr(varyingIdentifier(name), type);
    }

    /**
     * The GLSL identifier of the varying named {@code name}: the name itself, or in a surface compile {@code
     * kg_v_<name>}, which a shader pack's program does not declare.
     */
    private String varyingIdentifier(String name) {
        return isSurfaceTarget() ? "kg_v_" + name : name;
    }

    private void ensureVaryingWithDefault(String name, GlslType type,
                                          Supplier<ShaderExpr> vshDefault) {
        if (varyings.containsKey(name)) return; // already built (by a block or a prior reader)
        varyings.put(name, type);
        StageScope saved = current;
        current = vertex;
        try {
            ShaderExpr value = convert(vshDefault.get(), type);
            line(varyingIdentifier(name) + " = " + value.code() + ";");
        } finally {
            current = saved;
        }
    }

    /** World time in seconds from the {@code KG_Globals} engine block (updated by us each frame). */
    ShaderExpr engineTime() {
        // KG-managed world time in seconds — bound as an individual uniform by the runtime each frame.
        return new ShaderExpr(useBuiltinUniform("kg_Time", GlslType.FLOAT), GlslType.FLOAT);
    }

    /**
     * A {@code KG_Transforms} field accessor (e.g. {@code kg_transforms.ViewMat}), flagging the pipeline to
     * declare + bind the block. Used by the Transform node for World-space / reverse-direction matrices that
     * Minecraft's {@code DynamicTransforms}/{@code Projection} blocks don't expose. The {@code type} is the
     * accessor's GLSL type ({@code MAT4} for the matrices, {@code VEC3} for {@code CameraPos}).
     */
    protected ShaderExpr transformField(String field, GlslType type) {
        // KG-managed coordinate-space matrix (IModelViewMat/ViewMat/IViewMat/IProjMat), CPU-computed each
        // frame and bound as an individual uniform (kg_<field>) by the runtime — 1.21.1 has no UBO.
        return new ShaderExpr(useBuiltinUniform("kg_" + field, type), type);
    }

    /** Minecraft's builtin {@code Globals.GameTime} (day fraction). Bound by {@code bindDefaultUniforms}. */
    ShaderExpr mcGameTime() {
        return new ShaderExpr(useBuiltinUniform("GameTime", GlslType.FLOAT), GlslType.FLOAT);
    }

    /** The fallback sampler for an unconnected Sampler2D — declares it + bakes the MC missing-texture. */
    ShaderExpr missingSampler() {
        layout.addSampler(MISSING_SAMPLER);
        samplerDefaults.putIfAbsent(MISSING_SAMPLER, SamplerDefault.missing());
        return new ShaderExpr(MISSING_SAMPLER, GlslType.SAMPLER2D);
    }

    /** Mark the current stage as referencing {@code KG_Gradient} so its struct decl is emitted in the prelude
     *  (before the UBO + helper functions). Also registers the shared sample/default functions. */
    void useGradient() {
        current.usesGradient = true;
        addFunction(GradientGlsl.HELPER_KEY, GradientGlsl.HELPER);
    }

    /** The fallback gradient for an unconnected GRADIENT input — registers the helper, a black->white ramp. */
    ShaderExpr defaultGradient() {
        useGradient();
        return new ShaderExpr("kg_gradientDefault()", GlslType.GRADIENT);
    }

    private int gradientCounter = 0;

    /**
     * A constant gradient value: registers the shared {@code KG_Gradient} helper plus a uniquely-named
     * builder function for these keys, and returns a {@code KG_Gradient}-typed call expression. Used by the
     * Gradient node and by an unconnected GRADIENT port carrying an inline gradient editor.
     */
    ShaderExpr constantGradient(RenderTypeGraphTypes.GradientValue value) {
        useGradient();
        String fn = "kg_grad_" + (gradientCounter++);
        addFunction(fn, GradientGlsl.builderFunction(fn, value));
        return new ShaderExpr(fn + "()", GlslType.GRADIENT);
    }

    /** Mark the current stage as referencing {@code KG_Curve} so its struct decl is emitted in the prelude
     *  (before the helpers), and register the shared sample/default helper functions. */
    void useCurve() {
        current.usesCurve = true;
        addFunction(CurveGlsl.HELPER_KEY, CurveGlsl.HELPER);
    }

    /** The fallback curve for an unconnected CURVE input — registers the helper, a linear 0->1 ramp. */
    ShaderExpr defaultCurve() {
        useCurve();
        return new ShaderExpr("kg_curveDefault()", GlslType.CURVE);
    }

    private int curveCounter = 0;

    /**
     * A constant curve value: registers the shared {@code KG_Curve} helper plus a uniquely-named builder
     * function for these segments, and returns a {@code KG_Curve}-typed call expression. Used by the
     * Curve node and by an unconnected CURVE port carrying an inline curve editor.
     */
    ShaderExpr constantCurve(RenderTypeGraphTypes.CurveValue value) {
        useCurve();
        String fn = "kg_curve_" + (curveCounter++);
        addFunction(fn, CurveGlsl.builderFunction(fn, value));
        return new ShaderExpr(fn + "()", GlslType.CURVE);
    }

    /** Vanilla overlay sampler ({@code Sampler1}); flags the pipeline to enable overlay binding. */
    ShaderExpr overlaySampler() {
        usesOverlay = true;
        layout.addSampler("Sampler1");
        return new ShaderExpr("Sampler1", GlslType.SAMPLER2D);
    }

    /** Vanilla lightmap sampler ({@code Sampler2}); flags the pipeline to enable lightmap binding. */
    ShaderExpr lightmapSampler() {
        usesLightmap = true;
        layout.addSampler("Sampler2");
        return new ShaderExpr("Sampler2", GlslType.SAMPLER2D);
    }

    /** Sampler name for the captured opaque scene colour (bound at draw from {@code SceneCaptureManager}). */
    public static final String SCENE_COLOR_SAMPLER = "KG_SceneColor";
    /** Sampler name for the captured opaque scene depth (bound at draw from {@code SceneCaptureManager}). */
    public static final String SCENE_DEPTH_SAMPLER = "KG_SceneDepth";

    /**
     * Sampler for the captured opaque scene colour (Unity's Scene Color). Declares {@code KG_SceneColor}
     * in the layout (so it's emitted in the GLSL + declared on the pipeline) and flags the runtime to
     * capture + bind it. Unlike a Sampler2D it gets no baked missing-texture default — the runtime binds
     * the live capture (see {@code RenderTypeFactory}/{@code RenderTypeGraphMaterial}).
     */
    protected ShaderExpr sceneColorSampler() {
        usesSceneColor = true;
        layout.addSampler(sceneColorSamplerName());
        return new ShaderExpr(sceneColorSamplerName(), GlslType.SAMPLER2D);
    }

    /** Sampler for the captured opaque scene depth (Unity's Scene Depth). See {@link #sceneColorSampler()}. */
    protected ShaderExpr sceneDepthSampler() {
        usesSceneDepth = true;
        layout.addSampler(sceneDepthSamplerName());
        return new ShaderExpr(sceneDepthSamplerName(), GlslType.SAMPLER2D);
    }

    /**
     * The sampler uniform the Scene Color node reads. Default: {@code KG_SceneColor}, bound at draw from
     * {@code SceneCaptureManager}. A subclass whose runtime owns its own scene capture overrides these
     * names so its material binds them instead — the {@code usesSceneColor}/{@code usesSceneDepth} flags
     * still signal the demand.
     */
    protected String sceneColorSamplerName() {
        return SCENE_COLOR_SAMPLER;
    }

    /** The sampler uniform the Scene Depth node reads. See {@link #sceneColorSamplerName()}. */
    protected String sceneDepthSamplerName() {
        return SCENE_DEPTH_SAMPLER;
    }

    /** Screen-space UV {@code gl_FragCoord.xy / ScreenSize} (vec2) — the default UV for Scene Color/Depth
     *  (Unity defaults their UV to screen position). Fragment-only; reads {@code Globals.ScreenSize}.
     *  <p>In an editor preview the geometry only covers a small screen sub-rect, so true screen coordinates
     *  would sample just that corner of the full-screen capture; there we map the whole captured frame across
     *  the preview geometry's uv (mesh/quad uv) so the preview shows the entire scene.</p> */
    protected ShaderExpr screenUv() {
        if (preview || editorPreview) return meshUv();
        useBuiltinUniform("ScreenSize", GlslType.VEC2);
        return new ShaderExpr("(gl_FragCoord.xy / ScreenSize)", GlslType.VEC2);
    }

    /** Sample the captured opaque scene colour (vec3) at {@code uv} — Unity's Scene Color. */
    ShaderExpr sampleSceneColor(ShaderExpr uv) {
        ShaderExpr s = sceneColorSampler();
        return new ShaderExpr("texture(" + s.code() + ", " + convert(uv, GlslType.VEC2).code() + ").rgb", GlslType.VEC3);
    }

    /** Raw hardware depth in {@code [0,1]} (Unity's Scene Depth "Raw"). */
    ShaderExpr sampleSceneDepthRaw(ShaderExpr uv) {
        ShaderExpr s = sceneDepthSampler();
        return new ShaderExpr("texture(" + s.code() + ", " + convert(uv, GlslType.VEC2).code() + ").r", GlslType.FLOAT);
    }

    /** Eye-space distance from the camera in world units (Unity's Scene Depth "Eye"), reconstructed via {@code IProjMat}. */
    ShaderExpr sampleSceneDepthEye(ShaderExpr uv) {
        addInclude("kilagraph:kg_scene.glsl");
        ShaderExpr raw = sampleSceneDepthRaw(uv);
        ShaderExpr iproj = transformField("IProjMat", GlslType.MAT4);
        return new ShaderExpr("kg_eye_depth(" + raw.code() + ", " + iproj.code() + ")", GlslType.FLOAT);
    }

    /** Linearised depth {@code 0}(near)..{@code 1}(far) (Unity's Scene Depth "Linear 01"), reconstructed via {@code IProjMat}. */
    ShaderExpr sampleSceneDepthLinear01(ShaderExpr uv) {
        addInclude("kilagraph:kg_scene.glsl");
        ShaderExpr raw = sampleSceneDepthRaw(uv);
        ShaderExpr iproj = transformField("IProjMat", GlslType.MAT4);
        return new ShaderExpr("kg_linear01_depth(" + raw.code() + ", " + iproj.code() + ")", GlslType.FLOAT);
    }

    /** Eye-space distance of THIS fragment from the camera (world units), reconstructed from
     *  {@code gl_FragCoord.z} via {@code IProjMat} — the same basis as {@link #sampleSceneDepthEye}, so
     *  {@code sampleSceneDepthEye(uv) - fragmentEyeDepth()} cancels the camera (Unity's ScreenPosition raw
     *  {@code .w} / soft-particle depth fade). Fragment-only. */
    ShaderExpr fragmentEyeDepth() {
        addInclude("kilagraph:kg_scene.glsl");
        ShaderExpr iproj = transformField("IProjMat", GlslType.MAT4);
        return new ShaderExpr("kg_eye_depth(gl_FragCoord.z, " + iproj.code() + ")", GlslType.FLOAT);
    }

    /** Camera near-plane distance (world units), reconstructed from {@code IProjMat}. */
    ShaderExpr cameraNear() {
        addInclude("kilagraph:kg_scene.glsl");
        ShaderExpr iproj = transformField("IProjMat", GlslType.MAT4);
        return new ShaderExpr("kg_camera_near(" + iproj.code() + ")", GlslType.FLOAT);
    }

    /** Camera far-plane distance (world units), reconstructed from {@code IProjMat}. */
    ShaderExpr cameraFar() {
        addInclude("kilagraph:kg_scene.glsl");
        ShaderExpr iproj = transformField("IProjMat", GlslType.MAT4);
        return new ShaderExpr("kg_camera_far(" + iproj.code() + ")", GlslType.FLOAT);
    }

    /** Absolute world camera position in Minecraft's precision-split form: {@code kg_CameraBlockPos -
     *  kg_CameraOffset}. The block is a per-frame {@code floor(camPos)} and the offset a small fractional,
     *  both bound from the DOUBLE camera position by {@code KGBuiltinUniforms} — so world-position math stays
     *  jitter-free (only the absolute block value rounds far from the origin). Used by Camera / Transform /
     *  Position / GlobalsUbo nodes. Protected so a subclass building world space in a coordinate-space seam
     *  can reuse the same jitter-free camera position. */
    protected ShaderExpr cameraWorldPos() {
        String block = useBuiltinUniform("kg_CameraBlockPos", GlslType.VEC3);
        String offset = useBuiltinUniform("kg_CameraOffset", GlslType.VEC3);
        return new ShaderExpr("(" + block + " - " + offset + ")", GlslType.VEC3);
    }

    /** The camera's block as integers ({@code kg_CameraBlockPosInt} = {@code floor(camPos)}): exact at any
     *  distance, where the float {@code kg_CameraBlockPos} skips odd blocks past 16,777,216. */
    protected ShaderExpr cameraBlockPosInt() {
        return new ShaderExpr(useBuiltinUniform("kg_CameraBlockPosInt", GlslType.IVEC3), GlslType.IVEC3);
    }

    /** {@code kg_CameraOffset} = {@code floor(camPos) - camPos}, in (-1, 0]: the camera is its block minus this. */
    protected ShaderExpr cameraBlockOffset() {
        return new ShaderExpr(useBuiltinUniform("kg_CameraOffset", GlslType.VEC3), GlslType.VEC3);
    }

    // ---- traversal ---------------------------------------------------------------------------

    /** Pull an input port's value as a GLSL expression converted to {@code expected}. */
    ShaderExpr pullInput(PortModel inputPort, @Nullable GlslType expected) {
        GlslType target = expected != null ? expected : GlslType.of(inputPort.getDataTypeHandle());
        if (!inputPort.isConnected()) {
            // An unconnected UV port reads the mesh uv of the channel its configurator picked (not a literal).
            if (inputPort.getDataTypeHandle().equals(RenderTypeGraphTypes.UV)) {
                Object c = readConstant(inputPort);
                RenderTypeGraphTypes.UvChannel ch = c instanceof RenderTypeGraphTypes.UvChannel u
                        ? u : RenderTypeGraphTypes.UvChannel.UV0;
                return convert(meshUv(ch), target);
            }
            GlslType declared = literalType(inputPort.getDataTypeHandle());
            // An unconnected sampler can't be a literal — fall back to the missing-texture sampler.
            if (declared == GlslType.SAMPLER2D) return missingSampler();
            // An unconnected gradient: a constant gradient editor sits on the port — build it (else default).
            if (declared == GlslType.GRADIENT) {
                Object c = readConstant(inputPort);
                return c instanceof RenderTypeGraphTypes.GradientValue gv ? constantGradient(gv) : defaultGradient();
            }
            // An unconnected curve: a constant curve editor sits on the port — build it (else default).
            if (declared == GlslType.CURVE) {
                Object c = readConstant(inputPort);
                return c instanceof RenderTypeGraphTypes.CurveValue cv ? constantCurve(cv) : defaultCurve();
            }
            Object constant = readConstant(inputPort);
            String code = declared != null
                    ? GlslFormat.literal(constant, declared)
                    : "0.0";
            ShaderExpr lit = new ShaderExpr(code, declared != null ? declared : GlslType.FLOAT);
            return convert(lit, target);
        }
        // Resolve the real upstream output, FOLLOWING wire portals (an input wired through a portal is
        // physically connected to the portal's exit, not the source). getFirstConnectedPort() walks the
        // WirePortalModel entry/exit links; the raw getConnectedPorts() would stop at the portal node.
        PortModel outputPort = inputPort.getFirstConnectedPort() instanceof PortModel pm ? pm : null;
        if (outputPort == null) {
            return convert(new ShaderExpr("0.0", GlslType.FLOAT), target);
        }
        Node ownerNode = nodeOf(outputPort);

        // Varying boundary: a vertex varying block consumed from the fragment stage.
        if (current == fragment && ownerNode instanceof IVaryingBlock vb) {
            if (preview) {
                // No vertex stage in preview — compute what the varying would carry. If the block's input is
                // driven (e.g. a fixed value), that value is uniform across the quad, so use it; otherwise a
                // sensible default. Same logic as the block's own preview (previewValueOf).
                return convert(previewValueOf(outputPort), target);
            }
            ensureVaryingBuilt(outputPort, vb);
            ShaderExpr ref = new ShaderExpr(varyingIdentifier(vb.varyingName()), vb.varyingType());
            return convert(ref, target);
        }

        ShaderExpr value = evaluateOutput(outputPort);
        if (value == null) value = new ShaderExpr("0.0", GlslType.FLOAT);
        return convert(value, target);
    }

    /**
     * The GLSL type of a value typed into an unconnected port or set as a variable's default. A Dynamic one has none
     * of its own, it is as wide as what is wired to it, but what is typed into it is a float.
     */
    @Nullable
    private static GlslType literalType(TypeHandle type) {
        return RenderTypeGraphTypes.DYNAMIC.equals(type) ? GlslType.FLOAT : GlslType.of(type);
    }

    /**
     * Pull an input port's value at its <em>natural</em> GLSL type, with no resize to the port's declared
     * type — used by Dynamic math/vector nodes that infer their result width from the operands, and for what a
     * subgraph gives through a Dynamic output. Int/bool are normalised to float (so arithmetic builtins apply);
     * float-vectors pass through untouched. An unconnected port yields its embedded {@code float} default (the DYNAMIC
     * port editor) as a literal.
     */
    ShaderExpr pullInputNatural(PortModel inputPort) {
        if (!inputPort.isConnected()) {
            Object constant = readConstant(inputPort);
            float f = constant instanceof Number n ? n.floatValue() : 0f;
            return new ShaderExpr(GlslFormat.f(f), GlslType.FLOAT);
        }
        PortModel outputPort = inputPort.getFirstConnectedPort() instanceof PortModel pm ? pm : null;
        if (outputPort == null) return new ShaderExpr("0.0", GlslType.FLOAT);
        Node ownerNode = nodeOf(outputPort);

        // Varying boundary (same handling as pullInput): a vertex varying consumed from the fragment stage.
        if (current == fragment && ownerNode instanceof IVaryingBlock vb) {
            if (preview) return normaliseToFloat(previewValueOf(outputPort));
            ensureVaryingBuilt(outputPort, vb);
            return new ShaderExpr(varyingIdentifier(vb.varyingName()), vb.varyingType());
        }
        ShaderExpr value = evaluateOutput(outputPort);
        if (value == null) return new ShaderExpr("0.0", GlslType.FLOAT);
        return normaliseToFloat(value);
    }

    /** Normalise an int/bool expression to float (leaving float-vectors / opaque types unchanged). */
    private static ShaderExpr normaliseToFloat(ShaderExpr e) {
        return (e.type() == GlslType.INT || e.type() == GlslType.BOOL) ? convert(e, GlslType.FLOAT) : e;
    }

    @Nullable
    private ShaderExpr evaluateOutput(PortModel outputPort) {
        ShaderExpr cached = current.cache.get(outputPort);
        if (cached != null) return cached;
        AbstractNodeModel owner = outputPort.getNodeModel() instanceof AbstractNodeModel a ? a : null;
        if (owner == null) return null;
        if (!current.visiting.add(owner)) {
            throw new ShaderCompileException("Cycle detected while compiling node " + owner.getUid());
        }
        try {
            evaluateNode(owner);
        } finally {
            current.visiting.remove(owner);
        }
        return current.cache.get(outputPort);
    }

    private void evaluateNode(AbstractNodeModel owner) {
        if (!(owner instanceof NodeModel nm)) return;
        // NGT built-in constant node (the generic "Constant" you drag a value into): not a ShaderNode,
        // so read its value and emit it as a GLSL literal. Mirrors GraphExecutor's IConstantNode case.
        if (owner instanceof IConstantNode constant) {
            Object value = constant.tryGetValue(constant.getDataType()).result().orElse(null);
            for (PortModel outp : nm.getOutputsByDisplayOrder()) {
                GlslType decl = GlslType.of(outp.getDataTypeHandle());
                if (decl == null) continue;
                // SAMPLER2D/GRADIENT/CURVE are opaque (not a constant scalar) — guard defensively.
                current.cache.put(outp, decl == GlslType.SAMPLER2D ? missingSampler()
                        : decl == GlslType.GRADIENT
                        ? (value instanceof RenderTypeGraphTypes.GradientValue gv ? constantGradient(gv) : defaultGradient())
                        : decl == GlslType.CURVE
                        ? (value instanceof RenderTypeGraphTypes.CurveValue cv ? constantCurve(cv) : defaultCurve())
                        : hoist(decl, GlslFormat.literal(value, decl)));
            }
            return;
        }
        // NGT variable node (a Blackboard variable dragged into the canvas). A variable is one
        // shader-basic type; how it compiles depends on its scope:
        //   LOCAL/UNKNOWN -> bake the declared value inline (like a constant);
        //   EXPOSED       -> a KG_Material uniform field (default value baked at material build);
        //   Sampler2D     -> ALWAYS a uniform (opaque type cannot be a literal), with a default texture.
        if (owner instanceof IVariableNode varNode) {
            compileVariableNode(nm, varNode);
            return;
        }
        // Subgraph node: inline the inner ShaderFunctionGraph (mirrors GraphExecutor.evaluateSubgraph,
        // emitting GLSL instead of values). Inner READ vars bind to the outer input expressions; inner
        // WRITE vars become the outer output ports.
        if (owner instanceof SubgraphNodeModel sub) {
            compileSubgraphNode(sub, nm);
            return;
        }
        if (!(owner instanceof ICustomNodeModel cnm)) return;
        Node userNode = cnm.getNode();
        if (!(userNode instanceof ShaderNode sn)) return; // non-shader nodes contribute nothing
        // Stage inference: this node is being used in the current stage. Flag if its affinity forbids it.
        ShaderStage stage = current == vertex ? ShaderStage.VERTEX : ShaderStage.FRAGMENT;
        StageAffinity affinity = sn.stageAffinity();
        // A per-node preview compiles the whole upstream chain into the fragment scope (single quad), so
        // stage affinity is meaningless there — a VERTEX_ONLY attribute reader is substituted with a
        // fragment-safe default (see VertexAttributeInputNode#compile). Only flag stage errors for a real
        // two-stage compile.
        if (!preview && !affinity.allows(stage)) {
            stageErrors.putIfAbsent(nm.getUid(),
                    new StageError(nm.getUid(), sn.getDisplayName().getString(), stage, affinity));
        }
        var ctx = new ShaderCompileContext(this, nm);
        sn.compile(ctx);
        for (PortModel outp : nm.getOutputsByDisplayOrder()) {
            ShaderExpr raw = ctx.outputs.get(outp.getPortId());
            if (raw == null) continue;
            GlslType decl = GlslType.of(outp.getDataTypeHandle());
            if (decl == null) {
                // A DYNAMIC (or otherwise unmapped) output: keep the node's own inferred type, but still
                // hoist a concrete float-vector result into a temp so a value consumed N times is emitted
                // once. Opaque/no-type exprs are cached inline (can't be copied into a temp).
                current.cache.put(outp, raw.type() != null && raw.type().isFloatVector()
                        ? hoist(raw.type(), raw.code()) : raw);
                continue;
            }
            ShaderExpr conv = convert(raw, decl);
            if (decl == GlslType.SAMPLER2D || decl == GlslType.GRADIENT || decl == GlslType.CURVE) {
                current.cache.put(outp, conv); // opaque — cannot/should not copy into a temp
            } else {
                current.cache.put(outp, hoist(decl, conv.code()));
            }
        }
    }

    /**
     * How the generated code reads an EXPOSED variable, for a host that supplies some of them per draw by other means
     * than the material block (a value per drawn object, say). Null, the default, makes it a {@code KG_Material} field
     * like any other; a variable answered here gets no field, default or name-lookup entry. Asked once per variable
     * node per stage, from either stage ({@link #isFragmentStage()}).
     */
    @Nullable
    protected ShaderExpr exposedVariable(IVariable variable, GlslType type) {
        return null;
    }

    /** Emit GLSL for each output port of a variable node (see scope rules at the call site). */
    private void compileVariableNode(NodeModel nm, IVariableNode varNode) {
        IVariable variable = varNode.getVariable();
        if (variable == null) return;
        // Inside an inlined subgraph: a READ variable is a function input — emit the bound outer
        // expression instead of a const/uniform. (WRITE/local vars of the subgraph fall through.)
        if (variable instanceof VariableDeclarationModelBase vd) {
            ShaderExpr bound = lookupBinding(vd.getUid());
            if (bound != null) {
                for (PortModel outp : nm.getOutputsByDisplayOrder()) {
                    GlslType decl = GlslType.of(outp.getDataTypeHandle());
                    current.cache.put(outp, decl != null ? convert(bound, decl) : bound);
                }
                return;
            }
        }
        VariableScope scope = (variable instanceof VariableDeclarationModelBase vd)
                ? vd.getScope() : VariableScope.LOCAL;
        Object defaultValue = com.lowdragmc.kilagraph.graph.exec.EvaluationEnvironment.defaultValueOf(variable);
        for (PortModel outp : nm.getOutputsByDisplayOrder()) {
            GlslType decl = literalType(outp.getDataTypeHandle());
            if (decl == null) continue;
            if (decl == GlslType.SAMPLER2D) {
                String name = variableUniformName(variable);
                layout.addSampler(name);
                SamplerDefault def = SamplerDefault.of(defaultValue);
                if (def != null) samplerDefaults.putIfAbsent(name, def);
                variableSamplerNames.putIfAbsent(variable.getName(), name);
                current.cache.put(outp, new ShaderExpr(name, decl));
            } else if (scope == VariableScope.EXPOSED) {
                ShaderExpr hosted = exposedVariable(variable, decl);
                if (hosted != null) {
                    current.cache.put(outp, hoist(decl, convert(hosted, decl).code()));
                    continue;
                }
                String name = variableUniformName(variable);
                String accessor = layout.addField(name, decl);
                uniformDefaults.putIfAbsent(name, GlslFormat.components(defaultValue, decl));
                variableUniformFields.putIfAbsent(variable.getName(), new MaterialUniformLayout.Field(name, decl));
                current.cache.put(outp, new ShaderExpr(accessor, decl));
            } else if (decl == GlslType.GRADIENT) {
                // LOCAL gradient: bake the actual keys as a builder (opaque — don't hoist into a temp).
                current.cache.put(outp, defaultValue instanceof RenderTypeGraphTypes.GradientValue gv
                        ? constantGradient(gv) : defaultGradient());
            } else if (decl == GlslType.CURVE) {
                // LOCAL curve: bake the actual segments as a builder (opaque — don't hoist into a temp).
                current.cache.put(outp, defaultValue instanceof RenderTypeGraphTypes.CurveValue cv
                        ? constantCurve(cv) : defaultCurve());
            } else {
                // LOCAL / UNKNOWN: bake the declared value inline (mirrors the IConstantNode branch).
                current.cache.put(outp, hoist(decl, GlslFormat.literal(defaultValue, decl)));
            }
        }
    }

    /**
     * Inline a subgraph node by emitting the inner {@code ShaderFunctionGraph}'s logic into the current
     * stage. Binds each inner READ variable to the outer input port's expression (pushed as a binding
     * frame), then computes each outer output port from the inner WRITE variable's source. Mirrors
     * {@link com.lowdragmc.kilagraph.graph.exec.GraphExecutor}'s {@code evaluateSubgraph}.
     */
    private void compileSubgraphNode(SubgraphNodeModel sub, NodeModel nm) {
        if (!(sub.getSubgraphModel() instanceof CustomGraphModelImpl inner)) return; // unresolved → outputs null
        if (inner == graph.graphModel) return; // trivial self-reference guard

        Map<UUID, ShaderExpr> frame = new HashMap<>();
        for (var v : inner.getGraphVariableModels()) {
            if (v == null) continue;
            var mods = v.getModifiers();
            if (mods == null || !mods.hasFlag(ModifierFlags.READ)) continue;
            PortModel outerInput = lookupSubgraphPort(sub, v, true, mods);
            if (outerInput == null) continue;
            frame.put(v.getUid(), pullInput(outerInput, GlslType.of(outerInput.getDataTypeHandle())));
        }
        bindingStack.push(frame);
        try {
            for (var v : inner.getGraphVariableModels()) {
                if (v == null) continue;
                var mods = v.getModifiers();
                if (mods == null || !mods.hasFlag(ModifierFlags.WRITE)) continue;
                PortModel outerOutput = lookupSubgraphPort(sub, v, false, mods);
                if (outerOutput == null) continue;
                GlslType decl = GlslType.of(outerOutput.getDataTypeHandle());
                current.cache.put(outerOutput, compileInnerWriteVar(v, inner, decl));
            }
        } finally {
            bindingStack.pop();
        }
    }

    /** Compile the value assigned to an inner WRITE variable (its "set" writer node's input source). */
    private ShaderExpr compileInnerWriteVar(VariableDeclarationModelBase v, CustomGraphModelImpl inner, @Nullable GlslType decl) {
        for (var innerNm : inner.getNodeModels()) {
            if (!(innerNm instanceof NodeModel n)) continue;
            IVariableNode vn = null;
            if (innerNm instanceof IVariableNode direct) {
                vn = direct;
            } else if (innerNm instanceof ICustomNodeModel cnm && cnm.getNode() instanceof IVariableNode wrapped) {
                vn = wrapped;
            }
            if (vn == null) continue;
            IVariable ref = vn.getVariable();
            if (ref == null || !Objects.equals(ref.getName(), v.getName())) continue;
            var inputs = n.getInputsById();
            if (inputs.isEmpty()) continue; // not the "set" form
            PortModel written = inputs.values().iterator().next();
            return decl != null ? pullInput(written, decl) : pullInputNatural(written);
        }
        // No writer node — fall back to the variable's declared default (baked literal), else zero.
        Object def = com.lowdragmc.kilagraph.graph.exec.EvaluationEnvironment.defaultValueOf(v);
        GlslType type = literalType(v.getDataTypeHandle());
        return type != null ? hoist(type, GlslFormat.literal(def, type)) : new ShaderExpr("0.0", GlslType.FLOAT);
    }

    /** The outer subgraph-node port mirroring an inner variable (port id = uid, or uid+"-in"/"-out"). */
    @Nullable
    private PortModel lookupSubgraphPort(SubgraphNodeModel sub, VariableDeclarationModelBase v,
                                         boolean wantInput, ModifierFlags mods) {
        String suffix = (mods == ModifierFlags.READ_WRITE) ? (wantInput ? "-in" : "-out") : "";
        String portId = v.getUid().toString() + suffix;
        return wantInput ? sub.getInputsById().get(portId) : sub.getOutputsById().get(portId);
    }

    /** The bound outer expression for an inner READ variable, or null if not inside that subgraph. */
    @Nullable
    private ShaderExpr lookupBinding(UUID uid) {
        for (var frame : bindingStack) { // head = innermost subgraph; uids are globally unique
            ShaderExpr e = frame.get(uid);
            if (e != null) return e;
        }
        return null;
    }

    /**
     * The unique GLSL identifier (uniform field / sampler name) for a variable, namespaced with a
     * {@code kg_} prefix so it can never collide with builtin samplers (Sampler0/1/2) or UBO names.
     * Stable per variable declaration uid; distinct sanitized collisions, and one with a name of the compiler's own
     * ({@link #OWN_NAMES}), get a numeric suffix, one that {@link #OWN_PATTERN} would take for its own another prefix.
     */
    private String variableUniformName(IVariable variable) {
        UUID uid = (variable instanceof VariableDeclarationModelBase vd) ? vd.getUid() : null;
        if (uid != null) {
            String existing = variableNames.get(uid);
            if (existing != null) return existing;
        }
        String base = ("kg_" + sanitizeIdentifier(variable.getName())).replaceAll("_+", "_");
        if (OWN_PATTERN.matcher(base).matches()) {
            base = "kg_var_" + base.substring("kg_".length());
        }
        String name = base;
        for (int i = 1; usedVariableNames.contains(name) || OWN_NAMES.contains(name); i++) {
            name = base + "_" + i;
        }
        usedVariableNames.add(name);
        if (uid != null) variableNames.put(uid, name);
        return name;
    }

    /**
     * Reduce an arbitrary variable name to a legal GLSL identifier body ([A-Za-z0-9_]). Runs of
     * non-identifier chars (and any resulting consecutive underscores) collapse to a single {@code _} —
     * GLSL reserves identifiers containing {@code __}, so a doubled underscore fails to compile. Callers
     * always prefix with {@code kg_*}, so a leading digit is fine (the result never starts with one).
     */
    private static String sanitizeIdentifier(String raw) {
        if (raw == null || raw.isEmpty()) return "var";
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            sb.append((c < 128 && (Character.isLetterOrDigit(c) || c == '_')) ? c : '_');
        }
        String s = sb.toString().replaceAll("_+", "_");
        return s.isEmpty() ? "var" : s;
    }

    /**
     * Allocate a per-node {@code uniform sampler2D kg_tex_*} for a {@code TextureNode}'s value and bake
     * its texture + sampler params as the material default. The sampler name is stable per node uid.
     */
    ShaderExpr textureSampler(NodeModel nm, Object value) {
        String name = nodeSamplerName(nm);
        layout.addSampler(name);
        SamplerDefault def = SamplerDefault.of(value);
        samplerDefaults.putIfAbsent(name, def != null ? def : SamplerDefault.missing());
        return new ShaderExpr(name, GlslType.SAMPLER2D);
    }

    /** The stable, unique {@code kg_tex_*} sampler name for a texture node (keyed by node uid). */
    private String nodeSamplerName(NodeModel nm) {
        return nodeSamplerNames.computeIfAbsent(nm.getUid(), uid -> {
            // collapse so the uid's dashes-turned-underscores can't double the prefix's trailing '_'.
            String base = ("kg_tex_" + sanitizeIdentifier(uid.toString())).replaceAll("_+", "_");
            String name = base;
            for (int i = 1; usedVariableNames.contains(name); i++) name = base + "_" + i;
            usedVariableNames.add(name);
            return name;
        });
    }

    private void ensureVaryingBuilt(PortModel blockOutput, IVaryingBlock vb) {
        String name = vb.varyingName();
        if (varyings.containsKey(name)) return;
        varyings.put(name, vb.varyingType());
        AbstractNodeModel owner = blockOutput.getNodeModel() instanceof AbstractNodeModel a ? a : null;
        if (!(owner instanceof NodeModel nm)) return;
        StageScope saved = current;
        current = vertex;
        try {
            var ctx = new ShaderCompileContext(this, nm);
            ShaderExpr value = convert(vb.compileVarying(ctx), vb.varyingType());
            line(varyingIdentifier(name) + " = " + value.code() + ";");
        } finally {
            current = saved;
        }
    }

    // ---- emission helpers (called via ShaderCompileContext) ----------------------------------

    protected ShaderExpr hoist(GlslType type, String code) {
        String name = current.tempPrefix + "_" + (current.tempCounter++);
        current.body.append("    ").append(type.glsl()).append(' ').append(name)
                .append(" = ").append(code).append(";\n");
        return new ShaderExpr(name, type);
    }

    protected void line(String statement) {
        current.body.append("    ").append(statement).append('\n');
    }

    /**
     * Register a global-scope GLSL helper function (the full definition {@code glsl}) under {@code name}
     * in the current stage, declared once before {@code main()}. Keyed by name — the same helper used by
     * many node instances appears once, and a re-registration with the same name is ignored (so a helper
     * can't be redefined). A node that needs helper B to call helper A must register A first (insertion
     * order is preserved). Used by procedural nodes (noise / Voronoi) whose math is clearest as a reusable
     * function rather than an inlined expression.
     */
    void addFunction(String name, String glsl) {
        current.functions.putIfAbsent(name, glsl);
    }

    /** Emit the {@code KG_Gradient} / {@code KG_Curve} struct declarations when this stage needs them —
     *  before the UBO + functions (both reference the types). Needed if the material uniforms have a
     *  gradient/curve field or a node samples a gradient/curve. */
    private void appendStructDecls(StringBuilder sb, StageScope scope) {
        if (layout.hasGradientField() || scope.usesGradient) {
            sb.append('\n').append(GradientGlsl.STRUCT).append('\n');
        }
        if (layout.hasCurveField() || scope.usesCurve) {
            sb.append('\n').append(CurveGlsl.STRUCT).append('\n');
        }
    }

    /** Emit a stage's helper function definitions (if any), each on its own line, after a blank line. */
    private static void appendFunctions(StringBuilder sb, StageScope scope) {
        if (scope.functions.isEmpty()) return;
        sb.append('\n');
        for (String fn : scope.functions.values()) sb.append(fn).append('\n');
    }

    /**
     * Minecraft include files that unconditionally declare a {@code layout(std140) uniform} block.
     * Importing one means the generated GLSL contains that block, so the pipeline must declare the
     * matching uniform — registered automatically here to keep shader and pipeline in lockstep.
     */
    private static final Map<String, String> INCLUDE_UBOS = Map.of(
            "minecraft:fog.glsl", "Fog",
            "minecraft:light.glsl", "Lighting",
            "minecraft:dynamictransforms.glsl", "DynamicTransforms",
            "minecraft:projection.glsl", "Projection",
            "minecraft:globals.glsl", "Globals"
    );

    /** Emit a stage's function includes. 1.21.1 backport: only the real GLSL helper libraries that exist in
     *  1.21.1 are ever added ({@code fog/light/projection/matrix.glsl}) — the modern builtin-UBO includes
     *  (dynamictransforms/projection/globals as uniform blocks) were replaced by {@link #useBuiltinUniform}. */
    private static void emitIncludes(StringBuilder sb, StageScope stage) {
        for (String inc : stage.includes) sb.append("#moj_import <").append(inc).append(">\n");
        if (!stage.includes.isEmpty()) sb.append('\n');
    }

    /** Emit a stage's builtin / KG-managed uniform declarations (1.21.1: individual uniforms, no UBO). */
    private static void emitBuiltinUniforms(StringBuilder sb, StageScope stage) {
        for (var e : stage.builtinUniforms.entrySet()) {
            sb.append("uniform ").append(e.getValue().glsl()).append(' ').append(e.getKey()).append(";\n");
        }
        if (!stage.builtinUniforms.isEmpty()) sb.append('\n');
    }

    /**
     * Declare a builtin / KG-managed uniform used in the current stage and return its GLSL accessor (the bare
     * uniform name). 1.21.1 has no core-shader UBOs, so every such value is an individual {@code uniform} the
     * runtime binds per-draw by name — vanilla builtins ({@code ModelViewMat}/{@code ProjMat}/{@code FogColor}
     * /…) from {@code RenderSystem}, KG-managed values ({@code kg_Time} / transform matrices) from KilaGraph's
     * own per-frame computation. Idempotent per stage.
     */
    protected String useBuiltinUniform(String name, GlslType type) {
        current.builtinUniforms.putIfAbsent(name, type);
        return name;
    }

    protected void addInclude(String path) {
        current.includes.add(path);
    }

    MaterialUniformLayout layout() {
        return layout;
    }

    /** The union of both stages' builtin/KG-managed uniforms (name -> type) — the runtime binds each per-draw
     *  by name (vanilla builtins from RenderSystem; KG-managed kg_* from KilaGraph's own computation). */
    private Map<String, GlslType> allBuiltinUniforms() {
        Map<String, GlslType> all = new LinkedHashMap<>(vertex.builtinUniforms);
        all.putAll(fragment.builtinUniforms);
        return all;
    }

    // ---- type conversion ---------------------------------------------------------------------

    protected static ShaderExpr convert(ShaderExpr expr, @Nullable GlslType target) {
        if (expr == null || target == null || expr.type() == target) return expr;
        GlslType from = expr.type();
        String code = expr.code();
        if (from == GlslType.SAMPLER2D || target == GlslType.SAMPLER2D
                || from == GlslType.MAT4 || target == GlslType.MAT4) {
            return new ShaderExpr(code, target); // not convertible; keep code, retag
        }
        // An integer block (kg_CameraBlockPosInt) read as a number: through vec3, then as any vec3 converts.
        if (from == GlslType.IVEC3) {
            from = GlslType.VEC3;
            code = "vec3(" + code + ")";
            if (target == GlslType.VEC3) return new ShaderExpr(code, target);
        }
        // Normalise int/bool to float for arithmetic targets.
        if ((from == GlslType.INT || from == GlslType.BOOL) && target.isFloatVector()) {
            from = GlslType.FLOAT;
            code = "float(" + code + ")";
        }
        if (target == GlslType.INT || target == GlslType.BOOL) {
            boolean number = from.isFloatVector() || from == GlslType.INT || from == GlslType.BOOL;
            if (!number) return new ShaderExpr(code, target);
            if (from.components() > 1) code = "(" + code + ").x";
            return new ShaderExpr(target.glsl() + "(" + code + ")", target);
        }
        if (!from.isFloatVector() || !target.isFloatVector()) {
            return new ShaderExpr(code, target);
        }
        if (from == GlslType.FLOAT) {
            // scalar broadcast
            return new ShaderExpr(target == GlslType.FLOAT ? code : target.glsl() + "(" + code + ")", target);
        }
        if (target == GlslType.FLOAT) {
            return new ShaderExpr("(" + code + ").x", GlslType.FLOAT);
        }
        int fc = from.components();
        int tc = target.components();
        if (tc <= fc) {
            return new ShaderExpr("(" + code + ")." + "xyzw".substring(0, tc), target);
        }
        // pad missing components: 0.0, with w forced to 1.0 for vec4 targets
        StringBuilder pad = new StringBuilder();
        for (int i = fc; i < tc; i++) {
            pad.append(", ");
            pad.append((target == GlslType.VEC4 && i == tc - 1) ? "1.0" : "0.0");
        }
        return new ShaderExpr(target.glsl() + "(" + code + pad + ")", target);
    }

    // ---- assembly ----------------------------------------------------------------------------

    private String assembleVertex() {
        StringBuilder sb = new StringBuilder();
        sb.append(GLSL_VERSION).append("\n\n");
        emitIncludes(sb, vertex);
        emitBuiltinUniforms(sb, vertex);
        sb.append(vertexInputsBlock());
        appendStructDecls(sb, vertex);
        String uniforms = layout.declareGlsl();
        if (!uniforms.isEmpty()) sb.append('\n').append(uniforms);
        if (!varyings.isEmpty()) {
            sb.append('\n');
            for (var e : varyings.entrySet()) {
                if (e.getValue().requiresFlat()) sb.append("flat ");
                sb.append("out ").append(e.getValue().glsl()).append(' ').append(varyingIdentifier(e.getKey())).append(";\n");
            }
        }
        sb.append(hostPrelude(ShaderStage.VERTEX));
        appendFunctions(sb, vertex);
        sb.append("\nvoid main() {\n");
        sb.append(vertexPrologue());
        sb.append(vertex.body).append("}\n");
        return sb.toString();
    }

    /**
     * The vertex-stage input declarations, emitted after the includes/builtin uniforms. Default: one
     * {@code in <type> <name>;} per element of the graph's composed vertex format. A subclass whose
     * inputs come from an include (declaring the attribute layouts itself) overrides this to emit its
     * import instead.
     */
    protected String vertexInputsBlock() {
        return vertexAttributes(graph.getSettings().vertexFormatElements());
    }

    /**
     * Statements emitted at the very top of the vertex {@code main()}, before any generated body
     * statement. Default: none. A subclass overrides this to set up its input state (e.g. a struct pulled
     * from an include) so {@link #attributeRef} expressions resolve.
     */
    protected String vertexPrologue() {
        return "";
    }

    private String assemblePreviewVertex() {
        return GLSL_VERSION + "\n\n"
                + "uniform mat4 ModelViewMat;\nuniform mat4 ProjMat;\n\n"
                + "in vec3 Position;\nin vec2 UV0;\nin vec3 Normal;\n\nout vec2 vUv;\nout vec3 vPos;\nout vec3 vNormal;\n\n"
                + "void main() {\n"
                + "    vUv = UV0;\n"
                + "    vPos = Position;\n"
                + "    vNormal = Normal;\n"
                + "    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);\n"
                + "}\n";
    }

    private String assemblePreviewFragment(ShaderExpr color) {
        StringBuilder sb = new StringBuilder();
        sb.append(GLSL_VERSION).append("\n\n");
        emitIncludes(sb, fragment);
        emitBuiltinUniforms(sb, fragment);
        appendStructDecls(sb, fragment);
        String uniforms = layout.declareGlsl();
        if (!uniforms.isEmpty()) sb.append(uniforms);
        sb.append("\nin vec2 vUv;\nin vec3 vPos;\nin vec3 vNormal;\n\nout vec4 fragColor;\n");
        appendFunctions(sb, fragment);
        sb.append("\nvoid main() {\n").append(fragment.body);
        sb.append("    fragColor = ").append(color.code()).append(";\n");
        sb.append("}\n");
        return sb.toString();
    }

    /**
     * @param litColor a lit graph's base colour after the lighting added without a shader pack (see {@link
     *                 #vanillaLighting}), or null for an unlit graph
     * @param emission {@link #addEmission}, empty without an Emission block
     * @param epilogue {@link #fragmentEpilogue()}
     */
    private String assembleFragment(FragmentOutputs out, @Nullable ShaderExpr litColor, String emission,
                                    String epilogue) {
        StringBuilder sb = openFragment();
        String baseColor = litColor != null ? litColor.code()
                : out.baseColor != null ? out.baseColor.code() : "vec3(1.0)";
        sb.append("    vec3 kg_baseColor = ").append(baseColor).append(";\n");
        appendAlpha(sb, out);
        sb.append(emission);
        appendAlphaDiscard(sb, out);
        sb.append(epilogue);
        sb.append("    fragColor = vec4(kg_baseColor, kg_alpha);\n");
        sb.append("}\n");
        return sb.toString();
    }

    /** @param push the offset in screen heights (vec2) */
    private String assembleRefraction(FragmentOutputs out, ShaderExpr push, ShaderExpr eyeDepth) {
        StringBuilder sb = openFragment();
        if (out.alphaDiscardCutoff != null) {
            appendAlpha(sb, out);
            appendAlphaDiscard(sb, out);
        }
        String depthBias = orDefault(out.refractionDepthBias, "0.0");
        sb.append("    vec4 kg_refraction = vec4(").append(push.code()).append(", ").append(depthBias).append(", ")
                .append(eyeDepth.code()).append(" + ").append(depthBias).append(");\n");
        sb.append("    fragColor = kg_refraction;\n");
        sb.append("}\n");
        return sb.toString();
    }

    private static void appendAlpha(StringBuilder sb, FragmentOutputs out) {
        sb.append("    float kg_alpha = ").append(orDefault(out.alpha, "1.0")).append(";\n");
    }

    private static void appendAlphaDiscard(StringBuilder sb, FragmentOutputs out) {
        if (out.alphaDiscardCutoff != null) {
            sb.append("    if (kg_alpha < ").append(out.alphaDiscardCutoff.code()).append(") discard;\n");
        }
    }

    /** A fragment program up to the end of the statements its nodes emitted, {@code main()} still open. */
    private StringBuilder openFragment() {
        StringBuilder sb = new StringBuilder();
        sb.append(GLSL_VERSION).append("\n\n");
        emitIncludes(sb, fragment);
        emitBuiltinUniforms(sb, fragment);
        appendStructDecls(sb, fragment);
        String uniforms = layout.declareGlsl();
        if (!uniforms.isEmpty()) sb.append(uniforms);
        if (!varyings.isEmpty()) {
            for (var e : varyings.entrySet()) {
                if (e.getValue().requiresFlat()) sb.append("flat ");
                sb.append("in ").append(e.getValue().glsl()).append(' ').append(varyingIdentifier(e.getKey())).append(";\n");
            }
        }
        sb.append(hostPrelude(ShaderStage.FRAGMENT));
        sb.append("\nout vec4 fragColor;\n");
        appendFunctions(sb, fragment);
        sb.append("\nvoid main() {\n").append(fragment.body);
        return sb;
    }

    /**
     * A surface compile's vertex source: the graph's structs, material uniforms, the {@code kg_in_*} inputs and
     * {@code kg_out*} results as plain globals, the host's prelude, the helper functions and {@code kg_vertex()}.
     * The program it goes into adds the includes, built-in uniforms and varyings ({@link CompiledSurface}).
     */
    private String assembleSurfaceVertex() {
        // first: either may read a vertex input, which is declared below
        String prelude = hostPrelude(ShaderStage.VERTEX);
        String prologue = vertexPrologue();
        StringBuilder sb = new StringBuilder();
        appendStructDecls(sb, vertex);
        String uniforms = layout.declareGlsl();
        if (!uniforms.isEmpty()) sb.append(uniforms);
        for (var input : surfaceVertexInputs.entrySet()) {
            sb.append(input.getValue()).append(' ').append(input.getKey()).append(";\n");
        }
        sb.append("vec3 ").append(CompiledSurface.OUT_POSITION).append(";\n");
        sb.append("vec3 ").append(CompiledSurface.OUT_NORMAL).append(";\n");
        sb.append(prelude);
        appendFunctions(sb, vertex);
        sb.append("\nvoid ").append(CompiledSurface.VERTEX_FUNCTION).append("() {\n");
        sb.append(prologue);
        sb.append(vertex.body).append("}\n");
        return sb.toString();
    }

    /** A surface compile's fragment source: as {@link #assembleSurfaceVertex()}, ending in {@code kg_surface()}. */
    private String assembleSurfaceFragment(String surface) {
        StringBuilder sb = new StringBuilder();
        appendStructDecls(sb, fragment);
        String uniforms = layout.declareGlsl();
        if (!uniforms.isEmpty()) sb.append(uniforms);
        sb.append('\n').append(CompiledSurface.STRUCT).append('\n');
        sb.append(hostPrelude(ShaderStage.FRAGMENT));
        appendFunctions(sb, fragment);
        sb.append('\n').append(CompiledSurface.STRUCT_NAME).append(' ').append(CompiledSurface.SURFACE_FUNCTION)
                .append("() {\n");
        sb.append(fragment.body).append(surface);
        sb.append("    return kg_s;\n}\n");
        return sb.toString();
    }

    /** An unmodifiable copy keeping {@code map}'s order, so what is built from it (and its hash) is stable. */
    private static <K, V> Map<K, V> ordered(Map<K, V> map) {
        return Collections.unmodifiableMap(new LinkedHashMap<>(map));
    }

    private Map<String, GlslType> surfaceVaryings() {
        Map<String, GlslType> all = new LinkedHashMap<>();
        varyings.forEach((name, type) -> all.put(varyingIdentifier(name), type));
        return Collections.unmodifiableMap(all);
    }

    /**
     * The {@code in} vertex attribute declarations for the graph's composed vertex format. Each declared
     * element contributes one {@code in <glslType> <attribName>;} line; the {@code attribName} is exactly
     * the name {@link com.lowdragmc.kilagraph.rendertype.format.KGVertexFormat} binds the element under, so
     * the shader's inputs line up with the pipeline layout. Unknown keys are skipped.
     */
    private static String vertexAttributes(List<String> elementKeys) {
        StringBuilder sb = new StringBuilder();
        var seen = new HashSet<String>();
        for (String key : elementKeys) {
            var e = KGVertexElements.get(key);
            if (e == null) continue;
            if (!seen.add(e.attribName())) continue; // never declare the same `in` twice
            sb.append("in ").append(e.glslType()).append(' ').append(e.attribName()).append(";\n");
        }
        return sb.toString();
    }

    // ---- helpers -----------------------------------------------------------------------------

    @Nullable
    private static Node nodeOf(AbstractNodeModel model) {
        return model instanceof ICustomNodeModel cnm ? cnm.getNode() : null;
    }

    @Nullable
    private static Node nodeOf(PortModel port) {
        return port.getNodeModel() instanceof AbstractNodeModel a ? nodeOf(a) : null;
    }

    @Nullable
    private static Object readConstant(PortModel inputPort) {
        try {
            return inputPort.tryGetValue(Object.class).result().orElse(null);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static ContextNodeModel asContext(NodeModel model, String which) {
        if (model instanceof ContextNodeModel cnm) return cnm;
        throw new ShaderCompileException("RenderTypeGraph is missing its " + which + " stage");
    }
}
