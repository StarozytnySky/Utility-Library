package org.broken.arrow.library.menu.display;

import org.broken.arrow.library.menu.core.CanvasGeometry.Rect;
import org.broken.arrow.library.menu.core.PageWindow;
import org.bukkit.Material;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.TextDisplay;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Immutable compiled display menu; coordinates are logical pixels, not inventory slots. */
public record DisplayMenuDefinition(String id, boolean enabled, String permission, Canvas canvas,
                                    Input input, List<Node> components, Grid grid, int maxEntities,
                                    DisplayCameraDefinition camera, boolean logOpenResult, boolean requireClientDetector,
                                    List<DisplayFallback> fallback, DisplayHudDefinition hud, String backActionKey) {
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
     * @param camera optional detached camera settings
     * @param logOpenResult whether to log open outcomes
     * @param requireClientDetector fail closed if a Bedrock-capable bridge cannot classify the viewer
     * @param fallback ordered alternate display strategies
     * @param hud optional client-only overlay policy
     * @param backActionKey optional trusted back action invoked by the swap-hand gesture
     */
    public DisplayMenuDefinition {
        if (id == null || id.isBlank() || maxEntities < 1 || maxEntities > 512)
            throw new IllegalArgumentException("Invalid menu ID or entity budget");
        Objects.requireNonNull(permission);
        Objects.requireNonNull(canvas);
        Objects.requireNonNull(input);
        Objects.requireNonNull(camera);
        Objects.requireNonNull(hud);
        Objects.requireNonNull(backActionKey);
        if (!backActionKey.isEmpty() && input.close() == Close.SWAP_HAND)
            throw new IllegalArgumentException("Back action conflicts with the swap-hand close gesture");
        fallback = List.copyOf(fallback);
        if (new HashSet<>(fallback).size() != fallback.size()) throw new IllegalArgumentException("Duplicate fallback strategy");
        if (camera.detached() && (camera.distance() <= canvas.layerStep() * 130
                || Math.max(canvas.width(), canvas.height()) * .5 + 2 >= camera.enclosureRadius()))
            throw new IllegalArgumentException("Canvas does not fit the detached scene");
        components = List.copyOf(components);
        validateNodes(components, canvas.logicalWidth(), canvas.logicalHeight());
        long count = camera.entityCount() + components.stream().mapToLong(Node::primitiveCount).sum();
        if (grid != null) {
            validateRect(grid.bounds(), canvas.logicalWidth(), canvas.logicalHeight());
            count += (long) grid.pageSize() * grid.template().stream().mapToLong(Node::primitiveCount).sum();
        }
        if (count > maxEntities) throw new IllegalArgumentException("Menu " + id + " exceeds entity budget: " + count + "/" + maxEntities);
    }

    /**
     * Creates an alternate immutable view definition without altering the registered YAML template.
     * @param replacement replacement camera configuration
     * @return definition for a single alternate attempt
     */
    public DisplayMenuDefinition withCamera(DisplayCameraDefinition replacement) {
        return new DisplayMenuDefinition(id, enabled, permission, canvas, input, components, grid, maxEntities,
                replacement, logOpenResult, requireClientDetector, List.of(), hud, backActionKey);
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
        }
    }

    /**
     * Checks containment in the parent canvas.
     * @param rect child bounds
     * @param width parent width
     * @param height parent height
     */
    private static void validateRect(Rect rect, double width, double height) {
        if (rect.x() < 0 || rect.y() < 0 || rect.x() + rect.width() > width + 1e-6 || rect.y() + rect.height() > height + 1e-6)
            throw new IllegalArgumentException("Component outside its parent canvas: " + rect);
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
    public record Input(Select select, Close close, int clickCooldown, double maxMovement, boolean closeOnDamage) {
        /**
         * Validates input settings.
         * @param select primary input
         * @param close close gesture
         * @param clickCooldown minimum ticks between accepted clicks
         * @param maxMovement maximum eye movement before closing
         * @param closeOnDamage whether damage closes the menu
         */
        public Input {
            Objects.requireNonNull(select);
            Objects.requireNonNull(close);
            if (clickCooldown < 1 || clickCooldown > 100 || !Double.isFinite(maxMovement) || maxMovement < .05 || maxMovement > 4)
                throw new IllegalArgumentException("Invalid input settings");
        }
    }

    /** Initial declarative component types. */
    public enum Kind { PANEL, LABEL, BUTTON, ITEM, BLOCK }
    /** Built-in action types; custom actions must be registered by the owner. */
    public enum ActionType { NONE, CLOSE, PREV_PAGE, NEXT_PAGE, CUSTOM }

    /** Action descriptor with a trusted registry key and one optional value. */
    public record Action(ActionType type, String key, String value) {
        /**
         * Validates the action contract.
         * @param type action type
         * @param key registered custom action name
         * @param value literal or entry binding
         */
        public Action {
            Objects.requireNonNull(type);
            Objects.requireNonNull(key);
            Objects.requireNonNull(value);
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
                       ItemStyle item, Action action) {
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
         */
        public Node {
            if (id == null || !id.matches("[A-Za-z0-9_-]{1,64}(/[A-Za-z0-9_-]{1,64}){0,16}") || layer < 0 || layer > 63
                    || !Double.isFinite(thickness) || thickness <= 0 || thickness > .25)
                throw new IllegalArgumentException("Invalid component ID, layer or thickness: " + id);
            Objects.requireNonNull(kind);
            Objects.requireNonNull(bounds);
            permissions = List.copyOf(permissions);
            Objects.requireNonNull(interactionPermission);
            Objects.requireNonNull(blockData);
            Objects.requireNonNull(hoverBlockData);
            Objects.requireNonNull(disabledBlockData);
            Objects.requireNonNull(action);
            if ((kind == Kind.PANEL || kind == Kind.BLOCK || kind == Kind.BUTTON) && blockData.isBlank())
                throw new IllegalArgumentException("Missing block data: " + id);
            if ((kind == Kind.LABEL || kind == Kind.BUTTON) != (text != null)) throw new IllegalArgumentException("Invalid text component: " + id);
            if ((kind == Kind.ITEM) != (item != null)) throw new IllegalArgumentException("Invalid item component: " + id);
            if (kind != Kind.BUTTON && (action.type() != ActionType.NONE || !interactionPermission.isEmpty())) throw new IllegalArgumentException("Only buttons accept actions: " + id);
        }

        /** @return maximum number of primitives used by this node */
        public int primitiveCount() { return kind == Kind.BUTTON ? 2 : 1; }
    }

    /** Grid navigation mode, with row-major or column-major traversal for sliding windows. */
    public enum GridNavigation { PAGED, SCROLL_ROWS, SCROLL_COLUMNS }

    /** A single virtualized grid with a reusable cell template and bounded navigation. */
    public record Grid(Rect bounds, int columns, int rows, double gap, GridNavigation navigation, List<Node> template) {
        /**
         * Validates the reusable cell template against actual cell dimensions.
         * @param bounds grid bounds
         * @param columns column count
         * @param rows row count
         * @param gap logical spacing
         * @param navigation paging or sliding viewport strategy
         * @param template cell-local component definitions
         */
        public Grid {
            Objects.requireNonNull(bounds);
            Objects.requireNonNull(navigation);
            template = List.copyOf(template);
            if (columns < 1 || rows < 1 || (long) columns * rows > 256 || !Double.isFinite(gap) || gap < 0 || template.isEmpty())
                throw new IllegalArgumentException("Invalid grid settings");
            double width = (bounds.width() - gap * (columns - 1)) / columns;
            double height = (bounds.height() - gap * (rows - 1)) / rows;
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
        public double cellWidth() { return (bounds.width() - gap * (columns - 1)) / columns; }
        /** @return logical cell height */
        public double cellHeight() { return (bounds.height() - gap * (rows - 1)) / rows; }
    }
}
