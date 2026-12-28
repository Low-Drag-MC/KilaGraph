package com.lowdragmc.kilagraph.rendertype.nodes.scene;

import net.minecraft.network.chat.Component;
import com.lowdragmc.kilagraph.rendertype.RenderTypeGraph;
import com.lowdragmc.kilagraph.rendertype.ShaderFunctionGraph;
import com.lowdragmc.kilagraph.rendertype.RenderTypeGraphTypes;
import com.lowdragmc.kilagraph.rendertype.compiler.GlslType;
import com.lowdragmc.kilagraph.rendertype.compiler.ShaderCompileContext;
import com.lowdragmc.kilagraph.rendertype.compiler.ShaderExpr;
import com.lowdragmc.kilagraph.rendertype.compiler.ShaderNode;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.node.NodeAttribute;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.type.TypeHandles;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.definition.IPortDefinitionContext;

@NodeAttribute(name = "rt_globals_ubo", group = "rendertype_scene", graphTypes = {RenderTypeGraph.class, ShaderFunctionGraph.class})
public class GlobalsUboNode extends ShaderNode {
    @Override
    protected Component getNodeTooltip() {
        return Component.translatable("kg.node.rt_globals_ubo.tooltip");
    }

    @Override
    public void onDefinePorts(IPortDefinitionContext context) {
        context.addOutputPort("CameraBlockPos", RenderTypeGraphTypes.VEC3);
        context.addOutputPort("CameraOffset", RenderTypeGraphTypes.VEC3);
        context.addOutputPort("ScreenSize", RenderTypeGraphTypes.VEC2);
        context.addOutputPort("GlintAlpha", TypeHandles.FLOAT);
        context.addOutputPort("GameTime", TypeHandles.FLOAT);
        context.addOutputPort("MenuBlurRadius", TypeHandles.INT);
        context.addOutputPort("UseRgss", TypeHandles.INT);
    }

    @Override
    public void compile(ShaderCompileContext ctx) {
        // 1.21.1 has no globals.glsl. ScreenSize/GlintAlpha/GameTime are individual vanilla uniforms
        // (setDefaultUniforms); the camera world position is our KG-managed precision-split pair
        // (kg_CameraBlockPos + kg_CameraOffset), bound from the double camera position by KGBuiltinUniforms —
        // matching the modern Globals UBO's split. MenuBlurRadius/UseRgss: no 1.21.1 source.
        ctx.outputBuiltin("CameraBlockPos", "kg_CameraBlockPos", GlslType.VEC3);
        ctx.outputBuiltin("CameraOffset", "kg_CameraOffset", GlslType.VEC3);
        ctx.outputBuiltin("ScreenSize", "ScreenSize", GlslType.VEC2);
        ctx.outputBuiltin("GlintAlpha", "GlintAlpha", GlslType.FLOAT);
        ctx.outputBuiltin("GameTime", "GameTime", GlslType.FLOAT);
        ctx.output("MenuBlurRadius", new ShaderExpr("0", GlslType.INT));
        ctx.output("UseRgss", new ShaderExpr("0", GlslType.INT));
    }
}
