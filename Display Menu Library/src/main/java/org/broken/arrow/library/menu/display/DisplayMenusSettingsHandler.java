package org.broken.arrow.library.menu.display;

import org.broken.arrow.library.menu.core.MenuRegistry;
import org.bukkit.configuration.InvalidConfigurationException;

import java.io.File;
import java.io.IOException;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;

/** Modern Display counterpart to the Inventory menu configuration manager; no legacy module dependency. */
public final class DisplayMenusSettingsHandler {
    private final File dataFolder;
    private final String directory;
    private final Consumer<String> resourceInstaller;
    private final MenuRegistry<DisplayMenuDefinition> registry = new MenuRegistry<>();
    private final DisplaySchemaRegistry schema = new DisplaySchemaRegistry();

    /**
     * Creates an owner-scoped configuration handler on the UI thread.
     * @param dataFolder plugin data directory
     * @param directory relative menu resource directory
     * @param resourceInstaller owner callback to install a missing bundled resource without replacing user files
     */
    public DisplayMenusSettingsHandler(File dataFolder, String directory, Consumer<String> resourceInstaller) {
        this.dataFolder = Objects.requireNonNull(dataFolder);
        if (directory == null || !directory.matches("[A-Za-z0-9_-]+(/[A-Za-z0-9_-]+)*")) throw new IllegalArgumentException("Invalid menu directory");
        this.directory = directory;
        this.resourceInstaller = Objects.requireNonNull(resourceInstaller);
    }

    /**
     * Compiles a complete detached candidate generation without changing the active registry.
     * @param ids configured menu IDs
     * @param validator owner-side registry and material validator
     * @return immutable candidate generation
     * @throws IOException if a menu cannot be read
     * @throws InvalidConfigurationException if YAML is malformed
     */
    public Map<String, DisplayMenuDefinition> prepare(Collection<String> ids, Consumer<DisplayMenuDefinition> validator) throws IOException, InvalidConfigurationException {
        if (ids.size() > 1024) throw new IllegalArgumentException("Too many menu files");
        Map<String, DisplayMenuDefinition> next = new LinkedHashMap<>();
        for (String id : ids) {
            if (id == null || !id.matches("[a-z0-9_.-]{1,128}") || next.containsKey(id)) throw new IllegalArgumentException("Invalid or duplicate menu ID: " + id);
            String resource = directory + "/" + id + ".yml";
            File file = new File(dataFolder, resource);
            if (!file.isFile()) resourceInstaller.accept(resource);
            DisplayMenuDefinition definition = DisplayMenuYaml.load(id, file, schema);
            validator.accept(definition);
            next.put(id, definition);
        }
        return Map.copyOf(next);
    }

    /**
     * Publishes the complete validated generation; the previous generation remains intact on validation failure.
     * @param next prepared definitions
     * @param validator current owner-side validator
     */
    public void publish(Map<String, DisplayMenuDefinition> next, Consumer<DisplayMenuDefinition> validator) {
        next.forEach((id, definition) -> {
            if (!id.equals(definition.id())) throw new IllegalArgumentException("Mismatched menu ID: " + id);
        });
        registry.replaceAll(next, validator);
    }

    /**
     * Retrieves a compiled immutable template.
     * @param id menu identifier
     * @return registered template, if any
     */
    public Optional<DisplayMenuDefinition> getTemplate(String id) { return registry.find(id); }

    /**
     * Retrieves a stateless holder for a compiled menu definition.
     * @param id menu identifier
     * @return holder for the current configuration generation, if present
     */
    public Optional<DisplayMenuHolder> getHolder(String id) { return getTemplate(id).map(DisplayMenuHolder::new); }

    /** @return current immutable catalog */
    public Map<String, DisplayMenuDefinition> getTemplates() { return registry.snapshot(); }

    /** @return owner-scoped extension registry for registration before preparing a generation */
    public DisplaySchemaRegistry schema() { return schema; }

    /** Releases the active catalog during shutdown. */
    public void clear() { registry.clear(); }
}
