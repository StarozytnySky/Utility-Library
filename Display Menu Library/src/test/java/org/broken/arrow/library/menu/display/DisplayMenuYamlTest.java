package org.broken.arrow.library.menu.display;

import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Tests declarative menu validation without creating server entities. */
final class DisplayMenuYamlTest {
    private static final String VALID = """
            Enabled: true
            Max_Entities: 1
            Canvas:
              Width: 1000
              Height: 700
            Input:
              Select: LEFT_CLICK
            Components:
              Header:
                Type: LABEL
                X: 0
                Y: 0
                Width: 1000
                Height: 100
                Text:
                  Lines: ['<gold>Hello']
            """;

    /**
     * Loads a valid label-only menu using the actual YAML compiler.
     * @throws InvalidConfigurationException if the fixture is malformed
     */
    @Test
    void compilesValidDefinition() throws InvalidConfigurationException {
        var definition = compile(VALID);
        assertTrue(definition.enabled());
        assertEquals(1, definition.components().size());
        assertEquals("<gold>Hello", definition.components().getFirst().text().text());
        assertEquals(1000, definition.canvas().logicalWidth());
    }

    /** Rejects unknown properties rather than silently ignoring configuration mistakes. */
    @Test
    void rejectsUnknownProperty() {
        assertThrows(IllegalArgumentException.class, () -> compile(VALID + "Unknown: true\n"));
    }

    /** Rejects out-of-canvas coordinates. */
    @Test
    void rejectsInvalidBounds() {
        assertThrows(IllegalArgumentException.class, () -> compile(VALID.replace("X: 0", "X: 100")));
    }

    /** Rejects values of the wrong YAML type. */
    @Test
    void rejectsInvalidTypes() {
        assertThrows(IllegalArgumentException.class, () -> compile(VALID.replace("Enabled: true", "Enabled: 'true'")));
    }

    /** Rejects an entity budget smaller than the compiled frame. */
    @Test
    void rejectsEntityBudgetOverflow() {
        String extra = "  Footer:\n    Type: LABEL\n    Width: 100\n    Height: 50\n    Text:\n      Lines: ['Second']\n";
        assertThrows(IllegalArgumentException.class, () -> compile(VALID + extra));
    }

    /**
     * Existing YAML remains attached to the player unless the new camera is explicitly enabled.
     * @throws InvalidConfigurationException if the fixture is malformed
     */
    @Test
    void defaultsToPlayerView() throws InvalidConfigurationException {
        assertEquals(DisplayCameraDefinition.Mode.PLAYER_VIEW, compile(VALID).camera().mode());
    }

    /**
     * A detached scene reserves eight additional entities and exposes its settings through YAML.
     * @throws InvalidConfigurationException if the fixture is malformed
     */
    @Test
    void compilesDetachedScene() throws InvalidConfigurationException {
        var definition = compile(VALID.replace("Max_Entities: 1", "Max_Entities: 9")
                + "Camera:\n  Mode: VIRTUAL_SCENE\n  Distance: 2.5\nDebug:\n  Log_Open_Result: true\n");
        assertTrue(definition.camera().detached());
        assertEquals(8, definition.camera().entityCount());
        assertTrue(definition.logOpenResult());
    }

    /**
     * Verifies the ninth scene entity and explicit cross-play policy.
     * @throws InvalidConfigurationException if the fixture is malformed
     */
    @Test
    void compilesHybridCursor() throws InvalidConfigurationException {
        var definition = compile(VALID.replace("Max_Entities: 1", "Max_Entities: 10")
                + "Camera:\n  Mode: VIRTUAL_SCENE\n  Cursor:\n    Mode: HYBRID\n    Style: TEXT\nRequire_Client_Detector: true\n");
        assertEquals(9, definition.camera().entityCount());
        assertTrue(definition.camera().mouse().mouse());
        assertTrue(definition.camera().mouse().keyboard());
        assertEquals(DisplayMouseDefinition.Style.TEXT, definition.camera().mouse().style());
        assertTrue(definition.requireClientDetector());
    }

