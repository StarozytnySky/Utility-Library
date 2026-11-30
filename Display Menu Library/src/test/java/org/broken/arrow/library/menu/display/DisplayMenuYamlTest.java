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
