package com.lowdragmc.kilagraph.rendertype.iris;

import com.mojang.blaze3d.systems.RenderSystem;
import net.irisshaders.iris.vulkan.VulkanCommandBridge;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL31;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties;

import java.nio.ByteBuffer;

/**
 * Compiles a GLSL string purely to <em>validate</em> it — the safety net that keeps a bad KilaGraph injection from
 * ever reaching (and breaking) the shaderpack's real program compile. Used at two layers:
 * {@code IrisSurfaceRegistry.register} validates each <b>new surface</b> standalone (reject → passthrough id 0, other
 * surfaces unaffected), and {@code IrisShaderInjector} the <b>whole injected source</b> (fail → hand Iris the untouched
 * original).
 *
 * <p>With the compiler the pack's program goes through: the driver on OpenGL, shaderc on Vulkan — for OpenGL's rules,
 * since Iris moves the loose uniforms into blocks only afterwards.</p>
 *
 * <p>Both call sites run on the render thread (material build; Iris's pack compile). Without a device (headless unit
 * tests) validation is skipped and the source accepted.</p>
 */
final class IrisGlslValidator {

    @Nullable private static IrisShaderInjector.Limits fragmentLimits, vertexLimits;

    private IrisGlslValidator() {}

    private static boolean vulkan() {
        return "Vulkan".equals(RenderSystem.getDevice().getDeviceInfo().backendName());
    }

    /** The device's room for uniform blocks and samplers in a fragment (or vertex) shader; unlimited without one. */
    static IrisShaderInjector.Limits limits(boolean fragment) {
        if (fragmentLimits == null) {
            try {
                if (vulkan()) {
                    fragmentLimits = vertexLimits = vulkanLimits();
                } else {
                    fragmentLimits = new IrisShaderInjector.Limits(GL11.glGetInteger(GL31.GL_MAX_FRAGMENT_UNIFORM_BLOCKS),
                            GL11.glGetInteger(GL20.GL_MAX_TEXTURE_IMAGE_UNITS));
                    vertexLimits = new IrisShaderInjector.Limits(GL11.glGetInteger(GL31.GL_MAX_VERTEX_UNIFORM_BLOCKS),
                            GL11.glGetInteger(GL20.GL_MAX_VERTEX_TEXTURE_IMAGE_UNITS));
                }
            } catch (Throwable noDevice) {
                return IrisShaderInjector.Limits.NONE;
            }
        }
        return fragment ? fragmentLimits : vertexLimits;
    }

    private static IrisShaderInjector.Limits vulkanLimits() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var properties = VkPhysicalDeviceProperties.calloc(stack);
            VK10.vkGetPhysicalDeviceProperties(VulkanCommandBridge.getDevice().vkDevice().getPhysicalDevice(), properties);
            var limits = properties.limits();
            // A combined sampler takes one of each.
            return new IrisShaderInjector.Limits(atMostMax(limits.maxPerStageDescriptorUniformBuffers()),
                    Math.min(atMostMax(limits.maxPerStageDescriptorSamplers()),
                            atMostMax(limits.maxPerStageDescriptorSampledImages())));
        }
    }

    /** An unsigned limit as an int. */
    private static int atMostMax(int unsigned) {
        return unsigned < 0 ? Integer.MAX_VALUE : unsigned;
    }

    /** @return {@code null} when {@code source} compiles as a fragment shader, or validation is unavailable; else the
     *  compiler's log. */
    @Nullable
    static String compileFragmentError(String source) {
        return compileError(source, true);
    }

    /** {@link #compileFragmentError} for the vertex stage. */
    @Nullable
    static String compileVertexError(String source) {
        return compileError(source, false);
    }

    /**
     * The compile error the injection brought into {@code injected}; {@code null} when it compiles — or when the
     * {@code original} doesn't either, which leaves nothing to judge it by.
     */
    @Nullable
    static String injectionError(String injected, String original, boolean fragment) {
        String error = compileError(injected, fragment);
        return error == null || compileError(original, fragment) != null ? null : error;
    }

    @Nullable
    private static String compileError(String source, boolean fragment) {
        if (!RenderSystem.isOnRenderThread()) return null;
        boolean vulkan;
        try {
            vulkan = vulkan();
            if (!vulkan) GL.getCapabilities();
        } catch (Throwable noDevice) {
            return null;
        }
        return vulkan ? shadercError(source, fragment) : driverError(source, fragment);
    }

    @Nullable
    private static String driverError(String source, boolean fragment) {
        int shader = GL20.glCreateShader(fragment ? GL20.GL_FRAGMENT_SHADER : GL20.GL_VERTEX_SHADER);
        if (shader == 0) return null; // the driver refused a shader object: can't validate, accept
        try {
            GL20.glShaderSource(shader, source);
            GL20.glCompileShader(shader);
            if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) == GL11.GL_TRUE) return null;
            String log = GL20.glGetShaderInfoLog(shader);
            return log.isBlank() ? "(no driver info log)" : log;
        } finally {
            GL20.glDeleteShader(shader);
        }
    }

    @Nullable
    private static String shadercError(String source, boolean fragment) {
        long compiler = Shaderc.shaderc_compiler_initialize();
        long options = Shaderc.shaderc_compile_options_initialize();
        long result = 0;
        // Not the CharSequence overload: a pack's source doesn't fit LWJGL's stack.
        ByteBuffer text = MemoryUtil.memUTF8(source, false);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            Shaderc.shaderc_compile_options_set_target_env(options, Shaderc.shaderc_target_env_opengl,
                    Shaderc.shaderc_env_version_opengl_4_5);
            Shaderc.shaderc_compile_options_set_auto_bind_uniforms(options, true);
            Shaderc.shaderc_compile_options_set_auto_map_locations(options, true);
            result = Shaderc.shaderc_compile_into_spv(compiler, text,
                    fragment ? Shaderc.shaderc_glsl_fragment_shader : Shaderc.shaderc_glsl_vertex_shader,
                    stack.UTF8("kilagraph"), stack.UTF8("main"), options);
            if (result == 0 || Shaderc.shaderc_result_get_compilation_status(result)
                    == Shaderc.shaderc_compilation_status_success) return null;
            return Shaderc.shaderc_result_get_error_message(result);
        } finally {
            MemoryUtil.memFree(text);
            if (result != 0) Shaderc.shaderc_result_release(result);
            Shaderc.shaderc_compile_options_release(options);
            Shaderc.shaderc_compiler_release(compiler);
        }
    }
}
