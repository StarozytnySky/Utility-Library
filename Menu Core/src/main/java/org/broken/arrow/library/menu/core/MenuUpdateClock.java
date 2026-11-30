package org.broken.arrow.library.menu.core;

/** A view-owned refresh clock; no task or wall-clock time is allocated. */
public final class MenuUpdateClock {
    private long next;
    private boolean dirty;

    /**
     * Starts the cooldown after the initial snapshot.
     * @param now current logical tick
     * @param policy compiled refresh policy
     */
    public MenuUpdateClock(long now, MenuRefreshPolicy policy) {
        refreshed(now, policy);
    }

    /** Marks this scope as needing a change-driven refresh. */
    public void invalidate() { dirty = true; }

    /**
     * Checks whether this scope should resolve a new snapshot.
     * @param now current logical tick
     * @param policy compiled policy
     * @return whether the refresh is due
     */
    public boolean due(long now, MenuRefreshPolicy policy) { return policy.due(now, next, dirty); }

    /**
     * Acknowledges a refresh and applies the scope's debounce.
     * @param now current logical tick
     * @param policy compiled policy
     */
    public void refreshed(long now, MenuRefreshPolicy policy) {
        next = now + policy.intervalTicks();
        dirty = false;
    }
}
