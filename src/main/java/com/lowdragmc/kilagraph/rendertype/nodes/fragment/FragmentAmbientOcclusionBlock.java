package com.lowdragmc.kilagraph.rendertype.nodes.fragment;

import com.lowdragmc.kilagraph.rendertype.RenderTypeGraph;
import com.lowdragmc.kilagraph.rendertype.compiler.FragmentOutputs;
import com.lowdragmc.kilagraph.rendertype.compiler.ShaderExpr;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.node.NodeAttribute;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.node.UseWithContext;

/** How much ambient light reaches a lit surface: 1 all of it, 0 none. */
@UseWithContext(FragmentStageNode.class)
@NodeAttribute(name = "rt_fragment_ao", group = "rendertype_fragment", graphTypes = RenderTypeGraph.class)
public class FragmentAmbientOcclusionBlock extends FragmentSurfaceScalarBlock {
    public FragmentAmbientOcclusionBlock() {
        super("ao", 1f);
    }

    @Override
    protected void write(FragmentOutputs out, ShaderExpr value) {
        out.ao = value;
    }

    @Override
    public String glslExample() {
        return "// LabPBR normal blue\nnormal.b = clamp(ao, 0.0, 1.0);";
    }
}
