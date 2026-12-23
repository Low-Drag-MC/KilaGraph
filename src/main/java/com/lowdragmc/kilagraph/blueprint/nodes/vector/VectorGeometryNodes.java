package com.lowdragmc.kilagraph.blueprint.nodes.vector;

import com.lowdragmc.kilagraph.blueprint.BlueprintGraph;
import com.lowdragmc.kilagraph.graph.core.AnnotatedNode;
import com.lowdragmc.kilagraph.graph.core.InputPort;
import com.lowdragmc.kilagraph.graph.core.OutputPort;
import com.lowdragmc.kilagraph.graph.exec.EvalContext;
import com.lowdragmc.kilagraph.graph.mc.McConvert;
import com.lowdragmc.kilagraph.graph.type.Vectors;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.node.NodeAttribute;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.definition.IPortDefinitionContext;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;

import java.util.Arrays;

import static com.lowdragmc.kilagraph.blueprint.nodes.vector.VectorPorts.anyDouble;
import static com.lowdragmc.kilagraph.graph.type.Vectors.at;
import static com.lowdragmc.kilagraph.graph.type.Vectors.carrier;
import static com.lowdragmc.kilagraph.graph.type.Vectors.carrierD;
import static com.lowdragmc.kilagraph.graph.type.Vectors.components;
import static com.lowdragmc.kilagraph.graph.type.Vectors.componentsD;
import static com.lowdragmc.kilagraph.graph.type.Vectors.dot;
import static com.lowdragmc.kilagraph.graph.type.Vectors.lengthSquared;

/**
 * The geometry a vector is for: directions relative to other directions, angles, and rotation.
 *
 * <p><b>Degenerate inputs answer, they do not fail.</b> Projecting onto the zero vector, the angle
 * to a zero-length direction, rotating about no axis — each of those is a division by zero in the
 * obvious formula, and a NaN that enters a graph here surfaces as an entity teleported nowhere,
 * hundreds of nodes later, with nothing pointing back. Every node here names its degenerate case in
 * its own doc and answers something finite, the same choice {@code vector_normalize} already made.
 *
 * <p>{@code fromRotation}/{@code toRotation} use <b>Minecraft's</b> yaw/pitch convention rather than
 * the mathematically tidier one, for the same reason {@code vector_yaw_between} does: they exist to
 * talk to entities.
 */
public final class VectorGeometryNodes {

    private static final String GROUP = "vector";

    private VectorGeometryNodes() {
    }

    /**
     * Length without the square root.
     *
     * <p>For comparing distances — "is this closer than that", "is this within range" — which is
     * what most length tests actually are. Compare against the square of the radius.
     */
    @NodeAttribute(name = "vector_length_squared", group = GROUP, graphTypes = BlueprintGraph.class)
    public static class LengthSquared extends AnnotatedNode {
        @Override
        protected void onDefineDynamicPorts(IPortDefinitionContext ctx) {
            VectorPorts.in(ctx, "in");
            ctx.addOutputPort("out", Float.class);
        }

        @Override
        public void evaluate(EvalContext ctx) {
            Object in = ctx.getInputRaw("in");
            if (Vectors.isDouble(in)) {
                ctx.setOutput("out", lengthSquared(componentsD(in)));
                return;
            }
            ctx.setOutput("out", lengthSquared(components(in)));
        }
    }

    /** Distance without the square root — {@link LengthSquared} for the gap between two points. */
    @NodeAttribute(name = "vector_distance_squared", group = GROUP, graphTypes = BlueprintGraph.class)
    public static class DistanceSquared extends AnnotatedNode {
        @Override
        protected void onDefineDynamicPorts(IPortDefinitionContext ctx) {
            VectorPorts.reduce(ctx);
        }

        @Override
        public void evaluate(EvalContext ctx) {
            Object a = ctx.getInputRaw("a");
            Object b = ctx.getInputRaw("b");
            if (anyDouble(a, b)) {
                ctx.setOutput("out", Vectors.distanceSquared(componentsD(a), componentsD(b)));
                return;
            }
            ctx.setOutput("out", Vectors.distanceSquared(components(a), components(b)));
        }
    }

    /**
     * The same direction, with its length held between two numbers.
     *
     * <p>A speed limit that does not change where something is heading — which is what clamping the
     * components individually would do, and why that is not the same node.
     */
    @NodeAttribute(name = "vector_clamp_length", group = GROUP, graphTypes = BlueprintGraph.class)
    public static class ClampLength extends AnnotatedNode {
        @Override
        protected void onDefineDynamicPorts(IPortDefinitionContext ctx) {
            VectorPorts.in(ctx, "in");
            ctx.addInputPort("min", Float.class).withDefaultValue(0f);
            ctx.addInputPort("max", Float.class).withDefaultValue(1f);
            VectorPorts.out(ctx, "out");
        }

