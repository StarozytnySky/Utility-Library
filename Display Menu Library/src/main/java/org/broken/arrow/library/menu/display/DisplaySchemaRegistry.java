package org.broken.arrow.library.menu.display;

import org.broken.arrow.library.menu.core.MenuData;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/** Owner-scoped, load-time schema extensions which compile into the validated built-in Display schema. */
public final class DisplaySchemaRegistry {
    private final Map<String, Extension> extensions = new LinkedHashMap<>();

    /** Supported immutable parameter types; no implicit string-to-number conversion. */
    public enum ParameterType { STRING, BOOLEAN, INTEGER, NUMBER }

    /** Creates an independent registry. Registration and compilation belong to the owner's configuration thread. */
    public DisplaySchemaRegistry() { }

    /**
     * Registers a named, pure configuration compiler. Every declared parameter is required; normal YAML
     * properties may override the expansion. Compilers must not perform I/O or access live players.
     * @param key namespaced extension identifier
     * @param parameters exact scalar argument schema
     * @param compiler trusted owner callback producing built-in schema properties
     */
    public void register(String key, Map<String, ParameterType> parameters, Function<Map<String, ?>, Map<String, ?>> compiler) {
        if (key == null || !key.matches("[a-z0-9_.-]+:[a-z0-9_./-]+") || key.length() > 128
                || extensions.size() >= 128 || extensions.containsKey(key))
            throw new IllegalArgumentException("Invalid or duplicate Display schema extension: " + key);
        Map<String, ParameterType> schema = Map.copyOf(parameters);
        if (schema.size() > 32 || schema.keySet().stream().anyMatch(name -> name.equals("id") || !name.matches("[a-z][a-z0-9_]{0,47}")))
            throw new IllegalArgumentException("Invalid extension parameter schema");
        extensions.put(key, new Extension(schema, Objects.requireNonNull(compiler)));
    }

    /**
     * Resolves one registered extension into a detached, bounded property tree.
     * @param key registered extension identifier
     * @param parameters exact configured scalar arguments
     * @return immutable schema tree, still subject to the normal YAML compiler
     */
    public Map<String, Object> expand(String key, Map<String, ?> parameters) {
        Extension extension = extensions.get(key);
        if (extension == null) throw new IllegalArgumentException("Unknown Display schema extension: " + key);
        Map<String, ?> arguments = MenuData.snapshot(parameters);
        if (!arguments.keySet().equals(extension.parameters().keySet()))
            throw new IllegalArgumentException("Incorrect parameters for Display schema extension: " + key);
        extension.parameters().forEach((name, type) -> {
            if (!matches(type, arguments.get(name))) throw new IllegalArgumentException("Invalid extension parameter: " + name);
        });
        return copyMap(Objects.requireNonNull(extension.compiler().apply(arguments)), 0, new int[] {0});
    }

    /**
     * Verifies an exact scalar category after the general menu scalar validation.
     * @param type declared category
     * @param value validated scalar
     * @return whether the scalar matches its category
     */
    private static boolean matches(ParameterType type, Object value) {
        return switch (type) {
            case STRING -> value instanceof String;
            case BOOLEAN -> value instanceof Boolean;
            case INTEGER -> value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long;
            case NUMBER -> value instanceof Number;
        };
    }

    /**
     * Copies a terminal built-in schema tree; recursive directives and unbounded output are not allowed.
     * @param source callback-owned property map
     * @param depth current tree depth
     * @param budget shared output counter
     * @return immutable ordered property map
     */
    private static Map<String, Object> copyMap(Map<?, ?> source, int depth, int[] budget) {
        if (depth > 24 || source.size() > 256) throw new IllegalArgumentException("Display schema extension output too complex");
        Map<String, Object> result = new LinkedHashMap<>();
        source.forEach((key, value) -> {
            if (!(key instanceof String name) || !name.matches("[A-Za-z0-9_-]{1,128}")
                    || name.equals("Use_Extension") || name.equals("Use_Template") || name.equals("Parameters"))
                throw new IllegalArgumentException("Invalid extension output property: " + key);
            result.put(name, copyValue(value, depth + 1, budget));
        });
        return Collections.unmodifiableMap(result);
    }

    /**
     * Copies scalar, list or section values within a shared output budget.
     * @param value callback-owned value
     * @param depth current nesting depth
     * @param budget shared output counter
     * @return detached schema value
     */
    private static Object copyValue(Object value, int depth, int[] budget) {
        if (depth > 24 || ++budget[0] > 2048) throw new IllegalArgumentException("Display schema extension output limit exceeded");
        if (value instanceof Map<?, ?> map) return copyMap(map, depth, budget);
        if (value instanceof List<?> list) {
            if (list.size() > 256) throw new IllegalArgumentException("Display schema extension list too large");
            List<Object> copy = new ArrayList<>(list.size());
            for (Object element : list) copy.add(copyValue(element, depth + 1, budget));
            return List.copyOf(copy);
        }
        return MenuData.scalar(value);
    }

    /** Immutable extension contract; compiler code is supplied only by the owning plugin. */
    private record Extension(Map<String, ParameterType> parameters, Function<Map<String, ?>, Map<String, ?>> compiler) { }
}
