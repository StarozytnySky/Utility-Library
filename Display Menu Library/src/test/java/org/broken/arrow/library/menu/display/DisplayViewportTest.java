package org.broken.arrow.library.menu.display;

import org.broken.arrow.library.menu.core.CanvasGeometry.Rect;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Tests named data-grid placement inside nested non-rendering layouts. */
final class DisplayViewportTest {
    private static final String MENU = """
            Enabled: true
            Max_Entities: 16
            Canvas: {}
            Input: {}
            Data:
              Provider: test:main
            Components:
              Panels:
                Type: AREA
                X: 20
                Y: 40
                Width: 900
                Height: 500
                Layout: {Type: HORIZONTAL, Gap: 20}
                Components:
                  Main:
                    Type: VIEWPORT
                    Area: main
                    Width: 440
                    Height: 100%
                  Right:
                    Type: AREA
                    Width: 440
                    Height: 100%
                    Permission: test.parent
                    Layout: {Type: ABSOLUTE, Padding: 10}
                    Components:
                      List:
                        Type: VIEWPORT
                        Area: extra
                        Width: 100%
                        Height: 100%
                        Permission: test.slot
            Grid:
              Template:
                Label:
                  Type: LABEL
                  Width: 100%
                  Height: 50
                  Text: {Lines: ['Main']}
            Data_Areas:
              extra:
                Permission: test.area
                Data: {Provider: 'test:extra'}
                Grid:
                  Template:
                    Label:
                      Type: LABEL
                      Width: 100%
                      Height: 50
                      Text: {Lines: ['Extra']}
            """;

    /**
     * Resolves both grids from the same layout pass and retains inherited permissions.
     * @throws InvalidConfigurationException if the fixture is malformed
     */
    @Test
    void resolvesNestedViewportBounds() throws InvalidConfigurationException {
        var definition = compile(MENU);
        assertEquals(new Rect(20, 40, 440, 500), definition.grid().bounds());
        var extra = definition.areas().get("extra");
        assertEquals(new Rect(490, 50, 420, 480), extra.grid().bounds());
        assertEquals(List.of("test.parent", "test.slot", "test.area"), extra.permissions());
        assertTrue(definition.components().isEmpty());
    }

    /** Rejects ambiguous placement, orphan or duplicate slots and unsupported dynamic parents. */
    @Test
    void rejectsAmbiguousOrUnsupportedSlots() {
        assertThrows(IllegalArgumentException.class, () -> compile(MENU.replace("Area: extra", "Area: missing")));
        assertThrows(IllegalArgumentException.class, () -> compile(MENU.replace("Area: extra", "Area: main")));
        assertThrows(IllegalArgumentException.class, () -> compile(MENU.replace("Grid:\n  Template:", "Grid:\n  X: 20\n  Template:")));
        assertThrows(IllegalArgumentException.class, () -> compile(MENU.replace("Permission: test.parent", "Permission: test.parent\n        Transform: {Scale: 0.9}")));
        assertThrows(IllegalArgumentException.class, () -> compile(MENU.replace("Area: main", "Area: main\n        Permission: test.extra")));
        assertThrows(IllegalArgumentException.class, () -> compile(MENU.replace("Type: LABEL\n      Width:", "Type: VIEWPORT\n      Area: main\n      Width:")));
    }

    /**
     * Compiles the viewport fixture using the real YAML parser.
     * @param source YAML document
     * @return compiled definition
     * @throws InvalidConfigurationException if the fixture is malformed
     */
    private static DisplayMenuDefinition compile(String source) throws InvalidConfigurationException {
        var yaml = new YamlConfiguration();
        yaml.loadFromString(source);
        return DisplayMenuYaml.compile("test", yaml);
    }
}
