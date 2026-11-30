package org.broken.arrow.library.menu.display.packet;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.EventManager;
import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.event.UserDisconnectEvent;
import com.github.retrooper.packetevents.netty.channel.ChannelHelper;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.ConnectionState;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerBossBar;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDisplayScoreboard;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerScoreboardObjective;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import org.broken.arrow.library.menu.core.HudLedger;
import org.broken.arrow.library.menu.display.DisplayHudDefinition;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Opt-in packet journal for known client overlays. Never changes a Bukkit scoreboard or BossBar.
 * The observer records delivered packets at MONITOR; the active mask records hidden updates before
 * suppressing them. Hide packets are silent, while restoration is observable by cooperating runtimes.
 * Each journal and mask is confined to the connection event loop.
 */
final class PacketHudTracker implements AutoCloseable {
    private static final int MAX_TRACKED_BARS = 64;
    private final ConcurrentMap<Object, Connection> connections = new ConcurrentHashMap<>();
    private final EventManager manager;
    private final Logger logger;
    private final Observer observer = new Observer();
    private final Masker masker = new Masker();
    private volatile boolean closed;

    /**
     * Installs optional observation before players receive overlay packets wherever possible.
     * @param logger owner diagnostic logger
     */
    PacketHudTracker(Logger logger) {
        this.logger = logger;
        manager = PacketEvents.getAPI().getEventManager();
        manager.registerListener(observer);
        try { manager.registerListener(masker); }
        catch (RuntimeException | LinkageError failure) {
            manager.unregisterListener(observer);
            throw failure;
        }
    }

    /**
     * Gets or creates a journal, but never creates a new connection during retirement.
     * @param user connection-specific PacketEvents user
     * @return connection state, or null when observation has stopped
     */
    private Connection connection(User user) {
        Connection existing = connections.get(user.getChannel());
        if (existing != null || closed) return existing;
        synchronized (this) {
            return closed ? connections.get(user.getChannel())
                    : connections.computeIfAbsent(user.getChannel(), ignored -> new Connection(user));
        }
    }

    /**
     * Queues mask activation on the same executor as ordinary overlay packets.
     * @param user exact viewer connection
     * @param policy requested overlay mask
     * @return identity-bound lease for cleanup
     */
    Lease open(User user, DisplayHudDefinition policy) {
        if (closed) throw new IllegalStateException("HUD tracker is closed");
        Connection state = connection(user);
        if (state == null) throw new IllegalStateException("HUD connection is unavailable");
        Lease lease = new Lease(state, policy);
        ChannelHelper.runInEventLoop(user.getChannel(), lease::activate);
        return lease;
    }

    /** Observes delivered overlay packets and never changes or cancels an event. */
    private final class Observer extends PacketListenerAbstract {
        /** Registers observation at the final observational priority, after ordinary packet filters. */
        private Observer() { super(PacketListenerPriority.MONITOR); }

        /**
         * Reads only relevant outgoing packets; all ordinary gameplay packets take the fast path.
         * @param event outbound packet
         */
        @Override
        public void onPacketSend(PacketSendEvent event) {
            if (event.isCancelled()) return;
            var type = event.getPacketType();
            if (type == PacketType.Play.Server.JOIN_GAME || type == PacketType.Play.Server.CONFIGURATION_START) {
                // Do not replay a prior play phase's overlay state into configuration or a fresh login.
                connections.remove(event.getUser().getChannel());
                return;
            }
            if (type != PacketType.Play.Server.BOSS_BAR && type != PacketType.Play.Server.DISPLAY_SCOREBOARD
                    && type != PacketType.Play.Server.SCOREBOARD_OBJECTIVE) return;
            Connection state = connection(event.getUser());
            if (state == null) return;
            if (type == PacketType.Play.Server.BOSS_BAR) {
                state.observe(new WrapperPlayServerBossBar(event));
            } else if (type == PacketType.Play.Server.DISPLAY_SCOREBOARD) {
                var packet = new WrapperPlayServerDisplayScoreboard(event);
                // The active masker already observed the authoritative assignment before rewriting it.
                if (state.active == null || !state.active.policy.hideSidebar())
                    state.ledger.assign(packet.getPosition(), packet.getScoreName());
            } else {
                var packet = new WrapperPlayServerScoreboardObjective(event);
                if (packet.getMode() == WrapperPlayServerScoreboardObjective.ObjectiveMode.REMOVE)
                    state.ledger.removeObjective(packet.getName());
            }
        }

        /**
         * Drops the entire journal for a disconnected connection; no stale replay after reconnect.
         * @param event disconnected user event
         */
        @Override
        public void onUserDisconnect(UserDisconnectEvent event) { connections.remove(event.getUser().getChannel()); }
    }

