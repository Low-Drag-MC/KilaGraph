package com.lowdragmc.kilagraph.rendertype.nodes.fragment;

import com.lowdragmc.kilagraph.rendertype.RenderTypeGraph;
import com.lowdragmc.kilagraph.rendertype.compiler.FragmentOutputs;
import com.lowdragmc.kilagraph.rendertype.compiler.ShaderExpr;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.node.NodeAttribute;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.node.UseWithContext;

/** How much water a lit surface soaks up: 0 none, 1 all it can. */
@UseWithContext(FragmentStageNode.class)
@NodeAttribute(name = "rt_fragment_porosity", group = "rendertype_fragment", graphTypes = RenderTypeGraph.class)
public class FragmentPorosityBlock extends FragmentSurfaceScalarBlock {
    public FragmentPorosityBlock() {
        super("porosity", 0f);
    }

    @Override
    protected void write(FragmentOutputs out, ShaderExpr value) {
        out.porosity = value;
    }

    @Override
    public String glslExample() {
        return "// LabPBR specular blue, its lower quarter\nspecular.b = clamp(porosity, 0.0, 1.0) * 64.0 / 255.0;";
    }
}
