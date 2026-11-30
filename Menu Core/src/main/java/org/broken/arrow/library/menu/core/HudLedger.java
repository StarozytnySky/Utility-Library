package org.broken.arrow.library.menu.core;

import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.UnaryOperator;

/**
 * Bounded client overlay journal, confined to one connection's ordered packet executor.
 * Only complete observed boss bars and explicit sidebar assignments are eligible for masking.
 * @param <B> immutable complete boss bar snapshot
 */
public final class HudLedger<B> {
    private final int barLimit;
    private final Map<UUID, B> bars = new LinkedHashMap<>();
    private final Map<Integer, String> sidebars = new LinkedHashMap<>();
    private final Set<UUID> maskedBars = new HashSet<>();
    private final Set<Integer> maskedSlots = new HashSet<>();
    private boolean bossMask;
    private boolean sidebarMask;

    /**
     * Creates an empty observer that does not infer a pre-existing client HUD.
     * @param barLimit maximum complete snapshots retained per connection
     */
    public HudLedger(int barLimit) {
        if (barLimit < 1 || barLimit > 1024) throw new IllegalArgumentException("Invalid HUD snapshot limit");
        this.barLimit = barLimit;
    }

    /**
     * Identifies sidebar display slots, including team-specific variants.
     * @param slot protocol display slot ID
     * @return whether this slot renders a sidebar, including team color variants
     */
    public static boolean sidebarSlot(int slot) { return slot == 1 || (slot >= 3 && slot <= 18); }

    /**
     * Observes a complete ADD; overflow leaves new bars untracked and visible.
     * @param id boss bar UUID
     * @param snapshot complete state
     */
    public void addBar(UUID id, B snapshot) {
        Objects.requireNonNull(id);
        Objects.requireNonNull(snapshot);
        if (bars.containsKey(id) || bars.size() < barLimit) bars.put(id, snapshot);
    }

    /**
     * Applies an incremental update only to an observed complete bar.
     * @param id boss bar UUID
     * @param update immutable state transformation
     */
    public void updateBar(UUID id, UnaryOperator<B> update) {
        bars.computeIfPresent(id, (key, previous) -> Objects.requireNonNull(update.apply(previous)));
    }

    /**
     * Removes a deleted bar from both the journal and the active mask.
     * @param id removed boss bar UUID
     */
    public void removeBar(UUID id) { bars.remove(id); maskedBars.remove(id); }

    /**
     * Observes a new assignment, including clears, without altering unrelated display slots.
     * @param slot protocol display slot
     * @param objective objective name, empty for an unassigned slot
     */
    public void assign(int slot, String objective) {
        if (!sidebarSlot(slot)) return;
        if (objective == null || objective.isEmpty()) sidebars.remove(slot);
        else sidebars.put(slot, objective);
    }

    /**
     * Removes references to a deleted objective so it cannot be restored by name.
     * @param objective removed objective name
     */
    public void removeObjective(String objective) { sidebars.values().removeIf(objective::equals); }

    /**
     * Begins masking known overlays and returns only the initial entries to hide.
     * @param sidebar whether to mask sidebar assignments
     * @param bossBars whether to mask complete boss bars
     * @return initial hide plan
     */
    public Snapshot<B> begin(boolean sidebar, boolean bossBars) {
        if (sidebarMask || bossMask) throw new IllegalStateException("HUD mask already active");
        sidebarMask = sidebar;
        bossMask = bossBars;
        if (sidebar) maskedSlots.addAll(sidebars.keySet());
        if (bossBars) maskedBars.addAll(bars.keySet());
        return snapshot();
    }

    /**
     * Determines whether an observed boss packet belongs to the currently masked view.
     * Must follow the corresponding observation, so a removed bar never returns on close.
     * @param id boss bar UUID
     * @param add whether the operation is ADD
     * @param remove whether the operation is REMOVE
     * @return whether to suppress the packet
     */
    public boolean maskBar(UUID id, boolean add, boolean remove) {
        if (!bossMask) return false;
        if (remove) return false; // Removing an already absent client bar is harmless.
        if (add && bars.containsKey(id)) maskedBars.add(id);
        return maskedBars.contains(id);
    }

    /**
     * Determines whether a new sidebar assignment must be rewritten to empty.
     * @param slot protocol display slot
     * @param objective assigned name, empty for a clear
     * @return whether to rewrite the assignment
     */
    public boolean maskAssignment(int slot, String objective) {
        if (!sidebarMask || !sidebarSlot(slot)) return false;
        if (objective == null || objective.isEmpty()) {
            maskedSlots.remove(slot);
            return false;
        }
        maskedSlots.add(slot);
        return true;
    }

    /**
     * Releases a mask, selecting the latest still-existing entries rather than the opening snapshot.
     * @return restoration plan, empty after a repeated release
     */
    public Snapshot<B> end() {
        Snapshot<B> restore = snapshot();
        maskedBars.clear();
        maskedSlots.clear();
        bossMask = false;
        sidebarMask = false;
        return restore;
    }

    /** @return immutable, insertion-ordered snapshot of entries currently owned by this mask */
    private Snapshot<B> snapshot() {
        Map<UUID, B> selectedBars = new LinkedHashMap<>();
        bars.forEach((id, bar) -> { if (maskedBars.contains(id)) selectedBars.put(id, bar); });
        Map<Integer, String> selectedSlots = new LinkedHashMap<>();
        sidebars.forEach((slot, objective) -> { if (maskedSlots.contains(slot)) selectedSlots.put(slot, objective); });
        return new Snapshot<>(Collections.unmodifiableMap(selectedBars), Collections.unmodifiableMap(selectedSlots));
    }

    /**
     * A detached, ordered hide/restore plan; callers must not reuse it for a later connection.
     * @param <B> immutable boss bar data type
     * @param bars complete selected bar states
     * @param sidebars selected display slot assignments
     */
    public record Snapshot<B>(Map<UUID, B> bars, Map<Integer, String> sidebars) { }
}
