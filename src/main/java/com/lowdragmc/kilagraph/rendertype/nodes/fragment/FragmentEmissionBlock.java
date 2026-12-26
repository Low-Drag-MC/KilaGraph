package com.lowdragmc.kilagraph.rendertype.nodes.fragment;

import net.minecraft.network.chat.Component;
import com.lowdragmc.kilagraph.graph.core.AnnotatedNode;
import com.lowdragmc.kilagraph.rendertype.RenderTypeGraph;
import com.lowdragmc.kilagraph.rendertype.RenderTypeGraphTypes;
import com.lowdragmc.kilagraph.rendertype.compiler.FragmentOutputs;
import com.lowdragmc.kilagraph.rendertype.compiler.IFragmentOutputBlock;
import com.lowdragmc.kilagraph.rendertype.compiler.ShaderBlockNode;
import com.lowdragmc.kilagraph.rendertype.compiler.ShaderCompileContext;
import com.lowdragmc.kilagraph.rendertype.gui.ChoiceConfigurator;
import com.lowdragmc.lowdraglib2.gui.ui.data.Tooltips;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.node.NodeAttribute;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.node.UseWithContext;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.type.TypeHandles;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.definition.IOptionDefinitionContext;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.definition.IPortDefinitionContext;

import java.util.List;

/**
 * What a surface shines with by itself. Under a shader pack that is a glow by default, which the pack makes as bright as
 * it likes; {@link #AS_IS} is for light the author has worked out already, such as a room's own lamps.
 */
@UseWithContext(FragmentStageNode.class)
@NodeAttribute(name = "rt_fragment_emission", group = "rendertype_fragment", graphTypes = RenderTypeGraph.class)
public class FragmentEmissionBlock extends ShaderBlockNode implements IFragmentOutputBlock {
    public static final String OPTION = "under_pack";
    public static final String GLOW = "glow";
    public static final String AS_IS = "as_is";
    private static final List<String> CHOICES = List.of(GLOW, AS_IS);

    @Override
    protected Component getNodeTooltip() {
        return Component.translatable("kg.node.rt_fragment_emission.tooltip");
    }

    @Override
    public void onDefineOptions(IOptionDefinitionContext context) {
        context.addOption(OPTION, TypeHandles.STRING).withDefaultValue(GLOW)
                .withDisplayName(AnnotatedNode.pinLabel(OPTION))
                .withTooltips(Tooltips.of("kg.node.rt_fragment_emission.option.under_pack.tooltip"))
                .withConfigurable((vc, t) -> ChoiceConfigurator.build(vc, CHOICES, FragmentEmissionBlock::label))
                .build();
    }

    @Override
    public void onDefinePorts(IPortDefinitionContext context) {
        super.onDefinePorts(context);
        context.addInputPort("color", RenderTypeGraphTypes.VEC3);
    }

    @Override
    public void emitFragment(ShaderCompileContext ctx, FragmentOutputs out) {
        out.emission = ctx.input("color");
        out.emissionAsIs = AS_IS.equals(ctx.option(OPTION, String.class, GLOW));
    }

    @Override
    public List<String> optionChoices(String optionId) {
        return OPTION.equals(optionId) ? CHOICES : List.of();
    }

    // a translation key: the dropdown translates what it shows
    private static String label(String choice) {
        return "kg.node.rt_fragment_emission.option.under_pack." + choice;
    }

    @Override
    public String glslExample() {
        return "vec3 kg_baseColor = <Base Color>;\nkg_baseColor += color;";
    }
}
