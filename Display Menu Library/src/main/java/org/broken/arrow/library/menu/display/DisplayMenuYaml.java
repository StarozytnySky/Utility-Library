package org.broken.arrow.library.menu.display;

import org.broken.arrow.library.menu.core.CanvasGeometry.Rect;
import org.broken.arrow.library.menu.core.LayoutTree.*;
import org.broken.arrow.library.menu.display.DisplayComponentTree.Style;
import org.broken.arrow.library.menu.display.DisplayMenuDefinition.*;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.TextDisplay;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Strict YAML compiler for the initial Display Menu schema. */
public final class DisplayMenuYaml {
    /** Prevents utility instantiation. */
    private DisplayMenuYaml() { }

    /**
     * Loads a file without swallowing syntax errors and compiles the entire definition.
     * @param id menu identifier
     * @param file YAML file
     * @return validated immutable definition
     * @throws IOException if the file cannot be read
     * @throws InvalidConfigurationException if YAML syntax is invalid
     * @throws IllegalArgumentException if the schema is invalid
     */
    public static DisplayMenuDefinition load(String id, File file) throws IOException, InvalidConfigurationException {
        if (file.length() > 1024 * 1024) throw new IllegalArgumentException("Display menu exceeds the YAML file size limit");
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.load(file);
        return compile(id, yaml);
    }

    /**
     * Compiles YAML into a bounded render-independent definition.
     * @param id menu identifier
     * @param root root section
     * @return compiled definition
     */
    public static DisplayMenuDefinition compile(String id, ConfigurationSection root) {
        keys(root, "Enabled", "Permission", "Canvas", "Input", "Components", "Grid", "Max_Entities", "Camera", "Debug", "Require_Client_Detector", "Fallback", "HUD", "Back_Action_Key");
        ConfigurationSection c = section(root, "Canvas");
        keys(c, "Width", "Height", "World_Width", "World_Height", "Distance", "Layer_Step", "View_Range", "Block_Light", "Sky_Light");
        Canvas canvas = new Canvas(integer(c, "Width", 1000), integer(c, "Height", 700),
                number(c, "World_Width", 3.6), number(c, "World_Height", 2.52), number(c, "Distance", 3.5),
                number(c, "Layer_Step", .01), (float) number(c, "View_Range", 1), integer(c, "Block_Light", 15), integer(c, "Sky_Light", 15));
        ConfigurationSection i = section(root, "Input");
        keys(i, "Select", "Close", "Click_Cooldown", "Max_Movement", "Close_On_Damage");
        Input input = new Input(enumeration(i, "Select", Select.class, Select.LEFT_CLICK),
                enumeration(i, "Close", Close.class, Close.SWAP_HAND), integer(i, "Click_Cooldown", 4),
                number(i, "Max_Movement", .35), bool(i, "Close_On_Damage", true));
        List<Node> nodes = tree(section(root, "Components")).compile(canvas.logicalWidth(), canvas.logicalHeight());
        Grid grid = null;
        if (root.contains("Grid")) {
            ConfigurationSection g = section(root, "Grid");
            keys(g, "X", "Y", "Width", "Height", "Columns", "Rows", "Gap", "Navigation", "Template");
            Rect bounds = rect(g);
            int columns = integer(g, "Columns", 1), rows = integer(g, "Rows", 1);
            double gap = number(g, "Gap", 0);
            if (columns < 1 || rows < 1 || (long) columns * rows > 256 || gap < 0)
                throw invalid(g, "Columns/Rows/Gap", "invalid grid dimensions");
            double cellWidth = (bounds.width() - gap * (columns - 1)) / columns;
            double cellHeight = (bounds.height() - gap * (rows - 1)) / rows;
            grid = new Grid(bounds, columns, rows, gap,
                    enumeration(g, "Navigation", GridNavigation.class, GridNavigation.PAGED), tree(section(g, "Template")).compile(cellWidth, cellHeight));
        }
        DisplayCameraDefinition camera = camera(root);
        boolean logOpenResult = false;
        if (root.contains("Debug")) {
            ConfigurationSection debug = section(root, "Debug");
            keys(debug, "Log_Open_Result");
            logOpenResult = bool(debug, "Log_Open_Result", false);
        }
        List<DisplayFallback> fallback = new ArrayList<>();
        if (root.contains("Fallback")) {
            ConfigurationSection settings = section(root, "Fallback");
            keys(settings, "Strategies");
            Object raw = settings.get("Strategies");
            if (!(raw instanceof List<?> list) || list.stream().anyMatch(value -> !(value instanceof String)))
                throw invalid(settings, "Strategies", "expected list of strategy names");
            for (String value : settings.getStringList("Strategies"))
                fallback.add(DisplayFallback.valueOf(value.toUpperCase(Locale.ROOT)));
        }
        DisplayHudDefinition hud = hud(root);
        return new DisplayMenuDefinition(id, bool(root, "Enabled", false), string(root, "Permission", ""), canvas, input,
                nodes, grid, integer(root, "Max_Entities", 128), camera, logOpenResult, bool(root, "Require_Client_Detector", false), fallback, hud, string(root, "Back_Action_Key", ""));
    }

