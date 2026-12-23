package com.lowdragmc.kilagraph.graph.type;

import com.lowdragmc.lowdraglib2.nodegraphtookit.api.type.TypeHandle;

import java.util.List;

/**
 * Whether a node builds its vectors in float or in double.
 *
 * <p>Float has to stay the declared default: it is what a graph saved without the option means.</p>
 */
public enum VectorPrecision {
    FLOAT,
    DOUBLE;

    public static final String OPTION = "precision";
    public static final String DISPLAY = "kg.option.precision";
    public static final List<String> CHOICES = List.of("FLOAT", "DOUBLE");

    public TypeHandle vector(int width) {
        boolean d = this == DOUBLE;
        return switch (width) {
            case 2 -> d ? KGTypeHandles.VEC2D : KGTypeHandles.VEC2;
            case 4 -> d ? KGTypeHandles.VEC4D : KGTypeHandles.VEC4;
            default -> d ? KGTypeHandles.VEC3D : KGTypeHandles.VEC3;
        };
    }

    public Class<? extends Number> scalar() {
        return this == DOUBLE ? Double.class : Float.class;
    }

    /** Zero, boxed as {@link #scalar()} — a pin's default must be of the pin's own type. */
    public Number zero() {
        return this == DOUBLE ? (Number) 0d : (Number) 0f;
    }
}
