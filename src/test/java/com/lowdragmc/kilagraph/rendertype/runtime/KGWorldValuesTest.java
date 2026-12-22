package com.lowdragmc.kilagraph.rendertype.runtime;

import com.lowdragmc.kilagraph.rendertype.compiler.WorldValue;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class KGWorldValuesTest {

    /** The turns vanilla's sky draws the sun with, with the tilt Iris puts between them ({@code CelestialUniforms}). */
    @Test
    void sunIsWhereTheSkyDrawsIt() {
        for (float tilt : new float[]{0f, -40f, 25f}) {
            for (float time = 0f; time < 1f; time += 0.0625f) {
                Vector3f sky = new Matrix4f()
                        .rotateY((float) Math.toRadians(-90.0))
                        .rotateZ((float) Math.toRadians(tilt))
                        .rotateX((float) (time * Math.PI * 2.0))
                        .transformDirection(0f, 1f, 0f, new Vector3f());
                float[] sun = KGWorldValues.sunDirection(time, tilt);
                String at = "time " + time + ", tilt " + tilt;
                assertEquals(sky.x, sun[0], 1e-5f, at);
                assertEquals(sky.y, sun[1], 1e-5f, at);
                assertEquals(sky.z, sun[2], 1e-5f, at);
            }
        }
    }

    /** Noon is a quarter in, and the sun is up exactly while the angle is under a half. */
    @Test
    void sunAngleStartsAtSunrise() {
        assertEquals(0.25f, KGWorldValues.sunAngle(0f), 1e-6f);
        assertEquals(0.5f, KGWorldValues.sunAngle(0.25f), 1e-6f);
        assertEquals(0.75f, KGWorldValues.sunAngle(0.5f), 1e-6f);
        assertEquals(0f, KGWorldValues.sunAngle(0.75f), 1e-6f);
        for (float time = 0.01f; time < 1f; time += 0.02f) {
            float angle = KGWorldValues.sunAngle(time);
            assertEquals(KGWorldValues.sunDirection(time, 0f)[1] > 0f, angle < 0.5f, "time " + time);
        }
    }

    /** Following does not depend on how often it is asked: a graph on screen now and then sees the same wetness. */
    @Test
    void wetnessHalvesTheDistance() {
        assertEquals(0.5f, KGWorldValues.follow(0f, 1f, 60f, 60f), 1e-6f);
        assertEquals(0.25f, KGWorldValues.follow(1f, 0f, 20f, 40f), 1e-6f);
        float stepped = 0f;
        for (int i = 0; i < 600; i++) stepped = KGWorldValues.follow(stepped, 1f, 60f, 0.1f);
        assertEquals(0.5f, stepped, 1e-4f);
        assertEquals(1f, KGWorldValues.follow(0f, 1f, 0f, 0f), 0f);
    }

    @Test
    void valuesAreFoundByWhatIsSaved() {
        assertEquals("sunDirection", WorldValue.SUN_DIRECTION.id());
        assertEquals("rain", WorldValue.RAIN.id());
        assertEquals("kg_World_dayTime", WorldValue.DAY_TIME.uniform());
        for (WorldValue value : WorldValue.values()) {
            assertSame(value, WorldValue.byId(value.id()));
            assertSame(value, WorldValue.byUniform(value.uniform()));
            assertTrue(KGBuiltinUniforms.manages(value.uniform()));
        }
        assertFalse(KGBuiltinUniforms.manages("ModelViewMat"));
        assertSame(WorldValue.SUN_DIRECTION, WorldValue.byId("gone"));
        assertNull(WorldValue.byUniform("kg_Time"));
        assertTrue(WorldValue.IDS.stream().distinct().count() == WorldValue.values().length);
    }
}
