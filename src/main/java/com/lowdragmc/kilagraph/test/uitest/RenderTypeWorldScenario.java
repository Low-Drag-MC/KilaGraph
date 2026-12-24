package com.lowdragmc.kilagraph.test.uitest;

import com.lowdragmc.kilagraph.rendertype.RenderTypeGraph.Settings.BlendMode;
import com.lowdragmc.kilagraph.rendertype.RenderTypeGraphTypes;
import com.lowdragmc.kilagraph.rendertype.compiler.CompiledShaderGraph;
import com.lowdragmc.kilagraph.rendertype.compiler.GeometrySpaces;
import com.lowdragmc.kilagraph.rendertype.nodes.artistic.curve.SampleCurveNode;
import com.lowdragmc.kilagraph.rendertype.nodes.channel.CombineNode;
import com.lowdragmc.kilagraph.rendertype.nodes.channel.SplitNode;
import com.lowdragmc.kilagraph.rendertype.nodes.input.PositionNode;
import com.lowdragmc.kilagraph.rendertype.nodes.input.TiledWorldPositionNode;
import com.lowdragmc.kilagraph.rendertype.nodes.math.interpolation.LerpNode;
import com.lowdragmc.kilagraph.rendertype.nodes.math.range.OneMinusNode;
import com.lowdragmc.kilagraph.rendertype.nodes.math.round.StepNode;
import com.lowdragmc.kilagraph.rendertype.nodes.scene.SceneColorNode;
import com.lowdragmc.kilagraph.rendertype.runtime.KGPipelines;
import com.lowdragmc.kilagraph.rendertype.runtime.KGPipelines.State;
import com.lowdragmc.kilagraph.rendertype.runtime.RenderTypeFactory;
import com.lowdragmc.kilagraph.rendertype.runtime.RenderTypeGraphMaterial;
import com.lowdragmc.kilagraph.test.uitest.ShaderTestKit.ImprovedTransparency;
import com.lowdragmc.kilagraph.test.uitest.ShaderTestKit.Bare;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.node.Node;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.NodeModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.PortModel;
import com.lowdragmc.lowdraglib2.registry.RegistrationEnvironment;
import com.lowdragmc.lowdraglib2.registry.annotation.LDLRegisterClient;
import com.lowdragmc.lowdraglib2.uitest.ScenarioBuilder;
import com.lowdragmc.lowdraglib2.uitest.ScenarioOptions;
import com.lowdragmc.lowdraglib2.uitest.TestContext;
import com.lowdragmc.lowdraglib2.uitest.UIScenario;
import com.lowdragmc.lowdraglib2.uitest.capture.FrameCapture;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.geom.PartPose;
import net.minecraft.client.model.geom.builders.CubeListBuilder;
import net.minecraft.client.model.geom.builders.LayerDefinition;
import net.minecraft.client.model.geom.builders.MeshDefinition;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.SubmitCustomGeometryEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.addNode;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.setInputConstant;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.setOption;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.wire;
import static com.lowdragmc.kilagraph.test.uitest.ShaderTestKit.bare;
import static com.lowdragmc.kilagraph.test.uitest.ShaderTestKit.exposed;
import static com.lowdragmc.kilagraph.test.uitest.ShaderTestKit.settings;
import static com.lowdragmc.kilagraph.test.uitest.ShaderTestKit.vec3;

/**
 * KilaGraph quads drawn into a real world frame (via {@link SubmitCustomGeometryEvent}), so through the level
 * renderer's own passes, against a wall of known colour — with classic transparency, and with improved
 * (order-independent) transparency, where blended custom geometry draws in the OIT phases or, for a blend they
 * can't express, in the solid phase — as does that blend through a model and a block submit. Blended quads below take
 * their colour and alpha from the camera-relative and tiled world positions and from a curve.
 */
@LDLRegisterClient(name = "kg_rt_world", group = "kilagraph", registry = UIScenario.REGISTRY,
        environment = RegistrationEnvironment.DEV_ONLY)
public class RenderTypeWorldScenario implements UIScenario {

