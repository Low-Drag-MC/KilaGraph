package com.lowdragmc.kilagraph.rendertype.iris;

import com.lowdragmc.kilagraph.mixin.iris.BlendModeOverrideAccessor;
import com.lowdragmc.kilagraph.mixin.iris.IrisRenderingPipelineAccessor;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.shaders.Program;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.logging.LogUtils;
import net.irisshaders.iris.Iris;
import net.irisshaders.iris.gl.blending.AlphaTest;
import net.irisshaders.iris.gl.blending.BlendMode;
import net.irisshaders.iris.gl.blending.BlendModeOverride;
import net.irisshaders.iris.gl.program.IrisProgramTypes;
import net.irisshaders.iris.gl.state.ShaderAttributeInputs;
import net.irisshaders.iris.pipeline.IrisRenderingPipeline;
import net.irisshaders.iris.pipeline.WorldRenderingPipeline;
import net.irisshaders.iris.pipeline.programs.ShaderKey;
import net.irisshaders.iris.pipeline.transform.PatchShaderType;
import net.irisshaders.iris.pipeline.transform.TransformPatcher;
import net.irisshaders.iris.shaderpack.loading.ProgramId;
import net.irisshaders.iris.shaderpack.programs.ProgramSource;
import net.irisshaders.iris.shaderpack.properties.ProgramDirectives;
import net.minecraft.Util;
import net.minecraft.client.renderer.ShaderInstance;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.opengl.ARBParallelShaderCompile;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GLCapabilities;
import org.lwjgl.opengl.KHRParallelShaderCompile;
import org.slf4j.Logger;

import java.io.IOException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.RejectedExecutionException;

/**
 * Per-material variants of the shader pack's own gbuffer and shadow programs, compiled at runtime from the pack's
 * source plus a {@link PackVariantSpec}'s rewrite, without reloading Iris.
 *
 * <p>A variant is built by the pipeline's own {@code createShader} / {@code createShadowShader}, so it is an Iris
 * {@code ExtendedShader}: Iris gives it the pack program's framebuffers, samplers, uniforms, blend and alpha test,
 * draws it in the gbuffers / shadow map like the pack's own, and destroys it with the pipeline. Never close one.</p>
 *
 * <p>Built in steps so a frame waits for the compiler as little as it can: {@link #request} patches the sources (an
 * LRU hit in Iris) and rewrites them on a background thread; {@link #pump}, once per frame, hands rewritten stages to
 * the driver, which compiles and links them in the background, where {@code KHR/ARB_parallel_shader_compile} is
 * supported; then it has Iris make its shader of the ones the driver is done with, taking that program, or linking the
 * compiled stages, which it picks up from vanilla's stage cache by the variant's name. A geometry stage Iris compiles
 * itself, synchronously.</p>
 *
 * <p>What is left to wait for: a program the driver has not in its cache from an earlier run it finishes for whoever
 * first asks about it, however long after it reports the link complete (NVIDIA: 0.2 s of 0.9 for the entity program of
 * a large pack, a few ms for the glowing eyes'). Once per graph and pack on a machine.</p>
 *
 * <p>Links against Iris: only touch it when Iris is installed ({@code LDLib2.isIrisLoaded()}).</p>
 */
public final class PackVariants {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final int INFO_LOG_MAX = 32768;
    private static final String NO_PACK = "no shader pack is in use";
    // A pump keeps linking finished builds until this much time has gone; the first one always runs.
    private static final long PUMP_BUDGET_NANOS = 4_000_000L;
    // GL_COMPLETION_STATUS_KHR, same value as the ARB one
    private static final int COMPLETION_STATUS = KHRParallelShaderCompile.GL_COMPLETION_STATUS_KHR;
    // the attributes MixinShaderInstance binds as iris_<name> for an ExtendedShader
    private static final Set<String> IRIS_RENAMED = Set.of("Position", "Color", "Normal", "UV0", "UV1", "UV2");

