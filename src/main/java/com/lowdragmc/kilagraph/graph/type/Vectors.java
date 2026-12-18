package com.lowdragmc.kilagraph.graph.type;

import com.lowdragmc.lowdraglib2.math.HDRColor;
import com.mojang.datafixers.util.Either;
import com.mojang.serialization.Codec;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector2d;
import org.joml.Vector2f;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.joml.Vector4d;
import org.joml.Vector4f;

import java.util.ArrayList;
import java.util.List;

/**
 * Vector values, independent of any node or graph — the component arithmetic behind
 * {@link KGTypeHandles#VECTOR} and the whole {@code vector} node group.
 *
 * <p>It lives in the type layer rather than beside the nodes because {@link KGTypeHandles} needs it:
 * the VECTOR handle's serialization ({@link #CODEC}) and its editor both have to know how a value's
 * width is read and rebuilt, and the type layer cannot depend on the node layer.</p>
 *
 * <p><b>Width is a property of the value, not of the port.</b> Everything here reads however many
 * components arrived and answers in kind. That is the whole model: a pin names a type, but the
 * number that matters travels with the JOML object on the wire.</p>
 */
public final class Vectors {

    /** The widths the graph carries. A vector is never 1 wide — that is a number. */
    public static final int MIN_WIDTH = 2;
    public static final int MAX_WIDTH = 4;
    /** What an unwired VECTOR pin offers, and what {@code KGTypeHandles.VECTOR}'s default value is. */
    public static final int DEFAULT_WIDTH = 3;

    /**
     * Below this a length counts as zero.
     *
     * <p>One constant because every node that divides by a length has to agree: normalize, the
     * length clamp, the projection, the reflection and the axis rotation each guard the same
     * division, and a second threshold would mean two of them disagreeing about which vectors have
     * a direction.</p>
     */
    public static final float EPSILON = 1e-6f;

    /**
     * How every VECTOR constant is stored: the components, in order.
     *
     * <p>The width is the list's length, which is the entire reason this exists. The default path —
     * {@code AccessorRegistries.findByType} on the type's Java class — would resolve
     * {@code Vector3f} and write exactly three floats, so a Vector2 constant would come back as a
     * Vector3 and a Vector4 would lose its w. It is registered on the type
     * ({@code TypeHandleHelpers.setCustomCodec}), so ports, variables and constant nodes all take it.</p>
     *
     * <p>A double vector is stored as {@code {d: [components]}}, so that a float vector's bytes — and
     * every graph saved before double vectors — stay exactly what they were.</p>
     */
    public static final Codec<Object> CODEC = Codec.either(
                    Codec.FLOAT.listOf().xmap(Vectors::fromList, Vectors::toList),
                    Codec.DOUBLE.listOf().fieldOf("d").codec().xmap(Vectors::fromListD, Vectors::toListD))
            .xmap(either -> either.map(v -> v, v -> v),
                    // a float vector is written exactly as before double vectors existed: a bare list
                    value -> isDouble(value) ? Either.right(value) : Either.left(value));

    private Vectors() {
    }

    // ---- double precision
    //
    // A double vector is for a position in the world, which a float holds only to a block past 8.4
    // million blocks out. The rule every vector node follows: if any vector it reads is double, it
    // works in double and answers in double; if none is, it runs its float code, unchanged.

    /** Whether {@code raw} is one of the double vectors. A double scalar is not: it was never one. */
    public static boolean isDouble(@Nullable Object raw) {
        return raw instanceof Vector3d || raw instanceof Vector2d || raw instanceof Vector4d;
    }

    /** {@link #components}, at full precision: a float vector widens exactly, a double one is kept. */
    public static double[] componentsD(@Nullable Object raw) {
        if (raw instanceof Vector3d v) {
            return new double[] {v.x, v.y, v.z};
        }
        if (raw instanceof Vector2d v) {
            return new double[] {v.x, v.y};
        }
        if (raw instanceof Vector4d v) {
            return new double[] {v.x, v.y, v.z, v.w};
        }
        if (raw instanceof Number n) {
            return new double[] {n.doubleValue()};
        }
        float[] f = components(raw);
        double[] out = new double[f.length];
        for (int i = 0; i < f.length; i++) out[i] = f[i];
        return out;
    }

