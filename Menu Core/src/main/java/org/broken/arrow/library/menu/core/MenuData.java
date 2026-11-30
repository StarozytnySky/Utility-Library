package org.broken.arrow.library.menu.core;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/** Bounded, renderer-independent scalar bindings and declarative data views. */
public final class MenuData {
    /** Prevents utility instantiation. */
    private MenuData() { }

    /** Supported comparisons; missing or incompatible values never satisfy a condition. */
    public enum Operator { EQ, NE, GT, GE, LT, LE, CONTAINS, EXISTS }
    /** Ordering for a view; missing or incompatible values sort last. */
    public enum Order { ASC, DESC }

    /**
     * Freezes a bounded scalar map without retaining mutable plugin objects.
     * @param source source values
     * @return immutable typed values
     */
    public static Map<String, ?> snapshot(Map<String, ?> source) {
        if (source.size() > 128) throw new IllegalArgumentException("Too many data bindings");
        Map<String, ?> result = Map.copyOf(source);
        result.forEach((key, value) -> {
            if (!key.matches("[a-z0-9_-]{1,64}") || key.equals("id")) throw new IllegalArgumentException("Invalid binding: " + key);
            scalar(value);
        });
        return result;
    }

    /**
     * Validates a supported immutable scalar.
     * @param value candidate value
     * @return validated value
     */
    public static Object scalar(Object value) {
        if (value instanceof String text && text.length() <= 4096 || value instanceof Boolean
                || value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long
                || value instanceof Float f && Float.isFinite(f) || value instanceof Double d && Double.isFinite(d)) return value;
        throw new IllegalArgumentException("Unsupported menu scalar");
    }

    /** A single typed condition evaluated against an authoritative data snapshot. */
    public record Condition(String field, Operator operator, Object value) {
        /**
         * Validates the field, operator and literal.
         * @param field field name
         * @param operator comparison operator
         * @param value comparison literal; null only for EXISTS
         */
        public Condition {
            if (field == null || !field.matches("[a-z0-9_-]{1,64}")) throw new IllegalArgumentException("Invalid condition field");
            Objects.requireNonNull(operator);
            if (operator == Operator.EXISTS) {
                if (value != null) throw new IllegalArgumentException("EXISTS does not accept a literal");
            } else scalar(value);
        }

        /**
         * Evaluates the condition without coercing strings to numbers or executing code.
         * @param values trusted data snapshot
         * @return whether the condition matches
         */
        public boolean test(Map<String, ?> values) {
            Object actual = values.get(field);
            if (operator == Operator.EXISTS) return actual != null;
            if (actual == null) return false;
            if (operator == Operator.CONTAINS) return actual instanceof String a && value instanceof String b && a.contains(b);
            Integer comparison = compare(actual, value);
            if (comparison == null) return false;
            return switch (operator) {
                case EQ -> comparison == 0;
                case NE -> comparison != 0;
                case GT -> comparison > 0;
                case GE -> comparison >= 0;
                case LT -> comparison < 0;
                case LE -> comparison <= 0;
                default -> false;
            };
        }
    }

    /** An immutable named view specification using AND filters and a stable optional sort. */
    public record View(List<Condition> filters, String sortField, Order order) {
        /**
         * Validates the bounded view specification.
         * @param filters conditions applied to each row
         * @param sortField optional scalar field, or empty for provider order
         * @param order sort direction
         */
        public View {
            filters = List.copyOf(filters);
            if (filters.size() > 32 || sortField == null || !sortField.isEmpty() && !sortField.matches("[a-z0-9_-]{1,64}"))
                throw new IllegalArgumentException("Invalid data view");
            Objects.requireNonNull(order);
        }

        /**
         * Filters and sorts a snapshot without resolving any item models.
         * @param <T> row type
         * @param rows authorized rows
         * @param values scalar accessor
         * @return immutable visible data order
         */
        public <T> List<T> apply(List<T> rows, Function<T, Map<String, ?>> values) {
            var result = new ArrayList<T>();
            for (T row : rows) if (filters.stream().allMatch(condition -> condition.test(values.apply(row)))) result.add(row);
            if (!sortField.isEmpty()) result.sort(Comparator.comparing(row -> values.apply(row).get(sortField), (a, b) -> ordered(a, b, order)));
            return List.copyOf(result);
        }
    }

    /**
     * Compares compatible scalar types, including mixed integral and decimal numbers.
     * @param a first value
     * @param b second value
     * @return comparison or null for incompatible values
     */
    private static Integer compare(Object a, Object b) {
        if (a instanceof Number x && b instanceof Number y) return new BigDecimal(x.toString()).compareTo(new BigDecimal(y.toString()));
        if (a instanceof String x && b instanceof String y) return x.compareTo(y);
        if (a instanceof Boolean x && b instanceof Boolean y) return x.compareTo(y);
        return null;
    }

    /**
     * Establishes a total ordering with missing values last, even in descending order.
     * @param a first value
     * @param b second value
     * @param order direction
     * @return comparison
     */
    private static int ordered(Object a, Object b, Order order) {
        if (a == null || b == null) return a == b ? 0 : a == null ? 1 : -1;
        Integer comparison = compare(a, b);
        if (comparison == null) return Integer.compare(rank(a), rank(b));
        return order == Order.ASC ? comparison : -Integer.signum(comparison);
    }

    /**
     * Orders incompatible scalar categories consistently.
     * @param value validated scalar
     * @return category rank
     */
    private static int rank(Object value) { return value instanceof Number ? 0 : value instanceof String ? 1 : 2; }
}