    /**
     * Compiles ordered alternate strategies and optional detached HUD behavior.
     * @throws InvalidConfigurationException if the fixture is malformed
     */
    @Test
    void compilesFallbackAndHud() throws InvalidConfigurationException {
        var definition = compile(VALID + "Fallback:\n  Strategies: [KEYBOARD_SCENE, PLAYER_VIEW]\nHUD:\n  Hide_Action_Bar: true\n  Hide_Titles: true\n  Hide_Sidebar: true\n  Hide_Boss_Bars: true\n");
        assertEquals(java.util.List.of(DisplayFallback.KEYBOARD_SCENE, DisplayFallback.PLAYER_VIEW), definition.fallback());
        assertTrue(definition.hud().hideActionBar());
        assertTrue(definition.hud().hideTitles());
        assertTrue(definition.hud().hideSidebar());
        assertTrue(definition.hud().hideBossBars());
        assertTrue(definition.hud().tracked());
        assertEquals(DisplayHudDefinition.NONE, compile(VALID).hud());
        assertThrows(IllegalArgumentException.class, () -> compile(VALID + "HUD:\n  Hide_Sidebar: invalid\n"));
        assertFalse(DisplayOpenResult.BEDROCK_CLIENT.retryable());
        assertFalse(DisplayOpenResult.PERMISSION_DENIED.retryable());
        assertFalse(DisplayOpenResult.CLEANUP_FAILED.retryable());
        assertTrue(DisplayOpenResult.RENDER_FAILED.retryable());
    }

    /** Rejects duplicate or unknown strategy names before opening a scene. */
    @Test
    void rejectsInvalidFallback() {
        assertThrows(IllegalArgumentException.class, () -> compile(VALID + "Fallback:\n  Strategies: [PLAYER_VIEW, PLAYER_VIEW]\n"));
        assertThrows(IllegalArgumentException.class, () -> compile(VALID + "Fallback:\n  Strategies: [UNKNOWN]\n"));
    }

    /**
     * Compiles optional cursor anchoring and interpolation without changing the hit-test coordinates.
     * @throws InvalidConfigurationException if the fixture is malformed
     */
    @Test
    void compilesCursorPosition() throws InvalidConfigurationException {
        var definition = compile(VALID + "Camera:\n  Cursor:\n    Start_X: 0.25\n    Start_Y: 0.75\n    Offset_X: -2\n    Interpolation_Ticks: 1\n");
        assertEquals(.25, definition.camera().mouse().startX());
        assertEquals(.75, definition.camera().mouse().startY());
        assertEquals(-2, definition.camera().mouse().offsetX());
        assertEquals(1, definition.camera().mouse().interpolationTicks());
        assertThrows(IllegalArgumentException.class, () -> compile(VALID + "Camera:\n  Cursor:\n    Start_X: 2\n"));
    }

    /**
     * Compiles the view-specific back action and rejects an ambiguous swap-hand gesture.
     * @throws InvalidConfigurationException if the fixture is malformed
     */
    @Test
    void compilesBackAction() throws InvalidConfigurationException {
        assertEquals("test:back", compile(VALID.replace("Select: LEFT_CLICK", "Select: LEFT_CLICK\n  Close: SNEAK")
                + "Back_Action_Key: 'test:back'\n").backActionKey());
        assertThrows(IllegalArgumentException.class, () -> compile(VALID + "Back_Action_Key: 'test:back'\n"));
    }

    /** Rejects the virtual mount when its ninth scene entity exceeds the budget. */
    @Test
    void rejectsMouseBudgetOverflow() {
        assertThrows(IllegalArgumentException.class, () -> compile(VALID.replace("Max_Entities: 1", "Max_Entities: 9")
                + "Camera:\n  Mode: VIRTUAL_SCENE\n  Cursor:\n    Mode: MOUSE\n"));
    }

    /** Rejects invalid cursor sensitivity rather than silently accepting broken motion. */
    @Test
    void rejectsInvalidSensitivity() {
        assertThrows(IllegalArgumentException.class, () -> compile(VALID + "Camera:\n  Cursor:\n    Sensitivity_X: -1\n"));
    }

