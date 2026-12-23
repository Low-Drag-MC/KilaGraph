package com.lowdragmc.kilagraph.test.uitest;

import com.lowdragmc.kilagraph.rendertype.RenderTypeGraph;
import com.lowdragmc.kilagraph.rendertype.RenderTypeGraphTypes;
import com.lowdragmc.kilagraph.rendertype.iris.IrisCompat;
import com.lowdragmc.kilagraph.rendertype.nodes.fragment.FragmentAlphaBlock;
import com.lowdragmc.kilagraph.rendertype.nodes.fragment.FragmentBaseColorBlock;
import com.lowdragmc.kilagraph.rendertype.nodes.fragment.FragmentColorTargetBlock;
import com.lowdragmc.kilagraph.rendertype.nodes.input.basic.Vec3Node;
import com.lowdragmc.kilagraph.rendertype.nodes.input.vertex.InstanceDataNode;
import com.lowdragmc.kilagraph.rendertype.nodes.vertex.VertexModelPositionBlock;
import com.lowdragmc.kilagraph.rendertype.runtime.KGPassLayouts;
import com.lowdragmc.kilagraph.rendertype.runtime.RenderTypeGraphMaterial;
import com.lowdragmc.lowdraglib2.client.scene.SceneCameraContext;
import com.lowdragmc.lowdraglib2.client.utils.RenderUtils;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.type.TypeHandle;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.variable.VariableKind;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.NodeModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.PortModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.variable.VariableDeclarationModelBase;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.variable.VariableScope;
import com.lowdragmc.lowdraglib2.uitest.capture.FrameCapture;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.StagedVertexBuffer;
import net.minecraft.client.renderer.rendertype.PreparedRenderType;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ProjectionMatrixBuffer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.renderer.texture.TextureContents;
import net.minecraft.client.renderer.texture.TextureProvider2d;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManager;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Vector2f;
import org.joml.Vector3f;
import org.joml.Vector4f;

import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import net.minecraft.world.phys.Vec3;

import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.addBlock;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.addNode;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.setInputConstant;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.setOption;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.wire;

/** Shared plumbing for the RenderType GPU scenarios: bare graphs, an off-screen canvas drawn through the real
 *  material path, and pixel reads. */
final class ShaderTestKit {

    private ShaderTestKit() {}

    /** A RenderType graph with the two fixed stages and nothing else — no default entity network. */
    static final class BareGraph extends RenderTypeGraph {
        @Override
        protected void initializeDefaultEntityShader() {
        }
    }

    /** A bare graph plus its Position (identity), Base Color and Alpha blocks: the output is exactly
     *  {@code vec4(baseColor, alpha)}. */
    record Bare(RenderTypeGraph graph, NodeModel position, NodeModel baseColor, NodeModel alpha) {
        PortModel color() {
            return baseColor.getInputsById().get("color");
        }

        PortModel alphaIn() {
            return alpha.getInputsById().get("alpha");
        }

        PortModel positionIn() {
            return position.getInputsById().get("position");
        }

        Bare settings(UnaryOperator<RenderTypeGraph.Settings> edit) {
            graph.setSettings(edit.apply(graph.getSettings()));
            return this;
        }
    }

    /** A fresh {@link Bare} graph: opaque, LEQUAL with depth writes, no culling. */
    static Bare bare() {
        var graph = new BareGraph();
        var position = addBlock(graph, graph.getVertexStageModel(), VertexModelPositionBlock.class);
        var baseColor = addBlock(graph, graph.getFragmentStageModel(), FragmentBaseColorBlock.class);
        var alpha = addBlock(graph, graph.getFragmentStageModel(), FragmentAlphaBlock.class);
        var bare = new Bare(graph, position, baseColor, alpha);
        return bare.settings(s -> settings(s, s.blend(), s.depthTest(), s.depthWrite(), false));
    }

    /** A bare graph whose base colour is an EXPOSED vec3 variable "Tint", default red. */
    static Bare exposedTint() {
        Bare b = bare();
        wire(b.graph(), b.color(), exposed(b, "Tint", RenderTypeGraphTypes.VEC3, new Vector3f(1, 0, 0)));
        return b;
    }

    /** An EXPOSED variable (a {@code KG_Material} field) in {@code b}'s graph; returns its node's output. */
    static PortModel exposed(Bare b, String name, TypeHandle type, Object defaultValue) {
        return variable(b, name, type, defaultValue, VariableScope.EXPOSED);
    }

