package com.lowdragmc.kilagraph.test.uitest;

import com.lowdragmc.kilagraph.rendertype.RenderTypeGraph;
import com.lowdragmc.kilagraph.rendertype.RenderTypeGraph.Settings.BlendMode;
import com.lowdragmc.kilagraph.rendertype.RenderTypeGraph.Settings.DepthTest;
import com.lowdragmc.kilagraph.rendertype.compiler.CompiledShaderGraph;
import com.lowdragmc.kilagraph.rendertype.format.KGVertexFormat;
import com.lowdragmc.kilagraph.rendertype.gui.RenderTypeGraphView;
import com.lowdragmc.kilagraph.rendertype.nodes.fragment.FragmentAlphaBlock;
import com.lowdragmc.kilagraph.rendertype.runtime.KGPipelines;
import com.lowdragmc.kilagraph.rendertype.runtime.KGPipelines.State;
import com.lowdragmc.kilagraph.rendertype.runtime.RenderTypeFactory;
import com.lowdragmc.kilagraph.rendertype.runtime.RenderTypeGraphMaterial;
import com.lowdragmc.kilagraph.test.uitest.ShaderTestKit.ImprovedTransparency;
import com.lowdragmc.lowdraglib2.client.scene.WorldSceneRenderer;
import com.lowdragmc.lowdraglib2.gui.holder.ModularUIScreen;
import com.lowdragmc.lowdraglib2.gui.ui.ModularUI;
import com.lowdragmc.lowdraglib2.gui.ui.UI;
import com.lowdragmc.lowdraglib2.gui.ui.UIElement;
import com.lowdragmc.lowdraglib2.gui.ui.elements.Scene;
import com.lowdragmc.lowdraglib2.nodegraphtookit.gui.GraphPanel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.ContextNodeModel;
import com.lowdragmc.lowdraglib2.nodegraphtookit.model.node.ICustomNodeModel;
import com.lowdragmc.lowdraglib2.registry.RegistrationEnvironment;
import com.lowdragmc.lowdraglib2.registry.annotation.LDLRegisterClient;
import com.lowdragmc.lowdraglib2.uitest.ScenarioBuilder;
import com.lowdragmc.lowdraglib2.uitest.ScenarioOptions;
import com.lowdragmc.lowdraglib2.uitest.TestContext;
import com.lowdragmc.lowdraglib2.uitest.UIScenario;
import com.lowdragmc.lowdraglib2.uitest.capture.FrameCapture;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import net.minecraft.client.renderer.oit.OitStage;

import static com.lowdragmc.kilagraph.test.gametest.KGGameTestHelpers.setInputConstant;
import static com.lowdragmc.kilagraph.test.uitest.ShaderTestKit.fmt;
import static com.lowdragmc.kilagraph.test.uitest.ShaderTestKit.rgba;
import static com.lowdragmc.kilagraph.test.uitest.ShaderTestKit.settings;

/** The preview panel compiles the default graph into a live pipeline and draws it without a backend error, again after
 *  an edit, and through the phases of improved transparency. Run it on both backends
 *  ({@code -PgraphicsBackend=vulkan}, headless). */
@LDLRegisterClient(name = "kg_rendertype_preview", group = "kilagraph", registry = UIScenario.REGISTRY,
        environment = RegistrationEnvironment.DEV_ONLY)
public class RenderTypePreviewScenario implements UIScenario {

    private static final String PREVIEW = ".__rendertype-preview-tool__";
    private static final String HASH = "hash", CLASSIC = "classic", BUILD = "build", TRANSPARENCY = "transparency";

    @Override
    public void configure(ScenarioOptions options) {
        options.defaultSettleMs(60).tags("kilagraph", "rendertype", "visual").guiScale(2);
    }

