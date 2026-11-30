package org.broken.arrow.library.menu.core;

import org.broken.arrow.library.menu.core.CanvasGeometry.Rect;

/** Immutable similarity transform in logical canvas coordinates (X right, Y down). */
public record PlaneTransform(double a, double b, double tx, double ty) {
    /**
     * Validates a finite, invertible uniform scale and rotation.
     * @param a scale times cosine
     * @param b scale times sine
     * @param tx horizontal translation
     * @param ty vertical translation
     */
    public PlaneTransform {
        double scale = Math.hypot(a, b);
        if (!Double.isFinite(scale) || scale < .0001 || scale > 64 || !Double.isFinite(tx) || !Double.isFinite(ty))
            throw new IllegalArgumentException("Invalid planar transform");
    }

    /** @return an unchanged coordinate system */
    public static PlaneTransform identity() { return new PlaneTransform(1, 0, 0, 0); }

    /** @return uniform scale */
    public double scale() { return Math.hypot(a, b); }

    /** @return clockwise logical rotation in radians */
    public double angle() { return Math.atan2(b, a); }

    /** @return whether the logical coordinate system has nonzero rotation */
    public boolean rotated() { return Math.abs(b) > 1e-9 || a < 0; }

    /**
     * Transforms a logical point.
     * @param x horizontal coordinate
     * @param y vertical coordinate
     * @return transformed coordinate pair
     */
    public Point apply(double x, double y) { return new Point(a * x - b * y + tx, b * x + a * y + ty); }

    /**
     * Maps a transformed point back to its original rectangle.
     * @param x transformed horizontal coordinate
     * @param y transformed vertical coordinate
     * @return original coordinate pair
     */
    public Point inverse(double x, double y) {
        double dx = x - tx, dy = y - ty, divisor = a * a + b * b;
        return new Point((a * dx + b * dy) / divisor, (-b * dx + a * dy) / divisor);
    }

    /**
     * Composes the parent transform with a child transform in untransformed coordinates.
     * @param child local child transform
     * @return combined transform
     */
    public PlaneTransform compose(PlaneTransform child) {
        Point offset = apply(child.tx, child.ty);
        return new PlaneTransform(a * child.a - b * child.b, b * child.a + a * child.b, offset.x(), offset.y());
    }

    /**
     * Rebases a cell-local transform into absolute grid coordinates.
     * @param x cell horizontal offset
     * @param y cell vertical offset
     * @return transform acting on absolute coordinates
     */
    public PlaneTransform shifted(double x, double y) {
        return new PlaneTransform(a, b, tx + x - a * x + b * y, ty + y - b * x - a * y);
    }

    /**
     * Computes the enclosing rectangle of a transformed rectangle.
     * @param bounds original bounds
     * @return axis-aligned enclosure
     */
    public Rect bounds(Rect bounds) {
        Point center = apply(bounds.x() + bounds.width() * .5, bounds.y() + bounds.height() * .5);
        double width = Math.abs(a) * bounds.width() + Math.abs(b) * bounds.height();
        double height = Math.abs(b) * bounds.width() + Math.abs(a) * bounds.height();
        return new Rect(center.x() - width * .5, center.y() - height * .5, width, height);
    }

    /**
     * Tests a rotated/scaled rectangle using inverse transformation instead of its bounding box.
     * @param bounds original rectangle
     * @param x transformed horizontal coordinate
     * @param y transformed vertical coordinate
     * @return whether the point hits the original component
     */
    public boolean contains(Rect bounds, double x, double y) {
        Point point = inverse(x, y);
        return bounds.contains(point.x(), point.y());
    }

    /** Logical point. */
    public record Point(double x, double y) { }

    /** Local transform relative to a component's own rectangle and fractional pivot. */
    public record Local(double scale, double rotation, double pivotX, double pivotY, double offsetX, double offsetY) {
        /**
         * Validates a bounded local transform.
         * @param scale uniform scale
         * @param rotation clockwise degrees
         * @param pivotX horizontal pivot fraction
         * @param pivotY vertical pivot fraction
         * @param offsetX logical horizontal translation
         * @param offsetY logical vertical translation
         */
        public Local {
            if (!Double.isFinite(scale) || scale < .05 || scale > 8 || !Double.isFinite(rotation) || Math.abs(rotation) > 3600
                    || !Double.isFinite(pivotX) || pivotX < 0 || pivotX > 1 || !Double.isFinite(pivotY) || pivotY < 0 || pivotY > 1
                    || !Double.isFinite(offsetX) || !Double.isFinite(offsetY)) throw new IllegalArgumentException("Invalid local transform");
        }

        /** @return unchanged local geometry */
        public static Local identity() { return new Local(1, 0, .5, .5, 0, 0); }

        /**
         * Resolves the transform around the specified component pivot.
         * @param bounds untransformed component bounds
         * @return resolved planar transform
         */
        public PlaneTransform resolve(Rect bounds) {
            double x = bounds.x() + bounds.width() * pivotX, y = bounds.y() + bounds.height() * pivotY;
            double radians = Math.toRadians(Math.IEEEremainder(rotation, 360));
            double a = scale * Math.cos(radians), b = scale * Math.sin(radians);
            return new PlaneTransform(a, b, x - a * x + b * y + offsetX, y - b * x - a * y + offsetY);
        }
    }
}