        @Override
        public void evaluate(EvalContext ctx) {
            Object in = ctx.getInputRaw("in");
            if (Vectors.isDouble(in)) {
                double[] v = componentsD(in);
                double length = Math.sqrt(lengthSquared(v));
                if (length >= Vectors.EPSILON) {
                    double lo = ctx.getDouble("min", 0d);
                    double hi = ctx.getDouble("max", 1d);
                    double k = Math.max(lo, Math.min(hi, length)) / length;
                    for (int i = 0; i < v.length; i++) v[i] *= k;
                }
                ctx.setOutput("out", carrierD(v));
                return;
            }
            float[] v = components(in);
            float length = (float) Math.sqrt(lengthSquared(v));
            // A zero vector has no direction to give the result, so no minimum can be honoured:
            // stretching it would have to invent one. Zero in, zero out.
            if (length >= Vectors.EPSILON) {
                float lo = ctx.getFloat("min", 0f);
                float hi = ctx.getFloat("max", 1f);
                float target = Math.max(lo, Math.min(hi, length));
                float k = target / length;
                for (int i = 0; i < v.length; i++) v[i] *= k;
            }
            ctx.setOutput("out", carrier(v));
        }
    }

    /**
     * The part of {@code a} that lies along {@code b} — {@code b * (a·b / b·b)}.
     *
     * <p>How much of a velocity is "forward", how far along a rail a push actually moves something.
     * {@code b} does not have to be a unit vector. A zero {@code b} names no direction to project
     * onto, and answers zero.
     */
    @NodeAttribute(name = "vector_project", group = GROUP, graphTypes = BlueprintGraph.class)
    public static class Project extends AnnotatedNode {
        @Override
        protected void onDefineDynamicPorts(IPortDefinitionContext ctx) {
            VectorPorts.binary(ctx);
        }

        @Override
        public void evaluate(EvalContext ctx) {
            Object a = ctx.getInputRaw("a");
            Object b = ctx.getInputRaw("b");
            if (anyDouble(a, b)) {
                ctx.setOutput("out", carrierD(project(componentsD(a), componentsD(b))));
                return;
            }
            ctx.setOutput("out", carrier(project(components(a), components(b))));
        }
    }

    /**
     * The part of {@code a} that does not lie along {@code b} — {@code a - project(a, b)}.
     *
     * <p>The sideways half of the same split: the component of a movement that a wall does not stop,
     * a velocity with its climb removed. A zero {@code b} removes nothing and answers {@code a}.
     */
    @NodeAttribute(name = "vector_reject", group = GROUP, graphTypes = BlueprintGraph.class)
    public static class Reject extends AnnotatedNode {
        @Override
        protected void onDefineDynamicPorts(IPortDefinitionContext ctx) {
            VectorPorts.binary(ctx);
        }

        @Override
        public void evaluate(EvalContext ctx) {
            Object a = ctx.getInputRaw("a");
            Object b = ctx.getInputRaw("b");
            if (anyDouble(a, b)) {
                double[] p = componentsD(a);
                double[] parallel = project(p, componentsD(b));
                for (int i = 0; i < parallel.length; i++) parallel[i] = at(p, i) - parallel[i];
                ctx.setOutput("out", carrierD(parallel));
                return;
            }
            float[] p = components(a);
            float[] parallel = project(p, components(b));
            // subtracted into the projection rather than into a third array: project() allocated it
            // for this node alone and nothing else can see it
            for (int i = 0; i < parallel.length; i++) parallel[i] = at(p, i) - parallel[i];
            ctx.setOutput("out", carrier(parallel));
        }
    }

    /**
     * A direction bounced off a surface — {@code in - 2(in·n̂)n̂}.
     *
     * <p>A projectile off a wall, a look direction off a mirror. The normal is normalised here, so it
     * does not have to arrive as a unit vector; a zero normal is no surface at all and passes
     * {@code in} through unchanged.
     */
    @NodeAttribute(name = "vector_reflect", group = GROUP, graphTypes = BlueprintGraph.class)
    public static class Reflect extends AnnotatedNode {
        @Override
        protected void onDefineDynamicPorts(IPortDefinitionContext ctx) {
            VectorPorts.in(ctx, "in");
            VectorPorts.in(ctx, "normal");
            VectorPorts.out(ctx, "out");
        }

