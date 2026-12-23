package com.lowdragmc.kilagraph.rendertype.runtime;

import com.lowdragmc.kilagraph.Kilagraph;
import com.lowdragmc.kilagraph.mixin.client.PipelineCacheAccessor;
import com.lowdragmc.kilagraph.mixin.client.RenderSystemAccessor;
import com.mojang.blaze3d.pipeline.PipelineCache;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import net.minecraft.util.Util;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;

/**
 * Compiles generated pipelines into the pipeline cache of the last shader reload, and closes them one by one.
 *
 * <p>A pipeline is compiled per render pass subpass it is drawn in: its attachments' formats are the pass's, not
 * the pipeline's. Pass layouts compare by what they contain, so equal ones share a compile.</p>
 *
 * <p>Minecraft compiles a pipeline lazily at its first draw, and a failed lazy compile throws mid-frame (after a
 * second, resource-only attempt that can't see generated sources and only logs a misleading error). A generated
 * pipeline is compiled here instead — before anything draws with it — so a broken one is refused up front, once.
 * A shader reload replaces the cache (closing everything in it); the new cache then recompiles a live pipeline
 * lazily, reading its sources through {@code ShaderManagerMixin}, or here when a draw asks first.</p>
 *
 * <p>A compile is all but its last step off the render thread (GLSL to SPIR-V, the backend's pipeline), so it can
 * run in the background ({@link #compileInBackground}) for a caller that keeps drawing meanwhile — the editor's
 * previews; {@link #ensureCompiled} waits for it.</p>
 *
 * <p>Render thread only.</p>
 */
public final class KGPipelines {

    /** What {@link #compileInBackground} has got to. */
    public enum State { COMPILED, COMPILING, FAILED }

    /** The subpasses a pipeline failed to compile for against the current cache's sources; not retried until a reload. */
    private static final Map<RenderPipeline, Set<RenderPassLayout.Subpass>> FAILED = new WeakHashMap<>();
    @Nullable private static PipelineCache failedIn;
    /** Pipelines compiling in the background, with the cache they compile against. */
    private static final Map<PipelineCache.Key, Background> BACKGROUND = new HashMap<>();
    /** Background compiles nobody waits for anymore (evicted, or for a replaced cache): closed once they finish. */
    private static final List<CompletableFuture<CompiledRenderPipeline.Pending>> ABANDONED = new ArrayList<>();

    private record Background(PipelineCache cache, CompletableFuture<CompiledRenderPipeline.Pending> compile) {}

    private KGPipelines() {}

    /** Compile {@code pipeline} for {@code subpass} into the current cache unless it is already there; false if it
     *  doesn't compile. */
    public static boolean ensureCompiled(RenderPipeline pipeline, RenderPassLayout.Subpass subpass) {
        RenderSystem.assertOnRenderThread();
        PipelineCache cache = RenderSystemAccessor.kilagraph$getCurrentPipelineCache();
        if (cache == null) return false; // no shader reload has finished yet: nothing to compile against
        PipelineCache.Key key = new PipelineCache.Key(pipeline, subpass);
        if (((PipelineCacheAccessor) cache).kilagraph$getCache().containsKey(key)) return true;
        if (failed(key, cache)) return false;
        // Compiling in the background already: wait for that rather than compile it twice.
        Background background = background(key, cache);
        BACKGROUND.remove(key);
        return finish(key, cache, background != null ? background.compile() : start(key, cache));
    }

    /**
     * Compile {@code pipeline} for {@code subpass} into the current cache off the render thread, unless it is
     * compiled, compiling or failed; call again (on later frames) for the outcome — the compile is finished, on the
     * render thread, by the call that finds it done.
     */
    public static State compileInBackground(RenderPipeline pipeline, RenderPassLayout.Subpass subpass) {
        RenderSystem.assertOnRenderThread();
        PipelineCache cache = RenderSystemAccessor.kilagraph$getCurrentPipelineCache();
        if (cache == null) return State.FAILED;
        PipelineCache.Key key = new PipelineCache.Key(pipeline, subpass);
        if (((PipelineCacheAccessor) cache).kilagraph$getCache().containsKey(key)) return State.COMPILED;
        if (failed(key, cache)) return State.FAILED;
        Background background = background(key, cache);
        if (background == null) {
            BACKGROUND.put(key, new Background(cache, start(key, cache)));
            return State.COMPILING;
        }
        if (!background.compile().isDone()) return State.COMPILING;
        BACKGROUND.remove(key);
        return finish(key, cache, background.compile()) ? State.COMPILED : State.FAILED;
    }

