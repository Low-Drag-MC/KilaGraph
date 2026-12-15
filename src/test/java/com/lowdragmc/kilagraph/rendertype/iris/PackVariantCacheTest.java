package com.lowdragmc.kilagraph.rendertype.iris;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

class PackVariantCacheTest {

    private final PackVariantCache<String, String> cache = new PackVariantCache<>();

    @Test
    void samePipelineAndGenerationKeepsItsTable() {
        Object pipeline = new Object();
        var table = cache.table(pipeline, 0);
        table.put(1, "entities_cutout", "variant");
        assertSame(table, cache.table(pipeline, 0));
        assertEquals("variant", cache.table(pipeline, 0).get(1, "entities_cutout"));
    }

    @Test
    void entriesAreKeyedByHashAndKey() {
        var table = cache.table(new Object(), 0);
        table.put(1, "entities_cutout", "a");
        table.put(2, "entities_cutout", "b");
        table.put(1, "entities_translucent", "c");
        assertEquals("a", table.get(1, "entities_cutout"));
        assertEquals("b", table.get(2, "entities_cutout"));
        assertEquals("c", table.get(1, "entities_translucent"));
        assertNull(table.get(2, "entities_translucent"));
        assertEquals(3, table.size());
    }

    @Test
    void failedEntriesStayCached() {
        var table = cache.table(new Object(), 0);
        table.put(1, "entities_cutout", "FAILED");
        assertEquals("FAILED", table.get(1, "entities_cutout"));
    }

    @Test
    void pipelinesAreToldApartByIdentity() {
        String a = new String("pipeline");
        String b = new String("pipeline");
        var tableA = cache.table(a, 0);
        var tableB = cache.table(b, 0);
        tableA.put(1, "entities_cutout", "a");
        assertNull(tableB.get(1, "entities_cutout"));
        assertNotEquals(tableA.serial(), tableB.serial());
        assertEquals(2, cache.pipelines());
    }

    @Test
    void generationChangeDropsEverything() {
        Object pipeline = new Object();
        Object other = new Object();
        cache.table(pipeline, 0).put(1, "entities_cutout", "old");
        cache.table(other, 0).put(1, "entities_cutout", "old");

        var fresh = cache.table(pipeline, 1);
        assertNull(fresh.get(1, "entities_cutout"));
        assertEquals(1, cache.pipelines(), "the other pipeline was dropped too");
        assertNull(cache.table(other, 1).get(1, "entities_cutout"));
    }

    @Test
    void serialsAreNeverReused() {
        Object pipeline = new Object();
        int first = cache.table(pipeline, 0).serial();
        int second = cache.table(new Object(), 0).serial();
        int afterReload = cache.table(pipeline, 1).serial();
        int afterReloadBack = cache.table(pipeline, 0).serial();
        assertNotEquals(first, second);
        assertNotEquals(first, afterReload, "the same pipeline object after a generation change is a new table");
        assertNotEquals(second, afterReload);
        assertNotEquals(afterReload, afterReloadBack);
    }

    @Test
    void firstGenerationCanBeAnyValue() {
        Object pipeline = new Object();
        var table = cache.table(pipeline, 42);
        table.put(1, "k", "v");
        assertEquals("v", cache.table(pipeline, 42).get(1, "k"));
    }
}
