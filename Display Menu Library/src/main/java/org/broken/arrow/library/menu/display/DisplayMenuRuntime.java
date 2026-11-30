package org.broken.arrow.library.menu.display;

import org.broken.arrow.library.menu.core.ActionRegistry;
import org.broken.arrow.library.menu.core.CanvasGeometry;
import org.broken.arrow.library.menu.core.CanvasGeometry.Vec;
import org.broken.arrow.library.menu.core.SessionRegistry;
import org.broken.arrow.library.menu.core.VirtualCursor;
import org.bukkit.GameMode;
import org.broken.arrow.library.menu.core.SessionCoordinator;
import org.broken.arrow.library.menu.display.DisplayMenuDefinition.*;
import org.bukkit.Bukkit;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.BlockDamageEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.*;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.logging.Level;

/** Main-thread, private Display Menu runtime with server-authoritative actions. */
public final class DisplayMenuRuntime implements Listener, AutoCloseable {
    private final Plugin owner;
    private final DisplayRenderBackend backend;
    private final BukkitSceneCoordinator coordinator;
    private final ActionRegistry<ActionContext> actions = new ActionRegistry<>();
    private final SessionRegistry<MenuSession> sessions = new SessionRegistry<>(this::dispose);
    private BukkitTask tickTask;
    private long tick;
    private boolean closed;

    /**\
     * Registers the runtime's listeners without allocating per-player tasks.
     * @param owner owning plugin
     * @param backend display transport
     */
    public DisplayMenuRuntime(Plugin owner, DisplayRenderBackend backend) {
        requireMainThread();
        this.owner = Objects.requireNonNull(owner);
        this.backend = Objects.requireNonNull(backend);
        this.coordinator = new BukkitSceneCoordinator(owner);
        try { Bukkit.getPluginManager().registerEvents(this, owner); }
        catch (RuntimeException | LinkageError failure) { coordinator.close(); throw failure; }
    }

    /** @return whether this server belongs to the supported Minecraft generation */
    public static boolean supportedServer() {
        String version = Bukkit.getMinecraftVersion();
        String[] parts = version.split("[.\\-]", 3);
        try {
            return parts.length >= 2 && (Integer.parseInt(parts[0]) > 26
                    || Integer.parseInt(parts[0]) == 26 && Integer.parseInt(parts[1]) >= 1);
        } catch (NumberFormatException exception) { return false; }
    }

    /**
     * Registers a trusted custom callback.
     * @param key namespaced action key
     * @param handler business action handler
     */
    public void registerAction(String key, Consumer<ActionContext> handler) {
        requireMainThread();
        if (closed) throw new IllegalStateException("Display runtime is closed");
        actions.register(key, handler);
    }

    /**
     * Validates all custom actions before a definition is used.
     * @param definition compiled definition
     */
    public void validate(DisplayMenuDefinition definition) {
        requireMainThread();
        if (definition.camera().detached()) {
            var camera = definition.camera();
            // Registry-dependent block checks run only on a live server, not during pure YAML compilation.
            if (!camera.background().isBlock() || !camera.background().isOccluding()
                    || (camera.mouse().style() == DisplayMouseDefinition.Style.BLOCK
                        && (!camera.cursorBlock().isBlock() || !camera.cursorBlock().isOccluding()))
                    || (camera.mouse().style() == DisplayMouseDefinition.Style.ITEM && !camera.cursorBlock().isItem()))
                throw new IllegalArgumentException("Invalid virtual camera background or cursor material");
        }
        if (!definition.backActionKey().isEmpty() && !actions.contains(definition.backActionKey()))
            throw new IllegalArgumentException("Unknown back action: " + definition.backActionKey());
        validateActions(definition.components());
        if (definition.grid() != null) validateActions(definition.grid().template());
    }

    /** @param nodes compiled component nodes */
    private void validateActions(List<Node> nodes) {
        for (Node node : nodes) {
            if (node.action().type() == ActionType.CUSTOM && !actions.contains(node.action().key()))
                throw new IllegalArgumentException("Unknown action: " + node.action().key());
        }
    }