    /** Rejects a detached scene whose infrastructure exceeds the configured entity budget. */
    @Test
    void rejectsDetachedSceneBudgetOverflow() {
        assertThrows(IllegalArgumentException.class, () -> compile(VALID + "Camera:\n  Mode: VIRTUAL_SCENE\n"));
    }

    /** Rejects a scene whose visual enclosure would intersect the dimension ceiling. */
    @Test
    void rejectsInvalidSceneOffset() {
        assertThrows(IllegalArgumentException.class, () -> compile(VALID.replace("Max_Entities: 1", "Max_Entities: 9")
                + "Camera:\n  Mode: VIRTUAL_SCENE\n  Vertical_Offset: 4\n"));
    }

    /**
     * Compiles nested areas with percentage lengths and inherited permission chains.
     * @throws InvalidConfigurationException if the fixture is malformed
     */
    @Test
    void compilesNestedAreas() throws InvalidConfigurationException {
        var definition = compile(VALID.substring(0, VALID.indexOf("Components:")) + """
                Components:
                  Toolbar:
                    Type: AREA
                    X: 100
                    Y: 200
                    Width: '50%'
                    Height: 100
                    Permission: test.area
                    Layout:
                      Type: VERTICAL
                      Padding: 10
                      Gap: 5
                      Alignment: CENTER
                    Components:
                      Label:
                        Type: LABEL
                        Width: '50%'
                        Height: 40
                        Permission: test.label
                        Text:
                          Lines: ['Nested']
                """);
        var node = definition.components().getFirst();
        assertEquals("Toolbar/Label", node.id());
        assertEquals(new org.broken.arrow.library.menu.core.CanvasGeometry.Rect(230, 210, 240, 40), node.bounds());
        assertEquals(java.util.List.of("test.area", "test.label"), node.permissions());
    }

    /** Rejects automatic-layout offsets and invalid percentages. */
    @Test
    void rejectsInvalidLayout() {
        assertThrows(IllegalArgumentException.class, () -> compile(VALID.replace("Width: 1000\n    Height: 100", "Width: '101%'\n    Height: 100")));
        String fixture = VALID.substring(0, VALID.indexOf("Components:")) + """
                Components:
                  Toolbar:
                    Type: AREA
                    Width: 100
                    Height: 100
                    Layout:
                      Type: HORIZONTAL
                    Components:
                      Label:
                        Type: LABEL
                        X: 1
                        Width: 50
                        Height: 50
                        Text:
                          Lines: ['Invalid offset']
                """;
        assertThrows(IllegalArgumentException.class, () -> compile(fixture));
    }

    /**
     * Verifies scroll window ordering, nested cell templates and the existing entity budget.
     * @throws InvalidConfigurationException if the fixture is malformed
     */
    @Test
    void compilesScrollingGrid() throws InvalidConfigurationException {
        String fixture = VALID.replace("Max_Entities: 1", "Max_Entities: 7") + """
                Grid:
                  X: 0
                  Y: 200
                  Width: 600
                  Height: 400
                  Columns: 3
                  Rows: 2
                  Navigation: SCROLL_ROWS
                  Template:
                    Cell:
                      Type: AREA
                      Width: '100%'
                      Height: '100%'
                      Components:
                        Label:
                          Type: LABEL
                          Width: '100%'
                          Height: '100%'
                          Text:
                            Lines: ['<entry_id>']
                """;
        var grid = compile(fixture).grid();
        assertEquals("Cell/Label", grid.template().getFirst().id());
        assertEquals(3, grid.window(13, 1).from());
        assertEquals(9, grid.window(13, 1).to());
        assertEquals(1, grid.column(4));
        assertEquals(1, grid.row(4));
        var horizontal = compile(fixture.replace("SCROLL_ROWS", "SCROLL_COLUMNS")).grid();
        assertEquals(2, horizontal.window(13, 1).from());
        assertEquals(2, horizontal.column(4));
        assertEquals(0, horizontal.row(4));
        assertThrows(IllegalArgumentException.class, () -> compile(fixture.replace("Max_Entities: 7", "Max_Entities: 6")));
    }