    /** On the superflat surface, looking due south, so far out that a float holds a coordinate to a block. */
    private static final double FEET_X = 16_000_008.5, FEET_Y = -60, FEET_Z = 16_000_000.5;
    /** A known backdrop behind the quads. */
    private static final BlockPos WALL_FROM = BlockPos.containing(FEET_X - 8, FEET_Y, FEET_Z + 9), WALL_TO = WALL_FROM.offset(16, 8, 0);
    /** Translucent terrain before the wall, above the quads: it draws after the scene capture, in the pass the capture
     *  split; and where it is on the quad plane. */
    private static final BlockPos GLASS = BlockPos.containing(FEET_X, FEET_Y + 5, FEET_Z + 8);
    private static final double GLASS_UP = 2.07;
    /** Eye to quad plane, and a quad's half size, in blocks. */
    private static final double DEPTH = 4, HALF = 0.45;
    /** Quad positions on that plane, in blocks right of / above the view centre. */
    private static final double[] COLUMNS = {-3.2, -1.6, 0, 1.6, 3.2};
    private static final double ROW = 1.0;
    /** A row below: a model part and a block model, each of the multiply material, at columns 1 and 3; between them
     *  the quads that are {@link #split} down the middle. */
    private static final double LOW_ROW = -0.8;
    private static final int MODEL_COLUMN = 1, BLOCK_COLUMN = 3;
    private static final int CAMERA_RELATIVE_COLUMN = 0, TILED_COLUMN = 2, CURVE_COLUMN = 4;
    private static final int[] SPLIT_COLUMNS = {CAMERA_RELATIVE_COLUMN, TILED_COLUMN, CURVE_COLUMN};
    private static final String[] SPLIT_NAMES = {"camera-relative position", "tiled world position", "curve"};
    private static final int FULL_BRIGHT = 0x00F000F0;
    private static final float TOL = 5f / 255f;
    /** The blended quads' colour, (0.5, 0.25, 0). */
    private static final float[] C = {0.5f, 0.25f, 0f};

    @Nullable private static volatile Scene shown;
    private static boolean listening;
    @Nullable private static ImprovedTransparency transparency;
    @Nullable private static java.util.concurrent.CompletableFuture<Void> reload;
    private static final String BUILD = "preview build";

    @Override
    public void configure(ScenarioOptions options) {
        options.defaultSettleMs(0).tags("kilagraph", "rendertype", "gpu")
                .defaultTimeoutMs(120_000).scenarioTimeoutMs(300_000);
    }

