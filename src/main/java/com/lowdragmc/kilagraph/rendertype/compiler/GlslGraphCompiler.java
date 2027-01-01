package com.lowdragmc.kilagraph.rendertype.compiler;

import com.lowdragmc.kilagraph.rendertype.RenderTypeGraphTypes;
import com.lowdragmc.kilagraph.rendertype.format.KGVertexElement;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.graph.Graph;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.node.IConstantNode;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.node.IVariableNode;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.node.Node;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.type.TypeHandle;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.variable.IVariable;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.graph.CustomGraphModelImpl;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.AbstractNodeModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.ICustomNodeModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.NodeModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.PortModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.SubgraphNodeModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.variable.ModifierFlags;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.variable.VariableDeclarationModelBase;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.variable.VariableScope;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

/**
 * The stage-neutral half of a graph compiler: walks a node graph backward from the ports a program needs and emits
 * GLSL statements into the {@link StageScope} being built. It knows nodes, constants, variables, subgraphs, textures,
 * gradients, curves, the clock and the camera, everything that reads the same in any program.
 *
 * <p>What only some programs have, a mesh being drawn, its lighting or its place on the screen, goes through the
 * {@code stage inputs} below. Here they are {@link #unavailable}: a {@link StageError} on the node that asked. A
 * subclass overrides those its programs do have: {@link ShaderGraphCompiler} for vertex and fragment programs,
 * {@link ComputeGraphCompiler} for compute kernels.</p>
 */
public abstract class GlslGraphCompiler {

    /** Per-stage emission state. */
    static final class StageScope {
        final ShaderStage stage;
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
        Map<PortModel, ShaderExpr> cache = new IdentityHashMap<>();
        /** The caches of the GLSL blocks around the one being written: a temp is not known after its block's end. */
        final Deque<Map<PortModel, ShaderExpr>> outerCaches = new ArrayDeque<>();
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

        /** Follows the braces of {@code statement}, so what is computed inside a block is computed again after it. */
        void followBlocks(String statement) {
            for (int i = 0; i < statement.length(); i++) {
                char c = statement.charAt(i);
                if (c == '{') {
                    outerCaches.push(cache);
                    cache = new IdentityHashMap<>(cache);
                } else if (c == '}' && !outerCaches.isEmpty()) {
                    cache = outerCaches.pop();
                }
            }
        }

        StageScope(ShaderStage stage, String tempPrefix) {
            this.stage = stage;
            this.tempPrefix = tempPrefix;
        }
    }

