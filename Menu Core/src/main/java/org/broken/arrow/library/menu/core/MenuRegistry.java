package org.broken.arrow.library.menu.core;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;

/** Owner-scoped, renderer-independent catalog with atomic validated generations. */
public final class MenuRegistry<T> {
    private Map<String, T> definitions = Map.of();

    /** Creates an empty catalog on the owner's UI thread. */
    public MenuRegistry() { }

    /**
     * Validates every candidate before publishing any change. Caller owns the UI thread.
     * @param candidates complete next generation
     * @param validator trusted definition validator
     */
    public void replaceAll(Map<String, T> candidates, Consumer<T> validator) {
        Objects.requireNonNull(validator);
        if (candidates.size() > 1024) throw new IllegalArgumentException("Too many menu definitions");
        Map<String, T> next = new LinkedHashMap<>();
        candidates.forEach((key, value) -> {
            if (key == null || !key.matches("[a-z0-9_.-]{1,128}")) throw new IllegalArgumentException("Invalid menu ID: " + key);
            validator.accept(Objects.requireNonNull(value));
            next.put(key, value);
        });
        definitions = Map.copyOf(next);
    }

    /**
     * Looks up a registered definition.
     * @param id menu identifier
     * @return definition if registered
     */
    public Optional<T> find(String id) { return Optional.ofNullable(definitions.get(id)); }

    /** @return current immutable generation */
    public Map<String, T> snapshot() { return definitions; }

    /** Clears this owner's catalog. */
    public void clear() { definitions = Map.of(); }
}