    /** A LOCAL variable, whose value is baked into the shader. */
    static PortModel local(Bare b, String name, TypeHandle type, Object value) {
        return variable(b, name, type, value, VariableScope.LOCAL);
    }

    private static PortModel variable(Bare b, String name, TypeHandle type, Object defaultValue, VariableScope scope) {
        var variable = (VariableDeclarationModelBase) b.graph().graphModel.createVariable(
                name, type, defaultValue, VariableKind.INPUT);
        variable.setScope(scope);
        return b.graph().graphModel.createVariableNode(variable, new Vector2f(), null, null).getOutputPort();
    }

    /** A constant {@code vec3} node in {@code b}'s graph. */
    static NodeModel vec3(Bare b, float x, float y, float z) {
        NodeModel node = addNode(b.graph(), Vec3Node.class);
        setInputConstant(node, "x", x);
        setInputConstant(node, "y", y);
        setInputConstant(node, "z", z);
        return node;
    }

    /** An Instance Data node reading the per-instance {@code name}. */
    static NodeModel instanceData(Bare b, String name, String type) {
        NodeModel node = addNode(b.graph(), InstanceDataNode.class);
        setOption(node, InstanceDataNode.OPTION_NAME, name);
        setOption(node, InstanceDataNode.OPTION_TYPE, type);
        return node;
    }

    /** Writes {@code value} to the extra colour target at {@code location}. */
    static void colorTarget(Bare b, int location, String format, Vector4f value) {
        NodeModel block = addBlock(b.graph(), b.graph().getFragmentStageModel(), FragmentColorTargetBlock.class);
        setOption(block, FragmentColorTargetBlock.OPTION_TARGET, String.valueOf(location));
        setOption(block, FragmentColorTargetBlock.OPTION_FORMAT, format);
        setInputConstant(block, "color", value);
    }

    /** A 2×2 texture; image row 0 is the top. */
    static TextureProvider2d texture(int topLeft, int topRight, int bottomLeft, int bottomRight) {
        return texture(2, 2, topLeft, topRight, bottomLeft, bottomRight);
    }

    /** A texture of {@code argb} pixels, row by row from the top. */
    static TextureProvider2d texture(int width, int height, int... argb) {
        return new TextureProvider2d() {
            @Override
            public TextureContents prepareState(ResourceManager resources, Identifier id) {
                var image = new NativeImage(width, height, false);
                for (int i = 0; i < argb.length; i++) image.setPixel(i % width, i / width, argb[i]);
                return new TextureContents(image, null);
            }
        };
    }

    /** {@code s} composed of other vertex elements. */
    static RenderTypeGraph.Settings withFormat(RenderTypeGraph.Settings s, List<String> elements) {
        return new RenderTypeGraph.Settings(elements, s.vertexFormatMode(), s.blend(), s.depthTest(), s.depthWrite(),
                s.cull(), s.outputTarget(), s.affectsOutline(), s.sortOnUpload());
    }

    /** {@code s} with another colour format and depth offset. */
    static RenderTypeGraph.Settings withTarget(RenderTypeGraph.Settings s, RenderTypeGraph.Settings.ColorFormat format,
                                               float offsetFactor, float offsetUnits) {
        return new RenderTypeGraph.Settings(s.vertexFormatElements(), s.vertexFormatMode(), s.blend(), s.depthTest(),
                s.depthWrite(), s.cull(), s.outputTarget(), s.affectsOutline(), s.sortOnUpload(), format,
                offsetFactor, offsetUnits);
    }

    static RenderTypeGraph.Settings settings(RenderTypeGraph.Settings s, RenderTypeGraph.Settings.BlendMode blend,
                                             RenderTypeGraph.Settings.DepthTest depthTest, boolean depthWrite,
                                             boolean cull) {
        return new RenderTypeGraph.Settings(s.vertexFormatElements(), s.vertexFormatMode(), blend, depthTest,
                depthWrite, cull, s.outputTarget(), false, false);
    }

    /** Turns improved transparency on and off, until closed. */
    static final class ImprovedTransparency implements AutoCloseable {
        private final boolean before = Minecraft.getInstance().options.improvedTransparency().get();
        @Nullable private Boolean irisShadersBefore;

