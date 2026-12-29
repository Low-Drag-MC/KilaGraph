package com.lowdragmc.kilagraph.rendertype.compiler;

import com.lowdragmc.kilagraph.rendertype.RenderTypeGraphTypes;
import com.lowdragmc.kilagraph.rendertype.format.KGVertexElement;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.node.INodeOption;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.NodeModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.PortModel;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

/**
 * Per-node compilation context, mirroring {@code EvalContext} but emitting GLSL instead of values.
 * A node's {@link ShaderNode#compile(ShaderCompileContext)} reads inputs with {@link #input(String)}
 * and publishes outputs with {@link #output(String, ShaderExpr)}; side declarations (includes,
 * uniforms, samplers, raw statements) go through the helpers here. All emission targets the
 * compiler's <em>current stage</em>.
 */
public final class ShaderCompileContext {

    private final GlslGraphCompiler compiler;
    private final NodeModel node;
    final Map<String, ShaderExpr> outputs = new HashMap<>();

    ShaderCompileContext(GlslGraphCompiler compiler, NodeModel node) {
        this.compiler = compiler;
        this.node = node;
    }

    // ---- input reads -------------------------------------------------------------------------

    /** Pull an input port as a GLSL expression, converted to the port's declared type. */
    public ShaderExpr input(String portId) {
        PortModel pm = node.getInputsById().get(portId);
        if (pm == null) throw new IllegalArgumentException("No input port '" + portId + "' on " + node.getUid());
        GlslType expected = GlslType.of(pm.getDataTypeHandle());
        return compiler.pullInput(pm, expected);
    }

    /**
     * Pull an input port, but if it is unconnected return {@code builtinDefault} instead of reading
     * an embedded constant. Used by varying blocks whose unconnected inputs fall back to a builtin
     * vertex attribute/expression.
     */
    public ShaderExpr inputOr(String portId, ShaderExpr builtinDefault) {
        PortModel pm = node.getInputsById().get(portId);
        if (pm == null) throw new IllegalArgumentException("No input port '" + portId + "' on " + node.getUid());
        if (!pm.isConnected()) return builtinDefault;
        GlslType expected = GlslType.of(pm.getDataTypeHandle());
        return compiler.pullInput(pm, expected);
    }

    /** Whether the given input port has a wire. */
    public boolean isConnected(String portId) {
        PortModel pm = node.getInputsById().get(portId);
        return pm != null && pm.isConnected();
    }

    /**
     * Pull an input port at its <em>natural</em> GLSL type — no resize to the port's declared type
     * (only int/bool→float normalisation). Used by Dynamic math/vector nodes, which infer their
     * output width from the actual operand types instead of a fixed port type. An unconnected port
     * yields its embedded {@code float} default as a literal.
     */
    public ShaderExpr inputDynamic(String portId) {
        PortModel pm = node.getInputsById().get(portId);
        if (pm == null) throw new IllegalArgumentException("No input port '" + portId + "' on " + node.getUid());
        return compiler.pullInputNatural(pm);
    }

    /** Whether this is a per-node preview compile (single fragment quad; no real vertex stage). */
    public boolean isPreview() {
        return compiler.isPreview();
    }

    /**
     * Whether the graph is {@linkplain com.lowdragmc.kilagraph.rendertype.RenderTypeGraph.Settings.ShadingModel#LIT
     * lit}: whatever renders it lights and fogs the surface it describes.
     */
    public boolean isLit() {
        return compiler.isLit();
    }

    /**
     * Whether this compile runs in a shader pack's program ({@link ShaderGraphCompiler#compileSurface()}), or in one
     * drawn over what that drew ({@link ShaderGraphCompiler#besideShaderPack()}), rather than in a program of its own:
     * the pack lights and fogs, and the render environment is the pack's.
     */
    public boolean isShaderPackEnvironment() {
        return compiler.askShaderPackEnvironment();
    }

    /**
     * Marks this node as lighting or fogging the colour itself. In a lit graph whatever renders it does that too, so
     * the editor warns on it.
     */
    public void lightsItself() {
        compiler.noteSelfLighting(node.getUid());
    }

    /** Whether the fragment faces the camera (bool); see {@link ShaderGraphCompiler#frontFacing()}. */
    public ShaderExpr frontFacing() {
        return compiler.frontFacing();
    }

    /** The stage this node is being compiled into. */
    public ShaderStage stage() {
        return compiler.current.stage;
    }

