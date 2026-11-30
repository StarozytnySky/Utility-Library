package org.broken.arrow.library.menu.core;

import java.util.Objects;
import java.util.UUID;

/** Immutable observation of a logical view, independent of the renderer and Bukkit objects. */
public record MenuViewEvent(UUID viewer, UUID view, String menu, Type type, String detail) {
    /** Observable transitions; these notifications never grant permission or execute an action. */
    public enum Type { OPEN, CLOSE, FOCUS_CHANGED, HOVER_ENTER, HOVER_EXIT, CLICK, DENIED, PAGE_CHANGED, DATA_VIEW_CHANGED, VARIABLES_CHANGED, DATA_REFRESHED, DATA_REFRESH_FAILED }

    /**
     * Freezes a notification for deferred delivery after the renderer operation finishes.
     * @param viewer viewer identifier
     * @param view logical view identifier, stable across snapshot refreshes
     * @param menu compiled menu identifier
     * @param type event kind
     * @param detail event-specific component, area, or reason; empty when absent
     */
    public MenuViewEvent {
        Objects.requireNonNull(viewer);
        Objects.requireNonNull(view);
        Objects.requireNonNull(menu);
        Objects.requireNonNull(type);
        Objects.requireNonNull(detail);
    }
}
