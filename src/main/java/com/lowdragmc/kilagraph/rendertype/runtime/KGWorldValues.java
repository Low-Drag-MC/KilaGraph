package com.lowdragmc.kilagraph.rendertype.runtime;

import com.lowdragmc.kilagraph.rendertype.compiler.WorldValue;
import com.lowdragmc.kilagraph.rendertype.iris.PackWorld;
import com.lowdragmc.lowdraglib2.LDLib2;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

/**
 * Computes the {@link WorldValue}s graphs read, each the first time it is asked for in a frame, so a value no graph
 * reads costs nothing (but the wetness, which has to be followed). Without a level (an editor opened from the title
 * screen) it is a dry noon.
 *
 * <p>Computed here with a shader pack on too, by the rules Iris computes its own uniforms by
 * ({@code CommonUniforms}, {@code CelestialUniforms}, {@code WorldTimeUniforms}) and with the pack's sun path and
 * drying times: so a graph reads the same thing in the pack's programs, in its own, and in a host's (a particle).</p>
 *
 * <p>Render thread.</p>
 */
public final class KGWorldValues {

    private static final Logger LOGGER = LogUtils.getLogger();
    // as OptiFine and Iris count: divisible by every small number, so frame % n has no jump at the end
    private static final int FRAME_COUNT_WRAP = 720720;
    // Iris's defaults, in tenths of a second
    private static final float[] DEFAULT_HALF_LIVES = {600f, 200f};

    private static final float[][] VALUES = new float[WorldValue.values().length][];
    // the frame each value was computed in
    private static final long[] COMPUTED = new long[WorldValue.values().length];

    private static long frame = 1;
    private static long frameAt = System.nanoTime();
    private static float frameSeconds;
    private static float wetness;
    // the level wetness is followed in; compared only, and let go of with the level
    @Nullable
    private static ClientLevel wetnessLevel;
    private static boolean packBroken;

    private KGWorldValues() {}

    /** Client only, once. */
    public static void init() {
        NeoForge.EVENT_BUS.addListener((RenderFrameEvent.Pre event) -> nextFrame());
    }

    private static void nextFrame() {
        frame++;
        long now = System.nanoTime();
        frameSeconds = (now - frameAt) * 1e-9f;
        frameAt = now;
        followRain(Minecraft.getInstance());
    }

    /**
     * Moves the wetness towards the rain. Every frame, whoever reads it: what first shows after the rain has stopped is
     * as wet as the ground around it. Starts at what the rain is as a level is joined.
     */
    private static void followRain(Minecraft mc) {
        ClientLevel level = mc.level;
        float rain = rain(level, mc.getTimer().getGameTimeDeltaPartialTick(false));
        if (level == null || level != wetnessLevel) {
            wetness = rain;
            wetnessLevel = level;
        } else if (wetness != rain) {
            wetness = follow(wetness, rain, halfLives()[rain > wetness ? 0 : 1] * 0.1f, frameSeconds);
        }
    }

    /** The value's components now; an integer one as a float. Not to be changed. */
    public static float[] get(WorldValue value) {
        int i = value.ordinal();
        if (COMPUTED[i] != frame || VALUES[i] == null) {
            VALUES[i] = compute(value);
            COMPUTED[i] = frame;
        }
        return VALUES[i];
    }