    /**
     * Opens a menu and returns its diagnostic outcome instead of silently falling back.
     * @param viewer viewer
     * @param definition compiled template
     * @param data immutable entry snapshot
     * @return precise server-side open outcome (not a client render acknowledgement)
     */
    public DisplayOpenResult open(Player viewer, DisplayMenuDefinition definition, List<DisplayEntry> data) {
        return open(viewer, definition, data, ignored -> true);
    }

    /**
     * Opens a view with an additional server-side access guard that is rechecked while active.
     * @param viewer viewer
     * @param definition compiled template
     * @param data immutable entry snapshot
     * @param access main-thread, non-blocking additional permission guard
     * @return open outcome
     */
    public DisplayOpenResult open(Player viewer, DisplayMenuDefinition definition, List<DisplayEntry> data, Predicate<Player> access) {
        requireMainThread();
        Objects.requireNonNull(viewer);
        Objects.requireNonNull(definition);
        Objects.requireNonNull(access);
        DisplayOpenResult result = openInternal(viewer, definition, data, access);
        logAttempt(definition, result);
        if (!result.retryable()) return result;
        for (DisplayFallback strategy : definition.fallback()) {
            DisplayCameraDefinition original = definition.camera();
            DisplayCameraDefinition alternate = switch (strategy) {
                case KEYBOARD_SCENE -> result == DisplayOpenResult.RENDER_FAILED && original.detached() && original.mouse().mouse()
                        ? original.withMode(DisplayCameraDefinition.Mode.VIRTUAL_SCENE, DisplayMouseDefinition.Mode.KEYBOARD) : null;
                case PLAYER_VIEW -> original.detached()
                        ? original.withMode(DisplayCameraDefinition.Mode.PLAYER_VIEW, DisplayMouseDefinition.Mode.KEYBOARD) : null;
            };
            if (alternate == null) continue;
            DisplayMenuDefinition attempt = definition.withCamera(alternate);
            result = openInternal(viewer, attempt, data, access);
            logAttempt(attempt, result);
            if (!result.retryable()) break;
        }
        return result;
    }

    /**
     * Reports each attempted strategy instead of hiding the reason for a fallback.
     * @param definition attempted definition
     * @param result server-side outcome
     */
    private void logAttempt(DisplayMenuDefinition definition, DisplayOpenResult result) {
        if (definition.logOpenResult()) owner.getLogger().info("Display Menu " + definition.id() + " ["
                + definition.camera().mode() + "/" + definition.camera().mouse().mode() + "] open result: " + result);
    }

