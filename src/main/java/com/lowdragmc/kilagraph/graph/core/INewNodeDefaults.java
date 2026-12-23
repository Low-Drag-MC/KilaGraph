package com.lowdragmc.kilagraph.graph.core;

import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.NodeModel;

import java.util.Objects;

/**
 * A node whose newly placed copies start with option values other than the declared defaults.
 *
 * <p>A declared default is also what a graph saved before the option existed reads back as, so it
 * cannot change. {@link com.lowdragmc.kilagraph.graph.type.KGGraphModel} calls this once for a node that
 * is created, never for one that is loaded or pasted.</p>
 */
public interface INewNodeDefaults {

    void applyNewNodeDefaults(NodeModel model);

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
