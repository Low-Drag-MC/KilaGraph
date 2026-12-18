package com.lowdragmc.kilagraph.rendertype.nodes.input;

import com.lowdragmc.lowdraglib2.gui.ui.data.Tooltips;
import net.minecraft.network.chat.Component;
import com.lowdragmc.kilagraph.rendertype.RenderTypeGraph;
import com.lowdragmc.kilagraph.rendertype.RenderTypeGraphTypes;
import com.lowdragmc.kilagraph.rendertype.ShaderFunctionGraph;
import com.lowdragmc.kilagraph.rendertype.compiler.GlslType;
import com.lowdragmc.kilagraph.rendertype.compiler.ShaderCompileContext;
import com.lowdragmc.kilagraph.rendertype.compiler.ShaderExpr;
import com.lowdragmc.kilagraph.rendertype.compiler.ShaderNode;
import com.lowdragmc.kilagraph.rendertype.gui.ChoiceConfigurator;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.node.INodeOption;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.node.NodeAttribute;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.type.TypeHandles;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.definition.IOptionDefinitionContext;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.definition.IPortDefinitionContext;

import java.util.List;

/**
 * Unity's Position node: the mesh's surface position (vec3) in the space chosen by the dropdown. Stage-agnostic
 * ({@link com.lowdragmc.kilagraph.rendertype.compiler.StageAffinity#ANY}) — in the vertex shader it reads the
 * raw {@code Position + ModelOffset}; in the fragment shader the interpolated {@code kg_modelPos} varying (both
 * via {@link ShaderCompileContext#meshPosition()}).
 *
 * <p>Spaces: <b>object</b> (per-draw model space), <b>view</b> (eye space, {@code ModelViewMat · pos}),
 * <b>world</b> (absolute world — the view point un-rotated by {@code IViewMat} plus the camera world position,
 * matching {@link com.lowdragmc.kilagraph.rendertype.nodes.math.vector.TransformNode}'s object→world),
 * <b>tangent</b> (the object position projected onto the surface's tangent basis — see
 * {@link ShaderCompileContext#tangentBasis(String)}, which derives that basis because Minecraft carries no
 * per-vertex tangent), <b>camera_relative</b> (world axes with the camera at the origin — world minus the camera
 * position, which stays exact far from the origin where absolute world has no fractional bits left; doc 91
 * §13.3). Unity's Absolute-World isn't offered — "world" here is already absolute. The per-node
 * preview has no real vertex stage, so it shows the preview mesh's
 * forwarded object position ({@code vPos}) for every space (the preview camera's degenerate matrices make the
 * world/view transforms meaningless — like {@code meshNormal}'s preview).</p>
 *
 * <p>New spaces are appended: a saved choice is the string, so the existing ones keep their meaning and an
 * older KilaGraph reading {@code camera_relative} falls back to world.</p>
 */
@NodeAttribute(name = "rt_position", group = "rendertype_input", graphTypes = {RenderTypeGraph.class, ShaderFunctionGraph.class})
public class PositionNode extends ShaderNode {
    @Override
    protected Component getNodeTooltip() {
        return Component.translatable("kg.node.rt_position.tooltip");
    }

    private static final List<String> SPACES = List.of("object", "world", "view", "tangent", "camera_relative");

    @Override
    public void onDefineOptions(IOptionDefinitionContext context) {
        context.addOption("space", TypeHandles.STRING).withDefaultValue("world")
                .withTooltips(Tooltips.of("kg.node.rt_position.option.space.tooltip"))
                .withConfigurable((vc, t) -> ChoiceConfigurator.build(vc, SPACES, PositionNode::label)).build();
    }

    @Override
    public void onDefinePorts(IPortDefinitionContext context) {
        context.addOutputPort("out", RenderTypeGraphTypes.VEC3);
    }

    @Override
    public void compile(ShaderCompileContext ctx) {
        String space = choice("space", "world", SPACES);
        // No real vertex stage in the per-node preview: show the forwarded object position for every space.
        if (ctx.isPreview()) {
            ctx.output("out", new ShaderExpr("vPos", GlslType.VEC3));
            return;
        }
        // The render pipeline owns the coordinate spaces (see ShaderGraphCompiler's *SpacePosition seams):
        // the vertex input is not necessarily object space (e.g. a subclass whose vertices are already world,
        // and whose object->world is not a matrix). This node just dispatches to the chosen space.
        ShaderExpr out = switch (space) {
            case "object" -> ctx.objectSpacePosition();
            case "view" -> ctx.viewSpacePosition();
            // The basis is derived in object space, so project the object position onto it.
            case "tangent" -> ctx.spaceToTangent("object", ctx.objectSpacePosition());
            case "camera_relative" -> ctx.cameraRelativeWorldPosition();
            default /* world */ -> ctx.worldSpacePosition();
        };
        ctx.output("out", out);
    }

    @Override
    protected String previewOutputPortId() {
        return "out";
    }

    @Override
    public List<String> optionChoices(String optionId) {
        return "space".equals(optionId) ? SPACES : List.of();
    }

    @Override
    public String glslExample() {
        return """
                // object
                out = Position;
                // view
                out = (ModelViewMat * vec4(pos, 1.0)).xyz;
                // world
                out = mat3(IViewMat) * viewPos
                    + cameraWorldPos;
                // tangent
                out = vec3(dot(pos, T), dot(pos, B),
                           dot(pos, N));
                // world (camera relative)
                out = (IViewMat * vec4(viewPos, 1.0)).xyz;""";
    }

    private static String label(String space) {
        return switch (space) {
            case "object" -> "Object";
            case "view" -> "View";
            case "tangent" -> "Tangent";
            case "camera_relative" -> "World (Camera Relative)";
            default -> "World";
        };
    }

    private String choice(String id, String def, List<String> valid) {
        INodeOption opt = getNodeOptionById(id);
        Object raw = opt == null ? null : opt.tryGetValue(Object.class).result().orElse(null);
        return raw instanceof String s && valid.contains(s) ? s : def;
    }
}
