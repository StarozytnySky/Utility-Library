package org.broken.arrow.library.menu.display;

import org.broken.arrow.library.menu.core.ActionRegistry;
import org.broken.arrow.library.menu.core.DataProviderRegistry;
import org.broken.arrow.library.menu.core.MenuData;
import org.broken.arrow.library.menu.core.MenuHistory;
import org.broken.arrow.library.menu.core.MenuVariables;
import org.broken.arrow.library.menu.core.MenuUpdateClock;
import org.broken.arrow.library.menu.core.MenuRefreshPolicy;
import org.broken.arrow.library.menu.core.SnapshotGate;
import org.broken.arrow.library.menu.core.MenuEventBuffer;
import org.broken.arrow.library.menu.core.MenuEventBindings;
import org.broken.arrow.library.menu.core.MenuViewEvent;
import org.broken.arrow.library.menu.core.MenuViewEvent.Type;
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

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.function.Function;
import java.util.concurrent.CompletionStage;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.Optional;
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
    private final DataProviderRegistry<AsyncDataContext, CompletionStage<List<DisplayEntry>>> asyncProviders = new DataProviderRegistry<>();
    private final DataProviderRegistry<TextContext, Optional<String>> textProviders = new DataProviderRegistry<>();
    private final SessionRegistry<MenuSession> sessions = new SessionRegistry<>(this::dispose);
    private BukkitTask tickTask;
    private BukkitTask eventTask;
    private final List<Consumer<MenuViewEvent>> observers = new ArrayList<>();
    private final MenuEventBuffer events = new MenuEventBuffer(1024);
    private final ActionRegistry<MenuViewEvent> eventActions = new ActionRegistry<>();
    private final java.util.ArrayDeque<HookDelivery> hooks = new java.util.ArrayDeque<>();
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
     * Adds an owner-scoped observer of logical view transitions. Notifications are delivered on the
     * primary thread in a deferred batch, after state changes, and may refer to a view that has since closed.
     * Observations are not an authorization or transaction mechanism; overflow discards old observations.
     * @param observer trusted observation callback
     */
    public void addObserver(Consumer<MenuViewEvent> observer) {
        requireMainThread();
        if (closed) throw new IllegalStateException("Display runtime is closed");
        Objects.requireNonNull(observer);
        if (observers.contains(observer)) return;
        if (observers.size() >= 16) throw new IllegalStateException("Too many menu observers");
        observers.add(observer);
    }

    /**
     * Removes an observer and discards undelivered observations when the last observer leaves.
     * @param observer registered observation callback
     */
    public void removeObserver(Consumer<MenuViewEvent> observer) {
        requireMainThread();
        observers.remove(observer);
        if (observers.isEmpty() && hooks.isEmpty()) {
            if (eventTask != null) { eventTask.cancel(); eventTask = null; }
            events.drain();
        }
    }

    /** @return number of observations dropped due to the bounded event buffer */
    public long droppedObservations() {
        requireMainThread();
        return events.dropped();
    }

    /**
     * Checks whether a deferred observation still refers to the current authorized logical view.
     * @param viewer viewer
     * @param view logical view identifier
     * @return whether the view remains active
     */
    public boolean isActiveView(Player viewer, UUID view) {
        requireMainThread();
        MenuSession session = sessions.get(viewer.getUniqueId());
        return session != null && session.viewId.equals(view) && valid(session);
    }

    /**
     * Resolves the currently authorized cursor or raycast focus without executing a component action.
     * @param viewer viewer
     * @return stable component key, or empty when no authorized target is focused
     */
    public Optional<String> focusedComponent(Player viewer) {
        requireMainThread();
        MenuSession session = sessions.get(viewer.getUniqueId());
        if (session == null || !valid(session)) return Optional.empty();
        DisplayFrame.Target target = target(session, session.sceneSession.cursor == null ? viewer.getEyeLocation() : null);
        return target == null ? Optional.empty() : Optional.of(target.key());
    }

    /**
     * Cycles visible authorized targets in stable spatial order, moving only the detached virtual cursor.
     * Covered target centers are excluded, so focus never bypasses the authoritative hit-test order.
     * @param viewer viewer
     * @param reverse whether to cycle backwards
     * @return whether an actionable target was focused
     */
    public boolean focusNext(Player viewer, boolean reverse) {
        requireMainThread();
        MenuSession session = sessions.get(viewer.getUniqueId());
        if (session == null || !valid(session) || session.sceneSession.cursor == null || tick < session.interactionBlockedUntil) return false;
        var ordered = new ArrayList<>(session.frame.targets().stream().filter(target -> target.allowed(viewer)
                && session.frame.target(target.center().x(), target.center().y()) == target).toList());
        if (ordered.isEmpty()) return false;
        ordered.sort(java.util.Comparator.comparingDouble((DisplayFrame.Target target) -> target.center().y())
                .thenComparingDouble(target -> target.center().x()).thenComparing(DisplayFrame.Target::key));
        int current = -1;
        for (int index = 0; index < ordered.size(); index++) if (ordered.get(index).key().equals(session.hovered)) { current = index; break; }
        int next = current < 0 ? (reverse ? ordered.size() - 1 : 0) : Math.floorMod(current + (reverse ? -1 : 1), ordered.size());
        var center = ordered.get(next).center();
        var cursor = session.sceneSession.cursor;
        cursor.translate(center.x() - cursor.x(), center.y() - cursor.y());
        session.sceneSession.backend.cursor(cursor.x(), cursor.y());
        updateHover(session, null);
        return true;
    }

    /**
     * Registers an owner-supplied event callback that receives no mutable session or Player.
     * @param key registered event action key
     * @param callback trusted notification handler
     */
    public void registerEventAction(String key, Consumer<MenuViewEvent> callback) {
        requireMainThread();
        if (closed) throw new IllegalStateException("Display runtime is closed");
        eventActions.register(key, callback);
    }

    /**
     * Validates declarative event callback registration before opening or publishing configuration.
     * @param bindings compiled event callback keys
     */
    private void validateEvents(MenuEventBindings bindings) {
        for (var keys : bindings.handlers().values()) for (String key : keys)
            if (!eventActions.contains(key)) throw new IllegalArgumentException("Unknown event action: " + key);
    }

    /**
     * Queues an observation without executing third-party code inside a renderer operation.
     * @param session logical view
     * @param type observation kind
     * @param detail event-specific value
     */
    private void emit(MenuSession session, Type type, String detail) {
        List<String> keys = session.definition.events().keys(type);
        if (type == Type.CLICK || type == Type.DENIED || type == Type.HOVER_ENTER || type == Type.HOVER_EXIT) {
            for (var target : session.frame.targets()) if (target.key().equals(detail)) {
                if (!target.events().keys(type).isEmpty()) {
                    var combined = new ArrayList<>(keys);
                    combined.addAll(target.events().keys(type));
                    keys = List.copyOf(combined);
                }
                break;
            }
        }
        if (closed || observers.isEmpty() && keys.isEmpty()) return;
        MenuViewEvent event = new MenuViewEvent(session.viewer.getUniqueId(), session.viewId, session.definition.id(), type, detail);
        if (!observers.isEmpty()) events.add(event);
        if (!keys.isEmpty()) {
            if (hooks.size() == 1024) hooks.removeFirst();
            hooks.addLast(new HookDelivery(event, keys));
        }
        if (eventTask != null) return;
        try { eventTask = Bukkit.getScheduler().runTask(owner, this::dispatchEvents); }
        catch (RuntimeException | LinkageError failure) {
            events.drain();
            hooks.clear();
            owner.getLogger().log(Level.WARNING, "Failed to schedule Display observations", failure);
        }
    }

    /** Delivers a single runtime-wide batch; observer failures never affect menu state. */
    private void dispatchEvents() {
        eventTask = null;
        List<MenuViewEvent> batch = events.drain();
        List<HookDelivery> callbacks = List.copyOf(hooks);
        hooks.clear();
        for (HookDelivery delivery : callbacks) {
            for (String key : delivery.keys()) {
                if (closed) return;
                MenuViewEvent event = delivery.event();
                MenuSession current = sessions.get(event.viewer());
                if (event.type() != Type.CLOSE && (current == null || !current.viewId.equals(event.view()) || !valid(current))) break;
                // Close is notification-only; do not dispatch stale close callbacks into a replacement view.
                if (event.type() == Type.CLOSE && current != null) break;
                try { eventActions.execute(key, event); }
                catch (RuntimeException | LinkageError failure) { owner.getLogger().log(Level.WARNING, "Display event action failed", failure); }
            }
        }
        List<Consumer<MenuViewEvent>> listeners = List.copyOf(observers);
        for (MenuViewEvent event : batch) {
            for (Consumer<MenuViewEvent> listener : listeners) {
                if (closed) return;
                if (!observers.contains(listener)) continue;
                try { listener.accept(event); }
                catch (RuntimeException | LinkageError failure) { owner.getLogger().log(Level.WARNING, "Display observer failed", failure); }
            }
        }
    }

    /** Deferred immutable callback delivery. */
    private record HookDelivery(MenuViewEvent event, List<String> keys) { }

    /**
     * Announces a successfully installed logical view, including its initial focus when present.
     * @param session installed view
     */
    private void publishOpen(MenuSession session) {
        session.published = true;
        emit(session, Type.OPEN, "");
        if (session.hovered != null) {
            emit(session, Type.FOCUS_CHANGED, session.hovered);
            emit(session, Type.HOVER_ENTER, session.hovered);
        }
    }

    /**
     * Announces logical view closure once, including transitions which retain the scene.
     * @param session removed or replaced view
     * @param reason closure reason
     */
    private void publishClose(MenuSession session, String reason) {
        if (!session.published) return;
        session.published = false;
        emit(session, Type.CLOSE, reason);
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
        if (!definition.asyncProvider().isEmpty() && !asyncProviders.contains(definition.asyncProvider()))
            throw new IllegalArgumentException("Unknown async provider: " + definition.asyncProvider());
        definition.bindings().values().forEach(binding -> {
            if (!textProviders.contains(binding.provider())) throw new IllegalArgumentException("Unknown text provider: " + binding.provider());
        });
        validateEvents(definition.events());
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
        for (Node node : nodes) {
            validateAction(node.action(), definition, area);
            validateEvents(node.events());
        }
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
        if (action.type() == ActionType.REFRESH && definition.data().provider().isEmpty() && definition.asyncProvider().isEmpty()) throw new IllegalArgumentException("REFRESH requires a data provider");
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
     * Registers an owner-supplied non-blocking plain-text binding provider.
     * @param key registered provider key
     * @param provider main-thread callback returning optional resolved text
     */
    public void registerTextProvider(String key, Function<TextContext, Optional<String>> provider) {
        requireMainThread();
        if (closed) throw new IllegalStateException("Display runtime is closed");
        textProviders.register(key, provider);
    }

    /**
     * Compiles a frame, resolving each configured external binding once, not once per cell.
     * @param viewer viewer
     * @param definition compiled menu
     * @param rows authorized rows
     * @param page requested viewport position
     * @param view named view
     * @param areas independent data snapshots
     * @param variables current local variables
     * @param context trusted provider arguments, or null for a context-free view
     * @return compiled frame
     */
    private DisplayFrame compileFrame(Player viewer, DisplayMenuDefinition definition, List<DisplayEntry> rows, int page, String view, Map<String, DisplayAreaState> areas, MenuVariables variables, DataContext context) {
        Map<String, String> values = new LinkedHashMap<>();
        definition.bindings().forEach((key, binding) -> {
            String value = textProviders.resolve(binding.provider(), new TextContext(viewer, binding.value(), context == null ? Map.of() : context.arguments())).orElse(binding.fallback());
            values.put(key, value.length() <= 4096 ? value : binding.fallback());
        });
        return DisplayFrame.compile(viewer, definition, rows, page, view, areas, variables, values);
    }

    /** Trusted configured text request; providers must not perform blocking I/O. */
    public record TextContext(Player viewer, String value, Map<String, ?> arguments) {
        /**
         * Freezes trusted view arguments for an explicitly registered plain-text provider.
         * @param viewer current viewer
         * @param value configured binding argument
         * @param arguments server-owned scalar arguments, never client-supplied values
         */
        public TextContext { Objects.requireNonNull(viewer); Objects.requireNonNull(value); arguments = MenuData.snapshot(arguments); }
    }

    /**
     * Registers an async initial-load and refresh provider. The callback starts non-blocking work on its owner executor;
     * it receives only immutable arguments and IDs, never a Player or a mutable view.
     * @param key registered provider key
     * @param provider worker-backed snapshot callback
     */
    public void registerAsyncProvider(String key, Function<AsyncDataContext, CompletionStage<List<DisplayEntry>>> provider) {
        requireMainThread();
        if (closed) throw new IllegalStateException("Display runtime is closed");
        asyncProviders.register(key, provider);
    }

    /**
     * Starts one worker-backed request for the active explicit snapshot, bounded by the refresh debounce.
     * @param session original view
     * @return whether the worker request was accepted
     */
    private boolean refreshAsync(MenuSession session) {
        if (session.asyncRefreshPending || session.dataContext == null || !valid(session)) return false;
        var requested = beginSnapshotRefresh(session.viewer);
        if (requested.isEmpty()) return false;
        SnapshotTicket ticket = requested.get();
        session.asyncRefreshPending = true;
        session.asyncTicket = ticket;
        session.asyncDeadline = tick + 600;
        try {
            updateVariables(session, session.variables.set(DisplayMenuDefinition.ASYNC_STATE, AsyncState.LOADING.name()));
            if (sessions.get(ticket.viewer()) != session || !valid(session)) return false;
            var context = new AsyncDataContext(ticket.viewer(), session.dataContext.arguments());
            asyncProviders.resolve(session.definition.asyncProvider(), context).whenComplete((rows, failure) -> {
                // The worker never accesses the mutable session registry or Bukkit player state.
                List<DisplayEntry> snapshot = null;
                Throwable error = failure;
                if (error == null) {
                    try { snapshot = List.copyOf(rows); }
                    catch (RuntimeException invalid) { error = invalid; }
                }
                List<DisplayEntry> result = snapshot;
                Throwable problem = error;
                try { Bukkit.getScheduler().runTask(owner, () -> finishAsync(ticket, result, problem)); }
                catch (RuntimeException | LinkageError ignored) { /* Plugin shutdown retires the session. */ }
            });
            return true;
        } catch (RuntimeException | LinkageError failure) {
            finishAsync(ticket, null, failure);
            return false;
        }
    }

    /**
     * Publishes only the matching active result, clearing the single-flight flag on success or failure.
     * @param ticket original opaque request
     * @param rows immutable result, or null on error
     * @param failure worker failure, or null
     */
    private void finishAsync(SnapshotTicket ticket, List<DisplayEntry> rows, Throwable failure) {
        MenuSession session = sessions.get(ticket.viewer());
        if (session == null || !session.snapshotGate.consume(ticket.request())) return;
        session.asyncRefreshPending = false;
        session.asyncTicket = null;
        if (!valid(session)) {
            sessions.close(ticket.viewer(), session);
            return;
        }
        if (failure != null) {
            asyncFailed(session, failure);
            return;
        }
        List<DisplayEntry> snapshot;
        try { snapshot = authorized(session.viewer, rows); }
        catch (RuntimeException | LinkageError invalid) {
            asyncFailed(session, invalid);
            return;
        }
        try {
            session.variables = session.variables.set(DisplayMenuDefinition.ASYNC_STATE, AsyncState.READY.name());
            replaceSnapshot(session, snapshot, Map.of());
        } catch (RuntimeException | LinkageError invalid) {
            owner.getLogger().log(Level.WARNING, "Failed to publish async Display data", invalid);
            sessions.close(ticket.viewer(), session);
        }
    }

    /**
     * Preserves the last authorized snapshot when a worker fails or returns invalid data.
     * @param session original still-current view
     * @param failure worker or snapshot-validation failure
     */
    private void asyncFailed(MenuSession session, Throwable failure) {
        owner.getLogger().log(Level.WARNING, "Failed to load async Display data", failure);
        try {
            updateVariables(session, session.variables.set(DisplayMenuDefinition.ASYNC_STATE, AsyncState.FAILED.name()));
            emit(session, Type.DATA_REFRESH_FAILED, "");
        } catch (RuntimeException | LinkageError renderFailure) {
            owner.getLogger().log(Level.WARNING, "Failed to render async Display failure state", renderFailure);
            sessions.close(session.viewer.getUniqueId(), session);
        }
    }

    /** Immutable worker request with no Bukkit object references. */
    public record AsyncDataContext(UUID viewer, Map<String, ?> arguments) {
        /**
         * Freezes trusted scalar arguments.
         * @param viewer viewer identifier
         * @param arguments server-owned arguments
         */
        public AsyncDataContext { Objects.requireNonNull(viewer); arguments = MenuData.snapshot(arguments); }
    }

    /**
     * Opens a worker-backed view immediately with an empty LOADING frame, then requests its initial snapshot.
     * The request belongs to that logical view; closing or replacing it invalidates publication. A worker
     * failure keeps the scene open in FAILED state so the viewer may retry. A renderer failure before
     * installation does not submit the provider, allowing the caller to use its existing fallback.
     * @param viewer viewer
     * @param definition compiled async-provider template
     * @param arguments trusted immutable scalar arguments
     * @param access live business authorization
     * @return server-side opening result, not a confirmation of worker or client success
     */
    public DisplayOpenResult openAsyncProvided(Player viewer, DisplayMenuDefinition definition, Map<String, ?> arguments,
                                               Predicate<Player> access) {
        requireMainThread();
        if (definition.asyncProvider().isEmpty()) return DisplayOpenResult.INVALID_DEFINITION;
        // Repeated identical commands must not start another query while the first is in flight.
        MenuSession current = sessions.get(viewer.getUniqueId());
        Map<String, ?> trusted = MenuData.snapshot(arguments);
        DisplayMenuDefinition loadingDefinition = definition.withAsyncState(AsyncState.LOADING);
        if (current != null && current.asyncRefreshPending && current.dataContext != null
                && current.definition.equals(loadingDefinition)
                && current.dataContext.arguments().equals(trusted) && definition.enabled()
                && DisplayFrame.allowed(viewer, definition.permission()) && access.test(viewer) && valid(current)) {
            current.access = access;
            return DisplayOpenResult.SUCCESS;
        }
        DisplayOpenResult result = openSnapshot(viewer, loadingDefinition, List.of(), trusted, access);
        if (!result.opened()) return result;
        MenuSession session = sessions.get(viewer.getUniqueId());
        if (session == null) return DisplayOpenResult.RENDER_FAILED;
        refreshAsync(session);
        if (sessions.get(viewer.getUniqueId()) != session) return session.sceneSession.lease.failed()
                ? DisplayOpenResult.CLEANUP_FAILED : DisplayOpenResult.RENDER_FAILED;
        return DisplayOpenResult.SUCCESS;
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
            if (!DisplayFrame.allowedAll(viewer, area.permissions())) continue;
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
        return session != null && (session.definition.asyncProvider().isEmpty() ? refreshScopes(session, true, session.definition.areas().keySet()) : refreshAsync(session));
    }

    /**
     * Refreshes only the requested independent data area.
     * @param viewer viewer
     * @param area configured area identifier
     * @return whether a snapshot was published
     */
    public boolean refreshArea(Player viewer, String area) {
        requireMainThread();
        MenuSession session = sessions.get(viewer.getUniqueId());
        return session != null && session.definition.areas().containsKey(area) && refreshScopes(session, false, Set.of(area));
    }

    /**
     * Initializes independent clocks for a newly opened logical view.
     * @param session new view
     */
    private void initializeAreaClocks(MenuSession session) {
        session.definition.areas().forEach((key, area) -> {
            if (area.refreshPolicy() != null) session.areaClocks.put(key, new MenuUpdateClock(tick, area.refreshPolicy()));
        });
    }

    /**
     * Resolves all requested scopes once and publishes a single coherent frame.
     * @param session original authorized view
     * @param primary whether the main provider should be resolved
     * @param scopes area identifiers to resolve
     * @return whether the view was refreshed
     */
    private boolean refreshScopes(MenuSession session, boolean primary, Set<String> scopes) {
        Player viewer = session.viewer;
        if (session.dataContext == null || session.definition.data().provider().isEmpty() || !valid(session)) return false;
        try {
            List<DisplayEntry> entries = primary ? authorized(viewer, providers.resolve(session.definition.data().provider(), session.dataContext)) : session.entries;
            if (sessions.get(viewer.getUniqueId()) != session || !valid(session)) return false;
            Map<String, DisplayAreaState> areas = new LinkedHashMap<>(session.areas);
            Map<String, AreaPosition> previous = positions(session);
            for (String id : scopes) {
                Area area = session.definition.areas().get(id);
                if (!DisplayFrame.allowedAll(viewer, area.permissions())) areas.remove(id);
                else {
                    var rows = authorized(viewer, providers.resolve(area.data().provider(), session.dataContext));
                    if (sessions.get(viewer.getUniqueId()) != session || !valid(session)) return false;
                    AreaPosition position = previous.get(id);
                    areas.put(id, new DisplayAreaState(rows, position == null ? area.data().defaultView() : position.view(), position == null ? 0 : position.page()));
                }
            }
            if (primary) {
                session.nextRefresh = tick + session.definition.refreshPolicy().intervalTicks();
                session.dirty = false;
            }
            for (String id : scopes) {
                MenuUpdateClock clock = session.areaClocks.get(id);
                if (clock != null) clock.refreshed(tick, session.definition.areas().get(id).refreshPolicy());
            }
            return replaceSnapshot(session, entries, areas);
        } catch (RuntimeException | LinkageError failure) {
            owner.getLogger().log(Level.WARNING, "Failed to refresh Display data", failure);
            sessions.close(viewer.getUniqueId(), session);
            return false;
        }
    }

    /**
     * Combines due refresh scopes into one snapshot publication per tick.
     * @param session active view
     */
    private void refreshDue(MenuSession session) {
        boolean primary = session.definition.refreshPolicy().due(tick, session.nextRefresh, session.dirty);
        if (session.areaClocks.isEmpty()) {
            if (primary) refreshScopes(session, true, session.definition.areas().keySet());
            return;
        }
        if (!primary && session.areaClocks.entrySet().stream().noneMatch(entry -> entry.getValue().due(tick, session.definition.areas().get(entry.getKey()).refreshPolicy()))) return;
        Set<String> scopes = new java.util.LinkedHashSet<>();
        session.definition.areas().forEach((key, area) -> {
            MenuUpdateClock clock = session.areaClocks.get(key);
            if (clock == null ? primary : clock.due(tick, area.refreshPolicy())) scopes.add(key);
        });
        if (primary || !scopes.isEmpty()) refreshScopes(session, primary, scopes);
    }

    /**
     * Publishes a new snapshot without recreating the scene; preserves view-local state.
     * @param session expected current view
     * @param entries authorized immutable primary rows
     * @param areas authorized independent rows
     * @return whether the snapshot was published
     */
    private boolean replaceSnapshot(MenuSession session, List<DisplayEntry> entries, Map<String, DisplayAreaState> areas) {
        Player viewer = session.viewer;
        if (sessions.get(viewer.getUniqueId()) != session || !valid(session)) return false;
        DisplayFrame frame = compileFrame(viewer, session.definition, session.definition.data().apply(entries, session.view),
                session.frame.page().page(), session.view, areas, session.variables, session.dataContext);
        if (sessions.get(viewer.getUniqueId()) != session || !valid(session)) return false;
        MenuSession replacement = new MenuSession(session, session.definition, entries, frame, session.access);
        replacement.view = session.view;
        replacement.variables = session.variables;
        replacement.nextRefresh = session.nextRefresh;
        replacement.dirty = session.dirty;
        replacement.areaClocks.putAll(session.areaClocks);
        replacement.nextSnapshotRequest = session.nextSnapshotRequest;
        replacement.interactionBlockedUntil = session.interactionBlockedUntil;
        replacement.viewId = session.viewId;
        replacement.published = session.published;
        replacement.dataContext = session.dataContext;
        replacement.areas.putAll(areas);
        boolean changed = !frame.equals(session.frame);
        try {
            if (changed) {
                session.sceneSession.backend.resetGestures();
                session.sceneSession.backend.hover(null);
                session.sceneSession.backend.render(frame);
            } else {
                replacement.hovered = session.hovered;
                replacement.lastEye = session.lastEye;
            }
            if (!sessions.transfer(viewer.getUniqueId(), session, replacement)) throw new IllegalStateException("View changed during refresh");
            session.published = false;
            if (changed) {
                updateHover(replacement, replacement.sceneSession.cursor == null ? viewer.getEyeLocation() : null, false);
                if (!Objects.equals(session.hovered, replacement.hovered)) emit(replacement, Type.FOCUS_CHANGED, Objects.toString(replacement.hovered, ""));
            }
            emit(replacement, Type.DATA_REFRESHED, "");
            return true;
        } catch (RuntimeException | LinkageError failure) {
            // Either identity may own the scene if a transport callback fails mid-transfer.
            sessions.close(viewer.getUniqueId(), replacement);
            sessions.close(viewer.getUniqueId(), session);
            throw failure;
        }
    }

    /**
     * Starts a worker-backed refresh of an explicit-snapshot view. Only the latest result may publish.
     * The owner performs I/O independently and returns to the primary thread before completing it.
     * @param viewer viewer
     * @return opaque request token, or empty when no suitable authorized view is active
     */
    public Optional<SnapshotTicket> beginSnapshotRefresh(Player viewer) {
        requireMainThread();
        MenuSession session = sessions.get(viewer.getUniqueId());
        if (session == null || session.asyncRefreshPending || !session.definition.data().provider().isEmpty() || !valid(session)
                || tick < session.nextSnapshotRequest) return Optional.empty();
        session.nextSnapshotRequest = tick + session.definition.refreshPolicy().intervalTicks();
        return Optional.of(new SnapshotTicket(viewer.getUniqueId(), session.snapshotGate.begin()));
    }

    /**
     * Applies a worker result to the original still-authorized view. Does not reopen closed menus.
     * @param ticket original opaque request token
     * @param rows immutable or defensively copyable result rows; lazy item suppliers run on the primary thread
     * @return whether the latest valid result was published
     */
    public boolean completeSnapshotRefresh(SnapshotTicket ticket, List<DisplayEntry> rows) {
        requireMainThread();
        MenuSession session = sessions.get(ticket.viewer());
        if (session == null || !session.snapshotGate.consume(ticket.request()) || !valid(session)) return false;
        try { return replaceSnapshot(session, authorized(session.viewer, rows), Map.of()); }
        catch (RuntimeException | LinkageError failure) {
            owner.getLogger().log(Level.WARNING, "Failed to publish Display snapshot", failure);
            sessions.close(ticket.viewer(), session);
            return false;
        }
    }

    /**
     * Discards a failed or cancelled worker request without touching a newer request.
     * @param ticket original opaque request token
     * @return whether the pending request was discarded
     */
    public boolean cancelSnapshotRefresh(SnapshotTicket ticket) {
        requireMainThread();
        MenuSession session = sessions.get(ticket.viewer());
        return session != null && session.snapshotGate.consume(ticket.request());
    }

    /** Opaque worker result identity, without Player or scene references. */
    public record SnapshotTicket(UUID viewer, UUID request) { }

    /**
     * Marks the current provider view dirty for its ON_CHANGE policy.
     * @param viewer viewer
     * @return whether an active provider view was invalidated
     */
    public boolean invalidate(Player viewer) {
        requireMainThread();
        MenuSession session = sessions.get(viewer.getUniqueId());
        if (session == null || session.dataContext == null || session.definition.data().provider().isEmpty() || !valid(session)) return false;
        if (session.definition.refreshPolicy().mode() == MenuRefreshPolicy.Mode.ON_CHANGE) session.dirty = true;
        session.areaClocks.forEach((key, clock) -> {
            if (session.definition.areas().get(key).refreshPolicy().mode() == MenuRefreshPolicy.Mode.ON_CHANGE) clock.invalidate();
        });
        return true;
    }

    /**
     * Invalidates only an independent ON_CHANGE data area.
     * @param viewer viewer
     * @param area data area ID
     * @return whether the area has a matching change-driven policy
     */
    public boolean invalidateArea(Player viewer, String area) {
        requireMainThread();
        MenuSession session = sessions.get(viewer.getUniqueId());
        if (session == null || !valid(session)) return false;
        MenuUpdateClock clock = session.areaClocks.get(area);
        if (clock == null || session.definition.areas().get(area).refreshPolicy().mode() != MenuRefreshPolicy.Mode.ON_CHANGE) return false;
        clock.invalidate();
        return true;
    }

    /**
     * Marks a configured user-driven refresh policy without executing providers inside input handling.
     * @param session current view
     * @param trigger hover or click policy
     * @param target component that received the user gesture
     */
    private void signalRefresh(MenuSession session, MenuRefreshPolicy.Mode trigger, DisplayFrame.Target target) {
        if (session.definition.refreshPolicy().mode() == trigger) session.dirty = true;
        for (var entry : session.areaClocks.entrySet()) {
            if (session.definition.areas().get(entry.getKey()).refreshPolicy().mode() == trigger
                    && target.key().startsWith("entry/" + entry.getKey() + "/")) entry.getValue().invalidate();
        }
    }

    /**
     * Reads a snapshot of the active view-local variables.
     * @param viewer viewer
     * @return immutable variables, or empty when no authorized view is active
     */
    public MenuVariables variables(Player viewer) {
        requireMainThread();
        MenuSession session = sessions.get(viewer.getUniqueId());
        return session != null && valid(session) ? session.variables : MenuVariables.empty();
    }

    /**
     * Updates one declared variable in the current authorized view.
     * @param viewer viewer
     * @param key declared variable name
     * @param value new typed scalar
     * @return whether the variable was changed
     */
    public boolean setVariable(Player viewer, String key, Object value) {
        requireMainThread();
        MenuSession session = sessions.get(viewer.getUniqueId());
        if (DisplayMenuDefinition.ASYNC_STATE.equals(key)) throw new IllegalArgumentException("Async state is runtime-owned");
        return session != null && valid(session) && updateVariables(session, session.variables.set(key, value));
    }

    /**
     * Rebuilds the frame only when view-local variables actually change.
     * @param session current view
     * @param variables new immutable variables
     * @return whether the view changed
     */
    private boolean updateVariables(MenuSession session, MenuVariables variables) {
        if (variables.equals(session.variables)) return false;
        session.variables = variables;
        try { rebuild(session, session.frame.page().page()); }
        catch (RuntimeException | LinkageError failure) {
            sessions.close(session.viewer.getUniqueId(), session);
            throw failure;
        }
        emit(session, Type.VARIABLES_CHANGED, "");
        return true;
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
        return openSnapshot(viewer, definition, data, Map.of(), access);
    }

    /**
     * Opens an explicit snapshot with trusted arguments available to registered actions.
     * @param viewer viewer
     * @param definition compiled explicit-snapshot template
     * @param data explicit data rows
     * @param arguments server-owned scalar action arguments
     * @param access live view access guard
     * @return server-side outcome
     */
    public DisplayOpenResult openSnapshot(Player viewer, DisplayMenuDefinition definition, List<DisplayEntry> data,
                                          Map<String, ?> arguments, Predicate<Player> access) {
        requireMainThread();
        if (!definition.areas().isEmpty() || !definition.data().provider().isEmpty()) return DisplayOpenResult.INVALID_DEFINITION;
        return openResolved(viewer, definition, data, access, new DataContext(viewer, arguments), Map.of());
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
            frame = compileFrame(viewer, definition, definition.data().apply(entries, definition.data().defaultView()), 0, definition.data().defaultView(), areas, definition.variables(), context);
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
            replacement.nextRefresh = tick + definition.refreshPolicy().intervalTicks();
                initializeAreaClocks(replacement);
            replacement.areas.putAll(areas);
            try {
                previous.sceneSession.backend.resetGestures();
                previous.sceneSession.backend.hover(null);
                previous.sceneSession.backend.render(frame);
                if (!sessions.transfer(viewer.getUniqueId(), previous, replacement)) throw new IllegalStateException("Display scene changed during transfer");
                publishClose(previous, "REPLACED");
                // Provider-backed history retains only trusted arguments, not potentially large row snapshots.
                if (!previous.definition.id().equals(definition.id()) && previous.dataContext != null && !previous.definition.data().provider().isEmpty())
                    previous.sceneSession.history.push(new HistoryView(previous.definition, previous.access, previous.dataContext,
                            previous.view, previous.frame.page().page(), positions(previous), previous.variables));
                updateHover(replacement, null);
                publishOpen(replacement);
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
            session.nextRefresh = tick + definition.refreshPolicy().intervalTicks();
                initializeAreaClocks(session);
            session.areas.putAll(areas);
            sessions.replace(viewer.getUniqueId(), session);
            scene.render(frame);
            updateHover(session, eye);
            scene.activate();
            ensureTickTask();
            lease.activate();
            publishOpen(session);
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
                if (sessions.get(player.getUniqueId()) != session) continue;
                if (!valid(session)) { close(player); continue; }
                if (session.asyncTicket != null && tick >= session.asyncDeadline)
                    finishAsync(session.asyncTicket, null, new java.util.concurrent.TimeoutException("Display data refresh timed out"));
                if (sessions.get(player.getUniqueId()) != session) continue;
                if (session.interactionBlockedUntil != 0 && tick >= session.interactionBlockedUntil) {
                    session.interactionBlockedUntil = 0;
                    updateHover(session, session.sceneSession.cursor == null ? player.getEyeLocation() : null);
                }
                if (session.sceneSession.cursor != null) {
                    var input = session.sceneSession.backend.pollInput();
                    if (input.close()) { close(player); continue; }
                    if (input.back() && !input.select() && tick >= session.interactionBlockedUntil) {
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
                    else if (input.pageDelta() != 0 && tick >= session.nextClick && tick >= session.interactionBlockedUntil) {
                        session.nextClick = tick + session.definition.input().clickCooldown();
                        if (session.definition.input().scrollMode() == ScrollMode.FOCUS) focusNext(player, input.pageDelta() < 0);
                        else {
                            String area = scrollArea(session);
                            page(session, area, currentPage(session, area) + input.pageDelta());
                        }
                    }
                } else {
                    Location eye = player.getEyeLocation();
                    if (!eye.equals(session.lastEye)) updateHover(session, eye);
                }
                if (sessions.get(player.getUniqueId()) == session) session.sceneSession.backend.tickVisuals();
                if (sessions.get(player.getUniqueId()) == session && !session.pending && session.dataContext != null
                        && !session.definition.data().provider().isEmpty() && tick >= session.interactionBlockedUntil) refreshDue(session);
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
        for (String id : session.areas.keySet()) if (!DisplayFrame.allowedAll(viewer, session.definition.areas().get(id).permissions())) return false;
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
        DisplayFrame.Target hit = rawTarget(session, eye);
        return hit != null && hit.allowed(session.viewer) ? hit : null;
    }

    /**
     * Resolves the foremost visible rectangle, including disabled buttons which block click-through.
     * @param session current view
     * @param eye attached eye pose or null for a detached cursor
     * @return visible target or null
     */
    private DisplayFrame.Target rawTarget(MenuSession session, Location eye) {
        if (tick < session.interactionBlockedUntil) return null;
        if (session.sceneSession.cursor != null) {
            DisplayFrame.Target target = session.frame.target(session.sceneSession.cursor.x(), session.sceneSession.cursor.y());
            return target != null && target.visible(session.viewer) ? target : null;
        }
        double reach = session.definition.canvas().distance() + session.definition.input().maxMovement() + 2;
        var hit = session.sceneSession.geometry.intersect(vec(eye), direction(eye), reach);
        if (hit == null) return null;
        DisplayFrame.Target target = session.frame.target(hit.x(), hit.y());
        if (target == null || !target.visible(session.viewer)) return null;
        if (eye.getWorld().rayTraceBlocks(eye, eye.getDirection(), hit.distance(), FluidCollisionMode.NEVER, true) != null) return null;
        return target;
    }

    /**
     * Applies hover only when the target changes.
     * @param session current session
     * @param eye current eye pose, or null for a detached cursor
     */
    private void updateHover(MenuSession session, Location eye) {
        updateHover(session, eye, true);
    }

    /**
     * Resolves hover and optionally publishes a focus transition.
     * @param session current view
     * @param eye attached eye pose, or null for a detached cursor
     * @param notify whether a focus event should be queued
     */
    private void updateHover(MenuSession session, Location eye, boolean notify) {
        session.lastEye = eye;
        DisplayFrame.Target target = target(session, eye);
        String key = target == null ? null : target.key();
        if (!Objects.equals(key, session.hovered)) {
            String previous = session.hovered;
            session.sceneSession.backend.hover(key);
            session.hovered = key;
            if (notify && session.published) {
                if (previous != null) emit(session, Type.HOVER_EXIT, previous);
                if (key != null) {
                    emit(session, Type.HOVER_ENTER, key);
                    signalRefresh(session, MenuRefreshPolicy.Mode.ON_HOVER, target);
                }
                emit(session, Type.FOCUS_CHANGED, Objects.toString(key, ""));
            }
        }
    }

    /**
     * Accepts at most one scheduled click per session and revalidates it before execution.
     * @param session current session
     */
    private void click(MenuSession session) {
        if (session.pending || tick < session.nextClick || tick < session.interactionBlockedUntil || !valid(session)) return;
        DisplayFrame.Target target = rawTarget(session, session.sceneSession.cursor == null ? session.viewer.getEyeLocation() : null);
        if (target == null) return;
        session.pending = true;
        session.nextClick = tick + session.definition.input().clickCooldown();
        Runnable execute = () -> {
            session.pending = false;
            if (sessions.get(session.viewer.getUniqueId()) != session || !valid(session)) return;
            try {
                // Recheck target identity and permissions after the input event finishes.
                DisplayFrame.Target fresh = rawTarget(session, session.sceneSession.cursor == null ? session.viewer.getEyeLocation() : null);
                if (fresh == null || !fresh.equals(target)) return;
                if (!fresh.allowed(session.viewer)) { emit(session, Type.DENIED, fresh.key()); return; }
                session.sceneSession.backend.press(fresh.key());
                emit(session, Type.CLICK, fresh.key());
                signalRefresh(session, MenuRefreshPolicy.Mode.ON_CLICK, fresh);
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
            case SET_VARIABLE -> updateVariables(session, session.variables.setLiteral(action.key(), action.value()));
            case TOGGLE_VARIABLE -> updateVariables(session, session.variables.toggle(action.key()));
            case BACK -> goBack(session.viewer);
            case CUSTOM -> actions.execute(action.key(), new ActionContext(session.viewer, action.value(),
                    () -> sessions.close(session.viewer.getUniqueId(), session), session.dataContext == null ? Map.of() : session.dataContext.arguments()));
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
            emit(session, Type.DATA_VIEW_CHANGED, area + ":" + view);
            return;
        }
        if (session.view.equals(view)) return;
        List<DisplayEntry> visible = session.definition.data().apply(authorized(session.viewer, session.entries), view);
        DisplayFrame frame = compileFrame(session.viewer, session.definition, visible, 0, view, session.areas, session.variables, session.dataContext);
        session.view = view;
        render(session, frame);
        emit(session, Type.DATA_VIEW_CHANGED, "main:" + view);
    }

    /**
     * Schedules a view-specific navigation action using the same cooldown and stale-view guard as selection.
     * @param session current view
     */
    private void back(MenuSession session) {
        String key = session.definition.backActionKey();
        if (session.pending || tick < session.nextClick || tick < session.interactionBlockedUntil || !valid(session)) return;
        session.pending = true;
        session.nextClick = tick + session.definition.input().clickCooldown();
        Runnable execute = () -> {
            session.pending = false;
            if (sessions.get(session.viewer.getUniqueId()) != session || !valid(session)) return;
            try {
                if (!goBack(session.viewer) && !key.isEmpty() && sessions.get(session.viewer.getUniqueId()) == session)
                    actions.execute(key, new ActionContext(session.viewer, "", () -> sessions.close(session.viewer.getUniqueId(), session),
                            session.dataContext == null ? Map.of() : session.dataContext.arguments()));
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
                DisplayFrame frame = compileFrame(viewer, prior.definition(), prior.definition().data().apply(entries, prior.view()), prior.page(), prior.view(), areas, prior.variables(), prior.context());
                MenuSession replacement = new MenuSession(current, prior.definition(), entries, frame, prior.access());
                replacement.view = prior.view();
                replacement.variables = prior.variables();
                replacement.nextRefresh = tick + prior.definition().refreshPolicy().intervalTicks();
                initializeAreaClocks(replacement);
                replacement.dataContext = prior.context();
                replacement.areas.putAll(areas);
                current.sceneSession.backend.resetGestures();
                current.sceneSession.backend.hover(null);
                current.sceneSession.backend.render(frame);
                if (!sessions.transfer(viewer.getUniqueId(), current, replacement)) throw new IllegalStateException("View changed during back navigation");
                publishClose(current, "BACK");
                updateHover(replacement, replacement.sceneSession.cursor == null ? viewer.getEyeLocation() : null);
                publishOpen(replacement);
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
            List<DisplayEntry> visible = session.definition.data().apply(authorized(session.viewer, session.entries), session.view);
            DisplayFrame frame = compileFrame(session.viewer, session.definition, visible, session.frame.page().page(), session.view, session.areas, session.variables, session.dataContext);
            renderScroll(session, frame, area, configured.grid().scrollInterpolationTicks());
            emit(session, Type.PAGE_CHANGED, area + ":" + currentPage(session, area));
            return;
        }
        Grid grid = session.definition.grid();
        if (grid == null) return;
        List<DisplayEntry> visible = session.definition.data().apply(authorized(session.viewer, session.entries), session.view);
        if (grid.window(visible.size(), requested).page() == session.frame.page().page()) return;
        DisplayFrame frame = compileFrame(session.viewer, session.definition, visible, requested, session.view, session.areas, session.variables, session.dataContext);
        renderScroll(session, frame, "main", grid.scrollInterpolationTicks());
        emit(session, Type.PAGE_CHANGED, "main:" + frame.page().page());
    }

    /**
     * Applies a discrete whole-cell scroll with optional native animation for retained cells.
     * Selection is suspended until the server-side animation window has elapsed.
     * @param session active view
     * @param frame next frame
     * @param area moved viewport
     * @param duration native interpolation ticks
     */
    private void renderScroll(MenuSession session, DisplayFrame frame, String area, int duration) {
        if (duration == 0) { render(session, frame); return; }
        if (frame.equals(session.frame)) return;
        if (session.hovered != null && session.published) {
            emit(session, Type.HOVER_EXIT, session.hovered);
            emit(session, Type.FOCUS_CHANGED, "");
        }
        session.sceneSession.backend.hover(null);
        session.hovered = null;
        session.sceneSession.backend.resetGestures();
        session.interactionBlockedUntil = tick + duration + 2L;
        session.sceneSession.backend.renderScroll(frame, area, duration);
        session.frame = frame;
    }

    /**
     * Rebuilds the visible frame after an independent area changes.
     * @param session current session
     * @param page primary page to retain
     */
    private void rebuild(MenuSession session, int page) {
        var visible = session.definition.data().apply(authorized(session.viewer, session.entries), session.view);
        render(session, compileFrame(session.viewer, session.definition, visible, page, session.view, session.areas, session.variables, session.dataContext));
    }

    /**
     * Applies a newly compiled frame to the existing scene.
     * @param session current view
     * @param frame next frame
     */
    private void render(MenuSession session, DisplayFrame frame) {
        if (frame.equals(session.frame)) return;
        String previousFocus = session.hovered;
        session.sceneSession.backend.hover(null);
        session.hovered = null;
        session.sceneSession.backend.render(frame);
        session.frame = frame;
        updateHover(session, session.sceneSession.cursor == null ? session.viewer.getEyeLocation() : null, false);
        if (session.published && !Objects.equals(previousFocus, session.hovered))
            emit(session, Type.FOCUS_CHANGED, Objects.toString(session.hovered, ""));
    }

    /** @param session removed session; cleanup must not reinsert it */
    private void dispose(MenuSession session) {
        try { session.sceneSession.backend.close(); }
        catch (RuntimeException | LinkageError failure) {
            session.sceneSession.lease.fail(failure);
            owner.getLogger().log(Level.WARNING, "Display Menu cleanup failed", failure);
        }
        finally {
            try { coordinator.release(session.sceneSession.lease); }
            finally { publishClose(session, "CLOSED"); }
        }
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
        if (eventTask != null) { eventTask.cancel(); eventTask = null; }
        events.drain();
        observers.clear();
        hooks.clear();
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
    public record ActionContext(Player player, String value, Runnable closeSession, Map<String, ?> arguments) {
        /**
         * Freezes trusted action context arguments.
         * @param player authorized viewer
         * @param value bound action value
         * @param closeSession session-specific close callback
         * @param arguments trusted opening arguments
         */
        public ActionContext { arguments = MenuData.snapshot(arguments); }
    }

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
                               Map<String, AreaPosition> areas, MenuVariables variables) { }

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
        private Predicate<Player> access;
        private final List<DisplayEntry> entries;
        private final SceneSession sceneSession;
        private DisplayFrame frame;
        private String view;
        private DataContext dataContext;
        private final Map<String, DisplayAreaState> areas = new LinkedHashMap<>();
        private final Map<String, MenuUpdateClock> areaClocks = new LinkedHashMap<>();
        private Location lastEye;
        private String hovered;
        private long nextClick;
        private boolean pending;
        private MenuVariables variables;
        private long nextRefresh;
        private boolean dirty;
        private final SnapshotGate snapshotGate = new SnapshotGate();
        private UUID viewId = UUID.randomUUID();
        private boolean published;
        private long nextSnapshotRequest;
        private long interactionBlockedUntil;
        private boolean asyncRefreshPending;
        private SnapshotTicket asyncTicket;
        private long asyncDeadline;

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
            this.variables = definition.variables();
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
