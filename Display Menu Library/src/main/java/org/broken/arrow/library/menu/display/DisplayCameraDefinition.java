package org.broken.arrow.library.menu.display;

import org.bukkit.Material;
import java.util.Objects;

/** Immutable settings for optional detached, enclosed Display scenes. */
public record DisplayCameraDefinition(Mode mode, double distance, double verticalOffset, double enclosureRadius,
                                      Material background, Material cursorBlock, double cursorSize,
                                      double cursorSpeed, boolean confirmWithJump, int timeoutSeconds, DisplayMouseDefinition mouse) {
    /** Supported camera strategies. */
    public enum Mode { PLAYER_VIEW, VIRTUAL_SCENE }

    /**
     * Validates all scene settings before any packet is sent.
     * @param mode camera strategy
     * @param distance camera-to-canvas distance in blocks
     * @param verticalOffset distance above the dimension ceiling
     * @param enclosureRadius half-size of the opaque visual enclosure
     * @param background full opaque enclosure block
     * @param cursorBlock full opaque cursor block
     * @param cursorSize cursor width and height in logical units
     * @param cursorSpeed fraction of shorter canvas dimension per tick
     * @param confirmWithJump whether jump confirms the pointed component
     * @param timeoutSeconds maximum detached session duration, even if the client cannot send input
     * @param mouse detached input and cursor style
     */
    public DisplayCameraDefinition {
        Objects.requireNonNull(mouse);
        Objects.requireNonNull(mode);
        if (background == null || cursorBlock == null) throw new IllegalArgumentException("Unknown camera block material");
        if (!Double.isFinite(distance) || distance < 1 || distance > 12
                || !Double.isFinite(enclosureRadius) || enclosureRadius < 8 || enclosureRadius > 24
                || !Double.isFinite(verticalOffset) || verticalOffset < enclosureRadius + 2 || verticalOffset > 128
                || distance + 2 >= enclosureRadius
                || !Double.isFinite(cursorSize) || cursorSize < 1 || cursorSize > 80
                || !Double.isFinite(cursorSpeed) || cursorSpeed < .001 || cursorSpeed > .2
                || timeoutSeconds < 10 || timeoutSeconds > 600)
            throw new IllegalArgumentException("Invalid Display camera settings");
    }

    /** @return safe defaults that retain the original player view */
    public static DisplayCameraDefinition defaults() {
        return new DisplayCameraDefinition(Mode.PLAYER_VIEW, 2.5, 32, 12, Material.BLACK_CONCRETE,
                Material.WHITE_CONCRETE, 8, .035, true, 120, DisplayMouseDefinition.defaults());
    }

    /**
     * Selects an alternate camera/input strategy without changing visual settings.
     * @param replacement replacement camera mode
     * @param cursorMode replacement cursor mode
     * @return immutable alternate settings
     */
    public DisplayCameraDefinition withMode(Mode replacement, DisplayMouseDefinition.Mode cursorMode) {
        return new DisplayCameraDefinition(replacement, distance, verticalOffset, enclosureRadius, background,
                cursorBlock, cursorSize, cursorSpeed, confirmWithJump, timeoutSeconds, mouse.withMode(cursorMode));
    }

    /** @return whether this definition requests a detached camera */
    public boolean detached() { return mode == Mode.VIRTUAL_SCENE; }

    /** @return extra entities reserved for the camera, enclosure and cursor */
    public int entityCount() { return detached() ? 8 + (mouse.mouse() ? 1 : 0) : 0; }
}
