package org.broken.arrow.library.menu.core;

import org.broken.arrow.library.menu.core.CanvasGeometry.Rect;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Immutable, renderer-independent layout tree compiled once into absolute canvas rectangles. */
public final class LayoutTree {
    private static final int MAX_DEPTH = 16;
    private static final int MAX_ELEMENTS = 1024;
    private static final double EPSILON = 1e-6;

    /** Prevents utility instantiation. */
    private LayoutTree() { }

    /** Container layout strategies; all coordinates grow rightward and downward. */
    public enum Mode { ABSOLUTE, VERTICAL, HORIZONTAL, GRID, STACK, FLEX }
    /** Cross-axis alignment in flow layouts, or both axes in stack/grid layouts. */
    public enum Alignment { START, CENTER, END }

    /** A non-negative logical length, expressed in units or as a percentage (0-100). */
    public record Length(double value, boolean percentage) {
        /**
         * Rejects non-finite, negative and out-of-range percentage lengths.
         * @param value numeric magnitude
         * @param percentage whether the magnitude is a percentage
         */
        public Length {
            if (!Double.isFinite(value) || value < 0 || percentage && value > 100)
                throw new IllegalArgumentException("Invalid layout length: " + value);
        }

        /**
         * Converts the length relative to an available axis.
         * @param available available logical size
         * @return resolved length
         */
        public double resolve(double available) { return percentage ? available * (value / 100) : value; }
    }

    /** Placement relative to a parent content rectangle or allocated grid cell. */
    public record Box(Length x, Length y, Length width, Length height, double margin,
                      Alignment anchorX, Alignment anchorY, double weight, Length minWidth, Length maxWidth, Length minHeight, Length maxHeight, PlaneTransform.Local transform) {
        /**
         * Creates a placement without margins or explicit anchors.
         * @param x horizontal offset
         * @param y vertical offset
         * @param width horizontal size
         * @param height vertical size
         */
        public Box(Length x, Length y, Length width, Length height) {
            this(x, y, width, height, 0, Alignment.START, Alignment.START, 1);
        }
        /**
         * Creates an unconstrained placement with margins and anchors.
         * @param x horizontal offset
         * @param y vertical offset
         * @param width horizontal size
         * @param height vertical size
         * @param margin outer spacing
         * @param anchorX horizontal anchor
         * @param anchorY vertical anchor
         * @param weight relative flex weight
         */
        public Box(Length x, Length y, Length width, Length height, double margin, Alignment anchorX, Alignment anchorY, double weight) {
            this(x, y, width, height, margin, anchorX, anchorY, weight, null, null, null, null, PlaneTransform.Local.identity());
        }
        /**
         * Requires an explicit immutable placement.
         * @param x horizontal offset
         * @param y vertical offset
         * @param width horizontal size
         * @param height vertical size
         * @param margin uniform outer spacing
         * @param anchorX absolute horizontal anchor
         * @param anchorY absolute vertical anchor
         * @param weight relative FLEX width
         * @param minWidth optional minimum horizontal size
         * @param maxWidth optional maximum horizontal size
         * @param minHeight optional minimum vertical size
         * @param maxHeight optional maximum vertical size
         * @param transform local similarity transform applied after layout
         */
        public Box {
            Objects.requireNonNull(x);
            Objects.requireNonNull(y);
            Objects.requireNonNull(width);
            Objects.requireNonNull(height);
            Objects.requireNonNull(anchorX);
            Objects.requireNonNull(anchorY);
            Objects.requireNonNull(transform);
            if (!Double.isFinite(margin) || margin < 0 || !Double.isFinite(weight) || weight <= 0 || weight > 10000)
                throw new IllegalArgumentException("Invalid margin or flex weight");
            if (width.value() <= 0 || height.value() <= 0) throw new IllegalArgumentException("Layout size must be positive");
        }
    }

    /** Container policy. Padding and gap use logical canvas units. */
    public record Layout(Mode mode, double padding, double gap, int columns, Alignment alignment) {
        /**
         * Validates layout policy and rejects settings that would otherwise be ignored.
         * @param mode child placement strategy
         * @param padding uniform inner inset
         * @param gap spacing between flow children or grid cells
         * @param columns grid columns, otherwise one
         * @param alignment cross-axis or cell alignment
         */
        public Layout {
            Objects.requireNonNull(mode);
            Objects.requireNonNull(alignment);
            if (!Double.isFinite(padding) || padding < 0 || !Double.isFinite(gap) || gap < 0 || columns < 1 || columns > 256
                    || mode != Mode.GRID && columns != 1 || (mode == Mode.ABSOLUTE || mode == Mode.STACK) && gap != 0
                    || mode == Mode.ABSOLUTE && alignment != Alignment.START)
                throw new IllegalArgumentException("Invalid layout policy: " + mode);
        }

