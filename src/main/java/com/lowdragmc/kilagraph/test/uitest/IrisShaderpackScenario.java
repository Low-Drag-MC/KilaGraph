package com.lowdragmc.kilagraph.test.uitest;

import com.lowdragmc.kilagraph.rendertype.RenderTypeGraph.Settings.BlendMode;
import com.lowdragmc.kilagraph.rendertype.RenderTypeGraph;
import com.lowdragmc.kilagraph.rendertype.RenderTypeGraph.Settings.ColorFormat;
import com.lowdragmc.kilagraph.rendertype.RenderTypeGraphTypes;
import com.lowdragmc.kilagraph.rendertype.compiler.CompiledShaderGraph;
import com.lowdragmc.kilagraph.rendertype.compiler.GeometrySpaces;
import com.lowdragmc.kilagraph.rendertype.compiler.GlslType;
import com.lowdragmc.kilagraph.rendertype.compiler.ShaderExpr;
import com.lowdragmc.kilagraph.rendertype.compiler.ShaderGraphCompiler;
import com.lowdragmc.kilagraph.rendertype.format.VertexFormatPresets;
import com.lowdragmc.kilagraph.rendertype.iris.IrisCompat;
import com.lowdragmc.kilagraph.rendertype.iris.IrisShaderInjector;
import com.lowdragmc.kilagraph.rendertype.iris.IrisSurfaceRegistry;
import com.lowdragmc.kilagraph.rendertype.nodes.artistic.curve.SampleCurveNode;
import com.lowdragmc.kilagraph.rendertype.nodes.artistic.gradient.SampleGradientNode;
import com.lowdragmc.kilagraph.rendertype.nodes.channel.CombineNode;
import com.lowdragmc.kilagraph.rendertype.nodes.channel.SplitNode;
import com.lowdragmc.kilagraph.rendertype.nodes.fragment.FragmentAlphaDiscardBlock;
import com.lowdragmc.kilagraph.rendertype.nodes.input.PositionNode;
import com.lowdragmc.kilagraph.rendertype.nodes.input.TiledWorldPositionNode;
import com.lowdragmc.kilagraph.rendertype.nodes.math.basic.AddNode;
import com.lowdragmc.kilagraph.rendertype.nodes.math.basic.MultiplyNode;
import com.lowdragmc.kilagraph.rendertype.nodes.math.range.OneMinusNode;
import com.lowdragmc.kilagraph.rendertype.nodes.math.round.StepNode;
import com.lowdragmc.kilagraph.rendertype.nodes.scene.SceneColorNode;
import com.lowdragmc.kilagraph.rendertype.nodes.texture.SamplerTexture2DNode;
import com.lowdragmc.kilagraph.rendertype.nodes.texture.TextureNode;
import com.lowdragmc.kilagraph.rendertype.runtime.KGInstanceBuffer;
import com.lowdragmc.kilagraph.rendertype.runtime.KGMesh;
import com.lowdragmc.kilagraph.rendertype.runtime.RenderTypeFactory;
import com.lowdragmc.kilagraph.rendertype.runtime.RenderTypeGraphMaterial;
import com.lowdragmc.kilagraph.rendertype.runtime.SceneCaptureManager;
import com.lowdragmc.kilagraph.test.uitest.ShaderTestKit.Bare;
import com.lowdragmc.lowdraglib2.client.utils.RenderUtils;
import com.lowdragmc.lowdraglib2.math.GradientColor;
import com.lowdragmc.lowdraglib2.math.curve.ExplicitCubicBezierCurve2;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.node.Node;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.variable.IVariable;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.NodeModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.PortModel;
import com.lowdragmc.lowdraglib2.registry.RegistrationEnvironment;
import com.lowdragmc.lowdraglib2.registry.annotation.LDLRegisterClient;
import com.lowdragmc.lowdraglib2.uitest.ScenarioBuilder;
import com.lowdragmc.lowdraglib2.uitest.ScenarioOptions;
import com.lowdragmc.lowdraglib2.uitest.TestContext;
import com.lowdragmc.lowdraglib2.uitest.UIScenario;
import com.lowdragmc.lowdraglib2.uitest.capture.FrameCapture;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.renderpearl.api.commands.RenderPass;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderPassLayouts;
import net.minecraft.client.renderer.pipeline.RenderPipelines;
import net.minecraft.client.renderer.pipeline.variant.EntityRenderPipelineVariant;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.event.SubmitCustomGeometryEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Vector2f;
import org.joml.Vector3f;
import org.joml.Vector4f;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.addBlock;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.addNode;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.setInputConstant;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.setOption;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.wire;
import static com.lowdragmc.kilagraph.test.uitest.ShaderTestKit.bare;
import static com.lowdragmc.kilagraph.test.uitest.ShaderTestKit.colorTarget;
import static com.lowdragmc.kilagraph.test.uitest.ShaderTestKit.exposed;
import static com.lowdragmc.kilagraph.test.uitest.ShaderTestKit.exposedTint;
import static com.lowdragmc.kilagraph.test.uitest.ShaderTestKit.instanceData;
import static com.lowdragmc.kilagraph.test.uitest.ShaderTestKit.local;
import static com.lowdragmc.kilagraph.test.uitest.ShaderTestKit.settings;
import static com.lowdragmc.kilagraph.test.uitest.ShaderTestKit.texture;
import static com.lowdragmc.kilagraph.test.uitest.ShaderTestKit.vec3;
import static com.lowdragmc.kilagraph.test.uitest.ShaderTestKit.withFormat;
import static com.lowdragmc.kilagraph.test.uitest.ShaderTestKit.withTarget;

/**
 * KilaGraph quads drawn in the world (via {@link SubmitCustomGeometryEvent}) without a pack and under each
 * pack in {@code run/shaderpacks}, checked by pixel colour (by hue under a pack); with each pack, also the blends
 * that draw in the solid phase, Scene Color, and the shadows our surfaces cast. Skipped without Iris.
 */
@LDLRegisterClient(name = "kg_iris", group = "kilagraph", registry = UIScenario.REGISTRY,
        environment = RegistrationEnvironment.DEV_ONLY)
public class IrisShaderpackScenario implements UIScenario {

    private static final String[] PACKS = {"BSL_v10.1.3.zip", "ComplementaryReimagined_r5.8.1.zip"};

    /** On the superflat surface, looking due south, so far out that a float holds a coordinate to a block. */
    private static final double FEET_X = 16_000_008.5, FEET_Y = -60, FEET_Z = 16_000_000.5;
    /** A known backdrop behind the quads. */
    private static final BlockPos WALL_FROM = BlockPos.containing(FEET_X - 8, -60, FEET_Z + 9), WALL_TO = WALL_FROM.offset(16, 8, 0);
    /** Eye to quad plane, and a quad's half size, in blocks. */
    private static final double DEPTH = 4, HALF = 0.45;
    /** Quad positions on that plane, in blocks right of / above the view centre. */
    private static final double COL_0 = -4.5, COL_1 = -3.2, COL_2 = -1.6, COL_3 = 0, COL_4 = 1.6, COL_5 = 3.2, COL_6 = 4.5,
            HIGH = 2.05, TOP = 1.0, BOTTOM = -0.9;
    /** Where the displacing graph's quad is submitted, and how far down it moves it. */
    private static final double DISPLACED_UP = -0.6;
    private static final float DROP = 0.9f;
    /** A row between the two, in front of a cyan patch of the wall (see {@link #wallPatch}): the blend checks. */
    private static final double MIDDLE = 0.05;
    private static final double EYE_HEIGHT = 1.62;
    /** Due north and down at the ground for the shadow checks — away from the wall, whose own shadow could reach the
     *  ground in front of it. */
    private static final float SHADOW_YAW = 180, SHADOW_PITCH = 35;
    /** The ground under the opaque and the clear caster, which only Iris's shadow pass draws (see {@link #drawCasters}),
     *  their height above it and their half size. Long enough along z, and apart along x, for a tilted noon sun. */
    private static final Vec3 UNDER_OPAQUE = new Vec3(FEET_X + 4, FEET_Y, FEET_Z - 5),
            UNDER_CLEAR = new Vec3(FEET_X - 4, FEET_Y, FEET_Z - 5);
    private static final double CASTER_HEIGHT = 4, CASTER_HALF_X = 4, CASTER_HALF_Z = 8;
    /** The gradient-displaced quad is submitted this far above {@link #HIGH}, off the screen, and moves down by it. */
    private static final float GRADIENT_DROP = 1.25f;
    /** Frames for a pack's TAA to settle. */
    private static final int SETTLE_FRAMES = 90;
    private static final int FULL_BRIGHT = 0x00F000F0;
    private static final Identifier CHECKER = Identifier.fromNamespaceAndPath("kilagraph", "uitest/iris_checker");
    private static final Identifier CUTOUT = Identifier.fromNamespaceAndPath("kilagraph", "uitest/iris_cutout");
    private static final Identifier WHITE_CONCRETE = Identifier.withDefaultNamespace("textures/block/white_concrete.png");
    /** Transparent white: left on the overlay unit by another draw, it paints an unbound material white. */
    private static final Identifier STALE = Identifier.fromNamespaceAndPath("kilagraph", "uitest/iris_stale");

