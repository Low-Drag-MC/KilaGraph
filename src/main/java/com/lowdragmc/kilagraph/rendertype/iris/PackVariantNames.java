package com.lowdragmc.kilagraph.rendertype.iris;

import java.nio.charset.StandardCharsets;
import java.util.HexFormat;

/**
 * Program names and content hashes for pack variants.
 *
 * <p>Vanilla caches compiled shader stages globally by program name ({@code Program.Type.getPrograms()}), and a
 * {@code ShaderInstance} reuses a cached stage of the same name instead of compiling its own source. A variant
 * named like a live program would silently be that program, and closing either would delete the shared stage. So
 * the name carries the pipeline's serial and the full content hash. It is parsed as a {@code ResourceLocation},
 * hence path characters only.</p>
 */
public final class PackVariantNames {

    public static final String SEPARATOR = "_kgv_";

    private static final long FNV64_OFFSET = 0xcbf29ce484222325L;
    private static final long FNV64_PRIME = 0x100000001b3L;

    private PackVariantNames() {}

    /** {@code <keyName>_kgv_<pipelineSerial>_<16 hex digits of hash>}. */
    public static String name(String keyName, int pipelineSerial, long hash) {
        String name = keyName + SEPARATOR + pipelineSerial + "_" + hex(hash);
        if (!isPathSafe(name)) throw new IllegalArgumentException("not a valid program name: " + name);
        return name;
    }

    public static String hex(long hash) {
        return HexFormat.of().toHexDigits(hash);
    }

    /** Whether {@code name} is a valid {@code ResourceLocation} path: {@code [a-z0-9_./-]+}. */
    public static boolean isPathSafe(String name) {
        if (name.isEmpty()) return false;
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '.' || c == '/' || c == '-';
            if (!ok) return false;
        }
        return true;
    }

    /** 64-bit FNV-1a of the UTF-8 bytes: stable across runs and JVMs, unlike {@code String.hashCode}. */
    public static long hash64(CharSequence content) {
        long hash = FNV64_OFFSET;
        for (byte b : content.toString().getBytes(StandardCharsets.UTF_8)) {
            hash ^= b & 0xff;
            hash *= FNV64_PRIME;
        }
        return hash;
    }
}
