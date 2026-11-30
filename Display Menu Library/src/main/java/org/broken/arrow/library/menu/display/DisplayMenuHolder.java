package org.broken.arrow.library.menu.display;

import org.bukkit.entity.Player;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;

/** Immutable programmatic or YAML-backed Display holder; all mutable view state belongs to the runtime. */
public record DisplayMenuHolder(DisplayMenuDefinition definition) {
    /**
     * Wraps a compiled immutable template without allocating a scene or player state.
     * @param definition validated programmatic or YAML definition
     */
    public DisplayMenuHolder { Objects.requireNonNull(definition); }

    /**
     * Opens the configured synchronous, asynchronous or static source using one typed holder contract.
     * @param runtime owner runtime
     * @param viewer viewer
     * @param arguments trusted scalar context
     * @param access live business authorization
     * @return renderer acceptance result; asynchronous acceptance does not confirm the data arrived
     */
    public DisplayOpenResult open(DisplayMenuRuntime runtime, Player viewer, Map<String, ?> arguments, Predicate<Player> access) {
        Objects.requireNonNull(runtime);
        if (!definition.asyncProvider().isEmpty()) return runtime.openAsyncProvided(viewer, definition, arguments, access);
        if (!definition.data().provider().isEmpty()) return runtime.openProvided(viewer, definition, arguments, access);
        return runtime.openSnapshot(viewer, definition, List.of(), arguments, access);
    }

    /**
     * Opens a caller-supplied snapshot instead of invoking a configured source. The runtime validates
     * the definition's explicit snapshot contract and owns all subsequent interaction state.
     * @param runtime owner runtime
     * @param viewer viewer
     * @param entries authorized source rows, rechecked by the runtime
     * @param arguments trusted scalar context
     * @param access live business authorization
     * @return renderer acceptance result
     */
    public DisplayOpenResult openSnapshot(DisplayMenuRuntime runtime, Player viewer, List<DisplayEntry> entries,
                                          Map<String, ?> arguments, Predicate<Player> access) {
        return Objects.requireNonNull(runtime).openSnapshot(viewer, definition, entries, arguments, access);
    }
}
