package org.broken.arrow.library.menu.core;

import java.util.Objects;

/** Immutable screen-like plane with pure Java ray intersection math. */
public record CanvasGeometry(Vec center, Vec right, Vec up, Vec normal, double width, double height,
                             int canvasWidth, int canvasHeight) {
    /**
     * Validates an orthonormal plane and its logical canvas.
     * @param center world-space center
     * @param right unit vector pointing right
     * @param up unit vector pointing up
     * @param normal unit vector facing the viewer
     * @param width world width
     * @param height world height
     * @param canvasWidth logical width
     * @param canvasHeight logical height
     */
    public CanvasGeometry {
        Objects.requireNonNull(center);
        Objects.requireNonNull(right);
        Objects.requireNonNull(up);
        Objects.requireNonNull(normal);
        if (!Double.isFinite(width) || !Double.isFinite(height) || width <= 0 || height <= 0
                || canvasWidth <= 0 || canvasHeight <= 0
                || Math.abs(right.dot(right) - 1) > 1e-6 || Math.abs(up.dot(up) - 1) > 1e-6
                || Math.abs(normal.dot(normal) - 1) > 1e-6 || Math.abs(right.dot(up)) > 1e-6
                || Math.abs(right.cross(up).dot(normal) - 1) > 1e-6)
            throw new IllegalArgumentException("Invalid canvas basis");
    }

    /**
     * Creates a plane looking back toward the viewer, including vertical pitch.
     * @param eye opening eye position
     * @param direction opening view direction
     * @param distance distance from eye to center
     * @param width world width
     * @param height world height
     * @param canvasWidth logical width
     * @param canvasHeight logical height
     * @return anchored canvas
     */
    public static CanvasGeometry facing(Vec eye, Vec direction, double distance, double width, double height,
                                        int canvasWidth, int canvasHeight) {
        if (!Double.isFinite(distance) || distance <= 0) throw new IllegalArgumentException("Invalid distance");
        Vec forward = direction.unit();
        Vec reference = Math.abs(forward.y()) > .999 ? new Vec(0, 0, 1) : new Vec(0, 1, 0);
        Vec right = forward.cross(reference).unit();
        Vec up = right.cross(forward).unit();
        return new CanvasGeometry(eye.add(forward.scale(distance)), right, up, forward.scale(-1),
                width, height, canvasWidth, canvasHeight);
    }

    /**
     * Projects logical coordinates and depth into world space.
     * @param x logical horizontal position
     * @param y logical downward position
     * @param depth world offset toward viewer
     * @return world position
     */
    public Vec point(double x, double y, double depth) {
        return center.add(right.scale((x / canvasWidth - .5) * width))
                .add(up.scale((.5 - y / canvasHeight) * height)).add(normal.scale(depth));
    }

    /**
     * Intersects a forward ray with the front of the canvas.
     * @param eye ray origin
     * @param direction ray direction
     * @param reach maximum distance
     * @return logical point, or null for a miss
     */
    public Hit intersect(Vec eye, Vec direction, double reach) {
        if (!Double.isFinite(reach) || reach <= 0) return null;
        Vec ray = direction.unit();
        double denominator = ray.dot(normal);
        if (denominator >= -1e-8) return null;
        double distance = center.subtract(eye).dot(normal) / denominator;
        if (distance < 0 || distance > reach) return null;
        Vec delta = eye.add(ray.scale(distance)).subtract(center);
        double x = (delta.dot(right) / width + .5) * canvasWidth;
        double y = (.5 - delta.dot(up) / height) * canvasHeight;
        return x >= 0 && x < canvasWidth && y >= 0 && y < canvasHeight ? new Hit(x, y, distance) : null;
    }

    /** Logical rectangular bounds; right and bottom edges are exclusive. */
    public record Rect(double x, double y, double width, double height) {
        /**
         * @param x left
         * @param y top
         * @param width positive width
         * @param height positive height
         */
        public Rect {
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(width) || !Double.isFinite(height)
                    || width <= 0 || height <= 0) throw new IllegalArgumentException("Invalid rectangle");
        }

        /**
         * @param px horizontal coordinate
         * @param py vertical coordinate
         * @return whether contained
         */
        public boolean contains(double px, double py) {
            return px >= x && px < x + width && py >= y && py < y + height;
        }
    }

    /**
     * @param x logical x
     * @param y logical y
     * @param distance ray distance
     */
    public record Hit(double x, double y, double distance) { }

    /** Immutable finite vector. */
    public record Vec(double x, double y, double z) {
        /**
         * @param x world x
         * @param y world y
         * @param z world z
         */
        public Vec {
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z))
                throw new IllegalArgumentException("Non-finite vector");
        }

        /**
         * @param other vector
         * @return sum
         */
        public Vec add(Vec other) { return new Vec(x + other.x, y + other.y, z + other.z); }
        /**
         * @param other vector
         * @return difference
         */
        public Vec subtract(Vec other) { return new Vec(x - other.x, y - other.y, z - other.z); }
        /**
         * @param factor scale
         * @return scaled vector
         */
        public Vec scale(double factor) { return new Vec(x * factor, y * factor, z * factor); }
        /**
         * @param other vector
         * @return dot product
         */
        public double dot(Vec other) { return x * other.x + y * other.y + z * other.z; }
        /**
         * @param other vector
         * @return cross product
         */
        public Vec cross(Vec other) { return new Vec(y * other.z - z * other.y, z * other.x - x * other.z, x * other.y - y * other.x); }
        /**
         * @return unit vector
         * @throws IllegalArgumentException for a zero vector
         */
        public Vec unit() {
            double length = Math.sqrt(dot(this));
            if (!Double.isFinite(length) || length < 1e-12) throw new IllegalArgumentException("Invalid direction");
            return scale(1 / length);
        }
    }
}