    /**
     * Resolves a camera strategy, compiles the initial frame and installs the owned scene.
     * @param viewer viewer
     * @param definition validated menu definition
     * @param data entry snapshot
     * @param access additional server-side access guard
     * @return open outcome
     */
    private DisplayOpenResult openInternal(Player viewer, DisplayMenuDefinition definition, List<DisplayEntry> data, Predicate<Player> access) {
        if (closed) return DisplayOpenResult.RUNTIME_CLOSED;
        if (!definition.enabled()) return DisplayOpenResult.DISABLED;
        if (!supportedServer()) return DisplayOpenResult.UNSUPPORTED_SERVER;
        if (!viewer.isOnline() || viewer.isDead()) return DisplayOpenResult.INVALID_PLAYER_STATE;
        if (!DisplayFrame.allowed(viewer, definition.permission()) || !access.test(viewer)) return DisplayOpenResult.PERMISSION_DENIED;
        var platform = DisplayClientDetector.detect(viewer.getUniqueId());
        if (platform == DisplayClientDetector.Platform.BEDROCK) return DisplayOpenResult.BEDROCK_CLIENT;
        if (platform == DisplayClientDetector.Platform.UNKNOWN || (platform == DisplayClientDetector.Platform.NO_LOCAL_BRIDGE && definition.requireClientDetector())) return DisplayOpenResult.CLIENT_PLATFORM_UNKNOWN;
        try {
            if (!backend.available(viewer)) return DisplayOpenResult.BACKEND_UNAVAILABLE;
        } catch (RuntimeException | LinkageError failure) {
            owner.getLogger().log(Level.WARNING, "Display transport unavailable", failure);
            return DisplayOpenResult.BACKEND_UNAVAILABLE;
        }
        Location eye = viewer.getEyeLocation();
        Canvas c = definition.canvas();
        DisplayCameraDefinition camera = definition.camera();
        Location view = eye;
        double distance = c.distance();
        if (camera.detached()) {
            if (viewer.getGameMode() == GameMode.SPECTATOR || viewer.isInsideVehicle() || viewer.isSleeping()
                    || viewer.isGliding()) return DisplayOpenResult.INVALID_PLAYER_STATE;
            if (!eye.getWorld().isChunkLoaded(eye.getBlockX() >> 4, eye.getBlockZ() >> 4))
                return DisplayOpenResult.SCENE_UNAVAILABLE;
            // No block scan or chunk load. The entire visual enclosure lies above the dimension ceiling.
            view = new Location(eye.getWorld(), eye.getX(), eye.getWorld().getMaxHeight() + camera.verticalOffset(), eye.getZ(), 0, 0);
            distance = camera.distance();
        } else if (eye.getWorld().rayTraceBlocks(eye, eye.getDirection(), distance, FluidCollisionMode.NEVER, true) != null) {
            return DisplayOpenResult.OBSTRUCTED_VIEW;
        }
        CanvasGeometry geometry = CanvasGeometry.facing(vec(view), direction(view), distance, c.width(), c.height(), c.logicalWidth(), c.logicalHeight());
        List<DisplayEntry> entries;
        DisplayFrame frame;
        try {
            validate(definition);
            Set<String> ids = new HashSet<>();
            entries = data.stream().filter(entry -> entry.allowed(viewer))
                    .peek(entry -> { if (!ids.add(entry.id())) throw new IllegalArgumentException("Duplicate entry: " + entry.id()); }).toList();
            frame = DisplayFrame.compile(viewer, definition, entries, 0);
        } catch (RuntimeException | LinkageError failure) {
            owner.getLogger().log(Level.WARNING, "Invalid Display Menu " + definition.id(), failure);
            return DisplayOpenResult.INVALID_DEFINITION;
        }
        MenuSession previous = sessions.get(viewer.getUniqueId());
        if (previous != null && previous.sceneSession.cursor != null && valid(previous)
                && previous.definition.canvas().equals(definition.canvas())
                && previous.definition.camera().equals(definition.camera())
                && previous.definition.input().equals(definition.input())
                && previous.definition.hud().equals(definition.hud())) {
            // Transfer the scene lease, cursor and original timeout to a new view identity.
            // Pending callbacks still reference the old identity and cannot execute on the new view.
            MenuSession replacement = new MenuSession(previous, definition, entries, frame, access);
            try {
                previous.sceneSession.backend.resetGestures();
                previous.sceneSession.backend.hover(null);
                previous.sceneSession.backend.render(frame);
                if (!sessions.transfer(viewer.getUniqueId(), previous, replacement)) throw new IllegalStateException("Display scene changed during transfer");
                updateHover(replacement, null);
                return DisplayOpenResult.SUCCESS;
            } catch (RuntimeException | LinkageError failure) {
                close(viewer);
                owner.getLogger().log(Level.WARNING, "Failed to transition Display Menu " + definition.id(), failure);
                return previous.sceneSession.lease.failed() ? DisplayOpenResult.CLEANUP_FAILED : DisplayOpenResult.RENDER_FAILED;
            }
        }
        close(viewer);
        if (previous != null && previous.sceneSession.lease.failed()) return DisplayOpenResult.CLEANUP_FAILED;
        MenuSession session = null;
        SessionCoordinator.Lease lease = null;
        DisplayRenderBackend.Scene scene = null;
        try {
            // Release the previous runtime before sending any camera or scene packets.
            lease = coordinator.claim(viewer.getUniqueId(), () -> close(viewer));
            viewer.closeInventory();
            if (!viewer.isOnline() || viewer.isDead() || !viewer.getWorld().equals(eye.getWorld())
                    || viewer.getEyeLocation().distanceSquared(eye) > definition.input().maxMovement() * definition.input().maxMovement()) {
                coordinator.release(lease);
                return DisplayOpenResult.INVALID_PLAYER_STATE;
            }
            if (!DisplayFrame.allowed(viewer, definition.permission()) || !access.test(viewer)) {
                coordinator.release(lease);
                return DisplayOpenResult.PERMISSION_DENIED;
            }
            scene = backend.open(viewer, geometry, definition);
            SceneSession surface = new SceneSession(viewer, definition, geometry, eye, scene,
                    tick + camera.timeoutSeconds() * 20L, lease);
            session = new MenuSession(viewer, definition, entries, surface, frame, access);
            sessions.replace(viewer.getUniqueId(), session);
            scene.render(frame);
            updateHover(session, eye);
            scene.activate();
            ensureTickTask();
            lease.activate();
            return DisplayOpenResult.SUCCESS;
        } catch (RuntimeException | LinkageError failure) {
            if (session != null) sessions.close(viewer.getUniqueId(), session);
            else {
                try { if (scene != null) scene.close(); }
                catch (RuntimeException | LinkageError cleanup) {
                    failure.addSuppressed(cleanup);
                    if (lease != null) lease.fail(cleanup);
                }
                finally { coordinator.release(lease); }
            }
            owner.getLogger().log(Level.WARNING, "Failed to open Display Menu " + definition.id(), failure);
            return lease == null || lease.failed() ? DisplayOpenResult.CLEANUP_FAILED : DisplayOpenResult.RENDER_FAILED;
        }
    }

