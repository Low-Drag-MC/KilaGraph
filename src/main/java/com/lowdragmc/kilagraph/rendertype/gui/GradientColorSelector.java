package com.lowdragmc.kilagraph.rendertype.gui;

import com.lowdragmc.kilagraph.rendertype.compiler.GradientGlsl;
import com.lowdragmc.lowdraglib2.gui.ui.elements.GradientEditor;
import com.lowdragmc.lowdraglib2.math.GradientColor;
import org.jetbrains.annotations.Nullable;

import java.util.function.Consumer;

/** The {@link GradientEditor} for gradients in shaders, which take no more than {@link GradientGlsl#MAX_KEYS} keys of a kind. */
public class GradientColorSelector extends GradientEditor {
    public GradientColorSelector() {
        super(true);
        setMaxKeys(GradientGlsl.MAX_KEYS);
    }

    @Override
    public GradientColorSelector setOnColorGradientChangeListener(Consumer<GradientColor> listener) {
        super.setOnColorGradientChangeListener(listener);
        return this;
    }

    @Override
    public GradientColorSelector setValue(@Nullable GradientColor value, boolean notify) {
        super.setValue(value, notify);
        return this;
    }
}
