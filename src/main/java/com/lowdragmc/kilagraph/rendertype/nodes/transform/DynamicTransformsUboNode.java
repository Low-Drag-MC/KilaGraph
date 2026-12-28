package com.lowdragmc.kilagraph.rendertype.nodes.transform;

import net.minecraft.network.chat.Component;
import com.lowdragmc.kilagraph.rendertype.RenderTypeGraph;
import com.lowdragmc.kilagraph.rendertype.ShaderFunctionGraph;
import com.lowdragmc.kilagraph.rendertype.RenderTypeGraphTypes;
import com.lowdragmc.kilagraph.rendertype.compiler.GlslType;
import com.lowdragmc.kilagraph.rendertype.compiler.ShaderCompileContext;
import com.lowdragmc.kilagraph.rendertype.compiler.ShaderNode;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.node.NodeAttribute;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.definition.IPortDefinitionContext;

@NodeAttribute(name = "rt_dynamic_transforms_ubo", group = "rendertype_transform", graphTypes = {RenderTypeGraph.class, ShaderFunctionGraph.class})
public class DynamicTransformsUboNode extends ShaderNode {
    @Override
    protected Component getNodeTooltip() {
        return Component.translatable("kg.node.rt_dynamic_transforms_ubo.tooltip");
    }

    @Override
    public void onDefinePorts(IPortDefinitionContext context) {
        context.addOutputPort("ModelViewMat", RenderTypeGraphTypes.MAT4);
        context.addOutputPort("ColorModulator", RenderTypeGraphTypes.VEC4);
        context.addOutputPort("ModelOffset", RenderTypeGraphTypes.VEC3);
        context.addOutputPort("TextureMat", RenderTypeGraphTypes.MAT4);
    }

    @Override
    public void compile(ShaderCompileContext ctx) {
        // 1.21.1: these are individual uniforms (no dynamictransforms.glsl UBO). ModelViewMat/ColorModulator/
        // TextureMat are auto-set by ShaderInstance.setDefaultUniforms; ModelOffset by KGBuiltinUniforms (0).
        ctx.outputBuiltin("ModelViewMat", "ModelViewMat", GlslType.MAT4);
        ctx.outputBuiltin("ColorModulator", "ColorModulator", GlslType.VEC4);
        ctx.outputBuiltin("ModelOffset", "ModelOffset", GlslType.VEC3);
        ctx.outputBuiltin("TextureMat", "TextureMat", GlslType.MAT4);
    }
}
