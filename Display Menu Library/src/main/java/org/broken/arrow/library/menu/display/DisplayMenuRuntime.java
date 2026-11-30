package org.broken.arrow.library.menu.display;

import org.broken.arrow.library.menu.core.ActionRegistry;
import org.broken.arrow.library.menu.core.DataProviderRegistry;
import org.broken.arrow.library.menu.core.MenuData;
import org.broken.arrow.library.menu.core.MenuHistory;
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
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.function.Function;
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
    private final DataProviderRegistry<DataContext, List<DisplayEntry>> providers = new DataProviderRegistry<>();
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
        if (!definition.data().provider().isEmpty() && !providers.contains(definition.data().provider()))
            throw new IllegalArgumentException("Unknown data provider: " + definition.data().provider());
        validateActions(definition.components(), definition, "main");
        if (definition.grid() != null) validateActions(definition.grid().template(), definition, "main");
        for (var entry : definition.areas().entrySet()) {
            if (!providers.contains(entry.getValue().data().provider())) throw new IllegalArgumentException("Unknown area provider: " + entry.getKey());
            validateActions(entry.getValue().grid().template(), definition, entry.getKey());
        }
    }

    /**
     * Checks every action, including sequence children, before publishing a view.
     * @param nodes compiled component nodes
     * @param definition menu definition
     * @param area inherited data area
     */
    private void validateActions(List<Node> nodes, DisplayMenuDefinition definition, String area) {
        for (Node node : nodes) validateAction(node.action(), definition, area);
    }

    /**
     * Validates an action against owner-registered callbacks and configured views.
     * @param action action descriptor
     * @param definition menu definition
     * @param area inherited viewport
     */
    private void validateAction(Action action, DisplayMenuDefinition definition, String area) {
        String scope = action.area().isEmpty() ? area : action.area();
        Data data = scope.equals("main") ? definition.data() : definition.areas().containsKey(scope) ? definition.areas().get(scope).data() : null;
        if (data == null) throw new IllegalArgumentException("Unknown data area: " + scope);
        if (action.type() == ActionType.CUSTOM && !actions.contains(action.key()))
            throw new IllegalArgumentException("Unknown action: " + action.key());
        if (action.type() == ActionType.REFRESH && definition.data().provider().isEmpty()) throw new IllegalArgumentException("REFRESH requires a data provider");
        if (action.type() == ActionType.SET_VIEW && !data.views().containsKey(action.value()))
            throw new IllegalArgumentException("Unknown data view: " + action.value());
        for (Action step : action.steps()) validateAction(step, definition, area);
    }

    /**
     * Registers an owner-supplied, non-blocking data snapshot provider.
     * @param key namespaced provider key
     * @param provider main-thread data callback
     */
    public void registerProvider(String key, Function<DataContext, List<DisplayEntry>> provider) {
        requireMainThread();
        if (closed) throw new IllegalStateException("Display runtime is closed");
        providers.register(key, provider);
    }

    /**
     * Opens a menu using its declared provider and trusted contextual arguments.
     * @param viewer viewer
     * @param definition compiled definition
     * @param arguments server-owned scalar arguments
     * @param access additional server-side access guard
     * @return server-side outcome
     */
    public DisplayOpenResult openProvided(Player viewer, DisplayMenuDefinition definition, Map<String, ?> arguments, Predicate<Player> access) {
        requireMainThread();
        if (closed) return DisplayOpenResult.RUNTIME_CLOSED;
        if (!definition.enabled()) return DisplayOpenResult.DISABLED;
        if (!supportedServer()) return DisplayOpenResult.UNSUPPORTED_SERVER;
        if (!viewer.isOnline() || viewer.isDead()) return DisplayOpenResult.INVALID_PLAYER_STATE;
        if (!DisplayFrame.allowed(viewer, definition.permission()) || !access.test(viewer)) return DisplayOpenResult.PERMISSION_DENIED;
        var platform = DisplayClientDetector.detect(viewer.getUniqueId());
        if (platform == DisplayClientDetector.Platform.BEDROCK) return DisplayOpenResult.BEDROCK_CLIENT;
        if (platform == DisplayClientDetector.Platform.UNKNOWN || (platform == DisplayClientDetector.Platform.NO_LOCAL_BRIDGE && definition.requireClientDetector())) return DisplayOpenResult.CLIENT_PLATFORM_UNKNOWN;
        try {
            validate(definition);
            DataContext context = new DataContext(viewer, arguments);
            List<DisplayEntry> rows = providers.resolve(definition.data().provider(), context);
            Map<String, DisplayAreaState> areas = resolveAreas(viewer, definition, context, Map.of());
            return openResolved(viewer, definition, rows, access, context, areas);
        } catch (RuntimeException | LinkageError failure) {
            owner.getLogger().log(Level.WARNING, "Failed to resolve Display data: " + definition.id(), failure);
            return DisplayOpenResult.INVALID_DEFINITION;
        }
    }

    /**
     * Resolves additional independent data sources only when their area permission is granted.
     * @param viewer viewer
     * @param definition current menu
     * @param context trusted provider arguments
     * @param positions previously selected area positions
     * @return independently authorized area snapshots
     */
    private Map<String, DisplayAreaState> resolveAreas(Player viewer, DisplayMenuDefinition definition, DataContext context, Map<String, AreaPosition> positions) {
        Map<String, DisplayAreaState> result = new LinkedHashMap<>();
        for (var entry : definition.areas().entrySet()) {
            Area area = entry.getValue();
            if (!DisplayFrame.allowed(viewer, area.permission())) continue;
            List<DisplayEntry> rows = authorized(viewer, providers.resolve(area.data().provider(), context));
            AreaPosition old = positions.get(entry.getKey());
            result.put(entry.getKey(), new DisplayAreaState(rows, old == null ? area.data().defaultView() : old.view(), old == null ? 0 : old.page()));
        }
        return result;
    }

    /**
     * Captures only viewport positions, never old row snapshots.
     * @param session active view
     * @return bounded immutable positions
     */
    private static Map<String, AreaPosition> positions(MenuSession session) {
        Map<String, AreaPosition> result = new LinkedHashMap<>();
        session.areas.forEach((key, state) -> {
            var page = session.frame.areaPages().get(key);
            if (page != null) result.put(key, new AreaPosition(state.view(), page.page()));
        });
        return Map.copyOf(result);
    }

    /**
     * Refreshes an active provider view explicitly, preserving its scene, named view and clamped page.
     * @param viewer viewer
     * @return whether the current view was refreshed
     */
    public boolean refresh(Player viewer) {
        requireMainThread();
        MenuSession session = sessions.get(viewer.getUniqueId());
        if (session == null || session.dataContext == null || !valid(session)) return false;
        try {
            List<DisplayEntry> entries = authorized(viewer, providers.resolve(session.definition.data().provider(), session.dataContext));
            if (sessions.get(viewer.getUniqueId()) != session || !valid(session)) return false;
            Map<String, DisplayAreaState> areas = resolveAreas(viewer, session.definition, session.dataContext, positions(session));
            if (sessions.get(viewer.getUniqueId()) != session || !valid(session)) return false;
            DisplayFrame frame = DisplayFrame.compile(viewer, session.definition, session.definition.data().apply(entries, session.view), session.frame.page().page(), session.view, areas);
            MenuSession replacement = new MenuSession(session, session.definition, entries, frame, session.access);
            replacement.view = session.view;
            replacement.dataContext = session.dataContext;
            replacement.areas.putAll(areas);
            session.sceneSession.backend.resetGestures();
            session.sceneSession.backend.hover(null);
            session.sceneSession.backend.render(frame);
            if (!sessions.transfer(viewer.getUniqueId(), session, replacement)) throw new IllegalStateException("View changed during refresh");
            updateHover(replacement, replacement.sceneSession.cursor == null ? viewer.getEyeLocation() : null);
            return true;
        } catch (RuntimeException | LinkageError failure) {
            owner.getLogger().log(Level.WARNING, "Failed to refresh Display data", failure);
            close(viewer);
            return false;
        }
    }

    /**
     * Validates and freezes the authorized snapshot before any layout or item resolution.
     * @param viewer viewer
     * @param rows source rows
     * @return immutable authorized entries
     */
    private static List<DisplayEntry> authorized(Player viewer, List<DisplayEntry> rows) {
        if (rows.size() > 100000) throw new IllegalArgumentException("Data snapshot exceeds row limit");
        Set<String> ids = new HashSet<>();
        return rows.stream().filter(entry -> entry.allowed(viewer))
                .peek(entry -> { if (!ids.add(entry.id())) throw new IllegalArgumentException("Duplicate entry: " + entry.id()); }).toList();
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
        if (!definition.areas().isEmpty()) return DisplayOpenResult.INVALID_DEFINITION;
        return openResolved(viewer, definition, data, access, null, Map.of());
    }

    /**
     * Opens a resolved primary snapshot and independent area snapshots through the ordered renderer fallback.
     * @param viewer viewer
     * @param definition compiled template
     * @param data primary snapshot
     * @param access live view access guard
     * @param context optional provider context
     * @param areas authorized independent snapshots
     * @return server-side outcome
     */
    private DisplayOpenResult openResolved(Player viewer, DisplayMenuDefinition definition, List<DisplayEntry> data, Predicate<Player> access,
                                           DataContext context, Map<String, DisplayAreaState> areas) {
        DisplayOpenResult result = openInternal(viewer, definition, data, access, context, areas);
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
            result = openInternal(viewer, attempt, data, access, context, areas);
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
     * @param context trusted provider context, if applicable
     * @param areas independent data snapshots
     * @return open outcome
     */
    private DisplayOpenResult openInternal(Player viewer, DisplayMenuDefinition definition, List<DisplayEntry> data, Predicate<Player> access,
                                           DataContext context, Map<String, DisplayAreaState> areas) {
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
            entries = authorized(viewer, data);
            frame = DisplayFrame.compile(viewer, definition, definition.data().apply(entries, definition.data().defaultView()), 0, definition.data().defaultView(), areas);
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
            replacement.dataContext = context;
            replacement.areas.putAll(areas);
            try {
                previous.sceneSession.backend.resetGestures();
                previous.sceneSession.backend.hover(null);
                previous.sceneSession.backend.render(frame);
                if (!sessions.transfer(viewer.getUniqueId(), previous, replacement)) throw new IllegalStateException("Display scene changed during transfer");
                // Provider-backed history retains only trusted arguments, not potentially large row snapshots.
                if (!previous.definition.id().equals(definition.id()) && previous.dataContext != null)
                    previous.sceneSession.history.push(new HistoryView(previous.definition, previous.access, previous.dataContext,
                            previous.view, previous.frame.page().page(), positions(previous)));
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
            session.dataContext = context;
            session.areas.putAll(areas);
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
                    if (input.back() && !input.select()) {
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
                        String area = scrollArea(session);
                        page(session, area, currentPage(session, area) + input.pageDelta());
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
        for (String id : session.areas.keySet()) if (!DisplayFrame.allowed(viewer, session.definition.areas().get(id).permission())) return false;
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
                executeAction(session, fresh, fresh.action());
            } catch (RuntimeException | LinkageError failure) {
                owner.getLogger().log(Level.WARNING, "Display Menu action failed", failure);
                sessions.close(session.viewer.getUniqueId(), session);
            }
        };
        if (session.sceneSession.cursor != null) execute.run();
        else Bukkit.getScheduler().runTask(owner, execute);
    }

    /**
     * Executes ordered steps only while the original authorized view remains active.
     * @param session original view
     * @param target original authorized hit target
     * @param action current bound action
     */
    private void executeAction(MenuSession session, DisplayFrame.Target target, Action action) {
        if (sessions.get(session.viewer.getUniqueId()) != session || !valid(session) || !target.allowed(session.viewer) || !session.frame.targets().contains(target)) return;
        switch (action.type()) {
            case CLOSE -> close(session.viewer);
            case PREV_PAGE -> page(session, action.area(), currentPage(session, action.area()) - 1);
            case NEXT_PAGE -> page(session, action.area(), currentPage(session, action.area()) + 1);
            case SET_VIEW -> changeView(session, action.area(), action.value());
            case REFRESH -> refresh(session.viewer);
            case BACK -> goBack(session.viewer);
            case CUSTOM -> actions.execute(action.key(), new ActionContext(session.viewer, action.value(),
                    () -> sessions.close(session.viewer.getUniqueId(), session)));
            case SEQUENCE -> {
                for (Action step : action.steps()) executeAction(session, target, step);
            }
            case NONE -> { }
        }
    }

    /**
     * Selects a named filter/order and resets the viewport.
     * @param session current view
     * @param area data viewport
     * @param view configured view name
     */
    private void changeView(MenuSession session, String area, String view) {
        if (!area.equals("main")) {
            DisplayAreaState previous = session.areas.get(area);
            if (previous == null || previous.view().equals(view)) return;
            session.areas.put(area, new DisplayAreaState(previous.rows(), view, 0));
            rebuild(session, session.frame.page().page());
            return;
        }
        if (session.view.equals(view)) return;
        List<DisplayEntry> visible = session.definition.data().apply(authorized(session.viewer, session.entries), view);
        DisplayFrame frame = DisplayFrame.compile(session.viewer, session.definition, visible, 0, view, session.areas);
        session.view = view;
        render(session, frame);
    }

    /**
     * Schedules a view-specific navigation action using the same cooldown and stale-view guard as selection.
     * @param session current view
     */
    private void back(MenuSession session) {
        String key = session.definition.backActionKey();
        if (session.pending || tick < session.nextClick || !valid(session)) return;
        session.pending = true;
        session.nextClick = tick + session.definition.input().clickCooldown();
        Runnable execute = () -> {
            session.pending = false;
            if (sessions.get(session.viewer.getUniqueId()) != session || !valid(session)) return;
            try {
                if (!goBack(session.viewer) && !key.isEmpty() && sessions.get(session.viewer.getUniqueId()) == session)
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
     * Restores the latest compatible provider-backed view, resolving its data afresh.
     * @param viewer viewer
     * @return whether a previous authorized view was restored
     */
    public boolean goBack(Player viewer) {
        requireMainThread();
        MenuSession current = sessions.get(viewer.getUniqueId());
        if (current == null || !valid(current)) return false;
        HistoryView prior;
        while ((prior = current.sceneSession.history.pop()) != null) {
            if (!DisplayFrame.allowed(viewer, prior.definition().permission()) || !prior.access().test(viewer)) continue;
            try {
                List<DisplayEntry> entries = authorized(viewer, providers.resolve(prior.definition().data().provider(), prior.context()));
                if (sessions.get(viewer.getUniqueId()) != current || !valid(current)) return false;
                Map<String, DisplayAreaState> areas = resolveAreas(viewer, prior.definition(), prior.context(), prior.areas());
                if (sessions.get(viewer.getUniqueId()) != current || !valid(current) || !prior.access().test(viewer)) return false;
                DisplayFrame frame = DisplayFrame.compile(viewer, prior.definition(), prior.definition().data().apply(entries, prior.view()), prior.page(), prior.view(), areas);
                MenuSession replacement = new MenuSession(current, prior.definition(), entries, frame, prior.access());
                replacement.view = prior.view();
                replacement.dataContext = prior.context();
                replacement.areas.putAll(areas);
                current.sceneSession.backend.resetGestures();
                current.sceneSession.backend.hover(null);
                current.sceneSession.backend.render(frame);
                if (!sessions.transfer(viewer.getUniqueId(), current, replacement)) throw new IllegalStateException("View changed during back navigation");
                updateHover(replacement, replacement.sceneSession.cursor == null ? viewer.getEyeLocation() : null);
                return true;
            } catch (RuntimeException | LinkageError failure) {
                owner.getLogger().log(Level.WARNING, "Failed to restore prior Display view", failure);
                close(viewer);
                return false;
            }
        }
        return false;
    }

    /**
     * Selects the independent data area beneath the detached cursor for held-slot scrolling.
     * @param session current view
     * @return area name or main viewport
     */
    private static String scrollArea(MenuSession session) {
        var cursor = session.sceneSession.cursor;
        if (cursor != null) for (String id : session.areas.keySet())
            if (session.definition.areas().get(id).grid().bounds().contains(cursor.x(), cursor.y())) return id;
        return "main";
    }

    /**
     * Resolves the currently clamped page of a viewport.
     * @param session active view
     * @param area viewport name
     * @return zero-based page, or zero when absent
     */
    private static int currentPage(MenuSession session, String area) {
        if (area.equals("main")) return session.frame.page().page();
        var page = session.frame.areaPages().get(area);
        return page == null ? 0 : page.page();
    }

    /**
     * Navigates one viewport without changing the others.
     * @param session current session
     * @param area data viewport
     * @param requested next page index
     */
    private void page(MenuSession session, String area, int requested) {
        if (!area.equals("main")) {
            DisplayAreaState state = session.areas.get(area);
            if (state == null) return;
            var configured = session.definition.areas().get(area);
            int next = new DisplayAreaState(state.rows(), state.view(), requested).window(session.viewer, configured).page().page();
            if (next == currentPage(session, area)) return;
            session.areas.put(area, new DisplayAreaState(state.rows(), state.view(), next));
            rebuild(session, session.frame.page().page());
            return;
        }
        Grid grid = session.definition.grid();
        if (grid == null) return;
        List<DisplayEntry> visible = session.definition.data().apply(authorized(session.viewer, session.entries), session.view);
        if (grid.window(visible.size(), requested).page() == session.frame.page().page()) return;
        DisplayFrame frame = DisplayFrame.compile(session.viewer, session.definition, visible, requested, session.view, session.areas);
        render(session, frame);
    }

    /**
     * Rebuilds the visible frame after an independent area changes.
     * @param session current session
     * @param page primary page to retain
     */
    private void rebuild(MenuSession session, int page) {
        var visible = session.definition.data().apply(authorized(session.viewer, session.entries), session.view);
        render(session, DisplayFrame.compile(session.viewer, session.definition, visible, page, session.view, session.areas));
    }

    /**
     * Applies a newly compiled frame to the existing scene.
     * @param session current view
     * @param frame next frame
     */
    private void render(MenuSession session, DisplayFrame frame) {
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

    /** Server-owned arguments for a registered source; never populated directly from client packets. */
    public record DataContext(Player viewer, Map<String, ?> arguments) {
        /**
         * Freezes trusted scalar arguments for subsequent refresh.
         * @param viewer viewer
         * @param arguments server-owned arguments
         */
        public DataContext { Objects.requireNonNull(viewer); arguments = MenuData.snapshot(arguments); }
    }

    /** Retained provider context and viewport, without a stale data snapshot or transport reference. */
    private record HistoryView(DisplayMenuDefinition definition, Predicate<Player> access, DataContext context, String view, int page,
                               Map<String, AreaPosition> areas) { }

    /** Lightweight saved position of one independent area. */
    private record AreaPosition(String view, int page) { }

    /** Scene infrastructure that survives compatible view changes. Confined to the primary thread. */
    private static final class SceneSession {
        private final CanvasGeometry geometry;
        private final Location openingEye;
        private final Location openingBody;
        private final DisplayRenderBackend.Scene backend;
        private final VirtualCursor cursor;
        private final long expiresAt;
        private final SessionCoordinator.Lease lease;
        private final MenuHistory<HistoryView> history = new MenuHistory<>(8);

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
        private String view;
        private DataContext dataContext;
        private final Map<String, DisplayAreaState> areas = new LinkedHashMap<>();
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
            this.view = definition.data().defaultView();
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
