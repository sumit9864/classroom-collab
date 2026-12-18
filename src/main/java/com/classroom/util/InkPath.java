package com.classroom.util;

import java.awt.geom.Path2D;
import java.util.List;

/** Streaming solid-pen geometry in logical board units. A preview can consume
 * only new samples. A replay of the whole stroke follows the same curve. */
public final class InkPath {
    private boolean started;
    private double filteredX, filteredY, x, y, tipX, tipY, lastX, lastY;

    public void append(Path2D.Double path, double px, double py) {
        if (!started) {
            started = true;
            filteredX = x = tipX = lastX = px;
            filteredY = y = tipY = lastY = py;
            path.moveTo(px, py);
            return;
        }
        if (px == lastX && py == lastY) return;
        // Keep deliberate sharp reversals in handwriting.
        double ax = lastX - x, ay = lastY - y;
        double bx = px - lastX, by = py - lastY;
        double a = Math.hypot(ax, ay), b = Math.hypot(bx, by);
        if (a > 2 && b > 3 && ax * bx + ay * by < -0.5 * a * b) {
            if (path.getCurrentPoint() == null) path.moveTo(tipX, tipY);
            path.quadTo(x, y, lastX, lastY);
            filteredX = x = tipX = lastX;
            filteredY = y = tipY = lastY;
        }
        lastX = px;
        lastY = py;
        // Two smoothing passes reduce pixel jitter. Limit each pass to two pixels of lag.
        double gain = gain(px - filteredX, py - filteredY);
        filteredX += (px - filteredX) * gain;
        filteredY += (py - filteredY) * gain;
        gain = gain(filteredX - x, filteredY - y);
        double nx = x + gain * (filteredX - x);
        double ny = y + gain * (filteredY - y);
        // Join quadratic segments on their shared tangent. Bound the rounding
        // distance on long, sparsely sampled segments.
        double fraction = Math.min(0.5, 8 / Math.max(1, Math.hypot(nx - x, ny - y)));
        if (path.getCurrentPoint() == null) path.moveTo(tipX, tipY);
        path.quadTo(x, y, x + fraction * (nx - x), y + fraction * (ny - y));
        tipX = nx - fraction * (nx - x);
        tipY = ny - fraction * (ny - y);
        if (fraction < 0.5) path.lineTo(tipX, tipY);
        x = nx;
        y = ny;
    }

    private static double gain(double dx, double dy) {
        return Math.max(0.38, 1 - 2 / Math.max(1, Math.hypot(dx, dy)));
    }

    public static Path2D.Double curve(List<double[]> points) {
        InkPath ink = new InkPath();
        Path2D.Double path = new Path2D.Double();
        for (double[] p : points) ink.append(path, p[0], p[1]);
        if (ink.started) path.quadTo(ink.x, ink.y, ink.lastX, ink.lastY);
        return path;
    }
}
