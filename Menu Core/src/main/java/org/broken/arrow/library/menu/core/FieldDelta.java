package org.broken.arrow.library.menu.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiPredicate;
import java.util.function.ToIntFunction;

/** Computes field-level changes from complete ordered snapshots without hardcoded protocol indices. */
public final class FieldDelta {
    /** Utility class; instances are not required. */
    private FieldDelta() { }

    /**
     * Computes a conservative delta, falling back to the full snapshot if the schema differs.
     * The caller is responsible for obtaining a complete snapshot, including default/reset values.
     * @param <T> field type
     * @param previous last successfully submitted snapshot
     * @param current new complete snapshot
     * @param index authoritative field index extractor
     * @param equivalent comparison of types and values
     * @return ordered changed fields, or the full snapshot for the initial frame/schema change
     */
    public static <T> List<T> between(List<T> previous, List<T> current, ToIntFunction<T> index, BiPredicate<T, T> equivalent) {
        if (previous.size() != current.size() || previous.isEmpty()) return List.copyOf(current);
        Map<Integer, T> old = new HashMap<>(previous.size());
        for (T field : previous) if (old.put(index.applyAsInt(field), field) != null) return List.copyOf(current);
        List<T> changed = new ArrayList<>();
        for (T field : current) {
            T before = old.remove(index.applyAsInt(field));
            if (before == null) return List.copyOf(current);
            if (!equivalent.test(before, field)) changed.add(field);
        }
        return List.copyOf(changed);
    }
}