    /**
     * What the host of this compile offers its own nodes beyond the methods here, or null when it is not a {@code
     * type}: a node for one kind of graph asks for that graph's compiler, and answers {@link #unavailable} without it.
     */
    @Nullable
    public <T> T host(Class<T> type) {
        return type.isInstance(compiler) ? type.cast(compiler) : null;
    }

    /** A zero in place of what this program does not have, and a {@link StageError} on this node. */
    public ShaderExpr unavailable(GlslType type) {
        return compiler.unavailable(type);
    }

    /** Reports what is wrong with this node; the graph does not run until it is fixed. */
    public void error(Component reason) {
        compiler.reportError(node, reason);
    }

    // ---- vertex attributes -------------------------------------------------------------------

    /**
     * A raw vertex-attribute reference (e.g. {@code Color}) when its element is in the active vertex
     * format, else {@code fallback} — so a node default referencing an attribute the user removed degrades
     * to a safe constant instead of producing undefined-variable GLSL. The substitution is recorded and
     * surfaced as an editor warning.
     */
    public ShaderExpr attribute(KGVertexElement element,
                                GlslType type, ShaderExpr fallback) {
        return compiler.attribute(element, type, fallback);
    }

    /**
     * The GLSL that reads {@code element} where the program provides it: its attribute name, or what the host or
     * the compile target maps it to. For a node that builds the read itself; check {@link #hasAttribute} first.
     */
    public String attributeRef(KGVertexElement element) {
        return compiler.attributeRef(element);
    }

    /** Whether the given vertex element is declared in the active vertex format. */
    public boolean hasAttribute(KGVertexElement element) {
        return compiler.hasAttribute(element);
    }

    /** Record that a referenced attribute is absent from the format (for callers building the ref themselves). */
    public void markMissingAttribute(String attribName) {
        compiler.markMissingAttribute(attribName);
    }

    // ---- output writes -----------------------------------------------------------------------

    /** Publish an output port's GLSL expression (converted/hoisted by the compiler after compile). */
    public void output(String portId, ShaderExpr expr) {
        outputs.put(portId, expr);
    }

    /**
     * Publishes the built-in uniform {@code name} as an output. For a node with several of them: one the program has no
     * value for (see {@link GlslGraphCompiler#suppliesBuiltin}) is only an error once something reads that output.
     */
    public void outputBuiltin(String portId, String name, GlslType type) {
        PortModel port = node.getOutputsById().get(portId);
        if (!compiler.suppliesBuiltin(name) && (port == null || !port.isConnected())) return;
        output(portId, new ShaderExpr(useBuiltinUniform(name, type), type));
    }

    // ---- option reads ------------------------------------------------------------------------

    public <T> T option(String optionId, Class<T> type, T defaultIfMissing) {
        INodeOption opt = node.getNodeOptionById(optionId);
        if (opt == null) return defaultIfMissing;
        Object raw = opt.tryGetValue(Object.class).result().orElse(null);
        if (type.isInstance(raw)) return type.cast(raw);
        if (raw instanceof Number n) {
            if (type == Integer.class) return type.cast(n.intValue());
            if (type == Float.class) return type.cast(n.floatValue());
            if (type == Double.class) return type.cast(n.doubleValue());
            if (type == Long.class) return type.cast(n.longValue());
        }
        if (type == String.class && raw != null) return type.cast(raw.toString());
        return defaultIfMissing;
    }

    // ---- emission helpers --------------------------------------------------------------------

    /** Register a {@code #moj_import <path>} include in the current stage. */
    public void include(String path) {
        compiler.addInclude(path);
    }

    /**
     * Declare use of a Minecraft builtin uniform block (e.g. {@code Fog}, {@code Projection},
     * {@code Lighting}) backed by an include that defines its std140 layout. Registers the include in
     * the current stage and records the UBO so the runtime pipeline declares the matching binding.
     */
    public void useMinecraftUniform(String uboName, String includePath) {
        compiler.addInclude(includePath);
    }