    /** The graph the traversal starts in; nested ones are reached through its subgraph nodes. */
    final Graph source;
    final MaterialUniformLayout layout = new MaterialUniformLayout();
    /** Baked default values for EXPOSED variable uniforms: uniform field name -> std140 components. */
    final Map<String, float[]> uniformDefaults = new LinkedHashMap<>();
    /** Baked default textures+params for Sampler2D samplers: sampler name -> {@link SamplerDefault}. */
    final Map<String, SamplerDefault> samplerDefaults = new LinkedHashMap<>();
    /** EXPOSED variable display name -> its KG_Material field (name + type), for set-by-name uniform updates. */
    final Map<String, MaterialUniformLayout.Field> variableUniformFields = new LinkedHashMap<>();
    /** Sampler2D variable display name -> its sampler uniform name, for set-by-name texture updates. */
    final Map<String, String> variableSamplerNames = new LinkedHashMap<>();
    /** Variable declaration uid -> the sanitized, unique GLSL identifier chosen for it. */
    final Map<UUID, String> variableNames = new HashMap<>();
    /** Texture node uid -> its allocated sampler uniform name. */
    final Map<UUID, String> nodeSamplerNames = new HashMap<>();
    /** All GLSL identifiers already handed out to variables/constants, to keep them unique. */
    final Set<String> usedVariableNames = new LinkedHashSet<>();
    /** Sampler name for an unconnected Sampler2D fallback — bound to the MC missing-texture. */
    public static final String MISSING_SAMPLER = "kg_MissingSampler";
    /**
     * What the compiler, the nodes and a pack's program with a graph in it name {@code kg_*} themselves: a variable
     * called {@code Time}, {@code alpha} or {@code surface} is not to be taken for one of them.
     */
    static final Set<String> OWN_NAMES = Set.of(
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
            "kg_unit", "kg_valueNoise", "kg_voronoi", "kg_voronoiRandom", "kg_dither", "kg_hsv2rgb", "kg_rgb2hsv",
            "kg_rgbToLms", "kg_lmsToRgb", "kg_parallaxOffset", "kg_parallaxOcclusion", "kg_sdRoundedPolygon",
            "kg_tangentFrameFromNormal", "kg_tangentFrameFromUv", "kg_camera_near", "kg_camera_far",
            "kg_eye_depth", "kg_eye_from_ndcz", "kg_linear01_depth");
    /** The names made up while compiling, beside {@link #OWN_NAMES}. */
    static final Pattern OWN_PATTERN = Pattern.compile("kg_(?:(?:in|v|vv|World)_.*|(?:curve|grad)_\\d+)");
    StageScope current;
    /** Stage-affinity violations found during traversal, keyed by node uid (first conflict per node). */
    final Map<UUID, StageError> stageErrors = new LinkedHashMap<>();
    /**
     * Active subgraph-inlining bindings: one frame per nested {@link SubgraphNodeModel} we're inside,
     * mapping an inner READ-variable's declaration uid → the outer input expression bound to it.
     * The {@link IVariableNode} branch consults this so an inner READ variable resolves to its caller's
     * argument instead of the top-level const/uniform path.
     */
    final Deque<Map<UUID, ShaderExpr>> bindingStack = new ArrayDeque<>();
    private final List<SubgraphNodeModel> calls = new ArrayList<>();
    /** The node whose code is being emitted, for an error about what it reads. */
    @Nullable NodeModel compiling;

    protected GlslGraphCompiler(Graph source) {
        this.source = source;
    }

    // ---- seams of the traversal --------------------------------------------------------------

    /**
     * What a value computed in another stage reads as in the current one, or null when {@code outputPort} is computed
     * right here, the default.
     */
    @Nullable
    protected ShaderExpr acrossStages(PortModel outputPort, @Nullable Node owner) {
        return null;
    }

    /** Whether a node used in a stage its {@link StageAffinity} forbids is an error. */
    protected boolean checksStages() {
        return true;
    }

    /** The errors found so far, one per node. */
    protected Collection<StageError> stageErrors() {
        return stageErrors.values();
    }

    /** Records {@code error}; the first one of a node wins. */
    protected void addStageError(StageError error) {
        stageErrors.putIfAbsent(error.nodeUid(), error);
    }

    /** {@code node} needs its own result. Throws by default; a compiler that returns reads as an unwired input there. */
    protected void onCycle(AbstractNodeModel node) {
        throw new ShaderCompileException("Cycle detected while compiling node " + node.getUid());
    }

    // ---- stage inputs ------------------------------------------------------------------------

    /**
     * What a node reads that no program of this kind has: a {@link StageError} on that node, and a zero to go on with,
     * so that one compile finds every such node.
     */
    protected ShaderExpr unavailable(GlslType type) {
        if (compiling != null) {
            reportError(compiling, Component.translatable("rendertypegraph.error.draw_only_input"));
        }
        return zero(type);
    }

    /** The node whose code is being emitted, null between nodes. */
    @Nullable
    protected NodeModel compilingNode() {
        return compiling;
    }

    /** The subgraph nodes that what is being compiled is within, the outermost first. */
    protected List<SubgraphNodeModel> calls() {
        return Collections.unmodifiableList(calls);
    }

    /** {@code call} is to a graph that is not there, or that it is in itself. What it gives stays zero. */
    protected void onUnresolved(SubgraphNodeModel call) {
    }

