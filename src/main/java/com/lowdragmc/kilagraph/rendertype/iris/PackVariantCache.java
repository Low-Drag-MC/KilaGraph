package com.lowdragmc.kilagraph.rendertype.iris;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Pack variants by pipeline, then by (spec hash, key). No Iris types, so the rules are unit-testable.
 *
 * <ul>
 *     <li>Everything is dropped when the pipeline generation changes: Iris destroys every pipeline, and with them
 *     every variant, before it bumps the generation. Each dropped value is handed to the drop listener, for what
 *     Iris does not own (a build still compiling).</li>
 *     <li>Pipelines are told apart by identity: Iris keeps one live pipeline per dimension.</li>
 *     <li>Each pipeline gets a serial that is never reused, even across generations, so names built from it never
 *     collide with a stage another live pipeline still has in vanilla's stage cache.</li>
 *     <li>Within a pipeline's life an entry goes only when its owner {@linkplain #remove removes} it; a failed entry
 *     stays until then, so its name is never retried.</li>
 * </ul>
 */
final class PackVariantCache<K, V> {

    private final Map<Object, Table<K, V>> tables = new IdentityHashMap<>();
    private final Consumer<V> dropped;
    private boolean hasGeneration;
    private int generation;
    private int nextSerial = 1;

    PackVariantCache() {
        this(value -> {});
    }

    PackVariantCache(Consumer<V> dropped) {
        this.dropped = dropped;
    }

    Table<K, V> table(Object pipeline, int generation) {
        validate(generation);
        Table<K, V> table = tables.get(pipeline);
        if (table == null) {
            table = new Table<>(nextSerial++);
            tables.put(pipeline, table);
        }
        return table;
    }

    /** Drops everything if {@code generation} is not the one the tables were made in. */
    void validate(int generation) {
        if (hasGeneration && generation == this.generation) return;
        for (Table<K, V> table : tables.values()) table.entries.values().forEach(dropped);
        tables.clear();
        this.generation = generation;
        hasGeneration = true;
    }

    /**
     * Takes every entry for {@code hash} out of the tables, without the drop listener, after dropping the tables of a
     * past generation.
     */
    List<V> remove(long hash, int generation) {
        validate(generation);
        List<V> removed = new ArrayList<>();
        for (Table<K, V> table : tables.values()) {
            table.entries.entrySet().removeIf(entry -> {
                if (entry.getKey().hash() != hash) return false;
                removed.add(entry.getValue());
                return true;
            });
        }
        return removed;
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