    private static float[] compute(WorldValue value) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        float partial = mc.getTimer().getGameTimeDeltaPartialTick(false);
        return switch (value) {
            case SUN_DIRECTION -> sunDirection(timeOfDay(level, partial), sunPathRotation());
            case MOON_DIRECTION -> negate(sunDirection(timeOfDay(level, partial), sunPathRotation()));
            case LIGHT_DIRECTION -> {
                float timeOfDay = timeOfDay(level, partial);
                float[] sun = sunDirection(timeOfDay, sunPathRotation());
                yield sunAngle(timeOfDay) <= 0.5f ? sun : negate(sun);
            }
            case SUN_ANGLE -> of(sunAngle(timeOfDay(level, partial)));
            case DAY_TIME -> of(level == null ? 6000 : dayTime(level));
            case DAY -> of(level == null ? 0 : level.getDayTime() / 24000L);
            case MOON_PHASE -> of(level == null ? 0 : level.getMoonPhase());
            case SKY_COLOR -> {
                Entity camera = mc.getCameraEntity();
                if (level == null || camera == null) yield new float[]{0.47f, 0.65f, 1f};
                var color = level.getSkyColor(camera.position(), partial);
                yield new float[]{(float) color.x, (float) color.y, (float) color.z};
            }
            case RAIN -> of(rain(level, partial));
            case THUNDER -> of(level == null ? 0f : saturate(level.getThunderLevel(partial)));
            case WETNESS -> of(wetness);
            case EYE_LIGHT -> {
                Entity camera = mc.getCameraEntity();
                if (level == null || camera == null) yield new float[]{0f, 1f};
                BlockPos eye = BlockPos.containing(camera.getX(), camera.getEyeY(), camera.getZ());
                yield new float[]{level.getBrightness(LightLayer.BLOCK, eye) / 15f,
                        level.getBrightness(LightLayer.SKY, eye) / 15f};
            }
            case EYE_FLUID -> of(level == null ? 0 : switch (mc.gameRenderer.getMainCamera().getFluidInCamera()) {
                case WATER -> 1;
                case LAVA -> 2;
                case POWDER_SNOW -> 3;
                default -> 0;
            });
            case NIGHT_VISION -> of(nightVision(mc, partial));
            case BLINDNESS -> {
                MobEffectInstance effect = effect(mc, MobEffects.BLINDNESS);
                yield of(effect == null ? 0f : effect.isInfiniteDuration() ? 1f : saturate(effect.getDuration() / 20f));
            }
            case DARKNESS -> {
                MobEffectInstance effect = effect(mc, MobEffects.DARKNESS);
                yield of(effect == null ? 0f : effect.getBlendFactor((LivingEntity) mc.getCameraEntity(), partial));
            }
            case BRIGHTNESS -> of(mc.options.gamma().get().floatValue());
            // vanilla's own count is in milliseconds, and gives up on a long frame
            case FRAME_TIME -> of(frameSeconds);
            case FRAME_COUNT -> of(frame % FRAME_COUNT_WRAP);
        };
    }

    // ---- sun ---------------------------------------------------------------------------------

    private static float timeOfDay(@Nullable ClientLevel level, float partial) {
        return level == null ? 0f : level.getTimeOfDay(partial);
    }

    /**
     * Where the sun is: vanilla's sky turns it about the south axis from straight up, {@code timeOfDay} of a turn, and
     * a pack tilts that circle by {@code pathRotation} degrees first.
     *
     * @param timeOfDay {@link Level#getTimeOfDay}: 0 at noon, 0.5 at midnight
     */
    static float[] sunDirection(float timeOfDay, float pathRotation) {
        double angle = timeOfDay * Math.PI * 2.0;
        double tilt = Math.toRadians(pathRotation);
        return new float[]{(float) -Math.sin(angle), (float) (Math.cos(angle) * Math.cos(tilt)),
                (float) (-Math.cos(angle) * Math.sin(tilt))};
    }

    static float sunAngle(float timeOfDay) {
        return timeOfDay < 0.75f ? timeOfDay + 0.25f : timeOfDay - 0.75f;
    }

    /** The time of day; a dimension stuck at one time is at it, but the Nether and the End go on counting. */
    private static long dayTime(ClientLevel level) {
        long time = level.getDayTime() % 24000L;
        if (level.dimension() == Level.NETHER || level.dimension() == Level.END) return time;
        return level.dimensionType().fixedTime().orElse(time);
    }

    private static float sunPathRotation() {
        if (!LDLib2.isIrisLoaded() || packBroken) return 0f;
        try {
            return PackWorld.sunPathRotation();
        } catch (LinkageError e) {
            broken(e);
            return 0f;
        }
    }

    // ---- weather -----------------------------------------------------------------------------

    private static float rain(@Nullable ClientLevel level, float partial) {
        return level == null ? 0f : saturate(level.getRainLevel(partial));
    }

    /** {@code from} after {@code seconds} of halving its distance to {@code to} every {@code halfLife} seconds. */
    static float follow(float from, float to, float halfLife, float seconds) {
        if (halfLife <= 0f) return to;
        return to + (from - to) * (float) Math.pow(0.5, seconds / halfLife);
    }

    private static float[] halfLives() {
        if (LDLib2.isIrisLoaded() && !packBroken) {
            try {
                float[] pack = PackWorld.wetnessHalfLives();
                if (pack != null) return pack;
            } catch (LinkageError e) {
                broken(e);
            }
        }
        return DEFAULT_HALF_LIVES;
    }

    // an Iris whose internals moved: reading the world must not throw every frame
    private static void broken(LinkageError e) {
        packBroken = true;
        LOGGER.error("[KilaGraph] graphs read the sun and the wetness of the world without its shader pack: {}",
                e.toString());
    }

    // ---- the camera's eyes ---------------------------------------------------------------------

    @Nullable
    private static MobEffectInstance effect(Minecraft mc, Holder<MobEffect> effect) {
        return mc.getCameraEntity() instanceof LivingEntity living ? living.getEffect(effect) : null;
    }

    private static float nightVision(Minecraft mc, float partial) {
        // getNightVisionScale reads the effect without asking whether there is one
        if (effect(mc, MobEffects.NIGHT_VISION) != null) {
            float scale = GameRenderer.getNightVisionScale((LivingEntity) mc.getCameraEntity(), partial);
            if (scale > 0f) return saturate(scale);
        }
        if (mc.player != null && mc.player.hasEffect(MobEffects.CONDUIT_POWER)) return saturate(mc.player.getWaterVision());
        return 0f;
    }

    private static float[] of(float v) {
        return new float[]{v};
    }

    private static float[] negate(float[] v) {
        return new float[]{-v[0], -v[1], -v[2]};
    }

    private static float saturate(float v) {
        return Math.clamp(v, 0f, 1f);
    }
}
