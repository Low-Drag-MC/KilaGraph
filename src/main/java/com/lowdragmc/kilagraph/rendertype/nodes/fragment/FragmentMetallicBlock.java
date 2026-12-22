package com.lowdragmc.kilagraph.rendertype.nodes.fragment;

import com.lowdragmc.kilagraph.rendertype.RenderTypeGraph;
import com.lowdragmc.kilagraph.rendertype.compiler.FragmentOutputs;
import com.lowdragmc.kilagraph.rendertype.compiler.ShaderExpr;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.node.NodeAttribute;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.node.UseWithContext;

/** Whether a lit surface is a metal: 0 or 1, as LabPBR carries only the two. */
@UseWithContext(FragmentStageNode.class)
@NodeAttribute(name = "rt_fragment_metallic", group = "rendertype_fragment", graphTypes = RenderTypeGraph.class)
public class FragmentMetallicBlock extends FragmentSurfaceScalarBlock {
    public FragmentMetallicBlock() {
        super("metallic", 0f);
    }

    @Override
    protected void write(FragmentOutputs out, ShaderExpr value) {
        out.metallic = value;
    }

    @Override
    public String glslExample() {
        return "// LabPBR specular green: a metal or not\nspecular.g = metallic >= 0.5 ? 1.0 : min(smoothness, 0.04);";
    }
}
