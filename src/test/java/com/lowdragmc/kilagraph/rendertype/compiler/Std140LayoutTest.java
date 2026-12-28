package com.lowdragmc.kilagraph.rendertype.compiler;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.jupiter.api.Test;

/** Where {@link Std140Layout} puts the members of a uniform block. */
class Std140LayoutTest {
    private static int offset(Std140Layout layout, String name) {
        return layout.member(name).offset();
    }

    @Test
    void followsStd140() {
        var layout = new Std140Layout().add("a", GlslType.FLOAT).add("b", GlslType.VEC2).add("c", GlslType.VEC3)
                .add("d", GlslType.FLOAT).add("e", GlslType.INT).add("f", GlslType.MAT4).add("g", GlslType.BOOL).add("h", GlslType.VEC4);
        assertEquals(0, offset(layout, "a"));
        assertEquals(8, offset(layout, "b"));
        assertEquals(16, offset(layout, "c"));
        assertEquals(28, offset(layout, "d"), "a scalar goes into what a vec3 leaves");
        assertEquals(32, offset(layout, "e"));
        assertEquals(48, offset(layout, "f"));
        assertEquals(112, offset(layout, "g"));
        assertEquals(128, offset(layout, "h"));
        assertEquals(144, layout.size());
    }

    @Test
    void keepsWhatIsThere() {
        var layout = new Std140Layout().add("a", GlslType.FLOAT).add("a", GlslType.VEC4);
        assertEquals(GlslType.FLOAT, layout.member("a").type());
        assertEquals(16, layout.size());
        assertEquals("", new Std140Layout().declare("Empty", 0));
    }

    @Test
    void writesInPlace() {
        var layout = new Std140Layout().add("a", GlslType.VEC3).add("b", GlslType.INT);
        var block = ByteBuffer.allocate(64).order(ByteOrder.nativeOrder());
        layout.put(block, 32, "a", 1, 2, 3, 4);
        layout.put(block, 32, "b", 7);
        layout.put(block, 32, "nobody", 9);
        assertEquals(3f, block.getFloat(40));
        assertEquals(7, block.getInt(44), "a fourth component does not run into the next member");
        assertEquals(0f, block.getFloat(0));
    }
}
