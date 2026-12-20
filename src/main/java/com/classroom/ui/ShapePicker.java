package com.classroom.ui;

import com.classroom.model.ShapeData;
import java.awt.geom.Line2D;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/** Resolve a click in logical board coordinates, independent of JavaFX paint order. */
final class ShapePicker {
    private ShapePicker() {}

    static ShapeData pick(Collection<ShapeData> shapes, double x, double y,
                          double scale, String selected, boolean cycle) {
        List<ShapeData> hits = new ArrayList<>();
        for (ShapeData s : shapes) {
            double dx = x - s.getX(), dy = y - s.getY();
            double w = s.getW(), h = s.getH();
            double pad = Math.max(4 / scale, s.getStrokeWidth() / 2);
            boolean inside = switch (s.getType()) {
                case LINE, ARROW -> Line2D.ptSegDist(0, 0, w, h, dx, dy) <= pad;
                case ELLIPSE -> Math.hypot((dx - w / 2) / (w / 2 + pad),
                        (dy - h / 2) / (h / 2 + pad)) <= 1;
                case RECT, TEXT -> dx >= -pad && dy >= -pad && dx <= w + pad && dy <= h + pad;
            };
            if (inside) hits.add(s);
        }
        if (hits.isEmpty()) return null;
        // Prefer thin lines and smaller nested objects. Break ties front to back.
        Collections.reverse(hits);
        hits.sort(Comparator.comparingDouble(s -> switch (s.getType()) {
            case LINE, ARROW -> 0;
            default -> s.getW() * s.getH();
        }));
        if (cycle) {
            for (int i = 0; i < hits.size(); i++) {
                if (hits.get(i).getId().equals(selected)) return hits.get((i + 1) % hits.size());
            }
        }
        return hits.get(0);
    }
}