    @Override
    public void define(ScenarioBuilder s) {
        s.step("classic transparency", ctx -> {
                    transparency = new ImprovedTransparency();
                    transparency.set(false);
                })
                .teleportPlayer(FEET_X, FEET_Y, FEET_Z, 0, 0)
                .fill(WALL_FROM, WALL_TO, Blocks.CONCRETE.lightGray().defaultBlockState())
                .fill(GLASS, GLASS, Blocks.STAINED_GLASS.red().defaultBlockState())
                .awaitClientChunk(WALL_FROM)
                .waitUntil("the player stands in place", ctx -> ctx.mc().player != null
                        && ctx.mc().player.position().distanceToSqr(FEET_X, FEET_Y, FEET_Z) < 0.01)
                .step("build the materials", RenderTypeWorldScenario::build)
                .waitUntil("the wall is on screen", RenderTypeWorldScenario::wallVisible)
                .frames(10)
                .step("classic: the wall behind each quad", RenderTypeWorldScenario::recordWall)
                .step("show the quads", ctx -> scene(ctx).visible = true)
                .frames(10)
                .step("classic: each quad over the wall", ctx -> check(ctx, "classic"))
                .step("screenshot", ctx -> ctx.screenshot("classic"))
                .step("hide the quads, improved transparency", ctx -> {
                    scene(ctx).visible = false;
                    transparency.set(true);
                })
                .waitUntil("the renderer uses it", ctx -> Minecraft.getInstance().gameRenderer.useImprovedTransparency())
                .waitUntil("the wall is on screen again", RenderTypeWorldScenario::wallVisible)
                .frames(10)
                .step("improved: the wall behind each quad", RenderTypeWorldScenario::recordWall)
                .step("show the quads", ctx -> scene(ctx).visible = true)
                .frames(10)
                .step("improved: each quad over the wall", ctx -> check(ctx, "improved"))
                .step("screenshot", ctx -> ctx.screenshot("improved"))
                .step("improved: a material for another renderer compiles nothing", ctx -> {
                    CompiledShaderGraph compiled = blended(BlendMode.TRANSLUCENT, 0.7f).graph().createCompiler().compile();
                    try (RenderTypeGraphMaterial material = RenderTypeFactory.createUncompiledMaterial(compiled)) {
                        ctx.require("the material is made", material != null);
                        var pipelines = RenderTypeFactory.getOrBuildPipelines(compiled);
                        ctx.check("neither its main nor its OIT pipelines", !pipelines.oit().isEmpty()
                                && pipelines.all().stream().noneMatch(KGPipelines::isCompiled));
                    }
                })
                // A reload replaces the pipeline cache, closing the compiled generated pipelines with it.
                .step("reload resources, with a preview's build under way", ctx -> {
                    CompiledShaderGraph preview = blended(BlendMode.TRANSLUCENT, 0.3f).graph().createCompiler()
                            .editorPreview().compile();
                    ctx.put(BUILD, preview);
                    ctx.require("it is compiling", RenderTypeFactory.buildInBackground(preview) == State.COMPILING);
                    reload = Minecraft.getInstance().reloadResourcePacks();
                })
                .waitUntil("the reload is done", ctx -> reload != null && reload.isDone())
                .waitUntil("the wall is on screen again", RenderTypeWorldScenario::wallVisible)
                .frames(10)
                .step("after the reload: each quad over the wall", ctx -> check(ctx, "after a reload"))
                .waitUntil("the build finishes with the new sources",
                        ctx -> RenderTypeFactory.buildInBackground(ctx.get(BUILD)) == State.COMPILED)
                .step("dropping it frees its pipelines", ctx -> {
                    var pipelines = RenderTypeFactory.getOrBuildPipelines(ctx.get(BUILD)).all();
                    ctx.check("main and OIT pipelines were compiled", pipelines.stream().allMatch(KGPipelines::isCompiled));
                    RenderTypeFactory.abandonBuild(ctx.get(BUILD));
                    ctx.check("none is left", pipelines.stream().noneMatch(KGPipelines::isCompiled));
                })
                .teardown("restore transparency, free the materials", ctx -> {
                    Scene scene = shown;
                    shown = null;
                    if (transparency != null) transparency.close();
                    transparency = null;
                    if (scene != null) scene.materials.forEach(RenderTypeGraphMaterial::close);
                });
    }

    private static void build(TestContext ctx) {
        if (!listening) {
            listening = true;
            NeoForge.EVENT_BUS.addListener(SubmitCustomGeometryEvent.class, RenderTypeWorldScenario::submit);
        }
        Scene scene = new Scene(Minecraft.getInstance().gameRenderer.mainCamera());
        shown = scene; // before the first add: a failed compile below must still free what was built
        scene.opaque = scene.add(ctx, solid(1, 0, 1, BlendMode.OPAQUE), 0);
        scene.translucent = scene.add(ctx, blended(BlendMode.TRANSLUCENT, 0.5f), 1);
        scene.additive = scene.add(ctx, blended(BlendMode.ADDITIVE, 1), 2);
        scene.multiply = scene.add(ctx, blended(BlendMode.MULTIPLY, 1), 3);
        scene.sceneColor = scene.add(ctx, sceneColor(), 4);
        ctx.check("a multiply draws in the solid phase", scene.multiply.drawsInSolidPhase());
        // Facing south, x falls from left to right.
        scene.add(ctx, split(PositionNode.class, "out", (float) -COLUMNS[CAMERA_RELATIVE_COLUMN],
                GeometrySpaces.OPTION, GeometrySpaces.CAMERA_RELATIVE), CAMERA_RELATIVE_COLUMN, LOW_ROW);
        scene.add(ctx, split(TiledWorldPositionNode.class, "position", 0.5f, "size", 1), TILED_COLUMN, LOW_ROW);
        scene.add(ctx, curve(), CURVE_COLUMN, LOW_ROW);
        // Culled, so of the model's and the block's faces only those toward the camera multiply the wall.
        Bare culled = blended(BlendMode.MULTIPLY, 1)
                .settings(s -> settings(s, s.blend(), s.depthTest(), s.depthWrite(), true));
        scene.multiplyCulled = RenderTypeFactory.createMaterial(culled.graph());
        ctx.require("the culled multiply compiles", scene.multiplyCulled != null);
        scene.materials.add(scene.multiplyCulled);
    }

