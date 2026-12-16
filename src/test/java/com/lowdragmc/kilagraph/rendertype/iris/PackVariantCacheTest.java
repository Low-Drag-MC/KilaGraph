package com.lowdragmc.kilagraph.rendertype.iris;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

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
    void droppedEntriesAreHandedToTheListenerOnce() {
        List<String> dropped = new ArrayList<>();
        var listening = new PackVariantCache<String, String>(dropped::add);
        listening.table(new Object(), 0).put(1, "a", "va");
        listening.table(new Object(), 0).put(2, "b", "vb");
        listening.validate(0);
        assertEquals(List.of(), dropped, "same generation: nothing dropped");
        listening.validate(1);
        assertEquals(Set.of("va", "vb"), Set.copyOf(dropped));
        assertEquals(0, listening.pipelines());
        listening.validate(2);
        assertEquals(2, dropped.size(), "an empty cache drops nothing more");
    }

    @Test
    void validateAloneDropsWithoutMakingATable() {
        Object pipeline = new Object();
        cache.table(pipeline, 0).put(1, "k", "v");
        cache.validate(1);
        assertEquals(0, cache.pipelines());
        assertNull(cache.table(pipeline, 1).get(1, "k"));
    }

    @Test
    void removeTakesOneHashFromEveryPipelineWithoutTheListener() {
        List<String> dropped = new ArrayList<>();
        var listening = new PackVariantCache<String, String>(dropped::add);
        Object overworld = new Object();
        Object nether = new Object();
        listening.table(overworld, 0).put(1, "solid", "o1s");
        listening.table(overworld, 0).put(1, "shadow", "o1h");
        listening.table(overworld, 0).put(2, "solid", "o2s");
        listening.table(nether, 0).put(1, "solid", "n1s");
        assertEquals(Set.of("o1s", "o1h", "n1s"), Set.copyOf(listening.remove(1, 0)));
        assertEquals(List.of(), dropped, "removed entries are the caller's, not dropped");
        assertNull(listening.table(overworld, 0).get(1, "solid"));
        assertEquals("o2s", listening.table(overworld, 0).get(2, "solid"));
        assertEquals(List.of(), listening.remove(1, 0), "nothing left for that hash");
    }

    @Test
    void removeAfterAReloadDropsThePastTablesInsteadOfReturningThem() {
        List<String> dropped = new ArrayList<>();
        var listening = new PackVariantCache<String, String>(dropped::add);
        listening.table(new Object(), 0).put(1, "solid", "old");
        // the old pipeline's variants went with it: never handed back to be freed a second time
        assertEquals(List.of(), listening.remove(1, 1));
        assertEquals(List.of("old"), dropped);
    }

    @Test
    void firstGenerationCanBeAnyValue() {
        Object pipeline = new Object();
        var table = cache.table(pipeline, 42);
        table.put(1, "k", "v");
        assertEquals("v", cache.table(pipeline, 42).get(1, "k"));
    }
}