    @Override
    public void define(ScenarioBuilder s) {
        s.step("improved transparency off", ctx -> {
                    ImprovedTransparency transparency = ctx.put(TRANSPARENCY, new ImprovedTransparency());
                    transparency.set(false);
                })
                .openModularUI("a RenderType graph view over the default graph", RenderTypePreviewScenario::buildUI)
                .awaitScreen(ModularUIScreen.class)
                .awaitModularUI()
                .awaitElement("#graph")
                .checkExists(PREVIEW)

                // Panels remember their collapsed state across sessions.
                .step("expand the preview panel", ctx -> panel(ctx).setCollapsed(false))
                .settleMs(200)
                .check("the preview panel is open", ctx -> !panel(ctx).isCollapsed())
                .check("the preview has a drawable rect", ctx -> {
                    var bounds = ctx.el(PREVIEW).bounds();
                    return bounds.width() > 8 && bounds.height() > 8;
                })

                .group("the default graph compiles into a live pipeline", g -> g
                        // The panel compiles on its first render, so this is a wait, not an assertion.
                        .waitUntil("the preview has a material", ctx -> material(ctx) != null)
                        .step("its RenderType carries the graph's own vertex format and topology", ctx -> {
                            RenderTypeGraphMaterial mat = material(ctx);
                            var settings = graph(ctx).getSettings();
                            ctx.check("vertex format matches Settings",
                                    mat.renderType().format().equals(
                                            KGVertexFormat.of(settings.vertexFormatElements())),
                                    KGVertexFormat.of(settings.vertexFormatElements()),
                                    mat.renderType().format());
                            PrimitiveTopology topology = RenderTypeFactory.primitiveTopology(settings.vertexFormatMode());
                            ctx.check("topology matches Settings",
                                    mat.renderType().primitiveTopology() == topology,
                                    topology, mat.renderType().primitiveTopology());
                        })
                        .step("remember the pipeline we are drawing with",
                                ctx -> ctx.put(HASH, material(ctx).contentHash()))
                        // A rejected binding would throw during these frames.
                        .frames(20)
                        .step("the material survived being drawn",
                                ctx -> ctx.check("still live", material(ctx) != null))
                        .screenshot("01_preview")
                        .screenshotElement("02_preview_panel", PREVIEW))

                .group("editing the graph swaps in a different pipeline", g -> g
                        .step("switch the material to additive blending", ctx -> blend(ctx, BlendMode.ADDITIVE))
                        .waitUntil("the preview rebuilt onto a new pipeline", RenderTypePreviewScenario::rebuilt)
                        .frames(20)
                        .step("the rebuilt material survived being drawn",
                                ctx -> ctx.check("still live", material(ctx) != null))
                        .screenshot("03_additive"))

                .group("a translucent graph draws through the phases of improved transparency", g -> g
                        .step("make it half transparent", ctx -> {
                            var alpha = ((ContextNodeModel) graph(ctx).getFragmentStageModel()).getBlocks().stream()
                                    .filter(b -> b instanceof ICustomNodeModel m && m.getNode() instanceof FragmentAlphaBlock)
                                    .findFirst().orElseThrow();
                            setInputConstant(alpha, "alpha", 0.5f);
                            ctx.put(HASH, material(ctx).contentHash());
                            blend(ctx, BlendMode.TRANSLUCENT);
                        })
                        .waitUntil("the preview rebuilt onto a new pipeline", RenderTypePreviewScenario::rebuilt)
                        .frames(10)
                        .step("sample it blended classically", ctx -> {
                            ctx.check("drawn without the OIT phases", !renderer(ctx).isDrawingWithOit());
                            ctx.put(CLASSIC, centre(ctx));
                        })
                        .step("improved transparency on", ctx -> {
                            ImprovedTransparency transparency = ctx.get(TRANSPARENCY);
                            transparency.set(true);
                        })
                        .waitUntil("the renderer uses it", ctx -> ctx.mc().gameRenderer.useImprovedTransparency())
                        .frames(10)
                        .step("it looks the same through the OIT phases", ctx -> {
                            ctx.check("drawn with the OIT phases", renderer(ctx).isDrawingWithOit());
                            float[] classic = ctx.get(CLASSIC), improved = centre(ctx);
                            ctx.check("the centre matches the classic one", near(classic, improved), fmt(classic), fmt(improved));
                        })
                        .screenshot("04_improved_transparency")
                        .step("start a build in the background", ctx -> {
                            var graph = new RenderTypeGraph();
                            graph.setSettings(settings(graph.getSettings(), BlendMode.TRANSLUCENT, DepthTest.LEQUAL, false, false));
                            CompiledShaderGraph compiled = graph.createCompiler().compile();
                            ctx.require("nothing drew it before", !KGPipelines.isCompiled(
                                    RenderTypeFactory.getOrBuildPipelines(compiled).main()));
                            ctx.put(BUILD, compiled);
                        })
                        .waitUntil("it is done", ctx -> RenderTypeFactory.buildInBackground(ctx.get(BUILD)) != State.COMPILING)
                        .step("its OIT pipelines are ready too", ctx -> {
                            CompiledShaderGraph compiled = ctx.get(BUILD);
                            var pipelines = RenderTypeFactory.getOrBuildPipelines(compiled);
                            ctx.check("one per OIT phase", pipelines.oit().size() == OitStage.values().length);
                            ctx.check("main and OIT pipelines are compiled", KGPipelines.isCompiled(pipelines.main())
                                    && pipelines.oit().values().stream().allMatch(KGPipelines::isCompiled));
                            RenderTypeFactory.abandonBuild(compiled);
                            ctx.check("dropping the build frees them",
                                    pipelines.all().stream().noneMatch(KGPipelines::isCompiled));
                        }))

                .closeScreen()
                .teardown("improved transparency back", ctx -> {
                    ImprovedTransparency transparency = ctx.get(TRANSPARENCY, null);
                    if (transparency != null) transparency.close();
                });
    }