    /** @param viewer viewer whose current session should be closed */
    public void close(Player viewer) {
        requireMainThread();
        sessions.close(viewer.getUniqueId());
    }

    /** Closes every session while leaving the runtime available for reload. */
    public void closeAll() {
        requireMainThread();
        if (tickTask != null) { tickTask.cancel(); tickTask = null; }
        sessions.closeAll();
    }

    /** @return number of active sessions */
    public int activeSessions() {
        requireMainThread();
        return sessions.size();
    }

    /** Starts a shared ticker only while there are active sessions. */
    private void ensureTickTask() {
        if (tickTask == null || tickTask.isCancelled()) tickTask = Bukkit.getScheduler().runTaskTimer(owner, this::tick, 1, 1);
    }

    /** Polls active detached input and updates attached viewers only when their eye pose changed. */
    private void tick() {
        tick++;
        for (MenuSession session : sessions.snapshot()) {
            try {
                Player player = session.viewer;
                if (!valid(session)) { close(player); continue; }
                if (session.sceneSession.cursor != null) {
                    var input = session.sceneSession.backend.pollInput();
                    if (input.close()) { close(player); continue; }
                    if (input.back() && !session.definition.backActionKey().isEmpty() && !input.select()) {
                        back(session);
                        continue;
                    }
                    boolean moved = session.sceneSession.cursor.translate(input.dx(), input.dy());
                    if (!input.select() || !session.definition.camera().mouse().mouse())
                        moved |= session.sceneSession.cursor.move(input.horizontal(), input.vertical());
                    if (moved) {
                        session.sceneSession.backend.cursor(session.sceneSession.cursor.x(), session.sceneSession.cursor.y());
                        updateHover(session, null);
                    }
                    if (input.select()) click(session);
                    else if (input.pageDelta() != 0 && tick >= session.nextClick) {
                        session.nextClick = tick + session.definition.input().clickCooldown();
                        page(session, session.frame.page().page() + input.pageDelta());
                    }
                } else {
                    Location eye = player.getEyeLocation();
                    if (!eye.equals(session.lastEye)) updateHover(session, eye);
                }
            } catch (RuntimeException | LinkageError failure) {
                owner.getLogger().log(Level.WARNING, "Display Menu update failed", failure);
                sessions.close(session.viewer.getUniqueId(), session);
            }
        }
        if (sessions.size() == 0 && tickTask != null) {
            tickTask.cancel();
            tickTask = null;
        }
    }

