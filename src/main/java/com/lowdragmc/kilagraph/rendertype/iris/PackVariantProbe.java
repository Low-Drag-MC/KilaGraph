package com.lowdragmc.kilagraph.rendertype.iris;

import com.lowdragmc.kilagraph.rendertype.iris.PackSamplerRewriter.Role;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.logging.LogUtils;
import net.irisshaders.iris.Iris;
import net.irisshaders.iris.pipeline.programs.ShaderKey;
import net.minecraft.client.renderer.ShaderInstance;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL31;
import org.lwjgl.opengl.GL32;
import org.lwjgl.opengl.GL40;
import org.lwjgl.system.MemoryStack;
import org.slf4j.Logger;

import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.UnaryOperator;

/**
 * Builds a recognisable test variant of a pack program and measures it, for the shader-pack sweep: albedo reads
 * become magenta (keeping the texture's alpha, so cutouts still cut), normal-map reads a flat normal, specular-map
 * reads zero. Each probe also logs one {@code [KilaGraph][PackVariantProbe]} line.
 *
 * <p>Same rules as {@link PackVariants#get}: Iris installed, render thread, not between {@code apply()} and
 * {@code clear()}.</p>
 */
public final class PackVariantProbe {

    /** The keys the probe is meant for: what an entity renderer draws with under a pack. */
    public static final List<ShaderKey> KEYS = List.of(ShaderKey.ENTITIES_CUTOUT, ShaderKey.ENTITIES_SOLID,
            ShaderKey.ENTITIES_TRANSLUCENT, ShaderKey.ENTITIES_EYES_TRANS, ShaderKey.SHADOW_ENTITIES_CUTOUT);

    /** Pack samplers checked after link: one still active means a read the rewrite did not recognise. */
    public static final List<String> WATCHED_SAMPLERS = List.of("gtexture", "tex", "gcolor", "normals", "specular");

    private static final Logger LOGGER = LogUtils.getLogger();

    // Iris does not know this sampler, so never assigns it a unit: it reads unit 0, where Iris binds the albedo.
    // Reading the alpha through it rather than gtexture keeps gtexture's liveness a measure of missed reads.
    private static final String ALBEDO_SAMPLER = "kgv_probe_tex";
    private static final Map<Role, String> FUNCTIONS = Map.of(
            Role.ALBEDO, "kgv_probe_albedo",
            Role.NORMALS, "kgv_probe_normals",
            Role.SPECULAR, "kgv_probe_specular");
    private static final String DECLARATIONS = "uniform sampler2D " + ALBEDO_SAMPLER + ";\n"
            + PackSamplerRewriter.forwardDeclarations(FUNCTIONS.get(Role.ALBEDO))
            + PackSamplerRewriter.forwardDeclarations(FUNCTIONS.get(Role.NORMALS))
            + PackSamplerRewriter.forwardDeclarations(FUNCTIONS.get(Role.SPECULAR));
    private static final String DEFINITIONS =
            "vec4 " + FUNCTIONS.get(Role.ALBEDO) + "(vec2 kgv_uv) { return vec4(1.0, 0.0, 1.0, texture("
                    + ALBEDO_SAMPLER + ", kgv_uv).a); }\n"
            + PackSamplerRewriter.argumentOverloads(FUNCTIONS.get(Role.ALBEDO))
            + "vec4 " + FUNCTIONS.get(Role.NORMALS) + "(vec2 kgv_uv) { return vec4(0.5, 0.5, 1.0, 1.0); }\n"
            + PackSamplerRewriter.argumentOverloads(FUNCTIONS.get(Role.NORMALS))
            + "vec4 " + FUNCTIONS.get(Role.SPECULAR) + "(vec2 kgv_uv) { return vec4(0.0); }\n"
            + PackSamplerRewriter.argumentOverloads(FUNCTIONS.get(Role.SPECULAR));
    private static final long HASH = PackVariantNames.hash64("kilagraph:pack_variant_probe\n" + DECLARATIONS + DEFINITIONS);

    // Rewrite counts and what was left by variant name: the rewrite only runs when the variant is built, later probes
    // hit the cache.
    private static final Map<String, Map<Role, Integer>> SITES = new HashMap<>();
    private static final Map<String, Map<String, Integer>> RESIDUAL = new HashMap<>();

    private PackVariantProbe() {}

