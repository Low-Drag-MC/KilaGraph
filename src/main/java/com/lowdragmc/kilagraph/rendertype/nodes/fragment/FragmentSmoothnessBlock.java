package com.lowdragmc.kilagraph.rendertype.nodes.fragment;

import com.lowdragmc.kilagraph.rendertype.RenderTypeGraph;
import com.lowdragmc.kilagraph.rendertype.compiler.FragmentOutputs;
import com.lowdragmc.kilagraph.rendertype.compiler.ShaderExpr;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.node.NodeAttribute;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.node.UseWithContext;

/** A lit surface's perceptual smoothness, 0 rough to 1 mirror-like. */
@UseWithContext(FragmentStageNode.class)
@NodeAttribute(name = "rt_fragment_smoothness", group = "rendertype_fragment", graphTypes = RenderTypeGraph.class)
public class FragmentSmoothnessBlock extends FragmentSurfaceScalarBlock {
    public FragmentSmoothnessBlock() {
        super("smoothness", 0f);
    }

    @Override
    protected void write(FragmentOutputs out, ShaderExpr value) {
        out.smoothness = value;
    }

    @Override
    public String glslExample() {
        return "// LabPBR specular red\nspecular.r = clamp(smoothness, 0.0, 1.0);";
    }
}
