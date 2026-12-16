package com.lowdragmc.kilagraph.rendertype.nodes.fragment;

import com.lowdragmc.kilagraph.rendertype.RenderTypeGraph;
import com.lowdragmc.kilagraph.rendertype.compiler.FragmentOutputs;
import com.lowdragmc.kilagraph.rendertype.compiler.ShaderExpr;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.node.NodeAttribute;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.node.UseWithContext;

/** A lit surface's parallax height: 0 the deepest point, 1 the surface itself. */
@UseWithContext(FragmentStageNode.class)
@NodeAttribute(name = "rt_fragment_height", group = "rendertype_fragment", graphTypes = RenderTypeGraph.class)
public class FragmentHeightBlock extends FragmentSurfaceScalarBlock {
    public FragmentHeightBlock() {
        super("height", 1f);
    }

    @Override
    protected void write(FragmentOutputs out, ShaderExpr value) {
        out.height = value;
    }

    @Override
    public String glslExample() {
        return "// LabPBR normal alpha\nnormal.a = clamp(height, 0.0, 1.0);";
    }
}