    private static final float[] MAGENTA = {1, 0, 1}, CYAN = {0, 1, 1}, YELLOW = {1, 1, 0}, BLUE = {0, 0, 1},
            RED = {1, 0, 0}, GREEN = {0, 1, 0}, WHITE_RGB = {1, 1, 1};

    /** The scene under test, and the one being drawn (null when none). */
    @Nullable private static Scene built;
    @Nullable private static volatile Scene shown;
    private static boolean listening;
    /** Whether the shadow pass draws the casters. */
    private static volatile boolean castersShown;

    @Override
    public void configure(ScenarioOptions options) {
        options.defaultSettleMs(0).tags("kilagraph", "rendertype", "iris", "gpu")
                .defaultTimeoutMs(120_000).scenarioTimeoutMs(900_000);
    }

    @Override
    public void define(ScenarioBuilder s) {
        if (!IrisCompat.ENABLED) {
            s.step("Iris is not loaded, or our integration is off — nothing to test",
                    ctx -> ctx.log("Iris compatibility needs Iris on the classpath"));
            return;
        }
        BlockPos[] whitePatch = wallPatch(COL_2, MIDDLE), redPatch = wallPatch(COL_4, MIDDLE);
        s.step("start without a shaderpack", ctx -> {
                    Packs.remember();
                    Packs.use(null);
                })
                // A known sun for the shadows.
                .runCommand("gamerule advance_time false")
                .runCommand("gamerule advance_weather false")
                .runCommand("time set noon")
                .runCommand("weather clear")
                .teleportPlayer(FEET_X, FEET_Y, FEET_Z, 0, 0)
                .fill(WALL_FROM, WALL_TO, Blocks.CONCRETE.lightGray().defaultBlockState())
                .fill(whitePatch[0], whitePatch[1], Blocks.CONCRETE.cyan().defaultBlockState())
                .fill(redPatch[0], redPatch[1], Blocks.CONCRETE.cyan().defaultBlockState())
                .awaitClientChunk(WALL_FROM)
                .waitUntil("the player stands in place", ctx -> ctx.mc().player != null
                        && ctx.mc().player.position().distanceToSqr(FEET_X, FEET_Y, FEET_Z) < 0.01)
                .step("build the materials", IrisShaderpackScenario::build)
                // Sodium meshes the terrain, so check the frame rather than vanilla's section state.
                .waitUntil("the wall is on screen", IrisShaderpackScenario::wallVisible)
                .step("show the quads", ctx -> shown = scene(ctx))
                .frames(10)
                .step("without a pack, KilaGraph draws exact colours", IrisShaderpackScenario::checkVanilla)
                .step("screenshot", ctx -> ctx.screenshot("no_pack"))
                .step("record what is behind the blends", IrisShaderpackScenario::recordBehind)
                .step("show the blends", ctx -> scene(ctx).overlaysShown = true)
                .frames(10)
                .step("without a pack, the blends combine with what is behind", IrisShaderpackScenario::checkBlendsVanilla)
                .step("hide the blends", ctx -> scene(ctx).overlaysShown = false);
        for (int i = 0; i < PACKS.length; i++) {
            String pack = PACKS[i];
            int index = i;
            s.step("enable " + pack, ctx -> enable(ctx, pack))
                    .waitUntil(pack + " is running with our surfaces injected", ctx ->
                            IrisCompat.isShaderPackInUse()
                                    && IrisShaderInjector.lastInjectedGeneration() >= IrisSurfaceRegistry.generation())
                    .frames(SETTLE_FRAMES)
                    .step("screenshot", ctx -> ctx.screenshot(tag(pack)))
                    .step(pack + ": every quad shows its graph's colour", ctx -> checkPack(ctx, pack))
                    .step("record what is behind the blends", IrisShaderpackScenario::recordBehind)
                    .step("show the blends", ctx -> {
                        scene(ctx).capturesAtShow = SceneCaptureManager.INSTANCE.irisColorCaptures();
                        scene(ctx).overlaysShown = true;
                    })
                    .frames(SETTLE_FRAMES)
                    .step(pack + ": the blends combine with what is behind", ctx -> checkBlendsPack(ctx, pack))
                    .step("screenshot", ctx -> ctx.screenshot(tag(pack) + "_blends"))
                    .step("hide the blends and the quads", ctx -> {
                        scene(ctx).overlaysShown = false;
                        shown = null;
                    })
                    .teleportPlayer(FEET_X, FEET_Y, FEET_Z, SHADOW_YAW, SHADOW_PITCH)
                    .waitUntil("the player looks at the ground", ctx -> looks(ctx, SHADOW_YAW, SHADOW_PITCH))
                    .frames(SETTLE_FRAMES)
                    .step("record the lit ground", IrisShaderpackScenario::recordGround)
                    .step("cast shadows", ctx -> castersShown = true)
                    .frames(SETTLE_FRAMES)
                    .step(pack + ": an opaque surface casts a shadow, a clear one doesn't", ctx -> checkShadows(ctx, pack))
                    .step("screenshot", ctx -> ctx.screenshot(tag(pack) + "_shadows"))
                    .step("stop casting", ctx -> castersShown = false)
                    .teleportPlayer(FEET_X, FEET_Y, FEET_Z, 0, 0)
                    .waitUntil("the player looks at the quads", ctx -> looks(ctx, 0, 0))
                    .step("show the quads", ctx -> shown = scene(ctx))
                    .step(pack + ": create a graph while the pack runs", ctx -> addLate(ctx, index))
                    .waitUntil("the reload injects it", ctx ->
                            IrisShaderInjector.lastInjectedGeneration() >= IrisSurfaceRegistry.generation())
                    .frames(SETTLE_FRAMES)
                    .step(pack + ": the late graph shades too", ctx -> checkLate(ctx, pack))
                    .step("screenshot", ctx -> ctx.screenshot(tag(pack) + "_late"));
        }
        s.step("draw a graph for a moment", IrisShaderpackScenario::addPassing)
                .waitUntil("the reload injects it", ctx ->
                        IrisShaderInjector.lastInjectedGeneration() >= IrisSurfaceRegistry.generation())
                .frames(5)
                .step("a freed pipeline leaves nothing in Iris", IrisShaderpackScenario::checkForgotten)
                .step("previews and other renderers' materials stay out of the pack", IrisShaderpackScenario::checkUnrouted)
                .step("turn the shaderpack off", ctx -> Packs.use(null))
                .waitUntil("the pack is gone", ctx -> !IrisCompat.isShaderPackInUse())
                .frames(10)
                .step("after the pack, KilaGraph draws exact colours again", IrisShaderpackScenario::checkVanilla)
                .teardown("turn the shaderpack off, free the materials", ctx -> {
                    Scene scene = built;
                    built = null;
                    shown = null;
                    castersShown = false;
                    try {
                        Packs.use(null);
                    } catch (RuntimeException e) {
                        ctx.log("could not turn the shaderpack off: " + e);
                    }
                    if (scene != null) scene.close();
                    Minecraft.getInstance().getTextureManager().release(CHECKER);
                    Minecraft.getInstance().getTextureManager().release(CUTOUT);
                    Minecraft.getInstance().getTextureManager().release(STALE);
                    Packs.restoreConfig();
                });
    }

    // ---- phases ----------------------------------------------------------------------------------

