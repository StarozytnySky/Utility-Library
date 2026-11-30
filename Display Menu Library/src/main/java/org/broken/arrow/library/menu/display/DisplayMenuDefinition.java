package org.broken.arrow.library.menu.display;

import org.broken.arrow.library.menu.core.CanvasGeometry.Rect;
import org.broken.arrow.library.menu.core.PageWindow;
import org.broken.arrow.library.menu.core.PlaneTransform;
import org.bukkit.Material;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.TextDisplay;

import org.broken.arrow.library.menu.core.MenuData;
import org.broken.arrow.library.menu.core.MenuEventBindings;
import org.broken.arrow.library.menu.core.MenuVariables;
import org.broken.arrow.library.menu.core.MenuRefreshPolicy;

import java.util.HashSet;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Immutable compiled display menu; coordinates are logical pixels, not inventory slots. */
public record DisplayMenuDefinition(String id, boolean enabled, String permission, Canvas canvas,
                                    Input input, List<Node> components, Grid grid, int maxEntities, int maxAnimatedEntities,
                                    DisplayCameraDefinition camera, boolean logOpenResult, boolean requireClientDetector,
                                    List<DisplayFallback> fallback, DisplayHudDefinition hud, String backActionKey, Data data, Map<String, Area> areas, MenuVariables variables, MenuRefreshPolicy refreshPolicy, String asyncProvider, MenuEventBindings events, Map<String, DisplayTextBinding> bindings) {
    /** Runtime-owned asynchronous snapshot state, exposed to bindings as var_async_state. */
    public static final String ASYNC_STATE = "async_state";

    /** State of a worker-backed view; failed refreshes retain the last successful snapshot. */
    public enum AsyncState { READY, LOADING, FAILED }

    /**
     * Validates the definition and its worst-case visible entity budget.
     * @param id menu identifier
     * @param enabled whether this renderer is enabled
     * @param permission required viewer permission, or empty
     * @param canvas physical and logical canvas
     * @param input input policy
     * @param components static components
     * @param grid optional repeating page
     * @param maxEntities maximum visible render primitives including scene infrastructure
     * @param maxAnimatedEntities maximum concurrently animated visible item models
     * @param camera optional detached camera settings
     * @param logOpenResult whether to log open outcomes
     * @param requireClientDetector fail closed if a Bedrock-capable bridge cannot classify the viewer
     * @param fallback ordered alternate display strategies
     * @param hud optional client-only overlay policy
     * @param backActionKey optional trusted back action invoked by the swap-hand gesture
     * @param data configured source and named views
     * @param areas optional independently virtualized provider-backed grids
     * @param variables initial view-local scalar declarations
     * @param refreshPolicy automatic provider refresh policy
     * @param asyncProvider optional worker-backed initial-load and refresh provider for explicit snapshot views
     * @param events trusted view event bindings
     * @param bindings registered plain-text providers
     */
    public DisplayMenuDefinition {
        if (id == null || id.isBlank() || maxEntities < 1 || maxEntities > 512 || maxAnimatedEntities < 0 || maxAnimatedEntities > 128)
            throw new IllegalArgumentException("Invalid menu ID or entity budget");
        Objects.requireNonNull(permission);
        Objects.requireNonNull(canvas);
        Objects.requireNonNull(input);
        Objects.requireNonNull(camera);
        Objects.requireNonNull(hud);
        Objects.requireNonNull(backActionKey);
        Objects.requireNonNull(data);
        Objects.requireNonNull(variables);
        Objects.requireNonNull(refreshPolicy);
        Objects.requireNonNull(asyncProvider);
        if (!asyncProvider.isEmpty()) {
            Map<String, Object> initial = new LinkedHashMap<>(variables.values());
            Object state = initial.putIfAbsent(ASYNC_STATE, AsyncState.READY.name());
            if (state != null && (!(state instanceof String name) || !List.of("READY", "LOADING", "FAILED").contains(name)))
                throw new IllegalArgumentException("Invalid runtime-owned async state");
            variables = new MenuVariables(initial);
        } else if (variables.values().containsKey(ASYNC_STATE)) {
            throw new IllegalArgumentException("Async state requires an async provider");
        }
        Objects.requireNonNull(events);
        bindings = Map.copyOf(bindings);
        if (bindings.size() > 32 || bindings.keySet().stream().anyMatch(key -> !key.matches("[a-z0-9_]{1,48}")))
            throw new IllegalArgumentException("Invalid text bindings");
        if (!asyncProvider.isEmpty() && (!asyncProvider.matches("[a-z0-9_.-]+:[a-z0-9_./-]+") || !data.provider().isEmpty() || !areas.isEmpty()))
            throw new IllegalArgumentException("Async refresh requires an explicit snapshot view without data areas");
        if (refreshPolicy.mode() != MenuRefreshPolicy.Mode.MANUAL && refreshPolicy.mode() != MenuRefreshPolicy.Mode.STATIC && data.provider().isEmpty())
            throw new IllegalArgumentException("Automatic refresh requires a synchronous provider");
        areas = Collections.unmodifiableMap(new LinkedHashMap<>(areas));
        if (areas.size() > 8) throw new IllegalArgumentException("Too many data areas");
        if (!backActionKey.isEmpty() && input.close() == Close.SWAP_HAND)
            throw new IllegalArgumentException("Back action conflicts with the swap-hand close gesture");
        fallback = List.copyOf(fallback);
        if (new HashSet<>(fallback).size() != fallback.size()) throw new IllegalArgumentException("Duplicate fallback strategy");
        if (camera.detached() && (camera.distance() <= canvas.layerStep() * 130
                || Math.max(canvas.width(), canvas.height()) * .5 + 2 >= camera.enclosureRadius()))
            throw new IllegalArgumentException("Canvas does not fit the detached scene");
        components = List.copyOf(components);
        validateNodes(components, canvas.logicalWidth(), canvas.logicalHeight());
        validateVariables(components, variables);
        long count = camera.entityCount() + components.stream().mapToLong(Node::primitiveCount).sum();
        long animated = animationCount(components);
        if (grid != null) {
            validateRect(grid.bounds(), canvas.logicalWidth(), canvas.logicalHeight());
            validateVariables(grid.template(), variables);
            count += grid.entityBudget();
            animated += (long) grid.pageSize() * animationCount(grid.template());
        }
        for (var entry : areas.entrySet()) {
            String key = entry.getKey();
            Area area = entry.getValue();
            if (!key.matches("[a-z0-9_]{1,32}") || key.equals("main")) throw new IllegalArgumentException("Invalid data area: " + key);
            validateRect(area.grid().bounds(), canvas.logicalWidth(), canvas.logicalHeight());
            validateVariables(area.grid().template(), variables);
            if (grid != null && overlaps(grid.bounds(), area.grid().bounds())) throw new IllegalArgumentException("Overlapping data grids: " + key);
            for (var other : areas.entrySet()) if (!key.equals(other.getKey()) && overlaps(area.grid().bounds(), other.getValue().grid().bounds()))
                throw new IllegalArgumentException("Overlapping data grids: " + key + "/" + other.getKey());
            count += area.grid().entityBudget();
            animated += (long) area.grid().pageSize() * animationCount(area.grid().template());
        }
        if (!areas.isEmpty() && data.provider().isEmpty()) throw new IllegalArgumentException("Data areas require a primary provider");
        double ratioX = canvas.width() / canvas.logicalWidth(), ratioY = canvas.height() / canvas.logicalHeight();
        if (Math.abs(ratioX - ratioY) > 1e-9 && (components.stream().anyMatch(node -> node.transform().rotated())
                || grid != null && grid.template().stream().anyMatch(node -> node.transform().rotated())
                || areas.values().stream().anyMatch(area -> area.grid().template().stream().anyMatch(node -> node.transform().rotated()))))
            throw new IllegalArgumentException("Rotated components require equal logical-to-world axis scales");
        if (animated > maxAnimatedEntities) throw new IllegalArgumentException("Menu " + id + " exceeds animation budget: " + animated + "/" + maxAnimatedEntities);
        if (count > maxEntities) throw new IllegalArgumentException("Menu " + id + " exceeds entity budget: " + count + "/" + maxEntities);
    }

    /**
     * Counts non-static animation declarations for the worst-case visible budget.
     * @param nodes compiled component nodes
     * @return maximum animated item count before viewport multiplication
     */
    private static long animationCount(List<Node> nodes) {
        return nodes.stream().filter(node -> node.appearance().motion() != null && node.appearance().motion().animated()).count();
    }

    /**
     * Creates an alternate immutable view definition without altering the registered YAML template.
     * @param replacement replacement camera configuration
     * @return definition for a single alternate attempt
     */
    public DisplayMenuDefinition withCamera(DisplayCameraDefinition replacement) {
        return new DisplayMenuDefinition(id, enabled, permission, canvas, input, components, grid, maxEntities, maxAnimatedEntities,
                replacement, logOpenResult, requireClientDetector, List.of(), hud, backActionKey, data, areas, variables, refreshPolicy, asyncProvider, events, bindings);
    }

    /**
     * Creates the same compiled template with the requested initial worker state.
     * @param state initial state of the async snapshot
     * @return definition for a single opening attempt
     */
    DisplayMenuDefinition withAsyncState(AsyncState state) {
        return new DisplayMenuDefinition(id, enabled, permission, canvas, input, components, grid, maxEntities, maxAnimatedEntities,
                camera, logOpenResult, requireClientDetector, fallback, hud, backActionKey, data, areas,
                variables.set(ASYNC_STATE, state.name()), refreshPolicy, asyncProvider, events, bindings);
    }

    /**
     * Validates every declared variable operation during definition compilation.
     * @param nodes compiled nodes
     * @param variables fixed variable schema
     */
    private static void validateVariables(List<Node> nodes, MenuVariables variables) {
        for (Node node : nodes) validateVariableAction(node.action(), variables);
    }

    /**
     * Checks one variable action and its bounded sequence children.
     * @param action compiled action
     * @param variables fixed variable schema
     */
    private static void validateVariableAction(Action action, MenuVariables variables) {
        if ((action.type() == ActionType.SET_VARIABLE || action.type() == ActionType.TOGGLE_VARIABLE) && ASYNC_STATE.equals(action.key()))
            throw new IllegalArgumentException("Async state is runtime-owned");
        if (action.type() == ActionType.SET_VARIABLE) variables.setLiteral(action.key(), action.value());
        if (action.type() == ActionType.TOGGLE_VARIABLE) {
            if (!action.value().isEmpty()) throw new IllegalArgumentException("TOGGLE_VARIABLE does not accept a value");
            variables.toggle(action.key());
        }
        for (Action step : action.steps()) validateVariableAction(step, variables);
    }

    /**
     * Checks IDs and bounds before publishing a template.
     * @param nodes compiled nodes
     * @param width available logical width
     * @param height available logical height
     */
    private static void validateNodes(List<Node> nodes, double width, double height) {
        Set<String> ids = new HashSet<>();
        for (Node node : nodes) {
            if (!ids.add(node.id())) throw new IllegalArgumentException("Duplicate node " + node.id());
            validateRect(node.bounds(), width, height);
            validateRect(node.transform().bounds(node.bounds()), width, height);
        }
    }

    /**
     * Checks containment in the parent canvas.
     * @param rect child bounds
     * @param width parent width
     * @param height parent height
     */
    private static void validateRect(Rect rect, double width, double height) {
        if (rect.x() < -1e-6 || rect.y() < -1e-6 || rect.x() + rect.width() > width + 1e-6 || rect.y() + rect.height() > height + 1e-6)
            throw new IllegalArgumentException("Component outside its parent canvas: " + rect);
    }

    /**
     * Tests positive-area overlap between two independent data viewports.
     * @param a first bounds
     * @param b second bounds
     * @return whether the viewports overlap
     */
    private static boolean overlaps(Rect a, Rect b) {
        return a.x() < b.x() + b.width() && b.x() < a.x() + a.width()
                && a.y() < b.y() + b.height() && b.y() < a.y() + a.height();
    }

    /** Independent provider-backed data viewport with its own filter and page state. */
    public record Area(Grid grid, Data data, List<String> permissions, MenuRefreshPolicy refreshPolicy) {
        /**
         * Requires an explicitly registered provider and valid viewport.
         * @param grid compiled grid
         * @param data independent provider and named views
         * @param permissions required explicit and ancestor area permissions
         * @param refreshPolicy independent update policy, or null to inherit the menu policy
         */
        public Area {
            Objects.requireNonNull(grid);
            Objects.requireNonNull(data);
            permissions = List.copyOf(permissions);
            if (permissions.size() > 18 || permissions.stream().anyMatch(String::isBlank)) throw new IllegalArgumentException("Invalid viewport permission chain");
            if (data.provider().isEmpty()) throw new IllegalArgumentException("Data area requires a provider");
        }
    }

    /** Declarative data source and immutable named views. */
    public record Data(String provider, String defaultView, Map<String, MenuData.View> views) {
        /**
         * Validates named views and an optional trusted provider reference.
         * @param provider namespaced data provider, or empty for explicit snapshots
         * @param defaultView initial named view, or empty for provider order
         * @param views named immutable view specifications
         */
        public Data {
            Objects.requireNonNull(provider);
            Objects.requireNonNull(defaultView);
            views = Map.copyOf(views);
            if (views.size() > 32 || !provider.isEmpty() && !provider.matches("[a-z0-9_.-]+:[a-z0-9_./-]+")
                    || !defaultView.isEmpty() && !views.containsKey(defaultView)) throw new IllegalArgumentException("Invalid data source or default view");
            for (String id : views.keySet()) if (!id.matches("[a-z0-9_-]{1,64}")) throw new IllegalArgumentException("Invalid data view: " + id);
        }

        /** @return an explicit snapshot without named views */
        public static Data empty() { return new Data("", "", Map.of()); }

        /**
         * Applies a named view to the authorized snapshot.
         * @param entries authorized entries
         * @param view selected name, or empty for provider order
         * @return filtered and sorted entries
         */
        public List<DisplayEntry> apply(List<DisplayEntry> entries, String view) {
            if (view.isEmpty()) return entries;
            MenuData.View selected = views.get(view);
            if (selected == null) throw new IllegalArgumentException("Unknown data view: " + view);
            return selected.apply(entries, DisplayEntry::values);
        }
    }

    /** Physical plane and logical layout settings. */
    public record Canvas(int logicalWidth, int logicalHeight, double width, double height, double distance,
                         double layerStep, float viewRange, int blockLight, int skyLight) {
        /**
         * Validates the physical canvas and bounded depth range.
         * @param logicalWidth logical horizontal size
         * @param logicalHeight logical vertical size
         * @param width world width
         * @param height world height
         * @param distance distance from viewer
         * @param layerStep world depth between consecutive layers
         * @param viewRange client display view range multiplier
         * @param blockLight block brightness (0-15)
         * @param skyLight sky brightness (0-15)
         */
        public Canvas {
            if (logicalWidth < 1 || logicalWidth > 10000 || logicalHeight < 1 || logicalHeight > 10000
                    || !Double.isFinite(width) || width < .1 || width > 16 || !Double.isFinite(height) || height < .1 || height > 16
                    || !Double.isFinite(distance) || distance < .5 || distance > 16
                    || !Double.isFinite(layerStep) || layerStep < .001 || layerStep * 65 >= distance * .5
                    || !Float.isFinite(viewRange) || viewRange <= 0 || viewRange > 16
                    || blockLight < 0 || blockLight > 15 || skyLight < 0 || skyLight > 15)
                throw new IllegalArgumentException("Invalid canvas settings");
        }
    }

    /** Supported primary button input. */
    public enum Select { LEFT_CLICK, RIGHT_CLICK }
    /** Supported close input. */
    public enum Close { SWAP_HAND, SNEAK }

    /** Modal interaction policy; essential world protection is not optional. */
    public record Input(Select select, Close close, int clickCooldown, double maxMovement, boolean closeOnDamage, ScrollMode scrollMode) {
        /**
         * Validates input settings.
         * @param select primary input
         * @param close close gesture
         * @param clickCooldown minimum ticks between accepted clicks
         * @param maxMovement maximum eye movement before closing
         * @param closeOnDamage whether damage closes the menu
         * @param scrollMode whether held-slot navigation changes the viewport or focus
         */
        public Input {
            Objects.requireNonNull(select);
            Objects.requireNonNull(close);
            Objects.requireNonNull(scrollMode);
            if (clickCooldown < 1 || clickCooldown > 100 || !Double.isFinite(maxMovement) || maxMovement < .05 || maxMovement > 4)
                throw new IllegalArgumentException("Invalid input settings");
        }
    }

    /** Optional detached scroll gesture behavior. */
    public enum ScrollMode { PAGE, FOCUS }

    /** Initial declarative component types. */
    public enum Kind { PANEL, LABEL, BUTTON, ITEM, BLOCK }
    /** Built-in action types; custom actions must be registered by the owner. */
    public enum ActionType { NONE, CLOSE, PREV_PAGE, NEXT_PAGE, CUSTOM, SET_VIEW, REFRESH, BACK, SET_VARIABLE, TOGGLE_VARIABLE, SEQUENCE }

    /** Action descriptor with a trusted registry key and one optional value. */
    public record Action(ActionType type, String key, String value, List<Action> steps, String area) {
        /**
         * Constructs a single action without child steps.
         * @param type action type
         * @param key registered action key
         * @param value literal or binding
         */
        public Action(ActionType type, String key, String value) { this(type, key, value, List.of(), ""); }

        /**
         * Creates an ordered or single action in the default viewport.
         * @param type action type
         * @param key registered action key
         * @param value literal or binding
         * @param steps ordered child actions
         */
        public Action(ActionType type, String key, String value, List<Action> steps) { this(type, key, value, steps, ""); }

        /**
         * Validates the action contract.
         * @param type action type
         * @param key registered custom action name
         * @param value literal or entry binding
         * @param steps bounded ordered child actions
         * @param area optional data viewport; empty inherits the component viewport
         */
        public Action {
            Objects.requireNonNull(type);
            Objects.requireNonNull(key);
            Objects.requireNonNull(value);
            steps = List.copyOf(steps);
            Objects.requireNonNull(area);
            if (!area.isEmpty() && (!area.matches("[a-z0-9_]{1,32}") || type != ActionType.PREV_PAGE && type != ActionType.NEXT_PAGE && type != ActionType.SET_VIEW))
                throw new IllegalArgumentException("Invalid action viewport");
            if (type == ActionType.SEQUENCE ? steps.isEmpty() || steps.size() > 16 || steps.stream().anyMatch(a -> a.type() == ActionType.SEQUENCE) : !steps.isEmpty())
                throw new IllegalArgumentException("Invalid action sequence");
            if (type == ActionType.SET_VIEW && value.isBlank()) throw new IllegalArgumentException("SET_VIEW requires Value");
            if (type == ActionType.CUSTOM && key.isBlank()) throw new IllegalArgumentException("Custom action requires Action_Key");
        }
    }

    /** Text rendering properties shared by labels and buttons. */
    public record TextStyle(String text, float scale, int lineWidth, int backgroundArgb, int opacity,
                            boolean shadow, boolean seeThrough, TextDisplay.TextAlignment alignment, double offsetY) {
        /**
         * Validates the text style.
         * @param text MiniMessage source
         * @param scale logical glyph scale
         * @param lineWidth vanilla font-pixel wrap width
         * @param backgroundArgb ARGB background color
         * @param opacity unsigned opacity (0-255)
         * @param shadow draw text shadow
         * @param seeThrough allow text through blocks
         * @param alignment text alignment
         * @param offsetY vertical logical offset
         */
        public TextStyle {
            Objects.requireNonNull(text);
            Objects.requireNonNull(alignment);
            if (text.length() > 8192 || !Float.isFinite(scale) || scale <= 0 || scale > 32
                    || lineWidth < 1 || lineWidth > 2048 || opacity < 0 || opacity > 255 || !Double.isFinite(offsetY)
                    || Math.abs(offsetY) > 10000) throw new IllegalArgumentException("Invalid text style");
        }
    }

    /** Item visual options, optionally supplied by the current entry instead of a static material. */
    public record ItemStyle(Material material, boolean fromEntry, ItemDisplay.ItemDisplayTransform transform,
                            double scale, double yaw, double pitch, double roll) {
        /**
         * Validates the model configuration.
         * @param material fallback item material
         * @param fromEntry whether to use the current entry's item
         * @param transform vanilla model transform
         * @param scale scale relative to the smaller component dimension
         * @param yaw local yaw
         * @param pitch local pitch
         * @param roll local roll
         */
        public ItemStyle {
            Objects.requireNonNull(transform);
            if (material == null || !material.isItem() || material.isAir() || !Double.isFinite(scale) || scale <= 0 || scale > 4
                    || !Double.isFinite(yaw) || !Double.isFinite(pitch) || !Double.isFinite(roll)
                    || Math.abs(yaw) > 3600 || Math.abs(pitch) > 3600 || Math.abs(roll) > 3600)
                throw new IllegalArgumentException("Invalid item style");
        }
    }

    /** An immutable component definition. Block data is retained as a canonical string. */
    public record Node(String id, Kind kind, Rect bounds, int layer, List<String> permissions, String interactionPermission, String blockData,
                       String hoverBlockData, String disabledBlockData, double thickness, TextStyle text,
                       ItemStyle item, Action action, List<MenuData.Condition> visibility, List<MenuData.Condition> requirements, MenuEventBindings events, PlaneTransform transform, DisplayAppearance appearance) {
        /**
         * Validates render properties and component/action compatibility.
         * @param id local component identifier
         * @param kind component type
         * @param bounds logical rectangle
         * @param layer depth order
         * @param permissions inherited and local visibility permissions, all required
         * @param interactionPermission additional permission needed to execute the action, or empty
         * @param blockData canonical block state, or empty
         * @param hoverBlockData hovered block state, or empty
         * @param disabledBlockData disabled block state, or empty
         * @param thickness block model thickness in world units
         * @param text optional text style
         * @param item optional item style
         * @param action action descriptor
         * @param visibility inherited and local entry visibility conditions
         * @param requirements entry interaction conditions
         * @param events trusted component event bindings
         * @param transform resolved logical plane transform
         * @param appearance immutable visual properties and states
         */
        public Node {
            if (id == null || !id.matches("[A-Za-z0-9_-]{1,64}(/[A-Za-z0-9_-]{1,64}){0,16}") || layer < 0 || layer > 63
                    || !Double.isFinite(thickness) || thickness <= 0 || thickness > .25)
                throw new IllegalArgumentException("Invalid component ID, layer or thickness: " + id);
            Objects.requireNonNull(kind);
            Objects.requireNonNull(bounds);
            permissions = List.copyOf(permissions);
            visibility = List.copyOf(visibility);
            requirements = List.copyOf(requirements);
            Objects.requireNonNull(interactionPermission);
            Objects.requireNonNull(blockData);
            Objects.requireNonNull(hoverBlockData);
            Objects.requireNonNull(disabledBlockData);
            Objects.requireNonNull(action);
            Objects.requireNonNull(events);
            Objects.requireNonNull(transform);
            Objects.requireNonNull(appearance);
            if (kind != Kind.ITEM && appearance.motion() != null) throw new IllegalArgumentException("Only passive item models may animate: " + id);
            if (kind != Kind.ITEM && kind != Kind.LABEL && appearance.nativeStyle().billboard() != DisplayAppearance.Billboard.FIXED)
                throw new IllegalArgumentException("Interactive and block geometry requires FIXED billboard: " + id);
            if (kind != Kind.BUTTON && (appearance.states().containsKey(DisplayAppearance.State.HOVER) || appearance.states().containsKey(DisplayAppearance.State.DISABLED) || appearance.states().containsKey(DisplayAppearance.State.PRESSED)))
                throw new IllegalArgumentException("Only buttons accept hover/pressed/disabled appearance: " + id);
            for (var variant : appearance.states().values()) {
                if (variant.text() != null && text == null || !variant.block().isEmpty() && blockData.isEmpty())
                    throw new IllegalArgumentException("State cannot change primitive kinds: " + id);
            }
            if ((kind == Kind.PANEL || kind == Kind.BLOCK || kind == Kind.BUTTON) && blockData.isBlank())
                throw new IllegalArgumentException("Missing block data: " + id);
            if ((kind == Kind.LABEL || kind == Kind.BUTTON) != (text != null)) throw new IllegalArgumentException("Invalid text component: " + id);
            if ((kind == Kind.ITEM) != (item != null)) throw new IllegalArgumentException("Invalid item component: " + id);
            if (kind != Kind.BUTTON && !events.handlers().isEmpty()) throw new IllegalArgumentException("Only buttons accept component events: " + id);
            if (kind != Kind.BUTTON && (action.type() != ActionType.NONE || !interactionPermission.isEmpty() || !requirements.isEmpty())) throw new IllegalArgumentException("Only buttons accept actions: " + id);
        }

        /** @return maximum number of primitives used by this node */
        public int primitiveCount() { return kind == Kind.BUTTON ? 2 : 1; }
    }

    /** Grid navigation mode, with row-major or column-major traversal for sliding windows. */
    public enum GridNavigation { PAGED, SCROLL_ROWS, SCROLL_COLUMNS }

    /** A single virtualized grid with a reusable cell template and bounded navigation. */
    public record Grid(Rect bounds, int columns, int rows, double gap, GridNavigation navigation, List<Node> template, Scrollbar scrollbar, int scrollInterpolationTicks) {
        /**
         * Validates the reusable cell template against actual cell dimensions.
         * @param bounds grid bounds
         * @param columns column count
         * @param rows row count
         * @param gap logical spacing
         * @param navigation paging or sliding viewport strategy
         * @param template cell-local component definitions
         * @param scrollbar optional passive viewport position indicator
         * @param scrollInterpolationTicks native retained-cell interpolation duration (0-5 ticks)
         */
        public Grid {
            Objects.requireNonNull(bounds);
            Objects.requireNonNull(navigation);
            template = List.copyOf(template);
            if (columns < 1 || rows < 1 || (long) columns * rows > 256 || !Double.isFinite(gap) || gap < 0 || template.isEmpty()
                    || scrollInterpolationTicks < 0 || scrollInterpolationTicks > 5)
                throw new IllegalArgumentException("Invalid grid settings");
            Rect content = contentBounds(bounds, navigation, scrollbar);
            double width = (content.width() - gap * (columns - 1)) / columns;
            double height = (content.height() - gap * (rows - 1)) / rows;
            if (width <= 0 || height <= 0) throw new IllegalArgumentException("Grid spacing exceeds its bounds");
            validateNodes(template, width, height);
        }

        /**
         * Resolves the visible window without instantiating offscreen components.
         * @param size total entries
         * @param requested requested zero-based navigation position
         * @return clamped page or scroll window
         */
        public PageWindow window(int size, int requested) {
            int stride = switch (navigation) {
                case PAGED -> pageSize();
                case SCROLL_ROWS -> columns;
                case SCROLL_COLUMNS -> rows;
            };
            return PageWindow.sliding(size, pageSize(), stride, requested);
        }

        /**
         * @param slot zero-based entry in the visible window
         * @return column within the grid
         */
        public int column(int slot) { return navigation == GridNavigation.SCROLL_COLUMNS ? slot / rows : slot % columns; }

        /**
         * @param slot zero-based entry in the visible window
         * @return row within the grid
         */
        public int row(int slot) { return navigation == GridNavigation.SCROLL_COLUMNS ? slot % rows : slot / columns; }

        /** @return number of entries in the visible window */
        public int pageSize() { return columns * rows; }
        /** @return logical cell width */
        public double cellWidth() { return (contentBounds().width() - gap * (columns - 1)) / columns; }
        /** @return logical cell height */
        public double cellHeight() { return (contentBounds().height() - gap * (rows - 1)) / rows; }

        /** @return reserved viewport excluding the optional scrollbar */
        public Rect contentBounds() { return contentBounds(bounds, navigation, scrollbar); }

        /**
         * Computes a viewport excluding a fixed-width indicator, without changing its origin.
         * @param bounds original viewport
         * @param navigation scroll direction
         * @param scrollbar optional indicator
         * @return usable content rectangle
         */
        public static Rect contentBounds(Rect bounds, GridNavigation navigation, Scrollbar scrollbar) {
            if (scrollbar == null) return bounds;
            double reserved = scrollbar.size() + scrollbar.gap();
            boolean horizontal = navigation == GridNavigation.SCROLL_COLUMNS;
            return new Rect(bounds.x(), bounds.y(), bounds.width() - (horizontal ? 0 : reserved), bounds.height() - (horizontal ? reserved : 0));
        }

        /** @return worst-case entity count, including the optional indicator */
        public long entityBudget() {
            return (long) pageSize() * template.stream().mapToLong(Node::primitiveCount).sum() + (scrollbar == null ? 0 : 2);
        }

    }
    /** A passive scrollbar reserved inside the right or bottom edge of a data viewport. */
    public record Scrollbar(double size, double gap, double minThumb, String track, String thumb, int layer) {
        /**
         * Validates material, logical dimensions and render layer before frame compilation.
         * @param size indicator thickness in logical units
         * @param gap reserved spacing before the indicator
         * @param minThumb minimum thumb length in logical units
         * @param track canonical track block state
         * @param thumb canonical thumb block state
         * @param layer track render layer; thumb is rendered one layer in front
         */
        public Scrollbar {
            if (!Double.isFinite(size) || size <= 0 || !Double.isFinite(gap) || gap < 0
                    || !Double.isFinite(minThumb) || minThumb <= 0 || track == null || track.isBlank()
                    || thumb == null || thumb.isBlank() || layer < 0 || layer >= 63)
                throw new IllegalArgumentException("Invalid scrollbar settings");
        }
    }

}