    private static Scene scene(TestContext ctx) {
        Scene scene = shown;
        ctx.require("the scene is built", scene != null);
        return scene;
    }

    /** The wall shows where the quads go, as light grey. */
    private static boolean wallVisible(TestContext ctx) {
        Scene scene = shown;
        if (scene == null) return false;
        try (NativeImage frame = FrameCapture.grab(Minecraft.getInstance().gameRenderer.mainRenderTarget())) {
            float[] px = scene.sample(frame, (COLUMNS[2] + COLUMNS[3]) / 2, ROW); // between the quads
            float max = Math.max(px[0], Math.max(px[1], px[2])), min = Math.min(px[0], Math.min(px[1], px[2]));
            return max - min < 0.08f && max > 0.3f;
        }
    }

    /** The wall at each quad's place, while the quads are hidden: what each blends over. */
    private static void recordWall(TestContext ctx) {
        Scene scene = scene(ctx);
        try (NativeImage frame = FrameCapture.grab(Minecraft.getInstance().gameRenderer.mainRenderTarget())) {
            for (int i = 0; i < COLUMNS.length; i++) scene.wall[i] = scene.sample(frame, COLUMNS[i], ROW);
            scene.wallAtModel = scene.sample(frame, COLUMNS[MODEL_COLUMN], LOW_ROW);
            scene.wallAtBlock = scene.sample(frame, COLUMNS[BLOCK_COLUMN], LOW_ROW);
            for (int i = 0; i < SPLIT_COLUMNS.length; i++) {
                scene.wallLeft[i] = scene.sample(frame, COLUMNS[SPLIT_COLUMNS[i]] - HALF / 2, LOW_ROW);
                scene.wallRight[i] = scene.sample(frame, COLUMNS[SPLIT_COLUMNS[i]] + HALF / 2, LOW_ROW);
            }
        }
    }

    private static void check(TestContext ctx, String mode) {
        Scene scene = scene(ctx);
        try (NativeImage frame = FrameCapture.grab(Minecraft.getInstance().gameRenderer.mainRenderTarget())) {
            float[][] w = scene.wall;
            expect(ctx, mode + ": opaque magenta", scene.sample(frame, COLUMNS[0], ROW), 1, 0, 1);
            expect(ctx, mode + ": translucent over the wall", scene.sample(frame, COLUMNS[1], ROW),
                    C[0] * 0.5f + w[1][0] * 0.5f, C[1] * 0.5f + w[1][1] * 0.5f, C[2] * 0.5f + w[1][2] * 0.5f);
            expect(ctx, mode + ": additive over the wall", scene.sample(frame, COLUMNS[2], ROW),
                    Math.min(1, C[0] + w[2][0]), Math.min(1, C[1] + w[2][1]), Math.min(1, C[2] + w[2][2]));
            expect(ctx, mode + ": multiply over the wall", scene.sample(frame, COLUMNS[3], ROW),
                    C[0] * w[3][0], C[1] * w[3][1], C[2] * w[3][2]);
            expect(ctx, mode + ": Scene Color shows the wall behind it", scene.sample(frame, COLUMNS[4], ROW),
                    w[4][0], w[4][1], w[4][2]);
            float[] glass = scene.sample(frame, 0, GLASS_UP);
            ctx.check(mode + ": translucent terrain draws", glass[0] > glass[1] + 0.1f && glass[0] > glass[2] + 0.1f,
                    "reddish", rgb(glass));
            float[] m = scene.wallAtModel, k = scene.wallAtBlock;
            expect(ctx, mode + ": a multiply model part over the wall",
                    scene.sample(frame, COLUMNS[MODEL_COLUMN], LOW_ROW), C[0] * m[0], C[1] * m[1], C[2] * m[2]);
            expect(ctx, mode + ": a multiply block model over the wall",
                    scene.sample(frame, COLUMNS[BLOCK_COLUMN], LOW_ROW), C[0] * k[0], C[1] * k[1], C[2] * k[2]);
            for (int i = 0; i < SPLIT_COLUMNS.length; i++) {
                double column = COLUMNS[SPLIT_COLUMNS[i]];
                float[] l = scene.wallLeft[i], r = scene.wallRight[i];
                expect(ctx, mode + ": 3/4 red where the " + SPLIT_NAMES[i] + " is above",
                        scene.sample(frame, column - HALF / 2, LOW_ROW), 0.75f + 0.25f * l[0], 0.25f * l[1], 0.25f * l[2]);
                expect(ctx, mode + ": 1/4 green where the " + SPLIT_NAMES[i] + " is below",
                        scene.sample(frame, column + HALF / 2, LOW_ROW), 0.75f * r[0], 0.25f + 0.75f * r[1], 0.75f * r[2]);
            }
        }
    }