    /**
     * Compiles the optional HUD mask without enabling packet observation by default.
     * @param root root menu configuration
     * @return validated overlay policy
     */
    private static DisplayHudDefinition hud(ConfigurationSection root) {
        if (!root.contains("HUD")) return DisplayHudDefinition.NONE;
        ConfigurationSection settings = section(root, "HUD");
        keys(settings, "Hide_Action_Bar", "Hide_Titles", "Hide_Sidebar", "Hide_Boss_Bars");
        return new DisplayHudDefinition(bool(settings, "Hide_Action_Bar", false), bool(settings, "Hide_Titles", false),
                bool(settings, "Hide_Sidebar", false), bool(settings, "Hide_Boss_Bars", false));
    }

    /**
     * Compiles the optional camera section without silently enabling an experimental scene.
     * @param root root menu configuration
     * @return validated camera settings
     */
    private static DisplayCameraDefinition camera(ConfigurationSection root) {
        if (!root.contains("Camera")) return DisplayCameraDefinition.defaults();
        ConfigurationSection c = section(root, "Camera");
        keys(c, "Mode", "Distance", "Vertical_Offset", "Enclosure_Radius", "Background_Block", "Cursor_Block",
                "Cursor_Size", "Cursor_Speed", "Confirm_With_Jump", "Timeout_Seconds", "Cursor");
        return new DisplayCameraDefinition(enumeration(c, "Mode", DisplayCameraDefinition.Mode.class, DisplayCameraDefinition.Mode.PLAYER_VIEW),
                number(c, "Distance", 2.5), number(c, "Vertical_Offset", 32), number(c, "Enclosure_Radius", 12),
                Material.matchMaterial(string(c, "Background_Block", "BLACK_CONCRETE")),
                Material.matchMaterial(string(c, "Cursor_Block", "WHITE_CONCRETE")), number(c, "Cursor_Size", 8),
                number(c, "Cursor_Speed", .035), bool(c, "Confirm_With_Jump", true), integer(c, "Timeout_Seconds", 120), mouse(c));
    }

