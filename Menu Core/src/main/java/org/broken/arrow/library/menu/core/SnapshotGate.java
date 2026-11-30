package org.broken.arrow.library.menu.core;

import java.util.Objects;
import java.util.UUID;

/** Main-thread, latest-request-wins gate for results produced outside a menu session. */
public final class SnapshotGate {
    private UUID pending;

    /** Creates an idle gate. */
    public SnapshotGate() { }

    /**
     * Issues a new opaque token, invalidating the previously pending request.
     * @return request identity, safe to carry on a worker thread
     */
    public UUID begin() {
        pending = UUID.randomUUID();
        return pending;
    }

    /**
     * Consumes the matching request once; old, duplicated and foreign tokens are rejected.
     * @param token worker result identity
     * @return whether the result belongs to the current pending request
     */
    public boolean consume(UUID token) {
        if (pending == null || !Objects.equals(pending, token)) return false;
        pending = null;
        return true;
    }
}