    /**
     * @param pack                 the shader pack's name
     * @param variant              the program name; empty when unavailable
     * @param rewrittenSites       call sites redirected per sampler role
     * @param residualReads        reads of the roles' samplers the rewrite left, in either stage
     *                             ({@link PackSamplerRewriter#residualReads})
     * @param liveSamplers         {@link #WATCHED_SAMPLERS} still active after link (empty unless linked); a size
     *                             query alone keeps one active
     * @param activeSamplerUnits   texture units the variant's active samplers take, -1 unless linked
     * @param maxTextureImageUnits {@code GL_MAX_TEXTURE_IMAGE_UNITS}
     * @param shader               the variant, to draw with; null unless linked
     */
    public record Result(ShaderKey key, String pack, PackVariant.Status status, String variant, @Nullable String error,
                         Map<Role, Integer> rewrittenSites, Map<String, Integer> residualReads,
                         List<String> liveSamplers, int activeSamplerUnits,
                         int maxTextureImageUnits, PackVariantTimings timings, @Nullable ShaderInstance shader) {

        public boolean linked() {
            return status == PackVariant.Status.READY;
        }

        public int sites(Role role) {
            return rewrittenSites.getOrDefault(role, 0);
        }

        /** One {@code key=value} line, parsed by the sweep script. */
        public String logLine() {
            StringBuilder sites = new StringBuilder();
            for (Role role : Role.values()) {
                if (!sites.isEmpty()) sites.append(',');
                sites.append(role.name().toLowerCase(Locale.ROOT)).append(':').append(sites(role));
            }
            return String.format(Locale.ROOT, "[KilaGraph][PackVariantProbe] pack=%s key=%s status=%s linked=%s "
                            + "variant=%s sites=%s residual=%s live=%s samplers=%d/%d patch_ms=%.3f rewrite_ms=%.3f "
                            + "compile_ms=%.3f total_ms=%.3f error=%s",
                    quote(pack), key.getName(), status, linked(), variant.isEmpty() ? "-" : variant, sites,
                    residual(), liveSamplers.isEmpty() ? "-" : String.join(",", liveSamplers), activeSamplerUnits,
                    maxTextureImageUnits, timings.patchNanos() / 1e6, timings.rewriteNanos() / 1e6,
                    timings.compileNanos() / 1e6, timings.totalNanos() / 1e6, quote(error == null ? "" : error));
        }

        /** {@link #residualReads} as {@code fn(sampler):n,…}, {@code -} when none. */
        public String residual() {
            if (residualReads.isEmpty()) return "-";
            StringBuilder text = new StringBuilder();
            residualReads.forEach((read, n) -> text.append(text.isEmpty() ? "" : ",").append(read).append(':').append(n));
            return text.toString();
        }
    }

    /** Builds (or reuses) the probe variant of {@code key}, measures it and logs the result. */
    public static Result probe(ShaderKey key) {
        Map<Role, Integer> sites = new EnumMap<>(Role.class);
        Map<String, Integer> residual = new TreeMap<>();
        PackVariant variant = PackVariants.get(key, spec(key, sites, residual));
        if (!sites.isEmpty() && !variant.name().isEmpty()) {
            SITES.put(variant.name(), Collections.unmodifiableMap(new EnumMap<>(sites)));
            RESIDUAL.put(variant.name(), Collections.unmodifiableMap(new TreeMap<>(residual)));
        }
        List<String> live = List.of();
        int activeUnits = -1;
        if (variant.ready() && variant.shader() != null) {
            int program = variant.shader().getId();
            live = liveSamplers(program);
            activeUnits = activeSamplerUnits(program);
        }
        Result result = new Result(key, String.valueOf(Iris.getCurrentPackName()), variant.status(), variant.name(),
                variant.error(), SITES.getOrDefault(variant.name(), Map.of()),
                RESIDUAL.getOrDefault(variant.name(), Map.of()), live, activeUnits,
                GlStateManager._getInteger(GL20.GL_MAX_TEXTURE_IMAGE_UNITS), variant.timings(), variant.shader());
        LOGGER.info(result.logLine());
        return result;
    }

    /** {@link #probe} for every key in {@link #KEYS}. */
    public static List<Result> probeAll() {
        List<Result> results = new ArrayList<>(KEYS.size());
        for (ShaderKey key : KEYS) results.add(probe(key));
        return results;
    }

    /** The probe variant of {@code key} to draw with, built if needed; null if it cannot be built. Owned by Iris. */
    @Nullable
    public static ShaderInstance shader(ShaderKey key) {
        return PackVariants.get(key, spec(key, new EnumMap<>(Role.class), new TreeMap<>())).shader();
    }