    /**
     * Compiles optional mouse settings, preserving the existing keyboard default.
     * @param camera camera section
     * @return validated cursor settings
     */
    private static DisplayMouseDefinition mouse(ConfigurationSection camera) {
        if (!camera.contains("Cursor")) return DisplayMouseDefinition.defaults();
        var c = section(camera, "Cursor");
        keys(c, "Mode", "Sensitivity_X", "Sensitivity_Y", "Invert_X", "Invert_Y", "Recenter", "Pitch_Threshold", "Max_Delta", "Scroll_Pages", "Style", "Text", "Start_X", "Start_Y", "Offset_X", "Offset_Y", "Interpolation_Ticks");
        return new DisplayMouseDefinition(enumeration(c, "Mode", DisplayMouseDefinition.Mode.class, DisplayMouseDefinition.Mode.KEYBOARD),
                number(c, "Sensitivity_X", 10), number(c, "Sensitivity_Y", 10), bool(c, "Invert_X", false), bool(c, "Invert_Y", false),
                bool(c, "Recenter", true), number(c, "Pitch_Threshold", 70), number(c, "Max_Delta", 90), bool(c, "Scroll_Pages", false),
                enumeration(c, "Style", DisplayMouseDefinition.Style.class, DisplayMouseDefinition.Style.BLOCK), string(c, "Text", "<white>+"),
                number(c, "Start_X", .5), number(c, "Start_Y", .5), number(c, "Offset_X", 0), number(c, "Offset_Y", 0),
                integer(c, "Interpolation_Ticks", 0));
    }

    /**
     * Parses a bounded immutable component tree; no layout is evaluated on player ticks.
     * @param parent component section
     * @return declarative tree rooted in absolute canvas coordinates
     */
    private static DisplayComponentTree tree(ConfigurationSection parent) {
        return new DisplayComponentTree(Layout.absolute(), elements(parent, 0, new int[1]));
    }

    /**
     * Recursively parses containers and leaves with the same placement contract.
     * @param parent component section
     * @param depth current nesting depth
     * @param count shared element counter
     * @return immutable enabled elements
     */
    private static List<Element<Style>> elements(ConfigurationSection parent, int depth, int[] count) {
        int size = parent.getKeys(false).size();
        if (depth > 16 || size > 256 || size > 1024 - count[0])
            throw new IllegalArgumentException("Component tree limit exceeded: " + parent.getCurrentPath());
        count[0] += size;
        List<Element<Style>> result = new ArrayList<>();
        for (String id : parent.getKeys(false)) {
            ConfigurationSection n = section(parent, id);
            String type = string(n, "Type", "");
            boolean area = type.equalsIgnoreCase("AREA");
            if (area) keys(n, "Enabled", "Type", "X", "Y", "Width", "Height", "Permission", "Layout", "Components");
            else keys(n, "Enabled", "Type", "X", "Y", "Width", "Height", "Layer", "Permission", "Interaction_Permission", "Block", "Hover_Block", "Disabled_Block", "Thickness", "Text", "Item", "Action_Type", "Action_Key", "Value");
            if (!bool(n, "Enabled", true)) continue;
            Box box = new Box(length(n, "X", new Length(0, false)), length(n, "Y", new Length(0, false)),
                    length(n, "Width", null), length(n, "Height", null));
            String permission = string(n, "Permission", "");
            if (area) {
                Layout layout = n.contains("Layout") ? layout(section(n, "Layout")) : Layout.absolute();
                result.add(new Element<>(id, box, permission, layout, elements(section(n, "Components"), depth + 1, count), null));
            } else {
                Kind kind = enumeration(n, "Type", Kind.class, null);
                result.add(new Element<>(id, box, permission, null, List.of(), style(n, kind)));
            }
        }
        return List.copyOf(result);
    }

    /**
     * Compiles the layout policy for one non-rendering area.
     * @param n layout settings
     * @return immutable layout policy
     */
    private static Layout layout(ConfigurationSection n) {
        keys(n, "Type", "Padding", "Gap", "Columns", "Alignment");
        return new Layout(enumeration(n, "Type", Mode.class, Mode.ABSOLUTE), number(n, "Padding", 0),
                number(n, "Gap", 0), integer(n, "Columns", 1), enumeration(n, "Alignment", Alignment.class, Alignment.START));
    }