    private static void build(TestContext ctx) {
        listen();
        var textures = Minecraft.getInstance().getTextureManager();
        textures.registerProvider(CHECKER, texture(0xFFFF0000, 0xFF00FF00, 0xFF0000FF, 0xFFFFFFFF));
        textures.registerProvider(CUTOUT, texture(0x00FF00FF, 0xFFFF00FF, 0x00FF00FF, 0xFFFF00FF));
        textures.registerProvider(STALE, texture(0x00FFFFFF, 0x00FFFFFF, 0x00FFFFFF, 0x00FFFFFF));
        Scene scene = new Scene(Minecraft.getInstance().gameRenderer.mainCamera());
        built = scene; // before the first add: a failed compile below must still free what was built

        scene.magenta = scene.add(ctx, solid(MAGENTA), COL_1, TOP);
        // An editor open on the same graph: its preview shares the pipeline, but isn't drawn in the level.
        scene.preview = RenderTypeFactory.createMaterial(preview(MAGENTA));
        ctx.require("the preview shares the pipelines of the graph it shows", scene.preview != null
                && scene.preview.contentHash().equals(scene.magenta.contentHash()));
        scene.cyan = scene.add(ctx, solid(CYAN), COL_2, TOP);
        Bare tint = exposedTint();
        scene.tintA = scene.add(ctx, tint, COL_3, TOP);
        scene.tintB = scene.add(ctx, tint, COL_4, TOP);
        scene.tintA.setUniform("Tint", new Vector3f(YELLOW));
        scene.tintB.setUniform("Tint", new Vector3f(BLUE));
        scene.checker = scene.add(ctx, checker(), COL_5, TOP);
        scene.displaced = scene.add(ctx, displaced(), COL_1, DISPLACED_UP);
        scene.translucent = scene.add(ctx, translucent(), COL_4, BOTTOM);
        scene.cutout = scene.add(ctx, cutout(), COL_2, BOTTOM);
        // Two graphs whose curves have the same name and different shapes, in one pack program.
        scene.add(ctx, curves(false), COL_1, HIGH);
        scene.add(ctx, curves(true), COL_3, MIDDLE);
        scene.add(ctx, split(PositionNode.class, "out", (float) -COL_2, GeometrySpaces.OPTION, GeometrySpaces.CAMERA_RELATIVE), COL_2, HIGH);
        scene.add(ctx, split(TiledWorldPositionNode.class, "position", 0.5f, "size", 1), COL_3, HIGH);
        scene.add(ctx, gradientDisplaced(), COL_4, HIGH + GRADIENT_DROP);
        // A host's own variable: what the host says in our program, the default in the pack's.
        Bare hosted = bare();
        wire(hosted.graph(), hosted.color(), exposed(hosted, "Tint", RenderTypeGraphTypes.VEC3, new Vector3f(CYAN)));
        scene.add(ctx, new Host(hosted.graph()).compile(), COL_5, HIGH);
        // Formats without some of an entity's attributes: no overlay coordinate must not read as the red one.
        scene.add(ctx, solid(CYAN).settings(s -> withFormat(s, VertexFormatPresets.BLOCK)), COL_0, HIGH);
        scene.add(ctx, solid(GREEN).settings(s -> withFormat(s, VertexFormatPresets.POSITION_COLOR_TEX)), COL_0, TOP);
        // Graphs with outputs of their own, which the pack's program doesn't have.
        scene.add(ctx, solid(BLUE).settings(s -> withTarget(s, ColorFormat.RGBA16F, 0, 0)), COL_0, MIDDLE);
        Bare targets = solid(YELLOW);
        colorTarget(targets, 1, "RGBA8", new Vector4f(1, 0, 1, 1));
        scene.add(ctx, targets, COL_0, BOTTOM);
        // No texture holds a negative colour: a pack may take its power.
        scene.add(ctx, solid(new float[]{1, -0.5f, -0.001f}), COL_6, MIDDLE);
        scene.buildInstanced(ctx);
        // Same pack program after ours: must stay red (the surface id is reset).
        scene.slots.add(new Slot(RenderTypes.entitySolid(WHITE_CONCRETE), COL_5, BOTTOM, 0xFFFF0000));
        // Shown on their own, after what is behind them is recorded.
        scene.multiplyWhite = scene.overlay(ctx, multiply(WHITE_RGB), COL_2, MIDDLE);
        scene.multiplyRed = scene.overlay(ctx, multiply(RED), COL_4, MIDDLE);
        scene.sceneColor = scene.overlay(ctx, sceneColor(), COL_5, MIDDLE);
        // Drawn only into Iris's shadow pass.
        scene.opaqueCaster = scene.material(ctx, solid(WHITE_RGB));
        scene.clearCaster = scene.material(ctx, clear());
        Packs.onShadowPass(IrisShaderpackScenario::drawCasters);
    }

    /** The wall between the two rows reads as grey. */
    private static boolean wallVisible(TestContext ctx) {
        try (NativeImage frame = FrameCapture.grab(Minecraft.getInstance().gameRenderer.mainRenderTarget())) {
            float[] px = scene(ctx).sample(frame, COL_3, 0.1);
            float max = Math.max(px[0], Math.max(px[1], px[2])), min = Math.min(px[0], Math.min(px[1], px[2]));
            return max - min < 0.08f && max > 0.3f;
        }
    }

    private static void enable(TestContext ctx, String pack) {
        String name = installed(ctx, pack);
        ctx.require(pack + " (or the folder it unpacks to) is in run/shaderpacks", name != null);
        scene(ctx).drawsAtPackStart = IrisCompat.injectedDraws();
        Packs.use(name);
    }

    /** The name {@code pack} is installed under: the zip, or a folder of the same name. A test run has its own
     *  game directory, so the pack is copied over from {@code run/shaderpacks} first. */
    @Nullable
    private static String installed(TestContext ctx, String pack) {
        for (String name : new String[]{pack, pack.replace(".zip", "")}) {
            Path target = Packs.directory().resolve(name);
            if (!Files.exists(target)) seedFromDeveloperRun(ctx, name, target);
            if (Files.exists(target)) return name;
        }
        return null;
    }

    private static void seedFromDeveloperRun(TestContext ctx, String name, Path target) {
        Path runs = Minecraft.getInstance().gameDirectory.toPath().toAbsolutePath().normalize().getParent();
        if (runs == null) return;
        Path source = runs.resolveSibling("run").resolve("shaderpacks").resolve(name);
        if (!Files.exists(source)) return;
        try (var files = Files.walk(source)) {
            Files.createDirectories(target.getParent());
            for (Path file : (Iterable<Path>) files::iterator) {
                Files.copy(file, target.resolve(source.relativize(file).toString()));
            }
            ctx.log("copied " + name + " from " + source.getParent());
        } catch (IOException e) {
            ctx.log("could not copy " + source + ": " + e);
        }
    }

    private static void checkVanilla(TestContext ctx) {
        Scene scene = scene(ctx);
        try (NativeImage frame = FrameCapture.grab(Minecraft.getInstance().gameRenderer.mainRenderTarget())) {
            exact(ctx, "magenta constant", scene.sample(frame, COL_1, TOP), MAGENTA);
            exact(ctx, "cyan constant", scene.sample(frame, COL_2, TOP), CYAN);
            exact(ctx, "Tint = yellow", scene.sample(frame, COL_3, TOP), YELLOW);
            exact(ctx, "Tint = blue", scene.sample(frame, COL_4, TOP), BLUE);
            checkerQuadrants(ctx, scene, frame, true);
            positionsAndCurves(ctx, scene, frame, true, "");
            formatsAndInstances(ctx, scene, frame, true, "");
            exact(ctx, "displaced quad at its new place", scene.sample(frame, COL_1, DISPLACED_UP - DROP), GREEN);
            notHue(ctx, "displaced quad gone from its old place", scene.sample(frame, COL_1, DISPLACED_UP), GREEN);
            hue(ctx, "translucent red", scene.sample(frame, COL_4, BOTTOM), RED);
            exact(ctx, "a cutout keeps its opaque half", scene.sample(frame, COL_2 + HALF / 2, BOTTOM), MAGENTA);
            notHue(ctx, "a cutout drops its clear half", scene.sample(frame, COL_2 - HALF / 2, BOTTOM), MAGENTA);
            hue(ctx, "vanilla entitySolid quad", scene.sample(frame, COL_5, BOTTOM), RED);
        }
    }

