package com.lowdragmc.kilagraph.test.uitest;

import com.lowdragmc.kilagraph.rendertype.RenderTypeGraph;
import com.lowdragmc.kilagraph.rendertype.compiler.GeometrySpaces;
import com.lowdragmc.kilagraph.rendertype.compiler.GlslType;
import com.lowdragmc.kilagraph.rendertype.compiler.ShaderExpr;
import com.lowdragmc.kilagraph.rendertype.compiler.ShaderGraphCompiler;
import com.lowdragmc.kilagraph.rendertype.nodes.input.PositionNode;
import com.lowdragmc.kilagraph.rendertype.nodes.input.TiledWorldPositionNode;
import com.lowdragmc.kilagraph.rendertype.nodes.math.basic.AddNode;
import com.lowdragmc.kilagraph.rendertype.nodes.math.basic.MultiplyNode;
import com.lowdragmc.kilagraph.rendertype.nodes.math.basic.SubtractNode;
import com.lowdragmc.kilagraph.rendertype.nodes.math.vector.TransformNode;
import com.lowdragmc.kilagraph.rendertype.runtime.RenderTypeFactory;
import com.lowdragmc.kilagraph.rendertype.runtime.RenderTypeGraphMaterial;
import com.lowdragmc.kilagraph.test.uitest.ShaderTestKit.Bare;
import com.lowdragmc.kilagraph.test.uitest.ShaderTestKit.Canvas;
import com.lowdragmc.lowdraglib2.client.scene.SceneCameraContext;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.variable.IVariable;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.NodeModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.PortModel;
import com.lowdragmc.lowdraglib2.registry.RegistrationEnvironment;
import com.lowdragmc.lowdraglib2.registry.annotation.LDLRegisterClient;
import com.lowdragmc.lowdraglib2.uitest.ScenarioBuilder;
import com.lowdragmc.lowdraglib2.uitest.ScenarioOptions;
import com.lowdragmc.lowdraglib2.uitest.TestContext;
import com.lowdragmc.lowdraglib2.uitest.UIScenario;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.Locale;
import java.util.function.Function;

import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.addNode;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.setInputConstant;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.setOption;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.wire;
import static com.lowdragmc.kilagraph.test.uitest.ShaderTestKit.bare;
import static com.lowdragmc.kilagraph.test.uitest.ShaderTestKit.cameraPosition;
import static com.lowdragmc.kilagraph.test.uitest.ShaderTestKit.exposedTint;
import static com.lowdragmc.kilagraph.test.uitest.ShaderTestKit.fmt;
import static com.lowdragmc.kilagraph.test.uitest.ShaderTestKit.ortho;
import static com.lowdragmc.kilagraph.test.uitest.ShaderTestKit.quad;
import static com.lowdragmc.kilagraph.test.uitest.ShaderTestKit.rgba;

/**
 * Positions drawn 20 million blocks out, where a float holds a world coordinate to 2 blocks: Tiled World Position and
 * the camera-relative space, in both stages and through a turned camera, against the same arithmetic in doubles.
 */
@LDLRegisterClient(name = "kg_rt_far_position", group = "kilagraph", registry = UIScenario.REGISTRY,
        environment = RegistrationEnvironment.DEV_ONLY)
public class FarPositionPixelScenario implements UIScenario {

    private static final float TOL = 3f / 255f;
    private static final int CLEAR = 0xFF333333;
    private static final String CANVAS = "canvas";
    /** The quad reaches this many blocks from the centre of the view, {@link #AWAY} blocks in front of the camera. */
    private static final float REACH = 4, AWAY = 2;
    private static final Vec3 EAST = new Vec3(20_000_008.25, -60, 20_000_007.5);
    private static final Vec3 WEST = new Vec3(-20_000_009.25, -60, -28_999_990.625);

    @Override
    public void configure(ScenarioOptions options) {
        options.defaultSettleMs(0).tags("kilagraph", "rendertype", "gpu").guiScale(2).scenarioTimeoutMs(180_000);
    }

