package org.broken.arrow.library.menu.display;

import org.broken.arrow.library.menu.core.CanvasGeometry;
import org.bukkit.entity.Player;

/** Transport SPI; the menu engine itself does not depend on PacketEvents. */
public interface DisplayRenderBackend extends AutoCloseable {
    /** Releases backend-wide resources after all owned scenes have been closed. */
    @Override
    default void close() { }

    /**
     * @param viewer intended viewer
     * @return whether this transport supports the viewer
     */
    boolean available(Player viewer);

    /**
     * Creates a private scene owned by one session.
     * @param viewer target viewer
     * @param geometry anchored canvas
     * @param definition full rendering and camera settings
     * @return owned scene; initially empty
     */
    Scene open(Player viewer, CanvasGeometry geometry, DisplayMenuDefinition definition);

    /**
     * A bounded input snapshot consumed on the server thread.
     * @param horizontal horizontal movement direction (-1, 0, 1)
     * @param vertical vertical movement direction (-1, 0, 1)
     * @param select pending selection edge
     * @param close pending closure edge
     * @param back pending back-navigation edge
     * @param dx logical horizontal mouse motion
     * @param dy logical vertical mouse motion
     * @param pageDelta bounded slot-change page direction
     */
    record SceneInput(int horizontal, int vertical, boolean select, boolean close, boolean back, double dx, double dy, int pageDelta) {
        public static final SceneInput NONE = new SceneInput(0, 0, false, false, false, 0, 0, 0);
    }

    /** A session-owned render surface, accessed only on the server thread. */
    interface Scene extends AutoCloseable {
        /** @param frame next immutable visible frame; implementations should diff it */
        void render(DisplayFrame frame);

        /**
         * Renders a changed viewport with optional native interpolation for retained primitives.
         * Offscreen components are removed immediately; implementations may snap instead.
         * @param frame next immutable frame
         * @param area changed viewport identifier
         * @param duration interpolation duration in ticks
         */
        default void renderScroll(DisplayFrame frame, String area, int duration) { render(frame); }

        /** @param component new hovered component key, or null */
        void hover(String component);

        /** Activates a detached camera only after all initial scene primitives have been sent. */
        default void activate() { }

        /** @return latest bounded input snapshot, or no input for an attached player view */
        default SceneInput pollInput() { return SceneInput.NONE; }

        /**
         * Updates the virtual cursor without rebuilding the frame.
         * @param x logical horizontal position
         * @param y logical vertical position
         */
        default void cursor(double x, double y) { }

        /** @param component component key of an accepted click; implementations may show a short visual pulse */
        default void press(String component) { }

        /** Advances optional decorative animations using the existing shared runtime ticker. */
        default void tickVisuals() { }

        /** Clears pending view-specific gestures before a compatible scene transition. */
        default void resetGestures() { }

        /** Releases all resources, including partially created primitives. */
        @Override
        void close();
    }
}
