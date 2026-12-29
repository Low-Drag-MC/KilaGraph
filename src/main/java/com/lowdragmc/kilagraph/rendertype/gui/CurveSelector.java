package com.lowdragmc.kilagraph.rendertype.gui;

import com.lowdragmc.kilagraph.rendertype.RenderTypeGraphTypes.CurveValue;
import com.lowdragmc.kilagraph.rendertype.compiler.CurveGlsl;
import com.lowdragmc.lowdraglib2.gui.ColorPattern;
import com.lowdragmc.lowdraglib2.gui.ui.UIElement;
import com.lowdragmc.lowdraglib2.gui.ui.elements.CurveCanvas;
import com.lowdragmc.lowdraglib2.gui.ui.elements.CurveTools;
import com.lowdragmc.lowdraglib2.gui.ui.elements.TextField;
import com.lowdragmc.lowdraglib2.gui.util.DrawerHelper;
import com.lowdragmc.lowdraglib2.math.curve.ExplicitCubicBezierCurve2;
import dev.vfyjxf.taffy.style.FlexDirection;
import dev.vfyjxf.taffy.style.TaffyPosition;
import net.minecraft.client.gui.GuiGraphics;
import org.joml.Vector2f;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * The interactive curve editor for a {@code CURVE} value ({@link CurveValue}): the {@link CurveCanvas} with its
 * {@link CurveTools tools} and, beside it, the range the curve is remapped to. Edits change a private working copy;
 * every change notifies the listener with a fresh deep-copied {@link CurveValue}.
 */
public class CurveSelector extends UIElement {
    public final UIElement graphView;
    public final CurveCanvas canvas;
    public final CurveTools tools;
    public final TextField upperBound = new TextField();
    public final TextField lowerBound = new TextField();

    /** The working state (deep-copied in {@link #setValue}, deep-copied out in {@link #getValue}). */
    protected List<ExplicitCubicBezierCurve2> segments = CurveValue.defaultValue().segments();
    protected float lower = 0f;
    protected float upper = 1f;
    protected Consumer<CurveValue> onChanged;

    public CurveSelector() {
        getLayout().gapAll(3);
        getLayout().height(150);

        canvas = new CurveCanvas(() -> List.of(segments));
        canvas.setOnChanged(this::notifyChanged);
        canvas.setMaxKeys(CurveGlsl.MAX_SEGMENTS + 1);
        canvas.setRange(new CurveCanvas.Range() {
            @Override
            public float lower() {
                return lower;
            }

            @Override
            public float upper() {
                return upper;
            }

            @Override
            public float min() {
                return -1e9f;
            }

            @Override
            public float max() {
                return 1e9f;
            }

            @Override
            public boolean set(float newLower, float newUpper) {
                lower = newLower;
                upper = newUpper;
                refreshBounds();
                return true;
            }
        });
        graphView = canvas;
        tools = new CurveTools(canvas);

        setupBound(upperBound, true);
        setupBound(lowerBound, false);
        var bounds = new UIElement().layout(layout -> {
            layout.heightPercent(100);
            layout.width(40);
        }).addChildren(upperBound, lowerBound);

        addChildren(tools, new UIElement().layout(layout -> {
            layout.flexDirection(FlexDirection.ROW);
            layout.widthPercent(100);
            layout.flex(1);
            layout.gapAll(2);
        }).addChildren(bounds, canvas.layout(layout -> {
            layout.heightPercent(100);
            layout.flex(1);
        })));
        refreshBounds();
    }

    private void setupBound(TextField field, boolean isUpper) {
        field.setNumbersOnlyFloat(-1e9f, 1e9f);
        field.setTextResponder(text -> {
            float bound;
            try {
                bound = Float.parseFloat(text);
            } catch (NumberFormatException ignored) {
                return;
            }
            if (isUpper) upper = bound;
            else lower = bound;
            notifyChanged();
        });
        field.style(style -> style.tooltips(isUpper ? "kg.curve.upper" : "kg.curve.lower"));
        field.layout(layout -> {
            layout.widthPercent(100);
            layout.positionType(TaffyPosition.ABSOLUTE);
            if (isUpper) layout.top(0);
            else layout.bottom(0);
        });
    }

    private void refreshBounds() {
        upperBound.setText(String.valueOf(upper), false);
        lowerBound.setText(String.valueOf(lower), false);
    }

    // ---- value plumbing ------------------------------------------------------------------------

    public CurveSelector setOnCurveChangeListener(Consumer<CurveValue> listener) {
        this.onChanged = listener;
        return this;
    }

    public CurveValue getValue() {
        return new CurveValue(segments, lower, upper).copy();
    }

    public CurveSelector setValue(CurveValue value, boolean notify) {
        var copied = value.copy();
        this.segments = copied.segments().isEmpty() ? CurveValue.defaultValue().segments() : copied.segments();
        this.lower = copied.lower();
        this.upper = copied.upper();
        refreshBounds();
        refreshGraph();
        if (notify) notifyChanged();
        return this;
    }

    protected void notifyChanged() {
        if (onChanged != null) onChanged.accept(getValue());
    }

    public void refreshGraph() {
        canvas.refresh();
    }

    public void setSelected(int index) {
        canvas.select(0, index);
    }

    /** Draw a curve's normalized 0..1 shape as a polyline — the inline preview strip's texture. */
    public static void drawCurveLine(GuiGraphics graphics, float x, float y, float width, float height, CurveValue value) {
        var points = new ArrayList<Vector2f>();
        for (int i = 0; i < width; i++) {
            float coordX = i / width;
            points.add(new Vector2f(coordX, value.getCurveY(coordX)));
        }
        if (points.size() < 2) return;
        points.add(new Vector2f(1, value.getCurveY(1)));
        DrawerHelper.drawLines(graphics,
                points.stream().map(coord -> new Vector2f(x + width * coord.x, y + height * (1 - coord.y))).toList(),
                ColorPattern.T_RED.color, ColorPattern.T_RED.color, 0.5f);
    }
}