        @Override
        public void evaluate(EvalContext ctx) {
            Object in = ctx.getInputRaw("in");
            Object normal = ctx.getInputRaw("normal");
            if (anyDouble(in, normal)) {
                double[] v = componentsD(in);
                double[] n = componentsD(normal);
                int width = Math.max(v.length, n.length);
                double nn = lengthSquared(n);
                double[] out = new double[width];
                double k = nn < Vectors.EPSILON * Vectors.EPSILON ? 0d : 2d * dot(v, n) / nn;
                for (int i = 0; i < width; i++) out[i] = at(v, i) - k * at(n, i);
                ctx.setOutput("out", carrierD(out));
                return;
            }
            float[] v = components(in);
            float[] n = components(normal);
            int width = Math.max(v.length, n.length);
            float nn = lengthSquared(n);
            float[] out = new float[width];
            if (nn < Vectors.EPSILON * Vectors.EPSILON) {
                for (int i = 0; i < width; i++) out[i] = at(v, i);
            } else {
                // 2(v·n)/(n·n) rather than normalising n first: same result, one square root fewer,
                // and no second place for a near-zero length to be tested differently.
                float k = 2f * dot(v, n) / nn;
                for (int i = 0; i < width; i++) out[i] = at(v, i) - k * at(n, i);
            }
            ctx.setOutput("out", carrier(out));
        }
    }

    /**
     * The unsigned angle between two directions, in degrees, from 0 to 180.
     *
     * <p>"Is that thing in front of me" and "how far off am I", without the axis assumption
     * {@code vector_yaw_between} makes — this one counts pitch as well, and never tells you which
     * way to turn. Either input being zero has no angle to report, and answers 0.
     */
    @NodeAttribute(name = "vector_angle_between", group = GROUP, graphTypes = BlueprintGraph.class)
    public static class AngleBetween extends AnnotatedNode {
        @Override
        protected void onDefineDynamicPorts(IPortDefinitionContext ctx) {
            VectorPorts.reduce(ctx);
        }

        @Override
        public void evaluate(EvalContext ctx) {
            Object a = ctx.getInputRaw("a");
            Object b = ctx.getInputRaw("b");
            if (anyDouble(a, b)) {
                double[] p = componentsD(a);
                double[] q = componentsD(b);
                double denom = Math.sqrt(lengthSquared(p) * lengthSquared(q));
                double cos = denom < Vectors.EPSILON ? 1d : Math.max(-1d, Math.min(1d, dot(p, q) / denom));
                ctx.setOutput("out", Math.toDegrees(Math.acos(cos)));
                return;
            }
            float[] p = components(a);
            float[] q = components(b);
            double denom = Math.sqrt((double) lengthSquared(p) * lengthSquared(q));
            if (denom < Vectors.EPSILON) {
                ctx.setOutput("out", 0f);
                return;
            }
            // Clamped because rounding can push the cosine a hair past 1, and acos of 1.0000001 is
            // NaN — a failure mode that only appears for vectors that are exactly parallel, i.e.
            // the case a test written with tidy numbers hits first.
            double cos = Math.max(-1d, Math.min(1d, dot(p, q) / denom));
            ctx.setOutput("out", (float) Math.toDegrees(Math.acos(cos)));
        }
    }

    /**
     * A vector turned about an arbitrary axis, by an angle in degrees.
     *
     * <p>Rodrigues' rotation. Right-handed, so a positive angle turns counter-clockwise seen from
     * the tip of the axis looking back down it — the same handedness as {@code vector_cross}, which
     * is the operation it is built from.
     *
     * <p>Three-dimensional, like Cross: a wider input is read as its first three components and the
     * answer is a Vector3. A zero axis names no rotation and passes the input through.
     */
    @NodeAttribute(name = "vector_rotate_axis", group = GROUP, graphTypes = BlueprintGraph.class)
    public static class RotateAxis extends AnnotatedNode {
        @InputPort public Vector3f in;
        @InputPort public Vector3f axis;
        @InputPort public float angle = 0f;
        @OutputPort public Vector3f out;

        @Override
        public void evaluate(EvalContext ctx) {
            Object in = ctx.getInputRaw("in");
            Object axis = ctx.getInputRaw("axis");
            if (anyDouble(in, axis)) {
                rotateDouble(ctx, componentsD(in), componentsD(axis));
                return;
            }
            float[] v = components(in);
            float[] k = components(axis);
            float vx = at(v, 0), vy = at(v, 1), vz = at(v, 2);
            double axisLength = Math.sqrt(at(k, 0) * at(k, 0) + at(k, 1) * at(k, 1) + at(k, 2) * at(k, 2));
            if (axisLength < Vectors.EPSILON) {
                ctx.setOutput("out", (Object) new Vector3f(vx, vy, vz));
                return;
            }
            double kx = at(k, 0) / axisLength, ky = at(k, 1) / axisLength, kz = at(k, 2) / axisLength;
            double theta = Math.toRadians(ctx.getFloat("angle", 0f));
            double cos = Math.cos(theta), sin = Math.sin(theta);
            // v cos + (k x v) sin + k (k.v)(1 - cos)
            double cx = ky * vz - kz * vy;
            double cy = kz * vx - kx * vz;
            double cz = kx * vy - ky * vx;
            double kv = (kx * vx + ky * vy + kz * vz) * (1d - cos);
            ctx.setOutput("out", (Object) new Vector3f(
                    (float) (vx * cos + cx * sin + kx * kv),
                    (float) (vy * cos + cy * sin + ky * kv),
                    (float) (vz * cos + cz * sin + kz * kv)));
        }