        /** Takes effect with the next frame. */
        void set(boolean improved) {
            // Iris turns it off whenever its shaders are on, with a pack or without one.
            if (improved && IrisCompat.LOADED && irisShadersBefore == null) {
                irisShadersBefore = IrisShaders.enabled();
                IrisShaders.set(false);
            }
            Minecraft.getInstance().options.improvedTransparency().set(improved);
        }

        @Override
        public void close() {
            Minecraft.getInstance().options.improvedTransparency().set(before);
            if (irisShadersBefore != null) IrisShaders.set(irisShadersBefore);
        }
    }

    /** Iris's shader switch — only loaded when Iris is. */
    private static final class IrisShaders {
        static boolean enabled() {
            return net.irisshaders.iris.Iris.getIrisConfig().areShadersEnabled();
        }

        static void set(boolean enabled) {
            var config = net.irisshaders.iris.Iris.getIrisConfig();
            config.setShadersEnabled(enabled);
            try {
                config.save();
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        }
    }

    /** The main camera, which a graph's world positions are relative to. */
    static Vec3 cameraPosition() {
        return Minecraft.getInstance().gameRenderer.mainCamera().position();
    }

    /** An orthographic projection {@code half} blocks to each side, near 0.5 and far 64: reversed-Z, as the game's. */
    static Matrix4f ortho(float half) {
        return new Matrix4f().setOrtho(-half, half, -half, half, 64f, 0.5f,
                RenderSystem.getDevice().getDeviceInfo().isZZeroToOne());
    }

    /** One quad at depth {@code z} covering {@code [x0,x1]×[y0,y1]}; uv runs 0..1 left→right, bottom→top. */
    static void quad(VertexConsumer vc, float x0, float y0, float x1, float y1, float z, int argb) {
        quad(vc, new Matrix4f(), x0, y0, x1, y1, z, argb);
    }

    /** The same quad with each corner moved by {@code pose}. */
    static void quad(VertexConsumer vc, Matrix4f pose, float x0, float y0, float x1, float y1, float z, int argb) {
        vertex(vc, pose, x0, y0, z, 0, 0, argb);
        vertex(vc, pose, x1, y0, z, 1, 0, argb);
        vertex(vc, pose, x1, y1, z, 1, 1, argb);
        vertex(vc, pose, x0, y1, z, 0, 1, argb);
    }

    private static void vertex(VertexConsumer vc, Matrix4f pose, float x, float y, float z, float u, float v, int argb) {
        vc.addVertex(pose, x, y, z)
                .setColor(argb)
                .setUv(u, v)
                .setOverlay(OverlayTexture.NO_OVERLAY)
                .setLight(0x00F000F0)
                .setNormal(0, 0, 1);
    }

    /** A small off-screen target; draws use an identity model-view and publish their projection through
     *  {@link SceneCameraContext}. */
    static final class Canvas implements AutoCloseable {
        static final int SIZE = 32;

        final TextureTarget target;
        private final ProjectionMatrixBuffer projectionBuffer = new ProjectionMatrixBuffer("KilaGraph test canvas");

        Canvas() {
            this(GpuFormat.RGBA8_UNORM);
        }

        Canvas(GpuFormat format) {
            target = new TextureTarget("KilaGraph test canvas", SIZE, SIZE, format, GpuFormat.D32_FLOAT);
        }

        /** Clear colour to {@code argb} and depth to the far plane (0, reversed-Z). */
        void clear(int argb) {
            var clear = new Vector4f(((argb >> 16) & 0xFF) / 255f, ((argb >> 8) & 0xFF) / 255f,
                    (argb & 0xFF) / 255f, ((argb >>> 24) & 0xFF) / 255f);
            RenderSystem.getDevice().createCommandEncoder().clearColorAndDepthTextures(
                    target.getColorTexture(), clear, target.getDepthTexture(), RenderSystem.DEFAULT_DEPTH_CLEAR_VALUE);
        }

        /** Draw {@code emit}'s geometry through {@code material} with an identity projection (clip == view). */
        void draw(RenderTypeGraphMaterial material, Consumer<VertexConsumer> emit) {
            draw(material, new Matrix4f(), emit);
        }

        void draw(RenderTypeGraphMaterial material, Matrix4f projection, Consumer<VertexConsumer> emit) {
            withCamera(projection, () -> drawNow(material, emit));
        }

        /** Draw {@code emit}'s geometry through {@code material}'s render type the way Minecraft's own draws go:
         *  prepared (so uploaded) first, then drawn in a pass on this canvas. Seen through the camera set now. */
        void drawNow(RenderTypeGraphMaterial material, Consumer<VertexConsumer> emit) {
            withPrepared(material.renderType(), emit, (prepared, info) -> {
                try (RenderPass pass = openPass()) {
                    prepared.drawFromBuffer(info, pass);
                }
            });
        }