    /** Records what is wrong with {@code node}, unless something already is. */
    protected void reportError(NodeModel node, Component reason) {
        Node owner = nodeOf(node);
        String name = owner != null ? owner.getDisplayName().getString() : node.getUid().toString();
        addStageError(new StageError(node.getUid(), name, current != null ? current.stage : ShaderStage.COMPUTE,
                StageAffinity.ANY, reason));
    }

    static ShaderExpr zero(GlslType type) {
        return switch (type) {
            case FLOAT -> new ShaderExpr("0.0", GlslType.FLOAT);
            case INT -> new ShaderExpr("0", GlslType.INT);
            case BOOL -> new ShaderExpr("false", GlslType.BOOL);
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

    private TangentBasis unavailableBasis() {
        unavailable(GlslType.VEC3);
        return new TangentBasis(new ShaderExpr("vec3(1.0, 0.0, 0.0)", GlslType.VEC3),
                new ShaderExpr("vec3(0.0, 1.0, 0.0)", GlslType.VEC3), new ShaderExpr("vec3(0.0, 0.0, 1.0)", GlslType.VEC3));
    }

    protected boolean isPreview() {
        return false;
    }

    protected boolean isLit() {
        return false;
    }

    boolean askShaderPackEnvironment() {
        return false;
    }

    void noteSelfLighting(UUID node) {
    }

    protected ShaderExpr frontFacing() {
        return unavailable(GlslType.BOOL);
    }

    protected ShaderExpr meshUv() {
        return meshUv(RenderTypeGraphTypes.UvChannel.UV0);
    }

    protected ShaderExpr meshUv(RenderTypeGraphTypes.UvChannel channel) {
        return unavailable(GlslType.VEC2);
    }

    protected ShaderExpr litVertexColor() {
        return unavailable(GlslType.VEC4);
    }

    protected ShaderExpr meshColor() {
        return unavailable(GlslType.VEC4);
    }

    protected ShaderExpr blockVertexColor() {
        return unavailable(GlslType.VEC4);
    }

    protected ShaderExpr meshNormal() {
        return unavailable(GlslType.VEC3);
    }

    protected ShaderExpr meshViewDir() {
        return unavailable(GlslType.VEC3);
    }

    protected ShaderExpr meshPosition() {
        return unavailable(GlslType.VEC3);
    }

    protected ShaderExpr sphericalVertexDistance() {
        return unavailable(GlslType.FLOAT);
    }

    protected ShaderExpr cylindricalVertexDistance() {
        return unavailable(GlslType.FLOAT);
    }

    protected ShaderExpr fogField(String name, GlslType type) {
        return unavailable(type);
    }

    protected ShaderExpr modelPosition() {
        return unavailable(GlslType.VEC3);
    }

    protected ShaderExpr objectNormal() {
        return unavailable(GlslType.VEC3);
    }

    protected ShaderExpr objectToViewMatrix() {
        return unavailable(GlslType.MAT4);
    }

    protected ShaderExpr viewToObjectMatrix() {
        return unavailable(GlslType.MAT4);
    }

    protected ShaderExpr objectSpacePosition() {
        return unavailable(GlslType.VEC3);
    }

    protected ShaderExpr viewSpacePosition() {
        return unavailable(GlslType.VEC3);
    }

    protected ShaderExpr worldSpacePosition() {
        return unavailable(GlslType.VEC3);
    }

    protected ShaderExpr cameraRelativeWorldPosition() {
        return unavailable(GlslType.VEC3);
    }

    protected ShaderExpr objectSpaceNormal() {
        return unavailable(GlslType.VEC3);
    }

    protected ShaderExpr viewSpaceNormal() {
        return unavailable(GlslType.VEC3);
    }

    protected ShaderExpr worldSpaceNormal() {
        return unavailable(GlslType.VEC3);
    }

    protected TangentBasis tangentBasis(String space) {
        return unavailableBasis();
    }

    protected ShaderExpr tangentToSpace(String space, ShaderExpr v) {
        return unavailable(GlslType.VEC3);
    }

    protected ShaderExpr spaceToTangent(String space, ShaderExpr v) {
        return unavailable(GlslType.VEC3);
    }

    protected ShaderExpr viewSpaceViewDir() {
        return unavailable(GlslType.VEC3);
    }

    protected ShaderExpr objectSpaceViewDir() {
        return unavailable(GlslType.VEC3);
    }

    protected ShaderExpr worldSpaceViewDir() {
        return unavailable(GlslType.VEC3);
    }

    protected boolean hasAttribute(KGVertexElement element) {
        return false;
    }

    protected String attributeRef(KGVertexElement element) {
        return unavailable(GlslType.FLOAT).code();
    }

    protected ShaderExpr attribute(KGVertexElement element, GlslType type, ShaderExpr fallback) {
        unavailable(type);
        return fallback;
    }

    protected void markMissingAttribute(String attribName) {
    }

    protected ShaderExpr varyingInput(String name, GlslType type,
                            Supplier<ShaderExpr> vshDefault, ShaderExpr previewDefault) {
        return unavailable(type);
    }

    protected ShaderExpr overlaySampler() {
        unavailable(GlslType.SAMPLER2D);
        return missingSampler();
    }

    protected ShaderExpr lightmapSampler() {
        unavailable(GlslType.SAMPLER2D);
        return missingSampler();
    }

    protected ShaderExpr screenUv() {
        return unavailable(GlslType.VEC2);
    }

    protected ShaderExpr sampleSceneColor(ShaderExpr uv) {
        return unavailable(GlslType.VEC3);
    }

    protected ShaderExpr sampleSceneDepthRaw(ShaderExpr uv) {
        return unavailable(GlslType.FLOAT);
    }

    protected ShaderExpr sampleSceneDepthEye(ShaderExpr uv) {
        return unavailable(GlslType.FLOAT);
    }

    protected ShaderExpr sampleSceneDepthLinear01(ShaderExpr uv) {
        return unavailable(GlslType.FLOAT);
    }

    protected ShaderExpr fragmentEyeDepth() {
        return unavailable(GlslType.FLOAT);
    }

    // ---- environment: the clock, the camera, constants of an opaque type ---------------------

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

    /**
     * How the generated code reads a value someone chose, for a host that wants to change it without building the
     * program again. Null, the default, writes it into the code.
     *
     * @param id   what of {@code node} it is: one of its ports, or an option
     * @param type never SAMPLER2D
     */
    @Nullable
    protected ShaderExpr chosen(AbstractNodeModel node, String id, GlslType type, @Nullable Object value) {
        return null;
    }

    final ShaderExpr constant(@Nullable AbstractNodeModel node, String id, GlslType type, @Nullable Object value) {
        ShaderExpr hosted = node == null ? null : chosen(node, id, type, value);
        if (hosted == null) {
            if (type == GlslType.GRADIENT) {
                return value instanceof RenderTypeGraphTypes.GradientValue gradient ? bakedGradient(gradient) : defaultGradient();
            }
            if (type == GlslType.CURVE) {
                return value instanceof RenderTypeGraphTypes.CurveValue curve ? bakedCurve(curve) : defaultCurve();
            }
            return new ShaderExpr(GlslFormat.literal(value, type), type);
        }
        if (type == GlslType.GRADIENT) useGradient();
        if (type == GlslType.CURVE) useCurve();
        return hosted;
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
        return constant(compiling, "gradient", GlslType.GRADIENT, value);
    }

    private ShaderExpr bakedGradient(RenderTypeGraphTypes.GradientValue value) {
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
        return constant(compiling, "curve", GlslType.CURVE, value);
    }

    private ShaderExpr bakedCurve(RenderTypeGraphTypes.CurveValue value) {
        useCurve();
        String fn = "kg_curve_" + (curveCounter++);
        addFunction(fn, CurveGlsl.builderFunction(fn, value));
        return new ShaderExpr(fn + "()", GlslType.CURVE);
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
            if (declared == null) return convert(new ShaderExpr("0.0", GlslType.FLOAT), target);
            ShaderExpr constant = constant(ownerOf(inputPort), inputPort.getPortId(), declared, readConstant(inputPort));
            return declared == GlslType.GRADIENT || declared == GlslType.CURVE ? constant : convert(constant, target);
        }
        // Resolve the real upstream output, FOLLOWING wire portals (an input wired through a portal is
        // physically connected to the portal's exit, not the source). getFirstConnectedPort() walks the
        // WirePortalModel entry/exit links; the raw getConnectedPorts() would stop at the portal node.
        PortModel outputPort = inputPort.getFirstConnectedPort() instanceof PortModel pm ? pm : null;
        if (outputPort == null) {
            return convert(new ShaderExpr("0.0", GlslType.FLOAT), target);
        }
        ShaderExpr crossed = acrossStages(outputPort, nodeOf(outputPort));
        if (crossed != null) return convert(crossed, target);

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
            return constant(ownerOf(inputPort), inputPort.getPortId(), GlslType.FLOAT, constant instanceof Number n ? n.floatValue() : 0f);
        }
        PortModel outputPort = inputPort.getFirstConnectedPort() instanceof PortModel pm ? pm : null;
        if (outputPort == null) return new ShaderExpr("0.0", GlslType.FLOAT);
        ShaderExpr crossed = acrossStages(outputPort, nodeOf(outputPort));
        if (crossed != null) return normaliseToFloat(crossed);
        ShaderExpr value = evaluateOutput(outputPort);
        if (value == null) return new ShaderExpr("0.0", GlslType.FLOAT);
        return normaliseToFloat(value);
    }