    /** Masks only overlays that the ledger can restore, leaving unknown HUD elements untouched. */
    private final class Masker extends PacketListenerAbstract {
        /** Installs the active mask immediately before the final observational priority. */
        private Masker() { super(PacketListenerPriority.HIGHEST); }

        /**
         * Suppresses known boss bar updates and rewrites sidebar assignments, not objective data.
         * @param event outbound packet
         */
        @Override
        public void onPacketSend(PacketSendEvent event) {
            if (event.isCancelled()) return;
            var type = event.getPacketType();
            if (type != PacketType.Play.Server.BOSS_BAR && type != PacketType.Play.Server.DISPLAY_SCOREBOARD) return;
            Connection state = connections.get(event.getUser().getChannel());
            if (state == null || state.active == null) return;
            if (type == PacketType.Play.Server.BOSS_BAR && state.active.policy.hideBossBars()) {
                var packet = new WrapperPlayServerBossBar(event);
                // REMOVE remains visible to all journals and clears ownership when observed.
                if (packet.getAction() == WrapperPlayServerBossBar.Action.REMOVE) return;
                state.observe(packet);
                if (state.ledger.maskBar(packet.getUUID(), packet.getAction() == WrapperPlayServerBossBar.Action.ADD, false))
                    event.setCancelled(true);
            } else if (type == PacketType.Play.Server.DISPLAY_SCOREBOARD && state.active.policy.hideSidebar()) {
                var packet = new WrapperPlayServerDisplayScoreboard(event);
                state.ledger.assign(packet.getPosition(), packet.getScoreName());
                if (state.ledger.maskAssignment(packet.getPosition(), packet.getScoreName())) {
                    packet.setScoreName("");
                    event.markForReEncode(true);
                }
            }
        }
    }

    /** Connection-owned journal, independent of player UUID reuse across reconnects. */
    private final class Connection {
        private final User user;
        private final HudLedger<Bar> ledger = new HudLedger<>(MAX_TRACKED_BARS);
        private Lease active;

        /** @param user exact recipient and packet executor */
        private Connection(User user) { this.user = user; }

        /**
         * Observes only full ADD packets and incremental updates to known IDs.
         * @param packet original boss bar packet
         */
        private void observe(WrapperPlayServerBossBar packet) {
            UUID id = packet.getUUID();
            switch (packet.getAction()) {
                case ADD -> ledger.addBar(id, new Bar(packet.getTitle(), packet.getHealth(), packet.getColor(),
                        packet.getOverlay(), Set.copyOf(packet.getFlags())));
                case REMOVE -> ledger.removeBar(id);
                case UPDATE_TITLE -> ledger.updateBar(id, old -> new Bar(packet.getTitle(), old.health(), old.color(), old.overlay(), old.flags()));
                case UPDATE_HEALTH -> ledger.updateBar(id, old -> new Bar(old.title(), packet.getHealth(), old.color(), old.overlay(), old.flags()));
                case UPDATE_STYLE -> ledger.updateBar(id, old -> new Bar(old.title(), old.health(), packet.getColor(), packet.getOverlay(), old.flags()));
                case UPDATE_FLAGS -> ledger.updateBar(id, old -> new Bar(old.title(), old.health(), old.color(), old.overlay(), Set.copyOf(packet.getFlags())));
            }
        }

        /**
         * Sends a synthetic hide packet without changing the authoritative overlay journal.
         * @param packet newly created wrapper, never a retained inbound buffer
         */
        private void hidePacket(PacketWrapper<?> packet) {
            if (canSend()) user.sendPacketSilently(packet);
        }

        /**
         * Hides all known selected overlays without deleting objectives or changing real boss bars.
         * @param plan initial selected entries
         */
        private void hide(HudLedger.Snapshot<Bar> plan) {
            plan.sidebars().forEach((slot, objective) -> hidePacket(new WrapperPlayServerDisplayScoreboard(slot, "")));
            plan.bars().keySet().forEach(id -> hidePacket(new WrapperPlayServerBossBar(id, WrapperPlayServerBossBar.Action.REMOVE)));
        }

        /** @return whether the connection is still accepting play packets */
        private boolean canSend() {
            return ChannelHelper.isOpen(user.getChannel()) && user.getEncoderState() == ConnectionState.PLAY;
        }

        /** Restores the latest still-existing entries, independently attempting every packet. */
        private void restore() {
            active = null;
            var plan = ledger.end();
            plan.sidebars().forEach((slot, objective) -> restorePacket(() -> new WrapperPlayServerDisplayScoreboard(slot, objective)));
            plan.bars().forEach((id, bar) -> restorePacket(() -> bar.addPacket(id)));
        }