    /**
     * @param session current session
     * @return whether its viewer, world, permission and movement remain valid
     */
    private boolean valid(MenuSession session) {
        Player viewer = session.viewer;
        if (!viewer.isOnline() || viewer.isDead() || !viewer.getWorld().equals(session.sceneSession.openingEye.getWorld())
                || !DisplayFrame.allowed(viewer, session.definition.permission()) || !session.access.test(viewer)) return false;
        double max = session.definition.input().maxMovement();
        // Body movement, not look direction or a client-only camera, invalidates the session.
        if (session.sceneSession.cursor != null && (viewer.isInsideVehicle() || viewer.isSleeping() || viewer.isGliding()
                || viewer.getGameMode() == GameMode.SPECTATOR || tick >= session.sceneSession.expiresAt)) return false;
        return session.sceneSession.cursor == null
                ? viewer.getEyeLocation().distanceSquared(session.sceneSession.openingEye) <= max * max
                : viewer.getLocation().distanceSquared(session.sceneSession.openingBody) <= max * max;
    }

    /**
     * Resolves a fresh hit from the current server-known eye pose, with block occlusion.
     * @param session current session
     * @param eye current eye pose, or null for a detached cursor
     * @return permitted target, or null
     */
    private DisplayFrame.Target target(MenuSession session, Location eye) {
        if (session.sceneSession.cursor != null) {
            DisplayFrame.Target target = session.frame.target(session.sceneSession.cursor.x(), session.sceneSession.cursor.y());
            return target != null && target.allowed(session.viewer) ? target : null;
        }
        double reach = session.definition.canvas().distance() + session.definition.input().maxMovement() + 2;
        var hit = session.sceneSession.geometry.intersect(vec(eye), direction(eye), reach);
        if (hit == null) return null;
        DisplayFrame.Target target = session.frame.target(hit.x(), hit.y());
        if (target == null || !target.allowed(session.viewer)) return null;
        if (eye.getWorld().rayTraceBlocks(eye, eye.getDirection(), hit.distance(), FluidCollisionMode.NEVER, true) != null) return null;
        return target;
    }

    /**
     * Applies hover only when the target changes.
     * @param session current session
     * @param eye current eye pose, or null for a detached cursor
     */
    private void updateHover(MenuSession session, Location eye) {
        session.lastEye = eye;
        DisplayFrame.Target target = target(session, eye);
        String key = target == null ? null : target.key();
        if (!Objects.equals(key, session.hovered)) {
            session.sceneSession.backend.hover(key);
            session.hovered = key;
        }
    }

    /**
     * Accepts at most one scheduled click per session and revalidates it before execution.
     * @param session current session
     */
    private void click(MenuSession session) {
        if (session.pending || tick < session.nextClick || !valid(session)) return;
        DisplayFrame.Target target = target(session, session.sceneSession.cursor == null ? session.viewer.getEyeLocation() : null);
        if (target == null) return;
        session.pending = true;
        session.nextClick = tick + session.definition.input().clickCooldown();
        Runnable execute = () -> {
            session.pending = false;
            if (sessions.get(session.viewer.getUniqueId()) != session || !valid(session)) return;
            try {
                // Recheck target identity and permissions after the input event finishes.
                DisplayFrame.Target fresh = target(session, session.sceneSession.cursor == null ? session.viewer.getEyeLocation() : null);
                if (fresh == null || !fresh.equals(target)) return;
                switch (fresh.action().type()) {
                    case CLOSE -> close(session.viewer);
                    case PREV_PAGE -> page(session, session.frame.page().page() - 1);
                    case NEXT_PAGE -> page(session, session.frame.page().page() + 1);
                    case CUSTOM -> actions.execute(fresh.action().key(), new ActionContext(session.viewer, fresh.action().value(),
                            () -> sessions.close(session.viewer.getUniqueId(), session)));
                    case NONE -> { }
                }
            } catch (RuntimeException | LinkageError failure) {
                owner.getLogger().log(Level.WARNING, "Display Menu action failed", failure);
                sessions.close(session.viewer.getUniqueId(), session);
            }
        };
        if (session.sceneSession.cursor != null) execute.run();
        else Bukkit.getScheduler().runTask(owner, execute);
    }

