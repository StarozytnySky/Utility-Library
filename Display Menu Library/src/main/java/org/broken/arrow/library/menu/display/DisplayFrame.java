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

/** A compiled visible page containing independent render and hit-test trees. */
public record DisplayFrame(PageWindow page, Map<String, Primitive> primitives, List<Target> targets) {
    /**
     * Freezes a visible frame in deterministic render order.
     * @param page current page window
     * @param primitives render primitives keyed by stable IDs
     * @param targets hit targets ordered front to back
     */
    public DisplayFrame {
        Objects.requireNonNull(page);
        primitives = Collections.unmodifiableMap(new LinkedHashMap<>(primitives));
        targets = List.copyOf(targets);
    }

    /**
     * Resolves the current page; no off-page render entities or text are built.
     * @param player viewer, used only for permission checks
     * @param definition validated template
     * @param entries immutable data snapshot
     * @param requestedPage requested page number
     * @return render frame
     */
    public static DisplayFrame compile(Player player, DisplayMenuDefinition definition, List<DisplayEntry> entries, int requestedPage) {
        Grid grid = definition.grid();
        PageWindow page = grid == null ? PageWindow.of(0, 1, requestedPage) : grid.window(entries.size(), requestedPage);
        Map<String, Primitive> primitives = new LinkedHashMap<>();
        List<Target> targets = new ArrayList<>();
        TagResolver common = TagResolver.resolver(Placeholder.unparsed("page", Integer.toString(page.page() + 1)),
                Placeholder.unparsed("pages", Integer.toString(page.pageCount())), Placeholder.unparsed("total", Integer.toString(entries.size())));
        for (Node node : definition.components())
            add(player, node, "static/" + node.id(), node.bounds(), null, common, page, primitives, targets);
        if (grid != null) {
            for (int index = page.from(); index < page.to(); index++) {
                DisplayEntry entry = entries.get(index);
                if (!entry.allowed(player)) continue;
                int slot = index - page.from();
                double x = grid.bounds().x() + grid.column(slot) * (grid.cellWidth() + grid.gap());
                double y = grid.bounds().y() + grid.row(slot) * (grid.cellHeight() + grid.gap());
                var tags = TagResolver.builder().resolver(common).resolver(Placeholder.unparsed("entry_id", entry.id()));
                entry.values().forEach((key, value) -> tags.resolver(Placeholder.unparsed("entry_" + key, value)));
                TagResolver resolved = tags.build();
                for (Node node : grid.template()) {
                    Rect r = node.bounds();
                    add(player, node, "entry/" + index + "/" + node.id(), new Rect(x + r.x(), y + r.y(), r.width(), r.height()),
                            entry, resolved, page, primitives, targets);
                }
            }
        }
        // Reverse declaration order breaks equal-depth ties deterministically.
        Collections.reverse(targets);
        targets.sort(Comparator.comparingInt(Target::layer).reversed());
        if (primitives.size() > definition.maxEntities()) throw new IllegalStateException("Visible entity budget exceeded");
        return new DisplayFrame(page, primitives, targets);
    }

    /**
     * Adds one component and its render layers to the visible frame.
     * @param player viewer
     * @param node component definition
     * @param key stable component key
     * @param rect absolute logical bounds
     * @param entry optional data entry
     * @param tags safe text bindings
     * @param page current page window
     * @param primitives render output
     * @param targets hit-test output
     */
    private static void add(Player player, Node node, String key, Rect rect, DisplayEntry entry, TagResolver tags, PageWindow page,
                            Map<String, Primitive> primitives, List<Target> targets) {
        if (!allowedAll(player, node.permissions())) return;
        Action action = node.action();
        boolean interactive = node.kind() == Kind.BUTTON && allowed(player, node.interactionPermission()) && switch (action.type()) {
            case NONE -> false;
            case PREV_PAGE -> page.hasPrevious();
            case NEXT_PAGE -> page.hasNext();
            default -> true;
        };
        if (interactive) {
            String value = action.value();
            if (value.equals("{entry.id}")) {
                if (entry == null) throw new IllegalArgumentException("Entry binding outside a grid: " + node.id());
                value = entry.id();
            }
            targets.add(new Target(key, rect, node.layer(), new Action(action.type(), action.key(), value), node.permissions(), node.interactionPermission(),
                    entry == null ? "" : entry.permission(), entry == null ? "" : entry.bypassPermission()));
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
                         String entryBypassPermission) {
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
         */
        public Target { permissions = List.copyOf(permissions); }

        /**
         * Rechecks both component and entry permissions at interaction time.
         * @param player viewer
         * @return whether the target may execute
         */
        public boolean allowed(Player player) {
            return allowedAll(player, permissions) && DisplayFrame.allowed(player, interactionPermission) && (DisplayFrame.allowed(player, entryPermission)
                    || !entryBypassPermission.isEmpty() && player.hasPermission(entryBypassPermission));
        }
    }
}
