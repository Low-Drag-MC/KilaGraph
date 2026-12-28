package com.lowdragmc.kilagraph.rendertype.compiler;

import com.lowdragmc.lowdraglib2.nodegraphtookit.api.graph.Graph;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.AbstractNodeModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.NodeModel;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import net.minecraft.network.chat.Component;

/**
 * Compiles node graphs into GLSL 4.30 compute kernels. What the kernels simulate is a subclass's business; this class
 * gives it a place to emit into and puts the program together around it.
 *
 * <p>One compiler builds all the kernels of a graph: {@link #newKernel} each, emit into them with {@link #inKernel},
 * and only then ask for their {@link #source}. They share one {@link #variables()} block (the graph's exposed
 * variables) and one {@link #environment()} block (the clock, the camera, what nodes ask for with
 * {@link ShaderCompileContext#useBuiltinUniform}), so a host fills each buffer once whatever number of kernels reads
 * it. Both are complete only after the last kernel was emitted.</p>
 */
public abstract class ComputeGraphCompiler extends GlslGraphCompiler {

    public static final String GLSL_VERSION = "#version 430";
    /** The uniform blocks; their members are read by bare name, as the uniforms of a drawing program are. */
    public static final String VARIABLES_BLOCK = "KG_Material";
    public static final String ENVIRONMENT_BLOCK = "KG_Environment";

    /** What {@code KGBuiltinUniforms.fill} writes, beside the {@link WorldValue}s. */
    private static final Set<String> BUILTINS = Set.of("kg_Time", "GameTime", "ScreenSize", "ProjMat", "kg_IProjMat",
            "ModelViewMat", "kg_ViewMat", "kg_IModelViewMat", "kg_IViewMat", "kg_CameraBlockPos", "kg_CameraBlockPosInt",
            "kg_CameraOffset");

    /** Where a host binds what the graph reads. Samplers take one unit each from {@code firstSampler} on. */
    public record Bindings(int variables, int environment, int firstSampler) {
    }

    /** A compute program in the making. */
    public static final class Kernel {
        private final String name;
        private final StageScope scope = new StageScope(ShaderStage.COMPUTE, "c");

        private Kernel(String name) {
            this.name = name;
        }

        public String name() {
            return name;
        }
    }

    private final List<Kernel> kernels = new ArrayList<>();

    protected ComputeGraphCompiler(Graph source) {
        super(source);
    }

    @Override
    protected void onCycle(AbstractNodeModel node) {
        if (node instanceof NodeModel model) reportError(model, Component.translatable("rendertypegraph.error.cycle"));
    }

    /** Every other built-in belongs to a draw call: reading it is an error on the node. */
    @Override
    protected boolean suppliesBuiltin(String name) {
        return BUILTINS.contains(name) || WorldValue.byUniform(name) != null;
    }

    @Override
    protected String useBuiltinUniform(String name, GlslType type) {
        return suppliesBuiltin(name) ? super.useBuiltinUniform(name, type) : unavailable(type).code();
    }

    protected Kernel newKernel(String name) {
        var kernel = new Kernel(name);
        kernels.add(kernel);
        return kernel;
    }

    /** Runs {@code emit} with everything it emits going to {@code kernel}. */
    protected void inKernel(Kernel kernel, Runnable emit) {
        StageScope outer = current;
        current = kernel.scope;
        try {
            emit.run();
        } finally {
            current = outer;
        }
    }

    /**
     * Runs {@code emit} in a GLSL block of its own. A value computed before it is computed again inside, so statements
     * that change what nodes read (a particle's attributes) each go into one: a node after them sees the new values.
     */
    protected void isolated(Runnable emit) {
        var outer = current.cache;
        current.cache = new IdentityHashMap<>();
        line("{");
        try {
            emit.run();
        } finally {
            line("}");
            current.cache = outer;
        }
    }

    /** Hands {@code node}, usually a block, the context it reads its inputs and emits its statements with. */
    protected void compileNode(NodeModel node, Consumer<ShaderCompileContext> emit) {
        NodeModel outer = compiling;
        compiling = node;
        try {
            emit.accept(new ShaderCompileContext(this, node));
        } finally {
            compiling = outer;
        }
    }

    /** The exposed variables every kernel emitted so far reads. */
    public Std140Layout variables() {
        var block = new Std140Layout();
        for (var field : layout.fields()) {
            block.add(field.name(), field.type());
        }
        return block;
    }

    /** The built-in values every kernel emitted so far reads. */
    public Std140Layout environment() {
        var block = new Std140Layout();
        for (var kernel : kernels) {
            kernel.scope.builtinUniforms.forEach(block::add);
        }
        return block;
    }

    /** What a host has to supply: the two blocks and the textures, with the defaults the graph gives them. */
    public record Inputs(Std140Layout variables, Std140Layout environment, List<String> samplers,
                         Map<String, float[]> variableDefaults, Map<String, SamplerDefault> samplerDefaults,
                         Map<String, MaterialUniformLayout.Field> variableFields,
                         Map<String, String> variableSamplers) {
    }

    /** @see Inputs */
    public Inputs inputs() {
        return new Inputs(variables(), environment(), layout.samplers(), new LinkedHashMap<>(uniformDefaults),
                new LinkedHashMap<>(samplerDefaults), new LinkedHashMap<>(variableUniformFields),
                new LinkedHashMap<>(variableSamplerNames));
    }

    /**
     * The program of {@code kernel}, still with its {@code #moj_import} lines. Call it after the last kernel was
     * emitted.
     *
     * @param groupSize    invocations in a work group
     * @param declarations the host's own global declarations (buffers, structs, functions)
     * @param prologue     statements {@code main} starts with, before what was emitted
     * @param epilogue     statements it ends with
     */
    protected String source(Kernel kernel, int groupSize, Bindings bindings, String declarations, String prologue,
                            String epilogue) {
        StageScope scope = kernel.scope;
        var sb = new StringBuilder(GLSL_VERSION).append("\n\n");
        emitIncludes(sb, scope);
        sb.append("layout(local_size_x = ").append(groupSize).append(") in;\n");
        appendStructDecls(sb, scope);
        sb.append('\n').append(variables().declare(VARIABLES_BLOCK, bindings.variables()));
        sb.append(environment().declare(ENVIRONMENT_BLOCK, bindings.environment()));
        int unit = bindings.firstSampler();
        for (var sampler : layout.samplers()) {
            sb.append("layout(binding = ").append(unit++).append(") uniform sampler2D ").append(sampler).append(";\n");
        }
        sb.append(declarations);
        appendFunctions(sb, scope);
        sb.append("\nvoid main() {\n").append(prologue).append(scope.body).append(epilogue).append("}\n");
        return sb.toString();
    }
}