    private static PackVariantSpec spec(ShaderKey key, Map<Role, Integer> sitesOut, Map<String, Integer> residualOut) {
        // the vertex stage is left as the pack wrote it; what it reads is only counted
        UnaryOperator<String> vertex = source -> {
            PackSamplerRewriter.residualReads(source, FUNCTIONS.keySet())
                    .forEach((read, n) -> residualOut.merge("vsh:" + read, n, Integer::sum));
            return source;
        };
        return new PackVariantSpec(HASH, key.isShadow(), vertex, source -> {
            PackSamplerRewriter.Redirect redirect = PackSamplerRewriter.redirect(source, FUNCTIONS);
            sitesOut.putAll(redirect.sites());
            PackSamplerRewriter.residualReads(redirect.source(), FUNCTIONS.keySet())
                    .forEach((read, n) -> residualOut.merge("fsh:" + read, n, Integer::sum));
            return PackSamplerRewriter.inject(redirect.source(), DECLARATIONS, DEFINITIONS);
        });
    }

    private static List<String> liveSamplers(int program) {
        List<String> live = new ArrayList<>();
        for (String sampler : WATCHED_SAMPLERS) {
            if (GlStateManager._glGetUniformLocation(program, sampler) != -1) live.add(sampler);
        }
        return live;
    }

    private static int activeSamplerUnits(int program) {
        int count = GlStateManager.glGetProgrami(program, GL20.GL_ACTIVE_UNIFORMS);
        int units = 0;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer size = stack.mallocInt(1);
            IntBuffer type = stack.mallocInt(1);
            for (int i = 0; i < count; i++) {
                GL20.glGetActiveUniform(program, i, size, type);
                if (isSampler(type.get(0))) units += size.get(0);
            }
        }
        return units;
    }

    private static boolean isSampler(int type) {
        return switch (type) {
            case GL20.GL_SAMPLER_1D, GL20.GL_SAMPLER_2D, GL20.GL_SAMPLER_3D, GL20.GL_SAMPLER_CUBE,
                 GL20.GL_SAMPLER_1D_SHADOW, GL20.GL_SAMPLER_2D_SHADOW,
                 GL30.GL_SAMPLER_1D_ARRAY, GL30.GL_SAMPLER_2D_ARRAY, GL30.GL_SAMPLER_1D_ARRAY_SHADOW,
                 GL30.GL_SAMPLER_2D_ARRAY_SHADOW, GL30.GL_SAMPLER_CUBE_SHADOW,
                 GL30.GL_INT_SAMPLER_1D, GL30.GL_INT_SAMPLER_2D, GL30.GL_INT_SAMPLER_3D, GL30.GL_INT_SAMPLER_CUBE,
                 GL30.GL_INT_SAMPLER_1D_ARRAY, GL30.GL_INT_SAMPLER_2D_ARRAY,
                 GL30.GL_UNSIGNED_INT_SAMPLER_1D, GL30.GL_UNSIGNED_INT_SAMPLER_2D, GL30.GL_UNSIGNED_INT_SAMPLER_3D,
                 GL30.GL_UNSIGNED_INT_SAMPLER_CUBE, GL30.GL_UNSIGNED_INT_SAMPLER_1D_ARRAY,
                 GL30.GL_UNSIGNED_INT_SAMPLER_2D_ARRAY,
                 GL31.GL_SAMPLER_2D_RECT, GL31.GL_SAMPLER_2D_RECT_SHADOW, GL31.GL_SAMPLER_BUFFER,
                 GL31.GL_INT_SAMPLER_2D_RECT, GL31.GL_INT_SAMPLER_BUFFER, GL31.GL_UNSIGNED_INT_SAMPLER_2D_RECT,
                 GL31.GL_UNSIGNED_INT_SAMPLER_BUFFER,
                 GL32.GL_SAMPLER_2D_MULTISAMPLE, GL32.GL_INT_SAMPLER_2D_MULTISAMPLE,
                 GL32.GL_UNSIGNED_INT_SAMPLER_2D_MULTISAMPLE, GL32.GL_SAMPLER_2D_MULTISAMPLE_ARRAY,
                 GL32.GL_INT_SAMPLER_2D_MULTISAMPLE_ARRAY, GL32.GL_UNSIGNED_INT_SAMPLER_2D_MULTISAMPLE_ARRAY,
                 GL40.GL_SAMPLER_CUBE_MAP_ARRAY, GL40.GL_SAMPLER_CUBE_MAP_ARRAY_SHADOW,
                 GL40.GL_INT_SAMPLER_CUBE_MAP_ARRAY, GL40.GL_UNSIGNED_INT_SAMPLER_CUBE_MAP_ARRAY -> true;
            default -> false;
        };
    }

    private static String quote(String text) {
        return '"' + text.replace("\\", "\\\\").replace("\"", "\\\"").replace("\r", "").replace("\n", "\\n") + '"';
    }
}
