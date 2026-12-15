package com.lowdragmc.kilagraph.rendertype.iris;

import net.irisshaders.iris.pipeline.transform.PatchShaderType;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;

import java.util.EnumMap;
import java.util.Map;

/**
 * The variant {@link PackVariants} is building, handed to {@code ShaderCreatorMixin}. It is set only around
 * the one {@code createShader} call that builds it, so every other program Iris builds is left alone.
 */
@ApiStatus.Internal
public final class PackVariantRequest {

    // Render thread only, like everything that builds Iris programs.
    @Nullable
    private static PackVariantRequest current;

    private final String name;
    private final PackVariantSpec spec;
    private boolean hookRan;
    private long patchNanos;
    private long rewriteNanos;

    PackVariantRequest(String name, PackVariantSpec spec) {
        this.name = name;
        this.spec = spec;
    }

    static void begin(PackVariantRequest request) {
        if (current != null) throw new IllegalStateException("already building pack variant " + current.name);
        current = request;
    }

    static void end() {
        current = null;
    }

    /** The request for the program Iris is building under {@code programName}, if it is ours. */
    @Nullable
    public static PackVariantRequest claim(String programName) {
        PackVariantRequest request = current;
        return request != null && request.name.equals(programName) ? request : null;
    }

    /** Applies the spec to a copy of Iris's patched sources. */
    public Map<PatchShaderType, String> rewrite(Map<PatchShaderType, String> patched, long patchNanos) {
        hookRan = true;
        this.patchNanos = patchNanos;
        if (patched == null) return null;
        long start = System.nanoTime();
        // Never write into the patched map: it is TransformPatcher's cache entry, shared with the pack's own program.
        Map<PatchShaderType, String> out = new EnumMap<>(PatchShaderType.class);
        out.putAll(patched);
        String vertex = patched.get(PatchShaderType.VERTEX);
        if (vertex != null) out.put(PatchShaderType.VERTEX, spec.vertex().apply(vertex));
        String fragment = patched.get(PatchShaderType.FRAGMENT);
        if (fragment != null) out.put(PatchShaderType.FRAGMENT, spec.fragment().apply(fragment));
        rewriteNanos = System.nanoTime() - start;
        return out;
    }

    boolean hookRan() {
        return hookRan;
    }

    long patchNanos() {
        return patchNanos;
    }

    long rewriteNanos() {
        return rewriteNanos;
    }
}
