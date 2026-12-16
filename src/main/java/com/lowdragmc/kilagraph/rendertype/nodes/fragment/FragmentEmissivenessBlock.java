package com.lowdragmc.kilagraph.rendertype.nodes.fragment;

import com.lowdragmc.kilagraph.rendertype.RenderTypeGraph;
import com.lowdragmc.kilagraph.rendertype.compiler.FragmentOutputs;
import com.lowdragmc.kilagraph.rendertype.compiler.ShaderExpr;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.node.NodeAttribute;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.node.UseWithContext;

/**
 * How strongly a lit surface glows under a shader pack, in its base colour: LabPBR has no colour of its own for
 * the glow. Without this block a pack reads the Emission block's brightest channel.
 */
@UseWithContext(FragmentStageNode.class)
@NodeAttribute(name = "rt_fragment_emissiveness", group = "rendertype_fragment", graphTypes = RenderTypeGraph.class)
public class FragmentEmissivenessBlock extends FragmentSurfaceScalarBlock {
    public FragmentEmissivenessBlock() {
        super("emissiveness", 0f);
    }

    @Override
    protected void write(FragmentOutputs out, ShaderExpr value) {
        out.emissiveness = value;
    }

    @Override
    public String glslExample() {
        return "// LabPBR specular alpha; 255 means none\nspecular.a = min(clamp(emissiveness, 0.0, 1.0), 254.0 / 255.0);";
    }
}
