package com.lowdragmc.kilagraph.rendertype.nodes.fragment;

import com.lowdragmc.kilagraph.rendertype.RenderTypeGraph;
import com.lowdragmc.kilagraph.rendertype.compiler.FragmentOutputs;
import com.lowdragmc.kilagraph.rendertype.compiler.ShaderExpr;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.node.NodeAttribute;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.node.UseWithContext;

/** How much light passes into a lit surface and scatters inside it: 0 none, 1 the most. */
@UseWithContext(FragmentStageNode.class)
@NodeAttribute(name = "rt_fragment_sss", group = "rendertype_fragment", graphTypes = RenderTypeGraph.class)
public class FragmentSubsurfaceBlock extends FragmentSurfaceScalarBlock {
    public FragmentSubsurfaceBlock() {
        super("sss", 0f);
    }

    @Override
    protected void write(FragmentOutputs out, ShaderExpr value) {
        out.sss = value;
    }

    @Override
    public String glslExample() {
        return "// LabPBR specular blue, above porosity's range\n"
                + "specular.b = sss > 0.0 ? (65.0 + clamp(sss, 0.0, 1.0) * 190.0) / 255.0 : porosity;";
    }
}