    /**
     * Declare a vanilla / KG-managed builtin uniform in the current stage (1.21.1: individual {@code uniform}s —
     * there is no {@code dynamictransforms.glsl}/{@code globals.glsl}, so ModelViewMat / ProjMat / ColorModulator /
     * TextureMat / ScreenSize / GameTime etc. must be declared directly). Returns the GLSL accessor (the bare
     * name), so a node emits {@code ctx.useBuiltinUniform("ProjMat", GlslType.MAT4)} instead of a raw string.
     * Vanilla builtins are auto-set by {@code ShaderInstance.setDefaultUniforms}; KG-managed by KGBuiltinUniforms.
     */
    public String useBuiltinUniform(String name, GlslType type) {
        return compiler.useBuiltinUniform(name, type);
    }

    /**
     * Register a material UBO field and return a {@link ShaderExpr} referencing it. The field is
     * exposed to users as a per-material uniform.
     */
    public ShaderExpr uniform(String name, GlslType type) {
        String accessor = compiler.layout().addField(name, type);
        return new ShaderExpr(accessor, type);
    }

    /** Register a sampler (builtin or material) and return a sampler-typed expression for it. */
    public ShaderExpr sampler(String name) {
        compiler.layout().addSampler(name);
        return new ShaderExpr(name, GlslType.SAMPLER2D);
    }

    /**
     * Allocate a per-node {@code uniform sampler2D} for a texture value and bake its texture + sampler
     * params as the material default. Used by {@code TextureNode}; the value is a
     * {@code RenderTypeGraphTypes.Sampler2DValue}.
     */
    public ShaderExpr textureSampler(Object value) {
        return compiler.textureSampler(node, value);
    }

    /** The fallback sampler for an unconnected Sampler2D input — bound to the MC missing-texture. */
    public ShaderExpr missingSampler() {
        return compiler.missingSampler();
    }

    /**
     * A value of the node someone chose, one of its options say: written into the code unless the host has it changed
     * while the program runs.
     */
    public ShaderExpr constant(String id, GlslType type, Object value) {
        return compiler.constant(node, id, type, value);
    }

    /**
     * Build a constant {@code KG_Gradient} value (a Unity-style gradient) for {@code value}, registering the
     * shared sample helper + a per-gradient builder, and return a GRADIENT-typed expression. Used by the
     * Gradient node. A {@code SampleGradient} node turns the result + a float position into a {@code vec4}.
     */
    public ShaderExpr constantGradient(RenderTypeGraphTypes.GradientValue value) {
        return compiler.constantGradient(value);
    }

    /** A default black&rarr;white {@code KG_Gradient} (registers the helper) — for an unconnected gradient. */
    public ShaderExpr defaultGradient() {
        return compiler.defaultGradient();
    }

    /** Declare that this node references {@code KG_Gradient} (emits its struct decl + sample helpers). Call
     *  before using {@code kg_sampleGradient(...)} — e.g. a Sample Gradient node. */
    public void useGradient() {
        compiler.useGradient();
    }

    /**
     * Build a constant {@code KG_Curve} value (a Unity-style float curve) for {@code value}, registering the
     * shared sample helper + a per-curve builder, and return a CURVE-typed expression. Used by the Curve
     * node. A {@code SampleCurve} node turns the result + a float position into a {@code float}.
     */
    public ShaderExpr constantCurve(RenderTypeGraphTypes.CurveValue value) {
        return compiler.constantCurve(value);
    }

    /** A default linear 0&rarr;1 {@code KG_Curve} (registers the helper) — for an unconnected curve. */
    public ShaderExpr defaultCurve() {
        return compiler.defaultCurve();
    }

    /** Declare that this node references {@code KG_Curve} (emits its struct decl + sample helpers). Call
     *  before using {@code kg_sampleCurve(...)} — e.g. a Sample Curve node. */
    public void useCurve() {
        compiler.useCurve();
    }

    /** Vanilla overlay sampler ({@code Sampler1}); flags the pipeline to enable overlay binding. */
    public ShaderExpr overlaySampler() {
        return compiler.overlaySampler();
    }

    /** Vanilla lightmap sampler ({@code Sampler2}); flags the pipeline to enable lightmap binding. */
    public ShaderExpr lightmapSampler() {
        return compiler.lightmapSampler();
    }

    /** Screen-space UV {@code gl_FragCoord.xy / ScreenSize} (vec2) — the default UV for Scene Color/Depth. */
    public ShaderExpr screenUv() {
        return compiler.screenUv();
    }

    /** Sample the captured opaque scene colour (vec3) at {@code uv} — Unity's Scene Color node. */
    public ShaderExpr sampleSceneColor(ShaderExpr uv) {
        return compiler.sampleSceneColor(uv);
    }

