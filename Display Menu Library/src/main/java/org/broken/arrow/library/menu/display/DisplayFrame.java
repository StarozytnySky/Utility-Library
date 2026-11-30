package org.broken.arrow.library.menu.display;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.broken.arrow.library.menu.core.CanvasGeometry.Rect;
import org.broken.arrow.library.menu.core.PageWindow;
import org.broken.arrow.library.menu.display.DisplayMenuDefinition.*;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.broken.arrow.library.menu.core.MenuData;
import org.broken.arrow.library.menu.core.MenuVariables;

/** A compiled visible page containing independent render and hit-test trees. */
public record DisplayFrame(PageWindow page, Map<String, PageWindow> areaPages, Map<String, Primitive> primitives, List<Target> targets) {
    /**
     * Freezes a visible frame in deterministic render order.
     * @param page primary page window
     * @param areaPages independent area windows
     * @param primitives render primitives keyed by stable IDs
     * @param targets hit targets ordered front to back
     */
    public DisplayFrame {
        Objects.requireNonNull(page);
        areaPages = Map.copyOf(areaPages);
        primitives = Collections.unmodifiableMap(new LinkedHashMap<>(primitives));
        targets = List.copyOf(targets);
    }

    /**
     * Resolves the current page; no off-page render entities or text are built.
     * @param player viewer, used only for permission checks
     * @param definition validated template
     * @param entries immutable data snapshot
     * @param requestedPage requested page number
     * @param view active named data view
     * @param areas independent authorized data-area snapshots
     * @param variables current view-local values
     * @return render frame
     */
    public static DisplayFrame compile(Player player, DisplayMenuDefinition definition, List<DisplayEntry> entries, int requestedPage, String view, Map<String, DisplayAreaState> areas, MenuVariables variables) {
        Grid grid = definition.grid();
        PageWindow page = grid == null ? PageWindow.of(0, 1, requestedPage) : grid.window(entries.size(), requestedPage);
        Map<String, Primitive> primitives = new LinkedHashMap<>();
        List<Target> targets = new ArrayList<>();
        Map<String, DisplayAreaState.Window> windows = new LinkedHashMap<>();
        windows.put("main", new DisplayAreaState.Window(entries, page, view));
        Map<String, PageWindow> areaPages = new LinkedHashMap<>();
        TagResolver.Builder tags = TagResolver.builder().resolver(Placeholder.unparsed("page", Integer.toString(page.page() + 1)))
                .resolver(Placeholder.unparsed("pages", Integer.toString(page.pageCount())))
                .resolver(Placeholder.unparsed("total", Integer.toString(entries.size())))
                .resolver(Placeholder.unparsed("view", view));
        for (var configured : definition.areas().entrySet()) {
            String id = configured.getKey();
            DisplayAreaState state = areas.get(id);
            if (state == null || !allowed(player, configured.getValue().permission())) continue;
            var window = state.window(player, configured.getValue());
            windows.put(id, window);
            areaPages.put(id, window.page());
            tags.resolver(Placeholder.unparsed("area_" + id + "_page", Integer.toString(window.page().page() + 1)))
                    .resolver(Placeholder.unparsed("area_" + id + "_pages", Integer.toString(window.page().pageCount())))
                    .resolver(Placeholder.unparsed("area_" + id + "_total", Integer.toString(window.rows().size())))
                    .resolver(Placeholder.unparsed("area_" + id + "_view", window.view()));
        }
        variables.values().forEach((key, value) -> tags.resolver(Placeholder.unparsed("var_" + key, String.valueOf(value))));
        TagResolver common = tags.build();
        for (Node node : definition.components())
            add(player, node, "static/" + node.id(), node.bounds(), null, common, "main", windows, variables, primitives, targets);
        if (grid != null) addGrid(player, grid, "main", windows, common, variables, primitives, targets);
        for (var configured : definition.areas().entrySet()) if (windows.containsKey(configured.getKey()))
            addGrid(player, configured.getValue().grid(), configured.getKey(), windows, common, variables, primitives, targets);
        // Reverse declaration order breaks equal-depth ties deterministically.
        Collections.reverse(targets);
        targets.sort(Comparator.comparingInt(Target::layer).reversed());
        if (primitives.size() > definition.maxEntities()) throw new IllegalStateException("Visible entity budget exceeded");
        return new DisplayFrame(page, areaPages, primitives, targets);
    }