    private static void checkPack(TestContext ctx, String pack) {
        Scene scene = scene(ctx);
        ctx.check("Iris compiled " + pack + " without an error", Packs.error() == null, "no error", Packs.error());
        ctx.check("every graph has an injected surface", scene.materials.stream().allMatch(m -> m.irisSurfaceId() != 0));
        ctx.check("different graphs get different surfaces",
                scene.magenta.irisSurfaceId() != scene.cyan.irisSurfaceId());
        ctx.check("one graph's materials share a surface", scene.tintA.irisSurfaceId() == scene.tintB.irisSurfaceId());
        long draws = IrisCompat.injectedDraws() - scene.drawsAtPackStart;
        ctx.check("our draws ran inside the pack's own program", draws > 0, "> 0", draws);
        var injected = IrisShaderInjector.injectedPrograms();
        ctx.check("only the programs our geometry draws with are injected",
                injected.contains("entities_solid") && !injected.contains("terrain_solid"),
                "entities_solid, not terrain_solid", injected);
        try (NativeImage frame = FrameCapture.grab(Minecraft.getInstance().gameRenderer.mainRenderTarget())) {
            hue(ctx, pack + ": magenta constant", scene.sample(frame, COL_1, TOP), MAGENTA);
            hue(ctx, pack + ": cyan constant (a second surface in the same program)", scene.sample(frame, COL_2, TOP), CYAN);
            hue(ctx, pack + ": Tint = yellow", scene.sample(frame, COL_3, TOP), YELLOW);
            hue(ctx, pack + ": Tint = blue (same graph, own KG_Material)", scene.sample(frame, COL_4, TOP), BLUE);
            checkerQuadrants(ctx, scene, frame, false);
            positionsAndCurves(ctx, scene, frame, false, pack + ": ");
            formatsAndInstances(ctx, scene, frame, false, pack + ": ");
            hue(ctx, pack + ": displaced quad at its new place", scene.sample(frame, COL_1, DISPLACED_UP - DROP), GREEN);
            notHue(ctx, pack + ": displaced quad gone from its old place", scene.sample(frame, COL_1, DISPLACED_UP), GREEN);
            hue(ctx, pack + ": translucent red", scene.sample(frame, COL_4, BOTTOM), RED);
            hue(ctx, pack + ": a cutout keeps its opaque half", scene.sample(frame, COL_2 + HALF / 2, BOTTOM), MAGENTA);
            notHue(ctx, pack + ": a cutout drops its clear half", scene.sample(frame, COL_2 - HALF / 2, BOTTOM), MAGENTA);
            hue(ctx, pack + ": vanilla entitySolid after ours keeps its own colour", scene.sample(frame, COL_5, BOTTOM), RED);
        }
    }

    private static void addPassing(TestContext ctx) {
        CompiledShaderGraph compiled = solid(new float[]{0.3f, 0.6f, 0.9f}).graph().createCompiler().compile();
        scene(ctx).passing = scene(ctx).add(ctx, compiled, COL_6, BOTTOM);
        scene(ctx).passingPipeline = RenderTypeFactory.getOrBuildPipelines(compiled).main();
    }

    /** Iris keeps an assignment for as long as the game runs, and what it compiled for one until the pack reloads,
     *  unless they are taken back with the pipeline. */
    private static void checkForgotten(TestContext ctx) {
        Scene scene = scene(ctx);
        RenderPipeline pipeline = scene.passingPipeline;
        ctx.check("a material's pipeline is assigned to Iris's programs", Packs.assigned(pipeline));
        ctx.check("the pack compiled its programs for it", Packs.compiled(pipeline) > 0, "> 0", Packs.compiled(pipeline));
        RenderType type = scene.passing.renderType();
        scene.slots.removeIf(slot -> slot.type() == type);
        scene.passing.close();
        ctx.check("closing it takes the assignment back", !Packs.assigned(pipeline));
        ctx.check("and frees what the pack compiled", Packs.compiled(pipeline) == 0, 0, Packs.compiled(pipeline));
    }

    private static void checkUnrouted(TestContext ctx) {
        float[] colour = {0.9f, 0.6f, 0.3f};
        Bare node = bare();
        checkUnrouted(ctx, "a graph's preview", preview(colour), RenderTypeFactory::createMaterial);
        checkUnrouted(ctx, "a node's preview", node.graph().createCompiler().compilePreview(
                vec3(node, colour[0], colour[1], colour[2]).getOutputsById().get("out")), RenderTypeFactory::createMaterial);
        checkUnrouted(ctx, "a material for another renderer", solid(colour).graph().createCompiler().compile(),
                RenderTypeFactory::createUncompiledMaterial);
    }

    private static void checkUnrouted(TestContext ctx, String what, CompiledShaderGraph compiled,
                                      Function<CompiledShaderGraph, RenderTypeGraphMaterial> create) {
        int before = IrisSurfaceRegistry.generation();
        try (RenderTypeGraphMaterial material = create.apply(compiled)) {
            ctx.require(what + " compiles", material != null);
            ctx.check(what + " isn't assigned to Iris's programs",
                    !Packs.assigned(RenderTypeFactory.getOrBuildPipelines(compiled).main()));
            ctx.check(what + " doesn't make the pack reload", IrisSurfaceRegistry.generation() == before,
                    before, IrisSurfaceRegistry.generation());
        }
    }

    /** A graph new to the registry, created while the pack runs. */
    private static void addLate(TestContext ctx, int index) {
        Scene scene = scene(ctx);
        int before = IrisSurfaceRegistry.generation();
        if (scene.late != null) {
            RenderType previous = scene.late.renderType();
            scene.slots.removeIf(slot -> slot.type() == previous);
        }
        scene.late = scene.add(ctx, solid(new float[]{1, 1, 0.01f * (index + 1)}), COL_3, BOTTOM);
        ctx.check("a new graph bumps the surface generation", IrisSurfaceRegistry.generation() > before,
                "> " + before, IrisSurfaceRegistry.generation());
    }

    private static void checkLate(TestContext ctx, String pack) {
        Scene scene = scene(ctx);
        ctx.check("the late graph has an injected surface", scene.late.irisSurfaceId() != 0);
        try (NativeImage frame = FrameCapture.grab(Minecraft.getInstance().gameRenderer.mainRenderTarget())) {
            hue(ctx, pack + ": graph created mid-session", scene.sample(frame, COL_3, BOTTOM), YELLOW);
            hue(ctx, pack + ": earlier graphs survive the reload", scene.sample(frame, COL_1, TOP), MAGENTA);
        }
    }

    private static void recordBehind(TestContext ctx) {
        Scene scene = scene(ctx);
        try (NativeImage frame = FrameCapture.grab(Minecraft.getInstance().gameRenderer.mainRenderTarget())) {
            scene.behindWhite = scene.sample(frame, COL_2, MIDDLE);
            scene.behindRed = scene.sample(frame, COL_4, MIDDLE);
            scene.behindScene = scene.sample(frame, COL_5, MIDDLE);
        }
    }

    private static void checkBlendsVanilla(TestContext ctx) {
        Scene scene = scene(ctx);
        try (NativeImage frame = FrameCapture.grab(Minecraft.getInstance().gameRenderer.mainRenderTarget())) {
            exact(ctx, "a white multiply leaves the cyan behind it as it is", scene.sample(frame, COL_2, MIDDLE),
                    scene.behindWhite);
            exact(ctx, "a red multiply keeps the red of the cyan behind it", scene.sample(frame, COL_4, MIDDLE),
                    new float[]{scene.behindRed[0], 0, 0});
            exact(ctx, "Scene Color shows what is behind, through its green filter", scene.sample(frame, COL_5, MIDDLE),
                    new float[]{0, scene.behindScene[1], 0});
        }
    }