    /** Raw hardware scene depth {@code [0,1]} at {@code uv} (Unity Scene Depth "Raw"). */
    public ShaderExpr sampleSceneDepthRaw(ShaderExpr uv) {
        return compiler.sampleSceneDepthRaw(uv);
    }

    /** Eye-space scene depth in world units at {@code uv} (Unity Scene Depth "Eye"). */
    public ShaderExpr sampleSceneDepthEye(ShaderExpr uv) {
        return compiler.sampleSceneDepthEye(uv);
    }

    /** Linearised scene depth {@code 0}(near)..{@code 1}(far) at {@code uv} (Unity Scene Depth "Linear 01"). */
    public ShaderExpr sampleSceneDepthLinear01(ShaderExpr uv) {
        return compiler.sampleSceneDepthLinear01(uv);
    }

    /** Eye-space distance of the current fragment from the camera (world units) — Unity's ScreenPosition raw
     *  {@code .w}. Reconstructed from {@code gl_FragCoord.z} with the same {@code IProjMat} basis as
     *  {@link #sampleSceneDepthEye}, so subtracting the two cancels the camera (depth fade). Fragment-only. */
    public ShaderExpr fragmentEyeDepth() {
        return compiler.fragmentEyeDepth();
    }

    /** Camera near-plane distance (world units), reconstructed from {@code IProjMat}. */
    public ShaderExpr cameraNear() {
        return compiler.cameraNear();
    }

    /** Camera far-plane distance (world units), reconstructed from {@code IProjMat}. */
    public ShaderExpr cameraFar() {
        return compiler.cameraFar();
    }

    /** Absolute world camera position ({@code kg_CameraBlockPos - kg_CameraOffset}) — Minecraft's precision-split
     *  form, bound from the double camera position so world-position math stays jitter-free far from the origin. */
    public ShaderExpr cameraWorldPos() {
        return compiler.cameraWorldPos();
    }

    /** The camera's block as an {@code ivec3} — exact at any distance from the origin. */
    public ShaderExpr cameraBlockPosInt() {
        return compiler.cameraBlockPosInt();
    }

    /** {@code floor(camPos) - camPos}, in (-1, 0]: the camera is its block minus this. */
    public ShaderExpr cameraBlockOffset() {
        return compiler.cameraBlockOffset();
    }

    /** Allocate a temp variable in the current stage holding {@code expr}, returning a reference. */
    public ShaderExpr temp(GlslType type, String code) {
        return compiler.hoist(type, code);
    }

    /** The interpolated mesh uv (vec2). In a per-node preview this is the preview quad's uv. */
    public ShaderExpr meshUv() {
        return compiler.meshUv();
    }

    /** The interpolated mesh uv for a specific channel (UV0/UV1/UV2). UV0 is the texture uv; UV1/UV2 are
     *  the overlay/lightmap coords (cast to vec2). See {@link #meshUv()}. */
    public ShaderExpr meshUv(RenderTypeGraphTypes.UvChannel channel) {
        return compiler.meshUv(channel);
    }

    /** The interpolated lit vertex colour (vanilla per-vertex {@code minecraft_mix_light} by default). */
    public ShaderExpr litVertexColor() {
        return compiler.litVertexColor();
    }

    /** The interpolated raw (unlit) vertex {@code Color} attribute. */
    public ShaderExpr meshColor() {
        return compiler.meshColor();
    }

    /** Block-style vertex colour: {@code Color * sample_lightmap(Sampler2, UV2)} (vanilla {@code block.vsh}),
     *  no Normal needed. */
    public ShaderExpr blockVertexColor() {
        return compiler.blockVertexColor();
    }

    /**
     * The interpolated world-space surface normal (vec3) — the default fallback for an unconnected
     * {@code normal} port (Unity's Normal Vector node defaults to world space). Not unit-length after
     * interpolation, so renormalize before use. In a per-node preview the quad faces the camera ({@code +Z}).
     */
    public ShaderExpr meshNormal() {
        return compiler.meshNormal();
    }

    /**
     * The <b>object-space</b> mesh normal (vec3) — the stage-agnostic source the Normal node reads: the raw
     * {@code Normal} attribute (or a driven {@code VertexModelNormalBlock}) in the vsh, the interpolated
     * {@code kg_objectNormal} varying in the fsh, the preview quad's {@code vNormal} in previews.
     */
    public ShaderExpr objectNormal() {
        return compiler.objectNormal();
    }

