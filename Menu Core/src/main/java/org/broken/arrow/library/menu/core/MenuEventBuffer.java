package org.broken.arrow.library.menu.core;

import java.util.ArrayDeque;
import java.util.List;
import java.util.Objects;

/** Bounded observation queue, confined to the owner's UI thread. */
public final class MenuEventBuffer {
    private final int capacity;
    private final ArrayDeque<MenuViewEvent> pending = new ArrayDeque<>();
    private long dropped;

    /**
     * Creates an empty event buffer with a hard memory bound.
     * @param capacity maximum retained observations
     */
    public MenuEventBuffer(int capacity) {
        if (capacity < 1 || capacity > 16384) throw new IllegalArgumentException("Invalid event buffer capacity");
        this.capacity = capacity;
    }

    /**
     * Appends an observation in order, discarding the oldest one on overflow.
     * @param event immutable observation
     */
    public void add(MenuViewEvent event) {
        Objects.requireNonNull(event);
        if (pending.size() == capacity) {
            pending.removeFirst();
            dropped++;
        }
        pending.addLast(event);
    }

    /** @return accumulated number of observations discarded due to overflow */
    public long dropped() { return dropped; }

    /** @return pending observations in order, removing them from the buffer */
    public List<MenuViewEvent> drain() {
        List<MenuViewEvent> result = List.copyOf(pending);
        pending.clear();
        return result;
    }
}