    /**
     * A multiply draws in the solid phase, through the pack's own program: what is behind keeps its hue and is never
     * brightened by white, and red darkens cyan to near black — where an alpha blend would show the colour itself. A
     * forward-lit pack (BSL) lights our surface before it blends, so even white multiplies by the pack's light colour.
     */
    private static void checkBlendsPack(TestContext ctx, String pack) {
        Scene scene = scene(ctx);
        try (NativeImage frame = FrameCapture.grab(Minecraft.getInstance().gameRenderer.mainRenderTarget())) {
            float[] white = scene.sample(frame, COL_2, MIDDLE);
            hue(ctx, pack + ": a white multiply keeps the cyan behind it", white, CYAN);
            ctx.check(pack + ": a white multiply doesn't brighten what is behind it",
                    max(white) <= max(scene.behindWhite) + 0.08f,
                    String.format(Locale.ROOT, "max <= %.3f", max(scene.behindWhite) + 0.08f), rgb(white));
            float[] red = scene.sample(frame, COL_4, MIDDLE);
            float behind = max(scene.behindRed);
            ctx.check(pack + ": a red multiply darkens the cyan behind it", max(red) <= 0.5f * behind,
                    String.format(Locale.ROOT, "max <= %.3f", 0.5f * behind), rgb(red));
            hue(ctx, pack + ": Scene Color shows what is behind, through its green filter",
                    scene.sample(frame, COL_5, MIDDLE), GREEN);
        }
        long captures = SceneCaptureManager.INSTANCE.irisColorCaptures() - scene.capturesAtShow;
        ctx.check(pack + ": the scene is captured from the pack's colour target", captures > 0, "> 0", captures);
    }

    private static boolean looks(TestContext ctx, float yaw, float pitch) {
        var player = ctx.mc().player;
        return player != null && Math.abs(Mth.wrapDegrees(player.getYRot() - yaw)) < 0.1f
                && Math.abs(player.getXRot() - pitch) < 0.1f;
    }

    private static void recordGround(TestContext ctx) {
        Scene scene = scene(ctx);
        try (NativeImage frame = FrameCapture.grab(Minecraft.getInstance().gameRenderer.mainRenderTarget())) {
            scene.groundOpaque = luminance(sample(frame, UNDER_OPAQUE));
            scene.groundClear = luminance(sample(frame, UNDER_CLEAR));
        }
    }

    /** The opaque caster shadows the ground under it; the clear one — alpha 0 in the pack's alpha-tested shadow
     *  program, which only the injected surface gives it — doesn't. */
    private static void checkShadows(TestContext ctx, String pack) {
        Scene scene = scene(ctx);
        try (NativeImage frame = FrameCapture.grab(Minecraft.getInstance().gameRenderer.mainRenderTarget())) {
            float opaque = luminance(sample(frame, UNDER_OPAQUE)), clear = luminance(sample(frame, UNDER_CLEAR));
            ctx.check(pack + ": the ground under an opaque surface is in its shadow", opaque < 0.8f * scene.groundOpaque,
                    String.format(Locale.ROOT, "< %.3f", 0.8f * scene.groundOpaque),
                    String.format(Locale.ROOT, "%.3f", opaque));
            ctx.check(pack + ": a surface with no alpha casts no shadow", clear > 0.92f * scene.groundClear,
                    String.format(Locale.ROOT, "> %.3f", 0.92f * scene.groundClear),
                    String.format(Locale.ROOT, "%.3f", clear));
        }
    }

