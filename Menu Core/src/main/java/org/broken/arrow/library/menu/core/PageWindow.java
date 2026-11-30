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
        return sliding(size, pageSize, pageSize, requested);
    }

    /**
     * Computes a bounded sliding viewport, aligned to a row or column stride.
     * The last window starts at the first aligned offset that includes the final entry.
     * @param size total entry count
     * @param windowSize maximum visible entries
     * @param stride entry count moved by one step, no larger than the window
     * @param requested requested zero-based step
     * @return bounded window with an overlapping range where applicable
     */
    public static PageWindow sliding(int size, int windowSize, int stride, int requested) {
        if (size < 0 || windowSize <= 0 || stride <= 0 || stride > windowSize)
            throw new IllegalArgumentException("Invalid viewport size or stride");
        long overflow = Math.max(0L, (long) size - windowSize);
        int count = (int) (1 + (overflow + stride - 1) / stride);
        int page = Math.max(0, Math.min(requested, count - 1));
        int from = page * stride;
        return new PageWindow(page, count, from, (int) Math.min(size, (long) from + windowSize));
    }

    /** @return whether there is a previous page */
    public boolean hasPrevious() { return page > 0; }

    /** @return whether there is a next page */
    public boolean hasNext() { return page + 1 < pageCount; }
}
