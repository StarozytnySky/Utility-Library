package org.broken.arrow.library.menu.display;

import org.broken.arrow.library.menu.core.CanvasGeometry.Rect;
import org.broken.arrow.library.menu.core.LayoutTree;
import org.broken.arrow.library.menu.core.MenuData;
import org.broken.arrow.library.menu.core.MenuEventBindings;
import org.broken.arrow.library.menu.core.LayoutTree.Element;
import org.broken.arrow.library.menu.core.LayoutTree.Layout;
import org.broken.arrow.library.menu.display.DisplayMenuDefinition.*;

import java.util.ArrayList;
import java.util.List;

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
     * Resolves the tree to the existing renderer's immutable component definitions.
     * @param width available logical width
     * @param height available logical height
     * @return validated leaf definitions with absolute rectangles and stable paths
     */
    public List<Node> compile(double width, double height) {
        List<Node> result = new ArrayList<>();
        for (var leaf : LayoutTree.compile(new Rect(0, 0, width, height), layout, elements)) {
            Style style = leaf.value();
            result.add(new Node(leaf.id(), style.kind(), leaf.bounds(), style.layer(), leaf.permissions(),
                    style.interactionPermission(), style.blockData(), style.hoverBlockData(), style.disabledBlockData(),
                    style.thickness(), style.text(), style.item(), style.action(), style.visibility(), style.requirements(), style.events(), leaf.transform()));
        }
        return List.copyOf(result);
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
     */
    public record Style(Kind kind, int layer, String interactionPermission, String blockData, String hoverBlockData,
                        String disabledBlockData, double thickness, TextStyle text, ItemStyle item, Action action, List<MenuData.Condition> visibility, List<MenuData.Condition> requirements, MenuEventBindings events) {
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
         */
        public Style { visibility = List.copyOf(visibility); requirements = List.copyOf(requirements); }
    }
}