    /** Whether {@code pipeline} is compiled for any subpass in the current cache (a shader reload empties it). */
    public static boolean isCompiled(RenderPipeline pipeline) {
        PipelineCache cache = RenderSystemAccessor.kilagraph$getCurrentPipelineCache();
        return cache != null && ((PipelineCacheAccessor) cache).kilagraph$getCache().keySet().stream()
                .anyMatch(key -> key.pipeline() == pipeline);
    }

    /** Whether {@code pipeline} failed to compile for {@code subpass} against the current sources. */
    public static boolean hasFailed(RenderPipeline pipeline, RenderPassLayout.Subpass subpass) {
        return failedIn == RenderSystemAccessor.kilagraph$getCurrentPipelineCache()
                && FAILED.getOrDefault(pipeline, Set.of()).contains(subpass);
    }

    /**
     * Close {@code pipeline}'s compiled programs, one per subpass it was drawn in, and drop them from the current
     * cache. Compiles of it still running in the background are closed once they finish, and returned — they still
     * read the sources.
     */
    public static List<CompletableFuture<?>> evict(RenderPipeline pipeline) {
        RenderSystem.assertOnRenderThread();
        FAILED.remove(pipeline);
        List<CompletableFuture<?>> compiling = new ArrayList<>();
        BACKGROUND.entrySet().removeIf(entry -> {
            if (entry.getKey().pipeline() != pipeline) return false;
            ABANDONED.add(entry.getValue().compile());
            compiling.add(entry.getValue().compile());
            return true;
        });
        PipelineCache cache = RenderSystemAccessor.kilagraph$getCurrentPipelineCache();
        if (cache != null) {
            ((PipelineCacheAccessor) cache).kilagraph$getCache().entrySet().removeIf(entry -> {
                if (entry.getKey().pipeline() != pipeline) return false;
                entry.getValue().close();
                return true;
            });
        }
        return compiling;
    }

    /** Close the abandoned background compiles that have finished. Render thread, once a frame. */
    public static void closeAbandoned() {
        ABANDONED.removeIf(compile -> {
            if (!compile.isDone()) return false;
            try {
                CompiledRenderPipeline compiled = compile.join().finishCompile();
                if (compiled != null) compiled.close();
            } catch (RuntimeException ignored) {
                // it failed: nothing to close
            }
            return true;
        });
    }

    /** Whether {@code key} failed against {@code cache}'s sources — forgetting the failures of an older cache: a
     *  reload may have fixed what broke them (an include from a resource pack). */
    private static boolean failed(PipelineCache.Key key, PipelineCache cache) {
        if (failedIn != cache) {
            FAILED.clear();
            failedIn = cache;
        }
        return FAILED.getOrDefault(key.pipeline(), Set.of()).contains(key.subpass());
    }

    /** {@code key}'s background compile against {@code cache}; one against an older cache is abandoned. */
    @Nullable
    private static Background background(PipelineCache.Key key, PipelineCache cache) {
        Background background = BACKGROUND.get(key);
        if (background == null || background.cache() == cache) return background;
        BACKGROUND.remove(key);
        ABANDONED.add(background.compile());
        return null;
    }

    private static CompletableFuture<CompiledRenderPipeline.Pending> start(PipelineCache.Key key, PipelineCache cache) {
        try {
            return RenderSystem.getPipelineBuilder().compilePipeline(key.pipeline(), key.subpass(),
                    ((PipelineCacheAccessor) cache).kilagraph$getShaderSource(), Util.backgroundExecutor());
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    /** Wait for {@code compile}, finish it and put it in {@code cache}; false (remembered) if it doesn't compile. */
    private static boolean finish(PipelineCache.Key key, PipelineCache cache,
                                  CompletableFuture<CompiledRenderPipeline.Pending> compile) {
        CompiledRenderPipeline compiled;
        try {
            compiled = compile.join().finishCompile();
        } catch (RuntimeException e) {
            // A backend can throw instead of returning no pipeline; either way this one doesn't compile.
            Kilagraph.LOGGER.error("[KilaGraph] compiling {} threw", key.pipeline().getLocation(), e);
            compiled = null;
        }
        if (compiled == null) {
            FAILED.computeIfAbsent(key.pipeline(), p -> new HashSet<>()).add(key.subpass());
            return false;
        }
        cache.insert(key, compiled);
        return true;
    }
}
