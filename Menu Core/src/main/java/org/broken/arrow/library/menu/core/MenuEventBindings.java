package org.broken.arrow.library.menu.core;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Immutable ordered registry keys for declarative UI event callbacks. */
public record MenuEventBindings(Map<MenuViewEvent.Type, List<String>> handlers) {
    /**
     * Freezes and validates the bounded event bindings.
     * @param handlers event types and trusted callback keys
     */
    public MenuEventBindings {
        Map<MenuViewEvent.Type, List<String>> copy = new EnumMap<>(MenuViewEvent.Type.class);
        handlers.forEach((type, keys) -> {
            List<String> values = List.copyOf(keys);
            if (values.size() > 8 || values.stream().anyMatch(key -> !key.matches("[a-z0-9_.-]+:[a-z0-9_./-]+")))
                throw new IllegalArgumentException("Invalid event binding: " + type);
            copy.put(Objects.requireNonNull(type), values);
        });
        handlers = Map.copyOf(copy);
    }

    /** @return an empty binding collection */
    public static MenuEventBindings empty() { return new MenuEventBindings(Map.of()); }

    /**
     * Gets ordered callbacks for an event.
     * @param type event type
     * @return immutable callback keys
     */
    public List<String> keys(MenuViewEvent.Type type) { return handlers.getOrDefault(type, List.of()); }
}
