package com.lowdragmc.kilagraph.test.uitest;

import com.lowdragmc.kilagraph.blueprint.BlueprintGraph;
import com.lowdragmc.kilagraph.blueprint.nodes.mc.geometry.BlockPosNodes;
import com.lowdragmc.kilagraph.blueprint.nodes.vector.VectorMathNodes;
import com.lowdragmc.kilagraph.graph.type.KGTypeHandles;
import com.lowdragmc.kilagraph.graph.util.KGGraphView;
import com.lowdragmc.lowdraglib2.configurator.ui.NumberConfigurator;
import com.lowdragmc.lowdraglib2.gui.holder.ModularUIScreen;
import com.lowdragmc.lowdraglib2.gui.ui.ModularUI;
import com.lowdragmc.lowdraglib2.gui.ui.UI;
import com.lowdragmc.lowdraglib2.gui.ui.UIElement;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.NodeModel;
import com.lowdragmc.lowdraglib2.registry.RegistrationEnvironment;
import com.lowdragmc.lowdraglib2.registry.annotation.LDLRegisterClient;
import com.lowdragmc.lowdraglib2.uitest.ScenarioBuilder;
import com.lowdragmc.lowdraglib2.uitest.ScenarioOptions;
import com.lowdragmc.lowdraglib2.uitest.TestContext;
import com.lowdragmc.lowdraglib2.uitest.UIScenario;
import com.lowdragmc.lowdraglib2.uitest.input.Keys;
import org.joml.Vector2f;
import org.joml.Vector3d;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;

import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.addRegisteredNode;
import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.setInputConstant;

/** A double vector typed into a node keeps every digit: the fields show it, and what is typed is what is stored. */
@LDLRegisterClient(name = "kg_double_vector_editor", group = "kilagraph", registry = UIScenario.REGISTRY,
        environment = RegistrationEnvironment.DEV_ONLY)
public class DoubleVectorEditorScenario implements UIScenario {

    /** Neither x fits a float. */
    private static final double SHOWN = 20_000_001.25, TYPED = 20_000_003.75;
    private static final String NODE = "node";

    @Override
    public void configure(ScenarioOptions options) {
        options.defaultSettleMs(60).tags("kilagraph", "editor").guiScale(2);
    }

    @Override
    public void define(ScenarioBuilder s) {
        s.openModularUI("a blueprint with double vectors in it", DoubleVectorEditorScenario::buildUI)
                .awaitScreen(ModularUIScreen.class)
                .awaitModularUI()
                .awaitElement("#graph")
                .waitUntil("the x field shows the value", ctx -> field(ctx, SHOWN) != null)
                .settleMs(300)
                .step("in all its digits", ctx -> {
                    String text = field(ctx, SHOWN).textField.getText();
                    ctx.check("the text reads back as the value", Double.parseDouble(text) == SHOWN, SHOWN, text);
                })
                .screenshot("01_shown")
                .click("the x field", ctx -> field(ctx, SHOWN).textField, 0)
                .key(GLFW.GLFW_KEY_A, Keys.MOD_CONTROL)
                .key(Keys.BACKSPACE)
                .type("20000003.75")
                .key(Keys.ENTER)
                .step("the typed value is stored as a double", ctx -> {
                    Object value = constant(ctx);
                    ctx.check("the pin's constant", new Vector3d(TYPED, 64, -3.5).equals(value),
                            new Vector3d(TYPED, 64, -3.5), value);
                })
                .screenshot("02_typed")
                .closeScreen();
    }

    private static Object constant(TestContext ctx) {
        return ctx.<NodeModel>get(NODE).getInputConstantsById().get("in").getValue();
    }

    private static NumberConfigurator field(TestContext ctx, double value) {
        List<UIElement> open = new ArrayList<>(List.of(ctx.el("#graph").element()));
        while (!open.isEmpty()) {
            UIElement element = open.removeLast();
            if (element instanceof NumberConfigurator number && number.getValue() instanceof Double d && d == value) {
                return number;
            }
            open.addAll(element.getChildren());
        }
        return null;
    }

    private static ModularUI buildUI(TestContext ctx) {
        BlueprintGraph graph = new BlueprintGraph();
        NodeModel negate = addRegisteredNode(graph, VectorMathNodes.Negate.class);
        setInputConstant(negate, "in", new Vector3d(SHOWN, 64, -3.5));
        ctx.put(NODE, negate);
        // Placed as a user places one, so it starts on the double precision.
        addRegisteredNode(graph, BlockPosNodes.ToVector.class).setPosition(new Vector2f(220, 0));
        graph.graphModel.createConstantNode("Vector 3 (Double)", new Vector2f(220, 120), KGTypeHandles.VEC3D,
                new Vector3d(-SHOWN, 64, 0.1));

        var root = new UIElement().setId("root");
        root.layout(layout -> {
            layout.widthPercent(100);
            layout.heightPercent(100);
        });
        var view = new KGGraphView();
        view.setId("graph");
        view.layout(layout -> {
            layout.widthPercent(100);
            layout.heightPercent(100);
        });
        root.addChildren(view);
        view.loadGraph(graph);
        return new ModularUI(UI.of(root));
    }
}
