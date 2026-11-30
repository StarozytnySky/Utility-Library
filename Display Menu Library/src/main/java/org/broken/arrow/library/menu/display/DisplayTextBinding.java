package org.broken.arrow.library.menu.display;

/** Declarative, plain-text binding resolved by an explicitly registered owner callback. */
public record DisplayTextBinding(String provider, String value, String fallback) {
    /**
     * Validates provider and bounded arguments.
     * @param provider namespaced text provider key
     * @param value trusted configured argument
     * @param fallback literal fallback for an unavailable value
     */
    public DisplayTextBinding {
        if (provider == null || !provider.matches("[a-z0-9_.-]+:[a-z0-9_./-]+") || value == null || value.length() > 4096
                || fallback == null || fallback.length() > 4096) throw new IllegalArgumentException("Invalid text binding");
    }
}