    /**
     * Compiles only visible cells of one independent grid, with area-scoped render keys.
     * @param player viewer
     * @param grid grid geometry
     * @param area data viewport identifier
     * @param windows all resolved viewports
     * @param common safe global bindings
     * @param variables current view-local values
     * @param primitives render output
     * @param targets hit-test output
     */
    private static void addGrid(Player player, Grid grid, String area, Map<String, DisplayAreaState.Window> windows, TagResolver common, MenuVariables variables,
                                Map<String, Primitive> primitives, List<Target> targets) {
        var window = windows.get(area);
        PageWindow page = window.page();
        for (int index = page.from(); index < page.to(); index++) {
            DisplayEntry entry = window.rows().get(index);
            if (!entry.allowed(player)) continue;
            int slot = index - page.from();
            double x = grid.bounds().x() + grid.column(slot) * (grid.cellWidth() + grid.gap());
            double y = grid.bounds().y() + grid.row(slot) * (grid.cellHeight() + grid.gap());
            var tags = TagResolver.builder().resolver(common).resolver(Placeholder.unparsed("entry_id", entry.id()));
            entry.values().forEach((key, value) -> tags.resolver(Placeholder.unparsed("entry_" + key, String.valueOf(value))));
            TagResolver resolved = tags.build();
            for (Node node : grid.template()) {
                Rect r = node.bounds();
                add(player, node, "entry/" + area + "/" + entry.id().length() + ":" + entry.id() + "/" + node.id(),
                        new Rect(x + r.x(), y + r.y(), r.width(), r.height()), entry, resolved, area, windows, variables, primitives, targets);
            }
        }
    }

    /**
     * Adds one component and its render layers to the visible frame.
     * @param player viewer
     * @param node component definition
     * @param key stable component key
     * @param rect absolute logical bounds
     * @param entry optional data entry
     * @param tags safe text bindings
     * @param area component viewport identifier
     * @param windows all resolved viewports
     * @param variables current view-local values
     * @param primitives render output
     * @param targets hit-test output
     */
    private static void add(Player player, Node node, String key, Rect rect, DisplayEntry entry, TagResolver tags, String area, Map<String, DisplayAreaState.Window> windows, MenuVariables variables,
                            Map<String, Primitive> primitives, List<Target> targets) {
        Action action = node.action();
        String actionArea = action.area().isEmpty() ? area : action.area();
        var window = windows.get(actionArea);
        String view = window == null ? "" : window.view();
        Map<String, ?> values = Map.of();
        if (node.kind() == Kind.BUTTON || !node.visibility().isEmpty() || !node.requirements().isEmpty()) {
            Map<String, Object> context = new LinkedHashMap<>();
            if (entry != null) context.putAll(entry.values());
            context.put("view", view);
            variables.values().forEach((name, value) -> context.put("var_" + name, value));
            values = context;
        }
        if (!allowedAll(player, node.permissions()) || !matches(node.visibility(), values)) return;
        boolean interactive = node.kind() == Kind.BUTTON && allowed(player, node.interactionPermission()) && matches(node.requirements(), values) && switch (action.type()) {
            case NONE -> false;
            case PREV_PAGE -> window != null && window.page().hasPrevious();
            case NEXT_PAGE -> window != null && window.page().hasNext();
            case SET_VIEW -> window != null;
            default -> true;
        };
        if (interactive) {
            targets.add(new Target(key, rect, node.layer(), bind(action, entry, area), node.permissions(), node.interactionPermission(),
                    entry == null ? "" : entry.permission(), entry == null ? "" : entry.bypassPermission(), node.visibility(), node.requirements(), values));
        }
        if (!node.blockData().isBlank()) {
            String block = !interactive && node.kind() == Kind.BUTTON && !node.disabledBlockData().isBlank() ? node.disabledBlockData() : node.blockData();
            primitives.put(key + "/block", new Primitive(key, PrimitiveKind.BLOCK, node, rect, block,
                    interactive ? node.hoverBlockData() : "", null, null));
        }
        if (node.text() != null) {
            Component text = MiniMessage.miniMessage().deserialize(node.text().text(), tags);
            primitives.put(key + "/text", new Primitive(key, PrimitiveKind.TEXT, node, rect, "", "", text, null));
        }
        if (node.item() != null) {
            ItemStack item = node.item().fromEntry() && entry != null ? entry.item() : null;
            if (item == null || item.isEmpty()) item = new ItemStack(node.item().material());
            primitives.put(key + "/item", new Primitive(key, PrimitiveKind.ITEM, node, rect, "", "", null, item));
        }
    }

