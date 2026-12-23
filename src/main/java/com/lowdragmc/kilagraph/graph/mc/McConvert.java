package com.lowdragmc.kilagraph.graph.mc;

import com.lowdragmc.kilagraph.graph.core.AnnotatedNode;
import com.lowdragmc.kilagraph.graph.core.INewNodeDefaults;
import com.lowdragmc.kilagraph.graph.exec.EvalContext;
import com.lowdragmc.kilagraph.graph.type.VectorPrecision;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.node.INode;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.NodeModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.definition.IPortDefinitionContext;
import net.minecraft.core.Vec3i;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.joml.Vector3f;

/**
 * The one place Minecraft's vector types cross into the graph's.
 *
 * <h2>Why there is a boundary at all</h2>
 * The blueprint graph has exactly one vector concept — JOML, via {@code KGTypeHandles.VEC2/3/4} and
 * their double twins — and {@code net.minecraft.world.phys.Vec3} is deliberately <b>not</b> a pin type.
 * Two vector concepts on the same wires would mean every arithmetic node existing twice, and a user
 * having to know which flavour a given pin wanted. So Minecraft's vectors are converted at the edge of
 * the MC node group and never travel.
 *
 * <h2>Positions</h2>
 * {@code Vec3} is double, and a float holds a position only to the nearest block past 8.4 million
 * blocks out. So a node that hands out a position answers {@code Vector3d} or {@code Vector3f} by its
 * {@code precision} option — double for a node placed today ({@link #startAtDouble}), float for one
 * saved before the option existed — and a node that takes a position declares a {@code Vector3d} pin, so
 * a far position typed in stays whole, and reads it whole whichever arrives on the wire, via
 * {@code getInput(id, Vector3d.class, null)} and {@link #toVec3(Vector3d)}. A float constant in a graph
 * saved before the pin was double widens exactly on load ({@code KGGraphModel.adaptConstantValue}).
 *
 * <p>There is no {@code Vec3i} pin type either, for the same reason plus a better one: {@code BlockPos}
 * already <em>is</em> the graph's integer triple and has a picker and a codec. A bare {@code Vec3i}
 * (which is what {@code Direction.getNormal()} hands back) is therefore split into three ints rather
 * than given a type of its own.
 */
public final class McConvert {

    private McConvert() {
    }

    /** A Minecraft vector as the graph's vector. Null-safe: null in, null out. */
    public static Vector3f toJoml(Vec3 v) {
        return v == null ? null : new Vector3f((float) v.x, (float) v.y, (float) v.z);
    }

    /** As {@link #toJoml(Vec3)}, keeping every digit. */
    public static Vector3d toJomlD(Vec3 v) {
        return v == null ? null : new Vector3d(v.x, v.y, v.z);
    }

    /** An integer Minecraft vector as the graph's vector. */
    public static Vector3f toJoml(Vec3i v) {
        return v == null ? null : new Vector3f(v.getX(), v.getY(), v.getZ());
    }

    /**
     * The graph's vector as a Minecraft vector, treating an absent value as the origin.
     *
     * <p>Origin rather than null because every consumer here feeds it straight into a constructor or
     * a world query, and {@code Vec3.ZERO} is the answer those give for "nothing supplied" anyway.</p>
     */
    public static Vec3 toVec3(Vector3f v) {
        return v == null ? Vec3.ZERO : new Vec3(v.x, v.y, v.z);
    }

    /**
     * As {@link #toVec3(Vector3f)}, for a position read as {@code getInput(id, Vector3d.class, null)}: a
     * double vector arrives whole and a float one widens exactly, so a float input gives the same
     * {@code Vec3} it always did.
     */
    public static Vec3 toVec3(Vector3d v) {
        return v == null ? Vec3.ZERO : new Vec3(v.x, v.y, v.z);
    }

    // ---- the precision option of a position output

    /** For {@link INewNodeDefaults#applyNewNodeDefaults}: a newly placed position node answers double. */
    public static void startAtDouble(NodeModel model) {
        INewNodeDefaults.setOption(model, VectorPrecision.OPTION, VectorPrecision.DOUBLE);
    }

    /** The node's precision option, read while its ports are being defined. */
    public static VectorPrecision precisionOf(INode node) {
        var option = node.getNodeOptionById(VectorPrecision.OPTION);
        if (option == null) return VectorPrecision.FLOAT;
        VectorPrecision p = EvalContext.coerce(option.tryGetValue(Object.class).result().orElse(null),
                VectorPrecision.class);
        return p == null ? VectorPrecision.FLOAT : p;
    }

    /** A position output at the node's precision, labelled as its annotated form was. */
    public static void positionPort(IPortDefinitionContext ctx, INode node, String id) {
        ctx.addOutputPort(id, precisionOf(node).vector(3)).withDisplayName(AnnotatedNode.pinLabel(id));
    }

    /** {@code v} at the precision the evaluating node's option names. Null-safe. */
    public static Object position(EvalContext ctx, Vec3 v) {
        return isDouble(ctx) ? toJomlD(v) : toJoml(v);
    }

    /** The origin at the evaluating node's precision — what a position output answers for "none". */
    public static Object origin(EvalContext ctx) {
        return isDouble(ctx) ? new Vector3d() : new Vector3f();
    }

    private static boolean isDouble(EvalContext ctx) {
        return ctx.getOption(VectorPrecision.OPTION, VectorPrecision.class, VectorPrecision.FLOAT)
                == VectorPrecision.DOUBLE;
    }
}
