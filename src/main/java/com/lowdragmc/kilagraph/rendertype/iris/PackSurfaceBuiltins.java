package com.lowdragmc.kilagraph.rendertype.iris;

import com.lowdragmc.kilagraph.rendertype.compiler.GlslType;
import com.lowdragmc.kilagraph.rendertype.compiler.WorldValue;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Where the built-in values a surface reads ({@code CompiledSurface#vertexBuiltins} / {@code fragmentBuiltins}) come
 * from inside a pack's program.
 *
 * <p>The per-draw matrices and vanilla state Iris already gives every gbuffer program read Iris's own uniforms, which
 * vanilla's {@code setDefaultUniforms} and Iris's {@code ExtendedShader.apply} set for the pass being drawn (the
 * shadow pass included). The rest are uniforms of our own that {@link PackSurfaceProgram#bind} sets per draw.</p>
 */
public final class PackSurfaceBuiltins {

    public enum Source {
        /** An Iris uniform, declared by the variant only when the pack's program does not already. */
        IRIS,
        /** A constant expression. */
        CONSTANT,
        /** A uniform of the variant's own, set by {@link PackSurfaceProgram} per draw. */
        BOUND
    }

    /**
     * @param glsl the Iris uniform, constant expression or own uniform the graph's name stands for
     */
    public record Builtin(String name, GlslType type, Source source, String glsl) {
        /** Whether the graph's name needs a {@code #define} to reach {@link #glsl}. */
        public boolean renamed() {
            return !name.equals(glsl);
        }
    }

    private static final Map<String, Builtin> TABLE = new LinkedHashMap<>();

    static {
        iris("ModelViewMat", GlslType.MAT4, "iris_ModelViewMat");
        iris("ProjMat", GlslType.MAT4, "iris_ProjMat");
        iris("TextureMat", GlslType.MAT4, "iris_TextureMat");
        iris("ColorModulator", GlslType.VEC4, "iris_ColorModulator");
        iris("GlintAlpha", GlslType.FLOAT, "iris_GlintAlpha");
        iris("FogStart", GlslType.FLOAT, "iris_FogStart");
        iris("FogEnd", GlslType.FLOAT, "iris_FogEnd");
        iris("FogColor", GlslType.VEC4, "iris_FogColor");
        // ExtendedShader.apply inverts the pass's own matrices into these
        iris("kg_IModelViewMat", GlslType.MAT4, "iris_ModelViewMatInverse");
        iris("kg_IProjMat", GlslType.MAT4, "iris_ProjMatInverse");
        // a chunk offset is terrain's; entity programs draw without one
        TABLE.put("ModelOffset", new Builtin("ModelOffset", GlslType.VEC3, Source.CONSTANT, "vec3(0.0)"));
        // not in Iris's uniform list, so vanilla's setDefaultUniforms cannot reach them
        bound("GameTime", GlslType.FLOAT, "kgh_GameTime");
        bound("ScreenSize", GlslType.VEC2, "kgh_ScreenSize");
        bound("Light0_Direction", GlslType.VEC3, "kgh_Light0_Direction");
        bound("Light1_Direction", GlslType.VEC3, "kgh_Light1_Direction");
        bound("kg_Time", GlslType.FLOAT, "kg_Time");
        bound("kg_ViewMat", GlslType.MAT4, "kg_ViewMat");
        bound("kg_IViewMat", GlslType.MAT4, "kg_IViewMat");
        bound("kg_CameraBlockPos", GlslType.VEC3, "kg_CameraBlockPos");
        bound("kg_CameraBlockPosInt", GlslType.IVEC3, "kg_CameraBlockPosInt");
        bound("kg_CameraOffset", GlslType.VEC3, "kg_CameraOffset");
        for (WorldValue value : WorldValue.values()) bound(value.uniform(), value.type(), value.uniform());
    }

    private PackSurfaceBuiltins() {}

    private static void iris(String name, GlslType type, String uniform) {
        TABLE.put(name, new Builtin(name, type, Source.IRIS, uniform));
    }

    private static void bound(String name, GlslType type, String uniform) {
        TABLE.put(name, new Builtin(name, type, Source.BOUND, uniform));
    }

    /** The built-in a surface reads under {@code name}, or null when a pack's program has no source for it. */
    @Nullable
    public static Builtin get(String name) {
        return TABLE.get(name);
    }
}
