package com.lowdragmc.kilagraph.rendertype.iris;

import net.irisshaders.iris.gl.blending.BlendModeOverride;
import net.irisshaders.iris.gl.blending.BufferBlendInformation;
import net.irisshaders.iris.pipeline.transform.PatchShaderType;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * The variant {@link PackVariants} is linking, handed to {@code ShaderCreatorMixin} (the sources) and
 * {@code ShaderInstanceMixin} (the program linked in the background). It is set only around the one
 * {@code createShader} call that builds it, so every other program Iris builds is left alone.
 */
@ApiStatus.Internal
public final class PackVariantRequest {

    // Render thread only, like everything that builds Iris programs.
    @Nullable
    private static PackVariantRequest current;

    private final String name;
    private final PackVariantSpec spec;
    private final Map<PatchShaderType, String> compiledFrom;
    private final Map<PatchShaderType, String> compiled;
    private final Runnable dropPrecompiled;
    private boolean hookRan;
    private boolean blendHookRan;
    private boolean bufferBlendHookRan;
    private boolean mismatched;
    /** A program linked in the background from the precompiled stages, for Iris to take instead of its own; or 0. */
    private int linked;
    private boolean adopted;

    /**
     * @param compiledFrom     the patched sources the precompiled stages were rewritten from
     * @param compiled         their rewrite, which the precompiled stages were compiled from
     * @param dropPrecompiled  takes the precompiled stages out of vanilla's stage cache, so the ones Iris compiles
     *                         from the returned sources are used instead
     */
    PackVariantRequest(String name, PackVariantSpec spec, Map<PatchShaderType, String> compiledFrom,
                       Map<PatchShaderType, String> compiled, Runnable dropPrecompiled) {
        this.name = name;
        this.spec = spec;
        this.compiledFrom = compiledFrom;
        this.compiled = compiled;
        this.dropPrecompiled = dropPrecompiled;
    }

    static void begin(PackVariantRequest request) {
        if (current != null) throw new IllegalStateException("already building pack variant " + current.name);
        current = request;
    }

    static void end() {
        current = null;
    }

    /** Whether a variant is being built: everything else asked of a {@code ShaderInstance} can wait for this. */
    public static boolean active() {
        return current != null;
    }

    /** The request for the program Iris is building under {@code programName}, if it is ours. */
    @Nullable
    public static PackVariantRequest claim(String programName) {
        PackVariantRequest request = current;
        return request != null && request.name.equals(programName) ? request : null;
    }

    /**
     * The sources to build instead of Iris's patched ones: the precompiled rewrite when Iris patched the same
     * sources it was made from, else a fresh rewrite (and the precompiled stages are dropped).
     */
    public Map<PatchShaderType, String> rewrite(Map<PatchShaderType, String> patched) {
        hookRan = true;
        if (patched == null) return null;
        if (patched.equals(compiledFrom)) return compiled;
        mismatched = true;
        dropPrecompiled.run();
        return rewrite(spec, patched);
    }

    /** Applies {@code spec} to a copy of {@code patched}. */
    static Map<PatchShaderType, String> rewrite(PackVariantSpec spec, Map<PatchShaderType, String> patched) {
        // Never write into the patched map: it is TransformPatcher's cache entry, shared with the pack's own program.
        Map<PatchShaderType, String> copy = new EnumMap<>(PatchShaderType.class);
        copy.putAll(patched);
        return spec.rewrite().apply(copy);
    }

    /** Offers Iris a program linked from the precompiled stages, with the attribute bindings Iris gives its own. */
    void offer(int program) {
        linked = program;
    }

    /**
     * The program the {@code ShaderInstance} being built under {@code programName} takes instead of creating one, or 0:
     * the one {@link #offer offered}, once, and only while the precompiled stages are the ones being built (Iris's
     * sources went through {@link #rewrite} and no {@linkplain #mismatched() mismatch} compiled others).
     */
    public static int adopt(String programName) {
        PackVariantRequest request = claim(programName);
        if (request == null || request.linked == 0 || request.adopted || !request.hookRan || request.mismatched) {
            return 0;
        }
        request.adopted = true;
        return request.linked;
    }

    /** Whether {@code program}, being built under {@code programName}, is the one {@link #adopt adopted}: linked already. */
    public static boolean adopted(String programName, int program) {
        PackVariantRequest request = claim(programName);
        return request != null && request.adopted && request.linked == program;
    }

    boolean adopted() {
        return adopted;
    }

    /**
     * The program blend to build the variant with, given the one Iris picked: none when it draws with the draw's own
     * ({@link PackVariantSpec#ownBlend}).
     */
    @Nullable
    public BlendModeOverride blend(@Nullable BlendModeOverride iris) {
        blendHookRan = true;
        return spec.ownBlend() ? null : iris;
    }

    /**
     * The blends of single buffers to build the variant with, given the pack's. When it draws with the draw's own, only
     * the buffers the pack never blends are left: those hold data rather than colour.
     */
    public List<BufferBlendInformation> bufferBlends(List<BufferBlendInformation> pack) {
        bufferBlendHookRan = true;
        return spec.ownBlend() ? pack.stream().filter(blend -> blend.blendMode() == null).toList() : pack;
    }

    boolean ownBlend() {
        return spec.ownBlend();
    }

    boolean hookRan() {
        return hookRan;
    }

    boolean blendHooksRan() {
        return blendHookRan && bufferBlendHookRan;
    }

    /** Whether Iris patched other sources than the ones the stages were precompiled from. */
    boolean mismatched() {
        return mismatched;
    }
}