    @Override
    public void define(ScenarioBuilder s) {
        s.step("make the canvas", ctx -> ctx.put(CANVAS, new Canvas()));
        for (Vec3 feet : new Vec3[]{EAST, WEST}) {
            s.teleportPlayer(feet.x, feet.y, feet.z, 0, 0)
                    .waitUntil("the camera is there", ctx -> cameraPosition().subtract(feet).horizontalDistance() < 1e-3)
                    .frames(10)
                    .step("an absolute world position falls apart out here", FarPositionPixelScenario::absoluteIsCoarse)
                    .step("Tiled World Position is exact", FarPositionPixelScenario::tiled)
                    .step("the camera-relative space is exact", FarPositionPixelScenario::cameraRelative)
                    .step("the vertex stage reads the same tile", FarPositionPixelScenario::vertexStage);
        }
        s.step("a host reads an exposed variable its own way", FarPositionPixelScenario::hostedVariable)
                .teardown("free the canvas", ctx -> {
                    Canvas canvas = ctx.get(CANVAS, null);
                    if (canvas != null) canvas.close();
                });
    }

    // ---- checks ----------------------------------------------------------------------------------

    /** Proves the place is far enough: Position (world) minus the camera block is off by whole blocks here. */
    private static void absoluteIsCoarse(TestContext ctx) {
        Vec3 camera = cameraPosition();
        Bare b = bare();
        NodeModel world = addNode(b.graph(), PositionNode.class);
        setOption(world, GeometrySpaces.OPTION, GeometrySpaces.WORLD);
        PortModel local = minus(b, world.getOutputsById().get("out"), blockOf(camera));
        wire(b.graph(), b.color(), scaled(b, local, 1 / 16f));
        ctx.check("it is off by more than half a block somewhere", worst(ctx, b, null, p -> {
            Vec3 world64 = camera.add(p);
            return world64.subtract(new Vec3(blockOf(camera))).scale(1 / 16.0);
        }) > 0.5f / 16);
    }

    private static void tiled(TestContext ctx) {
        Vec3 camera = cameraPosition();
        for (int size : new int[]{4, 16, 1000, TiledWorldPositionNode.DEFAULT_SIZE}) {
            for (Matrix4f turn : new Matrix4f[]{null, turned()}) {
                String what = "size " + size + (turn == null ? "" : ", camera turned");
                // position / size, straight into the colour
                Bare position = bare();
                NodeModel node = tiledNode(position, size);
                wire(position.graph(), position.color(), scaled(position, node.getOutputsById().get("position"), 1f / size));
                exact(ctx, what + ": position", position, turn, p -> new Vec3(
                        wrap(camera.x + p.x, size), wrap(camera.y + p.y, size), wrap(camera.z + p.z, size)).scale(1.0 / size));
                // tile, counted from the camera's own: -1, 0, 1 become 0.25, 0.5, 0.75
                Bare tile = bare();
                node = tiledNode(tile, size);
                Vector3f own = new Vector3f((float) Math.floor(camera.x / size), (float) Math.floor(camera.y / size),
                        (float) Math.floor(camera.z / size));
                PortModel steps = scaled(tile, minus(tile, node.getOutputsById().get("tile"), own), 0.25f);
                wire(tile.graph(), tile.color(), plus(tile, steps, new Vector3f(0.5f)));
                exact(ctx, what + ": tile", tile, turn, p -> new Vec3(
                        Math.floor((camera.x + p.x) / size) - own.x, Math.floor((camera.y + p.y) / size) - own.y,
                        Math.floor((camera.z + p.z) / size) - own.z).scale(0.25).add(0.5, 0.5, 0.5));
            }
        }
    }

    private static void cameraRelative(TestContext ctx) {
        for (Matrix4f turn : new Matrix4f[]{null, turned()}) {
            String what = turn == null ? "" : ", camera turned";
            Function<Vec3, Vec3> centred = p -> p.scale(0.1).add(0.5, 0.5, 0.5);
            Bare b = bare();
            NodeModel position = addNode(b.graph(), PositionNode.class);
            setOption(position, GeometrySpaces.OPTION, GeometrySpaces.CAMERA_RELATIVE);
            wire(b.graph(), b.color(), plus(b, scaled(b, position.getOutputsById().get("out"), 0.1f), new Vector3f(0.5f)));
            exact(ctx, "Position" + what, b, turn, centred);

            // object -> camera relative -> view -> camera relative
            b = bare();
            NodeModel object = addNode(b.graph(), PositionNode.class);
            setOption(object, GeometrySpaces.OPTION, GeometrySpaces.OBJECT);
            PortModel out = object.getOutputsById().get("out");
            String from = GeometrySpaces.OBJECT;
            for (String to : new String[]{GeometrySpaces.CAMERA_RELATIVE, GeometrySpaces.VIEW, GeometrySpaces.CAMERA_RELATIVE}) {
                NodeModel transform = addNode(b.graph(), TransformNode.class);
                setOption(transform, "from", from);
                setOption(transform, "to", to);
                wire(b.graph(), transform.getInputsById().get("in"), out);
                out = transform.getOutputsById().get("out");
                from = to;
            }
            wire(b.graph(), b.color(), plus(b, scaled(b, out, 0.1f), new Vector3f(0.5f)));
            exact(ctx, "Transform there and back" + what, b, turn, centred);
        }
    }

