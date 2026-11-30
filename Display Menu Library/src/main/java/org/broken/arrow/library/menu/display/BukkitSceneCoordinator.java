package org.broken.arrow.library.menu.display;

import org.broken.arrow.library.menu.core.SessionCoordinator;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.ServicesManager;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Publishes a namespaced, JDK-only lease endpoint in the server service registry. */
final class BukkitSceneCoordinator implements AutoCloseable {
    private static final String KEY = "org.broken.arrow.library.menu.display.scene-leases.v1";
    private final SessionCoordinator coordinator = new SessionCoordinator();
    private final ServicesManager services;
    private final Map<String, Object> provider;

    /**
     * Registers an endpoint owned by this runtime, not by a relocated singleton.
     * @param owner owning plugin
     */
    BukkitSceneCoordinator(Plugin owner) {
        services = Bukkit.getServicesManager();
        // A distinct instance ID also prevents value-equal providers from unregistering each other.
        provider = Map.of(KEY, coordinator.endpoint(), "instance", UUID.randomUUID());
        services.register(Map.class, provider, owner, ServicePriority.Lowest);
    }

    /**
     * Discovers compatible endpoints only when opening a scene, never in the tick loop.
     * @param viewer viewer UUID
     * @param close synchronous cleanup callback
     * @return reserved exclusive lease
     */
    SessionCoordinator.Lease claim(UUID viewer, Runnable close) {
        List<Map<?, ?>> peers = new ArrayList<>();
        for (var registration : services.getRegistrations(Map.class)) {
            Object endpoint = registration.getProvider().get(KEY);
            if (endpoint instanceof Map<?, ?> map) peers.add(map);
        }
        return coordinator.claim(viewer, close, peers);
    }

    /** @param lease exact owner lease to release */
    void release(SessionCoordinator.Lease lease) { coordinator.release(lease); }

    /** Removes this runtime's service after its scenes have been closed. */
    @Override
    public void close() { services.unregister(Map.class, provider); }
}