    /**
     * Schedules a view-specific navigation action using the same cooldown and stale-view guard as selection.
     * @param session current view
     */
    private void back(MenuSession session) {
        String key = session.definition.backActionKey();
        if (key.isEmpty() || session.pending || tick < session.nextClick || !valid(session)) return;
        session.pending = true;
        session.nextClick = tick + session.definition.input().clickCooldown();
        Runnable execute = () -> {
            session.pending = false;
            if (sessions.get(session.viewer.getUniqueId()) != session || !valid(session)) return;
            try {
                actions.execute(key, new ActionContext(session.viewer, "", () -> sessions.close(session.viewer.getUniqueId(), session)));
            } catch (RuntimeException | LinkageError failure) {
                owner.getLogger().log(Level.WARNING, "Display Menu back action failed", failure);
                sessions.close(session.viewer.getUniqueId(), session);
            }
        };
        if (session.sceneSession.cursor != null) execute.run();
        else Bukkit.getScheduler().runTask(owner, execute);
    }

    /**
     * @param session current session
     * @param requested next page index
     */
    private void page(MenuSession session, int requested) {
        Grid grid = session.definition.grid();
        if (grid == null || grid.window(session.entries.size(), requested).page() == session.frame.page().page()) return;
        DisplayFrame frame = DisplayFrame.compile(session.viewer, session.definition, session.entries, requested);
        session.sceneSession.backend.hover(null);
        session.hovered = null;
        session.sceneSession.backend.render(frame);
        session.frame = frame;
        updateHover(session, session.sceneSession.cursor == null ? session.viewer.getEyeLocation() : null);
    }

    /** @param session removed session; cleanup must not reinsert it */
    private void dispose(MenuSession session) {
        try { session.sceneSession.backend.close(); }
        catch (RuntimeException | LinkageError failure) {
            session.sceneSession.lease.fail(failure);
            owner.getLogger().log(Level.WARNING, "Display Menu cleanup failed", failure);
        }
        finally { coordinator.release(session.sceneSession.lease); }
    }

    /** @param event player interaction; modal sessions never forward it into the world */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onInteract(PlayerInteractEvent event) {
        MenuSession session = sessions.get(event.getPlayer().getUniqueId());
        if (session == null) return;
        event.setUseInteractedBlock(Event.Result.DENY);
        event.setUseItemInHand(Event.Result.DENY);
        if (session.sceneSession.cursor != null || event.getHand() == EquipmentSlot.OFF_HAND) return;
        boolean select = switch (event.getAction()) {
            case LEFT_CLICK_AIR, LEFT_CLICK_BLOCK -> session.definition.input().select() == Select.LEFT_CLICK;
            case RIGHT_CLICK_AIR, RIGHT_CLICK_BLOCK -> session.definition.input().select() == Select.RIGHT_CLICK;
            default -> false;
        };
        if (select) click(session);
    }

    /** @param event reinforces modal interaction denial after normal-priority listeners */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onInteractGuard(PlayerInteractEvent event) {
        if (sessions.get(event.getPlayer().getUniqueId()) != null) {
            event.setUseInteractedBlock(Event.Result.DENY);
            event.setUseItemInHand(Event.Result.DENY);
        }
    }

    /** @param event exact entity interaction blocked during a modal display session */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onEntityInteractAt(PlayerInteractAtEntityEvent event) {
        if (sessions.get(event.getPlayer().getUniqueId()) != null) event.setCancelled(true);
    }

    /** @param event block placement blocked during a modal display session */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onPlace(BlockPlaceEvent event) {
        if (sessions.get(event.getPlayer().getUniqueId()) != null) event.setCancelled(true);
    }