    /** Each vertex moved to its own place in a 16-block tile, drawn with one tile across the canvas. */
    private static void vertexStage(TestContext ctx) {
        int size = 16;
        Vec3 camera = cameraPosition();
        Bare b = bare();
        NodeModel white = ShaderTestKit.vec3(b, 1, 1, 1);
        wire(b.graph(), b.color(), white.getOutputsById().get("out"));
        PortModel place = scaled(b, tiledNode(b, size).getOutputsById().get("position"), 2 * REACH / size);
        wire(b.graph(), b.positionIn(), minus(b, place, new Vector3f(REACH, REACH, 1 + AWAY + REACH)));
        double left = wrap(camera.x, size) - 1, right = left + 2, bottom = wrap(camera.y, size) - 1, top = bottom + 2;
        Canvas canvas = ctx.get(CANVAS);
        canvas.clear(CLEAR);
        try (RenderTypeGraphMaterial material = material(ctx, b)) {
            canvas.draw(material, ortho(REACH), vc -> quad(vc, -1, -1, 1, 1, -AWAY, -1));
        }
        try (NativeImage img = canvas.read()) {
            boolean ok = true;
            for (int x = 0; x < Canvas.SIZE; x++) {
                for (int y = 0; y < Canvas.SIZE; y++) {
                    double tx = (x + 0.5) * size / Canvas.SIZE, ty = (Canvas.SIZE - y - 0.5) * size / Canvas.SIZE;
                    double edge = Math.min(Math.min(Math.abs(tx - left), Math.abs(tx - right)),
                            Math.min(Math.abs(ty - bottom), Math.abs(ty - top)));
                    if (edge < 0.05) continue; // on the quad's edge
                    boolean inside = tx > left && tx < right && ty > bottom && ty < top;
                    ok &= inside == rgba(img, x, y)[0] > 0.5f;
                }
            }
            ctx.check(String.format(Locale.ROOT, "the quad covers x %.2f..%.2f, y %.2f..%.2f of its tile", left, right, bottom, top), ok);
        }
    }

    /** The seam a host fills in: "Tint" is red to everyone else, and to this host whatever it says. */
    private static void hostedVariable(TestContext ctx) {
        Bare b = exposedTint();
        var compiled = new Host(b.graph()).compile();
        ctx.check("the material has no field for it", !compiled.uniformFields().containsKey("Tint"));
        RenderTypeGraphMaterial material = RenderTypeFactory.createMaterial(compiled);
        ctx.require("the pipeline is accepted", material != null);
        try (material; NativeImage img = draw(ctx, material, null)) {
            float[] px = rgba(img, Canvas.SIZE / 2, Canvas.SIZE / 2);
            ctx.check("the host's value is drawn", close(px, new Vec3(0.25, 0.5, 0.75)), "(0.250, 0.500, 0.750)", fmt(px));
        }
    }

    private static final class Host extends ShaderGraphCompiler {
        Host(RenderTypeGraph graph) {
            super(graph);
        }

        @Override
        protected ShaderExpr exposedVariable(IVariable variable, GlslType type) {
            return new ShaderExpr("vec3(0.25, 0.5, 0.75)", GlslType.VEC3);
        }
    }

    // ---- building blocks ---------------------------------------------------------------------------

    private static NodeModel tiledNode(Bare b, int size) {
        NodeModel node = addNode(b.graph(), TiledWorldPositionNode.class);
        setOption(node, "size", size);
        return node;
    }

    private static PortModel scaled(Bare b, PortModel value, float by) {
        NodeModel multiply = addNode(b.graph(), MultiplyNode.class);
        wire(b.graph(), multiply.getInputsById().get("a"), value);
        setInputConstant(multiply, "b", by);
        return multiply.getOutputsById().get("out");
    }

    private static PortModel minus(Bare b, PortModel value, Vector3f by) {
        NodeModel subtract = addNode(b.graph(), SubtractNode.class);
        wire(b.graph(), subtract.getInputsById().get("a"), value);
        wire(b.graph(), subtract.getInputsById().get("b"), ShaderTestKit.vec3(b, by.x, by.y, by.z).getOutputsById().get("out"));
        return subtract.getOutputsById().get("out");
    }

