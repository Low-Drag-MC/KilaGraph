package com.lowdragmc.kilagraph.rendertype.nodes.logic;

import com.lowdragmc.kilagraph.rendertype.RenderTypeGraph;
import com.lowdragmc.kilagraph.rendertype.RenderTypeGraphTypes;
import com.lowdragmc.kilagraph.rendertype.ShaderFunctionGraph;
import com.lowdragmc.kilagraph.rendertype.compiler.ShaderCompileContext;
import com.lowdragmc.kilagraph.rendertype.compiler.ShaderNode;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.node.NodeAttribute;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.definition.IPortDefinitionContext;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

/**
 * Picks one input per render environment when the graph is compiled: {@code vanilla} for Minecraft's own
 * renderer, {@code shaderPack} for the program built from a shader pack. Only the picked input is compiled,
 * so the other side costs nothing and may use things its environment lacks.
 *
 * @implNote UE's ShadingPathSwitch: a compile-time switch per rendering path, not a runtime bool, so there
 * is deliberately no "which pack" input either.
 */
@NodeAttribute(name = "rt_render_environment_switch", group = "rendertype_logic", graphTypes = {RenderTypeGraph.class, ShaderFunctionGraph.class})
public class RenderEnvironmentSwitchNode extends ShaderNode {

    @Override
    protected @Nullable Component getNodeTooltip() {
        return Component.translatable("kg.node.rt_render_environment_switch.tooltip");
    }

    @Override
    public void onDefinePorts(IPortDefinitionContext context) {
        context.addInputPort("vanilla", RenderTypeGraphTypes.DYNAMIC);
        context.addInputPort("shaderPack", RenderTypeGraphTypes.DYNAMIC);
        context.addOutputPort("out", RenderTypeGraphTypes.DYNAMIC);
    }

    @Override
    public void compile(ShaderCompileContext ctx) {
        ctx.output("out", ctx.inputDynamic(ctx.isShaderPackEnvironment() ? "shaderPack" : "vanilla"));
    }

    @Override
    protected String previewOutputPortId() {
        return "out";
    }

    @Override
    public String glslExample() {
        return """
                // picked when the graph is compiled
                out = vanilla;     // vanilla renderer
                out = shaderPack;  // shader pack""";
    }
}
