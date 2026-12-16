package com.lowdragmc.kilagraph.rendertype.iris;

import com.mojang.blaze3d.platform.GlStateManager;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL31;
import org.lwjgl.opengl.GL32;
import org.lwjgl.opengl.GL40;
import org.lwjgl.system.MemoryStack;

import java.nio.IntBuffer;
import java.util.LinkedHashMap;
import java.util.Map;

/** What a linked program's active uniforms are. Render thread. */
final class ActiveUniforms {

    private ActiveUniforms() {}

    /** The active sampler uniforms, by name ({@code name[0]} for an array), with how many units each takes. */
    static Map<String, Integer> samplers(int program) {
        int count = GlStateManager.glGetProgrami(program, GL20.GL_ACTIVE_UNIFORMS);
        Map<String, Integer> out = new LinkedHashMap<>();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer size = stack.mallocInt(1);
            IntBuffer type = stack.mallocInt(1);
            for (int i = 0; i < count; i++) {
                String name = GL20.glGetActiveUniform(program, i, size, type);
                if (isSampler(type.get(0))) out.put(name, size.get(0));
            }
        }
        return out;
    }

    static boolean isSampler(int type) {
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
}
