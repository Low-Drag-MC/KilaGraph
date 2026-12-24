package com.lowdragmc.kilagraph.rendertype.runtime;

import com.lowdragmc.kilagraph.Kilagraph;
import com.lowdragmc.kilagraph.rendertype.RenderTypeGraph;
import com.lowdragmc.kilagraph.rendertype.RenderTypeGraphTypes.SamplerAddress;
import com.lowdragmc.kilagraph.rendertype.RenderTypeGraphTypes.SamplerFilter;
import com.lowdragmc.kilagraph.rendertype.compiler.ColorTarget;
import com.lowdragmc.kilagraph.rendertype.compiler.CompiledShaderGraph;
import com.lowdragmc.kilagraph.rendertype.compiler.MaterialUniformLayout;
import com.lowdragmc.kilagraph.rendertype.compiler.SamplerDefault;
import com.lowdragmc.kilagraph.rendertype.compiler.ShaderGraphCompiler;
import com.lowdragmc.kilagraph.rendertype.format.KGVertexFormat;
import com.lowdragmc.kilagraph.rendertype.iris.IrisCompat;
import com.lowdragmc.kilagraph.rendertype.iris.IrisSurfaceRegistry;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.logging.LogUtils;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.BlendFactor;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.BlendOp;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompareOp;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.textures.AddressMode;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.oit.OitStage;
import net.minecraft.client.renderer.pipeline.RenderPipelines;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.texture.MissingTextureAtlasSprite;
import net.minecraft.resources.Identifier;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Turns a {@link CompiledShaderGraph} into a usable {@link RenderType}. The expensive products —
 * generated GLSL + {@link RenderPipeline}s — are cached by the graph's content hash and shared across
 * material instances; each distinct set of textures/uniform values becomes a lightweight
 * {@link RenderTypeGraphMaterial} wrapping its own {@link RenderType} over the shared pipelines.
 *
 * <p><b>Pipelines.</b> One GLSL source serves every pipeline of a graph, its shader defines picking the variant
 * (see {@code ShaderGraphCompiler.assembleFragment}):</p>
 * <ul>
 *   <li>the <b>main</b> pipeline, drawn in Minecraft's passes, which have a single colour attachment;</li>
 *   <li>a <b>colour-targets</b> pipeline when the graph writes extra colour targets, for a pass that has them;</li>
 *   <li>one per {@link OitStage} for a blended material Minecraft's order-independent transparency can express,
 *       drawn in the OIT pass when improved transparency is on. A blend it can't express (multiply, min, invert…)
 *       draws in the solid phase instead, with either transparency setting — as vanilla's own such render types do
 *       (see {@link RenderTypeGraphMaterial#drawsInSolidPhase}).</li>
 * </ul>
 * <p>Each is compiled for the pass it draws in (see {@link KGPipelines}): the main one ahead, for a pass of the
 * graph's colour format with Minecraft's depth ({@link #mainSubpass}), and for any other pass at its first draw there.</p>
 *
 * <p><b>Resource management.</b> Generated pipelines/sources are reference-counted by content hash:
 * {@link #createMaterial} and {@link #createUncompiledMaterial} acquire a reference,
 * {@link RenderTypeGraphMaterial#close()} releases it,
 * and when the last reference drops the pipelines are closed and evicted along with their GLSL source (and the
 * material frees its UBO {@link GpuBuffer}). This bounds both heap and GPU to live materials — important for the
 * live preview, which churns a new hash on every edit. A preview's background build ({@link #buildInBackground})
 * holds no reference until its material is made; one nobody makes a material of is dropped with
 * {@link #abandonBuild}.</p>
 *
 * <p>All methods must run on the render thread (they touch the GPU device / pipeline cache).</p>
 */
public final class RenderTypeFactory {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** The pipelines generated for one graph (see the class javadoc); {@code oit} is empty for a blend
     *  order-independent transparency can't express. */
    public record GeneratedPipelines(RenderPipeline main, @Nullable RenderPipeline colorTargets,
                                     Map<OitStage, RenderPipeline> oit) {
        public List<RenderPipeline> all() {
            List<RenderPipeline> all = new ArrayList<>(5);
            all.add(main);
            if (colorTargets != null) all.add(colorTargets);
            all.addAll(oit.values());
            return all;
        }
    }

    /** Cache: graph content hash -> the pipelines shared by every material of that graph. */
    private static final Map<String, GeneratedPipelines> PIPELINES = new ConcurrentHashMap<>();
    /** Live material references per content hash; entry evicted when it reaches 0. */
    private static final Map<String, Integer> REFCOUNTS = new ConcurrentHashMap<>();
    /** Hashes that failed to compile on the GPU. Content hash is deterministic, so a failed hash
     *  stays failed — skip re-compiling it every frame (and dump its GLSL only once). */
    private static final Set<String> FAILED = ConcurrentHashMap.newKeySet();
    /** Graph hashes already warned about Scene Color/Depth drawn before the capture (self-sampling feedback). */
    private static final Set<String> SCENE_BEFORE_CAPTURE_WARNED = ConcurrentHashMap.newKeySet();
    /** Blend modes already told about drawing in the solid phase. */
    private static final Set<RenderTypeGraph.Settings.BlendMode> SOLID_PHASE_LOGGED = ConcurrentHashMap.newKeySet();
    /** Sources of evicted graphs a background compile still reads, dropped once it is done. Render thread. */
    private static final Map<String, CompletableFuture<?>> SOURCES_IN_USE = new HashMap<>();
    /** Graph hashes already warned about a vertex format the Iris integration can't route (warn once each). */
    private static final Set<String> IRIS_UNROUTED_WARNED = ConcurrentHashMap.newKeySet();
    /** Numbers each material's render type, so two materials of one graph never prepare to equal
     *  {@code PreparedRenderType} records — equal ones share a draw (and so one material's values). */
    private static final AtomicInteger MATERIAL_SERIAL = new AtomicInteger();
    /** What a shaderpack's entity program samples besides our textures: albedo, overlay, lightmap. */
    private static final List<String> SHADERPACK_SAMPLERS = List.of("Sampler0", "Sampler1", "Sampler2");
    private static final Identifier NEUTRAL_WHITE = Identifier.fromNamespaceAndPath(Kilagraph.MODID, "textures/misc/white.png");

    private RenderTypeFactory() {}

    /**
     * Compile {@code graph} and build a material from its compiled defaults. Returns {@code null} if the
     * generated pipeline fails to compile on the GPU. Dynamic per-instance textures/uniforms are set by
     * the caller afterward via {@link RenderTypeGraphMaterial#setTexture}/{@code setUniform}.
     */
    @Nullable
    public static RenderTypeGraphMaterial createMaterial(RenderTypeGraph graph) {
        return createMaterial(graph.createCompiler().compile());
    }

    /**
     * Build a material from an already-compiled graph (avoids recompiling when the caller has it). The
     * material is initialized purely from the graph's compiled defaults — EXPOSED variable defaults into
     * the UBO and {@code samplerDefaults} (else a missing-texture placeholder) into every declared
     * sampler; callers set dynamic values/textures afterward via {@code setUniform}/{@code setTexture}.
     * Compiles the main pipeline on the GPU; returns {@code null} (and cleans up the unreferenced entry) if
     * it is invalid, so callers never draw with a broken pipeline — or when no shader reload has completed yet,
     * so there are no sources to compile against.
     */
    @Nullable
    public static RenderTypeGraphMaterial createMaterial(CompiledShaderGraph compiled) {
        String hash = compiled.contentHash();
        if (FAILED.contains(hash)) return null; // known-bad: don't re-compile / re-spam every frame
        if (reportStageErrors(compiled)) return null;
        GeneratedPipelines pipelines = getOrBuildPipelines(compiled);
        RenderPassLayout.Subpass subpass = mainSubpass(compiled);
        if (!KGPipelines.ensureCompiled(pipelines.main(), subpass)) {
            if (KGPipelines.hasFailed(pipelines.main(), subpass) && FAILED.add(hash)) {
                LOGGER.warn("[KilaGraph] " +
                                "generated pipeline invalid for hash {}.\n--- VERTEX ---\n{}\n--- FRAGMENT ---\n{}",
                        hash, compiled.vertexSource(), compiled.fragmentSource());
            }
            if (!REFCOUNTS.containsKey(hash)) evictGenerated(hash); // nobody references it; drop our entry
            return null;
        }
        // The OIT pipelines are compiled now only when they're about to be drawn — otherwise at their first draw,
        // which skips a pipeline that doesn't compile (see PreparedRenderTypeMixin) rather than failing the frame.
        Map<OitStage, RenderPipeline> oit = pipelines.oit();
        if (Minecraft.getInstance().gameRenderer.useImprovedTransparency() && !compileAll(oit)) {
            LOGGER.warn("[KilaGraph] graph {}: its order-independent transparency pipelines don't compile, "
                    + "so it draws in the solid phase", hash);
            oit = Map.of();
        }
        return buildMaterial(compiled, pipelines, oit, true);
    }

    /**
     * A material for a renderer that draws the graph through pipelines of its own: it keeps the graph's sources
     * registered ({@link DynamicShaderSourceRegistry#shaderId}) for those, and holds its values, to upload with
     * {@link RenderTypeGraphMaterial#prepareUniforms} and bind in the renderer's pass with
     * {@link RenderTypeGraphMaterial#bindCustomUniforms}. Unlike {@link #createMaterial(CompiledShaderGraph)} it
     * compiles nothing — so it can't tell whether the GLSL does — and no shaderpack draws it. Its render type still
     * works, compiling at its first draw. Returns {@code null} when the graph has stage errors.
     */
    @Nullable
    public static RenderTypeGraphMaterial createUncompiledMaterial(CompiledShaderGraph compiled) {
        if (reportStageErrors(compiled)) return null;
        GeneratedPipelines pipelines = getOrBuildPipelines(compiled);
        return buildMaterial(compiled, pipelines, pipelines.oit(), false);
    }

    /** Whether the generated GLSL reads data its stage doesn't have, so it can't be built; logs what. */
    private static boolean reportStageErrors(CompiledShaderGraph compiled) {
        for (var e : compiled.stageErrors()) LOGGER.warn("[KilaGraph] stage error: {}", e.message());
        return compiled.hasStageErrors();
    }

    /** @param drawn whether the material's own render type is what draws it, rather than another renderer */
    private static RenderTypeGraphMaterial buildMaterial(CompiledShaderGraph compiled, GeneratedPipelines pipelines,
                                                         Map<OitStage, RenderPipeline> oit, boolean drawn) {
        String hash = compiled.contentHash();
        RenderTypeGraph.Settings.BlendMode blend = compiled.settings().blend();
        boolean translucent = blend != RenderTypeGraph.Settings.BlendMode.OPAQUE;
        // A blend order-independent transparency can't express draws in the solid phase whatever the transparency
        // setting — as vanilla's own do (its glint, banner patterns) — blending over the opaque scene there.
        boolean solidPhase = translucent && oit.isEmpty();

        // A pack's entity program reads Sampler0/1/2 like a vanilla entity type does; unbound, it reads stale textures.
        boolean irisRouted = irisRouted(compiled);
        boolean hasOverlayCoords = vertexFormat(compiled.settings().vertexFormatElements()).contains("UV1");
        boolean useLightmap = compiled.usesLightmap() || irisRouted;
        boolean useOverlay = compiled.usesOverlay() || irisRouted && hasOverlayCoords;
        RenderPipeline main = pipelines.main();
        RenderSetup.RenderSetupBuilder setup = RenderSetup.builder(stage -> stage == null ? main : oit.get(stage));
        if (irisRouted) {
            setup.withTexture("Sampler0", NEUTRAL_WHITE);
            if (!useOverlay) setup.withTexture("Sampler1", NEUTRAL_WHITE);
        }
        // Baked Sampler2D default textures + sampler params (per-instance dynamic textures are applied
        // later via RenderTypeGraphMaterial.setTexture, re-bound each draw by the mixin).
        Map<String, SamplerDefault> samplerDefaults = compiled.samplerDefaults();
        for (Map.Entry<String, SamplerDefault> e : samplerDefaults.entrySet()) {
            SamplerDefault def = e.getValue();
            setup.withTexture(e.getKey(), def.texture(), () -> gpuSampler(def));
        }
        // Every sampler the pipeline declares MUST be bound at draw (the render pass validates it). Bind a
        // placeholder for any declared sampler not provided and not covered by overlay (Sampler1) / lightmap
        // (Sampler2).
        for (String sampler : compiled.layout().samplers()) {
            if (samplerDefaults.containsKey(sampler)) continue;
            if (sampler.equals("Sampler1") && useOverlay) continue;
            if (sampler.equals("Sampler2") && useLightmap) continue;
            // Scene colour/depth are bound dynamically from SceneCaptureManager each draw, not via RenderSetup.
            if (isSceneSampler(sampler)) continue;
            setup.withTexture(sampler, MissingTextureAtlasSprite.getLocation());
        }
        if (useLightmap) setup.useLightmap();
        if (useOverlay) setup.useOverlay();
        if (compiled.settings().sortOnUpload()) setup.sortOnUpload();
        // Vanilla routes model submits by this; SubmitNodeCollectionMixin applies it to the other submits.
        if (solidPhase) setup.withForcedSolidModelPhase();

        REFCOUNTS.merge(hash, 1, Integer::sum);
        // The graph samples the captured opaque scene — start (and refcount) the capture while this material lives.
        if (compiled.usesSceneColor() || compiled.usesSceneDepth()) {
            SceneCaptureManager.INSTANCE.acquire();
            // Scene Color/Depth sample the capture taken AFTER the solid phase. A material drawn IN it (opaque, or
            // a blend with no order-independent form) draws BEFORE that point, so at its own screen position the
            // capture contains... itself (last frame): a self-sampling feedback loop that renders black with
            // view-dependent fringes (identical in vanilla and under shaderpacks; same constraint as Unity's Scene
            // Color). Warn once per graph.
            if (drawn && (!translucent || solidPhase) && SCENE_BEFORE_CAPTURE_WARNED.add(hash)) {
                Kilagraph.LOGGER.warn("[KilaGraph] graph {} uses Scene Color/Depth but draws in the solid phase "
                        + "(blend mode {}): before the scene capture, so it will sample ITSELF (black feedback). "
                        + "Use a translucent BlendMode.", hash, blend);
            }
        }
        if (drawn && solidPhase && SOLID_PHASE_LOGGED.add(blend)) {
            LOGGER.info("[KilaGraph] blend mode {} has no order-independent form: its materials draw in the solid "
                    + "phase, blending over the opaque scene", blend);
        }
        String name = Kilagraph.MODID + ":graph/" + hash + "/" + MATERIAL_SERIAL.incrementAndGet();
        RenderType renderType = RenderType.create(name, setup.createRenderSetup());
        // UBOs only the injection snippet needs (fragment reconstructions — e.g. Fresnel's viewDir pulls
        // KG_Globals.ScreenSize only under injection), bound only while a shaderpack draws the material.
        List<ShaderUniformBlock> injectionOnly = new ArrayList<>();
        if (compiled.injectionSnippet() != null) {
            for (ShaderUniformBlock block : compiled.injectionSnippet().uniformBlocks()) {
                boolean inMain = compiled.uniformBlocks().stream()
                        .anyMatch(b -> b.uboName().equals(block.uboName()));
                if (!inMain) injectionOnly.add(block);
            }
        }
        RenderTypeGraphMaterial material = new RenderTypeGraphMaterial(
                renderType, compiled.layout(), compiled.uniformBlocks(), injectionOnly, hash,
                compiled.uniformFields(), compiled.variableSamplers(), buildMaterialTextures(compiled),
                compiled.usesSceneColor(), compiled.usesSceneDepth(), solidPhase);
        material.setInstanceLayout(KGInstanceLayout.of(compiled.instanceAttributes()));
        material.setColorTargets(compiled.settings().colorFormat(), compiled.colorTargets(), pipelines.colorTargets());
        // Bake EXPOSED-variable defaults into the material UBO; callers may override later via setUniform.
        for (Map.Entry<String, float[]> e : compiled.uniformDefaults().entrySet()) {
            material.setUniformField(e.getKey(), e.getValue());
        }
        if (!drawn || compiled.preview()) return material; // no pack program draws it
        // A shaderpack draws a routed graph with its entity program, running our shading there; a graph whose surface
        // isn't injectable (id 0) still is, with the pack's own albedo.
        if (irisRouted) {
            int surface = IrisSurfaceRegistry.register(compiled);
            material.setIrisSurfaceId(surface);
            IrisCompat.assignToEntities(pipelines.main(), translucent, compiled.alphaDiscards(), surface);
            // The reload injecting a new surface runs from the client tick (IrisCompat.reloadShadersIfStale):
            // reloading mid-frame crashes the world pipeline.
        } else if (IrisCompat.ENABLED && IRIS_UNROUTED_WARNED.add(hash)) {
            LOGGER.warn("[KilaGraph][Iris] graph {} is not drawn in the level while a shaderpack is in use: the pack's "
                    + "entity program, which would draw it, {}", hash, compiled.instanceAttributes().isEmpty()
                    ? "needs a vertex format with Position (this graph's: " + compiled.settings().vertexFormatElements() + ")"
                    : "has no instance data");
        }
        return material;
    }

    /**
     * Compile what {@link #createMaterial(CompiledShaderGraph)} would, off the render thread, so that it doesn't wait
     * later; call again (on later frames) until it isn't {@code COMPILING}. A {@code FAILED} build is reported by that
     * createMaterial, which returns {@code null}. Drop a build nobody will make a material of with
     * {@link #abandonBuild}.
     */
    public static KGPipelines.State buildInBackground(CompiledShaderGraph compiled) {
        if (FAILED.contains(compiled.contentHash()) || compiled.hasStageErrors()) return KGPipelines.State.FAILED;
        GeneratedPipelines pipelines = getOrBuildPipelines(compiled);
        KGPipelines.State main = KGPipelines.compileInBackground(pipelines.main(), mainSubpass(compiled));
        boolean oitCompiling = false;
        if (Minecraft.getInstance().gameRenderer.useImprovedTransparency()) {
            for (Map.Entry<OitStage, RenderPipeline> e : pipelines.oit().entrySet()) {
                oitCompiling |= KGPipelines.compileInBackground(e.getValue(), e.getKey().subpass())
                        == KGPipelines.State.COMPILING;
            }
        }
        // An OIT pipeline that fails doesn't fail the build: the material draws without them.
        return main == KGPipelines.State.COMPILED && oitCompiling ? KGPipelines.State.COMPILING : main;
    }

    /** Drop {@link #buildInBackground}'s pipelines and sources unless a material uses them. */
    public static void abandonBuild(CompiledShaderGraph compiled) {
        String hash = compiled.contentHash();
        if (!REFCOUNTS.containsKey(hash) && PIPELINES.containsKey(hash)) evictGenerated(hash);
    }

    private static boolean compileAll(Map<OitStage, RenderPipeline> oit) {
        return oit.entrySet().stream().allMatch(e -> KGPipelines.ensureCompiled(e.getValue(), e.getKey().subpass()));
    }

    /** The pass a graph's main pipeline is compiled ahead for: into its colour format, over Minecraft's depth. */
    public static RenderPassLayout.Subpass mainSubpass(CompiledShaderGraph compiled) {
        return KGPassLayouts.of(GpuFormat.valueOf(compiled.settings().colorFormat().gpuFormat), GpuFormat.D32_FLOAT)
                .subpass(0);
    }

    /** Release a material's reference to its generated pipelines; evict when the last one drops. */
    static void release(String contentHash) {
        REFCOUNTS.compute(contentHash, (h, count) -> {
            if (count == null) return null;
            if (count <= 1) {
                evictGenerated(h);
                return null;
            }
            return count - 1;
        });
    }

    /** Close a graph's pipelines and drop them + their GLSL source. */
    private static void evictGenerated(String contentHash) {
        GeneratedPipelines pipelines = PIPELINES.remove(contentHash);
        List<CompletableFuture<?>> compiling = new ArrayList<>();
        if (pipelines != null) {
            for (RenderPipeline pipeline : pipelines.all()) compiling.addAll(KGPipelines.evict(pipeline));
            IrisCompat.forget(pipelines.main());
        }
        if (compiling.isEmpty()) {
            unregisterSources(contentHash);
        } else {
            // A background compile still reads them: drop them once it is done (dropUnusedSources).
            SOURCES_IN_USE.put(contentHash, CompletableFuture.allOf(compiling.toArray(CompletableFuture[]::new)));
        }
    }

    /** Drop the sources of evicted graphs whose background compiles are done — unless the graph was built again
     *  meanwhile. Render thread, once a frame. */
    public static void dropUnusedSources() {
        SOURCES_IN_USE.entrySet().removeIf(entry -> {
            if (!entry.getValue().isDone()) return false;
            if (!PIPELINES.containsKey(entry.getKey())) unregisterSources(entry.getKey());
            return true;
        });
    }

    private static void unregisterSources(String contentHash) {
        DynamicShaderSourceRegistry.unregister(DynamicShaderSourceRegistry.shaderId(contentHash));
    }

    /** The cached pipelines for this compiled graph, building + registering its GLSL on first use. */
    public static GeneratedPipelines getOrBuildPipelines(CompiledShaderGraph compiled) {
        return PIPELINES.computeIfAbsent(compiled.contentHash(), hash -> buildPipelines(compiled));
    }

    private static GeneratedPipelines buildPipelines(CompiledShaderGraph compiled) {
        String hash = compiled.contentHash();
        Identifier shaderId = DynamicShaderSourceRegistry.shaderId(hash);
        DynamicShaderSourceRegistry.register(shaderId, compiled.vertexSource(), compiled.fragmentSource());

        RenderTypeGraph.Settings settings = compiled.settings();
        // Everything but the colour targets and the depth state, which the OIT phases set their own way.
        RenderPipeline.Builder base = RenderPipeline.builder()
                .withVertexShader(shaderId)
                .withFragmentShader(shaderId)
                .withVertexBinding(0, vertexFormat(settings.vertexFormatElements()))
                .withPrimitiveTopology(primitiveTopology(settings.vertexFormatMode()))
                .withCull(settings.cull());
        KGInstanceLayout instances = KGInstanceLayout.of(compiled.instanceAttributes());
        if (instances != null) base.withVertexBinding(1, instances.format());
        for (BindGroupLayout layout : bindGroupLayouts(compiled)) base.withBindGroupLayout(layout);
        RenderPipeline.Snippet snippet = base.buildSnippet();

        Optional<BlendFunction> blend = blendFunction(settings.blend());
        // The same for every target: a pipeline has one blend function.
        ColorTargetState target = new ColorTargetState(blend, ColorTargetState.WRITE_ALL);
        RenderPipeline.Builder mainBuilder = RenderPipeline.builder(snippet)
                .withLocation(Identifier.fromNamespaceAndPath(Kilagraph.MODID, "pipeline/" + hash))
                .withColorTargetState(target)
                .withDepthStencilState(depthState(settings));
        if (irisRouted(compiled)) {
            // Iris leaves a sampler the pipeline doesn't declare out of its program's.
            for (String sampler : SHADERPACK_SAMPLERS) {
                if (compiled.layout().samplers().contains(sampler)) continue;
                mainBuilder.withBindGroupLayout(bindGroupLayout(sampler, UniformType.COMBINED_IMAGE_SAMPLER));
            }
        }
        RenderPipeline main = mainBuilder.build();
        RenderPipeline colorTargets = null;
        if (!compiled.colorTargets().isEmpty()) {
            RenderPipeline.Builder b = RenderPipeline.builder(snippet)
                    .withLocation(Identifier.fromNamespaceAndPath(Kilagraph.MODID, "pipeline/" + hash + "_color_targets"))
                    .withShaderDefine(ShaderGraphCompiler.COLOR_TARGETS_DEFINE)
                    .withColorTargetState(target)
                    .withDepthStencilState(depthState(settings));
            for (ColorTarget extra : compiled.colorTargets()) b.withColorTargetState(extra.location(), target);
            colorTargets = b.build();
        }
        return new GeneratedPipelines(main, colorTargets, oitPipelines(settings, snippet, hash));
    }

    /** Whether a shaderpack draws {@code compiled}'s geometry with its own entity program
     *  ({@link IrisCompat#assignToEntities}), which has no per-instance data. */
    private static boolean irisRouted(CompiledShaderGraph compiled) {
        return IrisCompat.ENABLED && compiled.instanceAttributes().isEmpty()
                && IrisCompat.supportsVertexFormat(vertexFormat(compiled.settings().vertexFormatElements()));
    }

    /** How a blend mode is drawn in the OIT phases; {@code null}: it can't be (it depends on what's behind). */
    private record OitBlend(boolean additive, @Nullable String define) {}

    @Nullable
    private static OitBlend oitBlend(RenderTypeGraph.Settings.BlendMode blend) {
        return switch (blend) {
            case TRANSLUCENT, ENTITY_OUTLINE_BLIT -> new OitBlend(false, null);
            case TRANSLUCENT_PREMULTIPLIED_ALPHA -> new OitBlend(false, ShaderGraphCompiler.PREMULTIPLIED_ALPHA_DEFINE);
            // (SRC_ALPHA, ONE) colour — OVERLAY only differs in the alpha channel, which the main target doesn't show.
            case LIGHTNING, OVERLAY -> new OitBlend(true, null);
            case ADDITIVE -> new OitBlend(true, ShaderGraphCompiler.ADDITIVE_ONE_DEFINE);
            case OPAQUE, GLINT, INVERT, MULTIPLY, SUBTRACT, MIN, MAX -> null;
        };
    }

    private static Map<OitStage, RenderPipeline> oitPipelines(RenderTypeGraph.Settings settings,
                                                              RenderPipeline.Snippet snippet, String hash) {
        OitBlend oit = oitBlend(settings.blend());
        if (oit == null) return Map.of();
        Map<OitStage, RenderPipeline> pipelines = new EnumMap<>(OitStage.class);
        for (OitStage stage : OitStage.values()) {
            RenderPipeline.Builder builder = RenderPipeline.builder(snippet, switch (stage) {
                        case DEPTH_BOUNDS -> RenderPipelines.OIT_DEPTH_BOUNDS_SNIPPET;
                        case TRANSMITTANCE -> RenderPipelines.OIT_TRANSMITTANCE_SNIPPET;
                        case ACCUMULATE -> RenderPipelines.OIT_ACCUMULATE_SNIPPET;
                    })
                    .withLocation(Identifier.fromNamespaceAndPath(Kilagraph.MODID,
                            "pipeline/" + hash + "_oit_" + stage.name().toLowerCase(Locale.ROOT)))
                    // Every stage tests depth like the material does, and none of them writes it.
                    .withDepthStencilState(depthState(settings, false));
            if (oit.additive()) builder.withShaderDefine("OIT_ADDITIVE");
            if (oit.define() != null) builder.withShaderDefine(oit.define());
            pipelines.put(stage, builder.build());
        }
        return pipelines;
    }

    /**
     * The bind group layouts of a pipeline running {@code compiled}'s GLSL: one per uniform it declares (the
     * Minecraft blocks its includes declare, {@code KG_Material}, the KilaGraph-managed blocks, the samplers).
     * One layout each, so one Minecraft also adds (the OIT phases' {@code Globals}/{@code Projection}) is the
     * same layout rather than a duplicate name.
     */
    public static List<BindGroupLayout> bindGroupLayouts(CompiledShaderGraph compiled) {
        Map<String, UniformType> uniforms = new LinkedHashMap<>();
        for (String ubo : compiled.builtinUniforms()) uniforms.put(ubo, UniformType.UNIFORM_BUFFER);
        if (!compiled.layout().isEmpty()) uniforms.put(MaterialUniformLayout.UBO_NAME, UniformType.UNIFORM_BUFFER);
        for (ShaderUniformBlock block : compiled.uniformBlocks()) uniforms.put(block.uboName(), UniformType.UNIFORM_BUFFER);
        for (String sampler : compiled.layout().samplers()) uniforms.put(sampler, UniformType.COMBINED_IMAGE_SAMPLER);
        List<BindGroupLayout> layouts = new ArrayList<>(uniforms.size());
        uniforms.forEach((name, type) -> layouts.add(bindGroupLayout(name, type)));
        return layouts;
    }

    private static BindGroupLayout bindGroupLayout(String name, UniformType type) {
        return BindGroupLayout.builder().withUniform(name, type).build();
    }

    /**
     * The material's dynamic sampler map (sampler name -> texture + params): every graph sampler the
     * material manages, excluding overlay/lightmap (vanilla-owned), defaulting to the baked default or
     * the missing-texture. Used at build and on {@link RenderTypeGraphMaterial#refreshDefaults} (a
     * value-only graph edit changes these but not the GLSL/content hash, so the material re-bakes them
     * without a pipeline rebuild).
     */
    public static Map<String, SamplerDefault> buildMaterialTextures(CompiledShaderGraph compiled) {
        Map<String, SamplerDefault> textures = new HashMap<>();
        for (String sampler : compiled.layout().samplers()) {
            if (sampler.equals("Sampler1") && compiled.usesOverlay()) continue;
            if (sampler.equals("Sampler2") && compiled.usesLightmap()) continue;
            if (isSceneSampler(sampler)) continue; // bound from SceneCaptureManager, not TextureManager
            textures.put(sampler, compiled.samplerDefaults().getOrDefault(sampler, SamplerDefault.missing()));
        }
        return textures;
    }

    /** Whether {@code sampler} is one of the captured scene samplers (bound dynamically, not via RenderSetup). */
    private static boolean isSceneSampler(String sampler) {
        return sampler.equals(ShaderGraphCompiler.SCENE_COLOR_SAMPLER)
                || sampler.equals(ShaderGraphCompiler.SCENE_DEPTH_SAMPLER);
    }

    /** Build the GPU sampler for a {@link SamplerDefault}, mapping KilaGraph's enums to renderpearl's. */
    public static GpuSampler gpuSampler(SamplerDefault def) {
        FilterMode filter = def.filter() == SamplerFilter.LINEAR ? FilterMode.LINEAR : FilterMode.NEAREST;
        AddressMode address = def.address() == SamplerAddress.REPEAT ? AddressMode.REPEAT : AddressMode.CLAMP_TO_EDGE;
        return RenderSystem.getSamplerCache().getSampler(address, address, filter, filter, def.mipmap());
    }

    // ---- Settings -> pipeline state mapping --------------------------------------------------

    public static VertexFormat vertexFormat(List<String> elementKeys) {
        return KGVertexFormat.of(elementKeys);
    }

    public static PrimitiveTopology primitiveTopology(RenderTypeGraph.Settings.VertexFormatMode mode) {
        return switch (mode) {
            case QUADS -> PrimitiveTopology.QUADS;
            case TRIANGLES -> PrimitiveTopology.TRIANGLES;
            case TRIANGLE_STRIP -> PrimitiveTopology.TRIANGLE_STRIP;
            case LINES -> PrimitiveTopology.LINES;
            case LINE_STRIP -> PrimitiveTopology.DEBUG_LINE_STRIP;
        };
    }

    private static Optional<BlendFunction> blendFunction(RenderTypeGraph.Settings.BlendMode blend) {
        return switch (blend) {
            case OPAQUE -> Optional.empty();
            case TRANSLUCENT -> Optional.of(BlendFunction.TRANSLUCENT);
            case ADDITIVE -> Optional.of(BlendFunction.ADDITIVE);
            case LIGHTNING -> Optional.of(BlendFunction.LIGHTNING);
            case GLINT -> Optional.of(BlendFunction.GLINT);
            case OVERLAY -> Optional.of(BlendFunction.OVERLAY);
            case TRANSLUCENT_PREMULTIPLIED_ALPHA -> Optional.of(BlendFunction.TRANSLUCENT_PREMULTIPLIED_ALPHA);
            case ENTITY_OUTLINE_BLIT -> Optional.of(BlendFunction.ENTITY_OUTLINE_BLIT);
            case INVERT -> Optional.of(BlendFunction.INVERT);
            // The colour operations below keep the destination alpha.
            case MULTIPLY -> Optional.of(colorOp(BlendFactor.DST_COLOR, BlendFactor.ZERO, BlendOp.ADD));
            case SUBTRACT -> Optional.of(colorOp(BlendFactor.ONE, BlendFactor.ONE, BlendOp.REVERSE_SUBTRACT));
            case MIN -> Optional.of(colorOp(BlendFactor.ONE, BlendFactor.ONE, BlendOp.MIN));
            case MAX -> Optional.of(colorOp(BlendFactor.ONE, BlendFactor.ONE, BlendOp.MAX));
        };
    }

    private static BlendFunction colorOp(BlendFactor src, BlendFactor dst, BlendOp op) {
        return new BlendFunction(src, dst, op, BlendFactor.ZERO, BlendFactor.ONE, BlendOp.ADD);
    }

    private static DepthStencilState depthState(RenderTypeGraph.Settings settings) {
        return depthState(settings, settings.depthWrite());
    }

    /** Minecraft renders reversed-Z, so "nearer" ({@code LEQUAL}/{@code LESS}) is a greater-than compare, and a
     *  positive bias pulls toward the camera. */
    private static DepthStencilState depthState(RenderTypeGraph.Settings settings, boolean depthWrite) {
        CompareOp op = switch (settings.depthTest()) {
            case LEQUAL -> CompareOp.GREATER_THAN_OR_EQUAL;
            case LESS -> CompareOp.GREATER_THAN;
            case EQUAL -> CompareOp.EQUAL;
            case ALWAYS, NONE -> CompareOp.ALWAYS_PASS;
        };
        float factor = settings.depthOffsetFactor(), units = settings.depthOffsetUnits();
        // Minecraft's Vulkan backend only enables depth bias when both are non-zero (GL: either).
        if ((factor == 0) != (units == 0)) {
            if (factor == 0) factor = Float.MIN_VALUE;
            else units = Float.MIN_VALUE;
        }
        return new DepthStencilState(op, depthWrite, factor, units);
    }
}
