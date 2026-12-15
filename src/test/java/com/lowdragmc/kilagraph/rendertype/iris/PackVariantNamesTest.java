package com.lowdragmc.kilagraph.rendertype.iris;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PackVariantNamesTest {

    @Test
    void nameCarriesKeySerialAndFullHash() {
        assertEquals("entities_cutout_kgv_3_00000000000000ff", PackVariantNames.name("entities_cutout", 3, 0xffL));
        assertEquals("shadow_entities_cutout_kgv_12_ffffffffffffffff",
                PackVariantNames.name("shadow_entities_cutout", 12, -1L));
    }

    @Test
    void hexIsSixteenLowercaseDigits() {
        assertEquals("0000000000000000", PackVariantNames.hex(0));
        assertEquals("8000000000000000", PackVariantNames.hex(Long.MIN_VALUE));
        assertEquals("0123456789abcdef", PackVariantNames.hex(0x0123456789abcdefL));
    }

    @Test
    void namesDifferPerPipelineAndPerHash() {
        assertNotEquals(PackVariantNames.name("entities_cutout", 1, 7), PackVariantNames.name("entities_cutout", 2, 7));
        assertNotEquals(PackVariantNames.name("entities_cutout", 1, 7), PackVariantNames.name("entities_cutout", 1, 8));
        assertNotEquals(PackVariantNames.name("entities_cutout", 1, 7), PackVariantNames.name("entities_solid", 1, 7));
    }

    @Test
    void namesAreResourcePathSafe() {
        assertTrue(PackVariantNames.isPathSafe(PackVariantNames.name("entities_eyes_trans", 1, 0x9e3779b97f4a7c15L)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "Entities", "a:b", "a b", "a#b"})
    void unsafePaths(String name) {
        assertFalse(PackVariantNames.isPathSafe(name));
    }

    @Test
    void nonAsciiIsUnsafe() {
        assertFalse(PackVariantNames.isPathSafe("a" + (char) 0xe4));
    }

    @ParameterizedTest
    @ValueSource(strings = {"a", "a_b", "a/b.c-d", "0123456789"})
    void safePaths(String name) {
        assertTrue(PackVariantNames.isPathSafe(name));
    }

    @Test
    void rejectsAKeyNameThatIsNotAPath() {
        assertThrows(IllegalArgumentException.class, () -> PackVariantNames.name("Entities:Cutout", 1, 1));
    }

    @Test
    void hashIsFnv1a64() {
        assertEquals(0xcbf29ce484222325L, PackVariantNames.hash64(""));
        assertEquals(0xaf63dc4c8601ec8cL, PackVariantNames.hash64("a"));
        assertEquals(0x85944171f73967e8L, PackVariantNames.hash64("foobar"));
    }

    @Test
    void hashIsStableAndContentSensitive() {
        String glsl = "vec4 kgv_albedo(vec2 kgv_uv) { return vec4(1.0); }\n";
        assertEquals(PackVariantNames.hash64(glsl), PackVariantNames.hash64(new StringBuilder(glsl)));
        assertNotEquals(PackVariantNames.hash64(glsl), PackVariantNames.hash64(glsl.replace("1.0", "0.5")));
        assertNotEquals(PackVariantNames.hash64(String.valueOf((char) 0xe9)), PackVariantNames.hash64("e"));
    }
}