        /** The same rotation worked in double, answered on the same float pin. */
        private static void rotateDouble(EvalContext ctx, double[] v, double[] k) {
            double vx = at(v, 0), vy = at(v, 1), vz = at(v, 2);
            double axisLength = Math.sqrt(at(k, 0) * at(k, 0) + at(k, 1) * at(k, 1) + at(k, 2) * at(k, 2));
            if (axisLength < Vectors.EPSILON) {
                ctx.setOutput("out", (Object) new Vector3f((float) vx, (float) vy, (float) vz));
                return;
            }
            double kx = at(k, 0) / axisLength, ky = at(k, 1) / axisLength, kz = at(k, 2) / axisLength;
            double theta = Math.toRadians(ctx.getDouble("angle", 0d));
            double cos = Math.cos(theta), sin = Math.sin(theta);
            double cx = ky * vz - kz * vy;
            double cy = kz * vx - kx * vz;
            double cz = kx * vy - ky * vx;
            double kv = (kx * vx + ky * vy + kz * vz) * (1d - cos);
            ctx.setOutput("out", (Object) new Vector3f(
                    (float) (vx * cos + cx * sin + kx * kv),
                    (float) (vy * cos + cy * sin + ky * kv),
                    (float) (vz * cos + cz * sin + kz * kv)));
        }
    }

    /**
     * The unit direction an entity with this yaw and pitch is looking.
     *
     * <p>Straight from {@code Vec3.directionFromRotation}, so it is the game's convention and not a
     * re-derivation of it: yaw 0 looks down +Z, yaw −90 down +X, and a <b>positive pitch looks
     * down</b>. Getting either sign wrong produces a vector that is plausible everywhere except in
     * front of the player.
     */
    @NodeAttribute(name = "vector_from_rotation", group = GROUP, graphTypes = BlueprintGraph.class)
    public static class FromRotation extends AnnotatedNode {
        @InputPort public float yaw = 0f;
        @InputPort public float pitch = 0f;
        @OutputPort public Vector3f out;

        @Override
        public void evaluate(EvalContext ctx) {
            Vec3 d = Vec3.directionFromRotation(ctx.getFloat("pitch", 0f), ctx.getFloat("yaw", 0f));
            ctx.setOutput("out", (Object) McConvert.toJoml(d));
        }
    }

    /**
     * The yaw and pitch that would make an entity look along this vector — the inverse of
     * {@link FromRotation}.
     *
     * <p>Feed these to anything that sets an entity's rotation. Yaw comes out folded into
     * {@code [-180, 180)}; a zero vector has no direction and answers zero for both.
     */
    @NodeAttribute(name = "vector_to_rotation", group = GROUP, graphTypes = BlueprintGraph.class)
    public static class ToRotation extends AnnotatedNode {
        @InputPort public Vector3f in;
        @OutputPort public float yaw;
        @OutputPort public float pitch;

        @Override
        public void evaluate(EvalContext ctx) {
            // read at full precision: a float widens exactly, so float inputs answer as they always did
            double[] v = componentsD(ctx.getInputRaw("in"));
            double x = at(v, 0), y = at(v, 1), z = at(v, 2);
            double horizontal = Math.sqrt(x * x + z * z);
            // atan2(-x, z) is the same convention vector_yaw_between reads, and atan2(0, 0) is 0
            // rather than an error, which is what makes a straight-up vector answer yaw 0.
            ctx.setOutput("yaw", (float) Math.toDegrees(Math.atan2(-x, z)));
            ctx.setOutput("pitch", (float) -Math.toDegrees(Math.atan2(y, horizontal)));
        }
    }