    /**
     * Resolves action arguments from the immutable entry, never from client input.
     * @param action compiled action
     * @param entry optional authorized row
     * @param area inherited data area
     * @return bound action
     */
    private static Action bind(Action action, DisplayEntry entry, String area) {
        String value = action.value();
        if (action.type() == ActionType.SET_VARIABLE || action.type() == ActionType.TOGGLE_VARIABLE) return action;
        if (value.equals("{entry.id}")) {
            if (entry == null) throw new IllegalArgumentException("Entry binding outside a grid");
            value = entry.id();
        } else if (value.matches("\\{entry\\.[a-z0-9_-]{1,64}\\}")) {
            if (entry == null) throw new IllegalArgumentException("Entry binding outside a grid");
            String field = value.substring(7, value.length() - 1);
            Object bound = entry.values().get(field);
            if (bound == null) throw new IllegalArgumentException("Unknown entry binding: " + field);
            value = String.valueOf(bound);
        }
        String scope = switch (action.type()) {
            case PREV_PAGE, NEXT_PAGE, SET_VIEW -> action.area().isEmpty() ? area : action.area();
            default -> action.area();
        };
        return new Action(action.type(), action.key(), value, action.steps().stream().map(step -> bind(step, entry, area)).toList(), scope);
    }

    /**
     * Checks all typed conditions against the supplied snapshot.
     * @param conditions immutable conditions
     * @param values trusted snapshot
     * @return whether all conditions match
     */
    private static boolean matches(List<MenuData.Condition> conditions, Map<String, ?> values) {
        return conditions.stream().allMatch(condition -> condition.test(values));
    }

    /**
     * @param viewer viewer
     * @param permission optional permission
     * @return whether the viewer may use the component
     */
    static boolean allowed(Player viewer, String permission) {
        return permission.isEmpty() || viewer.hasPermission(permission);
    }

    /**
     * Checks every inherited visibility permission against current player state.
     * @param viewer viewer
     * @param permissions required permissions
     * @return whether all permissions are granted
     */
    private static boolean allowedAll(Player viewer, List<String> permissions) {
        for (String permission : permissions) if (!allowed(viewer, permission)) return false;
        return true;
    }

    /**
     * @param x logical x
     * @param y logical y
     * @return topmost target, or null
     */
    public Target target(double x, double y) {
        for (Target target : targets) if (target.bounds().contains(x, y)) return target;
        return null;
    }

    /** Render primitive kinds independent of the protocol transport. */
    public enum PrimitiveKind { BLOCK, TEXT, ITEM }

    /** One independently diffable display entity. */
    public record Primitive(String component, PrimitiveKind kind, Node node, Rect bounds, String block,
                            String hoverBlock, Component text, ItemStack item) {
        /**
         * Takes a defensive copy of mutable item state.
         * @param component component key
         * @param kind primitive type
         * @param node original definition
         * @param bounds resolved bounds
         * @param block default block state
         * @param hoverBlock optional hovered block state
         * @param text resolved text
         * @param item optional item model
         */
        public Primitive { item = item == null ? null : item.clone(); }

        /** @return defensive copy of the item model */
        @Override
        public ItemStack item() { return item == null ? null : item.clone(); }
    }

    /** A server-owned actionable hit rectangle. */
    public record Target(String key, Rect bounds, int layer, Action action, List<String> permissions, String interactionPermission, String entryPermission,
                         String entryBypassPermission, List<MenuData.Condition> visibility, List<MenuData.Condition> requirements, Map<String, ?> values) {
        /**
         * Freezes permissions used by the hit target.
         * @param key stable component key
         * @param bounds resolved hit rectangle
         * @param layer depth order
         * @param action resolved action
         * @param permissions inherited and local visibility permissions
         * @param interactionPermission additional action permission
         * @param entryPermission entry permission
         * @param entryBypassPermission entry permission alternative
         * @param visibility visibility predicates
         * @param requirements interaction predicates
         * @param values immutable entry snapshot
         */
        public Target {
            permissions = List.copyOf(permissions);
            visibility = List.copyOf(visibility);
            requirements = List.copyOf(requirements);
            values = Map.copyOf(values);
        }

        /**
         * Rechecks both component and entry permissions at interaction time.
         * @param player viewer
         * @return whether the target may execute
         */
        public boolean allowed(Player player) {
            return matches(visibility, values) && matches(requirements, values) && allowedAll(player, permissions) && DisplayFrame.allowed(player, interactionPermission) && (DisplayFrame.allowed(player, entryPermission)
                    || !entryBypassPermission.isEmpty() && player.hasPermission(entryBypassPermission));
        }
    }
}
