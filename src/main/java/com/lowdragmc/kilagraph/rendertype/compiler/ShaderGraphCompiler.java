package com.lowdragmc.kilagraph.rendertype.compiler;

import com.lowdragmc.kilagraph.Kilagraph;
import com.lowdragmc.kilagraph.rendertype.RenderTypeGraph;
import com.lowdragmc.kilagraph.rendertype.RenderTypeGraphTypes;
import com.lowdragmc.kilagraph.rendertype.format.KGVertexElement;
import com.lowdragmc.kilagraph.rendertype.format.KGVertexElements;
import com.lowdragmc.kilagraph.rendertype.runtime.KGEngineUniforms;
import com.lowdragmc.kilagraph.rendertype.runtime.KGFogUniforms;
import com.lowdragmc.kilagraph.rendertype.runtime.KGTransformUniforms;
import com.lowdragmc.kilagraph.rendertype.runtime.ShaderUniformBlock;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.node.IVariableNode;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.node.Node;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.variable.IVariable;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.graph.CustomGraphModelImpl;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.variable.ModifierFlags;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.variable.VariableDeclarationModelBase;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.variable.VariableScope;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.AbstractNodeModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.BlockNodeModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.ContextNodeModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.ICustomNodeModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.NodeModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.PortModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.SubgraphNodeModel;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.UnaryOperator;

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

    /** Every stage is compiled to SPIR-V (shaderc) on both backends; explicit varying locations on GLSL 330 need
     *  separate shader objects, as in Minecraft's own shaders. */
    private static final String GLSL_PRELUDE = "#version 330\n#extension GL_ARB_separate_shader_objects : require\n";

    /** Per-stage emission state. */
    private static final class StageScope {
        final String tempPrefix;
        final StringBuilder body = new StringBuilder();
        final Set<String> includes = new LinkedHashSet<>();
        /** Global-scope helper function definitions for this stage, keyed by function name (first
         *  registration wins, so a same-named helper can't be redefined) and emitted in insertion order
         *  (a dependency registered first is declared first) before main(). */
        final Map<String, String> functions = new LinkedHashMap<>();
        final Map<PortModel, ShaderExpr> cache = new IdentityHashMap<>();
        final Set<AbstractNodeModel> visiting = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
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
    /** Minecraft builtin UBOs the generated GLSL actually references — nothing else. A block a consumer
     *  binds unconditionally belongs on that consumer's pipeline, not here: {@code RenderTypeFactory} adds
     *  {@code DynamicTransforms} itself because the vanilla draw path always binds it. Putting it here
     *  instead made every consumer that drives its OWN draw (Photon's fullscreen post-effect passes bind
     *  nothing of Minecraft's) declare a uniform it never fills, which Minecraft rejects at draw. */
    private final Set<String> builtinUbos = new LinkedHashSet<>();
    /** name -> type of varyings already built in the vertex shader. */
    private final Map<String, GlslType> varyings = new java.util.LinkedHashMap<>();
    /** Varyings declared {@code flat} regardless of type (per-instance data). */
    private final Set<String> flatVaryings = new java.util.HashSet<>();
    /** Per-instance attributes read through Instance Data nodes, by name (sorted, so the layout is stable). */
    private final Map<String, InstanceAttribute> instanceAttributes = new java.util.TreeMap<>();
    /** An Instance Data node was read while building the injection snippet — the graph can't be injected. */
    private boolean instanceDataRead;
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
    /** The EXPOSED variables the host reads its own way ({@link #exposedVariable}), by declaration uid; in
     *  {@link #injection} mode, only the ones the material block has no field for. */
    private final Set<UUID> hostedVariables = new LinkedHashSet<>();
    /** All GLSL identifiers already handed out to variables/constants, to keep them unique. */
    private final Set<String> usedVariableNames = new LinkedHashSet<>();
    /** Attribute names a node/block default referenced that aren't in the active vertex format (a safe
     *  constant was substituted) — surfaced as editor warnings so the user knows a default degraded. */
    private final Set<String> missingAttributes = new LinkedHashSet<>();
    /** Whether a tangent basis fell back to the normal-only approximation (no uv to anchor it, so it is
     *  useless for normal maps) — surfaced as an editor warning. See {@link #tangentBasis(String)}. */
    private boolean tangentBasisDegraded;

    /** Sampler name for an unconnected Sampler2D fallback — bound to the MC missing-texture. */
    public static final String MISSING_SAMPLER = "kg_MissingSampler";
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
    /** Injection mode ({@link #buildInjectionSnippet()}): compile the fragment surface into a
     *  {@code kg_surface(vec2 kg_uv)} function for an Iris shaderpack program. Implies {@link #preview}
     *  (varyings degrade to preview defaults), but the primary mesh uv resolves to the function parameter
     *  {@code kg_uv} rather than the preview quad's {@code vUv}. */
    private boolean injection;
    /** Editor whole-graph preview ({@code ShaderPreviewTool}): compiles the real graph, but screen-space
     *  defaults (see {@link #screenUv()}) map the whole capture onto the preview geometry rather than the
     *  panel's screen sub-rect, so the preview shows the entire scene. In-world rendering is unaffected. */
    private boolean editorPreview;
    /** Set in injection mode when a node read the mesh normal ({@link #meshNormal()} → the
     *  {@code kg_normalView} global {@code IrisShaderInjector} fills from the pack's own {@code normal}
     *  varying). viewDir/position/screen need only {@code gl_FragCoord} + our UBOs (see the reconstruction
     *  helpers around {@code reconstructedViewPos()}); the vsh injection is limited to the
     *  attribute read-hijack and adds no varyings (see {@link InjectionSnippet#usesGeometry()}). */
    private boolean usesGeometryVarying;
    /** Vertex-injection mode (inside {@link #buildInjectionSnippet()}): compiling the vertex blocks'
     *  Position/Normal expressions into the body of a {@code kg_vpos_<id>(vec3 kg_pos, vec3 kg_n)} /
     *  {@code kg_vnormal_<id>(...)} function for an Iris shaderpack's <b>vertex</b> shader. The mesh
     *  position/normal resolve to the function parameters ({@code kg_pos}/{@code kg_n} — the pack's own
     *  {@code iris_Position}/{@code iris_Normal}); fragment-only reconstructions ({@code gl_FragCoord})
     *  are never legal here and the injection-mode helpers branch accordingly. */
    private boolean injectionVertex;
    /** GLSL name of the vertex stage's displaced model position ({@code kg_vertexPos}) when a driven
     *  Position block replaced the mesh position — {@link #modelPosition()} then returns it, so
     *  gl_Position, the fog distances, {@code kg_modelPos} and the view direction all follow. Null =
     *  identity (the block is absent/unconnected) and the emitted GLSL is byte-identical to before. */
    @Nullable private String displacedPosition;
    /** GLSL name of the displaced model normal ({@code kg_vertexNormal}); see {@link #modelNormal()}. */
    @Nullable private String displacedNormal;
    /** KilaGraph-managed UBOs any node referenced (engine globals, transforms, or a mod's own block).
     *  Each is declared in the GLSL + bound on the pipeline + uploaded each frame — the single, generic
     *  extension point that replaced per-block {@code usesX} flags. */
    private final Set<com.lowdragmc.kilagraph.rendertype.runtime.ShaderUniformBlock> uniformBlocks = new LinkedHashSet<>();
    /** Stage-affinity violations found during traversal, keyed by node uid (first conflict per node). */
    private final Map<UUID, StageError> stageErrors = new LinkedHashMap<>();
    /**
     * Active subgraph-inlining bindings: one frame per nested {@link SubgraphNodeModel} we're inside,
     * mapping an inner READ-variable's declaration uid → the outer input expression bound to it.
     * The {@link IVariableNode} branch consults this so an inner READ variable resolves to its caller's
     * argument instead of the top-level const/uniform path.
     */
    private final Deque<Map<UUID, ShaderExpr>> bindingStack = new ArrayDeque<>();

    /** Fixed render state for per-node previews: opaque, depth-tested, no cull (so the quad always shows). */
    public static final RenderTypeGraph.Settings PREVIEW_SETTINGS = new RenderTypeGraph.Settings(
            // Includes Normal so node previews carry a real surface normal (the preview meshes supply it),
            // letting Fresnel / normal nodes read real geometry like Unity — see meshNormal()'s preview branch.
            com.lowdragmc.kilagraph.rendertype.format.VertexFormatPresets.POSITION_COLOR_TEX_NORMAL,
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

    public CompiledShaderGraph compile() {
        ContextNodeModel vertexStage = asContext(graph.getVertexStageModel(), "vertex");
        ContextNodeModel fragmentStage = asContext(graph.getFragmentStageModel(), "fragment");

        // 0) Vertex model outputs (the Unity-like Position/Normal blocks) — MUST run before the fragment
        //    pass: it sets displacedPosition/displacedNormal, and the fragment pass lazily emits varying
        //    assignments (kg_modelPos, kg_worldViewDir, fog distances, kg_objectNormal/kg_worldNormal)
        //    whose vsh defaults go through modelPosition()/modelNormal() and must see the displaced refs.
        //    The refs are set only AFTER both blocks emitted, so f_position and f_normal both read the
        //    ORIGINAL mesh inputs. Skipped entirely when the advanced glPosition block is present (its
        //    clip-space output owns the vertex stage; model-space blocks would be ambiguous under it).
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
            Kilagraph.LOGGER.warn("[KilaGraph] graph has both the advanced glPosition block and the "
                    + "model-space Position/Normal blocks — glPosition wins; Position/Normal are ignored.");
        }

        // 1) Fragment stage: pull from each fragment semantic block. This lazily builds the
        //    varyings it depends on in the vertex scope.
        current = fragment;
        FragmentOutputs out = new FragmentOutputs();
        for (BlockNodeModel block : fragmentStage.getBlocks()) {
            Node node = nodeOf(block);
            if (node instanceof IFragmentOutputBlock fb) {
                var ctx = new ShaderCompileContext(this, block);
                fb.emitFragment(ctx, out);
            }
        }

        // 2) Vertex position (gl_Position).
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
            // No explicit glPosition block — the normal path since the Unity-like blocks replaced glPosition
            // as the default.
            position = defaultClipPosition();
        }
        line("gl_Position = " + position.code() + ";");

        String vsh = assembleVertex();
        String fsh = assembleFragment(out, false);
        String shaderpackFsh = assembleFragment(out, true);
        // Also compile an Iris-injection snippet (a fresh compiler, fragment-only, injection mode) so a
        // material drawn under a shaderpack can run its real surface shading inside the pack's gbuffers
        // program. Skipped for the editor whole-graph preview (rendered in GUI/PIP, which Iris never
        // overrides — so it must not register / trigger Iris reloads). Optional: a failure here never
        // breaks the (non-Iris) material. Deliberately built even when Iris is absent: it is pure string
        // work (no GL, no Iris classes) on the rare compile path, keeps the compiled artifact identical
        // across environments, and stays assertable in headless GameTests — every Iris RUNTIME effect
        // (surface registration, pack reloads, per-draw binds) is gated on IrisCompat.ENABLED instead.
        InjectionSnippet injectionSnippet = null;
        if (!editorPreview) {
            try {
                // Pass THIS compile's finished layout so the snippet's KG_Material declaration matches the
                // buffer the material will bind (full field list — see buildInjectionSnippet's javadoc).
                // The base compiler, not the host's: a pack program has none of the host's inputs, so hosted
                // variables compile to their default there. One hosted in a single stage still has a field.
                ShaderGraphCompiler injector = new ShaderGraphCompiler(graph);
                injector.hostedVariables.addAll(hostedVariables);
                injector.hostedVariables.removeAll(variableNames.keySet());
                injectionSnippet = injector.buildInjectionSnippet(layout);
            } catch (RuntimeException e) {
                // Not injection-compatible (or a transient model issue) — fall back to passthrough under Iris.
                Kilagraph.LOGGER.warn("[KilaGraph][Iris] injection snippet compile failed -> passthrough", e);
            }
        }
        return new CompiledShaderGraph(vsh, fsh, layout, new ArrayList<>(builtinUbos), new ArrayList<>(uniformBlocks),
                new ArrayList<>(stageErrors.values()), graph.getSettings(),
                new LinkedHashMap<>(uniformDefaults), new LinkedHashMap<>(samplerDefaults),
                new LinkedHashMap<>(variableUniformFields), new LinkedHashMap<>(variableSamplerNames),
                usesOverlay, usesLightmap, usesSceneColor, usesSceneDepth,
                out.alphaDiscardCutoff != null, new ArrayList<>(missingAttributes),
                tangentBasisDegraded, injectionSnippet, new ArrayList<>(instanceAttributes.values()),
                out.colorTargets.values().stream().map(FragmentOutputs.ColorTargetWrite::target).toList(),
                shaderpackFsh);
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
        // The preview vsh provides Position + UV0 and passes uv through as vUv. Both blocks are imported
        // by assemblePreviewVertex() unconditionally (`ProjMat * ModelViewMat`), so both are registered
        // here — a builtin the GLSL declares but the pipeline doesn't is left at binding 0 by GlProgram
        // (DynamicTransforms is not in its BUILT_IN_UNIFORMS self-heal set), i.e. silent garbage.
        builtinUbos.add("Projection");
        builtinUbos.add("DynamicTransforms");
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
        // Node previews render in the editor GUI (offscreen PIP), which Iris never overrides — no injection.
        return new CompiledShaderGraph(vsh, fsh, layout, new ArrayList<>(builtinUbos), new ArrayList<>(uniformBlocks),
                new ArrayList<>(stageErrors.values()), PREVIEW_SETTINGS,
                new LinkedHashMap<>(uniformDefaults), new LinkedHashMap<>(samplerDefaults),
                new LinkedHashMap<>(variableUniformFields), new LinkedHashMap<>(variableSamplerNames),
                usesOverlay, usesLightmap, usesSceneColor, usesSceneDepth,
                false, new ArrayList<>(missingAttributes),
                tangentBasisDegraded, null, List.of(), List.of(), null);
    }

    /**
     * Compile the fragment surface into an {@link InjectionSnippet} for an Iris shaderpack's shared gbuffers
     * program (see {@code IrisShaderInjector}). Runs only the fragment stage (no {@code gl_Position}) in
     * injection mode: mesh uv resolves to the {@code kg_surface(vec2 kg_uv)} parameter and vertex varyings
     * degrade to preview defaults, so the body references only the {@code KG_Material} UBO, the graph's own
     * samplers, and KilaGraph-managed UBOs — all bound onto the shaderpack program at draw.
     *
     * <p>Returns {@code null} when the graph is not injection-compatible: its fragment needs a Minecraft
     * engine include ({@code #include}, i.e. Fog/Lighting/Projection) or the captured scene
     * ({@code KG_SceneColor/Depth}), or a stage-affinity error was found. Such a material falls back to the
     * M0 passthrough under Iris. Call on a fresh compiler instance (it mutates stage scope state).</p>
     */
    @Nullable
    public InjectionSnippet buildInjectionSnippet() {
        return buildInjectionSnippet(null);
    }

    /**
     * @param fullLayout the MAIN compile's complete material layout, when available. The snippet's
     *                   {@code KG_Material} declaration must use the <b>full</b> field list: the material
     *                   binds the main compile's buffer, and an injection-neutralized branch (e.g. ApplyFog's
     *                   passthrough) may skip pulls of EXPOSED fields the vanilla fragment registers — a
     *                   fields-subset declaration would then read the wrong bytes (offset mismatch). A field
     *                   the injection path pulls that the main layout somehow lacks would reference an
     *                   undeclared name and be caught by the GL validation (→ passthrough), never corrupt.
     */
    @Nullable
    public InjectionSnippet buildInjectionSnippet(@Nullable MaterialUniformLayout fullLayout) {
        injection = true;
        preview = true; // reuse varying substitution (vertexColor->white, normal->+Y, viewDir->+Z, ...)
        current = fragment;
        ContextNodeModel fragmentStage = asContext(graph.getFragmentStageModel(), "fragment");
        FragmentOutputs out = new FragmentOutputs();
        for (BlockNodeModel block : fragmentStage.getBlocks()) {
            Node node = nodeOf(block);
            if (node instanceof IFragmentOutputBlock fb) {
                var ctx = new ShaderCompileContext(this, block);
                fb.emitFragment(ctx, out);
            }
        }
        // Unsupported subset: a Minecraft engine include (Fog/Lighting/...) can't be satisfied inside the
        // shaderpack program; a stage error means the GLSL references unavailable data. (Scene Color/Depth
        // ARE supported: depth reads Iris's depthtex1, colour reads the KG_SceneColor capture bound at draw.)
        if (!out.colorTargets.isEmpty()) {
            Kilagraph.LOGGER.info("[KilaGraph][Iris] injection snippet rejected: the graph writes extra colour targets");
            return null;
        }
        if (!fragment.includes.isEmpty() || !stageErrors.isEmpty()) {
            // Name the culprit — pairs with IrisSurfaceRegistry's "no injection snippet -> passthrough" line
            // (which only knows the hash). An include here means some node used a #include-backed
            // Minecraft uniform in the fragment; the include id tells WHICH node family to make injectable.
            Kilagraph.LOGGER.info("[KilaGraph][Iris] injection snippet rejected: fragment includes={}, stageErrors={}",
                    fragment.includes, stageErrors.values());
            return null;
        }

        // Vertex sub-compile: the Position/Normal blocks' expressions for the pack vsh's kg_vpos_<id>/
        // kg_vnormal_<id> functions (mesh position/normal -> the kg_pos/kg_n parameters, see the
        // injectionVertex branches). Runs on THIS compiler instance and BEFORE the decls assembly below,
        // so vertex-registered UBOs/samplers/EXPOSED fields flow into the one shared snippet — the
        // material's injection-only binding then covers them with zero extra plumbing. A rejected vertex
        // part degrades to fragment-only (shading survives, displacement dropped) and rolls its
        // registrations back.
        VertexSnippetParts vparts = buildVertexSnippetParts();
        if (instanceDataRead) {
            Kilagraph.LOGGER.info("[KilaGraph][Iris] injection snippet rejected: the graph reads per-instance data");
            return null;
        }

        // The block declaration must mirror the buffer that will actually be bound — the MAIN compile's
        // full layout (see the fullLayout javadoc). Sampler declarations stay the snippet's own set (a
        // main-only sampler would just be inactive, and Sampler1/2 must never leak into the snippet).
        MaterialUniformLayout blockLayout = fullLayout != null ? fullLayout : layout;
        List<String> decls = new ArrayList<>();
        // the pack's fragment and vertex sources share this list
        if (blockLayout.hasGradientField() || fragment.usesGradient || vertex.usesGradient) decls.add(GradientGlsl.STRUCT);
        if (blockLayout.hasCurveField() || fragment.usesCurve || vertex.usesCurve) decls.add(CurveGlsl.STRUCT);
        if (!blockLayout.isEmpty()) decls.add(blockLayout.blockGlsl());
        for (String s : layout.samplers()) decls.add("uniform sampler2D " + s + ";");
        uniformBlocks.stream()
                .sorted(java.util.Comparator.comparing(ShaderUniformBlock::uboName))
                .forEach(b -> decls.add(b.declareGlsl()));

        StringBuilder body = new StringBuilder(fragment.body);
        // LabPBR emission (_s.a) is a scalar glow intensity (glow colour = albedo). The dedicated float
        // Emissiveness block drives it directly; else we fall back to the max channel of the vec3 Emission
        // colour block (hoisted so the struct arg references it once). (Under a shaderpack the pack does its
        // own alpha test, so the M1 alpha-discard is intentionally dropped here.)
        String emissionArg = "0.0";
        if (out.emissiveness != null) {
            emissionArg = out.emissiveness.code();
        } else if (out.emission != null) {
            String e = out.emission.code();
            body.append("    float kg_emission_i = max(max((").append(e).append(").r, (")
                    .append(e).append(").g), (").append(e).append(").b);\n");
            emissionArg = "kg_emission_i";
        }
        String args = String.join(", ",
                out.baseColor != null ? out.baseColor.code() : "vec3(1.0)",                 // albedo
                out.alpha != null ? out.alpha.code() : "1.0",                               // alpha
                out.normalTS != null ? out.normalTS.code() : "vec3(0.0, 0.0, 1.0)",         // normalTS
                out.smoothness != null ? out.smoothness.code() : "0.0",                     // smoothness
                out.metallic != null ? out.metallic.code() : "0.0",                         // metallic
                emissionArg,                                                                // emission
                out.ao != null ? out.ao.code() : "1.0",                                     // ao
                out.height != null ? out.height.code() : "1.0",                             // height
                out.porosity != null ? out.porosity.code() : "0.0",                         // porosity
                out.sss != null ? out.sss.code() : "0.0");                                  // sss
        // Structural gate against "broken but accepted" snippets: injection implies preview, so a node
        // that hand-rolls an isPreview() branch (instead of the injection-aware helpers) can leak a
        // preview-quad varying (vNormal/vPos/vUv) or a pipeline-only sampler (Sampler1/Sampler2) into the
        // snippet WITHOUT tripping the include/stage-error guard — undefined identifiers in the pack
        // program. Catch them here (works headless too); the GL whole-source self-check stays the last line.
        String assembled = String.join("\n", decls) + "\n"
                + String.join("\n", fragment.functions.values()) + "\n" + body + "\n" + args;
        var leak = INJECTION_BLACKLIST.matcher(assembled);
        if (leak.find()) {
            Kilagraph.LOGGER.warn("[KilaGraph][Iris] injection snippet rejected: references the "
                    + "pipeline/preview-only identifier '{}' — some node's compile() must branch on "
                    + "isInjection() before isPreview() (or use the injection-aware ctx helpers).", leak.group());
            return null;
        }
        return new InjectionSnippet(decls, new ArrayList<>(fragment.functions.values()),
                body.toString(), args, usesGeometryVarying, usesSceneDepth,
                new ArrayList<>(uniformBlocks), new LinkedHashMap<>(samplerDefaults),
                vparts.positionBody, vparts.positionExpr, vparts.normalBody, vparts.normalExpr,
                vparts.functions, vparts.legacy);
    }

    /** The vertex half of an injection snippet (see {@link #buildVertexSnippetParts()}). */
    private record VertexSnippetParts(@Nullable String positionBody, @Nullable String positionExpr,
                                      @Nullable String normalBody, @Nullable String normalExpr,
                                      List<String> functions, boolean legacy) {
        static final VertexSnippetParts NONE = new VertexSnippetParts(null, null, null, null, List.of(), false);
    }

    /**
     * Compile the driven Position/Normal blocks in <em>vertex-injection</em> mode into the pieces of the
     * pack-vsh functions {@code kg_vpos_<id>(vec3 kg_pos, vec3 kg_n)} / {@code kg_vnormal_<id>(...)}.
     * Unconnected blocks (the default graph) produce nothing — the injector then leaves pack vertex
     * sources completely untouched. The advanced glPosition block is vanilla-only: no vertex parts, the
     * registry logs the degrade. Rejection (an include or a fragment-only identifier leaking in) drops
     * only the vertex parts and rolls back their UBO/sampler registrations — fragment shading survives.
     */
    private VertexSnippetParts buildVertexSnippetParts() {
        ContextNodeModel vertexStage = asContext(graph.getVertexStageModel(), "vertex");
        boolean legacy = vertexStage.getBlocks().stream()
                .anyMatch(b -> nodeOf(b) instanceof IVertexPositionBlock);
        if (legacy) return new VertexSnippetParts(null, null, null, null, List.of(), true);

        var blocksBefore = new LinkedHashSet<>(uniformBlocks);
        var samplersBefore = new LinkedHashMap<>(samplerDefaults);
        String positionBody = null, positionExpr = null, normalBody = null, normalExpr = null;
        injectionVertex = true;
        StageScope saved = current;
        current = vertex;
        try {
            for (BlockNodeModel block : vertexStage.getBlocks()) {
                Node node = nodeOf(block);
                if (!(node instanceof IVertexOutputBlock vb)) continue;
                // Each block compiles into its own function body: memoized temps must not leak across
                // (they live in different GLSL functions), so the cache resets per block.
                vertex.cache.clear();
                int mark = vertex.body.length();
                VertexOutputs vout = new VertexOutputs();
                vb.emitVertex(new ShaderCompileContext(this, block), vout);
                if (vout.position != null) {
                    positionExpr = convert(vout.position, GlslType.VEC3).code();
                    positionBody = vertex.body.substring(mark);
                }
                if (vout.normal != null) {
                    normalExpr = convert(vout.normal, GlslType.VEC3).code();
                    normalBody = vertex.body.substring(mark);
                }
            }
        } finally {
            injectionVertex = false;
            current = saved;
        }
        if (positionExpr == null && normalExpr == null) return VertexSnippetParts.NONE;

        List<String> functions = new ArrayList<>(vertex.functions.values());
        String assembled = String.join("\n", functions) + "\n"
                + (positionBody != null ? positionBody : "") + "\n" + (positionExpr != null ? positionExpr : "")
                + "\n" + (normalBody != null ? normalBody : "") + "\n" + (normalExpr != null ? normalExpr : "");
        String reason = null;
        if (!vertex.includes.isEmpty()) {
            reason = "vertex includes=" + vertex.includes;
        } else {
            var leak = VERTEX_INJECTION_BLACKLIST.matcher(assembled);
            if (leak.find()) reason = "fragment/preview-only identifier '" + leak.group() + "'";
        }
        if (reason != null) {
            // Degrade to fragment-only: the pack renders the surface undisplaced. Roll back UBO/sampler
            // registrations the dropped vertex part made, so the material doesn't bind dead dependencies.
            Kilagraph.LOGGER.info("[KilaGraph][Iris] vertex displacement not injectable ({}) — "
                    + "fragment shading keeps working; the shaderpack applies its standard transform.", reason);
            uniformBlocks.clear();
            uniformBlocks.addAll(blocksBefore);
            samplerDefaults.clear();
            samplerDefaults.putAll(samplersBefore);
            return VertexSnippetParts.NONE;
        }
        return new VertexSnippetParts(positionBody, positionExpr, normalBody, normalExpr, functions, false);
    }

    /** Identifiers that exist only in the preview quad vsh ({@code vNormal/vPos/vUv}) or the vanilla
     *  pipeline's special samplers ({@code Sampler1/Sampler2}) — never valid inside an injected shaderpack
     *  program. Word-bounded so GLSL's lowercase {@code sampler2D} type never matches. */
    private static final java.util.regex.Pattern INJECTION_BLACKLIST =
            java.util.regex.Pattern.compile("\\b(?:vNormal|vPos|vUv|Sampler1|Sampler2)\\b");

    /** The vertex-snippet variant of {@link #INJECTION_BLACKLIST}: additionally, nothing of the FRAGMENT
     *  injection machinery may leak into a pack vsh — {@code kg_uv} (the kg_surface parameter),
     *  {@code gl_FragCoord}, the {@code kg_recon_*} reconstruction helpers, the {@code kg_normalView}
     *  global — nor bare Minecraft attribute/uniform names (undefined in the pack's flattened vsh; the
     *  lookbehind spares our own {@code kg_transforms.ModelViewMat}-style accessors). */
    private static final java.util.regex.Pattern VERTEX_INJECTION_BLACKLIST =
            java.util.regex.Pattern.compile("\\b(?:vNormal|vPos|vUv|kg_uv|gl_FragCoord|kg_recon_\\w+|kg_normalView"
                    + "|Sampler1|Sampler2)\\b"
                    + "|(?<![\\w.])(?:Position|Normal|Color|UV0|UV1|UV2|ModelOffset|ProjMat|ModelViewMat)\\b");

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
        // Vertex-injection: kg_uv is the FRAGMENT kg_surface parameter and must never leak into the
        // vertex snippet (a pack vsh has no such name) — a uv-driven value degrades to a constant there.
        if ("uv0".equals(varyingName)) {
            return new ShaderExpr(injectionVertex ? "vec2(0.0)" : injection ? "kg_uv" : "vUv", GlslType.VEC2);
        }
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
        // Injection: UV0 is the FRAGMENT kg_surface() function parameter (kg_uv) — in the VERTEX snippet
        // that name doesn't exist, so a uv-driven displacement degrades to a constant (like preview UV1/2).
        // Preview: the quad's gradient uv.
        ShaderExpr quadUv = new ShaderExpr(injectionVertex ? "vec2(0.0)" : injection ? "kg_uv" : "vUv", GlslType.VEC2);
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
                    useBuiltinUbo("Lighting");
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
                    addInclude("minecraft:sample_lightmap.glsl");
                    layout.addSampler("Sampler2"); // declare `uniform sampler2D Sampler2`
                    usesLightmap = true;           // bind the vanilla lightmap, skip the placeholder
                    return new ShaderExpr(color.code() + " * sample_lightmap(Sampler2, "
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
        if (injection) return injectionNormal();
        return varyingInput("kg_worldNormal", GlslType.VEC3,
                () -> {
                    addInclude("minecraft:dynamictransforms.glsl"); // ModelViewMat
                    // modelNormal(): a driven Normal block feeds the world normal (Fresnel etc.) too.
                    ShaderExpr n = modelNormal();
                    ShaderExpr iView = transformField("IViewMat", GlslType.MAT4); // view -> world (rotation)
                    return new ShaderExpr("normalize(mat3(" + iView.code() + ") * mat3(ModelViewMat) * "
                            + n.code() + ")", GlslType.VEC3);
                },
                // The preview mesh's own (object-space) normal, interpolated — the preview camera looks down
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
        if (injection) return injectionViewDir();
        return varyingInput("kg_worldViewDir", GlslType.VEC3,
                () -> {
                    ShaderExpr iView = transformField("IViewMat", GlslType.MAT4); // view -> world (rotation)
                    String viewPos = "(ModelViewMat * vec4(" + modelPosition().code() + ", 1.0)).xyz";
                    return new ShaderExpr("normalize(mat3(" + iView.code() + ") * (-" + viewPos + "))",
                            GlslType.VEC3);
                },
                // Preview: +Z (looking straight at the quad).
                new ShaderExpr("vec3(0.0, 0.0, 1.0)", GlslType.VEC3));
    }

    /**
     * The interpolated <b>model-space</b> vertex position {@code (Position + ModelOffset)}, routed through
     * the {@code kg_modelPos} varying — the default fallback for an unconnected {@code position}/{@code coords}
     * port. Fragment-safe (vsh writes it, fsh reads the interpolated value). Wire a Transform node for world
     * space. Preview: {@code vec3(0.0)}.
     */
    protected ShaderExpr meshPosition() {
        if (injection) return injectionWorldPos();
        return varyingInput("kg_modelPos", GlslType.VEC3, this::modelPosition,
                new ShaderExpr("vec3(0.0)", GlslType.VEC3)); // preview: 0
    }

    // ---- Injection-mode fragment reconstruction (see IrisShaderInjector) --------------------------------
    // Under a shaderpack the fragment side never relies on the pack's vertex shader (the vsh injection is
    // limited to the iris_Position/iris_Normal read-hijack — it adds no varyings, and any undefined
    // reference there would disable the whole pack). The geometry/screen inputs are reconstructed in the fragment from gl_FragCoord and
    // KilaGraph's own bound UBOs (KG_Globals.ScreenSize + KG_Transforms.IProjMat/IViewMat) — names we control,
    // so this can never break a pack. Only the smooth surface normal needs the pack: the injector fills a
    // kg_normalView global from the pack's own view-space normal varying when it can detect one. All outputs
    // are world-space, matching the non-injection meshNormal/meshViewDir so previews and in-world agree.

    /** The framebuffer size ({@code kg_globals.ScreenSize}) from our own KG_Globals UBO — bound on both the
     *  vanilla pipeline and the injected shaderpack program, so screen-space nodes work in both without a
     *  Minecraft include (which would make a graph non-injectable). */
    protected ShaderExpr screenSize() {
        useUniformBlock(KGEngineUniforms.BLOCK);
        return new ShaderExpr(KGEngineUniforms.screenSizeAccessor(), GlslType.VEC2);
    }

    /** Injection-only: the reconstructed <b>view-space</b> position of this fragment (see the private helper);
     *  {@code -viewPos} is the surface&rarr;camera direction with length = distance. Used by ViewDirection. */
    protected ShaderExpr reconstructedViewPos() {
        return injectionViewPos();
    }

    /** View-space position of this fragment from {@code gl_FragCoord} + {@code IProjMat} + {@code ScreenSize}.
     *  Vertex-injection: the vertex's own view position from the {@code kg_pos} parameter instead —
     *  {@code gl_FragCoord} doesn't exist (and reconstruction isn't needed) in a vertex shader. */
    private ShaderExpr injectionViewPos() {
        if (injectionVertex) {
            useUniformBlock(KGTransformUniforms.BLOCK);
            return new ShaderExpr("(" + KGTransformUniforms.accessor("ModelViewMat")
                    + " * vec4(kg_pos, 1.0)).xyz", GlslType.VEC3);
        }
        useUniformBlock(KGEngineUniforms.BLOCK);      // ScreenSize
        useUniformBlock(KGTransformUniforms.BLOCK);   // IProjMat (clip -> view) + DepthZRemap
        // gl_FragCoord.z is a window depth; DepthZRemap maps it to clip z.
        String zRemap = KGTransformUniforms.accessor("DepthZRemap");
        addFunction("kg_recon_viewPos",
                "vec3 kg_recon_viewPos() {\n"
              + "    vec2 kg_ndc = gl_FragCoord.xy / " + KGEngineUniforms.screenSizeAccessor() + " * 2.0 - 1.0;\n"
              + "    vec4 kg_vp = " + KGTransformUniforms.accessor("IProjMat")
                    + " * vec4(kg_ndc, gl_FragCoord.z * " + zRemap + ".x + " + zRemap + ".y, 1.0);\n"
              + "    return kg_vp.xyz / kg_vp.w;\n}\n");
        return new ShaderExpr("kg_recon_viewPos()", GlslType.VEC3);
    }

    /** World-space surface normal: the pack's own view-space normal ({@code kg_normalView}, filled by the
     *  injector) rotated into world via {@code IViewMat}. */
    private ShaderExpr injectionNormal() {
        if (injectionVertex) {
            // Vertex-injection: the pack vsh's own normal attribute (the kg_n parameter), rotated
            // object->world with our KG_Transforms mirrors — the same math as the vanilla kg_worldNormal
            // varying, so previews / vanilla / injected all agree. No kg_normalView machinery needed.
            useUniformBlock(KGTransformUniforms.BLOCK);
            return new ShaderExpr("normalize(mat3(" + KGTransformUniforms.accessor("IViewMat")
                    + ") * mat3(" + KGTransformUniforms.accessor("ModelViewMat") + ") * kg_n)", GlslType.VEC3);
        }
        usesGeometryVarying = true; // the injector must declare + fill the kg_normalView global
        useUniformBlock(KGTransformUniforms.BLOCK);
        addFunction("kg_recon_normal",
                "vec3 kg_recon_normal() { return normalize(mat3("
                        + KGTransformUniforms.accessor("IViewMat") + ") * kg_normalView); }\n");
        return new ShaderExpr("kg_recon_normal()", GlslType.VEC3);
    }

    /** World-space surface&rarr;camera view direction from the reconstructed view position. */
    private ShaderExpr injectionViewDir() {
        if (injectionVertex) {
            ShaderExpr viewPos = injectionViewPos(); // kg_pos-based; registers KG_Transforms
            return new ShaderExpr("normalize(mat3(" + KGTransformUniforms.accessor("IViewMat")
                    + ") * (-" + viewPos.code() + "))", GlslType.VEC3);
        }
        injectionViewPos();
        addFunction("kg_recon_viewDir",
                "vec3 kg_recon_viewDir() { return normalize(mat3("
                        + KGTransformUniforms.accessor("IViewMat") + ") * (-kg_recon_viewPos())); }\n");
        return new ShaderExpr("kg_recon_viewDir()", GlslType.VEC3);
    }

    /** Camera-relative world position from the reconstructed view position ({@code IViewMat} is rotation-only,
     *  so this is world-space relative to the camera — good enough for world-ish position effects). */
    private ShaderExpr injectionWorldPos() {
        if (injectionVertex) {
            // The vertex's own model position (matching meshPosition()'s model-space semantics better
            // than the fragment path's camera-relative reconstruction can).
            return new ShaderExpr("kg_pos", GlslType.VEC3);
        }
        injectionViewPos();
        addFunction("kg_recon_worldPos",
                "vec3 kg_recon_worldPos() { return mat3("
                        + KGTransformUniforms.accessor("IViewMat") + ") * kg_recon_viewPos(); }\n");
        return new ShaderExpr("kg_recon_worldPos()", GlslType.VEC3);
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
                    return new ShaderExpr("fog_spherical_distance(" + modelPosition().code() + ")", GlslType.FLOAT);
                },
                new ShaderExpr("0.0", GlslType.FLOAT));
    }

    /** The interpolated {@code cylindricalVertexDistance} varying (vanilla's cylindrical fog distance). See
     *  {@link #sphericalVertexDistance()}. */
    protected ShaderExpr cylindricalVertexDistance() {
        return varyingInput("cylindricalVertexDistance", GlslType.FLOAT,
                () -> {
                    addInclude("minecraft:fog.glsl");
                    return new ShaderExpr("fog_cylindrical_distance(" + modelPosition().code() + ")", GlslType.FLOAT);
                },
                new ShaderExpr("0.0", GlslType.FLOAT));
    }

    /** A vanilla fog parameter (e.g. {@code FogColor}, {@code FogEnvironmentalStart}) from the
     *  {@code KG_Fog} slice-view of Minecraft's own Fog buffer (see {@code KGFogUniforms} — identical
     *  values, no {@code #include}, so fog-reading graphs stay injectable under a shaderpack). */
    ShaderExpr fogField(String name, GlslType type) {
        useUniformBlock(KGFogUniforms.BLOCK);
        return new ShaderExpr(KGFogUniforms.accessor(name), type);
    }

    /**
     * The model-space vertex position Minecraft actually transforms: {@code Position + ModelOffset}. The
     * offset is a per-draw {@code DynamicTransforms} uniform — zero unless set, but block/terrain rendering
     * sets it to the section offset (see vanilla {@code block.vsh}). Including it matches vanilla and is
     * harmless when unused, so it's the correct default for {@code gl_Position} and fog distances. Adds the
     * {@code dynamictransforms.glsl} import to the current (vertex) stage.
     */
    protected ShaderExpr modelPosition() {
        // Vertex-injection: the position is the kg_vpos/kg_vnormal function parameter — the pack's own
        // iris_Position attribute (its ModelOffset equivalent stays outside f, added by the pack's chain).
        if (injectionVertex) return new ShaderExpr("kg_pos", GlslType.VEC3);
        if (preview && !injection) return new ShaderExpr("vPos", GlslType.VEC3);
        addInclude("minecraft:dynamictransforms.glsl");
        // A driven Position block replaces the mesh position for the WHOLE vsh — gl_Position, the fog
        // distances, kg_modelPos and the view direction all read this single seam.
        if (displacedPosition != null) return new ShaderExpr(displacedPosition, GlslType.VEC3);
        return new ShaderExpr("(" + attributeRef(KGVertexElements.POSITION) + " + ModelOffset)", GlslType.VEC3);
    }

    /** Whether a driven Position block replaced the mesh position (see {@link #modelPosition()}). */
    protected boolean isPositionDisplaced() {
        return displacedPosition != null;
    }

    /**
     * {@code gl_Position} when no glPosition block drives it: the standard MVP transform of {@link #modelPosition()}
     * (matching block.vsh, which transforms Position + ModelOffset), so a driven Position block's displacement is
     * included. Reads vanilla's {@code Projection} and {@code DynamicTransforms} UBOs, as vanilla's shaders do. A host
     * whose own shaders draw the same geometry overrides this to emit the exact expression they use: a pass drawn over
     * this one with an EQUAL depth test only lands when both programs compute gl_Position the same way, and GLSL only
     * promises that for identical code. Vertex stage, main compile only — the injection snippet never emits
     * {@code gl_Position}; the pack's own program does.
     */
    protected ShaderExpr defaultClipPosition() {
        addInclude("minecraft:projection.glsl");
        useBuiltinUbo("Projection");
        addInclude("minecraft:dynamictransforms.glsl"); // ModelViewMat, even when an override of modelPosition() skips it
        return new ShaderExpr("ProjMat * ModelViewMat * vec4(" + modelPosition().code() + ", 1.0)", GlslType.VEC4);
    }

    /**
     * The model-space normal every consumer reads (the lit vertex colour, the world-normal varying, the
     * Normal node's object-space source): the displaced {@code kg_vertexNormal} when a driven Normal
     * block set one, else the raw {@code Normal} attribute (missing element degrades to object +Y).
     * Vertex-injection: the {@code kg_n} function parameter (the pack's own {@code iris_Normal}).
     */
    protected ShaderExpr modelNormal() {
        if (injectionVertex) return new ShaderExpr("kg_n", GlslType.VEC3);
        if (displacedNormal != null) return new ShaderExpr(displacedNormal, GlslType.VEC3);
        return attribute(KGVertexElements.NORMAL, GlslType.VEC3,
                new ShaderExpr("vec3(0.0, 1.0, 0.0)", GlslType.VEC3));
    }

    /**
     * The object-space mesh normal as a stage-agnostic input (the Normal node's source): the raw
     * {@link #modelNormal()} in the vertex stage, the interpolated {@code kg_objectNormal} varying in the
     * fragment stage, the preview quad's {@code vNormal} in previews. Injection-mode callers branch to
     * the reconstruction path before reaching this (see {@code NormalNode}).
     */
    protected ShaderExpr objectNormal() {
        if (injectionVertex) return new ShaderExpr("kg_n", GlslType.VEC3);
        return varyingInput("kg_objectNormal", GlslType.VEC3, this::modelNormal,
                new ShaderExpr("vNormal", GlslType.VEC3));
    }

    // ---- coordinate-space seams (the Position/Normal/ViewDirection nodes dispatch to these) ---
    // These read a space through an overridable seam instead of hardcoding "object->world is the
    // ModelView/IView matrix". The base is the vanilla model: the vertex input IS object space, and
    // world/view are derived by matrix. A pipeline whose vertices arrive in a different space (e.g. a
    // subclass whose mesh position is already world, and whose object->world is not a matrix) overrides
    // whichever seams it needs — see Photon's PhotonShaderCompiler. (Injection reconstructs from
    // gl_FragCoord and stays in the nodes' isInjection() branches — these seams are the vanilla path.)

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
        // KG_Transforms rather than Minecraft's builtin uniform: the same value, but a name that also exists
        // inside an injected shaderpack program (as everything else in these seams does).
        return transformField("ModelViewMat", GlslType.MAT4);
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
        String mv = transformField("ModelViewMat", GlslType.MAT4).code();
        return new ShaderExpr("(" + mv + " * vec4(" + obj.code() + ", 1.0)).xyz", GlslType.VEC3);
    }

    /** Absolute world-space vertex position: object→view, un-rotated view→world via {@code IViewMat}, plus the
     *  camera's world position (MC renders camera-relative) — the Position node's "World" output. */
    protected ShaderExpr worldSpacePosition() {
        ShaderExpr obj = objectSpacePosition();
        String mv = transformField("ModelViewMat", GlslType.MAT4).code();
        String iView = transformField("IViewMat", GlslType.MAT4).code();
        return new ShaderExpr("((" + iView + " * " + mv + " * vec4(" + obj.code() + ", 1.0)).xyz"
                + " + " + cameraWorldPos().code() + ")", GlslType.VEC3);
    }

    /**
     * World-space vertex position relative to the camera. The camera position is never added, so unlike
     * {@link #worldSpacePosition()} it stays exact far from the world origin (a float has no fractional bits past
     * 16,777,216).
     *
     * <p>Built on {@link #viewSpacePosition()}, so a pipeline that overrides that seam stays consistent, or under
     * injection on the reconstructed view position.</p>
     */
    protected ShaderExpr cameraRelativeWorldPosition() {
        ShaderExpr view = injection ? reconstructedViewPos() : viewSpacePosition();
        return new ShaderExpr("(mat3(" + transformField("IViewMat", GlslType.MAT4).code() + ") * " + view.code() + ")",
                GlslType.VEC3);
    }

    // Minecraft's own Globals block holds the same split pair, but a pack program cannot reach it.

    /** {@code floor(camPos)}, as an {@code ivec3}. */
    protected ShaderExpr cameraBlockPosInt() {
        return transformField("CameraBlockPos", GlslType.IVEC3);
    }

    /** {@code floor(camPos) - camPos}, in (-1, 0]. */
    protected ShaderExpr cameraBlockOffset() {
        return transformField("CameraOffset", GlslType.VEC3);
    }

    /** Absolute world camera position. */
    protected ShaderExpr cameraWorldPos() {
        return new ShaderExpr("(vec3(" + cameraBlockPosInt().code() + ") - " + cameraBlockOffset().code() + ")",
                GlslType.VEC3);
    }

    /** Object/model-space surface normal (normalized) — the Normal node's "Object" output. */
    protected ShaderExpr objectSpaceNormal() {
        return new ShaderExpr("normalize(" + objectNormal().code() + ")", GlslType.VEC3);
    }

    /** Eye/view-space surface normal ({@code mat3(ModelViewMat) · object}, normalized) — the Normal node's
     *  "View" output. */
    protected ShaderExpr viewSpaceNormal() {
        ShaderExpr obj = objectNormal();
        String mv = transformField("ModelViewMat", GlslType.MAT4).code();
        return new ShaderExpr("normalize(mat3(" + mv + ") * " + obj.code() + ")", GlslType.VEC3);
    }

    /** World-space surface normal ({@code mat3(IViewMat · ModelViewMat) · object}, normalized) — the Normal
     *  node's "World" output. */
    protected ShaderExpr worldSpaceNormal() {
        ShaderExpr obj = objectNormal();
        String mv = transformField("ModelViewMat", GlslType.MAT4).code();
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
     * Builds the <b>object-space</b> basis — the single source {@link #tangentBasis(String)} rotates into the
     * other spaces, mirroring how {@link #objectNormal()} is the single source of the normal seams. Called
     * once per stage; the columns are hoisted temps, so every reader shares one derivation.
     */
    private TangentBasis buildObjectTangentBasis() {
        ShaderExpr n = hoist(GlslType.VEC3, tangentFrameNormal().code());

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

        ShaderExpr t = hoist(GlslType.VEC3, "vec3(0.0)");
        ShaderExpr b = hoist(GlslType.VEC3, "vec3(0.0)");
        addFunction(TangentGlsl.FROM_NORMAL_NAME, TangentGlsl.FROM_NORMAL); // the uv frame's fallback: first

        // Tier 2: the uv's cotangent frame. Needs screen-space derivatives (fragment stage — a preview is one
        // too, compilePreview emits only a fragment scope) and a uv to anchor the rotation; without a uv the
        // frame would be degenerate, so fall through to tier 3.
        if (isFragmentStage() && hasAttribute(KGVertexElements.UV0)) {
            addFunction(TangentGlsl.FROM_UV_NAME, TangentGlsl.FROM_UV);
            line(TangentGlsl.FROM_UV_NAME + "(" + n.code() + ", " + tangentFramePosition().code() + ", "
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

    /** The raw object-space tangent as a stage-agnostic input: the attribute in the vsh, a {@code
     *  kg_objectTangent} varying in the fsh. Only reached when the active format actually has the element. */
    private ShaderExpr objectTangentAttribute(KGVertexElement element) {
        GlslType type = "vec4".equals(element.glslType()) ? GlslType.VEC4 : GlslType.VEC3;
        ShaderExpr fallback = new ShaderExpr(type.glsl() + "(1.0, 0.0, 0.0"
                + (type == GlslType.VEC4 ? ", 1.0)" : ")"), type);
        return varyingInput("kg_objectTangent", type, () -> attribute(element, type, fallback), fallback);
    }

    /** The object-space surface point, in whichever compile mode we are in — the thing whose screen-space
     *  gradient anchors the cotangent frame, and what {@link #tangentSpacePosition()} projects. In a per-node
     *  preview {@link #meshPosition()} is a constant, so the preview quad's {@code vPos} stands in and a
     *  normal-map graph previews against a real basis instead of the degenerate fallback. */
    private ShaderExpr tangentFramePosition() {
        // Injection first: it implies preview, but vPos is a preview-quad varying the pack program lacks.
        if (injection) {
            return new ShaderExpr("(" + transformField("IModelViewMat", GlslType.MAT4).code()
                    + " * vec4(" + reconstructedViewPos().code() + ", 1.0)).xyz", GlslType.VEC3);
        }
        return preview ? new ShaderExpr("vPos", GlslType.VEC3) : objectSpacePosition();
    }

    /**
     * The object-space normal the basis is built around: {@link #objectSpaceNormal()} normally, and under
     * injection the pack's own view-space normal (via {@link #meshNormal()}, which returns world) rotated
     * back into object space — the same conversion {@code NormalNode}'s injection branch does. The vanilla
     * seam can't be used there: injection implies preview, so it would degrade to the preview quad's
     * {@code vNormal} and the leak gate would reject the whole snippet.
     */
    private ShaderExpr tangentFrameNormal() {
        if (!injection) return objectSpaceNormal();
        String world = "normalize(" + meshNormal().code() + ")";
        String iView = transformField("IViewMat", GlslType.MAT4).code();
        return new ShaderExpr("(mat3(" + transformField("IModelViewMat", GlslType.MAT4).code()
                + ") * (transpose(mat3(" + iView + ")) * " + world + "))", GlslType.VEC3);
    }

    /**
     * The surface position in <b>tangent space</b> — the Position node's "Tangent" output. Completes the
     * {@code objectSpacePosition/viewSpacePosition/worldSpacePosition} family, so the node dispatches on
     * its dropdown instead of hand-rolling the projection.
     */
    protected ShaderExpr tangentSpacePosition() {
        return spaceToTangent(GeometrySpaces.OBJECT, tangentFramePosition());
    }

    /**
     * The surface&rarr;camera direction in <b>tangent space</b> — the View Direction node's "Tangent"
     * output, and what the parallax nodes march along (the uv offset they want is just its {@code xy}).
     * Completes the {@code objectSpaceViewDir/viewSpaceViewDir/worldSpaceViewDir} family.
     *
     * <p>Not simply {@code spaceToTangent(OBJECT, objectSpaceViewDir())}: that chain runs through
     * {@link #meshPosition()}, which under injection returns the <em>world</em> position, so it would hand
     * back a plausible-looking but wrong direction — valid GLSL, past the leak gate, wrong on screen under
     * a shaderpack. {@link #objectViewDirForTangent()} reconstructs it instead.</p>
     */
    protected ShaderExpr tangentSpaceViewDir() {
        return spaceToTangent(GeometrySpaces.OBJECT, objectViewDirForTangent());
    }

    /** The object-space surface&rarr;camera direction the tangent seam projects, in whichever compile mode
     *  we are in: the vanilla {@link #objectSpaceViewDir()}, or the reconstruction under injection. */
    private ShaderExpr objectViewDirForTangent() {
        if (!injection) return objectSpaceViewDir();
        return new ShaderExpr("(mat3(" + transformField("IModelViewMat", GlslType.MAT4).code() + ") * (-"
                + reconstructedViewPos().code() + "))", GlslType.VEC3);
    }

    /**
     * The tangent basis expressed in {@code space} — one of {@link GeometrySpaces#OBJECT},
     * {@link GeometrySpaces#VIEW} or {@link GeometrySpaces#WORLD}. The object basis is rotated through the
     * {@link #objectToViewMatrix()} seam, which keeps the frame orthonormal (Minecraft's matrices are pure
     * rotations) and keeps it agreeing with the object endpoint of the Transform node on a pipeline that
     * overrides that seam. A per-node preview has no meaningful camera, so every space yields the object
     * basis — matching how the Normal/Position nodes preview.
     *
     * <p>Every column is a hoisted temp, memoised per stage <em>and</em> space. That matters: the callers
     * that convert a vector read all three columns in one expression, so an inlined rotation would repeat
     * its {@code mat3 · mat3} chain three times per conversion.</p>
     */
    protected TangentBasis tangentBasis(String space) {
        // The preview quad has no meaningful camera, so its every space is the object basis — share the memo
        // slot too, or the same three temps would be hoisted once per space asked for. Injection also sets
        // `preview`, but there the camera is real (reconstructed), so its spaces stay distinct.
        String key = preview && !injection ? GeometrySpaces.OBJECT : space;
        TangentBasis cached = current.tangentBases.get(key);
        if (cached != null) return cached;

        TangentBasis basis = switch (key) {
            case GeometrySpaces.VIEW -> rotate(tangentBasis(GeometrySpaces.OBJECT), this::rotateObjectToView);
            case GeometrySpaces.WORLD -> rotate(tangentBasis(GeometrySpaces.OBJECT), this::rotateObjectToWorld);
            default /* object */ -> buildObjectTangentBasis();
        };
        current.tangentBases.put(key, basis);
        return basis;
    }

    /** Rotate every column of a basis by {@code rotation}, hoisting each so downstream readers share them. */
    private TangentBasis rotate(TangentBasis basis, UnaryOperator<ShaderExpr> rotation) {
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

    /** Rotate an object-space direction into view space through the {@link #objectToViewMatrix()} seam —
     *  the basis is derived in object space, so it has to travel by whatever that pipeline calls
     *  object&rarr;view, exactly as {@code TransformNode}'s tangent endpoint does. */
    private ShaderExpr rotateObjectToView(ShaderExpr v) {
        return new ShaderExpr("(mat3(" + objectToViewMatrix().code() + ") * " + v.code() + ")", GlslType.VEC3);
    }

    /** Rotate an object-space direction into world space — {@link #rotateObjectToView} then {@code IViewMat}. */
    private ShaderExpr rotateObjectToWorld(ShaderExpr v) {
        String iView = transformField("IViewMat", GlslType.MAT4).code();
        return new ShaderExpr("(mat3(" + iView + ") * mat3(" + objectToViewMatrix().code() + ") * "
                + v.code() + ")", GlslType.VEC3);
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
        return new java.util.HashSet<>(graph.getSettings().vertexFormatElements());
    }

    /** Whether this is a per-node preview compile (single fragment quad; no real vertex stage). */
    protected boolean isPreview() {
        return preview;
    }

    /** Whether this is an Iris-injection compile ({@link #buildInjectionSnippet()}). Nodes that depend on
     *  Minecraft engine state the shaderpack program can't provide (e.g. fog — the pack applies its own in
     *  its composite pass) should degrade to a no-op/pass-through here so the graph stays injectable. */
    boolean isInjection() {
        return injection;
    }

    /** Whether the current emission scope is the fragment stage — i.e. whether screen-space derivatives
     *  ({@code dFdx}/{@code dFdy}) are legal here. See {@link #tangentBasis(String)}. */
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
                            java.util.function.Supplier<ShaderExpr> vshDefault, ShaderExpr previewDefault) {
        return varyingInput(name, type, vshDefault, previewDefault, false);
    }

    private ShaderExpr varyingInput(String name, GlslType type, java.util.function.Supplier<ShaderExpr> vshDefault,
                                    ShaderExpr previewDefault, boolean flat) {
        if (flat) flatVaryings.add(name);
        if (preview) return previewDefault;
        if (current == vertex) return convert(vshDefault.get(), type);
        ensureVaryingWithDefault(name, type, vshDefault);
        return new ShaderExpr(name, type);
    }

    private void ensureVaryingWithDefault(String name, GlslType type,
                                          java.util.function.Supplier<ShaderExpr> vshDefault) {
        if (varyings.containsKey(name)) return; // already built (by a block or a prior reader)
        varyings.put(name, type);
        StageScope saved = current;
        current = vertex;
        try {
            ShaderExpr value = convert(vshDefault.get(), type);
            line(name + " = " + value.code() + ";");
        } finally {
            current = saved;
        }
    }

    /**
     * A per-instance value (vertex binding 1, one step per instance), read directly in the vertex stage and
     * through a flat varying in the fragment. The first read of a name fixes its type. Preview: zero (identity
     * for {@code mat4}).
     */
    ShaderExpr instanceData(String name, InstanceAttribute.Type type) {
        String id = name.replaceAll("[^A-Za-z0-9_]", "_");
        if (id.isEmpty()) id = "Data";
        ShaderExpr fallback = type == InstanceAttribute.Type.MAT4
                ? new ShaderExpr("mat4(1.0)", GlslType.MAT4)
                : new ShaderExpr(type.glslType.glsl() + "(0)", type.glslType);
        if (injection) instanceDataRead = true;
        if (preview) return fallback;
        InstanceAttribute attribute = instanceAttributes.computeIfAbsent(id, k -> new InstanceAttribute(k, type));
        if (attribute.type() != type) {
            Kilagraph.LOGGER.warn("[KilaGraph] instance data '{}' read as {} and {}; using {}", id,
                    attribute.type(), type, attribute.type());
            return fallback;
        }
        ShaderExpr raw = type == InstanceAttribute.Type.MAT4
                ? new ShaderExpr("mat4(" + attribute.attribName(0) + ", " + attribute.attribName(1) + ", "
                        + attribute.attribName(2) + ", " + attribute.attribName(3) + ")", GlslType.MAT4)
                : new ShaderExpr(attribute.attribName(0), type.glslType);
        return varyingInput("kg_iv_" + id, type.glslType, () -> raw, fallback, true);
    }

    /** Register a KilaGraph-managed UBO (engine globals / transforms / a mod's own) so the GLSL declares it,
     *  the pipeline binds it, and the material uploads it each frame. Idempotent (a Set). */
    void useUniformBlock(ShaderUniformBlock block) {
        uniformBlocks.add(block);
    }

    /** World time in seconds from the {@code KG_Globals} engine block (updated by us each frame). */
    ShaderExpr engineTime() {
        useUniformBlock(KGEngineUniforms.BLOCK);
        return new ShaderExpr(KGEngineUniforms.timeAccessor(), GlslType.FLOAT);
    }

    /**
     * A {@code KG_Transforms} field accessor (e.g. {@code kg_transforms.ViewMat}), flagging the pipeline to
     * declare + bind the block. Used by the Transform node for World-space / reverse-direction matrices that
     * Minecraft's {@code DynamicTransforms}/{@code Projection} blocks don't expose. The {@code type} is the
     * accessor's GLSL type ({@code MAT4} for the matrices, {@code IVEC3}/{@code VEC3} for the camera's
     * {@code CameraBlockPos}/{@code CameraOffset}).
     */
    protected ShaderExpr transformField(String field, GlslType type) {
        useUniformBlock(KGTransformUniforms.BLOCK);
        return new ShaderExpr(KGTransformUniforms.accessor(field), type);
    }

    /** Minecraft's builtin {@code Globals.GameTime} (day fraction). Bound by {@code bindDefaultUniforms}. */
    ShaderExpr mcGameTime() {
        // Always KG_Globals (same day-fraction value as Minecraft's Globals.GameTime): a #include include
        // would reject the whole graph under a shaderpack, and one unconditional source keeps every compile
        // mode identical (the unified-UBO policy — nodes never read Minecraft blocks in the fragment path).
        useUniformBlock(KGEngineUniforms.BLOCK);
        return new ShaderExpr(KGEngineUniforms.gameTimeAccessor(), GlslType.FLOAT);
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
     *  (before the UBO + helper functions). Also registers the shared sample/default functions. */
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

    /** Sampler name for the injection-neutral all-white texture (overlay/lightmap degrade under a pack). */
    public static final String NEUTRAL_WHITE_SAMPLER = "kg_NeutralWhite";

    /** Vanilla overlay sampler ({@code Sampler1}); flags the pipeline to enable overlay binding. Under
     *  injection {@code Sampler1} isn't bound on the pack program (and the vanilla overlay has no pack
     *  equivalent) — degrade to the all-white neutral: sampling white = no overlay tint. */
    ShaderExpr overlaySampler() {
        if (injection) return neutralWhiteSampler();
        layout.addSampler("Sampler1"); // declare `uniform sampler2D Sampler1`
        usesOverlay = true;
        return new ShaderExpr("Sampler1", GlslType.SAMPLER2D);
    }

    /** Vanilla lightmap sampler ({@code Sampler2}); flags the pipeline to enable lightmap binding. Under
     *  injection the pack owns lighting — degrade to the all-white neutral (fullbright). */
    ShaderExpr lightmapSampler() {
        if (injection) return neutralWhiteSampler();
        layout.addSampler("Sampler2"); // declare `uniform sampler2D Sampler2`
        usesLightmap = true;
        return new ShaderExpr("Sampler2", GlslType.SAMPLER2D);
    }

    /** A declared sampler baked to KilaGraph's 1×1 white texture — any lookup returns {@code vec4(1.0)}.
     *  Rides the normal dynamic-sampler path (declared in the snippet decls, bound by
     *  {@code IrisSurfaceUniform} at a high unit), so it is always well-defined on the injected program. */
    private ShaderExpr neutralWhiteSampler() {
        layout.addSampler(NEUTRAL_WHITE_SAMPLER);
        samplerDefaults.putIfAbsent(NEUTRAL_WHITE_SAMPLER, new SamplerDefault(
                net.minecraft.resources.Identifier.tryParse("kilagraph:textures/misc/white.png"),
                com.lowdragmc.kilagraph.rendertype.RenderTypeGraphTypes.SamplerFilter.NEAREST,
                com.lowdragmc.kilagraph.rendertype.RenderTypeGraphTypes.SamplerAddress.CLAMP, false));
        return new ShaderExpr(NEUTRAL_WHITE_SAMPLER, GlslType.SAMPLER2D);
    }

    /** The fragment output array of a graph with colour targets; element 0 is the main target. */
    public static final String MRT_OUTPUTS = "kg_outputs";
    /** Shader define of the pipeline variant that writes the extra colour targets (see {@link #MRT_OUTPUTS}). */
    public static final String COLOR_TARGETS_DEFINE = "KG_COLOR_TARGETS";
    /** Shader define of a premultiplied-alpha material's OIT pipelines: its colour is already weighted by alpha. */
    public static final String PREMULTIPLIED_ALPHA_DEFINE = "KG_PREMULTIPLIED_ALPHA";
    /** Shader define of an additive (ONE, ONE) material's OIT pipelines: its colour counts in full, not by alpha. */
    public static final String ADDITIVE_ONE_DEFINE = "KG_ADDITIVE_ONE";
    /**
     * The includes declaring the blocks a shaderpack's entity program reads (those vanilla's entity pipeline binds),
     * with a member of each to read — see {@link CompiledShaderGraph#shaderpackFragmentSource()}.
     */
    private static final Map<String, String> SHADERPACK_INCLUDES = new LinkedHashMap<>();
    /** The samplers a shaderpack's entity program reads: albedo, overlay, lightmap. */
    public static final List<String> SHADERPACK_SAMPLERS = List.of("Sampler0", "Sampler1", "Sampler2");

    static {
        // In a fixed order: the generated source must not depend on the run.
        SHADERPACK_INCLUDES.put("minecraft:dynamictransforms.glsl", "ModelViewMat[0]");
        SHADERPACK_INCLUDES.put("minecraft:projection.glsl", "ProjMat[0]");
        SHADERPACK_INCLUDES.put("minecraft:fog.glsl", "FogColor");
        SHADERPACK_INCLUDES.put("minecraft:globals.glsl", "vec4(GameTime)");
        SHADERPACK_INCLUDES.put("minecraft:light.glsl", "vec4(Light0_Direction, 0.0)");
    }

    /** The blocks a shaderpack's entity program reads (see {@link #SHADERPACK_INCLUDES}). */
    public static List<String> shaderpackBlocks() {
        return SHADERPACK_INCLUDES.keySet().stream().map(INCLUDE_UBOS::get).toList();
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
        // Injection wins over the preview flag it implies: buildInjectionSnippet sets preview=true (to reuse
        // varying substitution), but injected code runs in-world inside the pack's gbuffers program, where
        // true screen space is what a ScreenPosition node means — the preview branch would silently return
        // the mesh uv there.
        if (!injection && (preview || editorPreview)) return meshUv();
        // Framebuffer size from our own KG_Globals UBO (bound on both the vanilla pipeline and — crucially —
        // the injected shaderpack program), so screen-space nodes need no Minecraft include and stay injectable.
        useUniformBlock(KGEngineUniforms.BLOCK);
        return new ShaderExpr("(gl_FragCoord.xy / " + KGEngineUniforms.screenSizeAccessor() + ")", GlslType.VEC2);
    }

    /** Sample the captured opaque scene colour (vec3) at {@code uv} — Unity's Scene Color. */
    ShaderExpr sampleSceneColor(ShaderExpr uv) {
        ShaderExpr s = sceneColorSampler();
        return new ShaderExpr("texture(" + s.code() + ", " + convert(uv, GlslType.VEC2).code() + ").rgb", GlslType.VEC3);
    }

    /** Raw hardware depth in {@code [0,1]} (Unity's Scene Depth "Raw"). Under injection the read goes
     *  through Iris's own {@code depthtex1} (the opaque-depth snapshot, semantically ≡ our capture; Iris
     *  auto-binds it by name) instead of the {@code KG_SceneDepth} capture sampler — which must then NOT be
     *  registered in the layout, or the snippet would declare a sampler nothing binds. */
    ShaderExpr sampleSceneDepthRaw(ShaderExpr uv) {
        if (injection) {
            usesSceneDepth = true; // → InjectionSnippet.usesSceneDepth → the injector declares depthtex1
            addFunction("kg_scene_depth_raw", SceneGlsl.FN_SCENE_DEPTH_RAW);
            return new ShaderExpr("kg_scene_depth_raw(" + convert(uv, GlslType.VEC2).code() + ")", GlslType.FLOAT);
        }
        ShaderExpr s = sceneDepthSampler();
        return new ShaderExpr("texture(" + s.code() + ", " + convert(uv, GlslType.VEC2).code() + ").r", GlslType.FLOAT);
    }

    /** Register the shared depth-linearisation helpers: the {@code kg_scene.glsl} include normally; under
     *  injection the same bodies inline via {@code addFunction} (an injected pack program can't resolve
     *  {@code #include}, and a non-empty include set rejects the snippet). Identical GLSL either way —
     *  {@code SceneGlslTest} pins the two copies together. */
    private void sceneDepthHelpers() {
        if (injection) {
            addFunction("kg_eye_from_ndcz", SceneGlsl.FN_EYE_FROM_NDCZ);
            addFunction("kg_eye_depth", SceneGlsl.FN_EYE_DEPTH);
            addFunction("kg_linear01_depth", SceneGlsl.FN_LINEAR01_DEPTH);
        } else {
            addInclude("kilagraph:kg_scene.glsl");
        }
    }

    /** Eye-space distance from the camera in world units (Unity's Scene Depth "Eye"), reconstructed via {@code IProjMat}. */
    ShaderExpr sampleSceneDepthEye(ShaderExpr uv) {
        sceneDepthHelpers();
        ShaderExpr raw = sampleSceneDepthRaw(uv);
        ShaderExpr iproj = transformField("IProjMat", GlslType.MAT4);
        ShaderExpr zRemap = transformField("DepthZRemap", GlslType.VEC2);
        return new ShaderExpr("kg_eye_depth(" + raw.code() + ", " + iproj.code() + ", " + zRemap.code() + ")",
                GlslType.FLOAT);
    }

    /** Linearised depth {@code 0}(near)..{@code 1}(far) (Unity's Scene Depth "Linear 01"), reconstructed via {@code IProjMat}. */
    ShaderExpr sampleSceneDepthLinear01(ShaderExpr uv) {
        sceneDepthHelpers();
        ShaderExpr raw = sampleSceneDepthRaw(uv);
        ShaderExpr iproj = transformField("IProjMat", GlslType.MAT4);
        ShaderExpr zRemap = transformField("DepthZRemap", GlslType.VEC2);
        return new ShaderExpr("kg_linear01_depth(" + raw.code() + ", " + iproj.code() + ", " + zRemap.code() + ")",
                GlslType.FLOAT);
    }

    /** The default (unconnected-uv) screen-space UV for Scene Depth. Under injection the lookup targets
     *  Iris's {@code depthtex1}, whose size can differ from the window ({@code ScreenSize}) under Iris
     *  render-quality scaling — {@code textureSize} is exact by construction (the source is always
     *  glsl-transformer {@code #version 330 core}, so it's available). Elsewhere it's {@link #screenUv()}
     *  (which also handles the preview/editor-preview mapping). */
    ShaderExpr sceneDepthDefaultUv() {
        if (injection) {
            return new ShaderExpr("(gl_FragCoord.xy / vec2(textureSize(depthtex1, 0)))", GlslType.VEC2);
        }
        return screenUv();
    }

    /** The default (unconnected-uv) screen-space UV for Scene Color — see {@link #sceneDepthDefaultUv()};
     *  the injected lookup targets the {@code KG_SceneColor} capture, sized to the Iris render target. */
    ShaderExpr sceneColorDefaultUv() {
        if (injection) {
            return new ShaderExpr("(gl_FragCoord.xy / vec2(textureSize(" + sceneColorSamplerName() + ", 0)))",
                    GlslType.VEC2);
        }
        return screenUv();
    }

    /** Eye-space distance of THIS fragment from the camera (world units), reconstructed from
     *  {@code gl_FragCoord.z} via {@code IProjMat} — the same basis as {@link #sampleSceneDepthEye}, so
     *  {@code sampleSceneDepthEye(uv) - fragmentEyeDepth()} cancels the camera (Unity's ScreenPosition raw
     *  {@code .w} / soft-particle depth fade). Fragment-only. */
    ShaderExpr fragmentEyeDepth() {
        if (injection) {
            addFunction("kg_eye_from_ndcz", SceneGlsl.FN_EYE_FROM_NDCZ);
            addFunction("kg_eye_depth", SceneGlsl.FN_EYE_DEPTH);
        } else {
            addInclude("kilagraph:kg_scene.glsl");
        }
        ShaderExpr proj = transformField("ProjMat", GlslType.MAT4);
        ShaderExpr iproj = transformField("IProjMat", GlslType.MAT4);
        ShaderExpr zRemap = transformField("DepthZRemap", GlslType.VEC2);
        // Perspective: clip w is the eye depth, so 1/gl_FragCoord.w (exact, and the projection this draw
        // actually used). Orthographic: w is 1, so reconstruct from depth instead.
        return new ShaderExpr("(" + proj.code() + "[3][3] == 0.0 ? 1.0 / gl_FragCoord.w : kg_eye_depth(gl_FragCoord.z, "
                + iproj.code() + ", " + zRemap.code() + "))", GlslType.FLOAT);
    }

    /** Camera near-plane distance (world units), reconstructed from {@code IProjMat}. */
    ShaderExpr cameraNear() {
        if (injection) {
            addFunction("kg_eye_from_ndcz", SceneGlsl.FN_EYE_FROM_NDCZ);
            addFunction("kg_eye_depth", SceneGlsl.FN_EYE_DEPTH);
            addFunction("kg_camera_near", SceneGlsl.FN_CAMERA_NEAR);
        } else {
            addInclude("kilagraph:kg_scene.glsl");
        }
        ShaderExpr iproj = transformField("IProjMat", GlslType.MAT4);
        ShaderExpr zRemap = transformField("DepthZRemap", GlslType.VEC2);
        return new ShaderExpr("kg_camera_near(" + iproj.code() + ", " + zRemap.code() + ")", GlslType.FLOAT);
    }

    /** Camera far-plane distance (world units), reconstructed from {@code IProjMat}. */
    ShaderExpr cameraFar() {
        if (injection) {
            addFunction("kg_eye_from_ndcz", SceneGlsl.FN_EYE_FROM_NDCZ);
            addFunction("kg_eye_depth", SceneGlsl.FN_EYE_DEPTH);
            addFunction("kg_camera_far", SceneGlsl.FN_CAMERA_FAR);
        } else {
            addInclude("kilagraph:kg_scene.glsl");
        }
        ShaderExpr iproj = transformField("IProjMat", GlslType.MAT4);
        ShaderExpr zRemap = transformField("DepthZRemap", GlslType.VEC2);
        return new ShaderExpr("kg_camera_far(" + iproj.code() + ", " + zRemap.code() + ")", GlslType.FLOAT);
    }

    /** {@code -1} for a reversed depth buffer, else {@code 1}; read off {@code IProjMat}. */
    ShaderExpr zBufferSign() {
        if (injection) {
            addFunction("kg_eye_from_ndcz", SceneGlsl.FN_EYE_FROM_NDCZ);
            addFunction("kg_eye_depth", SceneGlsl.FN_EYE_DEPTH);
            addFunction("kg_zbuffer_sign", SceneGlsl.FN_ZBUFFER_SIGN);
        } else {
            addInclude("kilagraph:kg_scene.glsl");
        }
        ShaderExpr iproj = transformField("IProjMat", GlslType.MAT4);
        ShaderExpr zRemap = transformField("DepthZRemap", GlslType.VEC2);
        return new ShaderExpr("kg_zbuffer_sign(" + iproj.code() + ", " + zRemap.code() + ")", GlslType.FLOAT);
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
            GlslType declared = GlslType.of(inputPort.getDataTypeHandle());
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
            ShaderExpr ref = new ShaderExpr(vb.varyingName(), vb.varyingType());
            return convert(ref, target);
        }

        ShaderExpr value = evaluateOutput(outputPort);
        if (value == null) value = new ShaderExpr("0.0", GlslType.FLOAT);
        return convert(value, target);
    }

    /**
     * Pull an input port's value at its <em>natural</em> GLSL type, with no resize to the port's declared
     * type — used by Dynamic math/vector nodes that infer their result width from the operands. Int/bool
     * are normalised to float (so arithmetic builtins apply); float-vectors pass through untouched. An
     * unconnected port yields its embedded {@code float} default (the DYNAMIC port editor) as a literal.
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
            return new ShaderExpr(vb.varyingName(), vb.varyingType());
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
        if (owner instanceof com.lowdragmc.lowdraglib2.nodegraphtookit.api.node.IConstantNode constant) {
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
            if (isOpaque(decl)) {
                current.cache.put(outp, conv); // cannot/should not copy into a temp
            } else {
                current.cache.put(outp, hoist(decl, conv.code()));
            }
        }
    }

    /**
     * How the generated code reads an EXPOSED variable, for a host that supplies some of them by other means than the
     * material block (a value per drawn object, say). Null, the default, makes it a {@code KG_Material} field; a
     * variable answered here gets no field, default or name-lookup entry. Asked once per variable node per stage
     * ({@link #isFragmentStage()}), a node preview's ({@link #isPreview()}) included; never for a sampler.
     *
     * <p>Under an Iris shaderpack the host's inputs do not exist, so the variable reads as its declared default.</p>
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
        VariableScope scope = VariableScope.LOCAL;
        UUID uid = null;
        if (variable instanceof VariableDeclarationModelBase vd) {
            scope = vd.getScope();
            uid = vd.getUid();
        }
        // no field to read: its default is baked below, like a LOCAL's
        if (injection && hostedVariables.contains(uid)) scope = VariableScope.LOCAL;
        Object defaultValue = com.lowdragmc.kilagraph.graph.exec.EvaluationEnvironment.defaultValueOf(variable);
        for (PortModel outp : nm.getOutputsByDisplayOrder()) {
            GlslType decl = GlslType.of(outp.getDataTypeHandle());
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
                    hostedVariables.add(uid);
                    ShaderExpr value = convert(hosted, decl);
                    current.cache.put(outp, isOpaque(decl) ? value : hoist(decl, value.code()));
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
        GlslType target = decl != null ? decl : GlslType.FLOAT;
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
            if (ref == null || !java.util.Objects.equals(ref.getName(), v.getName())) continue;
            var inputs = n.getInputsById();
            if (inputs.isEmpty()) continue; // not the "set" form
            return pullInput(inputs.values().iterator().next(), target);
        }
        // No writer node — fall back to the variable's declared default (baked literal), else zero.
        Object def = com.lowdragmc.kilagraph.graph.exec.EvaluationEnvironment.defaultValueOf(v);
        return decl != null ? hoist(decl, GlslFormat.literal(def, decl)) : new ShaderExpr("0.0", GlslType.FLOAT);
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
     * Stable per variable declaration uid; distinct sanitized collisions get a numeric suffix.
     */
    private String variableUniformName(IVariable variable) {
        UUID uid = (variable instanceof VariableDeclarationModelBase vd) ? vd.getUid() : null;
        if (uid != null) {
            String existing = variableNames.get(uid);
            if (existing != null) return existing;
        }
        String base = ("kg_" + sanitizeIdentifier(variable.getName())).replaceAll("_+", "_");
        String name = base;
        for (int i = 1; usedVariableNames.contains(name); i++) {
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
            line(name + " = " + value.code() + ";");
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
     *  before the UBO + functions (both reference the types). Needed if the material UBO has a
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
        appendFunctions(sb, scope, Set.of());
    }

    /** {@link #appendFunctions(StringBuilder, StageScope)} for a stage that also has {@code extraIncludes}. */
    private static void appendFunctions(StringBuilder sb, StageScope scope, Set<String> extraIncludes) {
        if (scope.functions.isEmpty()) return;
        sb.append('\n');
        for (var fn : scope.functions.entrySet()) {
            if (providedByInclude(scope.includes, fn.getKey()) || providedByInclude(extraIncludes, fn.getKey())) continue;
            sb.append(fn.getValue()).append('\n');
        }
    }

    /** The shaderpack variant's declarations: the {@link #SHADERPACK_INCLUDES} and samplers the fragment lacks. */
    private void appendShaderpackDeclarations(StringBuilder sb) {
        for (String include : SHADERPACK_INCLUDES.keySet()) {
            if (!fragment.includes.contains(include)) sb.append("#include <").append(include).append(">\n");
        }
        for (String sampler : SHADERPACK_SAMPLERS) {
            if (!layout.samplers().contains(sampler)) sb.append("uniform sampler2D ").append(sampler).append(";\n");
        }
    }

    /** The shaderpack variant reads them, in a branch never taken (depth isn't negative). */
    private static void appendShaderpackReads(StringBuilder sb) {
        sb.append("    if (gl_FragCoord.z < 0.0) kg_color += ").append(String.join(" + ", SHADERPACK_INCLUDES.values()));
        for (String sampler : SHADERPACK_SAMPLERS) sb.append(" + texture(").append(sampler).append(", vec2(0.0))");
        sb.append(";\n");
    }

    /** Functions each Minecraft include defines — an inline copy (FogGlsl/LightGlsl) is dropped when the
     *  stage imports the include too, or the driver sees a redefinition. */
    private static final Map<String, Set<String>> INCLUDE_FUNCTIONS = Map.of(
            "minecraft:fog.glsl", Set.of("linear_fog_value", "total_fog_value", "apply_fog",
                    "fog_spherical_distance", "fog_cylindrical_distance"),
            "minecraft:light.glsl", Set.of("minecraft_compute_light", "minecraft_mix_light_separate",
                    "minecraft_mix_light"),
            "minecraft:projection.glsl", Set.of("projection_from_position"),
            "minecraft:sample_lightmap.glsl", Set.of("sample_lightmap"),
            "minecraft:matrix.glsl", Set.of("mat2_rotate_z"));

    private static boolean providedByInclude(Collection<String> includes, String function) {
        for (String include : includes) {
            Set<String> provided = INCLUDE_FUNCTIONS.get(include);
            if (provided != null && provided.contains(function)) return true;
        }
        return false;
    }

    /** Append each used KG-managed UBO's std140 declaration, sorted by name so the generated source (and
     *  therefore the content hash) is stable regardless of node-traversal order. */
    private void appendUniformBlocks(StringBuilder sb, boolean leadingNewline) {
        uniformBlocks.stream()
                .sorted(java.util.Comparator.comparing(ShaderUniformBlock::uboName))
                .forEach(b -> {
                    if (leadingNewline) sb.append('\n');
                    sb.append(b.declareGlsl());
                });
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

    protected void addInclude(String path) {
        current.includes.add(path);
        String ubo = INCLUDE_UBOS.get(path);
        if (ubo != null) builtinUbos.add(ubo);
    }

    void useBuiltinUbo(String name) {
        builtinUbos.add(name);
    }

    MaterialUniformLayout layout() {
        return layout;
    }

    /** Types read in place: a sampler cannot be copied into a temp, a gradient or curve is too large to be. */
    private static boolean isOpaque(GlslType type) {
        return type == GlslType.SAMPLER2D || type == GlslType.GRADIENT || type == GlslType.CURVE;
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
        if (from == GlslType.FLOAT && target == GlslType.INT) {
            return new ShaderExpr("int(" + code + ")", GlslType.INT);
        }
        if (from == GlslType.INT && target == GlslType.FLOAT) {
            return new ShaderExpr("float(" + code + ")", GlslType.FLOAT);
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

    /**
     * Hands out consecutive shader interface locations. Every stage is compiled to SPIR-V with no automatic
     * location mapping, so each vertex input, varying and fragment output carries an explicit
     * {@code layout(location = N)}; one {@code mat4} takes four.
     */
    public static final class Locations {
        private int next;

        /** Reserve {@code count} consecutive locations and return the first. */
        public int take(int count) {
            int first = next;
            next += count;
            return first;
        }

        /** The first location not handed out yet. */
        public int next() {
            return next;
        }
    }

    /** The {@code layout(location = N)} qualifier, with a trailing space. */
    protected static String location(int location) {
        return "layout(location = " + location + ") ";
    }

    /** Interface locations a varying of {@code type} takes (a {@code mat4} is four {@code vec4}s). */
    private static int locationCount(GlslType type) {
        return type == GlslType.MAT4 ? 4 : 1;
    }

    private static void appendIncludes(StringBuilder sb, StageScope scope) {
        for (String inc : scope.includes) sb.append("#include <").append(inc).append(">\n");
        if (!scope.includes.isEmpty()) sb.append('\n');
    }

    /** The vsh {@code out} / fsh {@code in} declarations, numbered in declaration order so both stages agree. */
    private void appendVaryings(StringBuilder sb, String direction) {
        if (varyings.isEmpty()) return;
        sb.append('\n');
        Locations locations = new Locations();
        for (var e : varyings.entrySet()) {
            sb.append(location(locations.take(locationCount(e.getValue()))));
            if (e.getValue().requiresFlat() || flatVaryings.contains(e.getKey())) sb.append("flat ");
            sb.append(direction).append(e.getValue().glsl()).append(' ').append(e.getKey()).append(";\n");
        }
    }

    private String assembleVertex() {
        StringBuilder sb = new StringBuilder();
        sb.append(GLSL_PRELUDE).append('\n');
        appendIncludes(sb, vertex);
        Locations inputs = new Locations();
        sb.append(vertexInputsBlock(inputs));
        for (InstanceAttribute attribute : instanceAttributes.values()) {
            for (int column = 0; column < attribute.type().columns; column++) {
                sb.append(location(inputs.take(1))).append("in ").append(attribute.type().columnGlsl()).append(' ')
                        .append(attribute.attribName(column)).append(";\n");
            }
        }
        appendStructDecls(sb, vertex);
        String uniforms = layout.declareGlsl();
        if (!uniforms.isEmpty()) sb.append('\n').append(uniforms);
        appendUniformBlocks(sb, true);
        appendVaryings(sb, "out ");
        appendFunctions(sb, vertex);
        sb.append("\nvoid main() {\n");
        sb.append(vertexPrologue());
        sb.append(vertex.body).append("}\n");
        return sb.toString();
    }

    /**
     * The vertex-stage input declarations, emitted after the includes. Default: one
     * {@code layout(location = N) in <type> <name>;} per element of the graph's composed vertex format, taking
     * its location from {@code locations}. The pipeline pairs a vertex-format element with the input of the same
     * name, so any distinct locations work — but every location this block's inputs use must be taken from
     * {@code locations}, since the instance-data inputs are numbered after them. A subclass whose inputs come
     * from an include (declaring the attribute layouts itself) overrides this to emit its include and take the
     * locations that include uses.
     */
    protected String vertexInputsBlock(Locations locations) {
        return vertexAttributes(graph.getSettings().vertexFormatElements(), locations);
    }

    /**
     * Statements emitted at the very top of the vertex {@code main()}, before any generated body statement.
     * Default: none. A subclass overrides this to set up its input state (e.g. a struct pulled from an
     * include) so {@link #attributeRef} expressions resolve.
     */
    protected String vertexPrologue() {
        return "";
    }

    private String assemblePreviewVertex() {
        return GLSL_PRELUDE + "\n"
                + "#include <minecraft:dynamictransforms.glsl>\n"
                + "#include <minecraft:projection.glsl>\n\n"
                + "layout(location = 0) in vec3 Position;\n"
                + "layout(location = 1) in vec2 UV0;\n"
                + "layout(location = 2) in vec3 Normal;\n\n"
                + "layout(location = 0) out vec2 vUv;\n"
                + "layout(location = 1) out vec3 vPos;\n"
                + "layout(location = 2) out vec3 vNormal;\n\n"
                + "void main() {\n"
                + "    vUv = UV0;\n"
                + "    vPos = Position;\n"
                + "    vNormal = Normal;\n"
                + "    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);\n"
                + "}\n";
    }

    private String assemblePreviewFragment(ShaderExpr color) {
        StringBuilder sb = new StringBuilder();
        sb.append(GLSL_PRELUDE).append('\n');
        appendIncludes(sb, fragment);
        appendStructDecls(sb, fragment);
        String uniforms = layout.declareGlsl();
        if (!uniforms.isEmpty()) sb.append(uniforms);
        appendUniformBlocks(sb, false);
        sb.append("\nlayout(location = 0) in vec2 vUv;\nlayout(location = 1) in vec3 vPos;\nlayout(location = 2) in vec3 vNormal;\n")
                .append("\nlayout(location = 0) out vec4 fragColor;\n");
        appendFunctions(sb, fragment);
        sb.append("\nvoid main() {\n").append(fragment.body);
        sb.append("    fragColor = ").append(color.code()).append(";\n");
        sb.append("}\n");
        return sb.toString();
    }

    /**
     * The fragment shader. One source serves every pipeline built from it; the pipeline's defines pick the variant:
     * <ul>
     *   <li>{@code OIT} + {@code OIT_DEPTH_BOUNDS}/{@code OIT_TRANSMITTANCE} ({@code OIT_ALPHA_ONLY}): the surface's
     *       alpha feeds Minecraft's order-independent transparency, which declares these phases' outputs itself;</li>
     *   <li>{@code OIT_ACCUMULATE}: the colour is weighted by the transmittance in front of it;</li>
     *   <li>{@link #COLOR_TARGETS_DEFINE}: the extra colour targets are written too — only in a pass that has them,
     *       since a Minecraft pass has a single colour attachment.</li>
     * </ul>
     */
    private String assembleFragment(FragmentOutputs out, boolean shaderpack) {
        StringBuilder sb = new StringBuilder();
        sb.append(GLSL_PRELUDE).append('\n');
        appendIncludes(sb, fragment);
        sb.append("#ifdef OIT\n#include <minecraft:oit.glsl>\n#endif\n");
        if (shaderpack) appendShaderpackDeclarations(sb);
        appendStructDecls(sb, fragment);
        String uniforms = layout.declareGlsl();
        if (!uniforms.isEmpty()) sb.append(uniforms);
        appendUniformBlocks(sb, false);
        appendVaryings(sb, "in ");
        sb.append("\n#ifndef OIT_ALPHA_ONLY\n");
        if (out.colorTargets.isEmpty()) {
            sb.append("layout(location = 0) out vec4 fragColor;\n");
        } else {
            int count = out.colorTargets.lastKey() + 1;
            sb.append("#ifdef ").append(COLOR_TARGETS_DEFINE).append('\n')
                    .append("layout(location = 0) out vec4 ").append(MRT_OUTPUTS).append('[').append(count).append("];\n")
                    .append("#define fragColor ").append(MRT_OUTPUTS).append("[0]\n")
                    .append("#else\n")
                    .append("layout(location = 0) out vec4 fragColor;\n")
                    .append("#endif\n");
        }
        sb.append("#endif\n");
        appendFunctions(sb, fragment, shaderpack ? SHADERPACK_INCLUDES.keySet() : Set.of());
        sb.append("\nvoid main() {\n").append(fragment.body);
        String baseColor = out.baseColor != null ? out.baseColor.code() : "vec3(1.0)";
        String alpha = out.alpha != null ? out.alpha.code() : "1.0";
        sb.append("    vec3 kg_baseColor = ").append(baseColor).append(";\n");
        sb.append("    float kg_alpha = ").append(alpha).append(";\n");
        if (out.emission != null) {
            sb.append("    kg_baseColor += ").append(out.emission.code()).append(";\n");
        }
        if (out.alphaDiscardCutoff != null) {
            sb.append("    if (kg_alpha < ").append(out.alphaDiscardCutoff.code()).append(") discard;\n");
        }
        sb.append("    vec4 kg_color = vec4(kg_baseColor, kg_alpha);\n");
        if (shaderpack) appendShaderpackReads(sb);
        sb.append("#ifdef OIT_ALPHA_ONLY\n");
        sb.append("    float kg_coverage = clamp(kg_color.a, 0.0, 1.0);\n");
        // Whatever the accumulation adds must bound the depth the composite writes, or the composite writes the far
        // plane where it is the only surface: vanilla's phase drops alpha under 0.01, and a premultiplied or (ONE, ONE)
        // colour adds light even at zero alpha.
        sb.append("#ifdef OIT_DEPTH_BOUNDS\n")
                .append("#if defined(").append(PREMULTIPLIED_ALPHA_DEFINE).append(") || defined(")
                .append(ADDITIVE_ONE_DEFINE).append(")\n")
                .append("    if (kg_coverage <= 0.0 && all(lessThanEqual(kg_color.rgb, vec3(0.0)))) discard;\n")
                .append("#else\n")
                .append("    if (kg_coverage <= 0.0) discard;\n")
                .append("#endif\n")
                .append("    kg_coverage = max(kg_coverage, 0.01);\n")
                .append("#endif\n");
        // An additive surface never counts as opaque in the depth bounds, as in vanilla's additive OIT shaders.
        sb.append("#ifdef OIT_ADDITIVE\n    kg_coverage = min(kg_coverage, 0.99);\n#endif\n");
        sb.append("    executeAlphaOnlyPhase(gl_FragCoord.z, kg_coverage);\n");
        sb.append("#else\n");
        sb.append("#ifdef OIT_ACCUMULATE\n");
        // Weighted by the transmittance in front of it without the accumulation's own premultiply: dividing alpha back
        // out would lose the light a premultiplied colour carries at zero alpha.
        sb.append("#ifdef ").append(PREMULTIPLIED_ALPHA_DEFINE).append('\n')
                .append("    float kg_coverage = clamp(kg_color.a, 0.0, 1.0);\n")
                .append("#ifdef RENDERPEARL_EXPLICIT_DEPTH_INVARIANCE\n    gl_FragDepth = gl_FragCoord.z;\n#endif\n")
                .append("    kg_color = vec4(kg_color.rgb, kg_coverage) * sampleTransmittance(ivec2(gl_FragCoord.xy),\n")
                .append("            normalizeDepth(gl_FragCoord.z), 1.0 - kg_coverage);\n")
                .append("#else\n");
        // (ONE, ONE) blending adds the whole colour, whatever its alpha.
        sb.append("#ifdef ").append(ADDITIVE_ONE_DEFINE).append('\n')
                .append("    kg_color.a = 1.0;\n")
                .append("#endif\n");
        sb.append("    kg_color.a = clamp(kg_color.a, 0.0, 1.0);\n");
        sb.append("    kg_color = sampleColorForAccumulation(kg_color);\n");
        sb.append("#endif\n");
        sb.append("#endif\n");
        sb.append("    fragColor = kg_color;\n");
        if (!out.colorTargets.isEmpty()) {
            sb.append("#ifdef ").append(COLOR_TARGETS_DEFINE).append('\n');
            for (var write : out.colorTargets.values()) {
                sb.append("    ").append(MRT_OUTPUTS).append('[').append(write.target().location()).append("] = ")
                        .append(convert(write.value(), GlslType.VEC4).code()).append(";\n");
            }
            sb.append("#endif\n");
        }
        sb.append("#endif\n");
        sb.append("}\n");
        return sb.toString();
    }

    /**
     * The {@code in} vertex attribute declarations for the graph's composed vertex format. Each declared
     * element contributes one {@code layout(location = N) in <glslType> <attribName>;} line; the
     * {@code attribName} is exactly the name {@link com.lowdragmc.kilagraph.rendertype.format.KGVertexFormat}
     * binds the element under, which is how the pipeline pairs them. Unknown keys are skipped.
     */
    private static String vertexAttributes(java.util.List<String> elementKeys, Locations locations) {
        StringBuilder sb = new StringBuilder();
        var seen = new java.util.HashSet<String>();
        for (String key : elementKeys) {
            var e = com.lowdragmc.kilagraph.rendertype.format.KGVertexElements.get(key);
            if (e == null) continue;
            if (!seen.add(e.attribName())) continue; // never declare the same `in` twice
            sb.append(location(locations.take(1))).append("in ").append(e.glslType()).append(' ')
                    .append(e.attribName()).append(";\n");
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