        /** Build {@code emit}'s geometry for {@code renderType} and prepare the type — both before any pass opens —
         *  then hand them to {@code draw}; the geometry lives for the call. */
        static void withPrepared(RenderType renderType, Consumer<VertexConsumer> emit,
                                 BiConsumer<PreparedRenderType, StagedVertexBuffer.ExecuteInfo> draw) {
            try (var bytes = new ByteBufferBuilder(RenderType.TRANSIENT_BUFFER_SIZE)) {
                var builder = new BufferBuilder(bytes, renderType.primitiveTopology(), renderType.format());
                emit.accept(builder);
                MeshData mesh = builder.build();
                if (mesh == null) return;
                try (mesh) {
                    var device = RenderSystem.getDevice();
                    var state = mesh.drawState();
                    PreparedRenderType prepared = renderType.prepare();
                    GpuBuffer vertices = device.createBuffer(() -> "KilaGraph test vertices",
                            GpuBuffer.USAGE_VERTEX, mesh.vertexBuffer());
                    GpuBuffer indices = mesh.indexBuffer() == null ? null : device.createBuffer(
                            () -> "KilaGraph test indices", GpuBuffer.USAGE_INDEX, mesh.indexBuffer());
                    IndexType type = state.indexType();
                    if (indices == null) {
                        var sequential = RenderSystem.getSequentialBuffer(state.primitiveTopology());
                        sequential.getBuffer(state.indexCount()); // grown before the pass opens
                        type = sequential.type();
                    }
                    try {
                        draw.accept(prepared, new StagedVertexBuffer.ExecuteInfo(vertices, indices, type, 0, 0,
                                state.indexCount(), state.primitiveTopology()));
                    } finally {
                        vertices.close();
                        if (indices != null) indices.close();
                    }
                }
            }
        }

        /** Draw like LDLib2's immediate draws do: the render type is prepared inside the already open pass. */
        void drawInPass(RenderTypeGraphMaterial material, Consumer<VertexConsumer> emit) {
            withCamera(new Matrix4f(), () -> {
                try (RenderPass pass = openPass()) {
                    RenderUtils.drawImmediate(pass, material.renderType(), emit);
                }
            });
        }

        /** A render pass on this canvas's colour and depth. */
        RenderPass openPass() {
            RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(
                    () -> "KilaGraph test canvas",
                    KGPassLayouts.of(target.getColorTexture().getFormat(), target.getDepthTexture().getFormat()),
                    target.getColorTextureView(), Optional.empty(),
                    target.getDepthTextureView(), OptionalDouble.empty());
            RenderSystem.bindDefaultUniforms(pass);
            return pass;
        }

        /** Run {@code body} seen through {@code projection}, with an identity model-view. */
        void withCamera(Matrix4f projection, Runnable body) {
            var modelView = RenderSystem.getModelViewStack();
            RenderSystem.backupProjectionMatrix();
            modelView.pushMatrix();
            try {
                RenderSystem.setProjectionMatrix(projectionBuffer.getBuffer(projection), ProjectionType.PERSPECTIVE);
                modelView.identity();
                SceneCameraContext.set(new Matrix4f(), new Matrix4f(projection));
                body.run();
            } finally {
                SceneCameraContext.clear();
                modelView.popMatrix();
                RenderSystem.restoreProjectionMatrix();
            }
        }

        /** Read the target back (synchronous). Row 0 is the top. The caller owns the image. */
        NativeImage read() {
            return FrameCapture.grab(target);
        }

        @Override
        public void close() {
            target.destroyBuffers();
            projectionBuffer.close();
        }
    }

    /** A pixel as {@code {r, g, b, a}} in 0..1. */
    static float[] rgba(NativeImage image, int x, int y) {
        int argb = image.getPixel(x, y);
        return new float[]{((argb >> 16) & 0xFF) / 255f, ((argb >> 8) & 0xFF) / 255f, (argb & 0xFF) / 255f,
                ((argb >>> 24) & 0xFF) / 255f};
    }

    static String fmt(float[] c) {
        return String.format(java.util.Locale.ROOT, "(%.3f, %.3f, %.3f, %.3f)", c[0], c[1], c[2], c[3]);
    }
}