    /**
     * A step from one point toward another, no longer than {@code maxDelta}.
     *
     * <p>Smooth chasing without overshoot: the result is exactly {@code to} once the gap is within
     * one step, so it settles instead of oscillating. A negative step moves away from the target,
     * which is Unity's rule for the same operation and occasionally what you want.
     */
    @NodeAttribute(name = "vector_move_towards", group = GROUP, graphTypes = BlueprintGraph.class)
    public static class MoveTowards extends AnnotatedNode {
        @Override
        protected void onDefineDynamicPorts(IPortDefinitionContext ctx) {
            VectorPorts.in(ctx, "from");
            VectorPorts.in(ctx, "to");
            ctx.addInputPort("maxDelta", Float.class).withDefaultValue(1f);
            VectorPorts.out(ctx, "out");
        }

        @Override
        public void evaluate(EvalContext ctx) {
            Object from = ctx.getInputRaw("from");
            Object to = ctx.getInputRaw("to");
            if (anyDouble(from, to)) {
                double[] p = componentsD(from);
                double[] q = componentsD(to);
                int width = Math.max(p.length, q.length);
                double[] delta = new double[width];
                for (int i = 0; i < width; i++) delta[i] = at(q, i) - at(p, i);
                double distance = Math.sqrt(lengthSquared(delta));
                double step = ctx.getDouble("maxDelta", 1d);
                if (distance < Vectors.EPSILON || distance <= step) {
                    for (int i = 0; i < width; i++) delta[i] = at(q, i);
                } else {
                    double k = step / distance;
                    for (int i = 0; i < width; i++) delta[i] = at(p, i) + delta[i] * k;
                }
                ctx.setOutput("out", carrierD(delta));
                return;
            }
            float[] p = components(from);
            float[] q = components(to);
            int width = Math.max(p.length, q.length);
            float[] delta = new float[width];
            for (int i = 0; i < width; i++) delta[i] = at(q, i) - at(p, i);
            float distance = (float) Math.sqrt(lengthSquared(delta));
            float step = ctx.getFloat("maxDelta", 1f);
            if (distance < Vectors.EPSILON || distance <= step) {
                // Land exactly on the target rather than a step short of it — the difference between
                // arriving and jittering around the destination forever.
                for (int i = 0; i < width; i++) delta[i] = at(q, i);
            } else {
                float k = step / distance;
                for (int i = 0; i < width; i++) delta[i] = at(p, i) + delta[i] * k;
            }
            ctx.setOutput("out", carrier(delta));
        }
    }

    /**
     * Whether two vectors agree to within a tolerance, component by component.
     *
     * <p>The comparison to reach for instead of an equality test: two floats that came from
     * different arithmetic are almost never bit-identical, so {@code ==} on a computed vector is a
     * condition that reads as correct and is false forever.
     */
    @NodeAttribute(name = "vector_nearly_equals", group = GROUP, graphTypes = BlueprintGraph.class)
    public static class NearlyEquals extends AnnotatedNode {
        @Override
        protected void onDefineDynamicPorts(IPortDefinitionContext ctx) {
            VectorPorts.in(ctx, "a");
            VectorPorts.in(ctx, "b");
            ctx.addInputPort("epsilon", Float.class).withDefaultValue(1e-4f);
            ctx.addOutputPort("out", Boolean.class);
        }

        @Override
        public void evaluate(EvalContext ctx) {
            Object a = ctx.getInputRaw("a");
            Object b = ctx.getInputRaw("b");
            if (anyDouble(a, b)) {
                double[] p = componentsD(a);
                double[] q = componentsD(b);
                double eps = Math.abs(ctx.getDouble("epsilon", 1e-4f));
                boolean equal = true;
                for (int i = 0, w = Math.max(p.length, q.length); i < w && equal; i++) {
                    equal = Math.abs(at(p, i) - at(q, i)) <= eps;
                }
                ctx.setOutput("out", equal);
                return;
            }
            float[] p = components(a);
            float[] q = components(b);
            float eps = Math.abs(ctx.getFloat("epsilon", 1e-4f));
            boolean equal = true;
            // Over the wider width, so a Vector4 that differs only in w is not reported as equal to
            // a Vector3 — the missing component reads zero, exactly as it does everywhere else here.
            for (int i = 0, w = Math.max(p.length, q.length); i < w && equal; i++) {
                equal = Math.abs(at(p, i) - at(q, i)) <= eps;
            }
            ctx.setOutput("out", equal);
        }
    }

    /**
     * The unit direction from {@code from} to {@code to}, and how far apart they are.
     *
     * <p>Both halves in one node because asking for one almost always means wanting the other, and
     * doing it as {@code subtract → normalize} beside {@code subtract → length} computes the
     * difference twice and the square root twice. Degenerate case: coincident points have no
     * direction, so {@code out} is zero and {@code distance} is 0.</p>
     */
    @NodeAttribute(name = "vector_direction_to", group = GROUP, graphTypes = BlueprintGraph.class)
    public static class DirectionTo extends AnnotatedNode {
        @Override
        protected void onDefineDynamicPorts(IPortDefinitionContext ctx) {
            VectorPorts.in(ctx, "from");
            VectorPorts.in(ctx, "to");
            VectorPorts.out(ctx, "out");
            ctx.addOutputPort("distance", Float.class);
        }