    private static final PackVariantCache<ShaderKey, Slot> CACHE = new PackVariantCache<>(Slot::drop);
    private static final Slot NO_PACK_SLOT = new Slot(unavailable(NO_PACK), null);
    // Builds the driver is still compiling, oldest first.
    private static final List<Slot> PENDING = new ArrayList<>();
    // Set once the Iris hooks are found broken; the feature stays off for the session.
    @Nullable
    private static String hooksBroken;
    @Nullable
    private static Boolean parallelCompile;
    private static int releases;
    // replaces()' answers in the pipeline whose serial this is
    private static final Map<ShaderKey, Boolean> REPLACES = new EnumMap<>(ShaderKey.class);
    private static int replacesSerial;

    private PackVariants() {}

    /**
     * The variant of {@code key}'s program in the current pipeline, without waiting: the first request starts the
     * build and returns {@link PackVariant.Status#PENDING} until {@link #pump} has linked it. Then it is cached for
     * the pipeline's life; a failure is cached too and not retried for that pipeline.
     *
     * <p>Render thread only. Safe while a shader is applied: starting a build only patches the sources.</p>
     */
    public static PackVariant request(ShaderKey key, PackVariantSpec spec) {
        return slot(key, spec).variant;
    }

    /**
     * Like {@link #request}, but builds the variant now if it is not built yet, waiting for the compiler.
     *
     * <p>Render thread only, and never between a shader's {@code apply()} and {@code clear()}: linking runs Iris's
     * program setup and creates framebuffers, which is not safe in the middle of a draw.</p>
     */
    public static PackVariant get(ShaderKey key, PackVariantSpec spec) {
        Slot slot = slot(key, spec);
        if (slot.build != null) {
            PENDING.remove(slot);
            if (submit(slot)) finish(slot);
        }
        return slot.variant;
    }

    /**
     * Submits the builds whose rewrite is done and links the ones the driver has finished, within a small time
     * budget. Call once per frame, outside any draw (see {@link #get}); {@code PackVariantFrames} does.
     */
    public static void pump() {
        RenderSystem.assertOnRenderThread();
        // A pipeline reload drops the tables, and with them every build not linked yet (Slot::drop); checked every
        // frame so a destroyed pipeline is not kept reachable until the next request.
        CACHE.validate(Iris.getPipelineManager().getVersionCounterForSodiumShaderReload());
        if (hooksBroken != null) {
            // disabled while builds were pending: linking them would only make programs nobody draws with
            PENDING.forEach(Slot::drop);
        }
        PENDING.removeIf(slot -> slot.build == null);
        if (PENDING.isEmpty()) return;
        long start = System.nanoTime();
        Iterator<Slot> it = PENDING.iterator();
        while (it.hasNext() && System.nanoTime() - start < PUMP_BUDGET_NANOS) {
            Slot slot = it.next();
            Build build = Objects.requireNonNull(slot.build);
            if (!build.submitted()) {
                // the driver needs a while after the submit: look again next frame
                if (build.rewriting.isDone() && !submit(slot)) it.remove();
                continue;
            }
            if (!compiled(build)) continue;
            it.remove();
            finish(slot);
        }
    }

    /**
     * Frees every variant built for {@code hash}, in every live pipeline, and drops the builds still running for it:
     * for a spec nobody will draw with again (a graph that was edited, a material that went). A later request builds
     * it again. Render thread, outside any draw.
     */
    public static void release(long hash) {
        RenderSystem.assertOnRenderThread();
        for (Slot slot : CACHE.remove(hash, Iris.getPipelineManager().getVersionCounterForSodiumShaderReload())) {
            slot.release();
        }
        PENDING.removeIf(slot -> slot.build == null);
    }

    /** How many built variants {@link #release} has deleted: see {@link PackSurface#releases()}. */
    static int releases() {
        return releases;
    }

    /** How many variants are being built now, in every live pipeline. */
    public static int pending() {
        return PENDING.size();
    }

