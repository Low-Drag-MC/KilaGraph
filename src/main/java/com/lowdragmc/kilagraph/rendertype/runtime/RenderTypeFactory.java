package com.lowdragmc.kilagraph.rendertype.runtime;

import com.lowdragmc.kilagraph.rendertype.RenderTypeGraph;
import com.lowdragmc.kilagraph.rendertype.compiler.CompiledShaderGraph;
import com.lowdragmc.kilagraph.rendertype.compiler.CompiledSurface;
import com.lowdragmc.kilagraph.rendertype.compiler.ShaderGraphCompiler;
import com.lowdragmc.kilagraph.rendertype.format.KGVertexFormat;
import com.lowdragmc.lowdraglib2.LDLib2;
import com.lowdragmc.lowdraglib2.client.shader.LDShaderInstance;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.logging.LogUtils;
import net.minecraft.client.renderer.ShaderInstance;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import java.util.List;

/**
 * Turns a {@link CompiledShaderGraph} into a drawable {@link RenderTypeGraphMaterial} for the 1.21.1 backport:
 * builds a vanilla {@link ShaderInstance} from the generated GLSL + manifest via
 * {@link KGShaderResourceProvider#createShaderInstance} (the provider serves the synthetic shader assets and lets
 * vanilla resolve the {@code #moj_import} includes normally), then wraps it in a material. Everything is individual
 * uniforms (no UBO); the material's {@link RenderTypeGraphMaterial#applyUniforms()} stages the KG-managed + EXPOSED
 * ones at draw while {@code ShaderInstance.setDefaultUniforms} handles the vanilla builtins.
 *
 * <p>The material exposes a vanilla {@code RenderType} for in-world rendering ({@link RenderTypeGraphMaterial#renderType()}
 * — verified drawing through a {@code MultiBufferSource}). TODO(1.21-backport milestone 2): material
 * caching/refcounting by content hash (26.1 cached pipelines); each call currently builds a fresh ShaderInstance and
 * the material is short-lived (the preview rebuilds only on content-hash change).</p>
 */
public final class RenderTypeFactory {

    private static final Logger LOGGER = LogUtils.getLogger();

    private RenderTypeFactory() {}

    /**
     * Compile {@code graph} and build a material from it. Returns {@code null} if the GLSL fails to compile. With Iris
     * installed the graph is compiled for a shader pack's programs too (unless its kind is always drawn with its own,
     * {@link RenderTypeGraph#drawnWithShaderPackPrograms()}), which the material's render type then draws with while a
     * pack draws the level.
     */
    @Nullable
    public static RenderTypeGraphMaterial createMaterial(RenderTypeGraph graph) {
        CompiledShaderGraph compiled = graph.createCompiler().compile();
        CompiledSurface surface = null;
        if (LDLib2.isIrisLoaded() && graph.drawnWithShaderPackPrograms() && compiled.settings().drawableByShaderPacks()) {
            try {
                surface = graph.createCompiler().compileSurface();
            } catch (RuntimeException e) {
                LOGGER.warn("[KilaGraph] cannot compile the graph for shader packs, it shows nothing under one", e);
            }
        }
        return createMaterial(compiled, surface);
    }

    /** Build a material from an already-compiled graph. Returns {@code null} on stage errors or GLSL compile
     *  failure (the caller keeps its last good material rather than drawing a broken one). Must run on the render
     *  thread — {@link KGShaderResourceProvider#createShaderInstance} compiles/links GL programs. */
    @Nullable
    public static RenderTypeGraphMaterial createMaterial(CompiledShaderGraph compiled) {
        return createMaterial(compiled, null);
    }

    /**
     * {@link #createMaterial(CompiledShaderGraph)}, with the same graph compiled for a shader pack's programs
     * ({@code compileSurface()}, from a compiler of its own), or null for none.
     */
    @Nullable
    public static RenderTypeGraphMaterial createMaterial(CompiledShaderGraph compiled,
                                                         @Nullable CompiledSurface surface) {
        VertexFormat format = vertexFormat(compiled.settings().vertexFormatElements());
        LDShaderInstance shader = KGShaderResourceProvider.createShaderInstance(compiled, format);
        if (shader == null) return null; // stage errors / compile failure already logged
        return new RenderTypeGraphMaterial(shader, compiled, surface);
    }

    // ---- Settings -> vertex format mapping (version-portable) --------------------------------

    public static VertexFormat vertexFormat(List<String> elementKeys) {
        return KGVertexFormat.of(elementKeys);
    }

    public static VertexFormat.Mode vertexMode(RenderTypeGraph.Settings.VertexFormatMode mode) {
        return switch (mode) {
            case QUADS -> VertexFormat.Mode.QUADS;
            case TRIANGLES -> VertexFormat.Mode.TRIANGLES;
            case TRIANGLE_STRIP -> VertexFormat.Mode.TRIANGLE_STRIP;
            case LINES -> VertexFormat.Mode.LINES;
            case LINE_STRIP -> VertexFormat.Mode.DEBUG_LINE_STRIP;
        };
    }
}
