package com.lowdragmc.kilagraph.rendertype.gui;

import com.lowdragmc.lowdraglib2.configurator.ui.ValueConfigurator;
import com.lowdragmc.lowdraglib2.gui.texture.IGuiTexture;
import com.lowdragmc.lowdraglib2.gui.ui.UIElement;
import com.lowdragmc.lowdraglib2.gui.ui.elements.GradientEditor;
import com.lowdragmc.lowdraglib2.gui.ui.elements.PopupFrame;
import com.lowdragmc.lowdraglib2.gui.ui.event.UIEvent;
import com.lowdragmc.lowdraglib2.gui.ui.event.UIEvents;
import lombok.Getter;
import net.minecraft.client.gui.GuiGraphics;
import com.lowdragmc.lowdraglib2.gui.ui.style.StyleOrigin;
import com.lowdragmc.lowdraglib2.gui.ui.styletemplate.Sprites;
import com.lowdragmc.lowdraglib2.math.GradientColor;
import dev.vfyjxf.taffy.style.TaffyPosition;

import javax.annotation.Nonnull;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * A {@link GradientColor} editor configurator (Unity-style gradient bar). Modeled on LDLib2's
 * {@link com.lowdragmc.lowdraglib2.configurator.ui.ColorConfigurator}: a live preview swatch in the
 * config row that, on click, pops up the interactive {@link GradientColorSelector} (colour and
 * alpha keys to add, drag and remove, embedded colour picker). The popup mutates the
 * working {@link GradientColor} in place and notifies on every edit.
 *
 * <p>Constructed with {@code forceUpdate = false} on purpose: the selector mutates one working instance
 * and we never re-read the supplier mid-edit, so dragging a key is never clobbered by a passive refresh.</p>
 */
public class GradientColorConfigurator extends ValueConfigurator<GradientColor> implements PopupFrame.Owner {
    public final GradientColorSelector gradientSelector;
    public final UIElement preview;
    @Getter
    private final PopupFrame popupFrame;

    public GradientColorConfigurator(String name, Supplier<GradientColor> supplier, Consumer<GradientColor> onUpdate,
                                     @Nonnull GradientColor defaultValue, boolean forceUpdate) {
        super(name, supplier, onUpdate, defaultValue, forceUpdate);
        setCopiable(GradientColor::copy);

        if (value == null) {
            value = defaultValue;
        }

        this.gradientSelector = new GradientColorSelector();
        this.gradientSelector.style(style -> {
            style.setPipelineState(StyleOrigin.DEFAULT);
            style.zIndex(1);
            style.backgroundTexture(Sprites.RECT_SOLID);
            style.setPipelineState(StyleOrigin.INLINE);
        });
        this.gradientSelector.addClass("panel_bg");
        this.gradientSelector.layout(layout -> {
            layout.positionType(TaffyPosition.ABSOLUTE);
            layout.paddingAll(4);
        });
        this.gradientSelector.setOnColorGradientChangeListener(this::updateValueActively);
        this.popupFrame = new PopupFrame(gradientSelector, "kilagraph.gradient_popup", "kg.popup.gradient", 150, 60, true).closeOnBlur(() -> false, this::hide);

        preview = new UIElement();
        inlineContainer.addChildren(preview.layout(layout -> {
            layout.setPipelineState(StyleOrigin.DEFAULT);
            layout.height(14);
            layout.paddingAll(3);
            layout.setPipelineState(StyleOrigin.INLINE);
        }).style(style -> {
            style.setPipelineState(StyleOrigin.DEFAULT);
            style.backgroundTexture(Sprites.RECT_RD_SOLID);
            style.setPipelineState(StyleOrigin.INLINE);
        }).addClass("configurator_preview_bg").addChildren(new UIElement()
                .layout(layout -> layout.heightPercent(100))
                .style(style -> style.backgroundTexture(new IGuiTexture() {
                    @Override
                    public void draw(GuiGraphics graphics, float mouseX, float mouseY, float x, float y, float width, float height, float partialTicks) {
                        GradientEditor.drawGradient(graphics, x, y, width, height, value == null ? defaultValue : value);
                    }
                }))
                .addEventListener(UIEvents.MOUSE_DOWN, this::onClick)));

        this.gradientSelector.setValue(value, false);
    }

    @Override
    protected void onValueUpdatePassively(GradientColor newValue) {
        if (newValue == null) newValue = defaultValue;
        if (newValue.equals(value)) return;
        super.onValueUpdatePassively(newValue);
        this.gradientSelector.setValue(newValue, false);
    }

    public void show() {
        if (this.gradientSelector.getParent() != null) {
            return;
        }
        var mui = getModularUI();
        if (mui != null) {
            popupFrame.open(mui.ui.rootElement, preview, Math.max(preview.getSizeWidth(), 300), 0);
            this.gradientSelector.focus();
        }
    }

    public void hide() {
        var parent = this.gradientSelector.getParent();
        if (parent != null) {
            parent.removeChild(this.gradientSelector);
        }
    }

    protected void onClick(UIEvent event) {
        if (this.gradientSelector.getParent() != null) {
            hide();
        } else {
            show();
        }
    }
}
