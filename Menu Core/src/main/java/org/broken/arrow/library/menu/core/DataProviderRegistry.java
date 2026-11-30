package org.broken.arrow.library.menu.core;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/** Owner-scoped registry for trusted data providers, independent of the renderer. */
public final class DataProviderRegistry<C, R> {
    private final Map<String, Function<C, R>> providers = new HashMap<>();

    /** Creates an empty registry. */
    public DataProviderRegistry() { }

    /**
     * Registers a named provider once on the owning UI thread.
     * @param key namespaced key
     * @param provider trusted non-blocking snapshot callback
     */
    public void register(String key, Function<C, R> provider) {
        if (key == null || !key.matches("[a-z0-9_.-]+:[a-z0-9_./-]+")
                || providers.putIfAbsent(key, Objects.requireNonNull(provider)) != null)
            throw new IllegalArgumentException("Invalid or duplicate provider: " + key);
    }

    /**
     * Checks registration without executing the provider.
     * @param key provider key
     * @return whether registered
     */
    public boolean contains(String key) { return providers.containsKey(key); }

    /**
     * Resolves a trusted snapshot on the caller's thread.
     * @param key provider key
     * @param context authorized context
     * @return provider result
     */
    public R resolve(String key, C context) {
        Function<C, R> provider = providers.get(key);
        if (provider == null) throw new IllegalArgumentException("Unknown provider: " + key);
        return Objects.requireNonNull(provider.apply(context));
    }
}
