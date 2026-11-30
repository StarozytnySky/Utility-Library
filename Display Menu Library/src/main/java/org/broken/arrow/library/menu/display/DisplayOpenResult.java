package org.broken.arrow.library.menu.display;

/** Server-authoritative outcome of an attempt to open a Display menu. */
public enum DisplayOpenResult {
    SUCCESS, DISABLED, RUNTIME_CLOSED, UNSUPPORTED_SERVER, INVALID_PLAYER_STATE,
    PERMISSION_DENIED, BACKEND_UNAVAILABLE, OBSTRUCTED_VIEW, SCENE_UNAVAILABLE,
    INVALID_DEFINITION, RENDER_FAILED, CLEANUP_FAILED, BEDROCK_CLIENT, CLIENT_PLATFORM_UNKNOWN;

    /** @return whether a different Display strategy may safely be attempted */
    public boolean retryable() { return this == OBSTRUCTED_VIEW || this == SCENE_UNAVAILABLE || this == RENDER_FAILED; }

    /** @return whether the caller should refrain from opening a fallback inventory */
    public boolean opened() { return this == SUCCESS; }
}
