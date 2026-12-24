package com.lowdragmc.kilagraph.rendertype.iris;

import com.lowdragmc.kilagraph.Kilagraph;
import com.lowdragmc.kilagraph.mixin.iris.ExtendedShaderAccessor;
import com.lowdragmc.kilagraph.mixin.iris.ExtendedShaderVariantAccessor;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.util.TextureViewAndSampler;
import net.irisshaders.iris.Iris;
import net.irisshaders.iris.gl.sampler.GlSampler;
import net.irisshaders.iris.gl.sampler.SamplerHolder;
import net.irisshaders.iris.gl.uniform.UniformType;
import net.irisshaders.iris.pipeline.IrisRenderPipeline;
import net.irisshaders.iris.pipeline.programs.ExtendedShader;
import net.irisshaders.iris.pipeline.transform.PatchShaderType;
import net.irisshaders.iris.pipeline.transform.ShaderResourceLayout;
import net.irisshaders.iris.samplers.ProgramSamplers;
import net.irisshaders.iris.uniforms.buffer.DrawUniforms;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.Supplier;

/**
 * KilaGraph's part in a shaderpack program ({@code ExtendedShader}, see {@code MixinExtendedShader}): rewrites its
 * sources to run our surfaces ({@link IrisShaderInjector}), and supplies what they declare through Iris's own binding,
 * on either backend.
 *
 * <p>A draw's values are the uniforms its render pass has set: our materials set theirs like for any pipeline
 * ({@code RenderTypeGraphMaterial#bindCustomUniforms}). The program is shared though — with other graphs and with
 * Minecraft's own entities — and Iris fails a draw that lacks one of its blocks, so whatever a draw doesn't set reads
 * an empty block or a white texture. Only the surface {@link #SURFACE_ID} selects is ever evaluated.</p>
 */
public final class IrisPrograms {

    /** Selects the surface a draw runs; 0 leaves the pack's own shading. */
    public static final String SURFACE_ID = "kg_surface_id";
    /** Every device's uniform blocks can be this large. */
    private static final int EMPTY_BLOCK_SIZE = 16384;
    private static final Identifier WHITE = Identifier.fromNamespaceAndPath(Kilagraph.MODID, "textures/misc/white.png");

    /** The programs our geometry is drawn with, of every dimension's pack. Render thread. */
    private static final Set<ExtendedShader> PROGRAMS = Collections.newSetFromMap(new WeakHashMap<>());
    @Nullable private static GpuBuffer emptyBlock;
    private static long injectedDraws;

    private IrisPrograms() {}

    /** The sources of the program {@code name}, with our surfaces in when our geometry is drawn with it. */
    public static Map<PatchShaderType, String> inject(String name, Map<PatchShaderType, String> sources) {
        Map<PatchShaderType, String> injected = new EnumMap<>(PatchShaderType.class);
        sources.forEach((stage, source) -> injected.put(stage, IrisShaderInjector.inject(name, stage.name(), source)));
        return injected;
    }

    /**
     * Register the surface id and our samplers with a program being built.
     *
     * @param drawn the uniforms of the draw being made
     * @return the uniform blocks of ours it declares, for {@link #provideBlocks}
     */
    public static List<String> register(ExtendedShader program, ProgramSamplers samplers, DrawUniforms uniforms,
                                        Supplier<Map<String, Object>> drawn) {
        if (IrisCompat.drawsWith(program.getName())) PROGRAMS.add(program);
        if (!uniforms.getLayout().uniforms().containsKey(SURFACE_ID)) return List.of();
        uniforms.drawUniform(SURFACE_ID, UniformType.INT);
        List<IrisSurfaceRegistry.Surface> surfaces = IrisSurfaceRegistry.snapshot();
        for (String name : IrisShaderInjector.samplerNames(surfaces)) {
            samplers.addDrawTextureSampler(new SamplerHolder.TextureBinding("kilagraph/" + name,
                    () -> view(drawn.get().get(name)), () -> GlSampler.NEAREST, () -> sampler(drawn.get().get(name))),
                    false, name);
        }
        Set<String> ours = IrisShaderInjector.blockNames(surfaces);
        List<String> blocks = new ArrayList<>();
        for (ShaderResourceLayout.Descriptor descriptor : samplers.getLayout().descriptors()) {
            if (descriptor.kind() == ShaderResourceLayout.Kind.UNIFORM_BUFFER && ours.contains(descriptor.name())) {
                blocks.add(descriptor.name());
            }
        }
        // Made here, outside a render pass.
        if (!blocks.isEmpty() && emptyBlock == null) {
            emptyBlock = RenderSystem.getDevice().createBuffer(() -> "KilaGraph empty block",
                    GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST, EMPTY_BLOCK_SIZE);
        }
        white();
        return blocks;
    }

    private static GpuTextureView view(@Nullable Object bound) {
        return bound instanceof TextureViewAndSampler texture && !texture.view().isClosed() ? texture.view() : white();
    }

    @Nullable
    private static GpuSampler sampler(@Nullable Object bound) {
        return bound instanceof TextureViewAndSampler texture && !texture.view().isClosed() ? texture.sampler() : null;
    }

    private static GpuTextureView white() {
        return Minecraft.getInstance().getTextureManager().getTexture(WHITE).textureView();
    }

    /** Free what the programs compiled for {@code pipeline}: they would keep it until the pack reloads. */
    static void release(RenderPipeline pipeline) {
        for (ExtendedShader program : PROGRAMS) {
            if (program.isClosed()) continue;
            var held = (ExtendedShaderAccessor) program;
            held.kilagraph$overrides().keySet().removeIf(key -> key.source() == pipeline);
            for (Object variant : held.kilagraph$variants().values()) {
                ((ExtendedShaderVariantAccessor) variant).kilagraph$pipelines().entrySet().removeIf(entry -> {
                    if (entry.getKey().pipeline() != pipeline) return false;
                    Iris.getRenderBackend().retire(entry.getValue()::close); // once the GPU is done with it
                    return true;
                });
            }
        }
    }

    /** Give a draw the {@code blocks} its pass hasn't set. */
    public static void provideBlocks(List<String> blocks, Map<String, Object> drawn) {
        for (String block : blocks) {
            if (!(drawn.get(block) instanceof GpuBufferSlice)) drawn.put(block, emptyBlock.slice());
        }
    }

    /** Select the surface of the graph {@code pipeline} was made for. */
    public static void selectSurface(DrawUniforms uniforms, IrisRenderPipeline pipeline) {
        if (!uniforms.getLayout().uniforms().containsKey(SURFACE_ID)) return;
        int id = IrisCompat.surfaceOf(pipeline.source());
        uniforms.set1i(SURFACE_ID, id);
        if (id != 0) injectedDraws++;
    }

    static long injectedDraws() {
        return injectedDraws;
    }
}
