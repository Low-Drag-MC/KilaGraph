package com.lowdragmc.kilagraph.rendertype.nodes.fragment;

import com.lowdragmc.kilagraph.graph.core.AnnotatedNode;
import com.lowdragmc.kilagraph.rendertype.RenderTypeGraph;
import com.lowdragmc.kilagraph.rendertype.RenderTypeGraphTypes;
import com.lowdragmc.kilagraph.rendertype.compiler.FragmentOutputs;
import com.lowdragmc.kilagraph.rendertype.compiler.IFragmentOutputBlock;
import com.lowdragmc.kilagraph.rendertype.compiler.ILitSurfaceBlock;
import com.lowdragmc.kilagraph.rendertype.compiler.ShaderBlockNode;
import com.lowdragmc.kilagraph.rendertype.compiler.ShaderCompileContext;
import com.lowdragmc.kilagraph.rendertype.compiler.ShaderGraphCompiler;
import com.lowdragmc.kilagraph.rendertype.gui.ChoiceConfigurator;
import com.lowdragmc.lowdraglib2.gui.ui.data.Tooltips;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.node.INodeOption;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.node.NodeAttribute;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.node.UseWithContext;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.type.TypeHandles;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.BlockNodeModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.ContextNodeModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.ICustomNodeModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.definition.IOptionDefinitionContext;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.definition.IPortDefinitionContext;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector2f;

import java.util.List;

/**
 * Moves what is seen through the surface, without the graph reading the scene. Only {@link
 * ShaderGraphCompiler#compileRefraction()} compiles it, into a program of its own whose output a host bends the
 * finished picture by; the surface's programs are the same with and without it.
 *
 * <p>Not an {@link ILitSurfaceBlock}: an unlit graph refracts too.</p>
 */
@UseWithContext(FragmentStageNode.class)
@NodeAttribute(name = "rt_fragment_refraction", group = "rendertype_fragment", graphTypes = RenderTypeGraph.class)
public class FragmentRefractionBlock extends ShaderBlockNode implements IFragmentOutputBlock {
    private static final String OPTION = "mode";
    private static final List<String> MODES = List.of(FragmentOutputs.REFRACTION_OFFSET_2D,
            FragmentOutputs.REFRACTION_IOR, FragmentOutputs.REFRACTION_PIXEL_NORMAL);

    /** The Refraction block of a fragment stage, null without one; the last wins, as with every fragment block. */
    @Nullable
    public static FragmentRefractionBlock of(ContextNodeModel fragmentStage) {
        FragmentRefractionBlock last = null;
        for (BlockNodeModel block : fragmentStage.getBlocks()) {
            if (block instanceof ICustomNodeModel custom && custom.getNode() instanceof FragmentRefractionBlock found) {
                last = found;
            }
        }
        return last;
    }

    @Override
    public void onDefineOptions(IOptionDefinitionContext context) {
        context.addOption(OPTION, TypeHandles.STRING).withDefaultValue(FragmentOutputs.REFRACTION_OFFSET_2D)
                .withTooltips(Tooltips.of("kg.node.rt_fragment_refraction.option.mode.tooltip"))
                .withConfigurable((vc, t) -> ChoiceConfigurator.build(vc, MODES, FragmentRefractionBlock::label))
                .build();
    }

    @Override
    public void onDefinePorts(IPortDefinitionContext context) {
        super.onDefinePorts(context);
        String value = valuePort();
        if (mode().equals(FragmentOutputs.REFRACTION_OFFSET_2D)) {
            context.addInputPort(value, RenderTypeGraphTypes.VEC2).withDefaultValue(new Vector2f())
                    .withDisplayName(AnnotatedNode.pinLabel(value));
        } else {
            context.addInputPort(value, TypeHandles.FLOAT).withDefaultValue(1f)
                    .withDisplayName(AnnotatedNode.pinLabel(value));
        }
        context.addInputPort("depthBias", TypeHandles.FLOAT)
                .withDisplayName(AnnotatedNode.pinLabel("depthBias"));
    }

    @Override
    public void emitFragment(ShaderCompileContext ctx, FragmentOutputs out) {
        out.refractionMode = mode();
        out.refraction = ctx.input(valuePort());
        out.refractionDepthBias = ctx.input("depthBias");
    }

    /** Whether the mode bends by the surface's normal, which the Normal block then drives in an unlit graph too. */
    public boolean readsNormal() {
        return !mode().equals(FragmentOutputs.REFRACTION_OFFSET_2D);
    }

    private String mode() {
        INodeOption option = getNodeOptionById(OPTION);
        Object raw = option == null ? null : option.tryGetValue(Object.class).result().orElse(null);
        return raw instanceof String s && MODES.contains(s) ? s : FragmentOutputs.REFRACTION_OFFSET_2D;
    }

    private String valuePort() {
        return switch (mode()) {
            case FragmentOutputs.REFRACTION_IOR -> "ior";
            case FragmentOutputs.REFRACTION_PIXEL_NORMAL -> "strength";
            default -> "offset";
        };
    }

    // a translation key: the dropdown translates what it shows
    private static String label(String mode) {
        return "kg.node.rt_fragment_refraction.option.mode." + mode;
    }

    @Override
    public List<String> optionChoices(String optionId) {
        return OPTION.equals(optionId) ? MODES : List.of();
    }

    @Override
    public String glslExample() {
        return """
                // a program of its own, drawn over the same mesh
                vec2 push = offset * ProjMat[1][1] * 0.70020754;
                fragColor = vec4(push, depthBias, eyeDepth + depthBias);
                // then the finished picture is read push away""";
    }
}
