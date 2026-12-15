package com.lowdragmc.kilagraph.rendertype.iris;

import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;

/**
 * Pack variants by pipeline, then by (spec hash, key). No Iris types, so the rules are unit-testable.
 *
 * <ul>
 *     <li>Everything is dropped when the pipeline generation changes: Iris destroys every pipeline, and with them
 *     every variant, before it bumps the generation.</li>
 *     <li>Pipelines are told apart by identity: Iris keeps one live pipeline per dimension.</li>
 *     <li>Each pipeline gets a serial that is never reused, even across generations, so names built from it never
 *     collide with a stage another live pipeline still has in vanilla's stage cache.</li>
 *     <li>No eviction within a pipeline's life; a failed entry stays, so its name is never retried.</li>
 * </ul>
 */
final class PackVariantCache<K, V> {

    private final Map<Object, Table<K, V>> tables = new IdentityHashMap<>();
    private boolean hasGeneration;
    private int generation;
    private int nextSerial = 1;

    Table<K, V> table(Object pipeline, int generation) {
        if (!hasGeneration || generation != this.generation) {
            tables.clear();
            this.generation = generation;
            hasGeneration = true;
        }
        Table<K, V> table = tables.get(pipeline);
        if (table == null) {
            table = new Table<>(nextSerial++);
            tables.put(pipeline, table);
        }
        return table;
    }

    int pipelines() {
        return tables.size();
    }

    static final class Table<K, V> {
        private final int serial;
        private final Map<Entry<K>, V> entries = new HashMap<>();

        private Table(int serial) {
            this.serial = serial;
        }

        int serial() {
            return serial;
        }

        @Nullable
        V get(long hash, K key) {
            return entries.get(new Entry<>(hash, key));
        }

        void put(long hash, K key, V value) {
            entries.put(new Entry<>(hash, key), value);
        }

        int size() {
            return entries.size();
        }
    }

    private record Entry<K>(long hash, K key) {}
}