    /** @param event block damage blocked during a modal display session */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onBlockDamage(BlockDamageEvent event) {
        if (sessions.get(event.getPlayer().getUniqueId()) != null) event.setCancelled(true);
    }

    /** @param event entity interaction blocked during a modal display session */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onEntityInteract(PlayerInteractEntityEvent event) {
        if (sessions.get(event.getPlayer().getUniqueId()) != null) event.setCancelled(true);
    }

    /** @param event block break blocked during a modal display session */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onBreak(BlockBreakEvent event) {
        if (sessions.get(event.getPlayer().getUniqueId()) != null) event.setCancelled(true);
    }

    /** @param event item drop blocked during a modal display session */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDrop(PlayerDropItemEvent event) {
        if (sessions.get(event.getPlayer().getUniqueId()) != null) event.setCancelled(true);
    }

    /** @param event hotbar changes blocked during a modal display session */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onHeld(PlayerItemHeldEvent event) {
        if (sessions.get(event.getPlayer().getUniqueId()) != null) event.setCancelled(true);
    }

    /** @param event offhand swap gesture */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onSwap(PlayerSwapHandItemsEvent event) {
        MenuSession session = sessions.get(event.getPlayer().getUniqueId());
        if (session == null) return;
        event.setCancelled(true);
        if (session.sceneSession.cursor == null) {
            if (session.definition.input().close() == Close.SWAP_HAND) close(event.getPlayer());
            else back(session);
        }
    }

    /** @param event sneak close gesture */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSneak(PlayerToggleSneakEvent event) {
        MenuSession session = sessions.get(event.getPlayer().getUniqueId());
        if (session != null && session.sceneSession.cursor == null && event.isSneaking() && session.definition.input().close() == Close.SNEAK) close(event.getPlayer());
    }

    /** @param event damage event; never allow a modal user to melee another entity */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onAttack(EntityDamageByEntityEvent event) {
        if (event.getDamager() instanceof Player player) {
            MenuSession session = sessions.get(player.getUniqueId());
            if (session != null) {
                event.setCancelled(true);
                if (session.sceneSession.cursor == null && session.definition.input().select() == Select.LEFT_CLICK) click(session);
            }
        }
    }