    /** Why no variant can be built right now, or null if one can. */
    @Nullable
    public static String unavailableReason() {
        if (hooksBroken != null) return hooksBroken;
        WorldRenderingPipeline pipeline = Iris.getPipelineManager().getPipelineNullable();
        if (!(pipeline instanceof IrisRenderingPipeline)) return NO_PACK;
        if (!(pipeline instanceof IrisRenderingPipelineAccessor)) {
            return disable("KilaGraph's IrisRenderingPipeline mixin did not apply (unsupported Iris version?)").error();
        }
        return null;
    }

    /**
     * Whether the pack in use draws {@code key}'s program in the place of what is there, by the blend it gives the
     * program or Iris does, rather than adding to it. False with no pack, and for a program drawn with the draw's own
     * blend. Answered once per pipeline.
     */
    static boolean replaces(ShaderKey key) {
        RenderSystem.assertOnRenderThread();
        if (unavailableReason() != null) return false;
        var pipelines = Iris.getPipelineManager();
        IrisRenderingPipeline pipeline = (IrisRenderingPipeline) Objects.requireNonNull(pipelines.getPipelineNullable());
        int serial = CACHE.table(pipeline, pipelines.getVersionCounterForSodiumShaderReload()).serial();
        if (serial != replacesSerial) {
            REPLACES.clear();
            replacesSerial = serial;
        }
        return REPLACES.computeIfAbsent(key, k -> ((IrisRenderingPipelineAccessor) pipeline).kilagraph$resolver()
                .resolve(k.getProgram())
                .map(source -> replaces(source.getDirectives(), k))
                .orElse(false));
    }

    private static boolean replaces(ProgramDirectives directives, ShaderKey key) {
        // of its buffers, the first drawn to is the colour's
        int[] drawn = directives.getDrawBuffers();
        for (var buffer : directives.getBufferBlendOverrides()) {
            if (drawn.length > 0 && buffer.index() == drawn[0]) return !adds(buffer.blendMode());
        }
        BlendModeOverride blend = directives.getBlendModeOverride().orElse(key.getProgram().getBlendModeOverride());
        if (blend == null) return false;
        if (!(blend instanceof BlendModeOverrideAccessor access)) {
            LOGGER.warn("[KilaGraph] cannot read the blend of {} (unsupported Iris version?): taken to add", key);
            return false;
        }
        return !adds(access.kilagraph$blendMode());
    }

    private static boolean adds(@Nullable BlendMode mode) {
        return mode != null && mode.dstRgb() == GL11.GL_ONE;
    }

    private static Slot slot(ShaderKey key, PackVariantSpec spec) {
        RenderSystem.assertOnRenderThread();
        if (spec.shadow() != key.isShadow()) {
            throw new IllegalArgumentException("a " + (spec.shadow() ? "shadow" : "non-shadow") + " spec for key "
                    + key.getName());
        }
        String unavailable = unavailableReason();
        if (unavailable != null) {
            return NO_PACK.equals(unavailable) ? NO_PACK_SLOT : new Slot(unavailable(unavailable), null);
        }

        var pipelines = Iris.getPipelineManager();
        IrisRenderingPipeline pipeline = (IrisRenderingPipeline) Objects.requireNonNull(pipelines.getPipelineNullable());
        var table = CACHE.table(pipeline, pipelines.getVersionCounterForSodiumShaderReload());
        Slot slot = table.get(spec.hash(), key);
        if (slot == null) {
            slot = start(pipeline, key, spec, PackVariantNames.name(key.getName(), table.serial(), spec.hash()));
            if (slot.variant.status() != PackVariant.Status.UNAVAILABLE) table.put(spec.hash(), key, slot);
            if (slot.build != null) PENDING.add(slot);
        }
        return slot;
    }