        /** @return default absolute placement without padding */
        public static Layout absolute() { return new Layout(Mode.ABSOLUTE, 0, 0, 1, Alignment.START); }
    }

    /** A leaf with a caller-owned immutable value, or a non-rendering container with children. */
    public record Element<T>(String id, Box box, String permission, Layout layout, List<Element<T>> children, T value) {
        /**
         * Freezes a local node and checks its leaf/container contract.
         * @param id local stable identifier
         * @param box placement within the parent
         * @param permission optional inherited viewer permission
         * @param layout container layout, or null for a leaf
         * @param children immutable child definitions
         * @param value leaf payload, or null for a container
         */
        public Element {
            if (id == null || !id.matches("[A-Za-z0-9_-]{1,64}")) throw new IllegalArgumentException("Invalid layout ID: " + id);
            Objects.requireNonNull(box);
            Objects.requireNonNull(permission);
            children = List.copyOf(children);
            if ((layout == null) == (value == null) || layout == null && !children.isEmpty())
                throw new IllegalArgumentException("Invalid leaf/container contract: " + id);
        }
    }

    /** A flattened leaf with a stable full path and all inherited permissions. */
    public record Resolved<T>(String id, Rect bounds, List<String> permissions, T value, PlaneTransform transform) {
        /**
         * Freezes the compiled permission chain.
         * @param id slash-delimited component path
         * @param bounds absolute rectangle
         * @param permissions required permissions (AND)
         * @param value original leaf payload
         * @param transform resolved parent and local transforms
         */
        public Resolved { permissions = List.copyOf(permissions); }
    }

    /**
     * Resolves the tree once, preserving declaration order and enforcing containment at every level.
     * @param <T> immutable leaf value type
     * @param root available canvas rectangle
     * @param layout root placement policy
     * @param children root elements
     * @return immutable flat leaf list
     */
    public static <T> List<Resolved<T>> compile(Rect root, Layout layout, List<Element<T>> children) {
        List<Resolved<T>> result = new ArrayList<>();
        visit(root, layout, List.copyOf(children), "", List.of(), 0, new int[1], result, PlaneTransform.identity());
        return List.copyOf(result);
    }

    /**
     * Resolves a container and recursively emits only its leaves.
     * @param <T> leaf value type
     * @param bounds outer container rectangle
     * @param layout container policy
     * @param children child definitions
     * @param path parent identifier path
     * @param permissions inherited permissions
     * @param depth current nesting depth
     * @param count shared element counter
     * @param result output leaves
     * @param inherited parent transform
     */
    private static <T> void visit(Rect bounds, Layout layout, List<Element<T>> children, String path,
                                  List<String> permissions, int depth, int[] count, List<Resolved<T>> result, PlaneTransform inherited) {
        if (depth > MAX_DEPTH || children.size() > MAX_ELEMENTS - count[0])
            throw new IllegalArgumentException("Layout tree limit exceeded at " + path);
        count[0] += children.size();
        double width = bounds.width() - 2 * layout.padding(), height = bounds.height() - 2 * layout.padding();
        if (width <= 0 || height <= 0) throw new IllegalArgumentException("Padding consumes area: " + path);
        Rect content = new Rect(bounds.x() + layout.padding(), bounds.y() + layout.padding(), width, height);
        int rows = Math.max(1, (children.size() + layout.columns() - 1) / layout.columns());
        double cellWidth = width, cellHeight = height;
        if (layout.mode() == Mode.GRID) {
            cellWidth = (width - (layout.columns() - 1) * layout.gap()) / layout.columns();
            cellHeight = (height - (rows - 1) * layout.gap()) / rows;
            if (cellWidth <= 0 || cellHeight <= 0) throw new IllegalArgumentException("Grid spacing consumes area: " + path);
        }
        double cursor = 0;
        double flexWidth = width - Math.max(0, children.size() - 1) * layout.gap();
        double weight = layout.mode() == Mode.FLEX ? children.stream().mapToDouble(child -> child.box().weight()).sum() : 1;
        if (layout.mode() == Mode.FLEX && flexWidth <= 0) throw new IllegalArgumentException("Flex spacing consumes area: " + path);
        Set<String> ids = new HashSet<>();
        for (int index = 0; index < children.size(); index++) {
            Element<T> child = children.get(index);
            String id = path.isEmpty() ? child.id() : path + "/" + child.id();
            if (!ids.add(child.id())) throw new IllegalArgumentException("Duplicate layout ID: " + id);
            Rect slot = content;
            if (layout.mode() == Mode.GRID)
                slot = new Rect(content.x() + index % layout.columns() * (cellWidth + layout.gap()),
                        content.y() + index / layout.columns() * (cellHeight + layout.gap()), cellWidth, cellHeight);
            if (layout.mode() == Mode.FLEX) {
                double allocated = flexWidth * child.box().weight() / weight;
                slot = new Rect(content.x() + cursor, content.y(), allocated, height);
                cursor += allocated + layout.gap();
            }
            Rect placed = place(slot, layout, child.box(), cursor, id);
            if (layout.mode() == Mode.VERTICAL) cursor += placed.height() + 2 * child.box().margin() + layout.gap();
            if (layout.mode() == Mode.HORIZONTAL) cursor += placed.width() + 2 * child.box().margin() + layout.gap();
            List<String> required = permissions;
            if (!child.permission().isEmpty() && !permissions.contains(child.permission())) {
                var next = new ArrayList<>(permissions);
                next.add(child.permission());
                required = List.copyOf(next);
            }
            PlaneTransform local = child.box().transform().resolve(placed);
            Rect visual = local.bounds(placed);
            if (visual.x() < content.x() - EPSILON || visual.y() < content.y() - EPSILON
                    || visual.x() + visual.width() > content.x() + content.width() + EPSILON
                    || visual.y() + visual.height() > content.y() + content.height() + EPSILON)
                throw new IllegalArgumentException("Transformed component outside parent: " + id);
            PlaneTransform combined = inherited.compose(local);
            if (child.layout() == null) result.add(new Resolved<>(id, placed, required, child.value(), combined));
            else visit(placed, child.layout(), child.children(), id, required, depth + 1, count, result, combined);
        }
    }

