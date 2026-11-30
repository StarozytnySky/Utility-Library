package org.broken.arrow.library.menu.display;

import org.broken.arrow.library.menu.display.DisplaySchemaRegistry.ParameterType;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Verifies owner-scoped load-time codecs and the normal compiler's security boundaries. */
final class DisplaySchemaRegistryTest {
    private static final String MENU = """
            Enabled: true
            Max_Entities: 2
            Canvas: {}
            Input: {}
            Async_Provider: test:rows
            Components:
              Area:
                Type: AREA
                Width: 200
                Height: 100
                Layout:
                  Use_Extension: test:layout
                  Parameters:
                    gap: 5
                Components:
                  Status:
                    Use_Extension: test:label
                    Parameters:
                      text: 'Ready'
                    Width: 100
                    Height: 50
                    Visibility:
                      State:
                        Use_Extension: test:condition
                        Parameters:
                          state: READY
            """;

    /**
     * Verifies that a component, layout and condition extension compile to ordinary immutable nodes.
     * @throws InvalidConfigurationException if the fixture is malformed
     */
    @Test
    void compilesExtensionsWithTypedArguments() throws InvalidConfigurationException {
        var registry = registry();
        var definition = compile(MENU, registry);
        var node = definition.components().getFirst();
        assertEquals("Area/Status", node.id());
        assertEquals("Ready", node.text().text());
        assertTrue(node.visibility().getFirst().test(Map.of("var_async_state", "READY")));
        assertFalse(node.visibility().getFirst().test(Map.of("var_async_state", "LOADING")));
        assertEquals("READY", definition.variables().values().get(DisplayMenuDefinition.ASYNC_STATE));
        assertEquals("LOADING", definition.withAsyncState(DisplayMenuDefinition.AsyncState.LOADING)
                .variables().values().get(DisplayMenuDefinition.ASYNC_STATE));
    }

    /** Rejects wrong parameter types, missing or surplus arguments, and unknown extension IDs. */
    @Test
    void rejectsInvalidArgumentsAndUnknownExtensions() {
        var registry = registry();
        assertThrows(IllegalArgumentException.class, () -> compile(MENU.replace("gap: 5", "gap: '5'"), registry));
        assertThrows(IllegalArgumentException.class, () -> compile(MENU.replace("gap: 5", "other: 5"), registry));
        assertThrows(IllegalArgumentException.class, () -> compile(MENU.replace("gap: 5", "gap: 5\n        other: 2"), registry));
        assertThrows(IllegalArgumentException.class, () -> compile(MENU, new DisplaySchemaRegistry()));
        assertThrows(IllegalArgumentException.class, () -> registry.register("test:layout", Map.of(), ignored -> Map.of()));
    }

    /** Verifies that extension output cannot bypass strict properties, geometry or entity budgets. */
    @Test
    void retainsOrdinaryValidation() {
        var registry = registry();
        registry.register("test:invalid", Map.of("text", ParameterType.STRING), ignored -> Map.of("Type", "LABEL", "Unknown", true));
        assertThrows(IllegalArgumentException.class, () -> compile(MENU.replace("test:label", "test:invalid"), registry));
        assertThrows(IllegalArgumentException.class, () -> compile(MENU.replace("Width: 100", "Width: 300"), registry));
        assertThrows(IllegalArgumentException.class, () -> compile(MENU.replace("Max_Entities: 2", "Max_Entities: 0"), registry));
        assertThrows(IllegalArgumentException.class, () -> compile(MENU + "Variables: {async_state: 'READY'}\n", registry));
    }

    /** Rejects recursive directives and oversized generated property lists; copies callback-owned collections. */
    @Test
    void boundsAndFreezesExpansion() {
        var registry = new DisplaySchemaRegistry();
        registry.register("test:cycle", Map.of(), ignored -> Map.of("Use_Extension", "test:cycle"));
        assertThrows(IllegalArgumentException.class, () -> registry.expand("test:cycle", Map.of()));
        registry.register("test:large", Map.of(), ignored -> Map.of("Lines", java.util.Collections.nCopies(257, "x")));
        assertThrows(IllegalArgumentException.class, () -> registry.expand("test:large", Map.of()));
        var mutable = new ArrayList<>(List.of("before"));
        var source = new LinkedHashMap<String, Object>();
        source.put("Lines", mutable);
        registry.register("test:copy", Map.of(), ignored -> source);
        var result = registry.expand("test:copy", Map.of());
        mutable.add("after");
        source.clear();
        assertEquals(List.of("before"), result.get("Lines"));
        assertThrows(UnsupportedOperationException.class, () -> result.put("Other", true));
    }

    /** @return an isolated sample registry covering three extension destinations */
    private static DisplaySchemaRegistry registry() {
        var registry = new DisplaySchemaRegistry();
        registry.register("test:label", Map.of("text", ParameterType.STRING), args ->
                Map.of("Type", "LABEL", "Text", Map.of("Lines", List.of(args.get("text")))));
        registry.register("test:layout", Map.of("gap", ParameterType.NUMBER), args ->
                Map.of("Type", "HORIZONTAL", "Gap", args.get("gap")));
        registry.register("test:condition", Map.of("state", ParameterType.STRING), args ->
                Map.of("Field", "var_async_state", "Operator", "EQ", "Value", args.get("state")));
        return registry;
    }

    /**
     * Parses a real YAML fixture through the owner's schema registry.
     * @param source YAML document
     * @param registry registered codecs
     * @return compiled menu
     * @throws InvalidConfigurationException if the fixture is malformed
     */
    private static DisplayMenuDefinition compile(String source, DisplaySchemaRegistry registry) throws InvalidConfigurationException {
        var yaml = new YamlConfiguration();
        yaml.loadFromString(source);
        return DisplayMenuYaml.compile("test", yaml, registry);
    }
}