    private static void blend(TestContext ctx, BlendMode blend) {
        var graph = graph(ctx);
        var old = graph.getSettings();
        graph.setSettings(settings(old, blend, old.depthTest(), old.depthWrite(), old.cull()));
    }

    /** Whether the preview draws another pipeline than the one put as {@link #HASH}. */
    private static boolean rebuilt(TestContext ctx) {
        RenderTypeGraphMaterial mat = material(ctx);
        return mat != null && !mat.contentHash().equals(ctx.get(HASH));
    }

    private static WorldSceneRenderer renderer(TestContext ctx) {
        return view(ctx).getPreviewTool().getChildren().stream()
                .filter(Scene.class::isInstance).map(Scene.class::cast).findFirst().orElseThrow().getRenderer();
    }

    /** The colour in the middle of the preview, on the previewed cube. */
    private static float[] centre(TestContext ctx) {
        try (NativeImage frame = FrameCapture.grab();
             NativeImage preview = FrameCapture.crop(frame, ctx.el(PREVIEW).bounds(), 0)) {
            return rgba(preview, preview.getWidth() / 2, preview.getHeight() / 2);
        }
    }

    private static boolean near(float[] a, float[] b) {
        return Math.abs(a[0] - b[0]) < 0.03f && Math.abs(a[1] - b[1]) < 0.03f && Math.abs(a[2] - b[2]) < 0.03f;
    }

    private static RenderTypeGraphView view(TestContext ctx) {
        return ctx.el("#graph").as(RenderTypeGraphView.class);
    }

    private static RenderTypeGraph graph(TestContext ctx) {
        RenderTypeGraph graph = view(ctx).getRenderTypeGraph();
        if (graph == null) throw new IllegalStateException("no RenderTypeGraph loaded");
        return graph;
    }

    private static RenderTypeGraphMaterial material(TestContext ctx) {
        return view(ctx).getPreviewTool().getMaterial();
    }

    /** The dock panel hosting the preview tool. */
    private static GraphPanel panel(TestContext ctx) {
        UIElement element = ctx.el(PREVIEW).element();
        while (element != null && !(element instanceof GraphPanel)) {
            element = element.getParent();
        }
        if (element == null) throw new IllegalStateException("the preview tool is not in a GraphPanel");
        return (GraphPanel) element;
    }

    private static ModularUI buildUI(TestContext ctx) {
        var root = new UIElement().setId("root");
        root.layout(layout -> {
            layout.widthPercent(100);
            layout.heightPercent(100);
        });
        var view = new RenderTypeGraphView();
        view.setId("graph");
        view.layout(layout -> {
            layout.widthPercent(100);
            layout.heightPercent(100);
        });
        root.addChildren(view);
        view.loadGraph(new RenderTypeGraph());
        return new ModularUI(UI.of(root));
    }
}
