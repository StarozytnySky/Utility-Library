package org.broken.arrow.library.menu.core;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;

/** Bounded renderer-independent navigation stack, confined to its owning UI thread. */
public final class MenuHistory<T> {
    private final int limit;
    private final Deque<T> stack = new ArrayDeque<>();

    /**
     * Creates a bounded history for one session.
     * @param limit maximum retained views
     */
    public MenuHistory(int limit) {
        if (limit < 1 || limit > 64) throw new IllegalArgumentException("Invalid history limit");
        this.limit = limit;
    }

    /**
     * Pushes a previous view, evicting the oldest entry at capacity.
     * @param value immutable previous state
     */
    public void push(T value) {
        Objects.requireNonNull(value);
        if (stack.size() == limit) stack.removeLast();
        stack.addFirst(value);
    }

    /** @return most recent state or null when empty */
    public T pop() { return stack.pollFirst(); }

    /** @return number of retained views */
    public int size() { return stack.size(); }

    /** Releases all retained states. */
    public void clear() { stack.clear(); }
}