    /** Normalise an int/bool expression to float (leaving float-vectors / opaque types unchanged). */
    private static ShaderExpr normaliseToFloat(ShaderExpr e) {
        return (e.type() == GlslType.INT || e.type() == GlslType.BOOL) ? convert(e, GlslType.FLOAT) : e;
    }

    @Nullable
    ShaderExpr evaluateOutput(PortModel outputPort) {
        ShaderExpr cached = current.cache.get(outputPort);
        if (cached != null) return cached;
        AbstractNodeModel owner = ownerOf(outputPort);
        if (owner == null) return null;
        if (!current.visiting.add(owner)) {
            onCycle(owner);
            return null;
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
                current.cache.put(outp, decl == GlslType.SAMPLER2D ? missingSampler() : keep(constant(owner, outp.getPortId(), decl, value)));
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
        StageAffinity affinity = sn.stageAffinity();
        if (checksStages() && !affinity.allows(current.stage)) {
            addStageError(new StageError(nm.getUid(), sn.getDisplayName().getString(), current.stage, affinity));
        }
        var ctx = new ShaderCompileContext(this, nm);
        NodeModel outer = compiling;
        compiling = nm;
        try {
            sn.compile(ctx);
        } finally {
            compiling = outer;
        }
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

    /** Whether {@code variable} is one a host can set. Anything else is the default it was declared with. */
    protected boolean isExposed(IVariable variable) {
        return variable instanceof VariableDeclarationModelBase declared && declared.getScope() == VariableScope.EXPOSED;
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
        boolean exposed = isExposed(variable);
        boolean declaredExposed = variable instanceof VariableDeclarationModelBase vd && vd.getScope() == VariableScope.EXPOSED;
        Object defaultValue = com.lowdragmc.kilagraph.graph.exec.EvaluationEnvironment.defaultValueOf(variable);
        for (PortModel outp : nm.getOutputsByDisplayOrder()) {
            GlslType decl = literalType(outp.getDataTypeHandle());
            if (decl == null) continue;
            if (decl == GlslType.SAMPLER2D) {
                String name = variableUniformName(variable);
                layout.addSampler(name);
                SamplerDefault def = SamplerDefault.of(defaultValue);
                if (def != null) samplerDefaults.putIfAbsent(name, def);
                if (exposed || !declaredExposed) variableSamplerNames.putIfAbsent(variable.getName(), name);
                current.cache.put(outp, new ShaderExpr(name, decl));
            } else if (exposed) {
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
            } else {
                // LOCAL / UNKNOWN: the declared value, like a constant node's
                current.cache.put(outp, keep(constant(nm, outp.getPortId(), decl, defaultValue)));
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
        // one saved elsewhere is another object each time it is called
        boolean within = !sub.isReferencingLocalSubgraph()
                && calls.stream().anyMatch(call -> !call.isReferencingLocalSubgraph() && Objects.equals(call.getExternalPath(), sub.getExternalPath()));
        if (within || !(sub.getSubgraphModel() instanceof CustomGraphModelImpl inner) || inner == source.graphModel) {
            onUnresolved(sub); // outputs null
            return;
        }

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
        calls.add(sub);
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
            calls.removeLast();
            bindingStack.pop();
        }
    }

    /** Compile the value assigned to an inner WRITE variable (its "set" writer node's input source). */
    private ShaderExpr compileInnerWriteVar(VariableDeclarationModelBase v, CustomGraphModelImpl inner, @Nullable GlslType decl) {
        PortModel written = writtenBy(v, inner);
        if (written != null) return decl != null ? pullInput(written, decl) : pullInputNatural(written);
        // No writer node — fall back to the variable's declared default (baked literal), else zero.
        Object def = com.lowdragmc.kilagraph.graph.exec.EvaluationEnvironment.defaultValueOf(v);
        GlslType type = literalType(v.getDataTypeHandle());
        return type != null ? hoist(type, GlslFormat.literal(def, type)) : new ShaderExpr("0.0", GlslType.FLOAT);
    }

    /** Where what {@code variable} becomes goes in. Null when nothing sets it. */
    @Nullable
    private static PortModel writtenBy(VariableDeclarationModelBase variable, CustomGraphModelImpl inner) {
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
            if (ref == null || !Objects.equals(ref.getName(), variable.getName())) continue;
            var inputs = n.getInputsById();
            if (!inputs.isEmpty()) return inputs.values().iterator().next(); // the "set" form
        }
        return null;
    }

    /** What gives {@code output} of {@code call} its value in the graph it calls. Null when nothing does. */
    @Nullable
    protected static PortModel sourceOf(SubgraphNodeModel call, PortModel output) {
        if (!(call.getSubgraphModel() instanceof CustomGraphModelImpl inner)) return null;
        for (var variable : inner.getGraphVariableModels()) {
            var mods = variable == null ? null : variable.getModifiers();
            if (mods != null && mods.hasFlag(ModifierFlags.WRITE) && lookupSubgraphPort(call, variable, false, mods) == output) return writtenBy(variable, inner);
        }
        return null;
    }

    /** The port of {@code call} that gives {@code variable} of the graph it calls its value. Null for one that takes none. */
    @Nullable
    protected static PortModel inputOf(SubgraphNodeModel call, VariableDeclarationModelBase variable) {
        var mods = variable.getModifiers();
        return mods == null || !mods.hasFlag(ModifierFlags.READ) ? null : lookupSubgraphPort(call, variable, true, mods);
    }

    /** The outer subgraph-node port mirroring an inner variable (port id = uid, or uid+"-in"/"-out"). */
    @Nullable
    private static PortModel lookupSubgraphPort(SubgraphNodeModel sub, VariableDeclarationModelBase v,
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
            name = base.endsWith("_") ? base + i : base + "_" + i;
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

    // ---- emission helpers (called via ShaderCompileContext) ----------------------------------

    /** In a temp, unless it is of a kind that cannot be copied into one. */
    private ShaderExpr keep(ShaderExpr value) {
        return value.type() == GlslType.GRADIENT || value.type() == GlslType.CURVE ? value : hoist(value.type(), value.code());
    }

    protected ShaderExpr hoist(GlslType type, String code) {
        String name = current.tempPrefix + "_" + (current.tempCounter++);
        current.body.append("    ").append(type.glsl()).append(' ').append(name)
                .append(" = ").append(code).append(";\n");
        return new ShaderExpr(name, type);
    }

    protected void line(String statement) {
        current.body.append("    ").append(statement).append('\n');
        current.followBlocks(statement);
    }

    /**
     * Register a global-scope GLSL helper function (the full definition {@code glsl}) under {@code name}
     * in the current stage, declared once before {@code main()}. Keyed by name — the same helper used by
     * many node instances appears once, and a re-registration with the same name is ignored (so a helper
     * can't be redefined). A node that needs helper B to call helper A must register A first (insertion
     * order is preserved). Used by procedural nodes (noise / Voronoi) whose math is clearest as a reusable
     * function rather than an inlined expression.
     */
    protected void addFunction(String name, String glsl) {
        current.functions.putIfAbsent(name, glsl);
    }

    /** Emit the {@code KG_Gradient} / {@code KG_Curve} struct declarations when this stage needs them —
     *  before the UBO + functions (both reference the types). Needed if the material uniforms have a
     *  gradient/curve field or a node samples a gradient/curve. */
    void appendStructDecls(StringBuilder sb, StageScope scope) {
        if (layout.hasGradientField() || scope.usesGradient) {
            sb.append('\n').append(GradientGlsl.STRUCT).append('\n');
        }
        if (layout.hasCurveField() || scope.usesCurve) {
            sb.append('\n').append(CurveGlsl.STRUCT).append('\n');
        }
    }

    /** Emit a stage's helper function definitions (if any), each on its own line, after a blank line. */
    static void appendFunctions(StringBuilder sb, StageScope scope) {
        if (scope.functions.isEmpty()) return;
        sb.append('\n');
        for (String fn : scope.functions.values()) sb.append(fn).append('\n');
    }

    /** Emit a stage's function includes. 1.21.1 backport: only the real GLSL helper libraries that exist in
     *  1.21.1 are ever added ({@code fog/light/projection/matrix.glsl}) — the modern builtin-UBO includes
     *  (dynamictransforms/projection/globals as uniform blocks) were replaced by {@link #useBuiltinUniform}. */
    static void emitIncludes(StringBuilder sb, StageScope stage) {
        for (String inc : stage.includes) sb.append("#moj_import <").append(inc).append(">\n");
        if (!stage.includes.isEmpty()) sb.append('\n');
    }

    /** Emit a stage's builtin / KG-managed uniform declarations (1.21.1: individual uniforms, no UBO). */
    static void emitBuiltinUniforms(StringBuilder sb, StageScope stage) {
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

    /** Whether the program has a value for the built-in {@code name}; one drawn with has them all. */
    protected boolean suppliesBuiltin(String name) {
        return true;
    }

    protected void addInclude(String path) {
        current.includes.add(path);
    }

    MaterialUniformLayout layout() {
        return layout;
    }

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

    // ---- helpers -----------------------------------------------------------------------------

    @Nullable
    protected static Node nodeOf(AbstractNodeModel model) {
        return model instanceof ICustomNodeModel cnm ? cnm.getNode() : null;
    }

    @Nullable
    protected static Node nodeOf(PortModel port) {
        return port.getNodeModel() instanceof AbstractNodeModel a ? nodeOf(a) : null;
    }

    @Nullable
    private static AbstractNodeModel ownerOf(PortModel port) {
        return port.getNodeModel() instanceof AbstractNodeModel owner ? owner : null;
    }

    @Nullable
    protected static Object readConstant(PortModel inputPort) {
        try {
            return inputPort.tryGetValue(Object.class).result().orElse(null);
        } catch (RuntimeException e) {
            return null;
        }
    }
}