    /** Draws the casters in Iris's shadow pass, where a pass on the main target draws into the shadow map: only their
     *  shadows show. */
    private static void drawCasters(double cameraX, double cameraY, double cameraZ) {
        Scene scene = built;
        if (!castersShown || scene == null) return;
        var main = Minecraft.getInstance().gameRenderer.mainRenderTarget();
        Vec3 camera = new Vec3(cameraX, cameraY, cameraZ);
        try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(
                () -> "KilaGraph uitest shadow casters", RenderPassLayouts.COLOR_DEPTH, main.getColorTextureView(), Optional.empty(),
                main.getDepthTextureView(), OptionalDouble.empty())) {
            RenderSystem.bindDefaultUniforms(pass);
            RenderUtils.drawImmediate(pass, scene.opaqueCaster.renderType(), vc -> roof(vc, UNDER_OPAQUE.subtract(camera)));
            RenderUtils.drawImmediate(pass, scene.clearCaster.renderType(), vc -> roof(vc, UNDER_CLEAR.subtract(camera)));
        }
    }

    /** A horizontal quad {@link #CASTER_HEIGHT} above the camera-relative ground point {@code under}. */
    private static void roof(VertexConsumer vc, Vec3 under) {
        double y = under.y + CASTER_HEIGHT;
        roofCorner(vc, under.x - CASTER_HALF_X, y, under.z - CASTER_HALF_Z, 0, 0);
        roofCorner(vc, under.x + CASTER_HALF_X, y, under.z - CASTER_HALF_Z, 1, 0);
        roofCorner(vc, under.x + CASTER_HALF_X, y, under.z + CASTER_HALF_Z, 1, 1);
        roofCorner(vc, under.x - CASTER_HALF_X, y, under.z + CASTER_HALF_Z, 0, 1);
    }

    private static void roofCorner(VertexConsumer vc, double x, double y, double z, float u, float v) {
        vc.addVertex((float) x, (float) y, (float) z)
                .setColor(-1)
                .setUv(u, v)
                .setOverlay(OverlayTexture.NO_OVERLAY)
                .setLight(FULL_BRIGHT)
                .setNormal(0, 1, 0);
    }

    /** The wall blocks around where the plane point (right, up) is seen, from where the player stands looking south. */
    private static BlockPos[] wallPatch(double right, double up) {
        double scale = (WALL_FROM.getZ() - FEET_Z) / DEPTH;
        // Facing south, the camera's right is west (-x).
        int x = Mth.floor(FEET_X - right * scale), y = Mth.floor(FEET_Y + EYE_HEIGHT + up * scale);
        return new BlockPos[]{new BlockPos(x - 1, y - 1, WALL_FROM.getZ()), new BlockPos(x + 1, y + 1, WALL_FROM.getZ())};
    }

    private static void checkerQuadrants(TestContext ctx, Scene scene, NativeImage frame, boolean exact) {
        // v = 0 is the image's top row and the quad's bottom edge, so the image shows upside down.
        double q = HALF / 2;
        float[][] want = {RED, GREEN, BLUE, WHITE_RGB};
        double[][] at = {{COL_5 - q, TOP - q}, {COL_5 + q, TOP - q}, {COL_5 - q, TOP + q}, {COL_5 + q, TOP + q}};
        String[] names = {"bottom-left", "bottom-right", "top-left", "top-right"};
        for (int i = 0; i < 4; i++) {
            float[] px = scene.sample(frame, at[i][0], at[i][1]);
            String what = "texture " + names[i] + " quadrant";
            if (exact) exact(ctx, what, px, want[i]);
            else hue(ctx, what, px, want[i]);
        }
    }

    private static void formatsAndInstances(TestContext ctx, Scene scene, NativeImage frame, boolean exact, String pack) {
        halves(ctx, pack + "a graph of the block format", scene, frame, COL_0, HIGH, CYAN, CYAN, exact);
        halves(ctx, pack + "a graph of position, uv and colour", scene, frame, COL_0, TOP, GREEN, GREEN, exact);
        halves(ctx, pack + "a graph drawing into RGBA16F", scene, frame, COL_0, MIDDLE, BLUE, BLUE, exact);
        halves(ctx, pack + "a graph with a colour target", scene, frame, COL_0, BOTTOM, YELLOW, YELLOW, exact);
        halves(ctx, pack + "a colour below zero", scene, frame, COL_6, MIDDLE, RED, RED, exact);
        // Drawn after the level, so past the pack: exact colours either way.
        halves(ctx, pack + "the first instance", scene, frame, COL_6, HIGH, RED, RED, true);
        halves(ctx, pack + "the second instance", scene, frame, COL_6, TOP, GREEN, GREEN, true);
    }

    private static void positionsAndCurves(TestContext ctx, Scene scene, NativeImage frame, boolean exact, String pack) {
        halves(ctx, pack + "curves", scene, frame, COL_1, HIGH, GREEN, RED, exact);
        halves(ctx, pack + "curves of another graph", scene, frame, COL_3, MIDDLE, RED, GREEN, exact);
        // Facing south, x falls from left to right.
        halves(ctx, pack + "camera-relative position", scene, frame, COL_2, HIGH, RED, GREEN, exact);
        halves(ctx, pack + "tiled world position", scene, frame, COL_3, HIGH, RED, GREEN, exact);
        halves(ctx, pack + "quad moved by a gradient in the vertex stage", scene, frame, COL_4, HIGH, BLUE, BLUE, exact);
        float[] tint = exact ? YELLOW : CYAN;
        halves(ctx, pack + "a host's variable", scene, frame, COL_5, HIGH, tint, tint, exact);
    }

    /** The left and right half of the quad at (right, up). */
    private static void halves(TestContext ctx, String what, Scene scene, NativeImage frame, double right, double up,
                               float[] wantLeft, float[] wantRight, boolean exact) {
        float[] l = scene.sample(frame, right - HALF / 2, up), r = scene.sample(frame, right + HALF / 2, up);
        if (exact) {
            exact(ctx, what + " (left)", l, wantLeft);
            exact(ctx, what + " (right)", r, wantRight);
        } else {
            hue(ctx, what + " (left)", l, wantLeft);
            hue(ctx, what + " (right)", r, wantRight);
        }
    }

    // ---- graphs ----------------------------------------------------------------------------------

    private static Bare solid(float[] rgb) {
        Bare b = bare();
        wire(b.graph(), b.color(), vec3(b, rgb[0], rgb[1], rgb[2]).getOutputsById().get("out"));
        return b;
    }

    private static CompiledShaderGraph preview(float[] rgb) {
        return solid(rgb).graph().createCompiler().editorPreview().compile();
    }

    private static Bare checker() {
        Bare b = bare();
        NodeModel source = addNode(b.graph(), TextureNode.class);
        setOption(source, "texture", RenderTypeGraphTypes.Sampler2DValue.defaultValue().withLocation(CHECKER.toString()));
        NodeModel sample = addNode(b.graph(), SamplerTexture2DNode.class);
        wire(b.graph(), sample.getInputsById().get("sampler"), source.getOutputsById().get("sampler"));
        wire(b.graph(), b.color(), sample.getOutputsById().get("color"));
        return b;
    }

    /** Green, moved down by {@link #DROP} in the vertex stage. */
    private static Bare displaced() {
        Bare b = solid(GREEN);
        NodeModel position = addNode(b.graph(), PositionNode.class);
        setOption(position, GeometrySpaces.OPTION, GeometrySpaces.OBJECT);
        NodeModel shift = addNode(b.graph(), AddNode.class);
        wire(b.graph(), shift.getInputsById().get("a"), position.getOutputsById().get("out"));
        wire(b.graph(), shift.getInputsById().get("b"), vec3(b, 0, -DROP, 0).getOutputsById().get("out"));
        wire(b.graph(), b.positionIn(), shift.getOutputsById().get("out"));
        return b;
    }

    /** Magenta where its texture is opaque, discarded where it is clear: the left column. */
    private static Bare cutout() {
        Bare b = bare();
        NodeModel source = addNode(b.graph(), TextureNode.class);
        setOption(source, "texture", RenderTypeGraphTypes.Sampler2DValue.defaultValue().withLocation(CUTOUT.toString()));
        NodeModel sample = addNode(b.graph(), SamplerTexture2DNode.class);
        wire(b.graph(), sample.getInputsById().get("sampler"), source.getOutputsById().get("sampler"));
        wire(b.graph(), b.color(), sample.getOutputsById().get("color"));
        NodeModel alpha = addNode(b.graph(), SplitNode.class);
        wire(b.graph(), alpha.getInputsById().get("in"), sample.getOutputsById().get("color"));
        wire(b.graph(), b.alphaIn(), alpha.getOutputsById().get("a"));
        NodeModel discard = addBlock(b.graph(), b.graph().getFragmentStageModel(), FragmentAlphaDiscardBlock.class);
        setInputConstant(discard, "cutoff", 0.5f);
        return b;
    }

    /** {@code rgb}, multiplying what is behind — a blend order-independent transparency can't express. */
    private static Bare multiply(float[] rgb) {
        return solid(rgb).settings(s -> settings(s, BlendMode.MULTIPLY, s.depthTest(), false, false));
    }

    /** The captured scene at the fragment's own screen position, through a green filter. */
    private static Bare sceneColor() {
        Bare b = bare().settings(s -> settings(s, BlendMode.TRANSLUCENT, s.depthTest(), false, false));
        NodeModel scene = addNode(b.graph(), SceneColorNode.class);
        NodeModel filter = addNode(b.graph(), MultiplyNode.class);
        wire(b.graph(), filter.getInputsById().get("a"), scene.getOutputsById().get("out"));
        wire(b.graph(), filter.getInputsById().get("b"), vec3(b, 0, 1, 0).getOutputsById().get("out"));
        wire(b.graph(), b.color(), filter.getOutputsById().get("out"));
        return b;
    }

    /** White with no alpha: an alpha-tested shadow program drops it. */
    private static Bare clear() {
        Bare b = solid(WHITE_RGB).settings(s -> settings(s, BlendMode.TRANSLUCENT, s.depthTest(), false, false));
        wire(b.graph(), b.alphaIn(), vec3(b, 0, 0, 0).getOutputsById().get("out"));
        return b;
    }

    /** Red where a material curve is 1, green where a baked one is 0. Both step at half the uv; {@code falling}
     *  ones from 1 to 0, so the quad is green then red, or red then green. */
    private static Bare curves(boolean falling) {
        Bare b = bare();
        NodeModel combine = addNode(b.graph(), CombineNode.class);
        PortModel[] values = new PortModel[2];
        for (int i = 0; i < 2; i++) {
            PortModel curve = i == 0 ? exposed(b, "Ramp", RenderTypeGraphTypes.CURVE, stepCurve(falling))
                    : local(b, "Baked", RenderTypeGraphTypes.CURVE, stepCurve(falling));
            NodeModel sample = addNode(b.graph(), SampleCurveNode.class);
            wire(b.graph(), sample.getInputsById().get("curve"), curve);
            values[i] = sample.getOutputsById().get("value");
        }
        wire(b.graph(), combine.getInputsById().get("r"), values[0]);
        wire(b.graph(), combine.getInputsById().get("g"), oneMinus(b, values[1]));
        wire(b.graph(), b.color(), combine.getOutputsById().get("rgb"));
        return b;
    }

    static RenderTypeGraphTypes.CurveValue stepCurve(boolean falling) {
        float before = falling ? 1 : 0, after = 1 - before;
        return new RenderTypeGraphTypes.CurveValue(new ArrayList<>(List.of(
                line(0, before, 0.5f, before), line(0.5f, before, 0.5f, after), line(0.5f, after, 1, after))), 0, 1);
    }

    private static ExplicitCubicBezierCurve2 line(float x0, float y0, float x1, float y1) {
        return new ExplicitCubicBezierCurve2(new Vector2f(x0, y0), new Vector2f(x0 + (x1 - x0) / 3, y0 + (y1 - y0) / 3),
                new Vector2f(x1 - (x1 - x0) / 3, y1 - (y1 - y0) / 3), new Vector2f(x1, y1));
    }

    /** Red where {@code node}'s {@code out} has x above {@code edge}, green below. */
    private static Bare split(Class<? extends Node> nodeClass, String out, float edge, String option, Object value) {
        Bare b = bare();
        NodeModel node = addNode(b.graph(), nodeClass);
        setOption(node, option, value);
        NodeModel split = addNode(b.graph(), SplitNode.class);
        wire(b.graph(), split.getInputsById().get("in"), node.getOutputsById().get(out));
        NodeModel step = addNode(b.graph(), StepNode.class);
        setInputConstant(step, "a", edge);
        wire(b.graph(), step.getInputsById().get("b"), split.getOutputsById().get("r"));
        NodeModel combine = addNode(b.graph(), CombineNode.class);
        wire(b.graph(), combine.getInputsById().get("r"), step.getOutputsById().get("out"));
        wire(b.graph(), combine.getInputsById().get("g"), oneMinus(b, step.getOutputsById().get("out")));
        wire(b.graph(), b.color(), combine.getOutputsById().get("rgb"));
        return b;
    }

    /** Blue, moved down by a white gradient times {@link #GRADIENT_DROP}, sampled in the vertex stage. */
    private static Bare gradientDisplaced() {
        Bare b = solid(BLUE);
        NodeModel sample = addNode(b.graph(), SampleGradientNode.class);
        wire(b.graph(), sample.getInputsById().get("gradient"), exposed(b, "Fall", RenderTypeGraphTypes.GRADIENT,
                new RenderTypeGraphTypes.GradientValue(new GradientColor(-1, -1), RenderTypeGraphTypes.GradientValue.defaultValue().mode())));
        NodeModel down = addNode(b.graph(), MultiplyNode.class);
        wire(b.graph(), down.getInputsById().get("a"), sample.getOutputsById().get("color"));
        wire(b.graph(), down.getInputsById().get("b"), vec3(b, 0, -GRADIENT_DROP, 0).getOutputsById().get("out"));
        NodeModel position = addNode(b.graph(), PositionNode.class);
        setOption(position, GeometrySpaces.OPTION, GeometrySpaces.OBJECT);
        NodeModel shift = addNode(b.graph(), AddNode.class);
        wire(b.graph(), shift.getInputsById().get("a"), position.getOutputsById().get("out"));
        wire(b.graph(), shift.getInputsById().get("b"), down.getOutputsById().get("out"));
        wire(b.graph(), b.positionIn(), shift.getOutputsById().get("out"));
        return b;
    }

    private static PortModel oneMinus(Bare b, PortModel value) {
        NodeModel node = addNode(b.graph(), OneMinusNode.class);
        wire(b.graph(), node.getInputsById().get("a"), value);
        return node.getOutputsById().get("out");
    }

    /** Supplies every exposed variable as yellow. */
    private static final class Host extends ShaderGraphCompiler {
        Host(RenderTypeGraph graph) {
            super(graph);
        }

        @Override
        protected ShaderExpr exposedVariable(IVariable variable, GlslType type) {
            return new ShaderExpr("vec3(1.0, 1.0, 0.0)", GlslType.VEC3);
        }
    }

    private static Bare translucent() {
        Bare b = solid(RED).settings(s -> settings(s, BlendMode.TRANSLUCENT, s.depthTest(), false, false));
        wire(b.graph(), b.alphaIn(), vec3(b, 0.5f, 0, 0).getOutputsById().get("out"));
        return b;
    }

    // ---- the scene -------------------------------------------------------------------------------

    /** One quad: its render type, position on the quad plane and vertex colour. */
    private record Slot(RenderType type, double right, double up, int argb) {}

    private static final class Scene {
        final List<RenderTypeGraphMaterial> materials = new ArrayList<>();
        final List<Slot> slots = new CopyOnWriteArrayList<>();
        /** The quad plane in world space. */
        final Vec3 center, right, up, toCamera;
        RenderTypeGraphMaterial magenta, cyan, tintA, tintB, checker, displaced, translucent, cutout, late,
                preview, passing;
        RenderPipeline passingPipeline;
        RenderTypeGraphMaterial multiplyWhite, multiplyRed, sceneColor, opaqueCaster, clearCaster;
        RenderTypeGraphMaterial instanced;
        KGMesh instancedMesh;
        KGInstanceBuffer instances;
        /** The blends and Scene Color, drawn while {@link #overlaysShown}. */
        final List<Slot> overlays = new CopyOnWriteArrayList<>();
        volatile boolean overlaysShown;
        float[] behindWhite, behindRed, behindScene;
        long drawsAtPackStart, capturesAtShow;
        float groundOpaque, groundClear;
        /** A vanilla entity draw whose albedo/overlay/lightmap bindings are {@link #STALE}. */
        final RenderType stale = RenderType.create("kilagraph:uitest/stale_units",
                RenderSetup.nonOitBuilder(RenderPipelines.entity(
                                new RenderPipelines.EntityParameters(EntityRenderPipelineVariant.SOLID, null)))
                        .withTexture("Sampler0", STALE)
                        .withTexture("Sampler1", STALE)
                        .withTexture("Sampler2", STALE)
                        .createRenderSetup());

        Scene(Camera camera) {
            Vector3f forward = new Vector3f(camera.forwardVector());
            Vector3f left = new Vector3f(camera.leftVector());
            Vector3f upVector = new Vector3f(camera.upVector());
            this.center = camera.position().add(forward.x * DEPTH, forward.y * DEPTH, forward.z * DEPTH);
            this.right = new Vec3(-left.x, -left.y, -left.z);
            this.up = new Vec3(upVector.x, upVector.y, upVector.z);
            this.toCamera = new Vec3(-forward.x, -forward.y, -forward.z);
        }

        RenderTypeGraphMaterial add(TestContext ctx, Bare graph, double right, double up) {
            return add(ctx, graph.graph().createCompiler().compile(), right, up);
        }

        RenderTypeGraphMaterial add(TestContext ctx, CompiledShaderGraph compiled, double right, double up) {
            RenderTypeGraphMaterial material = material(ctx, compiled);
            slots.add(new Slot(material.renderType(), right, up, -1));
            return material;
        }

        /** Drawn while {@link #overlaysShown}. */
        RenderTypeGraphMaterial overlay(TestContext ctx, Bare graph, double right, double up) {
            RenderTypeGraphMaterial material = material(ctx, graph);
            overlays.add(new Slot(material.renderType(), right, up, -1));
            return material;
        }

        /** Freed with the scene, drawn by the caller. */
        RenderTypeGraphMaterial material(TestContext ctx, Bare graph) {
            return material(ctx, graph.graph().createCompiler().compile());
        }

        RenderTypeGraphMaterial material(TestContext ctx, CompiledShaderGraph compiled) {
            RenderTypeGraphMaterial material = RenderTypeFactory.createMaterial(compiled);
            ctx.require("the graph compiles", material != null);
            materials.add(material);
            return material;
        }

        /** Two instances of one quad, placed and coloured by their data. */
        void buildInstanced(TestContext ctx) {
            Bare b = bare();
            NodeModel position = addNode(b.graph(), PositionNode.class);
            setOption(position, GeometrySpaces.OPTION, GeometrySpaces.OBJECT);
            NodeModel shift = addNode(b.graph(), AddNode.class);
            wire(b.graph(), shift.getInputsById().get("a"), position.getOutputsById().get("out"));
            wire(b.graph(), shift.getInputsById().get("b"), instanceData(b, "Offset", "VEC3").getOutputsById().get("out"));
            wire(b.graph(), b.positionIn(), shift.getOutputsById().get("out"));
            wire(b.graph(), b.color(), instanceData(b, "Tint", "VEC3").getOutputsById().get("out"));
            instanced = RenderTypeFactory.createMaterial(b.graph());
            ctx.require("the instanced graph compiles", instanced != null);
            instancedMesh = KGMesh.build(instanced, vc -> emit(new PoseStack().last(), vc, Vec3.ZERO, -1));
            instances = instanced.createInstanceBuffer(2);
        }

        void drawInstanced(Vec3 camera) {
            for (int i = 0; i < 2; i++) {
                Vec3 at = at(COL_6, i == 0 ? HIGH : TOP).subtract(camera);
                instances.set(i, "Offset", (float) at.x, (float) at.y, (float) at.z);
                instances.set(i, "Tint", i == 0 ? RED : GREEN);
            }
            instanced.drawInstanced(instancedMesh, instances, 2, new Matrix4f());
        }

        void close() {
            materials.forEach(RenderTypeGraphMaterial::close);
            if (preview != null) preview.close();
            if (instances != null) instances.close();
            if (instancedMesh != null) instancedMesh.close();
            if (instanced != null) instanced.close();
        }

        List<Slot> visibleSlots() {
            if (!overlaysShown) return slots;
            List<Slot> all = new ArrayList<>(slots);
            all.addAll(overlays);
            return all;
        }

        Vec3 at(double r, double u) {
            return center.add(right.scale(r)).add(up.scale(u));
        }

        void emit(PoseStack.Pose pose, VertexConsumer vc, Vec3 c, int argb) {
            corner(pose, vc, c, -1, -1, 0, 0, argb);
            corner(pose, vc, c, 1, -1, 1, 0, argb);
            corner(pose, vc, c, 1, 1, 1, 1, argb);
            corner(pose, vc, c, -1, 1, 0, 1, argb);
        }

        private void corner(PoseStack.Pose pose, VertexConsumer vc, Vec3 c, int sx, int sy, float u, float v, int argb) {
            Vec3 p = c.add(right.scale(sx * HALF)).add(up.scale(sy * HALF));
            vc.addVertex(pose, (float) p.x, (float) p.y, (float) p.z)
                    .setColor(argb)
                    .setUv(u, v)
                    .setOverlay(OverlayTexture.NO_OVERLAY)
                    .setLight(FULL_BRIGHT)
                    .setNormal(pose, (float) toCamera.x, (float) toCamera.y, (float) toCamera.z);
        }

        /** Mean colour of a 9×9 patch around the plane point (r, u). */
        float[] sample(NativeImage frame, double r, double u) {
            return IrisShaderpackScenario.sample(frame, at(r, u));
        }
    }

    /** Mean colour of a 9×9 patch around where the world point {@code at} is seen now. */
    private static float[] sample(NativeImage frame, Vec3 at) {
        Camera camera = Minecraft.getInstance().gameRenderer.mainCamera();
        Vec3 rel = at.subtract(camera.position());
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

    private static float luminance(float[] c) {
        return 0.2126f * c[0] + 0.7152f * c[1] + 0.0722f * c[2];
    }

    private static float max(float[] c) {
        return Math.max(c[0], Math.max(c[1], c[2]));
    }

    private static Scene scene(TestContext ctx) {
        Scene scene = built;
        ctx.require("the scene is built", scene != null);
        return scene;
    }

    private static void listen() {
        if (listening) return;
        listening = true;
        NeoForge.EVENT_BUS.addListener(SubmitCustomGeometryEvent.class, IrisShaderpackScenario::submit);
        NeoForge.EVENT_BUS.addListener(RenderLevelStageEvent.AfterLevel.class, IrisShaderpackScenario::afterLevel);
    }

    private static void afterLevel(RenderLevelStageEvent.AfterLevel event) {
        Scene scene = shown;
        if (scene == null) return;
        var modelView = RenderSystem.getModelViewStack();
        modelView.pushMatrix();
        modelView.mul(event.getModelViewMatrix());
        scene.drawInstanced(event.getLevelRenderState().cameraRenderState.pos);
        modelView.popMatrix();
    }

    private static void submit(SubmitCustomGeometryEvent event) {
        Scene scene = shown;
        if (scene == null) return;
        Vec3 camera = event.getLevelRenderState().cameraRenderState.pos;
        // Hidden behind the wall.
        Vec3 hidden = scene.at(COL_3, 0).add(scene.toCamera.scale(-8)).subtract(camera);
        var collector = event.getSubmitNodeCollector();
        // One submit order per draw (within an order the draw order is hash-dependent), so a STALE draw
        // deterministically precedes every quad.
        int order = 1;
        for (Slot slot : scene.visibleSlots()) {
            collector.order(order++).submitCustomGeometry(event.getPoseStack(), scene.stale,
                    (pose, vc) -> scene.emit(pose, vc, hidden, -1));
            Vec3 center = scene.at(slot.right(), slot.up()).subtract(camera);
            collector.order(order++).submitCustomGeometry(event.getPoseStack(), slot.type(),
                    (pose, vc) -> scene.emit(pose, vc, center, slot.argb()));
        }
    }

    // ---- colour checks ---------------------------------------------------------------------------

    private static final float EXACT_TOL = 4f / 255f;

    /** Our own program, no pack: the graph's value, within a few 8-bit steps. */
    private static void exact(TestContext ctx, String what, float[] px, float[] want) {
        boolean ok = Math.abs(px[0] - want[0]) <= EXACT_TOL && Math.abs(px[1] - want[1]) <= EXACT_TOL
                && Math.abs(px[2] - want[2]) <= EXACT_TOL;
        ctx.check(what, ok, rgb(want), rgb(px));
    }

    /** Under a pack: the graph's high channels clearly dominate its zero ones and are roughly balanced. */
    private static void hue(TestContext ctx, String what, float[] px, float[] want) {
        float minHigh = Float.MAX_VALUE, maxHigh = 0, maxLow = 0;
        for (int i = 0; i < 3; i++) {
            if (want[i] >= 0.5f) {
                minHigh = Math.min(minHigh, px[i]);
                maxHigh = Math.max(maxHigh, px[i]);
            } else {
                maxLow = Math.max(maxLow, px[i]);
            }
        }
        boolean ok = maxHigh >= 0.1f && minHigh >= 0.45f * maxHigh && minHigh - maxLow >= 0.08f
                && minHigh >= 1.5f * maxLow;
        ctx.check(what, ok, "hue " + rgb(want), rgb(px));
    }

    /** Not dominated by {@code want}'s channels (the quad is not there). */
    private static void notHue(TestContext ctx, String what, float[] px, float[] want) {
        float minHigh = Float.MAX_VALUE, maxLow = 0;
        for (int i = 0; i < 3; i++) {
            if (want[i] >= 0.5f) minHigh = Math.min(minHigh, px[i]);
            else maxLow = Math.max(maxLow, px[i]);
        }
        ctx.check(what, minHigh - maxLow < 0.08f, "not hue " + rgb(want), rgb(px));
    }

    private static String rgb(float[] c) {
        return String.format(Locale.ROOT, "(%.3f, %.3f, %.3f)", c[0], c[1], c[2]);
    }

    private static String tag(String pack) {
        return pack.substring(0, pack.indexOf('_')).toLowerCase(Locale.ROOT);
    }

    // ---- Iris ------------------------------------------------------------------------------------

    /** Every Iris reference, isolated so the scenario class loads without Iris. */
    private static final class Packs {
        /** The pack selection from before the run. */
        @Nullable private static String userPack;
        private static boolean userEnabled;
        private static boolean remembered;

        static void remember() {
            var config = net.irisshaders.iris.Iris.getIrisConfig();
            userPack = config.getShaderPackName().orElse(null);
            userEnabled = config.areShadersEnabled();
            remembered = true;
        }

        /** Write the original selection back to the config (no reload, so the run stays pack-free). */
        static void restoreConfig() {
            if (!remembered) return;
            var config = net.irisshaders.iris.Iris.getIrisConfig();
            config.setShaderPackName(userPack);
            config.setShadersEnabled(userEnabled);
            try {
                config.save();
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        }

        /** Select {@code pack} (null = off), save (reload re-reads the file) and reload. */
        static void use(@Nullable String pack) {
            var config = net.irisshaders.iris.Iris.getIrisConfig();
            if (pack == null && !config.areShadersEnabled()) return;
            if (pack != null) config.setShaderPackName(pack);
            config.setShadersEnabled(pack != null);
            try {
                config.save();
                net.irisshaders.iris.Iris.reload();
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        }

        static java.nio.file.Path directory() {
            return net.irisshaders.iris.Iris.getShaderpacksDirectory();
        }

        /** Draws into Iris's shadow pass, around the camera at (x, y, z). */
        interface ShadowDraw {
            void draw(double x, double y, double z);
        }

        private static boolean shadowCallback;

        /** Run {@code draw} in every shadow pass from now on (Iris can't remove a callback). */
        static void onShadowPass(ShadowDraw draw) {
            if (shadowCallback) return;
            shadowCallback = true;
            net.irisshaders.iris.api.v0.IrisApi.getInstance().registerShadowRenderCallback(
                    (modelView, projection, x, y, z, tickDelta) -> draw.draw(x, y, z));
        }

        static boolean assigned(RenderPipeline pipeline) {
            return com.lowdragmc.kilagraph.mixin.iris.IrisPipelinesAccessor.kilagraph$main().containsKey(pipeline)
                    || com.lowdragmc.kilagraph.mixin.iris.IrisPipelinesAccessor.kilagraph$shadow().containsKey(pipeline);
        }

        /** How much the running pack's programs hold for {@code pipeline}. */
        static long compiled(RenderPipeline pipeline) {
            var iris = (net.irisshaders.iris.pipeline.IrisRenderingPipeline)
                    net.irisshaders.iris.Iris.getPipelineManager().getPipelineNullable();
            long count = 0;
            for (var key : net.irisshaders.iris.pipeline.programs.ShaderKey.values()) {
                if (!((Object) iris.getShaderMap().getShader(key)
                        instanceof com.lowdragmc.kilagraph.mixin.iris.ExtendedShaderAccessor program)) continue;
                count += program.kilagraph$overrides().keySet().stream().filter(k -> k.source() == pipeline).count();
                for (Object variant : program.kilagraph$variants().values()) {
                    count += ((com.lowdragmc.kilagraph.mixin.iris.ExtendedShaderVariantAccessor) variant)
                            .kilagraph$pipelines().keySet().stream().filter(k -> k.pipeline() == pipeline).count();
                }
            }
            return count;
        }

        @Nullable
        static String error() {
            return net.irisshaders.iris.Iris.getStoredError().map(Throwable::toString).orElse(null);
        }
    }
}