    /**
     * Reads a logical dimension or a quoted percentage, rejecting other strings.
     * @param n source section
     * @param key property name
     * @param fallback optional default, or null when required
     * @return validated length
     */
    private static Length length(ConfigurationSection n, String key, Length fallback) {
        Object raw = n.get(key);
        if (raw == null && fallback != null) return fallback;
        try {
            if (raw instanceof Number number) return new Length(number.doubleValue(), false);
            if (raw instanceof String text && text.matches("[0-9]+(\\.[0-9]+)?%"))
                return new Length(Double.parseDouble(text.substring(0, text.length() - 1)), true);
        } catch (IllegalArgumentException ex) { throw invalid(n, key, "invalid layout length"); }
        throw invalid(n, key, "expected logical number or percentage");
    }

    /**
     * Parses render and action properties independently of layout placement.
     * @param n component section
     * @param kind leaf type
     * @return immutable leaf style
     */
    private static Style style(ConfigurationSection n, Kind kind) {
        TextStyle text = null;
        if (kind == Kind.LABEL || kind == Kind.BUTTON) {
            ConfigurationSection t = section(n, "Text");
            keys(t, "Lines", "Scale", "Line_Width", "Background", "Opacity", "Shadow", "See_Through", "Alignment", "Offset_Y");
            Object rawLines = t.get("Lines");
            if (!(rawLines instanceof List<?> lines) || lines.stream().anyMatch(line -> !(line instanceof String))) throw invalid(t, "Lines", "expected list of strings");
            text = new TextStyle(String.join("\n", t.getStringList("Lines")), (float) number(t, "Scale", 2),
                    integer(t, "Line_Width", 200), color(t, "Background", "#00000000"), integer(t, "Opacity", 255),
                    bool(t, "Shadow", true), bool(t, "See_Through", false),
                    enumeration(t, "Alignment", TextDisplay.TextAlignment.class, TextDisplay.TextAlignment.CENTER), number(t, "Offset_Y", 0));
        } else if (n.contains("Text")) throw invalid(n, "Text", "not supported for this component");
        ItemStyle item = null;
        if (kind == Kind.ITEM) {
            ConfigurationSection v = section(n, "Item");
            keys(v, "Material", "From_Entry", "Transform", "Scale", "Yaw", "Pitch", "Roll");
            Material material = Material.matchMaterial(string(v, "Material", "CHEST"));
            item = new ItemStyle(material, bool(v, "From_Entry", false),
                    enumeration(v, "Transform", ItemDisplay.ItemDisplayTransform.class, ItemDisplay.ItemDisplayTransform.FIXED),
                    number(v, "Scale", .8), number(v, "Yaw", 0), number(v, "Pitch", 0), number(v, "Roll", 0));
        } else if (n.contains("Item")) throw invalid(n, "Item", "not supported for this component");
        String block = block(n, "Block", kind == Kind.BUTTON ? "minecraft:gray_concrete" : "");
        String hover = block(n, "Hover_Block", "");
        String disabled = block(n, "Disabled_Block", "");
        if ((kind == Kind.LABEL || kind == Kind.ITEM) && (!block.isBlank() || !hover.isBlank() || !disabled.isBlank()))
            throw invalid(n, "Block", "not supported for this component");
        if (kind != Kind.BUTTON && (!hover.isBlank() || !disabled.isBlank())) throw invalid(n, "Hover_Block", "only buttons have states");
        Action action = new Action(enumeration(n, "Action_Type", ActionType.class, ActionType.NONE),
                string(n, "Action_Key", ""), string(n, "Value", ""));
        return new Style(kind, integer(n, "Layer", 1), string(n, "Interaction_Permission", ""),
                block, hover, disabled, number(n, "Thickness", .003), text, item, action);
    }

    /**
     * @param section source section
     * @return required rectangular bounds
     */
    private static Rect rect(ConfigurationSection section) {
        return new Rect(number(section, "X", 0), number(section, "Y", 0), number(section, "Width", Double.NaN), number(section, "Height", Double.NaN));
    }