    /** Patches the program's sources and starts their rewrite on a background thread. */
    private static Slot start(IrisRenderingPipeline pipeline, ShaderKey key, PackVariantSpec spec, String name) {
        var access = (IrisRenderingPipelineAccessor) pipeline;
        Optional<ProgramSource> source;
        try {
            source = access.kilagraph$resolver().resolve(key.getProgram());
        } catch (LinkageError e) {
            return new Slot(disable("KilaGraph's IrisRenderingPipeline accessor is broken: " + e), null);
        }
        if (source.isEmpty()) {
            return new Slot(failed(key, name, "the pack has no program for " + key.getProgram()
                    + ", so Iris draws it with a fallback shader", PackVariantTimings.NONE), null);
        }
        if (key.isShadow() && !pipeline.hasShadowRenderTargets()) {
            return new Slot(failed(key, name, "the pack has no shadow pass", PackVariantTimings.NONE), null);
        }

        long started = System.nanoTime();
        Map<PatchShaderType, String> patched;
        try {
            patched = Objects.requireNonNull(patch(pipeline, access, source.get(), key, name), "no patched sources");
        } catch (LinkageError e) {
            return new Slot(disable("Iris's TransformPatcher.patchVanilla changed: " + e), null);
        } catch (RuntimeException e) {
            return new Slot(failed(key, name, "Iris failed to patch the pack's program: " + describe(e),
                    PackVariantTimings.NONE), null);
        }
        long patchNanos = System.nanoTime() - started;
        CompletableFuture<Rewritten> rewriting;
        try {
            rewriting = CompletableFuture.supplyAsync(() -> {
                long start = System.nanoTime();
                Map<PatchShaderType, String> out = PackVariantRequest.rewrite(spec, patched);
                return new Rewritten(out, System.nanoTime() - start);
            }, Util.backgroundExecutor());
        } catch (RejectedExecutionException e) {
            return new Slot(failed(key, name, "cannot start the rewrite: " + describe(e),
                    new PackVariantTimings(patchNanos, 0, 0, 0, 0, false)), null);
        }
        var build = new Build(pipeline, key, spec, name, source, patched, rewriting, started, patchNanos);
        return new Slot(new PackVariant(PackVariant.Status.PENDING, null, name, null,
                new PackVariantTimings(patchNanos, 0, 0, 0, 0, false)), build);
    }

    /**
     * Hands a build's rewritten vertex and fragment stages to the driver, waiting for the rewrite if it is not done.
     * False, with the slot failed, if the rewrite failed.
     */
    private static boolean submit(Slot slot) {
        Build build = Objects.requireNonNull(slot.build);
        if (build.submitted()) return true;
        Rewritten rewritten;
        try {
            rewritten = build.rewriting.join();
        } catch (CompletionException | CancellationException e) {
            slot.build = null;
            slot.variant = failed(build.key, build.name,
                    "the rewrite failed: " + describe(e.getCause() != null ? e.getCause() : e),
                    new PackVariantTimings(build.patchNanos, 0, 0, 0, 0, false));
            return false;
        }
        String vertexSource = rewritten.sources().get(PatchShaderType.VERTEX);
        String fragmentSource = rewritten.sources().get(PatchShaderType.FRAGMENT);
        if (vertexSource == null || fragmentSource == null) {
            slot.build = null;
            slot.variant = failed(build.key, build.name, "the rewrite dropped the vertex or fragment stage",
                    new PackVariantTimings(build.patchNanos, rewritten.nanos(), 0, 0, 0, false));
            return false;
        }
        long start = System.nanoTime();
        build.vertex = compile(GL20.GL_VERTEX_SHADER, vertexSource);
        build.fragment = compile(GL20.GL_FRAGMENT_SHADER, fragmentSource);
        build.rewriteNanos = rewritten.nanos();
        build.rewritten = rewritten.sources();
        if (build.vertex == 0 || build.fragment == 0) {
            build.delete();
            slot.build = null;
            slot.variant = failed(build.key, build.name, "the driver made no shader object",
                    new PackVariantTimings(build.patchNanos, build.rewriteNanos, 0, 0, 0, false));
            return false;
        }
        // A program with more stages than these two is linked by Iris, with the stages it compiles itself.
        if (Boolean.TRUE.equals(parallelCompile) && rewritten.sources().get(PatchShaderType.GEOMETRY) == null
                && rewritten.sources().get(PatchShaderType.TESS_CONTROL) == null
                && rewritten.sources().get(PatchShaderType.TESS_EVAL) == null) {
            build.prelink = prelink(build.key, build.vertex, build.fragment);
        }
        build.submitNanos = System.nanoTime() - start;
        slot.variant = new PackVariant(PackVariant.Status.PENDING, null, build.name, null,
                new PackVariantTimings(build.patchNanos, build.rewriteNanos, build.submitNanos, 0, 0, false));
        return true;
    }

