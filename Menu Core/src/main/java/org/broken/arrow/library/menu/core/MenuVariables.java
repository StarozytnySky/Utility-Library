package org.broken.arrow.library.menu.core;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Immutable view-local values with a fixed, typed declaration schema. */
public record MenuVariables(Map<String, ?> values) {
    /**
     * Freezes a bounded scalar map with names suitable for prefixed bindings.
     * @param values declared variable values
     */
    public MenuVariables {
        values = MenuData.snapshot(values);
        if (values.size() > 32 || values.keySet().stream().anyMatch(key -> !key.matches("[a-z][a-z0-9_]{0,47}")))
            throw new IllegalArgumentException("Invalid menu variables");
    }

    /** @return an empty immutable variable set */
    public static MenuVariables empty() { return new MenuVariables(Map.of()); }

    /**
     * Replaces a declared value without changing its type or adding a new key.
     * @param key declared variable name
     * @param value new typed scalar
     * @return updated immutable variables
     */
    public MenuVariables set(String key, Object value) {
        Object old = require(key);
        MenuData.scalar(value);
        if (old.getClass() != value.getClass()) throw new IllegalArgumentException("Variable type mismatch: " + key);
        if (old.equals(value)) return this;
        Map<String, Object> next = new LinkedHashMap<>(values);
        next.put(key, value);
        return new MenuVariables(next);
    }

    /**
     * Parses a trusted YAML action literal as the declared variable type.
     * @param key declared variable name
     * @param literal configured string literal
     * @return updated immutable variables
     */
    public MenuVariables setLiteral(String key, String literal) {
        Objects.requireNonNull(literal);
        Object old = require(key);
        Object value;
        if (old instanceof String) value = literal;
        else if (old instanceof Boolean) {
            if (!literal.equals("true") && !literal.equals("false")) throw new IllegalArgumentException("Expected boolean literal");
            value = Boolean.valueOf(literal);
        } else if (old instanceof Byte) value = Byte.valueOf(literal);
        else if (old instanceof Short) value = Short.valueOf(literal);
        else if (old instanceof Integer) value = Integer.valueOf(literal);
        else if (old instanceof Long) value = Long.valueOf(literal);
        else if (old instanceof Float) value = Float.valueOf(literal);
        else if (old instanceof Double) value = Double.valueOf(literal);
        else throw new IllegalArgumentException("Unsupported variable type");
        return set(key, value);
    }

    /**
     * Inverts a declared boolean variable.
     * @param key declared variable name
     * @return updated immutable variables
     */
    public MenuVariables toggle(String key) {
        if (!(require(key) instanceof Boolean flag)) throw new IllegalArgumentException("Expected boolean variable: " + key);
        return set(key, !flag);
    }

    /**
     * Resolves a declared value or rejects an unknown name.
     * @param key variable name
     * @return current immutable scalar
     */
    private Object require(String key) {
        Object value = values.get(key);
        if (value == null) throw new IllegalArgumentException("Unknown variable: " + key);
        return value;
    }
}
