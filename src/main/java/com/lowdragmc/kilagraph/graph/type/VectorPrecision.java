package com.lowdragmc.kilagraph.graph.type;

import com.lowdragmc.lowdraglib2.nodegraphtookit.api.type.TypeHandle;

import java.util.List;

/**
 * Whether a node builds its vectors in float or in double.
 *
 * <p>Float is what every vector pin carried before double vectors existed, so it is what a saved graph
 * without the option reads back as. Double is for a position in the world: a float holds one only to
 * the nearest block past 8.4 million blocks out.</p>
 */
public enum VectorPrecision {
    FLOAT,
    DOUBLE;

    /** The option id every node with this choice uses. */
    public static final String OPTION = "precision";
    /** The option's label. */
    public static final String DISPLAY = "kg.option.precision";
    public static final List<String> CHOICES = List.of("FLOAT", "DOUBLE");

    /** The vector handle of {@code width} components at this precision. */
    public TypeHandle vector(int width) {
        boolean d = this == DOUBLE;
        return switch (width) {
            case 2 -> d ? KGTypeHandles.VEC2D : KGTypeHandles.VEC2;
            case 4 -> d ? KGTypeHandles.VEC4D : KGTypeHandles.VEC4;
            default -> d ? KGTypeHandles.VEC3D : KGTypeHandles.VEC3;
        };
    }

    /** The scalar a component is at this precision. */
    public Class<? extends Number> scalar() {
        return this == DOUBLE ? Double.class : Float.class;
    }

    /** Zero, boxed as {@link #scalar()} — a pin's default must be of the pin's own type. */
    public Number zero() {
        return this == DOUBLE ? (Number) 0d : (Number) 0f;
    }
}