    private static PortModel plus(Bare b, PortModel value, Vector3f by) {
        NodeModel add = addNode(b.graph(), AddNode.class);
        wire(b.graph(), add.getInputsById().get("a"), value);
        wire(b.graph(), add.getInputsById().get("b"), ShaderTestKit.vec3(b, by.x, by.y, by.z).getOutputsById().get("out"));
        return add.getOutputsById().get("out");
    }

    private static Vector3f blockOf(Vec3 v) {
        return new Vector3f((float) Math.floor(v.x), (float) Math.floor(v.y), (float) Math.floor(v.z));
    }

    private static double wrap(double v, int size) {
        return v - Math.floor(v / size) * size;
    }

    /** A camera looking somewhere other than straight ahead. */
    private static Matrix4f turned() {
        return new Matrix4f().rotateX(0.5f).rotateY(0.7f);
    }

    private static RenderTypeGraphMaterial material(TestContext ctx, Bare b) {
        RenderTypeGraphMaterial material = RenderTypeFactory.createMaterial(b.graph());
        ctx.require("the graph compiles into a pipeline the backend accepts", material != null);
        return material;
    }

    /** A quad filling the canvas, {@link #AWAY} in front of a camera turned by {@code turn}. Its vertices are
     *  camera-relative, as the level's are. */
    private static NativeImage draw(TestContext ctx, RenderTypeGraphMaterial material, @Nullable Matrix4f turn) {
        Canvas canvas = ctx.get(CANVAS);
        canvas.clear(CLEAR);
        Matrix4f view = turn == null ? new Matrix4f() : turn;
        Matrix4f projection = ortho(REACH);
        Matrix4f back = new Matrix4f(view).invert();
        canvas.withCamera(projection, () -> {
            SceneCameraContext.set(view, projection);
            RenderSystem.getModelViewStack().mul(view);
            ShaderTestKit.drawNow(material, vc -> quad(vc, back, -REACH, -REACH, REACH, REACH, -AWAY, -1));
        });
        return canvas.read();
    }

    private static void exact(TestContext ctx, String what, Bare b, @Nullable Matrix4f turn, Function<Vec3, Vec3> expected) {
        float worst = worst(ctx, b, turn, expected);
        ctx.check(what, worst <= TOL, "within " + TOL, worst);
    }

    /** The largest error over the canvas. {@code expected} is given a pixel's camera-relative position; pixels
     *  within a hair of where it jumps are left out. */
    private static float worst(TestContext ctx, Bare b, @Nullable Matrix4f turn, Function<Vec3, Vec3> expected) {
        Matrix4f back = turn == null ? new Matrix4f() : new Matrix4f(turn).invert();
        float worst = 0;
        int compared = 0;
        try (RenderTypeGraphMaterial material = material(ctx, b); NativeImage img = draw(ctx, material, turn)) {
            for (int x = 0; x < Canvas.SIZE; x++) {
                for (int y = 0; y < Canvas.SIZE; y++) {
                    Vector3f at = back.transformPosition(new Vector3f(
                            ((x + 0.5f) / Canvas.SIZE * 2 - 1) * REACH, (1 - (y + 0.5f) / Canvas.SIZE * 2) * REACH, -AWAY));
                    Vec3 p = new Vec3(at);
                    Vec3 want = expected.apply(p);
                    if (want.distanceTo(expected.apply(p.add(1e-3, 1e-3, 1e-3))) > 0.01
                            || want.distanceTo(expected.apply(p.subtract(1e-3, 1e-3, 1e-3))) > 0.01) continue;
                    compared++;
                    float[] px = rgba(img, x, y);
                    worst = Math.max(worst, (float) Math.max(Math.abs(px[0] - clamp(want.x)),
                            Math.max(Math.abs(px[1] - clamp(want.y)), Math.abs(px[2] - clamp(want.z)))));
                }
            }
        }
        ctx.require("most of the canvas is compared", compared > Canvas.SIZE * Canvas.SIZE / 2);
        return worst;
    }

    private static double clamp(double v) {
        return Math.max(0, Math.min(1, v));
    }

    private static boolean close(float[] px, Vec3 want) {
        return Math.abs(px[0] - want.x) <= TOL && Math.abs(px[1] - want.y) <= TOL && Math.abs(px[2] - want.z) <= TOL;
    }
}