    private static void expect(TestContext ctx, String what, float[] px, float r, float g, float b) {
        boolean ok = Math.abs(px[0] - r) <= TOL && Math.abs(px[1] - g) <= TOL && Math.abs(px[2] - b) <= TOL;
        ctx.check(what, ok, rgb(new float[]{r, g, b}), rgb(px));
    }

    private static String rgb(float[] c) {
        return String.format(Locale.ROOT, "(%.3f, %.3f, %.3f)", c[0], c[1], c[2]);
    }

    // ---- graphs ----------------------------------------------------------------------------------

    /** A 1×1 block square, 1/16 deep, facing −Z (the camera). */
    private static ModelPart cube() {
        var mesh = new MeshDefinition();
        mesh.getRoot().addOrReplaceChild("cube", CubeListBuilder.create().addBox(-8, -8, 0, 16, 16, 1), PartPose.ZERO);
        return LayerDefinition.create(mesh, 16, 16).bakeRoot();
    }

    @SuppressWarnings("deprecation") // the plain collectParts, for a block model without a level
    private static List<BlockStateModelPart> stone() {
        List<BlockStateModelPart> parts = new ArrayList<>();
        Minecraft.getInstance().getModelManager().getBlockStateModelSet().get(Blocks.STONE.defaultBlockState())
                .collectParts(RandomSource.create(0), parts);
        return parts;
    }

    private static Bare solid(float r, float g, float b, BlendMode blend) {
        Bare graph = bare().settings(s -> settings(s, blend, s.depthTest(), blend == BlendMode.OPAQUE, false));
        wire(graph.graph(), graph.color(), vec3(graph, r, g, b).getOutputsById().get("out"));
        return graph;
    }

    /** {@link #C} at {@code alpha}, blended with {@code blend}. */
    private static Bare blended(BlendMode blend, float alpha) {
        Bare graph = solid(C[0], C[1], C[2], blend);
        wire(graph.graph(), graph.alphaIn(), vec3(graph, alpha, 0, 0).getOutputsById().get("out"));
        return graph;
    }

    /** {@link #split} where {@code node}'s {@code out} has x above {@code edge}. */
    private static Bare split(Class<? extends Node> nodeClass, String out, float edge, String option, Object value) {
        Bare graph = bare();
        NodeModel node = addNode(graph.graph(), nodeClass);
        setOption(node, option, value);
        NodeModel split = addNode(graph.graph(), SplitNode.class);
        wire(graph.graph(), split.getInputsById().get("in"), node.getOutputsById().get(out));
        NodeModel step = addNode(graph.graph(), StepNode.class);
        setInputConstant(step, "a", edge);
        wire(graph.graph(), step.getInputsById().get("b"), split.getOutputsById().get("r"));
        return split(graph, step.getOutputsById().get("out"));
    }