    /**
     * Compiles reusable templates, typed named data views and inherited conditions.
     * @throws InvalidConfigurationException if the fixture is malformed
     */
    @Test
    void compilesTemplatesAndTypedViews() throws InvalidConfigurationException {
        String source = """
                Enabled: true
                Max_Entities: 1
                Canvas: {Width: 1000, Height: 700}
                Input: {Select: LEFT_CLICK}
                Data:
                  Provider: 'test:rows'
                  Default_View: rare
                  Views:
                    rare:
                      Filters:
                        rarity: {Field: rarity, Operator: GE, Value: 3}
                      Sort_Field: rarity
                      Order: DESC
                Templates:
                  Label:
                    Type: LABEL
                    Width: 100
                    Height: 50
                    Text: {Lines: ['Original'], Scale: 2}
                Components:
                  Area:
                    Type: AREA
                    Width: 1000
                    Height: 100
                    Visibility:
                      mode: {Field: view, Operator: EQ, Value: rare}
                    Components:
                      Child:
                        Use_Template: Label
                        Text: {Lines: ['Override']}
                """;
        var definition = compile(source);
        assertEquals("test:rows", definition.data().provider());
        assertEquals("rare", definition.data().defaultView());
        assertTrue(definition.data().views().get("rare").filters().getFirst().test(java.util.Map.of("rarity", 4)));
        var child = definition.components().getFirst();
        assertEquals("Override", child.text().text());
        assertEquals(2f, child.text().scale());
        assertEquals(1, child.visibility().size());
    }

    /** Rejects cyclic template expansion, undeclared defaults and untyped condition literals. */
    @Test
    void rejectsInvalidTemplatesAndViews() {
        assertThrows(IllegalArgumentException.class, () -> compile(VALID + "Data:\n  Default_View: missing\n"));
        assertThrows(IllegalArgumentException.class, () -> compile(VALID.replace("Type: LABEL", "Use_Template: Loop\n    Type: LABEL")
                + "Templates:\n  Loop:\n    Use_Template: Loop\n"));
        assertThrows(IllegalArgumentException.class, () -> compile(VALID + "Data:\n  Views:\n    invalid:\n      Filters:\n        bad: {Field: rarity, Operator: GE, Value: [1, 2]}\n"));
    }

    /**
     * Compiles typed local declarations and a bounded refresh policy.
     * @throws InvalidConfigurationException if the fixture is malformed
     */
    @Test
    void compilesViewVariablesAndUpdatePolicy() throws InvalidConfigurationException {
        var definition = compile(VALID + "Variables: {show: true, amount: 2}\nData: {Provider: 'test:rows'}\nUpdate: {Mode: INTERVAL, Interval_Ticks: 100}\n");
        assertEquals(true, definition.variables().values().get("show"));
        assertEquals(2, definition.variables().values().get("amount"));
        assertTrue(definition.refreshPolicy().due(100, 100, false));
        assertFalse(definition.refreshPolicy().due(99, 100, true));
    }

    /** Rejects invalid refresh policies and untyped variable definitions. */
    @Test
    void rejectsInvalidVariablesAndRefresh() {
        assertThrows(IllegalArgumentException.class, () -> compile(VALID + "Update: {Mode: INTERVAL}\n"));
        assertThrows(IllegalArgumentException.class, () -> compile(VALID + "Variables: {bad: [1, 2]}\n"));
        assertThrows(IllegalArgumentException.class, () -> compile(VALID + "Update: {Interval_Ticks: 1}\n"));
        assertThrows(IllegalArgumentException.class, () -> compile(VALID.replace("Type: LABEL", "Type: BUTTON\n    Block: ''\n    Action_Type: TOGGLE_VARIABLE\n    Action_Key: missing").replace("Max_Entities: 1", "Max_Entities: 2")));
    }

    /**
     * Compiles the provided fixture.
     * @param source YAML document
     * @return compiled definition
     * @throws InvalidConfigurationException if YAML syntax is invalid
     */
    private static DisplayMenuDefinition compile(String source) throws InvalidConfigurationException {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.loadFromString(source);
        return DisplayMenuYaml.compile("test", yaml);
    }
}
