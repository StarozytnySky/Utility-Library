package org.broken.arrow.library.menu.core;

/** A bounded zero-based page window, including empty data sets. */
public record PageWindow(int page, int pageCount, int from, int to) {
    /**
     * Validates a computed page window.
     * @param page zero-based page
     * @param pageCount number of pages, at least one
     * @param from inclusive index
     * @param to exclusive index
     */
    public PageWindow {
        if (page < 0 || pageCount < 1 || page >= pageCount || from < 0 || to < from)
            throw new IllegalArgumentException("Invalid page window");
    }

    /**
     * Computes a clamped window without integer overflow.
     * @param size total entry count
     * @param pageSize maximum entries on a page
     * @param requested requested zero-based page
     * @return bounded window
     */
    public static PageWindow of(int size, int pageSize, int requested) {
        if (size < 0 || pageSize <= 0) throw new IllegalArgumentException("Invalid page size");
        int count = size == 0 ? 1 : (size - 1) / pageSize + 1;
        int page = Math.max(0, Math.min(requested, count - 1));
        int from = page * pageSize;
        return new PageWindow(page, count, from, (int) Math.min(size, (long) from + pageSize));
    }

    /** @return whether there is a previous page */
    public boolean hasPrevious() { return page > 0; }

    /** @return whether there is a next page */
    public boolean hasNext() { return page + 1 < pageCount; }
}