    /** @param event real damage to the viewer */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent event) {
        if (event.getEntity() instanceof Player viewer) {
            MenuSession session = sessions.get(viewer.getUniqueId());
            if (session != null && session.definition.input().closeOnDamage()) close(viewer);
        }
    }

    /** @param event inventory opening supersedes the display session */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onInventory(InventoryOpenEvent event) {
        if (event.getPlayer() instanceof Player player) close(player);
    }

    /** @param event successful teleport closes an anchored menu */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) { close(event.getPlayer()); }

    /** @param event a game-mode transition supersedes the session camera */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onGameMode(PlayerGameModeChangeEvent event) { close(event.getPlayer()); }

    /** @param event world change closes an anchored menu */
    @EventHandler
    public void onWorldChange(PlayerChangedWorldEvent event) { close(event.getPlayer()); }

    /** @param event quit releases the scene */
    @EventHandler
    public void onQuit(PlayerQuitEvent event) { close(event.getPlayer()); }

    /** @param event death releases the scene */
    @EventHandler
    public void onDeath(PlayerDeathEvent event) { close(event.getEntity()); }

    /** @param event plugin disable event */
    @EventHandler
    public void onDisable(PluginDisableEvent event) {
        if (event.getPlugin() == owner) close();
        else if (event.getPlugin().getName().equalsIgnoreCase("packetevents")) {
            try { closeAll(); }
            finally { backend.close(); }
        }
    }

    /** Unregisters listeners, stops the scheduler and releases all owned sessions. */
    @Override
    public void close() {
        requireMainThread();
        if (closed) return;
        closed = true;
        if (tickTask != null) { tickTask.cancel(); tickTask = null; }
        try { sessions.closeAll(); }
        finally {
            try { HandlerList.unregisterAll(this); }
            finally {
                try { coordinator.close(); }
                finally { backend.close(); }
            }
        }
    }

    /** Rejects accidental async access to Bukkit and session state. */
    private static void requireMainThread() {
        if (!Bukkit.isPrimaryThread()) throw new IllegalStateException("Display Menu requires the primary server thread");
    }

    /**
     * @param location Bukkit location
     * @return immutable vector
     */
    private static Vec vec(Location location) { return new Vec(location.getX(), location.getY(), location.getZ()); }

    /**
     * @param location Bukkit location
     * @return unit view direction
     */
    private static Vec direction(Location location) {
        var direction = location.getDirection();
        return new Vec(direction.getX(), direction.getY(), direction.getZ());
    }

    /** Trusted server-side context; the value is resolved from the registered template, never a client payload. */
    public record ActionContext(Player player, String value, Runnable closeSession) { }

    /** Scene infrastructure that survives compatible view changes. Confined to the primary thread. */
    private static final class SceneSession {
        private final CanvasGeometry geometry;
        private final Location openingEye;
        private final Location openingBody;
        private final DisplayRenderBackend.Scene backend;
        private final VirtualCursor cursor;
        private final long expiresAt;
        private final SessionCoordinator.Lease lease;

        /**
         * Creates an owned scene with its immutable lifetime, origin and ownership token.
         * @param viewer viewer
         * @param definition initial menu definition
         * @param geometry anchored canvas
         * @param openingEye initial eye pose
         * @param backend owned transport scene
         * @param expiresAt absolute runtime tick deadline
         * @param lease server-wide viewer lease
         */
        private SceneSession(Player viewer, DisplayMenuDefinition definition, CanvasGeometry geometry, Location openingEye,
                             DisplayRenderBackend.Scene backend, long expiresAt, SessionCoordinator.Lease lease) {
            this.geometry = geometry;
            this.openingEye = openingEye;
            this.openingBody = viewer.getLocation();
            this.backend = backend;
            this.expiresAt = expiresAt;
            this.lease = lease;
            this.cursor = definition.camera().detached() ? new VirtualCursor(geometry.canvasWidth(), geometry.canvasHeight(),
                    definition.camera().cursorSpeed()) : null;
            if (cursor != null) {
                var settings = definition.camera().mouse();
                cursor.translate((settings.startX() - .5) * geometry.canvasWidth(), (settings.startY() - .5) * geometry.canvasHeight());
            }
        }
    }

    /** One view identity; replacing it invalidates stale actions without destroying its scene. */
    private static final class MenuSession {
        private final Player viewer;
        private final DisplayMenuDefinition definition;
        private final Predicate<Player> access;
        private final List<DisplayEntry> entries;
        private final SceneSession sceneSession;
        private DisplayFrame frame;
        private Location lastEye;
        private String hovered;
        private long nextClick;
        private boolean pending;

        /**
         * Creates a new view on the supplied scene.
         * @param viewer player
         * @param definition compiled template
         * @param entries entry snapshot
         * @param sceneSession owned scene infrastructure
         * @param frame initial visible frame
         * @param access additional access guard
         */
        private MenuSession(Player viewer, DisplayMenuDefinition definition, List<DisplayEntry> entries,
                            SceneSession sceneSession, DisplayFrame frame, Predicate<Player> access) {
            this.viewer = viewer;
            this.definition = definition;
            this.access = access;
            this.entries = entries;
            this.sceneSession = sceneSession;
            this.frame = frame;
        }

        /**
         * Transfers a compatible scene into a fresh view while preserving the click cooldown.
         * @param previous previous view owning the scene lease
         * @param definition next definition with identical scene and input settings
         * @param entries next permitted entries
         * @param frame next visible frame
         * @param access next additional access guard
         */
        private MenuSession(MenuSession previous, DisplayMenuDefinition definition, List<DisplayEntry> entries,
                            DisplayFrame frame, Predicate<Player> access) {
            this(previous.viewer, definition, entries, previous.sceneSession, frame, access);
            this.nextClick = previous.nextClick;
        }
    }
}
