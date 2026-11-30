package org.broken.arrow.library.menu.display;

import java.util.Objects;

/** Validated cursor input and rendering options for detached scenes. */
public record DisplayMouseDefinition(Mode mode, double sensitivityX, double sensitivityY, boolean invertX,
                                     boolean invertY, boolean recenter, double pitchThreshold, double maxDelta,
                                     boolean scrollPages, Style style, String text,
                                     double startX, double startY, double offsetX, double offsetY, int interpolationTicks) {
    /** Supported detached cursor input modes; PLAYER_VIEW uses ordinary raycasting. */
    public enum Mode { KEYBOARD, MOUSE, HYBRID }
    /** Supported cursor primitives. */
    public enum Style { BLOCK, TEXT, ITEM }

    /**
     * Validates the input and cursor options.
     * @param mode input mode
     * @param sensitivityX logical units per horizontal degree
     * @param sensitivityY logical units per vertical degree
     * @param invertX invert horizontal motion
     * @param invertY invert vertical motion
     * @param recenter allow pitch correction packets
     * @param pitchThreshold pitch correction threshold in degrees
     * @param maxDelta maximum rotation step in degrees
     * @param scrollPages map held-slot changes to page navigation
     * @param style cursor primitive
     * @param text trusted MiniMessage cursor text
     * @param startX initial horizontal fraction of the canvas (0-1)
     * @param startY initial vertical fraction of the canvas (0-1)
     * @param offsetX visual-only horizontal offset in logical units
     * @param offsetY visual-only vertical offset in logical units
     * @param interpolationTicks optional client-side transform interpolation duration
     */
    public DisplayMouseDefinition {
        Objects.requireNonNull(mode);
        Objects.requireNonNull(style);
        Objects.requireNonNull(text);
        if (!Double.isFinite(sensitivityX) || sensitivityX <= 0 || sensitivityX > 100
                || !Double.isFinite(sensitivityY) || sensitivityY <= 0 || sensitivityY > 100
                || !Double.isFinite(pitchThreshold) || pitchThreshold < 30 || pitchThreshold > 85
                || !Double.isFinite(maxDelta) || maxDelta <= 0 || maxDelta > 180 || text.length() > 256
                || !Double.isFinite(startX) || startX < 0 || startX > 1 || !Double.isFinite(startY) || startY < 0 || startY > 1
                || !Double.isFinite(offsetX) || Math.abs(offsetX) > 80 || !Double.isFinite(offsetY) || Math.abs(offsetY) > 80
                || interpolationTicks < 0 || interpolationTicks > 5)
            throw new IllegalArgumentException("Invalid Display cursor settings");
    }

    /** @return safe defaults for existing configurations */
    public static DisplayMouseDefinition defaults() {
        return new DisplayMouseDefinition(Mode.KEYBOARD, 10, 10, false, false, true, 70, 90, false, Style.BLOCK, "<white>+", .5, .5, 0, 0, 0);
    }

    /**
     * Changes only the input mode for a fallback attempt.
     * @param replacement replacement input mode
     * @return immutable alternate settings
     */
    public DisplayMouseDefinition withMode(Mode replacement) {
        return new DisplayMouseDefinition(replacement, sensitivityX, sensitivityY, invertX, invertY, recenter,
                pitchThreshold, maxDelta, scrollPages, style, text, startX, startY, offsetX, offsetY, interpolationTicks);
    }

    /** @return whether a client-side mount is required */
    public boolean mouse() { return mode != Mode.KEYBOARD; }

    /** @return whether directional keys may move the cursor */
    public boolean keyboard() { return mode != Mode.MOUSE; }
}
