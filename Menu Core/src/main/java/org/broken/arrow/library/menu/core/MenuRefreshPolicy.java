package org.broken.arrow.library.menu.core;

import java.util.Objects;

/** Bounded refresh policy using the shared runtime clock, never a per-view task. */
public record MenuRefreshPolicy(Mode mode, int intervalTicks) {
    /** Supported automatic snapshot refresh modes. Explicit refresh remains available. */
    public enum Mode { STATIC, MANUAL, INTERVAL, ON_CHANGE, ON_HOVER, ON_CLICK }

    /**
     * Validates the minimum delay between automatic provider invocations.
     * @param mode refresh mode
     * @param intervalTicks interval or change debounce (20-12000 ticks)
     */
    public MenuRefreshPolicy {
        Objects.requireNonNull(mode);
        if (intervalTicks < 20 || intervalTicks > 12000) throw new IllegalArgumentException("Invalid refresh interval");
    }

    /** @return default manual refresh policy */
    public static MenuRefreshPolicy manual() { return new MenuRefreshPolicy(Mode.MANUAL, 20); }

    /**
     * Determines whether an active view may refresh at this tick.
     * @param now current runtime tick
     * @param next earliest next refresh tick
     * @param dirty whether an owner invalidated the view
     * @return whether the policy requests a refresh
     */
    public boolean due(long now, long next, boolean dirty) {
        return now >= next && (mode == Mode.INTERVAL || dirty && (mode == Mode.ON_CHANGE || mode == Mode.ON_HOVER || mode == Mode.ON_CLICK));
    }
}