    /**
     * {@code TransformPatcher.patchVanilla} with the arguments Iris 1.8.12's {@code createShader} /
     * {@code createShadowShader} pass to {@code ShaderCreator.create} for {@code key}. If they ever differ, the
     * link-time hook sees other sources and the variant is recompiled from those, synchronously (and logged).
     */
    private static Map<PatchShaderType, String> patch(IrisRenderingPipeline pipeline,
                                                      IrisRenderingPipelineAccessor access, ProgramSource source,
                                                      ShaderKey key, String name) {
        AlphaTest alpha = source.getDirectives().getAlphaTestOverride().orElse(key.getAlphaTest());
        boolean isLines = key.getProgram() == ProgramId.Line && access.kilagraph$resolver().has(ProgramId.Line);
        ShaderAttributeInputs inputs = key.isShadow()
                ? new ShaderAttributeInputs(key.getVertexFormat(), key.shouldIgnoreLightmap(), isLines, false,
                key.isText(), key == ShaderKey.IE_COMPAT_SHADOW)
                : new ShaderAttributeInputs(key.getVertexFormat(), key.shouldIgnoreLightmap(), isLines, key.isGlint(),
                key.isText(), key == ShaderKey.IE_COMPAT);
        return TransformPatcher.patchVanilla(name, source.getVertexSource().orElseThrow(),
                source.getGeometrySource().orElse(null), source.getTessControlSource().orElse(null),
                source.getTessEvalSource().orElse(null), source.getFragmentSource().orElseThrow(), alpha, isLines,
                true, inputs, pipeline.getTextureMap());
    }

    private static int compile(int type, String source) {
        if (parallelCompile == null) parallelCompile = enableParallelCompile();
        int shader = GL20.glCreateShader(type);
        GL20.glShaderSource(shader, source);
        GL20.glCompileShader(shader);
        return shader;
    }

    /**
     * Starts linking the stages into a program, on the driver's threads, bound as Iris binds its own
     * ({@code ShaderInstance}'s constructor, with Iris's renaming in {@code MixinShaderInstance}; the attributes it
     * leaves unbound the driver places as it would for Iris's identical program). Iris takes this program instead of
     * linking one ({@code ShaderInstanceMixin}): the link is where the driver does most of its work, up to a second
     * for a large pack's entity program. Deleted if Iris does not take it.
     */
    private static int prelink(ShaderKey key, int vertex, int fragment) {
        int program = GL20.glCreateProgram();
        GL20.glAttachShader(program, vertex);
        GL20.glAttachShader(program, fragment);
        int index = 0;
        for (String attribute : key.getVertexFormat().getElementAttributeNames()) {
            GL20.glBindAttribLocation(program, index++,
                    IRIS_RENAMED.contains(attribute) ? "iris_" + attribute : attribute);
        }
        GL20.glLinkProgram(program);
        return program;
    }

    private static boolean enableParallelCompile() {
        GLCapabilities caps = GL.getCapabilities();
        // 0xFFFFFFFF = as many threads as the driver likes. Vanilla's and Iris's compiles query the status right
        // after compiling, so they wait as before.
        if (caps.GL_KHR_parallel_shader_compile) {
            KHRParallelShaderCompile.glMaxShaderCompilerThreadsKHR(-1);
        } else if (caps.GL_ARB_parallel_shader_compile) {
            ARBParallelShaderCompile.glMaxShaderCompilerThreadsARB(-1);
        } else {
            LOGGER.info("[KilaGraph] no parallel shader compile: pack variants compile when they are linked");
            return false;
        }
        return true;
    }