        /**
         * Attempts one restoration without preventing the remaining overlays from being restored.
         * @param packet factory for a reconstructed current overlay
         */
        private void restorePacket(Supplier<? extends PacketWrapper<?>> packet) {
            try {
                // A normal send lets other cooperating observers refresh before a cross-plugin handoff.
                if (canSend()) user.sendPacket(packet.get());
            } catch (RuntimeException | LinkageError failure) { logger.log(Level.WARNING, "Failed to restore a Display HUD overlay", failure); }
        }
    }

    /**
     * Complete immutable boss bar data, not a mutable PacketEvents wrapper or reference-counted buffer.
     * @param title current title component
     * @param health current progress
     * @param color current color
     * @param overlay current segment style
     * @param flags current client-side flags
     */
    private record Bar(Component title, float health, BossBar.Color color, BossBar.Overlay overlay, Set<BossBar.Flag> flags) {
        /**
         * Reconstructs an ADD with the latest observed state.
         * @param id original server boss bar UUID
         * @return complete addition packet
         */
        private WrapperPlayServerBossBar addPacket(UUID id) {
            var packet = new WrapperPlayServerBossBar(id, WrapperPlayServerBossBar.Action.ADD);
            packet.setTitle(title);
            packet.setHealth(health);
            packet.setColor(color);
            packet.setOverlay(overlay);
            EnumSet<BossBar.Flag> values = EnumSet.noneOf(BossBar.Flag.class);
            values.addAll(flags);
            packet.setFlags(values);
            return packet;
        }
    }

    /** Identity-bound HUD mask; its activation and release are ordered with outbound packets. */
    final class Lease implements AutoCloseable {
        private final Connection state;
        private final DisplayHudDefinition policy;

        /**
         * @param state connection journal
         * @param policy mask settings for the scene
         */
        private Lease(Connection state, DisplayHudDefinition policy) { this.state = state; this.policy = policy; }

        /** Activates on the channel executor, skipping a retired or disconnected connection. */
        private void activate() {
            if (closed || connections.get(state.user.getChannel()) != state || !state.canSend()) return;
            if (state.active != null) {
                logger.warning("Display HUD mask activation skipped because another lease is active");
                return;
            }
            state.active = this;
            try { state.hide(state.ledger.begin(policy.hideSidebar(), policy.hideBossBars())); }
            catch (RuntimeException | LinkageError failure) {
                logger.log(Level.WARNING, "Failed to activate Display HUD mask; attempting restoration", failure);
                state.restore();
            }
        }

        /** Releases only this exact mask, never a newer scene's mask. */
        @Override
        public void close() {
            if (!ChannelHelper.isOpen(state.user.getChannel())) {
                connections.remove(state.user.getChannel(), state);
                return;
            }
            ChannelHelper.runInEventLoop(state.user.getChannel(), () -> {
                if (state.active == this && connections.get(state.user.getChannel()) == state) state.restore();
            });
        }
    }

    /**
     * Stops observation after queued cleanup of every connection. Until its own executor processes
     * retirement, a connection remains observed so pending server updates are not lost on reload.
     */
    @Override
    public void close() {
        List<Connection> retiring;
        synchronized (this) {
            if (closed) return;
            closed = true;
            retiring = new ArrayList<>(connections.values());
        }
        if (retiring.isEmpty()) { unregister(); return; }
        AtomicInteger remaining = new AtomicInteger(retiring.size());
        for (Connection state : retiring) {
            if (!ChannelHelper.isOpen(state.user.getChannel())) {
                retired(state, remaining);
                continue;
            }
            try {
                ChannelHelper.runInEventLoop(state.user.getChannel(), () -> {
                    try {
                        if (connections.get(state.user.getChannel()) == state && state.active != null) state.restore();
                    } finally { retired(state, remaining); }
                });
            } catch (RuntimeException | LinkageError failure) {
                logger.log(Level.WARNING, "Failed to queue Display HUD retirement", failure);
                retired(state, remaining);
            }
        }
    }

    /**
     * Releases a journal and unregisters the listeners when the last connection has retired.
     * @param state retired connection
     * @param remaining pending connection count
     */
    private void retired(Connection state, AtomicInteger remaining) {
        connections.remove(state.user.getChannel(), state);
        if (remaining.decrementAndGet() == 0) unregister();
    }

    /** Unregisters both listeners even if one removal fails. */
    private void unregister() {
        try { manager.unregisterListener(masker); }
        finally { manager.unregisterListener(observer); }
    }
}
