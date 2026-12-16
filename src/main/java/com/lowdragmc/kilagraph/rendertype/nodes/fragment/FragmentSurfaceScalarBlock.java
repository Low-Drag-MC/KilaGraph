package com.lowdragmc.kilagraph.rendertype.nodes.fragment;

import com.lowdragmc.kilagraph.rendertype.compiler.FragmentOutputs;
import com.lowdragmc.kilagraph.rendertype.compiler.ILitSurfaceBlock;
import com.lowdragmc.kilagraph.rendertype.compiler.ShaderBlockNode;
import com.lowdragmc.kilagraph.rendertype.compiler.ShaderCompileContext;
import com.lowdragmc.kilagraph.rendertype.compiler.ShaderExpr;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.type.TypeHandles;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.definition.IPortDefinitionContext;

/** A lit surface's single-float output: one input port, its default what the surface reads with the port left alone. */
abstract class FragmentSurfaceScalarBlock extends ShaderBlockNode implements ILitSurfaceBlock {
    private final String port;
    private final float defaultValue;

    FragmentSurfaceScalarBlock(String port, float defaultValue) {
        this.port = port;
        this.defaultValue = defaultValue;
    }

    @Override
    public void onDefinePorts(IPortDefinitionContext context) {
        super.onDefinePorts(context);
        context.addInputPort(port, TypeHandles.FLOAT).withDefaultValue(defaultValue);
    }

    @Override
    public void emitFragment(ShaderCompileContext ctx, FragmentOutputs out) {
        write(out, ctx.input(port));
    }

    protected abstract void write(FragmentOutputs out, ShaderExpr value);
}