    private static boolean compiled(Build build) {
        // Without parallel compile, asking for the compile status is what waits; that happens in finish.
        if (!Boolean.TRUE.equals(parallelCompile)) return true;
        // a program's link completes after its stages' compiles
        if (build.prelink != 0) return GL20.glGetProgrami(build.prelink, COMPLETION_STATUS) != GL11.GL_FALSE;
        return GL20.glGetShaderi(build.vertex, COMPLETION_STATUS) != GL11.GL_FALSE
                && GL20.glGetShaderi(build.fragment, COMPLETION_STATUS) != GL11.GL_FALSE;
    }

    /** Links a submitted build through Iris and stores the outcome in its slot. */
    private static void finish(Slot slot) {
        Build build = Objects.requireNonNull(slot.build);
        slot.build = null;
        long linkStart = System.nanoTime();
        String name = build.name;
        ShaderKey key = build.key;
        String compileError = compileError(build.vertex, "vertex");
        if (compileError == null) compileError = compileError(build.fragment, "fragment");
        if (compileError != null || Program.Type.VERTEX.getPrograms().containsKey(name)
                || Program.Type.FRAGMENT.getPrograms().containsKey(name)) {
            build.delete();
            slot.variant = failed(key, name, compileError != null ? compileError
                    : "a shader stage named " + name + " already exists", build.timings(linkStart, false));
            return;
        }
        // getOrCreate finds these by name and links them instead of compiling the sources again.
        Program.Type.VERTEX.getPrograms().put(name, stage(Program.Type.VERTEX, build.vertex, name));
        Program.Type.FRAGMENT.getPrograms().put(name, stage(Program.Type.FRAGMENT, build.fragment, name));

        var request = new PackVariantRequest(name, build.spec, build.patched,
                Objects.requireNonNull(build.rewritten), () -> {
            release(Program.Type.VERTEX, name);
            release(Program.Type.FRAGMENT, name);
        });
        var access = (IrisRenderingPipelineAccessor) build.pipeline;
        int drawFramebuffer = GlStateManager._getInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        int readFramebuffer = GlStateManager._getInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        String prelinked = "none";
        if (build.prelink != 0) {
            // the first question about the program: where the driver does what it left for now (class doc)
            if (GL20.glGetProgrami(build.prelink, GL20.GL_LINK_STATUS) == GL11.GL_TRUE) {
                // the ShaderInstance that takes it attaches the stages again
                GL20.glDetachShader(build.prelink, build.vertex);
                GL20.glDetachShader(build.prelink, build.fragment);
                request.offer(build.prelink);
                prelinked = "linked, not taken";
            } else {
                prelinked = "failed: " + GL20.glGetProgramInfoLog(build.prelink, INFO_LOG_MAX).strip();
            }
        }
        ShaderInstance shader = null;
        Throwable error = null;
        LinkageError broken = null;
        try {
            PackVariantRequest.begin(request);
            shader = key.isShadow()
                    ? access.kilagraph$createShadowShader(name, build.source, key)
                    : access.kilagraph$createShader(name, build.source, key);
        } catch (IOException | RuntimeException e) {
            error = e;
        } catch (LinkageError e) {
            // E.g. the accessor interface was added but its invokers were not (a partly applied mixin).
            broken = e;
        } finally {
            PackVariantRequest.end();
            // Creating the variant's framebuffers leaves the last one bound.
            GlStateManager._glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, drawFramebuffer);
            GlStateManager._glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, readFramebuffer);
            // Taken, it is the ShaderInstance's: closed with it, or leaked as Iris would leak its own if building
            // threw after the program was made.
            if (request.adopted()) {
                build.prelink = 0;
                prelinked = "linked, taken by Iris";
            }
            build.deletePrelink();
        }
        var timings = build.timings(linkStart, request.adopted());

        if (broken != null) {
            releaseStages(name);
            slot.variant = disable("KilaGraph's IrisRenderingPipeline invokers are broken: " + broken);
            return;
        }
        if (error != null) {
            // Nothing owns the stages compiled before the failure. Out of our reach, and leaked: the GL id of a stage
            // that failed to compile, and the program if Iris's setup threw after linking it.
            releaseStages(name);
            slot.variant = failed(key, name, describe(error), timings);
            return;
        }
        if (!request.hookRan()) {
            // Linked from our stages, but Iris set it up from sources we never saw. It stays in loadedShaders and goes
            // with the pipeline.
            slot.variant = disable("KilaGraph's patchVanilla hook in ShaderCreator.create did not run "
                    + "(unsupported Iris version?)");
            return;
        }
        if (request.ownBlend() && !request.blendHooksRan()) {
            // it would draw with the blend the pack or Iris gives its kind: additive, for the glowing eyes
            releaseStages(name);
            slot.variant = failed(key, name, "KilaGraph's blend hooks in ShaderCreator.create did not run "
                    + "(unsupported Iris version?)", timings);
            return;
        }
        if (request.mismatched()) {
            LOGGER.warn("[KilaGraph] pack variant {}: Iris patched other sources at link time than when the build "
                    + "started, so it was compiled again while linking (unsupported Iris version?)", name);
        }
        int program = Objects.requireNonNull(shader).getId();
        if (GlStateManager.glGetProgrami(program, GL20.GL_LINK_STATUS) != GL11.GL_TRUE) {
            // Iris only logs a link failure. The broken program stays in its loadedShaders and is deleted with the
            // pipeline; its stages go now so nothing can pick them up by name.
            String log = GlStateManager.glGetProgramInfoLog(program, INFO_LOG_MAX);
            releaseStages(name);
            slot.variant = failed(key, name, "link failed: " + (log == null ? "" : log.strip()), timings);
            return;
        }
        LOGGER.debug("[KilaGraph] built pack variant {}: {} ms on the render thread ({} ms linking), {} ms in the "
                        + "background, background link {}", name, timings.blockingNanos() / 1e6,
                timings.linkNanos() / 1e6, timings.waitNanos() / 1e6, prelinked);
        slot.variant = new PackVariant(PackVariant.Status.READY, shader, name, null, timings);
        slot.pipeline = build.pipeline;
    }

    @Nullable
    private static String compileError(int shader, String stage) {
        if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) == GL11.GL_TRUE) return null;
        return stage + " stage failed to compile: " + GL20.glGetShaderInfoLog(shader, INFO_LOG_MAX).strip();
    }

    private static Program stage(Program.Type type, int id, String name) {
        // Program's constructor is protected; vanilla only makes them in compileShader.
        return new Program(type, id, name) {};
    }

    /** Takes a failed variant's stages out of vanilla's name-keyed stage cache and deletes them. */
    private static void releaseStages(String name) {
        release(Program.Type.VERTEX, name);
        release(Program.Type.FRAGMENT, name);
        release(IrisProgramTypes.GEOMETRY, name);
        release(IrisProgramTypes.TESS_CONTROL, name);
        release(IrisProgramTypes.TESS_EVAL, name);
    }

    private static void release(@Nullable Program.Type type, String name) {
        if (type == null) return;
        Program stage = type.getPrograms().remove(name);
        if (stage != null) stage.close();
    }

    private static PackVariant failed(ShaderKey key, String name, String error, PackVariantTimings timings) {
        LOGGER.warn("[KilaGraph] pack variant {} of {} failed: {}", name, key.getName(), error);
        return new PackVariant(PackVariant.Status.FAILED, null, name, error, timings);
    }

    private static PackVariant unavailable(String reason) {
        return new PackVariant(PackVariant.Status.UNAVAILABLE, null, "", reason, PackVariantTimings.NONE);
    }

    private static PackVariant disable(String reason) {
        hooksBroken = reason;
        LOGGER.error("[KilaGraph] pack variants disabled: {}", reason);
        return unavailable(reason);
    }

    private static String describe(Throwable error) {
        StringBuilder text = new StringBuilder(error.toString());
        String last = error.getMessage();
        for (Throwable cause = error.getCause(); cause != null; cause = cause.getCause()) {
            String message = cause.getMessage();
            if (message != null && message.equals(last)) continue;
            text.append(" <- ").append(cause);
            last = message;
        }
        return text.toString();
    }

    /** A cache entry: the variant, and while it is {@link PackVariant.Status#PENDING} its build. */
    private static final class Slot {
        PackVariant variant;
        @Nullable
        Build build;
        /** The pipeline a {@link PackVariant.Status#READY} variant belongs to. */
        @Nullable
        IrisRenderingPipeline pipeline;

        Slot(PackVariant variant, @Nullable Build build) {
            this.variant = variant;
            this.build = build;
        }

        /** The pipeline went: what a build not linked yet gave the driver is ours to delete. */
        void drop() {
            if (build != null) build.delete();
            build = null;
        }

        /**
         * Nobody will draw with it again: drops the build, or frees the variant as the pipeline would have when it is
         * destroyed. A variant that failed after Iris linked it stays with the pipeline.
         */
        void release() {
            drop();
            ShaderInstance shader = variant.shader();
            if (shader == null || pipeline == null) return;
            try {
                if (!((IrisRenderingPipelineAccessor) pipeline).kilagraph$loadedShaders().remove(shader)) return;
            } catch (LinkageError e) {
                // cannot take it from the pipeline, so it is left for the pipeline to close
                LOGGER.warn("[KilaGraph] cannot free pack variant {}: {}", variant.name(), e.toString());
                return;
            }
            shader.clear();
            // closes the stages too, Iris's extra ones included (MixinProgramManager)
            shader.close();
            pipeline = null;
            releases++;
        }
    }

    private record Rewritten(Map<PatchShaderType, String> sources, long nanos) {}

    /** A build: rewriting in the background, then {@linkplain #submitted() submitted} and compiling in the driver. */
    private static final class Build {
        final IrisRenderingPipeline pipeline;
        final ShaderKey key;
        final PackVariantSpec spec;
        final String name;
        final Optional<ProgramSource> source;
        /** Iris's patched sources the rewrite started from. */
        final Map<PatchShaderType, String> patched;
        final CompletableFuture<Rewritten> rewriting;
        final long started;
        final long patchNanos;
        /** What {@link #vertex} / {@link #fragment} were compiled from; null until submitted. */
        @Nullable
        Map<PatchShaderType, String> rewritten;
        long rewriteNanos;
        long submitNanos;
        int vertex;
        int fragment;
        /** {@link #prelink}'s program, or 0. */
        int prelink;

        Build(IrisRenderingPipeline pipeline, ShaderKey key, PackVariantSpec spec, String name,
              Optional<ProgramSource> source, Map<PatchShaderType, String> patched,
              CompletableFuture<Rewritten> rewriting, long started, long patchNanos) {
            this.pipeline = pipeline;
            this.key = key;
            this.spec = spec;
            this.name = name;
            this.source = source;
            this.patched = patched;
            this.rewriting = rewriting;
            this.started = started;
            this.patchNanos = patchNanos;
        }

        boolean submitted() {
            return rewritten != null;
        }

        /** Deletes what the driver holds for a build that will not be linked. */
        void delete() {
            if (!submitted()) return;
            deletePrelink();
            GL20.glDeleteShader(vertex);
            GL20.glDeleteShader(fragment);
        }

        void deletePrelink() {
            if (prelink != 0) GL20.glDeleteProgram(prelink);
            prelink = 0;
        }

        PackVariantTimings timings(long linkStart, boolean linkedInBackground) {
            return new PackVariantTimings(patchNanos, rewriteNanos, submitNanos, linkStart - started,
                    System.nanoTime() - linkStart, linkedInBackground);
        }
    }
}
