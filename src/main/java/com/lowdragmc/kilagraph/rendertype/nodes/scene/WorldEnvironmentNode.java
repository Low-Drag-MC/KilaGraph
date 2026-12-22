package com.lowdragmc.kilagraph.rendertype.nodes.scene;

import com.lowdragmc.kilagraph.rendertype.RenderTypeGraph;
import com.lowdragmc.kilagraph.rendertype.RenderTypeGraphTypes;
import com.lowdragmc.kilagraph.rendertype.ShaderFunctionGraph;
import com.lowdragmc.kilagraph.rendertype.compiler.ShaderCompileContext;
import com.lowdragmc.kilagraph.rendertype.compiler.ShaderExpr;
import com.lowdragmc.kilagraph.rendertype.compiler.ShaderNode;
import com.lowdragmc.kilagraph.rendertype.compiler.WorldValue;
import com.lowdragmc.kilagraph.rendertype.gui.ChoiceConfigurator;
import com.lowdragmc.lowdraglib2.gui.ui.data.Tooltips;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.node.INodeOption;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.node.NodeAttribute;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.type.TypeHandle;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.type.TypeHandles;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.definition.IOptionDefinitionContext;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.definition.IPortDefinitionContext;
import net.minecraft.network.chat.Component;

import java.util.List;

/**
 * Outputs one {@link WorldValue} (the sun's direction, the rain, the time, what the camera is in, ...), picked by the
 * dropdown; the output port has that value's type. Means the same with Minecraft's own renderer and with a shader pack.
 */
@NodeAttribute(name = "rt_world_environment", group = "rendertype_scene", graphTypes = {RenderTypeGraph.class, ShaderFunctionGraph.class})
public class WorldEnvironmentNode extends ShaderNode {

    private static final String OPTION = "value";

    @Override
    protected Component getNodeTooltip() {
        return Component.translatable("kg.node.rt_world_environment.tooltip");
    }

    @Override
    public void onDefineOptions(IOptionDefinitionContext context) {
        context.addOption(OPTION, TypeHandles.STRING).withDefaultValue(WorldValue.SUN_DIRECTION.id())
                .withTooltips(Tooltips.of("kg.node.rt_world_environment.option.value.tooltip"))
                .withConfigurable((vc, t) -> ChoiceConfigurator.build(vc, WorldValue.IDS, WorldEnvironmentNode::label))
                .build();
    }

    @Override
    public void onDefinePorts(IPortDefinitionContext context) {
        context.addOutputPort("out", portType(value()));
    }

    @Override
    public void compile(ShaderCompileContext ctx) {
        WorldValue value = value();
        ctx.output("out", new ShaderExpr(ctx.useBuiltinUniform(value.uniform(), value.type()), value.type()));
    }

    private WorldValue value() {
        INodeOption option = getNodeOptionById(OPTION);
        Object raw = option == null ? null : option.tryGetValue(Object.class).result().orElse(null);
        return WorldValue.byId(raw instanceof String s ? s : null);
    }

    private static TypeHandle portType(WorldValue value) {
        return switch (value.type()) {
            case INT -> TypeHandles.INT;
            case VEC2 -> RenderTypeGraphTypes.VEC2;
            case VEC3 -> RenderTypeGraphTypes.VEC3;
            default -> TypeHandles.FLOAT;
        };
    }

    // a translation key: the dropdown translates what it shows
    private static String label(String id) {
        return "kg.node.rt_world_environment.option.value." + id;
    }

    @Override
    protected String previewOutputPortId() {
        return "out";
    }

    @Override
    public List<String> optionChoices(String optionId) {
        return OPTION.equals(optionId) ? WorldValue.IDS : List.of();
    }

    @Override
    public String glslExample() {
        return """
                uniform vec3 kg_World_sunDirection;
                out = kg_World_sunDirection;""";
    }
}
