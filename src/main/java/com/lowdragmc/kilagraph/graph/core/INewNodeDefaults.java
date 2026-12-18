package com.lowdragmc.kilagraph.graph.core;

import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.NodeModel;

import java.util.Objects;

/**
 * A node whose newly placed copies start with option values other than the declared defaults.
 *
 * <p>An option's declared default is what a saved graph without that option reads back as, so it has
 * to keep meaning what the node did before the option existed. When that is not what the node should
 * start with today, the node says so here. {@link com.lowdragmc.kilagraph.graph.type.KGGraphModel}
 * calls it once, for a node created in the editor or by code; a node loaded from a save or pasted is
 * never created that way, so it keeps what was saved.</p>
 */
public interface INewNodeDefaults {

    void applyNewNodeDefaults(NodeModel model);

    /** Sets an option and redefines the node, so ports that depend on it follow. */
    static void setOption(NodeModel model, String optionId, Object value) {
        for (var option : model.getNodeOptions()) {
            if (!option.id.equals(optionId)) continue;
            var constant = model.getInputConstantsById().get(option.portModel.getUniqueName());
            if (constant != null && !Objects.equals(value, constant.getValue())) {
                constant.setValue(value);
                model.defineNode();
            }
            return;
        }
    }
}