    /** {@link #split} on the left half of the quad, by a curve over its uv. */
    private static Bare curve() {
        Bare graph = bare();
        NodeModel sample = addNode(graph.graph(), SampleCurveNode.class);
        wire(graph.graph(), sample.getInputsById().get("curve"),
                exposed(graph, "Ramp", RenderTypeGraphTypes.CURVE, IrisShaderpackScenario.stepCurve(true)));
        return split(graph, sample.getOutputsById().get("value"));
    }

    /** Red at alpha 0.75 where {@code above} is 1, green at alpha 0.25 where it is 0, blended over what is behind. */
    private static Bare split(Bare graph, PortModel above) {
        NodeModel below = addNode(graph.graph(), OneMinusNode.class);
        wire(graph.graph(), below.getInputsById().get("a"), above);
        NodeModel combine = addNode(graph.graph(), CombineNode.class);
        wire(graph.graph(), combine.getInputsById().get("r"), above);
        wire(graph.graph(), combine.getInputsById().get("g"), below.getOutputsById().get("out"));
        wire(graph.graph(), graph.color(), combine.getOutputsById().get("rgb"));
        NodeModel alpha = addNode(graph.graph(), LerpNode.class);
        setInputConstant(alpha, "a", 0.25f);
        setInputConstant(alpha, "b", 0.75f);
        wire(graph.graph(), alpha.getInputsById().get("t"), above);
        wire(graph.graph(), graph.alphaIn(), alpha.getOutputsById().get("out"));
        return graph.settings(s -> settings(s, BlendMode.TRANSLUCENT, s.depthTest(), false, false));
    }

    /** The captured scene at the fragment's own screen position: in front of the wall, it shows the wall. */
    private static Bare sceneColor() {
        Bare graph = bare().settings(s -> settings(s, BlendMode.TRANSLUCENT, s.depthTest(), false, false));
        NodeModel scene = addNode(graph.graph(), SceneColorNode.class);
        wire(graph.graph(), graph.color(), scene.getOutputsById().get("out"));
        return graph;
    }

    // ---- the scene -------------------------------------------------------------------------------

    private static void submit(SubmitCustomGeometryEvent event) {
        Scene scene = shown;
        if (scene == null || !scene.visible) return;
        Vec3 camera = event.getLevelRenderState().cameraRenderState.pos;
        var collector = event.getSubmitNodeCollector();
        for (Quad quad : scene.quads) {
            Vec3 center = scene.at(COLUMNS[quad.column()], quad.row()).subtract(camera);
            collector.submitCustomGeometry(event.getPoseStack(), quad.material().renderType(),
                    (pose, vc) -> scene.emit(pose, vc, center));
        }
        PoseStack poseStack = event.getPoseStack();
        Vec3 model = scene.at(COLUMNS[MODEL_COLUMN], LOW_ROW).subtract(camera);
        poseStack.pushPose();
        poseStack.translate(model.x, model.y, model.z);
        collector.submitModelPart(scene.cube, poseStack, scene.multiplyCulled.renderType(), FULL_BRIGHT,
                OverlayTexture.NO_OVERLAY, null);
        poseStack.popPose();
        // The block spans (0, 0, 0)..(1, 1, 1): its north face goes on the plane, centred.
        Vec3 block = scene.at(COLUMNS[BLOCK_COLUMN], LOW_ROW).subtract(camera);
        poseStack.pushPose();
        poseStack.translate(block.x - 0.5, block.y - 0.5, block.z);
        collector.submitBlockModel(poseStack, scene.multiplyCulled.renderType(), scene.stone, new int[0], FULL_BRIGHT,
                OverlayTexture.NO_OVERLAY, 0);
        poseStack.popPose();
    }

    private record Quad(RenderTypeGraphMaterial material, int column, double row) {}