    /** The vertex position in object/model space — the Position node's "Object" output. Pipeline-defined
     *  (a subclass whose vertices arrive already in world space overrides this). */
    public ShaderExpr objectSpacePosition() {
        return compiler.objectSpacePosition();
    }

    /** The vertex position in eye/view space — the Position node's "View" output. */
    public ShaderExpr viewSpacePosition() {
        return compiler.viewSpacePosition();
    }

    /** The vertex position in absolute world space — the Position node's "World" output. */
    public ShaderExpr worldSpacePosition() {
        return compiler.worldSpacePosition();
    }

    /** The vertex position in world axes relative to the camera — exact far from the origin; the Position
     *  node's "World (camera relative)" output. */
    public ShaderExpr cameraRelativeWorldPosition() {
        return compiler.cameraRelativeWorldPosition();
    }

    /** The surface normal in object/model space (normalized) — the Normal node's "Object" output. */
    public ShaderExpr objectSpaceNormal() {
        return compiler.objectSpaceNormal();
    }

    /** The surface normal in eye/view space (normalized) — the Normal node's "View" output. */
    public ShaderExpr viewSpaceNormal() {
        return compiler.viewSpaceNormal();
    }

    /** The surface normal in world space (normalized) — the Normal node's "World" output. */
    public ShaderExpr worldSpaceNormal() {
        return compiler.worldSpaceNormal();
    }

    /**
     * The surface tangent basis in {@code space} ({@code "object"}/{@code "view"}/{@code "world"}) — the
     * Tangent/Bitangent nodes' output and the frame every tangent-space conversion goes through.
     *
     * <p>Minecraft carries no per-vertex tangent, so this is <b>derived</b>, best source first: a real
     * {@code Tangent} attribute if some mod registered one into the format (see
     * {@link com.lowdragmc.kilagraph.rendertype.format.KGVertexElements#TANGENT_KEY}), else the mesh uv's own
     * cotangent frame from screen-space derivatives (fragment stage — this is the one that makes a sampled
     * normal map land the right way round), else an arbitrary-but-stable basis built from the normal alone
     * (vertex stage, or a format with no uv). Built once per stage and shared.</p>
     */
    public TangentBasis tangentBasis(String space) {
        return compiler.tangentBasis(space);
    }

    /** A tangent-space vector expressed in {@code space}: {@code T·v.x + B·v.y + N·v.z}. The inverse of
     *  {@link #spaceToTangent(String, ShaderExpr)}. See {@link #tangentBasis(String)}. */
    public ShaderExpr tangentToSpace(String space, ShaderExpr v) {
        return compiler.tangentToSpace(space, v);
    }

    /** A vector in {@code space} expressed in tangent space: {@code vec3(dot(v,T), dot(v,B), dot(v,N))}.
     *  See {@link #tangentBasis(String)}. */
    public ShaderExpr spaceToTangent(String space, ShaderExpr v) {
        return compiler.spaceToTangent(space, v);
    }

    /** The surface&rarr;camera direction in object space (unnormalized) — the View Direction node's "Object" output. */
    public ShaderExpr objectSpaceViewDir() {
        return compiler.objectSpaceViewDir();
    }

    /** The surface&rarr;camera direction in eye/view space (unnormalized) — the View Direction node's "View" output. */
    public ShaderExpr viewSpaceViewDir() {
        return compiler.viewSpaceViewDir();
    }

    /** The surface&rarr;camera direction in world space (unnormalized) — the View Direction node's "World" output. */
    public ShaderExpr worldSpaceViewDir() {
        return compiler.worldSpaceViewDir();
    }

    /**
     * The interpolated world-space view direction, surface&rarr;camera (vec3) — the default fallback for an
     * unconnected {@code viewDir} port (Unity's View Direction node defaults to world space). Renormalize
     * before use. In a per-node preview this is {@code +Z} (looking straight at the quad).
     */
    public ShaderExpr meshViewDir() {
        return compiler.meshViewDir();
    }

    /**
     * The interpolated <b>model-space</b> vertex position {@code (Position + ModelOffset)} (vec3) — the
     * default fallback for an unconnected {@code position}/{@code coords} port. Fragment-safe. Wire a
     * Transform node for world space.
     */
    public ShaderExpr meshPosition() {
        return compiler.meshPosition();
    }

