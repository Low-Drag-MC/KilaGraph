package com.lowdragmc.kilagraph.rendertype.iris;

import com.lowdragmc.kilagraph.mixin.iris.IrisRenderingPipelineAccessor;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.shaders.Program;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.logging.LogUtils;
import net.irisshaders.iris.Iris;
import net.irisshaders.iris.gl.program.IrisProgramTypes;
import net.irisshaders.iris.pipeline.IrisRenderingPipeline;
import net.irisshaders.iris.pipeline.WorldRenderingPipeline;
import net.irisshaders.iris.pipeline.programs.ShaderKey;
import net.irisshaders.iris.shaderpack.programs.ProgramSource;
import net.minecraft.client.renderer.ShaderInstance;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.slf4j.Logger;

import java.io.IOException;
import java.util.Objects;
import java.util.Optional;

/**
 * Per-material variants of the shader pack's own gbuffer and shadow programs, compiled at runtime from the pack's
 * source plus a {@link PackVariantSpec}'s rewrite, without reloading Iris.
 *
 * <p>A variant is built by the pipeline's own {@code createShader} / {@code createShadowShader}, so it is an Iris
 * {@code ExtendedShader}: Iris gives it the pack program's framebuffers, samplers, uniforms, blend and alpha test,
 * draws it in the gbuffers / shadow map like the pack's own, and destroys it with the pipeline. Never close one.</p>
 *
 * <p>Links against Iris: only touch it when Iris is installed ({@code LDLib2.isIrisLoaded()}).</p>
 */
public final class PackVariants {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final int INFO_LOG_MAX = 32768;
    private static final String NO_PACK = "no shader pack is in use";

    private static final PackVariantCache<ShaderKey, PackVariant> CACHE = new PackVariantCache<>();
    // Set once the Iris hooks are found broken; the feature stays off for the session.
    @Nullable
    private static String hooksBroken;

    private PackVariants() {}

    /**
     * The variant of {@code key}'s program in the current pipeline. Built on first request, synchronously (GL compile
     * and link), then cached for the pipeline's life; a failure is cached too and not retried for that pipeline.
     *
     * <p>Render thread only, and never between a shader's {@code apply()} and {@code clear()}: the build runs Iris's
     * program setup and creates framebuffers, which is not safe in the middle of a draw. The draw and read framebuffer
     * bindings are restored afterwards.</p>
     */
    public static PackVariant get(ShaderKey key, PackVariantSpec spec) {
        RenderSystem.assertOnRenderThread();
        if (spec.shadow() != key.isShadow()) {
            throw new IllegalArgumentException("a " + (spec.shadow() ? "shadow" : "non-shadow") + " spec for key "
                    + key.getName());
        }
        String unavailable = unavailableReason();
        if (unavailable != null) return unavailable(unavailable);

        var pipelines = Iris.getPipelineManager();
        IrisRenderingPipeline pipeline = (IrisRenderingPipeline) Objects.requireNonNull(pipelines.getPipelineNullable());
        var table = CACHE.table(pipeline, pipelines.getVersionCounterForSodiumShaderReload());
        PackVariant variant = table.get(spec.hash(), key);
        if (variant == null) {
            variant = build(pipeline, key, spec, PackVariantNames.name(key.getName(), table.serial(), spec.hash()));
            if (variant.status() != PackVariant.Status.UNAVAILABLE) table.put(spec.hash(), key, variant);
        }
        return variant;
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

    private static PackVariant build(IrisRenderingPipeline pipeline, ShaderKey key, PackVariantSpec spec, String name) {
        var access = (IrisRenderingPipelineAccessor) pipeline;
        Optional<ProgramSource> source;
        try {
            source = access.kilagraph$resolver().resolve(key.getProgram());
        } catch (LinkageError e) {
            return disable("KilaGraph's IrisRenderingPipeline accessor is broken: " + e);
        }
        if (source.isEmpty()) {
            return failed(key, name, "the pack has no program for " + key.getProgram()
                    + ", so Iris draws it with a fallback shader", PackVariantTimings.NONE);
        }
        if (key.isShadow() && !pipeline.hasShadowRenderTargets()) {
            return failed(key, name, "the pack has no shadow pass", PackVariantTimings.NONE);
        }

        var request = new PackVariantRequest(name, spec);
        int drawFramebuffer = GlStateManager._getInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        int readFramebuffer = GlStateManager._getInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        ShaderInstance shader = null;
        Throwable error = null;
        LinkageError broken = null;
        long start = System.nanoTime();
        PackVariantRequest.begin(request);
        try {
            shader = key.isShadow()
                    ? access.kilagraph$createShadowShader(name, source, key)
                    : access.kilagraph$createShader(name, source, key);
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
        }
        var timings = new PackVariantTimings(request.patchNanos(), request.rewriteNanos(), System.nanoTime() - start);

        if (broken != null) {
            releaseStages(name);
            return disable("KilaGraph's IrisRenderingPipeline invokers are broken: " + broken);
        }
        if (error != null) {
            // Nothing owns the stages compiled before the failure. Out of our reach, and leaked: the GL id of a stage
            // that failed to compile, and the program if Iris's setup threw after linking it.
            releaseStages(name);
            return failed(key, name, describe(error), timings);
        }
        if (!request.hookRan()) {
            // The program is the pack's own, unmodified. Harmless: Iris destroys it with the pipeline.
            return disable("KilaGraph's patchVanilla hook in ShaderCreator.create did not run (unsupported Iris version?)");
        }
        int program = Objects.requireNonNull(shader).getId();
        if (GlStateManager.glGetProgrami(program, GL20.GL_LINK_STATUS) != GL11.GL_TRUE) {
            // Iris only logs a link failure. The broken program stays in its loadedShaders and is deleted with the
            // pipeline; its stages go now so nothing can pick them up by name.
            String log = GlStateManager.glGetProgramInfoLog(program, INFO_LOG_MAX);
            releaseStages(name);
            return failed(key, name, "link failed: " + (log == null ? "" : log.strip()), timings);
        }
        LOGGER.debug("[KilaGraph] built pack variant {} in {} ms", name, timings.totalNanos() / 1e6);
        return new PackVariant(PackVariant.Status.READY, shader, name, null, timings);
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
}
