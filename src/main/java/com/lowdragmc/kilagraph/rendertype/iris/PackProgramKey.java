package com.lowdragmc.kilagraph.rendertype.iris;

import net.irisshaders.iris.pipeline.programs.ShaderKey;
import net.irisshaders.iris.shaderpack.loading.ProgramId;

/**
 * One of a pack's programs as a variant is made of it: whose source is taken, and what Iris sets it up as (vertex
 * format, alpha test, fog, lightmap). For nearly all of them that is an Iris {@link ShaderKey}, which names both.
 *
 * <p>Render thread. Links against Iris: only touch it when Iris is installed.</p>
 */
public final class PackProgramKey {

    private static final PackProgramKey[] OF_IRIS = ofIris();

    /**
     * The pack's program for what is see-through in the terrain (water, stained glass, ice), compiled for the vertices
     * of an entity: what a surface that blends is drawn with in a pack that gives its entities no blending
     * ({@link PackSurfaceKeys}). Set up as the terrain's is but for the format: no alpha test and a lightmap. The
     * pack is told the block is one it does not know.
     */
    public static final PackProgramKey WATER_AS_ENTITY =
            new PackProgramKey(ShaderKey.ENTITIES_SOLID, ProgramId.Water, "entities_water", OF_IRIS.length);

    /** How many there are; {@link #index} is below it. */
    static final int COUNT = OF_IRIS.length + 1;

    private final ShaderKey setup;
    private final ProgramId source;
    private final String name;
    private final int index;

    private PackProgramKey(ShaderKey setup, ProgramId source, String name, int index) {
        this.setup = setup;
        this.source = source;
        this.name = name;
        this.index = index;
    }

    /** The program Iris itself draws under {@code key}. */
    public static PackProgramKey of(ShaderKey key) {
        return OF_IRIS[key.ordinal()];
    }

    private static PackProgramKey[] ofIris() {
        ShaderKey[] keys = ShaderKey.values();
        PackProgramKey[] all = new PackProgramKey[keys.length];
        for (ShaderKey key : keys) {
            all[key.ordinal()] = new PackProgramKey(key, key.getProgram(), key.getName(), key.ordinal());
        }
        return all;
    }

    /** What Iris builds it as. */
    public ShaderKey setup() {
        return setup;
    }

    /** The pack's program it is built from, or the one Iris falls back to where the pack has none. */
    public ProgramId source() {
        return source;
    }

    public String name() {
        return name;
    }

    public boolean isShadow() {
        return setup.isShadow();
    }

    /** Whether it is a program for blocks drawing an entity. */
    boolean terrainAsEntity() {
        return this == WATER_AS_ENTITY;
    }

    int index() {
        return index;
    }

    @Override
    public String toString() {
        return name;
    }
}
