package org.broken.arrow.library.menu.display;

import org.broken.arrow.library.menu.core.PageWindow;
import org.bukkit.entity.Player;
import java.util.List;
import java.util.Objects;

/** An independent immutable data-area snapshot with view and navigation position. */
public record DisplayAreaState(List<DisplayEntry> rows, String view, int position) {
    /**
     * Freezes source rows and validates the requested navigation position.
     * @param rows authorized source rows
     * @param view current named view
     * @param position requested zero-based page/scroll position
     */
    public DisplayAreaState {
        rows = List.copyOf(rows);
        Objects.requireNonNull(view);
        if (position < 0) position = 0;
    }

    /**
     * Resolves a current authorized window, without creating any item models.
     * @param viewer viewer
     * @param area compiled data area
     * @return filtered rows and clamped page
     */
    public Window window(Player viewer, DisplayMenuDefinition.Area area) {
        if (!DisplayFrame.allowedAll(viewer, area.permissions())) return new Window(List.of(), PageWindow.of(0, 1, 0), view);
        List<DisplayEntry> visible = area.data().apply(rows.stream().filter(row -> row.allowed(viewer)).toList(), view);
        return new Window(visible, area.grid().window(visible.size(), position), view);
    }

    /** Resolved current viewport shared by rendering and input routing. */
    public record Window(List<DisplayEntry> rows, PageWindow page, String view) {
        /**
         * Freezes the ordered viewport data.
         * @param rows authorized ordered rows
         * @param page clamped page window
         * @param view named filter/order
         */
        public Window { rows = List.copyOf(rows); }
    }
}
