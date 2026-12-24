package com.lowdragmc.kilagraph.rendertype.iris;

import com.lowdragmc.kilagraph.mixin.iris.IrisMixinPlugin;
import com.lowdragmc.kilagraph.mixin.iris.IrisPipelinesAccessor;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.logging.LogUtils;
import com.mojang.renderpearl.api.textures.GpuTexture;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Soft bridge to the Iris public API ({@code net.irisshaders.iris.api.v0}). Iris is an optional
 * dependency (dev-only, not bundled), so every Iris reference is isolated in
 * the nested {@link Api} holder, which is only class-loaded when a method is actually called — and those
 * calls are all guarded by {@link #LOADED}. When Iris is absent the holder never loads, so there is no
 * {@code NoClassDefFoundError}.
 */
public final class IrisCompat {

    /** Whether Iris is on the classpath. Checked without initializing the class (no side effects). */
    public static final boolean LOADED = detect();

    /** Master kill-switch: Iris present <em>and</em> the integration not disabled via
     *  {@code -Dkilagraph.iris.disabled=true}. Read once at class init (toggling requires a restart);
     *  {@code IrisMixinPlugin} reads the same property independently at mixin-bootstrap, so with the switch
     *  off neither the mixins nor any runtime path runs — KilaGraph behaves as if Iris were absent. */
    public static final boolean ENABLED = LOADED && !Boolean.getBoolean("kilagraph.iris.disabled");

    /** The pipelines assigned to a pack program, with the surface their draws select there (0: the pack's own shading).
     *  Render thread. {@link #forget} drops them; weak, for one that is never evicted. */
    private static final Map<RenderPipeline, Integer> SURFACES = new WeakHashMap<>();

    private static final Logger LOGGER = LogUtils.getLogger();
    /** Quiet gap after the last new surface before we reload, so a burst coalesces into one recompile. */
    private static final long RELOAD_DEBOUNCE_NANOS = 300_000_000L; // 300 ms
    /** Cooldown between <em>failed</em> reload attempts, and the cap after which we give up. */
    private static final long RETRY_COOLDOWN_NANOS = 5_000_000_000L; // 5 s
    private static final int MAX_RELOAD_ATTEMPTS = 5;

    /** Behavioural dead-seam latch: a reload demonstrably never reached {@code IrisShaderInjector} (the
     *  {@code MixinExtendedShader} injection point silently missed under {@code require=0}), or reloads keep
     *  failing — stop requesting reloads; KilaGraph geometry keeps rendering as shaderpack passthrough.
     *  Self-healing: {@link #seamAlive()} clears it the moment the injector provably runs again. */
    private static volatile boolean seamDead;
    private static boolean warnedCannotInject;
    private static long retryBackoffUntilNanos;
    private static int failedReloadAttempts;

    private IrisCompat() {}

    private static boolean detect() {
        try {
            Class.forName("net.irisshaders.iris.api.v0.IrisApi", false, IrisCompat.class.getClassLoader());
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** True only when the integration is enabled <em>and</em> a shaderpack is currently active. */
    public static boolean isShaderPackInUse() {
        return ENABLED && Api.shaderPackInUse();
    }

    /** Whether our surfaces may be put into a pack's programs: only when what a draw then needs is supplied too. */
    static boolean canInject() {
        if (IrisMixinPlugin.providesBlocks()) return true;
        if (!warnedCannotInject) {
            warnedCannotInject = true;
            LOGGER.error("[KilaGraph][Iris] MixinExtendedShader did not apply (Iris internals changed?) — integration "
                    + "degraded: KilaGraph materials render with the shaderpack's own shading; the pack is unaffected.");
        }
        return false;
    }

    /** Whether our geometry is drawn with the Iris program {@code programName}, the only programs our surfaces are
     *  injected into. */
    public static boolean drawsWith(String programName) {
        return ENABLED && Api.PROGRAMS.contains(programName);
    }

    /** Number of KilaGraph pipelines registered with Iris (diagnostics). */
    public static int assignedCount() {
        return SURFACES.size();
    }

    /** The surface the draws of {@code pipeline} select in a pack program; 0 = none of ours. */
    static int surfaceOf(RenderPipeline pipeline) {
        return SURFACES.getOrDefault(pipeline, 0);
    }

    /** How many draws so far ran one of our surfaces inside a shaderpack program (diagnostics). */
    public static long injectedDraws() {
        return ENABLED ? IrisPrograms.injectedDraws() : 0;
    }

    /**
     * Whether a shaderpack's entity program can draw geometry of {@code format}. Iris binds a program's attributes by
     * name and gives one the format lacks a neutral value, so all it takes is a position — a missing overlay
     * coordinate reads the overlay's first texel though, so such a graph binds a neutral overlay instead
     * ({@code RenderTypeFactory}).
     */
    public static boolean supportsVertexFormat(VertexFormat format) {
        return format.contains("Position");
    }

    /**
     * Route the draws of {@code pipeline} through the shaderpack's entities gbuffers program while a pack is active —
     * {@code ENTITIES_TRANSLUCENT} when {@code translucent}, {@code ENTITIES_CUTOUT} when the graph alpha-discards,
     * else {@code ENTITIES_SOLID} — running the surface {@code surfaceId} there. Iris skips the draws of a pipeline it
     * has no program for. No-op without Iris.
     *
     * <p>Note the CUTOUT-keyed pack program applies <em>its own</em> alpha test (typically 0.1), not the
     * graph's configured cutoff — an exact cutoff is unreachable inside a pack-owned program; the injection
     * snippet deliberately drops the graph's own {@code discard} for the same reason (the pack tests the
     * alpha our surface returns).</p>
     *
     * <p><b>Why not the public {@code IrisApi.assignPipeline(.., IrisProgram.ENTITIES)}?</b> That routes
     * through {@code ShaderKey.findBestMatch}, which for the ENTITIES program returns the <em>alpha-tested</em>
     * key {@code ENTITIES_ALPHA}, whose alpha test discarded <em>all</em> our fragments. We instead assign the
     * internal {@code ShaderKey} directly.</p>
     */
    public static void assignToEntities(RenderPipeline pipeline, boolean translucent, boolean cutout, int surfaceId) {
        if (ENABLED && SURFACES.put(pipeline, surfaceId) == null) Api.assignEntities(pipeline, translucent, cutout);
    }

    /**
     * {@code pipeline} was evicted: drop its assignment, which Iris would keep — compiling it for every pack loaded —
     * for as long as the game runs, and what the current pack compiled for it.
     */
    public static void forget(RenderPipeline pipeline) {
        if (!ENABLED || SURFACES.remove(pipeline) == null) return;
        try {
            IrisPipelinesAccessor.kilagraph$main().remove(pipeline);
            IrisPipelinesAccessor.kilagraph$shadow().remove(pipeline);
            IrisPipelinesAccessor.kilagraph$variants().remove(pipeline);
            IrisPrograms.release(pipeline);
        } catch (Throwable t) {
            LOGGER.debug("[KilaGraph][Iris] could not release {}", pipeline.getLocation(), t);
        }
    }

    /**
     * Run {@code task} — building or drawing geometry kept across frames — without Iris adding its own attributes to
     * the vertex formats, which it does only while the level renders with a pack: a mesh must be drawn in the format
     * it was built in.
     */
    public static void withPlainVertexFormats(Runnable task) {
        if (ENABLED) Api.withPlainVertexFormats(task);
        else task.run();
    }

    /** Per-client-tick housekeeping (driven by {@code IrisDebugCommand.onClientTick}): the staleness reload. */
    public static void clientTick() {
        if (ENABLED) reloadShadersIfStale();
    }

    /** Proof the injection seam works (called from {@code IrisShaderInjector.inject}) —
     *  clears the behavioural dead-seam latch so a transient failure self-heals. */
    static void seamAlive() {
        seamDead = false;
    }

    /**
     * Reload the shaderpack if the live {@link IrisSurfaceRegistry} has advanced past what the current programs
     * were injected with (a new world graph appeared since they compiled, e.g. a material created lazily after
     * the pack loaded) — so its programs are built again with the new
     * {@code kg_surface_<id>} in. Until then that geometry hits the dispatch fallback (a black surface).
     *
     * <p><b>Must be called from the client tick</b> (see {@link #clientTick}), NOT mid-frame:
     * {@code Iris.reload()} destroys + recreates the world rendering pipeline, and doing that during
     * {@code renderLevel} crashes ({@code Tried to use a destroyed world rendering pipeline}). The tick is the
     * same safe point Iris uses for its own reload keybind.</p>
     *
     * <p><b>Success is verified, not assumed:</b> only when the post-reload
     * {@code IrisShaderInjector.lastInjectedGeneration()} caught up is the staleness considered cleared. A
     * reload that ran with a pack active yet never reached our injector proves the mixin seam is dead
     * ({@code require=0} silently missed its injection point) → {@link #seamDead}, stop reloading. A throwing
     * reload retries after a cooldown, up to {@link #MAX_RELOAD_ATTEMPTS} consecutive failures.</p>
     */
    public static void reloadShadersIfStale() {
        if (!isShaderPackInUse()) return;
        if (seamDead || !canInject()) return;
        int generation = IrisSurfaceRegistry.generation();
        if (IrisShaderInjector.lastInjectedGeneration() >= generation) return; // programs already current
        // Debounce: wait for a quiet gap after the last new surface so a burst of new graphs (cycling
        // holograms, live editing) coalesces into ONE recompile instead of one per graph.
        if (System.nanoTime() - IrisSurfaceRegistry.lastChangeNanos() < RELOAD_DEBOUNCE_NANOS) return;
        if (System.nanoTime() < retryBackoffUntilNanos) return; // cooling down after a failed attempt
        try {
            long start = System.nanoTime();
            Api.reload();
            if (IrisShaderInjector.lastInjectedGeneration() >= generation) {
                failedReloadAttempts = 0;
                LOGGER.info("[KilaGraph][Iris] reloaded shaderpack to inject new surface(s) ({} live) in {} ms",
                        IrisSurfaceRegistry.snapshot().size(), (System.nanoTime() - start) / 1_000_000);
            } else if (Api.shaderPackInUse()) {
                seamDead = true;
                LOGGER.error("[KilaGraph][Iris] shaderpack reloaded but the injection seam never ran "
                        + "(MixinExtendedShader's injection point missed?) — degrading to passthrough: "
                        + "KilaGraph materials keep rendering without graph shading; the pack is unaffected.");
            }
            // else: the pack was toggled off during the reload — nothing to verify; retry when it's back.
        } catch (Exception e) {
            if (++failedReloadAttempts >= MAX_RELOAD_ATTEMPTS) {
                seamDead = true;
                LOGGER.error("[KilaGraph][Iris] {} consecutive shaderpack reload failures — giving up "
                        + "(new surfaces stay passthrough until a manual shader reload)", failedReloadAttempts, e);
            } else {
                retryBackoffUntilNanos = System.nanoTime() + RETRY_COOLDOWN_NANOS;
                LOGGER.warn("[KilaGraph][Iris] shaderpack reload failed — retrying in 5s", e);
            }
        }
    }

    /**
     * The texture the world is being drawn into while a shaderpack is active: Iris's first colour buffer, on the side
     * the current phase writes (Minecraft's main colour target is stale until Iris's final pass). {@code null} without
     * a pack, or should Iris's internals change — the caller then captures Minecraft's. Fetch it every frame: a pack
     * reload, resize or dimension change replaces it.
     */
    @Nullable
    public static GpuTexture worldColorTexture() {
        if (!isShaderPackInUse()) return null;
        try {
            return Api.worldColorTexture();
        } catch (Exception e) {
            return null;
        }
    }

    /** Holder for the actual Iris calls — loaded lazily, only when {@link #LOADED} is true. */
    private static final class Api {
        /** The keys our pipelines are assigned to; the shadow pass's is alpha-tested, as for vanilla's entities. */
        private static final net.irisshaders.iris.pipeline.programs.ShaderKey SOLID =
                net.irisshaders.iris.pipeline.programs.ShaderKey.ENTITIES_SOLID;
        private static final net.irisshaders.iris.pipeline.programs.ShaderKey CUTOUT =
                net.irisshaders.iris.pipeline.programs.ShaderKey.ENTITIES_CUTOUT;
        private static final net.irisshaders.iris.pipeline.programs.ShaderKey TRANSLUCENT =
                net.irisshaders.iris.pipeline.programs.ShaderKey.ENTITIES_TRANSLUCENT;
        private static final net.irisshaders.iris.pipeline.programs.ShaderKey SHADOW =
                net.irisshaders.iris.pipeline.programs.ShaderKey.SHADOW_ENTITIES_CUTOUT;
        /** The names Iris compiles their programs under. */
        static final Set<String> PROGRAMS = Set.of(SOLID.getName(), CUTOUT.getName(), TRANSLUCENT.getName(),
                SHADOW.getName());

        static boolean shaderPackInUse() {
            return net.irisshaders.iris.api.v0.IrisApi.getInstance().isShaderPackInUse();
        }

        static void reload() throws java.io.IOException {
            net.irisshaders.iris.Iris.reload();
        }

        static void assignEntities(RenderPipeline pipeline, boolean translucent, boolean cutout) {
            net.irisshaders.iris.pipeline.IrisPipelines.assignPipeline(pipeline,
                    translucent ? TRANSLUCENT : cutout ? CUTOUT : SOLID);
            net.irisshaders.iris.pipeline.IrisPipelines.assignPipelineShadow(pipeline, SHADOW);
        }

        /** Cached {@link java.lang.reflect.Field} for {@code IrisRenderingPipeline.renderTargets} — the ONE
         *  private member this integration reads (everything else in the chain is public API/classes). */
        private static java.lang.reflect.Field renderTargetsField;

        static @Nullable GpuTexture worldColorTexture() throws ReflectiveOperationException {
            var pipeline = net.irisshaders.iris.Iris.getPipelineManager().getPipelineNullable();
            if (!(pipeline instanceof net.irisshaders.iris.pipeline.IrisRenderingPipeline irp)) return null;
            if (renderTargetsField == null) {
                var f = net.irisshaders.iris.pipeline.IrisRenderingPipeline.class.getDeclaredField("renderTargets");
                f.setAccessible(true);
                renderTargetsField = f;
            }
            var targets = (net.irisshaders.iris.targets.RenderTargets) renderTargetsField.get(irp);
            if (targets == null) return null;
            boolean alt = irp.getWorldTargets().getFlippedBuffers(irp.getWorldTargetPhase()).contains(0);
            return targets.getOrCreate(0).getTextureView(alt, false).texture();
        }

        static void withPlainVertexFormats(Runnable task) {
            var skip = net.irisshaders.iris.vertices.ImmediateState.skipExtension;
            boolean before = skip.get();
            skip.set(true);
            try {
                task.run();
            } finally {
                skip.set(before);
            }
        }
    }
}
