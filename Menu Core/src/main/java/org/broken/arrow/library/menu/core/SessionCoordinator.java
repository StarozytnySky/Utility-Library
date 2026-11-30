package org.broken.arrow.library.menu.core;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Coordinates exclusive viewer leases through a JDK-only endpoint shared across classloaders. */
public final class SessionCoordinator {
    private final Map<UUID, Runnable> leases = new HashMap<>();
    private final Map<UUID, Runnable> endpoint = Collections.unmodifiableMap(leases);

    /** Creates an empty coordinator confined to the primary UI thread. */
    public SessionCoordinator() { }

    /** @return read-only live endpoint containing only JDK-visible keys and callbacks */
    public Map<UUID, Runnable> endpoint() { return endpoint; }

    /**
     * Reserves a viewer before evicting previous owners. A reentrant claim cannot evict
     * a reservation that is still opening or closing.
     * @param viewer viewer identifier
     * @param close synchronous owner cleanup callback; must release its lease
     * @param peers registered endpoints from other runtimes
     * @return reserved lease to activate after successful setup
     * @throws IllegalStateException if an owner cannot be safely superseded
     */
    public Lease claim(UUID viewer, Runnable close, Iterable<? extends Map<?, ?>> peers) {
        Objects.requireNonNull(viewer);
        Objects.requireNonNull(close);
        Objects.requireNonNull(peers);
        if (leases.containsKey(viewer)) throw new IllegalStateException("Local viewer lease already exists");
        Lease lease = new Lease(viewer, close);
        leases.put(viewer, lease);
        try {
            for (Map<?, ?> peer : peers) {
                if (peer == endpoint) continue;
                Object previous = peer.get(viewer);
                if (previous == null) continue;
                if (!(previous instanceof Runnable callback)) throw new IllegalStateException("Invalid scene lease endpoint");
                callback.run();
                if (peer.containsKey(viewer)) throw new IllegalStateException("Previous scene did not release its lease");
            }
            return lease;
        } catch (RuntimeException | LinkageError failure) {
            release(lease);
            throw failure;
        }
    }

    /**
     * Releases only the exact current lease, never a later session's lease.
     * @param lease previously granted lease
     */
    public void release(Lease lease) {
        if (lease != null && leases.get(lease.viewer) == lease) {
            leases.remove(lease.viewer);
            lease.released = true;
        }
    }

    /** Identity token for one viewer's exclusive session. All methods are UI-thread confined. */
    public static final class Lease implements Runnable {
        private final UUID viewer;
        private final Runnable close;
        private boolean active;
        private boolean closing;
        private boolean released;
        private Throwable cleanupFailure;

        /**
         * @param viewer viewer identifier
         * @param close synchronous owner cleanup callback
         */
        private Lease(UUID viewer, Runnable close) {
            this.viewer = viewer;
            this.close = close;
        }

        /** Commits the reservation only after the scene has been successfully activated. */
        public void activate() {
            if (released || closing || active) throw new IllegalStateException("Invalid scene lease activation");
            active = true;
        }

        /**
         * Records a cleanup failure so a waiting owner cannot assume camera restoration succeeded.
         * @param failure cleanup failure
         */
        public void fail(Throwable failure) { cleanupFailure = Objects.requireNonNull(failure); }

        /** @return whether cleanup was reported as failed */
        public boolean failed() { return cleanupFailure != null; }

        /** Closes this owner synchronously when another runtime claims the viewer. */
        @Override
        public void run() {
            if (released) return;
            if (!active || closing) throw new IllegalStateException("Scene lease is busy");
            closing = true;
            close.run();
            if (cleanupFailure != null) throw new IllegalStateException("Previous scene cleanup failed", cleanupFailure);
            if (!released) throw new IllegalStateException("Previous scene still owns its lease");
        }
    }
}