        @Override
        public void evaluate(EvalContext ctx) {
            Object from = ctx.getInputRaw("from");
            Object to = ctx.getInputRaw("to");
            if (anyDouble(from, to)) {
                double[] p = componentsD(from);
                double[] q = componentsD(to);
                int width = Math.max(p.length, q.length);
                double[] delta = new double[width];
                for (int i = 0; i < width; i++) delta[i] = at(q, i) - at(p, i);
                double distance = Math.sqrt(lengthSquared(delta));
                if (distance >= Vectors.EPSILON) {
                    for (int i = 0; i < width; i++) delta[i] /= distance;
                } else {
                    Arrays.fill(delta, 0d);
                }
                ctx.setOutput("out", carrierD(delta));
                ctx.setOutput("distance", distance);
                return;
            }
            float[] p = components(from);
            float[] q = components(to);
            int width = Math.max(p.length, q.length);
            float[] delta = new float[width];
            for (int i = 0; i < width; i++) delta[i] = at(q, i) - at(p, i);
            float distance = (float) Math.sqrt(lengthSquared(delta));
            if (distance >= Vectors.EPSILON) {
                for (int i = 0; i < width; i++) delta[i] /= distance;
            } else {
                Arrays.fill(delta, 0f);
            }
            ctx.setOutput("out", carrier(delta));
            ctx.setOutput("distance", distance);
        }
    }

    /**
     * Rescales {@code in} to the given length, keeping its direction — "normalize, then multiply"
     * without the intermediate.
     *
     * <p>Degenerate case: a zero vector has no direction to keep, so it stays zero rather than
     * becoming an arbitrary one of the requested length.</p>
     */
    @NodeAttribute(name = "vector_set_length", group = GROUP, graphTypes = BlueprintGraph.class)
    public static class SetLength extends AnnotatedNode {
        @Override
        protected void onDefineDynamicPorts(IPortDefinitionContext ctx) {
            VectorPorts.in(ctx, "in");
            ctx.addInputPort("length", Float.class).withDefaultValue(1f);
            VectorPorts.out(ctx, "out");
        }

        @Override
        public void evaluate(EvalContext ctx) {
            Object in = ctx.getInputRaw("in");
            if (Vectors.isDouble(in)) {
                double[] v = componentsD(in);
                double length = Math.sqrt(lengthSquared(v));
                if (length >= Vectors.EPSILON) {
                    double k = ctx.getDouble("length", 1d) / length;
                    for (int i = 0; i < v.length; i++) v[i] *= k;
                } else {
                    Arrays.fill(v, 0d);
                }
                ctx.setOutput("out", carrierD(v));
                return;
            }
            float[] v = components(in);
            float length = (float) Math.sqrt(lengthSquared(v));
            if (length >= Vectors.EPSILON) {
                float k = ctx.getFloat("length", 1f) / length;
                for (int i = 0; i < v.length; i++) v[i] *= k;
            } else {
                Arrays.fill(v, 0f);
            }
            ctx.setOutput("out", carrier(v));
        }
    }

    /**
     * Interpolates {@code a → b} along the <b>arc</b> between them, at constant angular speed, with
     * the length interpolated linearly. What {@code vector_lerp} cannot do: a straight line between
     * two directions of equal length dips towards the origin in the middle and sweeps fastest at the
     * ends, so a camera or a turret driven by it visibly slows down and speeds up.
     *
     * <p>Three cases the formula cannot state:</p>
     * <ul>
     *   <li><b>Either input is zero</b> — there is no arc between a direction and nothing, so this
     *       degrades to a plain lerp rather than answering a NaN.</li>
     *   <li><b>Nearly parallel</b> — {@code sin θ} underflows, so lerp-and-renormalize, which is
     *       accurate precisely where the arc is short.</li>
     *   <li><b>Nearly opposite</b> — the shortest arc is not defined (every half-plane is equally
     *       short), so one is chosen via {@link #perpendicular} and swept at constant speed. Without
     *       this the result would flip discontinuously as the inputs drift through antiparallel.</li>
     * </ul>
     *
     * <p>{@code t} is clamped to [0, 1]: extrapolating an angle is a different operation, and one
     * that silently wraps.</p>
     */
    @NodeAttribute(name = "vector_slerp", group = GROUP, graphTypes = BlueprintGraph.class)
    public static class Slerp extends AnnotatedNode {
        /** |cos θ| beyond which θ is too small (or too close to π) for the arc formula to be stable. */
        private static final float PARALLEL = 1f - 1e-6f;

