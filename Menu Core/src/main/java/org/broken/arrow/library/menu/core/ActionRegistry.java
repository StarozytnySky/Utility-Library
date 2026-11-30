package org.broken.arrow.library.menu.core;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/** Registers explicitly trusted, namespaced callbacks instead of arbitrary YAML code. */
public final class ActionRegistry<C> {
    private static final Pattern KEY = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");
    private final Map<String, Consumer<C>> actions = new HashMap<>();

    /** Creates an empty action registry. */
    public ActionRegistry() { }

    /**
     * Registers an action exactly once.
     * @param key namespaced identifier
     * @param action trusted handler
     * @throws IllegalArgumentException if the key is invalid or already registered
     */
    public void register(String key, Consumer<C> action) {
        if (!KEY.matcher(Objects.requireNonNull(key)).matches() || actions.putIfAbsent(key, Objects.requireNonNull(action)) != null)
            throw new IllegalArgumentException("Invalid or duplicate action: " + key);
    }

    /**
     * @param key action key
     * @return whether the key has a trusted callback
     */
    public boolean contains(String key) {
        return actions.containsKey(key);
    }

    /**
     * Executes a registered callback on the caller's UI thread.
     * @param key action key
     * @param context validated action context
     * @return whether a handler was found
     */
    public boolean execute(String key, C context) {
        Consumer<C> action = actions.get(key);
        if (action == null) return false;
        action.accept(context);
        return true;
    }
}
