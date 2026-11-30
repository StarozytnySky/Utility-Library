package org.broken.arrow.library.menu.core;

import java.util.Objects;
import java.util.List;

/** Bounded passive item-model animation sampled at configurable tick intervals. */
public record MenuMotion(Preset preset, int periodTicks, int updateTicks, double amplitude, boolean loop, List<Keyframe> keyframes) {
    /** Available decorative native-transform animations. */
    public enum Preset { SPIN, PULSE, FLOAT, KEYFRAME }

    /**
     * Validates the timeline; amplitudes are model-relative for pulse and logical units for float.
     * @param preset animation type
     * @param periodTicks duration of a complete cycle
     * @param updateTicks sampling interval
     * @param amplitude degrees for spin, scale fraction for pulse, logical units for float
     * @param loop whether to repeat after the period
     * @param keyframes immutable ordered poses for KEYFRAME, otherwise empty
     */
    public MenuMotion {
        Objects.requireNonNull(preset);
        keyframes = List.copyOf(keyframes);
        double max = switch (preset) { case SPIN -> 360; case PULSE -> .5; case FLOAT -> 100; case KEYFRAME -> 0; };
        if (periodTicks < 4 || periodTicks > 12000 || updateTicks < 1 || updateTicks > 20 || updateTicks > periodTicks
                || !Double.isFinite(amplitude) || amplitude < 0 || amplitude > max)
            throw new IllegalArgumentException("Invalid item animation");
        if (preset == Preset.SPIN && amplitude / periodTicks * updateTicks >= 180)
            throw new IllegalArgumentException("Spin samples must rotate less than 180 degrees");
        if (preset == Preset.SPIN && loop && amplitude != 360 && amplitude != 0)
            throw new IllegalArgumentException("Looping spins must complete a full turn");
        if (preset == Preset.KEYFRAME) validateKeyframes(keyframes, periodTicks, updateTicks, loop);
        else if (!keyframes.isEmpty()) throw new IllegalArgumentException("Keyframes require the KEYFRAME preset");
    }

    /**
     * Samples the timeline without accumulating floating-point drift.
     * @param elapsedTicks elapsed ticks since the handle became visible
     * @return bounded relative model pose
     */
    public Pose sample(long elapsedTicks) {
        long elapsed = Math.max(0, elapsedTicks);
        long position = loop ? elapsed % periodTicks : Math.min(elapsed, periodTicks);
        if (preset == Preset.KEYFRAME) return interpolate(position);
        double phase = position / (double) periodTicks;
        double wave = Math.sin(phase * (2 * Math.PI));
        return switch (preset) {
            case SPIN -> new Pose(1, 0, phase * amplitude);
            case PULSE -> new Pose(1 + wave * amplitude, 0, 0);
            case FLOAT -> new Pose(1, wave * amplitude, 0);
            case KEYFRAME -> throw new IllegalStateException("Keyframe position already resolved");
        };
    }

    /**
     * Validates bounded continuous segments and safe native quaternion interpolation.
     * @param frames ordered keyframes
     * @param period final tick
     * @param interval sample interval
     * @param loop whether the timeline repeats
     */
    private static void validateKeyframes(List<Keyframe> frames, int period, int interval, boolean loop) {
        if (frames.size() < 2 || frames.size() > 32 || frames.getFirst().tick() != 0 || frames.getLast().tick() != period)
            throw new IllegalArgumentException("Keyframes must start at zero and end at Period_Ticks");
        for (int i = 1; i < frames.size(); i++) {
            Keyframe from = frames.get(i - 1), to = frames.get(i);
            int duration = to.tick() - from.tick();
            // Smooth easing has a derivative below 1.6; bound each sampled angular step conservatively.
            if (duration <= 0 || Math.abs(to.pose().yaw() - from.pose().yaw()) * interval * 1.6 / duration >= 180)
                throw new IllegalArgumentException("Unordered or too-fast rotation keyframes");
        }
        if (loop) {
            Pose first = frames.getFirst().pose(), last = frames.getLast().pose();
            if (first.scale() != last.scale() || first.offsetY() != last.offsetY() || Math.IEEEremainder(last.yaw() - first.yaw(), 360) != 0)
                throw new IllegalArgumentException("Looping keyframes must return to the initial pose");
        }
    }

    /**
     * Samples the current segment using the destination keyframe's configured easing.
     * @param tick timeline-local tick
     * @return interpolated relative pose
     */
    private Pose interpolate(long tick) {
        for (int i = 1; i < keyframes.size(); i++) {
            Keyframe from = keyframes.get(i - 1), to = keyframes.get(i);
            if (tick > to.tick()) continue;
            double fraction = (tick - from.tick()) / (double) (to.tick() - from.tick());
            double t = to.easing().apply(fraction);
            return new Pose(lerp(from.pose().scale(), to.pose().scale(), t), lerp(from.pose().offsetY(), to.pose().offsetY(), t),
                    lerp(from.pose().yaw(), to.pose().yaw(), t));
        }
        return keyframes.getLast().pose();
    }

    /**
     * Interpolates one bounded scalar channel.
     * @param from start value
     * @param to end value
     * @param t eased fraction
     * @return interpolated value
     */
    private static double lerp(double from, double to, double t) { return from + (to - from) * t; }

    /** @return whether the timeline changes at least one visual channel */
    public boolean animated() {
        if (preset != Preset.KEYFRAME) return amplitude != 0;
        Pose first = keyframes.getFirst().pose();
        return keyframes.stream().anyMatch(frame -> !frame.pose().equals(first));
    }

    /** Native interpolation segment easing choices. */
    public enum Easing {
        LINEAR, SMOOTHSTEP, SINE_IN_OUT;

        /**
         * Applies bounded easing to one segment.
         * @param fraction linear progress from zero to one
         * @return eased progress
         */
        private double apply(double fraction) {
            return switch (this) {
                case LINEAR -> fraction;
                case SMOOTHSTEP -> fraction * fraction * (3 - 2 * fraction);
                case SINE_IN_OUT -> (1 - Math.cos(Math.PI * fraction)) * .5;
            };
        }
    }

    /** A single relative item pose in a validated timeline. */
    public record Keyframe(int tick, Pose pose, Easing easing) {
        /**
         * Validates a keyframe independently of its surrounding timeline.
         * @param tick timeline position
         * @param pose relative model pose
         * @param easing easing from the previous keyframe to this one
         */
        public Keyframe {
            if (tick < 0 || tick > 12000) throw new IllegalArgumentException("Invalid keyframe tick");
            Objects.requireNonNull(pose);
            Objects.requireNonNull(easing);
        }
    }

    /**
     * @param elapsedTicks elapsed ticks
     * @return whether a non-repeating animation has reached its final pose
     */
    public boolean finished(long elapsedTicks) { return !loop && elapsedTicks >= periodTicks; }

    /** Relative item scale, vertical logical offset, and yaw rotation in degrees. */
    public record Pose(double scale, double offsetY, double yaw) {
        public static final Pose IDENTITY = new Pose(1, 0, 0);

        /**
         * Rejects unbounded or non-finite visual poses.
         * @param scale relative item scale
         * @param offsetY vertical logical offset
         * @param yaw yaw in degrees
         */
        public Pose {
            if (!Double.isFinite(scale) || scale < .5 || scale > 1.5 || !Double.isFinite(offsetY) || Math.abs(offsetY) > 100
                    || !Double.isFinite(yaw) || Math.abs(yaw) > 3600) throw new IllegalArgumentException("Invalid relative model pose");
        }
    }
}
