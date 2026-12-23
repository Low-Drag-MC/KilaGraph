package com.lowdragmc.kilagraph.graph.type;

import com.lowdragmc.kilagraph.blueprint.nodes.exec.SetVarNode;
import com.lowdragmc.kilagraph.graph.core.INewNodeDefaults;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.graph.Graph;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.type.TypeHandle;
import com.lowdragmc.lowdraglib2.nodegraphtookit.api.type.TypeHandles;
import com.lowdragmc.lowdraglib2.nodegraphtookit.gui.itemlibrary.NodeModelLibraryItem;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.SpawnFlags;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.graph.CustomGraphModelImpl;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.AbstractNodeModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.BlockNodeModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.ICustomNodeModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.NodeModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.PortModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.variable.VariableDeclarationModelBase;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector2f;

import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * KilaGraph's {@link CustomGraphModelImpl} subclass. Relaxes {@code canAssignTo} so that:
 * <ul>
 *   <li>{@code EXECUTION_FLOW} stays strictly typed (EXEC ↔ EXEC only).</li>
 *   <li>{@code UNKNOWN} connects to anything non-EXEC (CastNode and similar fall back to a
 *       runtime check via {@code EvalContext.coerce}).</li>
 *   <li>Any {@link Number} → any other {@link Number} (Int↔Float, Long↔Double, ...).</li>
 *   <li>Anything (non-EXEC) → {@link String} (via {@code Object.toString()} at evaluate time).</li>
 * </ul>
 *
 * <p>The runtime side of these rules lives in
 * {@link com.lowdragmc.kilagraph.graph.exec.EvalContext#coerce}. The graph-model side only
 * controls whether the editor will accept the wire; mismatched types within these relaxations
 * are deferred to per-node logic.</p>
 */
public class KGGraphModel extends CustomGraphModelImpl {

    public KGGraphModel(Graph graph) {
        super(graph);
    }

    /**
     * Offer {@code EXECUTION_FLOW} in the blackboard variable-type picker (on top of the data types
     * from {@link Graph#getSupportTypes()}), so a subgraph can declare exec in/out variables — an
     * INPUT exec var becomes the subgraph node's exec-in pin, an OUTPUT one an exec-out pin. It is
     * deliberately <em>not</em> added to the data-type pickers (you don't cast to/collect exec-flow).
     */
    @Override
    public List<TypeHandle> getVariableSupportTypes() {
        List<TypeHandle> types = new ArrayList<>(super.getVariableSupportTypes());
        if (!types.contains(TypeHandles.EXECUTION_FLOW)) types.add(TypeHandles.EXECUTION_FLOW);
        return types;
    }

    /**
     * Dropping a variable on a blueprint canvas offers Set as well as Get, because a blueprint has a
     * node that writes one. The spawned node is pointed at the declaration that was dragged, so its
     * value pin arrives typed rather than {@code UNKNOWN}.
     */
    @Override
    public NodeModelLibraryItem createVariableSetterItem(VariableDeclarationModelBase variable) {
        return new NodeModelLibraryItem("exec_set_var", data -> {
            var created = createNodeFromData(data, SetVarNode.class);
            if (created instanceof NodeModel node) {
                SetVarNode.prefill(node, variable);
            }
            return created;
        });
    }

    /**
     * Before the graph is written out, every {@code Set Var} writes down the declaration it points
     * at — the name a rename changed, and the type its pin will need on the next load, before the
     * variables exist to be asked. See {@link SetVarNode}.
     *
     * <p>{@code beforeSerialize()} rather than 26.1-has-no-such-thing {@code serializeNBT}: the
     * model layer serializes through {@code PersistedParser}, which calls this on the root object
     * first and {@code serializeAdditionalNBT} (where {@code GraphModel} writes the nodes) after —
     * so this is the last moment at which an option constant can still be changed and be saved.</p>
     */
    @Override
    public void beforeSerialize() {
        SetVarNode.syncDeclarations(this);
        super.beforeSerialize();
    }

    /**
     * Created, as opposed to loaded or pasted: those rebuild the node from its saved tag and never pass
     * through here. That difference is what {@link INewNodeDefaults} rests on.
     */
    @Override
    public AbstractNodeModel createNode(Class<?> nodeType, String nodeName, Vector2f position, @Nullable UUID uid,
                                        @Nullable Consumer<AbstractNodeModel> initializationCallback,
                                        @Nullable SpawnFlags spawnFlags) {
        var created = super.createNode(nodeType, nodeName, position, uid, initializationCallback, spawnFlags);
        applyNewNodeDefaults(created);
        return created;
    }

    /**
     * The same for a block: {@code ContextNodeModel.insertBlock} is the only caller, and only a new block
     * is inserted that way — a loaded or pasted context restores its blocks itself, and undo restores the
     * whole graph from a snapshot.
     */
    @Override
    public void registerBlockNode(BlockNodeModel block) {
        super.registerBlockNode(block);
        applyNewNodeDefaults(block);
    }

    private static void applyNewNodeDefaults(@Nullable AbstractNodeModel created) {
        if (created instanceof NodeModel model && created instanceof ICustomNodeModel custom
                && custom.getNode() instanceof INewNodeDefaults defaults) {
            defaults.applyNewNodeDefaults(model);
        }
    }

    @Override
    public boolean canAssignTo(PortModel destination, PortModel source) {
        TypeHandle dst = destination.getDataTypeHandle();
        TypeHandle src = source.getDataTypeHandle();

        // Any vector into any vector pin. VECTOR accepts every width because that is what it means;
        // VEC2/VEC3/VEC4 accept every width because the operations behind them read whatever arrives
        // and truncate or zero-fill by their own documented rule (vector_cross reads the first three
        // of anything). Refusing a width here would make the editor enforce a rule the machine does
        // not have. Float and double meet the same way: a reader converts (EvalContext.coerce,
        // Vectors.components / componentsD), so a pin that changed precision keeps its wires.
        if (KGTypeHandles.isVector(dst) && KGTypeHandles.isVector(src)) {
            return true;
        }

        if (dst.equals(TypeHandles.EXECUTION_FLOW) || src.equals(TypeHandles.EXECUTION_FLOW)) {
            return dst.equals(TypeHandles.EXECUTION_FLOW) && src.equals(TypeHandles.EXECUTION_FLOW);
        }
        if (dst.equals(TypeHandles.UNKNOWN) || src.equals(TypeHandles.UNKNOWN)) {
            return true;
        }

        Type dstType = destination.getPortDataType();
        Type srcType = source.getPortDataType();

        // Any Number → any Number.
        if (isNumber(dstType) && isNumber(srcType)) return true;

        // Anything → String.
        if (dstType == String.class) return true;

        return super.canAssignTo(destination, source);
    }

    private static boolean isNumber(Type t) {
        return t instanceof Class<?> c && Number.class.isAssignableFrom(c);
    }

    /**
     * A pin that moved between float and double keeps what was typed into it: a {@code Vector3f}
     * becomes a {@code Vector3d} of the same width (never another width), a {@code Float} a
     * {@code Double}, and back. Anything else is dropped as before.
     */
    @Override
    public @Nullable Object adaptConstantValue(@Nullable Object value, TypeHandle dataTypeHandle) {
        if (value == null || !(dataTypeHandle.resolve() instanceof Class<?> type)) return null;
        Object vector = Vectors.convert(value, type);
        if (vector != null) return vector;
        if (value instanceof Float || value instanceof Double) {
            Number n = (Number) value;
            if (type == Double.class || type == double.class) return n.doubleValue();
            if (type == Float.class || type == float.class) return n.floatValue();
        }
        return null;
    }
}
