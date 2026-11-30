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
    /**
     * Calculates a passive scrollbar thumb in logical units for this discrete window.
     * @param total total authorized entries
     * @param capacity maximum visible entries
     * @param trackLength logical track length
     * @param minimumLength minimum thumb length
     * @return bounded thumb offset and length
     */
    public Thumb thumb(int total, int capacity, double trackLength, double minimumLength) {
        if (total < 0 || capacity < 1 || !Double.isFinite(trackLength) || trackLength <= 0
                || !Double.isFinite(minimumLength) || minimumLength <= 0) throw new IllegalArgumentException("Invalid scrollbar geometry");
        double fraction = total == 0 ? 1 : Math.min(1, (double) capacity / total);
        double length = Math.min(trackLength, Math.max(minimumLength, trackLength * fraction));
        double offset = pageCount == 1 ? 0 : (trackLength - length) * ((double) page / (pageCount - 1));
        return new Thumb(offset, length);
    }

    /** Passive thumb geometry along one viewport axis. */
    public record Thumb(double offset, double length) { }

}