    /** {@link #carrier}, for double components. */
    public static Object carrierD(double[] v) {
        return switch (v.length) {
            case 2 -> new Vector2d(v[0], v[1]);
            case 4 -> new Vector4d(v[0], v[1], v[2], v[3]);
            case 1 -> (Object) v[0];
            default -> new Vector3d(at(v, 0), at(v, 1), at(v, 2));
        };
    }

    public static double at(double[] v, int index) {
        return index >= 0 && index < v.length ? v[index] : 0d;
    }

    public static double lengthSquared(double[] v) {
        double sum = 0d;
        for (double c : v) {
            sum += c * c;
        }
        return sum;
    }

    public static double dot(double[] p, double[] q) {
        double sum = 0d;
        for (int i = 0, w = Math.max(p.length, q.length); i < w; i++) {
            sum += at(p, i) * at(q, i);
        }
        return sum;
    }

    public static double distanceSquared(double[] p, double[] q) {
        double sum = 0d;
        for (int i = 0, w = Math.max(p.length, q.length); i < w; i++) {
            double d = at(p, i) - at(q, i);
            sum += d * d;
        }
        return sum;
    }

    public static double[] resize(double[] v, int width) {
        int w = clampWidth(width);
        double[] out = new double[w];
        for (int i = 0; i < w; i++) out[i] = at(v, i);
        return out;
    }

    public static double[] withComponent(double[] v, int index, double value) {
        double[] out = v.clone();
        if (index >= 0 && index < out.length) out[index] = value;
        return out;
    }

    /**
     * A vector as {@code type} — the same width at the other precision — or null when {@code raw} is
     * not a vector of that width or {@code type} is not a JOML vector. A double narrows as a cast does.
     */
    @Nullable
    public static Object convert(@Nullable Object raw, Class<?> type) {
        if (raw == null || type.isInstance(raw)) return null;
        if (type == Vector3f.class && raw instanceof Vector3d v) return new Vector3f((float) v.x, (float) v.y, (float) v.z);
        if (type == Vector3d.class && raw instanceof Vector3f v) return new Vector3d(v);
        if (type == Vector2f.class && raw instanceof Vector2d v) return new Vector2f((float) v.x, (float) v.y);
        if (type == Vector2d.class && raw instanceof Vector2f v) return new Vector2d(v);
        if (type == Vector4f.class && raw instanceof Vector4d v) {
            return new Vector4f((float) v.x, (float) v.y, (float) v.z, (float) v.w);
        }
        if (type == Vector4d.class && raw instanceof Vector4f v) return new Vector4d(v);
        return null;
    }

    /**
     * A vector as {@code type} at any width — extra components read zero, surplus ones are dropped,
     * precision is {@code type}'s — or null when either is not a JOML vector or {@code raw} already is
     * a {@code type}. What a VEC2/VEC3/VEC4 pin reads out of whatever arrives, made into a value.
     */
    @Nullable
    public static Object reshape(@Nullable Object raw, Class<?> type) {
        if (raw == null || type.isInstance(raw) || !isJomlVector(raw)) return null;
        int width = type == Vector2f.class || type == Vector2d.class ? 2
                : type == Vector3f.class || type == Vector3d.class ? 3
                : type == Vector4f.class || type == Vector4d.class ? 4 : 0;
        if (width == 0) return null;
        if (type == Vector2d.class || type == Vector3d.class || type == Vector4d.class) {
            return carrierD(resize(componentsD(raw), width));
        }
        return carrier(resize(components(raw), width));
    }

    private static boolean isJomlVector(Object raw) {
        return raw instanceof Vector3f || raw instanceof Vector2f || raw instanceof Vector4f || isDouble(raw);
    }

    /**
     * The components behind a value, whatever width it carries.
     *
     * <p>Reading components rather than casting is what lets one node serve every width: a port can
     * hold a constant of a different width than it declares, and {@link KGGraphModel} lets any
     * vector wire reach any vector pin.</p>
     *
     * <p>A {@link Number} answers one component so that a scalar reaching a vector pin is arithmetic
     * rather than zero; an {@link HDRColor} its red, green and blue, intensity included; anything else
     * answers three zeroes, which is the shape a Vector3 pin would have had anyway.</p>
     */
    public static float[] components(Object raw) {
        if (raw instanceof Vector4f v) {
            return new float[] {v.x, v.y, v.z, v.w};
        }
        if (raw instanceof HDRColor color) {
            var rgb = color.toVector4f();
            return new float[] {rgb.x, rgb.y, rgb.z};
        }
        if (raw instanceof Vector3f v) {
            return new float[] {v.x, v.y, v.z};
        }
        if (raw instanceof Vector2f v) {
            return new float[] {v.x, v.y};
        }
        // a double vector narrowed, for a node or a caller that only does float
        if (raw instanceof Vector3d v) {
            return new float[] {(float) v.x, (float) v.y, (float) v.z};
        }
        if (raw instanceof Vector2d v) {
            return new float[] {(float) v.x, (float) v.y};
        }
        if (raw instanceof Vector4d v) {
            return new float[] {(float) v.x, (float) v.y, (float) v.z, (float) v.w};
        }
        if (raw instanceof Number n) {
            return new float[] {n.floatValue()};
        }
        return new float[] {0f, 0f, 0f};
    }