    /**
     * Places one child into a validated slot using the parent layout policy.
     * @param slot content rectangle or allocated grid cell
     * @param layout parent layout
     * @param box requested placement
     * @param cursor consumed flow-axis distance
     * @param id component path for diagnostics
     * @return absolute child rectangle
     */
    private static Rect place(Rect slot, Layout layout, Box box, double cursor, String id) {
        double margin = box.margin();
        double innerWidth = slot.width() - 2 * margin, innerHeight = slot.height() - 2 * margin;
        if (innerWidth <= 0 || innerHeight <= 0) throw new IllegalArgumentException("Margin consumes slot: " + id);
        double w = layout.mode() == Mode.FLEX ? innerWidth : box.width().resolve(innerWidth);
        double h = box.height().resolve(innerHeight);
        w = constrain(w, innerWidth, box.minWidth(), box.maxWidth(), id);
        h = constrain(h, innerHeight, box.minHeight(), box.maxHeight(), id);
        double x = box.x().resolve(innerWidth), y = box.y().resolve(innerHeight);
        if (layout.mode() != Mode.ABSOLUTE && (box.anchorX() != Alignment.START || box.anchorY() != Alignment.START))
            throw new IllegalArgumentException("Anchors require ABSOLUTE layout: " + id);
        if (layout.mode() != Mode.ABSOLUTE && (x != 0 || y != 0))
            throw new IllegalArgumentException("X/Y offsets require ABSOLUTE layout: " + id);
        switch (layout.mode()) {
            case VERTICAL -> { x = align(innerWidth - w, layout.alignment()); y = cursor; }
            case HORIZONTAL -> { x = cursor; y = align(innerHeight - h, layout.alignment()); }
            case GRID, STACK, FLEX -> { x = align(innerWidth - w, layout.alignment()); y = align(innerHeight - h, layout.alignment()); }
            case ABSOLUTE -> {
                x = align(innerWidth - w, box.anchorX()) + (box.anchorX() == Alignment.END ? -x : x);
                y = align(innerHeight - h, box.anchorY()) + (box.anchorY() == Alignment.END ? -y : y);
            }
        }
        if (x < -EPSILON || y < -EPSILON || w <= 0 || h <= 0 || x + w > innerWidth + EPSILON || y + h > innerHeight + EPSILON)
            throw new IllegalArgumentException("Component outside its layout slot: " + id);
        return new Rect(slot.x() + margin + Math.max(0, x), slot.y() + margin + Math.max(0, y), w, h);
    }

    /**
     * Converts remaining space into an alignment offset.
     * @param remaining unused axis length
     * @param alignment requested alignment
     * @return logical offset
     */
    private static double align(double remaining, Alignment alignment) {
        return switch (alignment) { case START -> 0; case CENTER -> remaining / 2; case END -> remaining; };
    }
    /**
     * Resolves a size constraint relative to the available slot and clamps a preferred size.
     * @param preferred preferred size
     * @param available slot size
     * @param minimum optional minimum
     * @param maximum optional maximum
     * @param id component identifier for diagnostics
     * @return constrained size
     */
    private static double constrain(double preferred, double available, Length minimum, Length maximum, String id) {
        double min = minimum == null ? 0 : minimum.resolve(available);
        double max = maximum == null ? Double.MAX_VALUE : maximum.resolve(available);
        if (min > max || max <= 0) throw new IllegalArgumentException("Invalid size constraints: " + id);
        return Math.max(min, Math.min(preferred, max));
    }

}
