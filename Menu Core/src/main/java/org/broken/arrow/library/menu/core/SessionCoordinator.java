package org.broken.arrow.library.menu.core;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Coordinates exclusive viewer leases between runtimes sharing this instance and UI thread. */
public final class SessionCoordinator {
    private final Map<UUID, Lease> leases = new HashMap<>();

    /** Creates an empty coordinator. */
    public SessionCoordinator() { }

    /**
     * Releases a previous viewer session before granting a new identity token.
     * @param viewer viewer identifier
     * @param close callback that closes the new owner when it is superseded
     * @return new exclusive lease
     */
    public Lease claim(UUID viewer, Runnable close) {
        Objects.requireNonNull(viewer);
        Objects.requireNonNull(close);
        Lease previous = leases.remove(viewer);
        if (previous != null) previous.close.run();
        Lease lease = new Lease(viewer, close);
        leases.put(viewer, lease);
        return lease;
    }

    /**
     * Releases only the exact current lease, never a later session's lease.
     * @param lease previously granted lease
     */
    public void release(Lease lease) {
        if (lease != null && leases.get(lease.viewer) == lease) leases.remove(lease.viewer);
    }

    /** Identity token for one viewer's exclusive session. */
    public static final class Lease {
        private final UUID viewer;
        private final Runnable close;

        /**
         * @param viewer viewer identifier
         * @param close owner cleanup callback
         */
        private Lease(UUID viewer, Runnable close) {
            this.viewer = viewer;
            this.close = close;
        }
    }
}
