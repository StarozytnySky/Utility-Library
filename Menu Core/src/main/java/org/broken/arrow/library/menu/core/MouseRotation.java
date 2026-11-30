package org.broken.arrow.library.menu.core;

/** Tracks bounded relative mouse motion from vanilla absolute rotation samples. */
public final class MouseRotation {
    private final double maxDelta;
    private boolean initialized;
    private float yaw;
    private float pitch;

    /**
     * Creates a tracker with a maximum accepted angular step.
     * @param maxDelta maximum degrees per axis per sample
     */
    public MouseRotation(double maxDelta) {
        if (!Double.isFinite(maxDelta) || maxDelta <= 0 || maxDelta > 180) throw new IllegalArgumentException("Invalid mouse delta");
        this.maxDelta = maxDelta;
    }

    /**
     * Updates the baseline without treating a server rotation correction as mouse motion.
     * @param yaw next yaw
     * @param pitch next pitch
     */
    public void reset(float yaw, float pitch) {
        if (!Float.isFinite(yaw) || !Float.isFinite(pitch) || Math.abs(pitch) > 90) {
            initialized = false;
            return;
        }
        this.yaw = yaw;
        this.pitch = pitch;
        initialized = true;
    }

    /**
     * Accepts one rotation sample, ignoring invalid values and discontinuous jumps.
     * @param nextYaw current yaw
     * @param nextPitch current pitch
     * @return bounded relative rotation
     */
    public Delta accept(float nextYaw, float nextPitch) {
        if (!Float.isFinite(nextYaw) || !Float.isFinite(nextPitch) || Math.abs(nextPitch) > 90) return Delta.ZERO;
        if (!initialized) { reset(nextYaw, nextPitch); return Delta.ZERO; }
        double dx = Math.IEEEremainder((double) nextYaw - yaw, 360);
        double dy = (double) nextPitch - pitch;
        reset(nextYaw, nextPitch);
        return Math.abs(dx) > maxDelta || Math.abs(dy) > maxDelta ? Delta.ZERO : new Delta(dx, dy);
    }

    /** @return most recently accepted yaw */
    public float yaw() { return yaw; }

    /** @return most recently accepted pitch */
    public float pitch() { return pitch; }

    /** Relative angular movement in degrees. */
    public record Delta(double x, double y) {
        public static final Delta ZERO = new Delta(0, 0);
    }
}
