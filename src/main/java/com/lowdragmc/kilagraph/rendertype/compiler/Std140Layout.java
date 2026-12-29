package com.lowdragmc.kilagraph.rendertype.compiler;

import java.nio.ByteBuffer;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jetbrains.annotations.Nullable;

/**
 * A {@code std140} uniform block: its members in declaration order, where each one starts, and how to write them. A
 * gradient or a curve is a struct of {@code vec4}s, which std140 lays out exactly as {@link GradientGlsl#pack} and
 * {@link CurveGlsl#pack} do.
 */
public final class Std140Layout {

    /**
     * @param offset in bytes from the start of the block
     * @param count  how many there are of it as an array, 0 when it is none
     */
    public record Member(String name, GlslType type, int offset, int count) {
    }

    private final Map<String, Member> members = new LinkedHashMap<>();
    private int end;

    /** Adds a member; one already there under that name stays as it is. Returns this. */
    public Std140Layout add(String name, GlslType type) {
        if (members.containsKey(name)) return this;
        int offset = align(end, alignment(type));
        members.put(name, new Member(name, type, offset, 0));
        end = offset + size(type);
        return this;
    }

    /** Adds an array of {@code count}; see {@link #putAt}. */
    public Std140Layout addArray(String name, GlslType type, int count) {
        if (members.containsKey(name)) return this;
        int offset = align(end, 16);
        members.put(name, new Member(name, type, offset, count));
        end = offset + align(size(type), 16) * count;
        return this;
    }

    public boolean isEmpty() {
        return members.isEmpty();
    }

    public Collection<Member> members() {
        return Collections.unmodifiableCollection(members.values());
    }

    @Nullable
    public Member member(String name) {
        return members.get(name);
    }

    /** The size of the block in bytes, a multiple of 16; 0 when it is empty. */
    public int size() {
        return align(end, 16);
    }

    /** The GLSL declaration, members readable by bare name; empty for an empty block, which GLSL does not allow. */
    public String declare(String blockName, int binding) {
        if (members.isEmpty()) return "";
        var sb = new StringBuilder("layout(std140, binding = ").append(binding).append(") uniform ")
                .append(blockName).append(" {\n");
        for (var member : members.values()) {
            sb.append("    ").append(member.type.glsl()).append(' ').append(member.name);
            if (member.count > 0) sb.append('[').append(member.count).append(']');
            sb.append(";\n");
        }
        return sb.append("};\n").toString();
    }

    /**
     * Writes a member's components, given as {@link GlslFormat#components} gives them, into the block starting at
     * {@code base}. A name the block does not have is ignored: nothing reads it.
     */
    public void put(ByteBuffer block, int base, String name, float... components) {
        putAt(block, base, name, 0, components);
    }

    /** {@link #put} for one of an array. */
    public void putAt(ByteBuffer block, int base, String name, int index, float... components) {
        var member = members.get(name);
        if (member == null || index > 0 && index >= member.count) return;
        int at = base + member.offset + index * align(size(member.type), 16);
        int count = Math.min(components.length, size(member.type) / 4);
        boolean integer = member.type == GlslType.INT || member.type == GlslType.BOOL || member.type == GlslType.IVEC3;
        for (int i = 0; i < count; i++, at += 4) {
            if (integer) {
                block.putInt(at, (int) components[i]);
            } else {
                block.putFloat(at, components[i]);
            }
        }
    }

    /** {@link #put} for an integer member, without the way through a float. */
    public void putInts(ByteBuffer block, int base, String name, int... components) {
        var member = members.get(name);
        if (member == null) return;
        for (int i = 0; i < Math.min(components.length, size(member.type) / 4); i++) {
            block.putInt(base + member.offset + i * 4, components[i]);
        }
    }

    private static int align(int value, int alignment) {
        return (value + alignment - 1) / alignment * alignment;
    }

    private static int alignment(GlslType type) {
        return switch (type) {
            case FLOAT, INT, BOOL -> 4;
            case VEC2 -> 8;
            case VEC3, VEC4, IVEC3, MAT4, GRADIENT, CURVE -> 16;
            case SAMPLER2D -> throw new IllegalArgumentException("A sampler is no member of a uniform block");
        };
    }

    private static int size(GlslType type) {
        return switch (type) {
            case FLOAT, INT, BOOL -> 4;
            case VEC2 -> 8;
            case VEC3, IVEC3 -> 12;
            case VEC4 -> 16;
            case MAT4 -> 64;
            case GRADIENT -> GradientGlsl.PACKED_FLOATS * 4;
            case CURVE -> CurveGlsl.PACKED_FLOATS * 4;
            case SAMPLER2D -> 0;
        };
    }
}