    /**
     * @param parent source section
     * @param key child key
     * @return required child section
     */
    private static ConfigurationSection section(ConfigurationSection parent, String key) {
        ConfigurationSection child = parent.getConfigurationSection(key);
        if (child == null) throw invalid(parent, key, "expected configuration section");
        return child;
    }

    /**
     * @param section source section
     * @param names allowed keys
     */
    private static void keys(ConfigurationSection section, String... names) {
        Set<String> allowed = Set.of(names);
        for (String key : section.getKeys(false)) if (!allowed.contains(key)) throw invalid(section, key, "unknown property");
    }

    /**
     * @param section source section
     * @param key property
     * @param fallback default
     * @return strict string
     */
    private static String string(ConfigurationSection section, String key, String fallback) {
        Object value = section.get(key);
        if (value == null) return fallback;
        if (value instanceof String text) return text;
        throw invalid(section, key, "expected string");
    }

    /**
     * @param section source section
     * @param key property
     * @param fallback default
     * @return strict boolean
     */
    private static boolean bool(ConfigurationSection section, String key, boolean fallback) {
        Object value = section.get(key);
        if (value == null) return fallback;
        if (value instanceof Boolean flag) return flag;
        throw invalid(section, key, "expected boolean");
    }

    /**
     * @param section source section
     * @param key property
     * @param fallback default
     * @return finite number
     */
    private static double number(ConfigurationSection section, String key, double fallback) {
        Object value = section.get(key);
        if (value == null) return fallback;
        if (value instanceof Number n && Double.isFinite(n.doubleValue())) return n.doubleValue();
        throw invalid(section, key, "expected finite number");
    }

    /**
     * @param section source section
     * @param key property
     * @param fallback default
     * @return exact integer
     */
    private static int integer(ConfigurationSection section, String key, int fallback) {
        double value = number(section, key, fallback);
        if (value != Math.rint(value) || value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) throw invalid(section, key, "expected integer");
        return (int) value;
    }

    /**
     * Resolves a configuration value to a constant of the requested enum type.
     *
     * @param <E> enum type accepted by this method
     * @param section source section
     * @param key property
     * @param type enum class
     * @param fallback default
     * @return enum value
     * @throws IllegalArgumentException if the configured value is not a valid enum constant
     */
    private static <E extends Enum<E>> E enumeration(ConfigurationSection section, String key, Class<E> type, E fallback) {
        String value = string(section, key, fallback == null ? "" : fallback.name());
        try { return Enum.valueOf(type, value.toUpperCase(Locale.ROOT)); }
        catch (IllegalArgumentException ex) { throw invalid(section, key, "invalid " + type.getSimpleName() + ": " + value); }
    }

    /**
     * @param section source section
     * @param key property
     * @param fallback default
     * @return validated canonical block state
     */
    private static String block(ConfigurationSection section, String key, String fallback) {
        String value = string(section, key, fallback);
        if (value.isBlank()) return "";
        try {
            var data = Bukkit.createBlockData(value.toLowerCase(Locale.ROOT));
            if (data.getMaterial().isAir()) throw new IllegalArgumentException("Air is not a visible block");
            return data.getAsString();
        } catch (IllegalArgumentException ex) { throw invalid(section, key, "invalid block data: " + value); }
    }

    /**
     * @param section source section
     * @param key property
     * @param fallback default
     * @return ARGB color
     */
    private static int color(ConfigurationSection section, String key, String fallback) {
        String value = string(section, key, fallback);
        if (!value.matches("#[0-9a-fA-F]{8}")) throw invalid(section, key, "expected #AARRGGBB");
        return (int) Long.parseLong(value.substring(1), 16);
    }

    /**
     * @param section source section
     * @param key property
     * @param reason problem
     * @return contextual exception
     */
    private static IllegalArgumentException invalid(ConfigurationSection section, String key, String reason) {
        return new IllegalArgumentException(section.getCurrentPath() + "." + key + ": " + reason);
    }
}