    /** The JOML shape for a width, so a value keeps its type across a wire. */
    public static Object carrier(float[] v) {
        return switch (v.length) {
            case 2 -> new Vector2f(v[0], v[1]);
            case 4 -> new Vector4f(v[0], v[1], v[2], v[3]);
            case 1 -> (Object) v[0];
            default -> new Vector3f(at(v, 0), at(v, 1), at(v, 2));
        };
    }

    /**
     * Component {@code index}, or zero when the value does not have one.
     *
     * <p>The negative half of the guard is not theoretical: {@code vector_get_component} takes its
     * index off a pin, so a graph can hand this any int it likes.</p>
     */
    public static float at(float[] v, int index) {
        return index >= 0 && index < v.length ? v[index] : 0f;
    }

    public static float lengthSquared(float[] v) {
        float sum = 0f;
        for (float c : v) {
            sum += c * c;
        }
        return sum;
    }

    /** The dot product of two component arrays, over the wider one's width. */
    public static float dot(float[] p, float[] q) {
        float sum = 0f;
        for (int i = 0, w = Math.max(p.length, q.length); i < w; i++) {
            sum += at(p, i) * at(q, i);
        }
        return sum;
    }

    /** The squared distance between two points, over the wider one's width. */
    public static float distanceSquared(float[] p, float[] q) {
        float sum = 0f;
        for (int i = 0, w = Math.max(p.length, q.length); i < w; i++) {
            float d = at(p, i) - at(q, i);
            sum += d * d;
        }
        return sum;
    }

    /** The same components at a new width: extra ones read zero, surplus ones are dropped. */
    public static float[] resize(float[] v, int width) {
        int w = clampWidth(width);
        float[] out = new float[w];
        for (int i = 0; i < w; i++) out[i] = at(v, i);
        return out;
    }

    /** A copy with one component replaced; an index the value does not have changes nothing. */
    public static float[] withComponent(float[] v, int index, float value) {
        float[] out = v.clone();
        if (index >= 0 && index < out.length) out[index] = value;
        return out;
    }

    public static int clampWidth(int width) {
        return Math.min(MAX_WIDTH, Math.max(MIN_WIDTH, width));
    }

    /**
     * A stored component list back into a JOML vector.
     *
     * <p>Clamped to a real vector width: a one-element list would otherwise decode to a bare
     * {@code Float} through {@link #carrier}, which is not a value any vector port can hold, and a
     * longer one to nothing at all. Both are only reachable from hand-edited or corrupt NBT, so they
     * are widened/truncated rather than treated as a decode failure — the alternative disconnects
     * the port's wires (see {@code Constant.deserializeFailed}) over a recoverable value.</p>
     */
    private static Object fromList(List<Float> list) {
        float[] v = new float[clampWidth(list.size())];
        for (int i = 0; i < v.length; i++) v[i] = i < list.size() ? list.get(i) : 0f;
        return carrier(v);
    }

    private static List<Float> toList(Object value) {
        float[] raw = components(value);
        // resize with the array's own length, which is how the [2,4] clamp gets applied on the way
        // out as well as on the way in — a scalar that reached a vector port is stored as (x, 0).
        float[] v = resize(raw, raw.length);
        List<Float> out = new ArrayList<>(v.length);
        for (float c : v) out.add(c);
        return out;
    }

    private static Object fromListD(List<Double> list) {
        double[] v = new double[clampWidth(list.size())];
        for (int i = 0; i < v.length; i++) v[i] = i < list.size() ? list.get(i) : 0d;
        return carrierD(v);
    }

    private static List<Double> toListD(Object value) {
        double[] v = componentsD(value);
        List<Double> out = new ArrayList<>(v.length);
        for (double c : v) out.add(c);
        return out;
    }
}