        @Override
        protected void onDefineDynamicPorts(IPortDefinitionContext ctx) {
            VectorPorts.in(ctx, "a");
            VectorPorts.in(ctx, "b");
            ctx.addInputPort("t", Float.class).withDefaultValue(0f);
            VectorPorts.out(ctx, "out");
        }

        @Override
        public void evaluate(EvalContext ctx) {
            Object a = ctx.getInputRaw("a");
            Object b = ctx.getInputRaw("b");
            if (anyDouble(a, b)) {
                slerpDouble(ctx, componentsD(a), componentsD(b));
                return;
            }
            float[] p = components(a);
            float[] q = components(b);
            int width = Math.max(p.length, q.length);
            float t = Math.min(1f, Math.max(0f, ctx.getFloat("t", 0f)));

            float la = (float) Math.sqrt(lengthSquared(p));
            float lb = (float) Math.sqrt(lengthSquared(q));
            if (la < Vectors.EPSILON || lb < Vectors.EPSILON) {
                float[] lerped = new float[width];
                for (int i = 0; i < width; i++) {
                    lerped[i] = at(p, i) + (at(q, i) - at(p, i)) * t;
                }
                ctx.setOutput("out", carrier(lerped));
                return;
            }

            float[] ua = new float[width];
            float[] ub = new float[width];
            for (int i = 0; i < width; i++) {
                ua[i] = at(p, i) / la;
                ub[i] = at(q, i) / lb;
            }
            float cos = Math.max(-1f, Math.min(1f, dot(ua, ub)));
            float[] dir;
            if (cos > PARALLEL) {
                dir = new float[width];
                for (int i = 0; i < width; i++) dir[i] = ua[i] + (ub[i] - ua[i]) * t;
                normalizeInPlace(dir, ua);
            } else if (cos < -PARALLEL) {
                float[] perp = perpendicular(ua);
                double theta = Math.PI * t;
                float c = (float) Math.cos(theta);
                float s = (float) Math.sin(theta);
                dir = new float[width];
                for (int i = 0; i < width; i++) dir[i] = ua[i] * c + perp[i] * s;
            } else {
                double theta = Math.acos(cos);
                double sin = Math.sin(theta);
                float k0 = (float) (Math.sin((1d - t) * theta) / sin);
                float k1 = (float) (Math.sin(t * theta) / sin);
                dir = new float[width];
                for (int i = 0; i < width; i++) dir[i] = ua[i] * k0 + ub[i] * k1;
            }

            float length = la + (lb - la) * t;
            for (int i = 0; i < width; i++) dir[i] *= length;
            ctx.setOutput("out", carrier(dir));
        }

        private static void slerpDouble(EvalContext ctx, double[] p, double[] q) {
            int width = Math.max(p.length, q.length);
            double t = Math.min(1d, Math.max(0d, ctx.getDouble("t", 0d)));
            double la = Math.sqrt(lengthSquared(p));
            double lb = Math.sqrt(lengthSquared(q));
            if (la < Vectors.EPSILON || lb < Vectors.EPSILON) {
                double[] lerped = new double[width];
                for (int i = 0; i < width; i++) {
                    lerped[i] = at(p, i) + (at(q, i) - at(p, i)) * t;
                }
                ctx.setOutput("out", carrierD(lerped));
                return;
            }
            double[] ua = new double[width];
            double[] ub = new double[width];
            for (int i = 0; i < width; i++) {
                ua[i] = at(p, i) / la;
                ub[i] = at(q, i) / lb;
            }
            double cos = Math.max(-1d, Math.min(1d, dot(ua, ub)));
            double[] dir = new double[width];
            if (cos > PARALLEL) {
                for (int i = 0; i < width; i++) dir[i] = ua[i] + (ub[i] - ua[i]) * t;
                normalizeInPlace(dir, ua);
            } else if (cos < -PARALLEL) {
                double[] perp = perpendicular(ua);
                double theta = Math.PI * t;
                double c = Math.cos(theta);
                double s = Math.sin(theta);
                for (int i = 0; i < width; i++) dir[i] = ua[i] * c + perp[i] * s;
            } else {
                double theta = Math.acos(cos);
                double sin = Math.sin(theta);
                double k0 = Math.sin((1d - t) * theta) / sin;
                double k1 = Math.sin(t * theta) / sin;
                for (int i = 0; i < width; i++) dir[i] = ua[i] * k0 + ub[i] * k1;
            }
            double length = la + (lb - la) * t;
            for (int i = 0; i < width; i++) dir[i] *= length;
            ctx.setOutput("out", carrierD(dir));
        }
    }

