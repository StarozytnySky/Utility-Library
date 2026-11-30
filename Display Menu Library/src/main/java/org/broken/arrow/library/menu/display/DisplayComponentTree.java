package org.broken.arrow.library.menu.display;

import org.broken.arrow.library.menu.core.CanvasGeometry.Rect;
import org.broken.arrow.library.menu.core.LayoutTree;
import org.broken.arrow.library.menu.core.MenuData;
import org.broken.arrow.library.menu.core.MenuEventBindings;
import org.broken.arrow.library.menu.core.PlaneTransform;
import org.broken.arrow.library.menu.core.LayoutTree.Element;
import org.broken.arrow.library.menu.core.LayoutTree.Layout;
import org.broken.arrow.library.menu.display.DisplayMenuDefinition.*;

import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Declarative component tree shared by YAML and programmatic menu definitions. */
public record DisplayComponentTree(Layout layout, List<Element<Style>> elements) {
    /**
     * Freezes the root element collection.
     * @param layout root placement policy
     * @param elements root children
     */
    public DisplayComponentTree {
        java.util.Objects.requireNonNull(layout);
        elements = List.copyOf(elements);
    }

    /**
     * Resolves a component-only tree such as a repeated cell. Viewport markers are root-layout only.
     * @param width available logical width
     * @param height available logical height
     * @return validated leaf definitions with absolute rectangles and stable paths
     */
    public List<Node> compile(double width, double height) {
        Compiled compiled = compileLayout(width, height);
        if (!compiled.viewports().isEmpty()) throw new IllegalArgumentException("Viewports cannot be repeated inside a grid cell");
        return compiled.nodes();
    }

    /**
     * Resolves ordinary renderable leaves and independent viewport slots in one layout pass.
     * A slot itself creates no entity, and its geometry is compiled exactly once.
     * @param width available logical width
     * @param height available logical height
     * @return immutable renderable nodes and named viewport placements
     */
    public Compiled compileLayout(double width, double height) {
        List<Node> result = new ArrayList<>();
        Map<String, Viewport> viewports = new LinkedHashMap<>();
        for (var leaf : LayoutTree.compile(new Rect(0, 0, width, height), layout, elements)) {
            Style style = leaf.value();
            if (!style.viewport().isEmpty()) {
                PlaneTransform transform = leaf.transform();
                if (Math.abs(transform.a() - 1) > 1e-9 || Math.abs(transform.b()) > 1e-9
                        || Math.abs(transform.tx()) > 1e-9 || Math.abs(transform.ty()) > 1e-9)
                    throw new IllegalArgumentException("Viewport requires an untransformed parent layout: " + leaf.id());
                if (viewports.putIfAbsent(style.viewport(), new Viewport(leaf.bounds(), leaf.permissions())) != null)
                    throw new IllegalArgumentException("Duplicate viewport slot: " + style.viewport());
                continue;
            }
            result.add(new Node(leaf.id(), style.kind(), leaf.bounds(), style.layer(), leaf.permissions(),
                    style.interactionPermission(), style.blockData(), style.hoverBlockData(), style.disabledBlockData(),
                    style.thickness(), style.text(), style.item(), style.action(), style.visibility(), style.requirements(), style.events(), leaf.transform(), style.appearance()));
        }
        return new Compiled(result, viewports);
    }

    /** Immutable result of a root layout compilation. */
    public record Compiled(List<Node> nodes, Map<String, Viewport> viewports) {
        /**
         * Freezes the compiled component and viewport collections.
         * @param nodes renderable nodes
         * @param viewports named viewport slots
         */
        public Compiled { nodes = List.copyOf(nodes); viewports = Map.copyOf(viewports); }
    }

    /** Non-rendering placement of an independently virtualized data grid. */
    public record Viewport(Rect bounds, List<String> permissions) {
        /**
         * Freezes the viewport rectangle and ancestor permission chain.
         * @param bounds resolved logical rectangle
         * @param permissions inherited mandatory permissions
         */
        public Viewport { Objects.requireNonNull(bounds); permissions = List.copyOf(permissions); }
    }

    /**
     * Render and action properties independent of placement. Node validates these when the tree is compiled.
     * @param kind component type
     * @param layer absolute depth layer
     * @param interactionPermission additional action permission
     * @param blockData normal block state
     * @param hoverBlockData hovered block state
     * @param disabledBlockData disabled block state
     * @param thickness block thickness in world units
     * @param text optional text style
     * @param item optional item style
     * @param action configured action
     * @param visibility inherited and local entry visibility conditions
     * @param requirements interaction conditions
     * @param events trusted component event bindings
     * @param viewport independent viewport name, or empty for a renderable leaf
     * @param appearance immutable visual properties
     */
    public record Style(Kind kind, int layer, String interactionPermission, String blockData, String hoverBlockData,
                        String disabledBlockData, double thickness, TextStyle text, ItemStyle item, Action action, List<MenuData.Condition> visibility, List<MenuData.Condition> requirements, MenuEventBindings events, String viewport, DisplayAppearance appearance) {
        /**
         * Freezes condition lists for programmatic definitions.
         * @param kind component type
         * @param layer depth layer
         * @param interactionPermission required action permission
         * @param blockData normal block state
         * @param hoverBlockData hover block state
         * @param disabledBlockData disabled block state
         * @param thickness block thickness
         * @param text optional text style
         * @param item optional item style
         * @param action configured action
         * @param visibility visibility conditions
         * @param requirements interaction conditions
         * @param events trusted component event bindings
         * @param viewport independent viewport name, or empty for an ordinary component
         * @param appearance immutable visual properties
         */
        public Style {
            visibility = List.copyOf(visibility);
            requirements = List.copyOf(requirements);
            Objects.requireNonNull(viewport);
            Objects.requireNonNull(appearance);
            if (viewport.isEmpty()) Objects.requireNonNull(kind);
            else if (kind != null || !viewport.matches("[a-z0-9_]{1,32}") || !visibility.isEmpty() || !requirements.isEmpty())
                throw new IllegalArgumentException("Invalid viewport slot: " + viewport);
        }

        /**
         * Creates a non-rendering viewport marker to place with the normal layout API.
         * @param area main or named data area identifier
         * @return immutable layout marker
         */
        public static Style viewport(String area) {
            if (area == null || area.isEmpty()) throw new IllegalArgumentException("Missing viewport area");
            return new Style(null, 0, "", "", "", "", 0, null, null,
                    new Action(ActionType.NONE, "", ""), List.of(), List.of(), MenuEventBindings.empty(), area, DisplayAppearance.defaults());
        }
    }
}
