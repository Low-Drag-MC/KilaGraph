package com.lowdragmc.kilagraph.test.gametest.rendertypegraph;

import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.addNode;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.assertEq;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.assertTrue;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.wire;

import com.lowdragmc.kilagraph.Kilagraph;
import com.lowdragmc.kilagraph.rendertype.RenderTypeGraph;
import com.lowdragmc.kilagraph.rendertype.compiler.ComputeGraphCompiler;
import com.lowdragmc.kilagraph.rendertype.compiler.StageError;
import com.lowdragmc.kilagraph.rendertype.nodes.logic.CompareNode;
import com.lowdragmc.kilagraph.rendertype.nodes.math.basic.AddNode;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.NodeModel;
import java.util.Collection;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** The kernels {@link ComputeGraphCompiler} writes, without a GPU to run them. */
@GameTestHolder(Kilagraph.MODID)
@PrefixGameTestTemplate(false)
public final class ComputeCompilerGameTest {
    private ComputeCompilerGameTest() {}

    /** Kernels that store what one node computes. */
    private static final class Stores extends ComputeGraphCompiler {
        final Kernel kernel = newKernel("stores");

        Stores(RenderTypeGraph graph) {
            super(graph);
        }

        void write(String statement) {
            inKernel(kernel, () -> line(statement));
        }

        void store(NodeModel node, String input) {
            inKernel(kernel, () -> compileNode(node, ctx -> ctx.line("store(" + ctx.input(input).code() + ");")));
        }

        void alone(Runnable emit) {
            inKernel(kernel, () -> isolated(emit));
        }

        String glsl() {
            return source(kernel, 64, new Bindings(0, 1, 0), "", "", "");
        }

        Collection<StageError> errors() {
            return stageErrors();
        }
    }

    private static int count(String text, String part) {
        return text.split(java.util.regex.Pattern.quote(part), -1).length - 1;
    }

    @GameTest(template = "empty")
    public static void aLoopOfWiresIsAnErrorOfItsNode(GameTestHelper helper) {
        var graph = new RenderTypeGraph();
        var a = addNode(graph, AddNode.class);
        var b = addNode(graph, AddNode.class);
        var sink = addNode(graph, CompareNode.class);
        wire(graph, b.getInputsById().get("a"), a.getOutputsById().get("out"));
        wire(graph, a.getInputsById().get("a"), b.getOutputsById().get("out"));
        wire(graph, sink.getInputsById().get("a"), b.getOutputsById().get("out"));
        var compiler = new Stores(graph);
        compiler.store(sink, "a");
        assertEq(helper, "one error", 1, compiler.errors().size());
        var error = compiler.errors().iterator().next();
        assertEq(helper, "at the node", b.getUid(), error.nodeUid());
        assertTrue(helper, "saying what it is", error.reason() != null && error.reason().getContents() instanceof TranslatableContents text
                && text.getKey().equals("rendertypegraph.error.cycle"));
        helper.succeed();
    }

    @GameTest(template = "empty")
    public static void aValueLivesAsLongAsItsBlock(GameTestHelper helper) {
        var graph = new RenderTypeGraph();
        var add = addNode(graph, AddNode.class);
        var sink = addNode(graph, CompareNode.class);
        wire(graph, sink.getInputsById().get("a"), add.getOutputsById().get("out"));

        var inside = new Stores(graph);
        inside.write("if (condition) {");
        inside.store(sink, "a");
        inside.write("} else {");
        inside.store(sink, "a");
        inside.write("}");
        inside.store(sink, "a");
        assertEq(helper, "each block and what follows computes it", 3, count(inside.glsl(), "float c_"));

        var before = new Stores(graph);
        before.store(sink, "a");
        before.write("if (condition) {");
        before.store(sink, "a");
        before.write("}");
        before.store(sink, "a");
        assertEq(helper, "computed before, it is known inside and after", 1, count(before.glsl(), "float c_"));

        var alone = new Stores(graph);
        alone.store(sink, "a");
        alone.alone(() -> alone.store(sink, "a"));
        alone.store(sink, "a");
        assertEq(helper, "an isolated block computes its own", 2, count(alone.glsl(), "float c_"));
        helper.succeed();
    }
}