    /**
     * Some unit vector at right angles to {@code in}, of the same width.
     *
     * <p><b>Which</b> one is unspecified — in 3D there is a whole circle of them — but it is
     * deterministic and continuous enough to build a basis from. Degenerate case: the zero vector
     * has no perpendicular, and answers zero.</p>
     */
    @NodeAttribute(name = "vector_perpendicular", group = GROUP, graphTypes = BlueprintGraph.class)
    public static class Perpendicular extends AnnotatedNode {
        @Override
        protected void onDefineDynamicPorts(IPortDefinitionContext ctx) {
            VectorPorts.unary(ctx);
        }

        @Override
        public void evaluate(EvalContext ctx) {
            Object in = ctx.getInputRaw("in");
            if (Vectors.isDouble(in)) {
                ctx.setOutput("out", carrierD(perpendicular(componentsD(in))));
                return;
            }
            ctx.setOutput("out", carrier(perpendicular(components(in))));
        }
    }

    // ---- double twins of the helpers below, for the double paths above

    private static double[] perpendicular(double[] v) {
        int width = v.length;
        double[] out = new double[width];
        double vv = lengthSquared(v);
        if (vv < Vectors.EPSILON * Vectors.EPSILON) return out;
        int axis = 0;
        for (int i = 1; i < width; i++) {
            if (Math.abs(v[i]) < Math.abs(v[axis])) axis = i;
        }
        double k = v[axis] / vv;
        for (int i = 0; i < width; i++) out[i] = (i == axis ? 1d : 0d) - v[i] * k;
        double length = Math.sqrt(lengthSquared(out));
        if (length < Vectors.EPSILON) return new double[width];
        for (int i = 0; i < width; i++) out[i] /= length;
        return out;
    }

    private static void normalizeInPlace(double[] v, double[] ifZero) {
        double length = Math.sqrt(lengthSquared(v));
        if (length < Vectors.EPSILON) {
            System.arraycopy(ifZero, 0, v, 0, v.length);
            return;
        }
        for (int i = 0; i < v.length; i++) v[i] /= length;
    }

    private static double[] project(double[] p, double[] q) {
        int width = Math.max(p.length, q.length);
        double[] out = new double[width];
        double qq = lengthSquared(q);
        if (qq >= Vectors.EPSILON * Vectors.EPSILON) {
            double k = dot(p, q) / qq;
            for (int i = 0; i < width; i++) out[i] = at(q, i) * k;
        }
        return out;
    }

    /**
     * A unit vector perpendicular to {@code v}, by rejecting {@code v}'s smallest axis off it.
     *
     * <p>The smallest component is the axis <em>least</em> parallel to {@code v}, so the rejection is
     * the longest available and the normalization the best conditioned — picking a fixed axis instead
     * would collapse whenever {@code v} happened to point along it.</p>
     */
    private static float[] perpendicular(float[] v) {
        int width = v.length;
        float[] out = new float[width];
        float vv = lengthSquared(v);
        if (vv < Vectors.EPSILON * Vectors.EPSILON) return out;
        int axis = 0;
        for (int i = 1; i < width; i++) {
            if (Math.abs(v[i]) < Math.abs(v[axis])) axis = i;
        }
        float k = v[axis] / vv;
        for (int i = 0; i < width; i++) out[i] = (i == axis ? 1f : 0f) - v[i] * k;
        float length = (float) Math.sqrt(lengthSquared(out));
        if (length < Vectors.EPSILON) return new float[width];
        for (int i = 0; i < width; i++) out[i] /= length;
        return out;
    }

    /** Normalizes in place, falling back to {@code ifZero} when there is no direction to keep. */
    private static void normalizeInPlace(float[] v, float[] ifZero) {
        float length = (float) Math.sqrt(lengthSquared(v));
        if (length < Vectors.EPSILON) {
            System.arraycopy(ifZero, 0, v, 0, v.length);
            return;
        }
        for (int i = 0; i < v.length; i++) v[i] /= length;
    }

    /**
     * {@code q * (p·q / q·q)}, zero when {@code q} is zero.
     *
     * <p>Takes the component arrays rather than the context so {@link Reject} can hand it the ones it
     * already read — reading them again would allocate a second copy of both, on a node that is two
     * array reads of real work.</p>
     */
    private static float[] project(float[] p, float[] q) {
        int width = Math.max(p.length, q.length);
        float[] out = new float[width];
        float qq = lengthSquared(q);
        if (qq >= Vectors.EPSILON * Vectors.EPSILON) {
            float k = dot(p, q) / qq;
            for (int i = 0; i < width; i++) out[i] = at(q, i) * k;
        }
        return out;
    }
}
