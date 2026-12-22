package com.lowdragmc.kilagraph.rendertype.compiler;

import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

/**
 * A value of the world being drawn that a graph can read (the World Environment node), each a uniform of its own that
 * {@code KGWorldValues} computes at most once a frame. They mean what a shader pack's uniforms of the same kind mean,
 * and are the same with a pack and without.
 */
public enum WorldValue {
    /** Unit vector towards the sun, world space; a pack may tilt its path. */
    SUN_DIRECTION(GlslType.VEC3),
    /** Unit vector towards the moon, world space. */
    MOON_DIRECTION(GlslType.VEC3),
    /** Unit vector towards whichever of the two is up: the one that casts shadows. */
    LIGHT_DIRECTION(GlslType.VEC3),
    /** How far the sun is along its circle: 0 sunrise, 0.25 noon, 0.5 sunset, 0.75 midnight. */
    SUN_ANGLE(GlslType.FLOAT),
    /** The time of day in ticks, 0 to 23999; 0 is 6 in the morning. */
    DAY_TIME(GlslType.INT),
    /** Whole days since the world began. */
    DAY(GlslType.INT),
    /** 0 full moon to 7, a day each. */
    MOON_PHASE(GlslType.INT),
    /** The sky's colour at the camera. */
    SKY_COLOR(GlslType.VEC3),
    /** How hard it rains, 0 to 1. */
    RAIN(GlslType.FLOAT),
    /** How strong the thunderstorm is, 0 to 1. */
    THUNDER(GlslType.FLOAT),
    /** How wet things are, 0 to 1: follows the rain up over a minute or so, and back down when it stops. */
    WETNESS(GlslType.FLOAT),
    /** Block light and sky light where the camera is, each 0 to 1. */
    EYE_LIGHT(GlslType.VEC2),
    /** What the camera is in: 0 air, 1 water, 2 lava, 3 powder snow. */
    EYE_FLUID(GlslType.INT),
    /** How strong night vision is, 0 to 1; a conduit's sight under water counts. */
    NIGHT_VISION(GlslType.FLOAT),
    /** How strong blindness is, 0 to 1. */
    BLINDNESS(GlslType.FLOAT),
    /** How strong the darkness effect is, 0 to 1. */
    DARKNESS(GlslType.FLOAT),
    /** The brightness setting of the video options, 0 to 1. */
    BRIGHTNESS(GlslType.FLOAT),
    /** Seconds the last frame took. */
    FRAME_TIME(GlslType.FLOAT),
    /** Counts frames, and starts again at 720720. */
    FRAME_COUNT(GlslType.INT);

    /** What every one's uniform name starts with. */
    public static final String UNIFORM_PREFIX = "kg_World_";
    /** Every one's {@link #id}. */
    public static final List<String> IDS = Stream.of(values()).map(WorldValue::id).toList();

    private static final Map<String, WorldValue> BY_UNIFORM = new HashMap<>();

    static {
        for (WorldValue value : values()) BY_UNIFORM.put(value.uniform, value);
    }

    private final GlslType type;
    private final String id;
    private final String uniform;

    WorldValue(GlslType type) {
        this.type = type;
        this.id = camelCase(name());
        this.uniform = UNIFORM_PREFIX + id;
    }

    public GlslType type() {
        return type;
    }

    /** What a graph saves: the constant's name in camel case ({@code sunDirection}). */
    public String id() {
        return id;
    }

    /** The uniform a graph reads it from. */
    public String uniform() {
        return uniform;
    }

    /** The value with this {@link #id}, or {@link #SUN_DIRECTION} when there is none. */
    public static WorldValue byId(@Nullable String id) {
        int index = id == null ? -1 : IDS.indexOf(id);
        return index < 0 ? SUN_DIRECTION : values()[index];
    }

    @Nullable
    public static WorldValue byUniform(String uniform) {
        return BY_UNIFORM.get(uniform);
    }

    private static String camelCase(String name) {
        StringBuilder sb = new StringBuilder();
        for (String word : name.toLowerCase(Locale.ROOT).split("_")) {
            sb.append(sb.isEmpty() ? word : Character.toUpperCase(word.charAt(0)) + word.substring(1));
        }
        return sb.toString();
    }
}
