package org.broken.arrow.library.menu.display;

import org.broken.arrow.library.menu.core.MenuMotion;
import org.broken.arrow.library.menu.core.CanvasGeometry.Rect;
import org.broken.arrow.library.menu.core.MenuData;
import org.broken.arrow.library.menu.core.PlaneTransform;
import org.broken.arrow.library.menu.core.MenuEventBindings;
import org.broken.arrow.library.menu.core.MenuViewEvent.Type;
import org.broken.arrow.library.menu.core.MenuVariables;
import org.broken.arrow.library.menu.core.MenuRefreshPolicy;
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
import java.util.Map;
import java.util.LinkedHashMap;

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
        return load(id, file, new DisplaySchemaRegistry());
    }

    /**
     * Loads a menu using the owner's registered load-time schema extensions.
     * @param id menu identifier
     * @param file YAML file
     * @param schema owner-scoped extension registry
     * @return compiled definition
     * @throws IOException if the file cannot be read
     * @throws InvalidConfigurationException if YAML syntax is invalid
     */
    public static DisplayMenuDefinition load(String id, File file, DisplaySchemaRegistry schema) throws IOException, InvalidConfigurationException {
        if (file.length() > 1024 * 1024) throw new IllegalArgumentException("Display menu exceeds the YAML file size limit");
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.load(file);
        return compile(id, yaml, schema);
    }

    /**
     * Compiles YAML into a bounded render-independent definition.
     * @param id menu identifier
     * @param root root section
     * @return compiled definition
     */
    public static DisplayMenuDefinition compile(String id, ConfigurationSection root) {
        return compile(id, root, new DisplaySchemaRegistry());
    }

    /**
     * Compiles the built-in schema and trusted owner-registered extensions into immutable nodes.
     * @param id menu identifier
     * @param root source configuration
     * @param schema owner-scoped extension registry
     * @return validated compiled definition
     */
    public static DisplayMenuDefinition compile(String id, ConfigurationSection root, DisplaySchemaRegistry schema) {
        java.util.Objects.requireNonNull(schema);
        keys(root, "Enabled", "Permission", "Canvas", "Input", "Components", "Grid", "Max_Entities", "Camera", "Debug", "Require_Client_Detector", "Fallback", "HUD", "Back_Action_Key", "Data", "Templates", "Data_Areas", "Variables", "Update", "Async_Provider", "Events", "Bindings", "Themes", "Theme", "Styles", "Max_Animated_Entities");
        root = expandTemplates(root, schema);
        ConfigurationSection c = section(root, "Canvas");
        keys(c, "Width", "Height", "World_Width", "World_Height", "Distance", "Layer_Step", "View_Range", "Block_Light", "Sky_Light");
        Canvas canvas = new Canvas(integer(c, "Width", 1000), integer(c, "Height", 700),
                number(c, "World_Width", 3.6), number(c, "World_Height", 2.52), number(c, "Distance", 3.5),
                number(c, "Layer_Step", .01), (float) number(c, "View_Range", 1), integer(c, "Block_Light", 15), integer(c, "Sky_Light", 15));
        ConfigurationSection i = section(root, "Input");
        keys(i, "Select", "Close", "Click_Cooldown", "Max_Movement", "Close_On_Damage", "Scroll_Mode");
        Input input = new Input(enumeration(i, "Select", Select.class, Select.LEFT_CLICK),
                enumeration(i, "Close", Close.class, Close.SWAP_HAND), integer(i, "Click_Cooldown", 4),
                number(i, "Max_Movement", .35), bool(i, "Close_On_Damage", true), enumeration(i, "Scroll_Mode", ScrollMode.class, ScrollMode.PAGE));
        var compiled = tree(section(root, "Components")).compileLayout(canvas.logicalWidth(), canvas.logicalHeight());
        List<Node> nodes = compiled.nodes();
        Map<String, DisplayComponentTree.Viewport> slots = new LinkedHashMap<>(compiled.viewports());
        var mainSlot = slots.remove("main");
        String permission = string(root, "Permission", "");
        if (mainSlot != null && (!root.contains("Grid") || mainSlot.permissions().stream().anyMatch(required -> !required.equals(permission))))
            throw invalid(root, "Grid", "main viewport requires a Grid and may only inherit the root menu permission");
        Grid grid = root.contains("Grid") ? grid(section(root, "Grid"), mainSlot) : null;
        Map<String, Area> areas = new LinkedHashMap<>();
        if (root.contains("Data_Areas")) {
            ConfigurationSection definitions = section(root, "Data_Areas");
            if (definitions.getKeys(false).size() > 8) throw invalid(root, "Data_Areas", "too many areas");
            for (String key : definitions.getKeys(false)) {
                ConfigurationSection area = section(definitions, key);
                keys(area, "Grid", "Data", "Permission", "Update");
                var slot = slots.remove(key);
                List<String> permissions = new ArrayList<>(slot == null ? List.of() : slot.permissions());
                String own = string(area, "Permission", "");
                if (!own.isEmpty() && !permissions.contains(own)) permissions.add(own);
                areas.put(key, new Area(grid(section(area, "Grid"), slot), data(area), permissions, area.contains("Update") ? refreshPolicy(area) : null));
            }
        }
        if (!slots.isEmpty()) throw invalid(root, "Components", "undefined viewport data areas: " + slots.keySet());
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
                nodes, grid, integer(root, "Max_Entities", 128), integer(root, "Max_Animated_Entities", 24), camera, logOpenResult, bool(root, "Require_Client_Detector", false), fallback, hud, string(root, "Back_Action_Key", ""), data(root), areas, variables(root), refreshPolicy(root), string(root, "Async_Provider", ""), events(root, false), bindings(root));
    }

    /**
     * Compiles named plain-text bindings for localization or optional external placeholders.
     * @param root menu configuration
     * @return immutable provider declarations
     */
    private static Map<String, DisplayTextBinding> bindings(ConfigurationSection root) {
        if (!root.contains("Bindings")) return Map.of();
        ConfigurationSection section = section(root, "Bindings");
        Map<String, DisplayTextBinding> result = new LinkedHashMap<>();
        for (String key : section.getKeys(false)) {
            ConfigurationSection binding = section(section, key);
            keys(binding, "Provider", "Value", "Fallback");
            result.put(key, new DisplayTextBinding(string(binding, "Provider", ""), string(binding, "Value", ""), string(binding, "Fallback", "")));
        }
        return Map.copyOf(result);
    }

    /**
     * Compiles bounded initial view-local scalar variables.
     * @param root root menu configuration
     * @return immutable declarations
     */
    private static MenuVariables variables(ConfigurationSection root) {
        if (!root.contains("Variables")) return MenuVariables.empty();
        ConfigurationSection section = section(root, "Variables");
        Map<String, Object> values = new LinkedHashMap<>();
        for (String key : section.getKeys(false)) {
            if (DisplayMenuDefinition.ASYNC_STATE.equals(key)) throw invalid(section, key, "runtime-owned variable");
            values.put(key, MenuData.scalar(section.get(key)));
        }
        return new MenuVariables(values);
    }

    /**
     * Compiles a bounded automatic provider refresh policy.
     * @param root root menu configuration
     * @return refresh policy
     */
    private static MenuRefreshPolicy refreshPolicy(ConfigurationSection root) {
        if (!root.contains("Update")) return MenuRefreshPolicy.manual();
        ConfigurationSection section = section(root, "Update");
        keys(section, "Mode", "Interval_Ticks");
        return new MenuRefreshPolicy(enumeration(section, "Mode", MenuRefreshPolicy.Mode.class, MenuRefreshPolicy.Mode.MANUAL),
                integer(section, "Interval_Ticks", 20));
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
        return new DisplayComponentTree(Layout.absolute(), elements(parent, 0, new int[1], List.of()));
    }

    /**
     * Recursively parses containers and leaves with the same placement contract.
     * @param parent component section
     * @param depth current nesting depth
     * @param count shared element counter
     * @param inherited ancestor visibility conditions
     * @return immutable enabled elements
     */
    private static List<Element<Style>> elements(ConfigurationSection parent, int depth, int[] count, List<MenuData.Condition> inherited) {
        int size = parent.getKeys(false).size();
        if (depth > 16 || size > 256 || size > 1024 - count[0])
            throw new IllegalArgumentException("Component tree limit exceeded: " + parent.getCurrentPath());
        count[0] += size;
        List<Element<Style>> result = new ArrayList<>();
        for (String id : parent.getKeys(false)) {
            ConfigurationSection n = section(parent, id);
            String type = string(n, "Type", "");
            boolean area = type.equalsIgnoreCase("AREA");
            boolean viewport = type.equalsIgnoreCase("VIEWPORT");
            if (viewport) keys(n, "Enabled", "Type", "Area", "X", "Y", "Width", "Height", "Permission", "Margin", "Anchor_X", "Anchor_Y", "Weight", "Min_Width", "Max_Width", "Min_Height", "Max_Height");
            else if (area) keys(n, "Enabled", "Type", "X", "Y", "Width", "Height", "Permission", "Layout", "Components", "Margin", "Anchor_X", "Anchor_Y", "Weight", "Min_Width", "Max_Width", "Min_Height", "Max_Height", "Transform", "Visibility");
            else keys(n, "Enabled", "Type", "X", "Y", "Width", "Height", "Layer", "Permission", "Interaction_Permission", "Block", "Hover_Block", "Disabled_Block", "Thickness", "Text", "Item", "Action_Type", "Action_Key", "Value", "Actions", "Area", "Visibility", "Requirements", "Margin", "Anchor_X", "Anchor_Y", "Weight", "Min_Width", "Max_Width", "Min_Height", "Max_Height", "Transform", "Events", "Display", "States", "Selected_When", "Loading_When", "Motion", "Press_Ticks");
            if (!bool(n, "Enabled", true)) continue;
            Box box = new Box(length(n, "X", new Length(0, false)), length(n, "Y", new Length(0, false)),
                    length(n, "Width", null), length(n, "Height", null), number(n, "Margin", 0),
                    enumeration(n, "Anchor_X", Alignment.class, Alignment.START), enumeration(n, "Anchor_Y", Alignment.class, Alignment.START), number(n, "Weight", 1),
                    optionalLength(n, "Min_Width"), optionalLength(n, "Max_Width"), optionalLength(n, "Min_Height"), optionalLength(n, "Max_Height"), transform(n));
            var visibility = new ArrayList<>(inherited);
            visibility.addAll(conditions(n, "Visibility"));
            if (visibility.size() > 64) throw invalid(n, "Visibility", "too many inherited conditions");
            String permission = string(n, "Permission", "");
            if (viewport) {
                if (!visibility.isEmpty()) throw invalid(n, "Visibility", "viewport slots require a static parent layout");
                result.add(new Element<>(id, box, permission, null, List.of(), Style.viewport(string(n, "Area", ""))));
            } else if (area) {
                Layout layout = n.contains("Layout") ? layout(section(n, "Layout")) : Layout.absolute();
                result.add(new Element<>(id, box, permission, layout, elements(section(n, "Components"), depth + 1, count, visibility), null));
            } else {
                Kind kind = enumeration(n, "Type", Kind.class, null);
                result.add(new Element<>(id, box, permission, null, List.of(), style(n, kind, visibility)));
            }
        }
        return List.copyOf(result);
    }

    /**
     * Compiles the post-layout local scale, pivot, rotation and translation.
     * @param node component or area configuration
     * @return immutable local transform
     */
    private static PlaneTransform.Local transform(ConfigurationSection node) {
        if (!node.contains("Transform")) return PlaneTransform.Local.identity();
        ConfigurationSection settings = section(node, "Transform");
        keys(settings, "Scale", "Rotation", "Pivot_X", "Pivot_Y", "Offset_X", "Offset_Y");
        return new PlaneTransform.Local(number(settings, "Scale", 1), number(settings, "Rotation", 0),
                number(settings, "Pivot_X", .5), number(settings, "Pivot_Y", .5), number(settings, "Offset_X", 0), number(settings, "Offset_Y", 0));
    }

    /**
     * Reads an optional size constraint, leaving undeclared constraints unbounded.
     * @param node component configuration
     * @param key size property
     * @return configured length, or null when absent
     */
    private static Length optionalLength(ConfigurationSection node, String key) {
        return node.contains(key) ? length(node, key, null) : null;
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
     * @param visibility inherited and local visibility conditions
     * @return immutable leaf style
     */
    private static Style style(ConfigurationSection n, Kind kind, List<MenuData.Condition> visibility) {
        TextStyle text = null;
        if (kind == Kind.LABEL || kind == Kind.BUTTON) {
            text = textStyle(section(n, "Text"), null);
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
        Action action = action(n);
        return new Style(kind, integer(n, "Layer", 1), string(n, "Interaction_Permission", ""),
                block, hover, disabled, number(n, "Thickness", .003), text, item, action, visibility, conditions(n, "Requirements"), events(n, true), "", appearance(n, text));
    }

    /**
     * Parses a text style or a partial state override using the same validation rules.
     * @param t text properties
     * @param base inherited text style, or null for a full declaration
     * @return validated complete text style
     */
    private static TextStyle textStyle(ConfigurationSection t, TextStyle base) {
        keys(t, "Lines", "Scale", "Line_Width", "Background", "Opacity", "Shadow", "See_Through", "Alignment", "Offset_Y");
        String text = base == null ? "" : base.text();
        if (base == null || t.contains("Lines")) {
            Object rawLines = t.get("Lines");
            if (!(rawLines instanceof List<?> lines) || lines.stream().anyMatch(line -> !(line instanceof String))) throw invalid(t, "Lines", "expected list of strings");
            text = String.join("\n", t.getStringList("Lines"));
        }
        return new TextStyle(text, (float) number(t, "Scale", base == null ? 2 : base.scale()),
                integer(t, "Line_Width", base == null ? 200 : base.lineWidth()),
                t.contains("Background") ? color(t, "Background", "#00000000") : base == null ? 0 : base.backgroundArgb(),
                integer(t, "Opacity", base == null ? 255 : base.opacity()),
                bool(t, "Shadow", base == null || base.shadow()), bool(t, "See_Through", base != null && base.seeThrough()),
                enumeration(t, "Alignment", TextDisplay.TextAlignment.class, base == null ? TextDisplay.TextAlignment.CENTER : base.alignment()),
                number(t, "Offset_Y", base == null ? 0 : base.offsetY()));
    }

    /**
     * Compiles visual-only properties and state variants, independently from permission and action settings.
     * @param n component declaration
     * @param text base text style, if present
     * @return immutable appearance descriptor
     */
    private static DisplayAppearance appearance(ConfigurationSection n, TextStyle text) {
        var nativeStyle = DisplayAppearance.Native.defaults();
        if (n.contains("Display")) {
            var d = section(n, "Display");
            keys(d, "Lighting", "Block_Light", "Sky_Light", "View_Range", "Billboard", "Shadow_Radius", "Shadow_Strength", "Cull_Width", "Cull_Height", "Glowing", "Glow_Color");
            Integer rgb = null;
            if (d.contains("Glow_Color")) {
                String value = string(d, "Glow_Color", "");
                if (!value.matches("#[0-9a-fA-F]{6}")) throw invalid(d, "Glow_Color", "expected #RRGGBB");
                rgb = Integer.parseInt(value.substring(1), 16);
            }
            nativeStyle = new DisplayAppearance.Native(enumeration(d, "Lighting", DisplayAppearance.Lighting.class, DisplayAppearance.Lighting.CANVAS),
                    integer(d, "Block_Light", 15), integer(d, "Sky_Light", 15), d.contains("View_Range") ? (float) number(d, "View_Range", 1) : null,
                    enumeration(d, "Billboard", DisplayAppearance.Billboard.class, DisplayAppearance.Billboard.FIXED),
                    (float) number(d, "Shadow_Radius", 0), (float) number(d, "Shadow_Strength", 1),
                    (float) number(d, "Cull_Width", 0), (float) number(d, "Cull_Height", 0), bool(d, "Glowing", false), rgb);
        }
        Map<DisplayAppearance.State, DisplayAppearance.Variant> states = new LinkedHashMap<>();
        if (n.contains("States")) {
            var group = section(n, "States");
            keys(group, "HOVER", "PRESSED", "DISABLED", "SELECTED", "LOADING");
            for (var state : DisplayAppearance.State.values()) if (group.contains(state.name())) {
                var v = section(group, state.name());
                keys(v, "Block", "Text");
                if (v.contains("Text") && text == null) throw invalid(v, "Text", "component has no text primitive");
                states.put(state, new DisplayAppearance.Variant(block(v, "Block", ""), v.contains("Text") ? textStyle(section(v, "Text"), text) : null));
            }
        }
        MenuMotion motion = null;
        if (n.contains("Motion")) {
            var m = section(n, "Motion");
            keys(m, "Enabled", "Preset", "Period_Ticks", "Update_Ticks", "Amplitude", "Loop", "Keyframes");
            if (bool(m, "Enabled", true)) {
                var preset = enumeration(m, "Preset", MenuMotion.Preset.class, null);
                motion = new MenuMotion(preset, integer(m, "Period_Ticks", 80), integer(m, "Update_Ticks", 4),
                        number(m, "Amplitude", switch (preset) { case SPIN -> 360; case PULSE -> .15; case FLOAT -> 8; case KEYFRAME -> 0; }), bool(m, "Loop", true), keyframes(m));
            }
        }
        return new DisplayAppearance(nativeStyle, states, conditions(n, "Selected_When"), conditions(n, "Loading_When"), motion, integer(n, "Press_Ticks", 3));
    }

    /**
     * Reads ordered named keyframes with explicit ticks and bounded model poses.
     * @param motion motion settings
     * @return immutable timeline, or an empty list for a preset
     */
    private static List<MenuMotion.Keyframe> keyframes(ConfigurationSection motion) {
        if (!motion.contains("Keyframes")) return List.of();
        var group = section(motion, "Keyframes");
        if (group.getKeys(false).size() > 32) throw invalid(group, "Keyframes", "too many keyframes");
        List<MenuMotion.Keyframe> frames = new ArrayList<>();
        for (String id : group.getKeys(false)) {
            var frame = section(group, id);
            keys(frame, "Tick", "Scale", "Offset_Y", "Yaw", "Easing");
            frames.add(new MenuMotion.Keyframe(integer(frame, "Tick", -1),
                    new MenuMotion.Pose(number(frame, "Scale", 1), number(frame, "Offset_Y", 0), number(frame, "Yaw", 0)),
                    enumeration(frame, "Easing", MenuMotion.Easing.class, MenuMotion.Easing.LINEAR)));
        }
        return List.copyOf(frames);
    }

    /**
     * Compiles a bounded repeating viewport, independently of other data areas.
     * @param g grid section
     * @param slot optional placement resolved from the root component tree
     * @return compiled grid
     */
    private static Grid grid(ConfigurationSection g, DisplayComponentTree.Viewport slot) {
        keys(g, "X", "Y", "Width", "Height", "Columns", "Rows", "Gap", "Navigation", "Template", "Scrollbar", "Scroll_Interpolation_Ticks");
        if (slot != null && List.of("X", "Y", "Width", "Height").stream().anyMatch(g::contains))
            throw invalid(g, "Grid", "geometry is already defined by its viewport slot");
        Rect bounds = slot == null ? rect(g) : slot.bounds();
        int columns = integer(g, "Columns", 1), rows = integer(g, "Rows", 1);
        double gap = number(g, "Gap", 0);
        if (columns < 1 || rows < 1 || (long) columns * rows > 256 || gap < 0)
            throw invalid(g, "Columns/Rows/Gap", "invalid grid dimensions");
        GridNavigation navigation = enumeration(g, "Navigation", GridNavigation.class, GridNavigation.PAGED);
        Scrollbar scrollbar = null;
        if (g.contains("Scrollbar")) {
            ConfigurationSection bar = section(g, "Scrollbar");
            keys(bar, "Enabled", "Size", "Gap", "Min_Thumb", "Track", "Thumb", "Layer");
            if (bool(bar, "Enabled", true)) scrollbar = new Scrollbar(number(bar, "Size", 8), number(bar, "Gap", 4),
                    number(bar, "Min_Thumb", 12), block(bar, "Track", "minecraft:black_concrete"),
                    block(bar, "Thumb", "minecraft:light_blue_concrete"), integer(bar, "Layer", 3));
        }
        Rect content = Grid.contentBounds(bounds, navigation, scrollbar);
        double cellWidth = (content.width() - gap * (columns - 1)) / columns;
        double cellHeight = (content.height() - gap * (rows - 1)) / rows;
        return new Grid(bounds, columns, rows, gap, navigation, tree(section(g, "Template")).compile(cellWidth, cellHeight), scrollbar, integer(g, "Scroll_Interpolation_Ticks", 0));
    }

    /**
     * Compiles the trusted source and named typed data views.
     * @param root root section
     * @return validated data policy
     */
    private static Data data(ConfigurationSection root) {
        if (!root.contains("Data")) return Data.empty();
        ConfigurationSection data = section(root, "Data");
        keys(data, "Provider", "Default_View", "Views");
        Map<String, MenuData.View> views = new LinkedHashMap<>();
        if (data.contains("Views")) {
            ConfigurationSection definitions = section(data, "Views");
            for (String id : definitions.getKeys(false)) {
                ConfigurationSection view = section(definitions, id);
                keys(view, "Filters", "Sort_Field", "Order");
                views.put(id, new MenuData.View(conditions(view, "Filters"), string(view, "Sort_Field", ""),
                        enumeration(view, "Order", MenuData.Order.class, MenuData.Order.ASC)));
            }
        }
        return new Data(string(data, "Provider", ""), string(data, "Default_View", ""), views);
    }

    /**
     * Compiles an AND group of typed conditions without expression evaluation.
     * @param parent parent section
     * @param key group property
     * @return immutable conditions
     */
    private static List<MenuData.Condition> conditions(ConfigurationSection parent, String key) {
        if (!parent.contains(key)) return List.of();
        ConfigurationSection group = section(parent, key);
        if (group.getKeys(false).size() > 32) throw invalid(parent, key, "too many conditions");
        List<MenuData.Condition> result = new ArrayList<>();
        for (String id : group.getKeys(false)) {
            ConfigurationSection rule = section(group, id);
            keys(rule, "Field", "Operator", "Value");
            result.add(new MenuData.Condition(string(rule, "Field", ""), enumeration(rule, "Operator", MenuData.Operator.class, MenuData.Operator.EQ), rule.get("Value")));
        }
        return List.copyOf(result);
    }

    /**
     * Compiles declarative notification callbacks without accepting arbitrary commands or scripts.
     * @param root view or leaf component
     * @param component whether only component-scoped events are allowed
     * @return immutable ordered bindings
     */
    private static MenuEventBindings events(ConfigurationSection root, boolean component) {
        if (!root.contains("Events")) return MenuEventBindings.empty();
        ConfigurationSection section = section(root, "Events");
        Map<Type, List<String>> result = new LinkedHashMap<>();
        for (String key : section.getKeys(false)) {
            Type type = switch (key) {
                case "On_Open" -> Type.OPEN;
                case "On_Close" -> Type.CLOSE;
                case "On_Hover" -> Type.HOVER_ENTER;
                case "On_Hover_Exit" -> Type.HOVER_EXIT;
                case "On_Click" -> Type.CLICK;
                case "On_Deny" -> Type.DENIED;
                case "On_Page_Change" -> Type.PAGE_CHANGED;
                case "On_View_Change" -> Type.DATA_VIEW_CHANGED;
                case "On_Value_Change" -> Type.VARIABLES_CHANGED;
                case "On_Refresh" -> Type.DATA_REFRESHED;
                case "On_Refresh_Failed" -> Type.DATA_REFRESH_FAILED;
                default -> throw invalid(section, key, "unknown event");
            };
            if (component && type != Type.CLICK && type != Type.DENIED && type != Type.HOVER_ENTER && type != Type.HOVER_EXIT)
                throw invalid(section, key, "not a component event");
            Object raw = section.get(key);
            if (!(raw instanceof List<?> list) || list.stream().anyMatch(value -> !(value instanceof String)))
                throw invalid(section, key, "expected list of registered event callback keys");
            result.put(type, section.getStringList(key));
        }
        return new MenuEventBindings(result);
    }

    /**
     * Compiles a single action or an ordered named sequence.
     * @param node component section
     * @return validated action descriptor
     */
    private static Action action(ConfigurationSection node) {
        if (!node.contains("Actions")) return singleAction(node);
        if (node.contains("Action_Type") || node.contains("Action_Key") || node.contains("Value") || node.contains("Area"))
            throw invalid(node, "Actions", "cannot combine single action and sequence");
        ConfigurationSection sequence = section(node, "Actions");
        List<Action> steps = new ArrayList<>();
        for (String id : sequence.getKeys(false)) {
            ConfigurationSection step = section(sequence, id);
            keys(step, "Action_Type", "Action_Key", "Value", "Area");
            steps.add(singleAction(step));
        }
        return new Action(ActionType.SEQUENCE, "", "", steps);
    }

    /**
     * Compiles one trusted action descriptor.
     * @param source action section
     * @return single action
     */
    private static Action singleAction(ConfigurationSection source) {
        return new Action(enumeration(source, "Action_Type", ActionType.class, ActionType.NONE),
                string(source, "Action_Key", ""), string(source, "Value", ""), List.of(), string(source, "Area", ""));
    }

    /**
     * Resolves named component templates on a detached configuration copy before strict compilation.
     * @param root source configuration
     * @param schema owner-scoped extension registry
     * @return expanded configuration
     */
    private static ConfigurationSection expandTemplates(ConfigurationSection root, DisplaySchemaRegistry schema) {
        ConfigurationSection templates = root.contains("Templates") ? section(root, "Templates") : null;
        if (templates != null && templates.getKeys(false).size() > 128) throw invalid(root, "Templates", "too many templates");
        YamlConfiguration copy = new YamlConfiguration();
        int[] count = {0};
        for (String key : root.getKeys(false)) {
            if (List.of("Templates", "Themes", "Theme", "Styles").contains(key)) continue;
            Object raw = root.get(key);
            write(copy, key, raw instanceof ConfigurationSection child ? expand(child, templates, schema, 0, count) : raw);
        }
        applyStyles(root, copy, templates, schema, count);
        return copy;
    }

    /**
     * Applies theme defaults and named visual styles after template expansion; explicit component values win.
     * @param source original configuration containing style definitions
     * @param copy expanded configuration
     * @param templates named component templates
     * @param schema trusted schema registry
     * @param count shared compilation budget
     */
    private static void applyStyles(ConfigurationSection source, ConfigurationSection copy, ConfigurationSection templates, DisplaySchemaRegistry schema, int[] count) {
        Map<String, Map<String, Object>> defaults = new LinkedHashMap<>();
        Map<String, Map<String, Object>> styles = new LinkedHashMap<>();
        if (source.contains("Theme")) {
            var theme = section(section(source, "Themes"), string(source, "Theme", ""));
            keys(theme, "Defaults", "Styles");
            if (theme.contains("Defaults")) readStyles(section(theme, "Defaults"), defaults, templates, schema, count);
            if (theme.contains("Styles")) readStyles(section(theme, "Styles"), styles, templates, schema, count);
        }
        if (source.contains("Styles")) readStyles(section(source, "Styles"), styles, templates, schema, count);
        Map<String, Map<String, Object>> compiled = new LinkedHashMap<>();
        for (String name : styles.keySet()) resolveStyle(name, styles, compiled, new java.util.HashSet<>());
        for (String kind : defaults.keySet()) {
            Kind.valueOf(kind);
            validateVisual(defaults.get(kind), false);
        }
        styleTree(section(copy, "Components"), defaults, compiled, count, 0);
        if (copy.contains("Grid")) styleTree(section(section(copy, "Grid"), "Template"), defaults, compiled, count, 0);
        if (copy.contains("Data_Areas")) {
            var areas = section(copy, "Data_Areas");
            for (String id : areas.getKeys(false)) styleTree(section(section(section(areas, id), "Grid"), "Template"), defaults, compiled, count, 0);
        }
    }

    /**
     * Reads bounded named style declarations, merging local overrides into the selected theme.
     * @param group style declarations
     * @param target accumulated style maps
     * @param templates component templates
     * @param schema trusted extensions
     * @param count compilation budget
     */
    @SuppressWarnings("unchecked")
    private static void readStyles(ConfigurationSection group, Map<String, Map<String, Object>> target, ConfigurationSection templates, DisplaySchemaRegistry schema, int[] count) {
        if (group.getKeys(false).size() > 128) throw invalid(group, "Styles", "too many styles");
        for (String name : group.getKeys(false)) {
            if (!name.matches("[A-Za-z0-9_-]{1,64}")) throw invalid(group, name, "invalid style identifier");
            var value = expand(section(group, name), templates, schema, 0, count);
            validateVisual(value, true);
            target.put(name, (Map<String, Object>) merge(target.get(name), value));
        }
        if (target.size() > 128) throw invalid(group, "Styles", "too many combined styles");
    }

    /**
     * Restricts reusable appearance declarations to visual properties, never actions or permissions.
     * @param properties expanded properties
     * @param inheritance whether an Extends key is allowed
     */
    private static void validateVisual(Map<String, Object> properties, boolean inheritance) {
        for (String key : properties.keySet()) if (!List.of("Block", "Hover_Block", "Disabled_Block", "Thickness", "Text", "Item", "Display", "States", "Motion", "Press_Ticks").contains(key)
                && !(inheritance && key.equals("Extends"))) throw new IllegalArgumentException("Non-visual style property: " + key);
    }

    /**
     * Resolves a style inheritance chain and rejects missing names and cycles.
     * @param name style identifier
     * @param styles original declarations
     * @param compiled completed styles
     * @param visiting current inheritance chain
     * @return flattened visual properties
     */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> resolveStyle(String name, Map<String, Map<String, Object>> styles, Map<String, Map<String, Object>> compiled, java.util.Set<String> visiting) {
        if (compiled.containsKey(name)) return compiled.get(name);
        if (!visiting.add(name) || visiting.size() > 16 || !styles.containsKey(name)) throw new IllegalArgumentException("Invalid or cyclic visual style: " + name);
        Map<String, Object> own = new LinkedHashMap<>(styles.get(name));
        Object parent = own.remove("Extends");
        Map<String, Object> result = own;
        if (parent != null) {
            if (!(parent instanceof String parentName)) throw new IllegalArgumentException("Extends requires a style name");
            result = (Map<String, Object>) merge(resolveStyle(parentName, styles, compiled, visiting), own);
        }
        visiting.remove(name);
        compiled.put(name, result);
        return result;
    }

    /**
     * Resolves visual inheritance only within component trees, never arbitrary configuration sections.
     * @param tree component group
     * @param defaults selected theme defaults by component kind
     * @param styles flattened reusable styles
     * @param count shared expansion counter
     * @param depth component nesting depth
     */
    @SuppressWarnings("unchecked")
    private static void styleTree(ConfigurationSection tree, Map<String, Map<String, Object>> defaults, Map<String, Map<String, Object>> styles, int[] count, int depth) {
        if (depth > 16) throw invalid(tree, "Components", "style tree depth exceeded");
        for (String id : List.copyOf(tree.getKeys(false))) {
            var node = section(tree, id);
            String kind = string(node, "Type", "").toUpperCase(Locale.ROOT);
            if (kind.equals("AREA")) {
                if (bool(node, "Enabled", true)) styleTree(section(node, "Components"), defaults, styles, count, depth + 1);
                continue;
            }
            if (kind.equals("VIEWPORT")) continue;
            var base = defaults.getOrDefault(kind, Map.of());
            String named = string(node, "Use_Style", "");
            if (!named.isEmpty() && !styles.containsKey(named)) throw invalid(node, "Use_Style", "unknown visual style");
            if (base.isEmpty() && named.isEmpty() && !node.contains("Use_Style")) continue;
            var own = new LinkedHashMap<String, Object>();
            for (String key : node.getKeys(false)) if (!key.equals("Use_Style")) {
                Object raw = node.get(key);
                own.put(key, raw instanceof ConfigurationSection child ? expand(child, null, new DisplaySchemaRegistry(), 0, count) : raw);
            }
            Object combined = merge(merge(base, styles.getOrDefault(named, Map.of())), own);
            countExpanded(combined, count, depth);
            for (String key : List.copyOf(node.getKeys(false))) node.set(key, null);
            ((Map<String, Object>) combined).forEach((key, value) -> write(node, key, value));
        }
    }

    /**
     * Expands nested sections and Use_Template references, with bounded recursion and expansion.
     * @param source source section
     * @param templates named templates, or null
     * @param schema owner-scoped extension registry
     * @param depth expansion depth
     * @param count shared expansion counter
     * @return independent map suitable for YAML compilation
     */
    private static Map<String, Object> expand(ConfigurationSection source, ConfigurationSection templates, DisplaySchemaRegistry schema, int depth, int[] count) {
        if (depth > 48 || ++count[0] > 8192) throw invalid(source, "Use_Template", "template expansion limit or cycle");
        Map<String, Object> result = new LinkedHashMap<>();
        if (source.contains("Use_Template")) {
            String name = string(source, "Use_Template", "");
            if (!name.matches("[A-Za-z0-9_-]{1,64}")) throw invalid(source, "Use_Template", "invalid template name");
            if (templates == null) throw invalid(source, "Use_Template", "no templates defined");
            result.putAll(expand(section(templates, name), templates, schema, depth + 1, count));
        }
        boolean extended = source.contains("Use_Extension");
        if (extended) {
            Map<String, Object> parameters = new LinkedHashMap<>();
            if (source.contains("Parameters")) {
                ConfigurationSection args = section(source, "Parameters");
                for (String name : args.getKeys(false)) parameters.put(name, MenuData.scalar(args.get(name)));
            }
            Map<String, Object> properties = schema.expand(string(source, "Use_Extension", ""), parameters);
            countExpanded(properties, count, depth);
            properties.forEach((key, value) -> result.put(key, merge(result.get(key), value)));
        }
        for (String key : source.getKeys(false)) {
            if (key.equals("Use_Template") || extended && (key.equals("Use_Extension") || key.equals("Parameters"))) continue;
            Object raw = source.get(key);
            Object value = raw instanceof ConfigurationSection child ? expand(child, templates, schema, depth + 1, count) : raw;
            result.put(key, merge(result.get(key), value));
        }
        return result;
    }

    /**
     * Charges extension-generated properties to the shared compilation budget as well as their local cap.
     * @param value generated property tree
     * @param count shared expansion counter
     * @param depth current expansion depth
     */
    private static void countExpanded(Object value, int[] count, int depth) {
        if (depth > 48 || ++count[0] > 8192) throw new IllegalArgumentException("Display schema expansion limit exceeded");
        if (value instanceof Map<?, ?> map) map.values().forEach(child -> countExpanded(child, count, depth + 1));
        else if (value instanceof List<?> list) list.forEach(child -> countExpanded(child, count, depth + 1));
    }

    /**
     * Writes expanded maps as genuine Bukkit configuration sections.
     * @param target destination section
     * @param key local property
     * @param value expanded property
     */
    private static void write(ConfigurationSection target, String key, Object value) {
        if (value instanceof Map<?, ?> map) {
            ConfigurationSection child = target.createSection(key);
            map.forEach((name, entry) -> write(child, (String) name, entry));
        } else target.set(key, value);
    }

    /**
     * Merges nested template overrides; scalars and lists are replaced rather than appended.
     * @param base inherited value
     * @param override overriding value
     * @return merged value
     */
    private static Object merge(Object base, Object override) {
        if (!(base instanceof Map<?, ?> first) || !(override instanceof Map<?, ?> second)) return override;
        Map<String, Object> result = new LinkedHashMap<>();
        first.forEach((key, value) -> result.put((String) key, value));
        second.forEach((key, value) -> result.put((String) key, merge(result.get(key), value)));
        return result;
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
