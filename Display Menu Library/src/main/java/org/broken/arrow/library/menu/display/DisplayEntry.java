package org.broken.arrow.library.menu.display;

import org.broken.arrow.library.menu.core.MenuData;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/** Immutable entry data with a lazy, main-thread item model provider. */
public record DisplayEntry(String id, String permission, String bypassPermission, Map<String, ?> values,
                           Supplier<ItemStack> itemProvider) {
    /**
     * Takes a defensive snapshot of text data without creating off-page item models.
     * @param id stable business identifier
     * @param permission viewer permission, or empty
     * @param bypassPermission alternative permission, or empty
     * @param values plain text values addressed as entry tags
     * @param itemProvider optional main-thread item model provider; must not perform blocking I/O
     */
    public DisplayEntry {
        if (id == null || id.isBlank() || id.length() > 256) throw new IllegalArgumentException("Invalid entry ID");
        Objects.requireNonNull(permission);
        Objects.requireNonNull(bypassPermission);
        values = MenuData.snapshot(values);
        if (values.keySet().stream().anyMatch(key -> key.equals("view") || key.startsWith("var_")))
            throw new IllegalArgumentException("Reserved entry condition field");
    }

    /**
     * Resolves the model only when the entry is part of the visible frame.
     * @return defensive copy of the optional item
     */
    public ItemStack item() {
        ItemStack item = itemProvider == null ? null : itemProvider.get();
        return item == null ? null : item.clone();
    }

    /**
     * Checks the entry permission or its explicitly configured alternative.
     * @param player viewer
     * @return whether the entry may be used
     */
    public boolean allowed(Player player) {
        return permission.isEmpty() || player.hasPermission(permission)
                || !bypassPermission.isEmpty() && player.hasPermission(bypassPermission);
    }
}