    private static final class Scene {
        /** Every material, closed at teardown. */
        final List<RenderTypeGraphMaterial> materials = new ArrayList<>();
        final List<Quad> quads = new ArrayList<>();
        final ModelPart cube = cube();
        final List<BlockStateModelPart> stone = stone();
        /** The quad plane in world space. */
        final Vec3 center, right, up, toCamera;
        RenderTypeGraphMaterial opaque, translucent, additive, multiply, sceneColor, multiplyCulled;
        /** The wall at each column, and behind what is in the row below, while the scene is hidden. */
        final float[][] wall = new float[COLUMNS.length][];
        final float[][] wallLeft = new float[SPLIT_COLUMNS.length][], wallRight = new float[SPLIT_COLUMNS.length][];
        float[] wallAtModel, wallAtBlock;
        volatile boolean visible;

        Scene(Camera camera) {
            Vector3f forward = new Vector3f(camera.forwardVector());
            Vector3f left = new Vector3f(camera.leftVector());
            Vector3f upVector = new Vector3f(camera.upVector());
            this.center = camera.position().add(forward.x * DEPTH, forward.y * DEPTH, forward.z * DEPTH);
            this.right = new Vec3(-left.x, -left.y, -left.z);
            this.up = new Vec3(upVector.x, upVector.y, upVector.z);
            this.toCamera = new Vec3(-forward.x, -forward.y, -forward.z);
        }

        RenderTypeGraphMaterial add(TestContext ctx, Bare graph, int column) {
            return add(ctx, graph, column, ROW);
        }

        RenderTypeGraphMaterial add(TestContext ctx, Bare graph, int column, double row) {
            RenderTypeGraphMaterial material = RenderTypeFactory.createMaterial(graph.graph());
            ctx.require("the graph compiles", material != null);
            materials.add(material);
            quads.add(new Quad(material, column, row));
            return material;
        }

        Vec3 at(double r, double u) {
            return center.add(right.scale(r)).add(up.scale(u));
        }

        void emit(PoseStack.Pose pose, VertexConsumer vc, Vec3 c) {
            corner(pose, vc, c, -1, -1, 0, 0);
            corner(pose, vc, c, 1, -1, 1, 0);
            corner(pose, vc, c, 1, 1, 1, 1);
            corner(pose, vc, c, -1, 1, 0, 1);
        }

        private void corner(PoseStack.Pose pose, VertexConsumer vc, Vec3 c, int sx, int sy, float u, float v) {
            Vec3 p = c.add(right.scale(sx * HALF)).add(up.scale(sy * HALF));
            vc.addVertex(pose, (float) p.x, (float) p.y, (float) p.z)
                    .setColor(-1)
                    .setUv(u, v)
                    .setOverlay(OverlayTexture.NO_OVERLAY)
                    .setLight(FULL_BRIGHT)
                    .setNormal(pose, (float) toCamera.x, (float) toCamera.y, (float) toCamera.z);
        }

        /** Mean colour of a 9×9 patch around the plane point (r, u). */
        float[] sample(NativeImage frame, double r, double u) {
            Camera camera = Minecraft.getInstance().gameRenderer.mainCamera();
            Vec3 rel = at(r, u).subtract(camera.position());
            Vector4f clip = camera.getViewRotationProjectionMatrix(new Matrix4f())
                    .transform(new Vector4f((float) rel.x, (float) rel.y, (float) rel.z, 1));
            int cx = Math.round((clip.x / clip.w * 0.5f + 0.5f) * frame.getWidth());
            int cy = Math.round((0.5f - clip.y / clip.w * 0.5f) * frame.getHeight());
            float[] sum = new float[4];
            int n = 0;
            for (int y = cy - 4; y <= cy + 4; y++) {
                for (int x = cx - 4; x <= cx + 4; x++) {
                    if (x < 0 || y < 0 || x >= frame.getWidth() || y >= frame.getHeight()) continue;
                    float[] px = ShaderTestKit.rgba(frame, x, y);
                    for (int i = 0; i < 4; i++) sum[i] += px[i];
                    n++;
                }
            }
            for (int i = 0; i < 4; i++) sum[i] /= Math.max(1, n);
            return sum;
        }
    }
}