    /** The interpolated {@code sphericalVertexDistance} varying (float) — vanilla's spherical fog distance,
     *  the default for an unconnected fog distance port. */
    public ShaderExpr sphericalVertexDistance() {
        return compiler.sphericalVertexDistance();
    }

    /** The interpolated {@code cylindricalVertexDistance} varying (float) — vanilla's cylindrical fog
     *  distance, the default for an unconnected fog distance port. */
    public ShaderExpr cylindricalVertexDistance() {
        return compiler.cylindricalVertexDistance();
    }

    /** A raw Minecraft {@code Fog} UBO field accessor (e.g. {@code FogColor}, {@code FogEnvironmentalStart}) —
     *  the default for an unconnected fog parameter port. Registers the fog include + UBO binding. */
    public ShaderExpr fogField(String name, GlslType type) {
        return compiler.fogField(name, type);
    }

    /**
     * The model-space vertex position MC transforms: {@code (Position + ModelOffset)} (vec3). ModelOffset is
     * a per-draw DynamicTransforms uniform — zero unless set (block/terrain rendering sets it), so this is
     * the correct, harmless default for position / fog distance. Registers the dynamictransforms import.
     */
    public ShaderExpr modelPosition() {
        return compiler.modelPosition();
    }

    /**
     * Read a fixed interpolated varying in the fragment stage, ensuring the vsh writes it with
     * {@code vshDefault} (unless a vertex varying block already produced it). In a per-node preview
     * (no vertex stage) returns {@code previewDefault}. Used by {@code FragmentInputNode}s.
     */
    public ShaderExpr varyingInput(String name, GlslType type,
                                   Supplier<ShaderExpr> vshDefault, ShaderExpr previewDefault) {
        return compiler.varyingInput(name, type, vshDefault, previewDefault);
    }

    /** World time in seconds, from KilaGraph's engine-globals block (we update it each frame). */
    public ShaderExpr engineTime() {
        return compiler.engineTime();
    }

    /**
     * A {@code KG_Transforms} field accessor (precomputed space matrices + camera, e.g.
     * {@code "ViewMat"}/{@code "IModelViewMat"}/{@code "CameraPos"}), flagging the pipeline to declare +
     * bind the block. {@code type} is the field's GLSL type. Used by the Transform node.
     */
    public ShaderExpr transformField(String field, GlslType type) {
        return compiler.transformField(field, type);
    }

    /**
     * The <b>object&rarr;view</b> matrix (mat4). Prefer this over {@code useBuiltinUniform("ModelViewMat", ...)}
     * whenever the object endpoint of a space conversion is involved: it is an overridable seam, so a
     * pipeline whose object&rarr;world is per-instance rather than baked into the draw pose (GPU instancing —
     * see Photon) reports its real matrix here, while the default is exactly Minecraft's {@code ModelViewMat}.
     */
    public ShaderExpr objectToViewMatrix() {
        return compiler.objectToViewMatrix();
    }

    /** The <b>view&rarr;object</b> matrix (mat4) — the inverse seam of {@link #objectToViewMatrix()}.
     *  Default: KilaGraph's {@code IModelViewMat}. */
    public ShaderExpr viewToObjectMatrix() {
        return compiler.viewToObjectMatrix();
    }

    /** Minecraft's builtin {@code Globals.GameTime} (normalised day fraction, wraps every MC day). */
    public ShaderExpr mcGameTime() {
        return compiler.mcGameTime();
    }

    /** Append a raw statement to the current stage's main() body. */
    public void line(String statement) {
        compiler.line(statement);
    }

    /**
     * Declare a global-scope GLSL helper function {@code glsl} (its full definition) under {@code name}
     * in the current stage, emitted once before {@code main()}. Keyed by name (a re-registration with the
     * same name is ignored — no redefinition); register a callee before its caller. For procedural nodes
     * whose math reads best as a reusable function (noise hashes, the Voronoi cell loop).
     */
    public void function(String name, String glsl) {
        compiler.addFunction(name, glsl);
    }

    /** Convert an expression to a target GLSL type using the standard float/vector rules. */
    public ShaderExpr convert(ShaderExpr expr, GlslType target) {
        return compiler.convert(expr, target);
    }

    public NodeModel node() {
        return node;
    }

    @Nullable
    public NodeModel getNodeModel() {
        return node;
    }
}
