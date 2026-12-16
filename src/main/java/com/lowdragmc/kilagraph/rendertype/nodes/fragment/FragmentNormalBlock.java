package com.lowdragmc.kilagraph.rendertype.nodes.fragment;

import com.lowdragmc.kilagraph.rendertype.RenderTypeGraph;
import com.lowdragmc.kilagraph.rendertype.RenderTypeGraphTypes;
import com.lowdragmc.kilagraph.rendertype.compiler.FragmentOutputs;
import com.lowdragmc.kilagraph.rendertype.compiler.ILitSurfaceBlock;
import com.lowdragmc.kilagraph.rendertype.compiler.ShaderBlockNode;
import com.lowdragmc.kilagraph.rendertype.compiler.ShaderCompileContext;
import com.lowdragmc.kilagraph.rendertype.gui.ChoiceConfigurator;
import com.lowdragmc.lowdraglib2.gui.ui.data.Tooltips;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.node.NodeAttribute;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.node.UseWithContext;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.type.TypeHandles;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.definition.IOptionDefinitionContext;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.definition.IPortDefinitionContext;
import org.joml.Vector3f;

import java.util.List;

/**
 * A lit surface's normal, in the space the dropdown names: tangent (a normal map's own space, the default),
 * object or world. Whatever lights the surface turns it into the space it needs.
 */
@UseWithContext(FragmentStageNode.class)
@NodeAttribute(name = "rt_fragment_normal", group = "rendertype_fragment", graphTypes = RenderTypeGraph.class)
public class FragmentNormalBlock extends ShaderBlockNode implements ILitSurfaceBlock {
    private static final List<String> SPACES =
            List.of(FragmentOutputs.NORMAL_TANGENT, FragmentOutputs.NORMAL_OBJECT, FragmentOutputs.NORMAL_WORLD);

    @Override
    public void onDefineOptions(IOptionDefinitionContext context) {
        context.addOption("space", TypeHandles.STRING).withDefaultValue(FragmentOutputs.NORMAL_TANGENT)
                .withTooltips(Tooltips.of("kg.node.rt_fragment_normal.option.space.tooltip"))
                .withConfigurable((vc, t) -> ChoiceConfigurator.build(vc, SPACES, FragmentNormalBlock::label))
                .build();
    }

    @Override
    public void onDefinePorts(IPortDefinitionContext context) {
        super.onDefinePorts(context);
        context.addInputPort("normal", RenderTypeGraphTypes.VEC3).withDefaultValue(new Vector3f(0f, 0f, 1f));
    }

    @Override
    public void emitFragment(ShaderCompileContext ctx, FragmentOutputs out) {
        String space = ctx.option("space", String.class, FragmentOutputs.NORMAL_TANGENT);
        out.normalSpace = SPACES.contains(space) ? space : FragmentOutputs.NORMAL_TANGENT;
        out.normal = ctx.input("normal");
    }

    @Override
    public List<String> optionChoices(String optionId) {
        return "space".equals(optionId) ? SPACES : List.of();
    }

    @Override
    public String glslExample() {
        return """
                // no shader pack: lights the color
                vec3 n = normalize(toWorld(normal));
                // shader pack: LabPBR normal red / green
                vec3 t = normalize(toTangent(normal));
                normal.rg = t.xy * 0.5 + 0.5;""";
    }

    private static String label(String space) {
        return switch (space) {
            case FragmentOutputs.NORMAL_OBJECT -> "Object";
            case FragmentOutputs.NORMAL_WORLD -> "World";
            default -> "Tangent";
        };
    }
}
