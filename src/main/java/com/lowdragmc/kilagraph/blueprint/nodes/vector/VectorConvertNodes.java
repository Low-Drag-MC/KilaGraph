package com.lowdragmc.kilagraph.blueprint.nodes.vector;

import com.lowdragmc.kilagraph.blueprint.BlueprintGraph;
import com.lowdragmc.kilagraph.graph.core.AnnotatedNode;
import com.lowdragmc.kilagraph.graph.core.Option;
import com.lowdragmc.kilagraph.graph.exec.EvalContext;
import com.lowdragmc.kilagraph.graph.type.VectorPrecision;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.node.NodeAttribute;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.definition.IPortDefinitionContext;
import org.joml.Vector2d;
import org.joml.Vector2f;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.joml.Vector4d;
import org.joml.Vector4f;

import java.util.List;

import static com.lowdragmc.kilagraph.graph.type.Vectors.at;
import static com.lowdragmc.kilagraph.graph.type.Vectors.components;
import static com.lowdragmc.kilagraph.graph.type.Vectors.componentsD;

/**
 * A vector of any width and either precision, as one exact width at the precision the node's option
 * names. Float by default, which is all these nodes did before the option existed.
 */
public final class VectorConvertNodes {
    private static final String GROUP = "vector";

    private VectorConvertNodes() {
    }

    public abstract static class ConvertBase extends AnnotatedNode {
        @Option(display = VectorPrecision.DISPLAY) public VectorPrecision precision = VectorPrecision.FLOAT;

        abstract int width();

        /** Whether the node pads a narrower input with a {@code fill} value. */
        boolean hasFill() {
            return true;
        }

        @Override
        protected void onDefineDynamicPorts(IPortDefinitionContext ctx) {
            VectorPrecision p = VectorPorts.precision(optionValue(VectorPrecision.OPTION, VectorPrecision.class, precision));
            VectorPorts.in(ctx, "in");
            if (hasFill()) ctx.addInputPort("fill", p.scalar()).withDefaultValue(p.zero());
            ctx.addOutputPort("out", p.vector(width()));
        }

        static boolean doublePrecision(EvalContext ctx) {
            return ctx.getOption(VectorPrecision.OPTION, VectorPrecision.class, VectorPrecision.FLOAT)
                    == VectorPrecision.DOUBLE;
        }

        @Override
        public List<String> optionChoices(String optionId) {
            return VectorPrecision.OPTION.equals(optionId) ? VectorPrecision.CHOICES : List.of();
        }
    }

    @NodeAttribute(name = "vector_to_vec2", group = GROUP, graphTypes = BlueprintGraph.class)
    public static class ToVec2 extends ConvertBase {
        @Override
        int width() {
            return 2;
        }

        @Override
        boolean hasFill() {
            return false;
        }

        @Override
        public void evaluate(EvalContext ctx) {
            if (doublePrecision(ctx)) {
                double[] v = componentsD(ctx.getInputRaw("in"));
                ctx.setOutput("out", (Object) new Vector2d(at(v, 0), at(v, 1)));
                return;
            }
            float[] v = components(ctx.getInputRaw("in"));
            ctx.setOutput("out", (Object) new Vector2f(at(v, 0), at(v, 1)));
        }
    }

    @NodeAttribute(name = "vector_to_vec3", group = GROUP, graphTypes = BlueprintGraph.class)
    public static class ToVec3 extends ConvertBase {
        @Override
        int width() {
            return 3;
        }

        @Override
        public void evaluate(EvalContext ctx) {
            if (doublePrecision(ctx)) {
                double[] v = componentsD(ctx.getInputRaw("in"));
                double fill = ctx.getDouble("fill", 0d);
                ctx.setOutput("out", (Object) new Vector3d(
                        orFill(v, 0, fill), orFill(v, 1, fill), orFill(v, 2, fill)));
                return;
            }
            float[] v = components(ctx.getInputRaw("in"));
            float fill = ctx.getFloat("fill", 0f);
            ctx.setOutput("out", (Object) new Vector3f(
                    orFill(v, 0, fill), orFill(v, 1, fill), orFill(v, 2, fill)));
        }
    }

    @NodeAttribute(name = "vector_to_vec4", group = GROUP, graphTypes = BlueprintGraph.class)
    public static class ToVec4 extends ConvertBase {
        @Override
        int width() {
            return 4;
        }

        @Override
        public void evaluate(EvalContext ctx) {
            if (doublePrecision(ctx)) {
                double[] v = componentsD(ctx.getInputRaw("in"));
                double fill = ctx.getDouble("fill", 0d);
                ctx.setOutput("out", (Object) new Vector4d(
                        orFill(v, 0, fill), orFill(v, 1, fill), orFill(v, 2, fill), orFill(v, 3, fill)));
                return;
            }
            float[] v = components(ctx.getInputRaw("in"));
            float fill = ctx.getFloat("fill", 0f);
            ctx.setOutput("out", (Object) new Vector4f(
                    orFill(v, 0, fill), orFill(v, 1, fill), orFill(v, 2, fill), orFill(v, 3, fill)));
        }
    }

    private static float orFill(float[] v, int index, float fill) {
        return index < v.length ? v[index] : fill;
    }

    private static double orFill(double[] v, int index, double fill) {
        return index < v.length ? v[index] : fill;
    }
}
