package org.broken.arrow.library.menu.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;

/** Owns one session per viewer on the caller's designated UI thread. */
public final class SessionRegistry<S> {
    private final Map<UUID, S> sessions = new HashMap<>();
    private final Consumer<S> disposer;

    /**
     * Creates an empty registry.
     * @param disposer callback releasing session resources
     */
    public SessionRegistry(Consumer<S> disposer) {
        this.disposer = Objects.requireNonNull(disposer);
    }

    /**
     * Installs a session after disposing the previous one.
     * @param viewer viewer identifier
     * @param session new session
     */
    public void replace(UUID viewer, S session) {
        Objects.requireNonNull(viewer);
        Objects.requireNonNull(session);
        close(viewer);
        sessions.put(viewer, session);
    }

    /**
     * Replaces the view identity without disposing resources explicitly transferred by the caller.
     * @param viewer viewer identifier
     * @param expected current view identity
     * @param replacement replacement view sharing the transferred resources
     * @return whether the transfer succeeded
     */
    public boolean transfer(UUID viewer, S expected, S replacement) {
        Objects.requireNonNull(replacement);
        if (expected == null || sessions.get(viewer) != expected) return false;
        sessions.put(viewer, replacement);
        return true;
    }

    /**
     * @param viewer viewer identifier
     * @return current session, or null
     */
    public S get(UUID viewer) {
        return sessions.get(viewer);
    }

    /**
     * Removes the session before invoking cleanup, preventing stale callbacks.
     * @param viewer viewer identifier
     */
    public void close(UUID viewer) {
        S previous = sessions.remove(viewer);
        if (previous != null) disposer.accept(previous);
    }

    /**
     * Closes a session only if its identity is still current.
     * @param viewer viewer identifier
     * @param expected expected session instance
     * @return whether the session was closed
     */
    public boolean close(UUID viewer, S expected) {
        if (sessions.get(viewer) != expected || expected == null) return false;
        close(viewer);
        return true;
    }

    /** @return snapshot allowing lifecycle callbacks to mutate the registry */
    public List<S> snapshot() {
        return new ArrayList<>(sessions.values());
    }

    /** @return number of active sessions */
    public int size() {
        return sessions.size();
    }

    /** Disposes all sessions, even when individual cleanup callbacks fail. */
    public void closeAll() {
        List<S> previous = snapshot();
        sessions.clear();
        RuntimeException failure = null;
        for (S session : previous) {
            try {
                disposer.accept(session);
            } catch (RuntimeException exception) {
                if (failure == null) failure = exception;
                else if (failure != exception) failure.addSuppressed(exception);
            }
        }
        if (failure != null) throw failure;
    }
}
