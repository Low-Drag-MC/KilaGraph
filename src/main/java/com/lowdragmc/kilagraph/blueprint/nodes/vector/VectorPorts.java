package com.lowdragmc.kilagraph.blueprint.nodes.vector;

import com.lowdragmc.kilagraph.graph.core.AnnotatedNode;
import com.lowdragmc.kilagraph.graph.type.KGTypeHandles;
import com.lowdragmc.kilagraph.graph.type.VectorPrecision;
import com.lowdragmc.kilagraph.graph.type.Vectors;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.definition.IPortDefinitionContext;

/**
 * The port shapes of the width-polymorphic vector nodes.
 *
 * <p>These are declared imperatively rather than with {@code @InputPort} because a VECTOR port's
 * handle is not its field's Java type — {@code Vector3f} resolves to {@code VEC3}, which is the
 * right answer for the nodes that really are three-dimensional and the wrong one for these.
 * {@code docs/CONVENTIONS.md} §1 puts exactly this case in the imperative hooks.</p>
 *
 * <p>No port here asks for {@link Vectors#CODEC}: the VECTOR type carries it, so every constant of
 * it — these ports, a variable's initial value, a constant node — keeps its width.</p>
 */
final class VectorPorts {

    private VectorPorts() {
    }

    /** A VECTOR input: any width in, editable as a width picker plus components when unwired. */
    static void in(IPortDefinitionContext ctx, String id) {
        ctx.addInputPort(id, KGTypeHandles.VECTOR);
    }

    /** A VECTOR output: whatever width the node's arithmetic produced. */
    static void out(IPortDefinitionContext ctx, String id) {
        ctx.addOutputPort(id, KGTypeHandles.VECTOR);
    }

    /** {@code in → out}: the shape of every component-wise unary operation. */
    static void unary(IPortDefinitionContext ctx) {
        in(ctx, "in");
        out(ctx, "out");
    }

    /** {@code a, b → out}: the shape of every component-wise binary operation. */
    static void binary(IPortDefinitionContext ctx) {
        in(ctx, "a");
        in(ctx, "b");
        out(ctx, "out");
    }

    /** {@code a, b → out:float}: the shape of every reduction over two vectors. */
    static void reduce(IPortDefinitionContext ctx) {
        in(ctx, "a");
        in(ctx, "b");
        ctx.addOutputPort("out", Float.class);
    }

    /**
     * One scalar input per component and {@code out}, all at {@code precision} — the Make nodes. At float
     * the ids, handles and defaults must match what {@code @InputPort float} gives: saved graphs rely on them.
     */
    static void make(IPortDefinitionContext ctx, VectorPrecision precision, String... components) {
        for (String id : components) {
            ctx.addInputPort(id, precision.scalar())
                    .withDisplayName(AnnotatedNode.pinLabel(id))
                    .withDefaultValue(precision.zero());
        }
        ctx.addOutputPort("out", precision.vector(components.length)).withDisplayName(AnnotatedNode.pinLabel("out"));
    }

    static VectorPrecision precision(VectorPrecision value) {
        return value == null ? VectorPrecision.FLOAT : value;
    }

    static boolean anyDouble(Object a, Object b) {
        return Vectors.isDouble(a) || Vectors.isDouble(b);
    }
}
