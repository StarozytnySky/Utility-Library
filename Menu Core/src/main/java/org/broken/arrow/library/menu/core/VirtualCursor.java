package org.broken.arrow.library.menu.core;

/** A bounded logical cursor, independent of the client camera and protocol. */
public final class VirtualCursor {
    private final int width;
    private final int height;
    private final double speed;
    private double x;
    private double y;

    /**
     * Creates a centered cursor.
     * @param width logical canvas width
     * @param height logical canvas height
     * @param speed fraction of the shorter canvas dimension per tick
     */
    public VirtualCursor(int width, int height, double speed) {
        if (width < 1 || height < 1 || !Double.isFinite(speed) || speed <= 0 || speed > 1)
            throw new IllegalArgumentException("Invalid cursor settings");
        this.width = width;
        this.height = height;
        this.speed = speed * Math.min(width, height);
        this.x = width * .5;
        this.y = height * .5;
    }

    /**
     * Applies one tick of directional input without diagonal acceleration.
     * @param horizontal -1 left, 0 idle, 1 right
     * @param vertical -1 up, 0 idle, 1 down
     * @return whether the cursor changed position
     */
    public boolean move(int horizontal, int vertical) {
        if (Math.abs((long) horizontal) > 1 || Math.abs((long) vertical) > 1)
            throw new IllegalArgumentException("Invalid cursor direction");
        if (horizontal == 0 && vertical == 0) return false;
        double step = horizontal != 0 && vertical != 0 ? speed / Math.sqrt(2) : speed;
        return translate(horizontal * step, vertical * step);
    }

    /**
     * Applies bounded logical mouse movement independently of the keyboard speed.
     * @param dx horizontal movement in logical units
     * @param dy vertical movement in logical units
     * @return whether the cursor changed position
     */
    public boolean translate(double dx, double dy) {
        if (!Double.isFinite(dx) || !Double.isFinite(dy)) return false;
        double nextX = Math.clamp(x + dx, 0, Math.nextDown((double) width));
        double nextY = Math.clamp(y + dy, 0, Math.nextDown((double) height));
        boolean changed = nextX != x || nextY != y;
        x = nextX;
        y = nextY;
        return changed;
    }

    /** @return current horizontal logical coordinate */
    public double x() { return x; }

    /** @return current vertical logical coordinate */
    public double y() { return y; }
}
