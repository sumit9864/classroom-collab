package com.classroom.model;

import java.io.Serializable;
import java.util.List;

public class StrokeData implements Serializable {
    private static final long serialVersionUID = 2L;

    // Raw samples in logical canvas coordinates, independent of local zoom.
    private final List<double[]> points;

    private final String colorHex;    // hex color string, e.g. "#000000"
    private final double strokeWidth; // logical width in pixels (2.0, 4.0, 8.0)
    private final boolean annotation; // false = whiteboard layer, true = annotation layer

    public StrokeData(List<double[]> points, String colorHex,
                      double strokeWidth, boolean annotation) {
        this.points      = points;
        this.colorHex    = colorHex;
        this.strokeWidth = strokeWidth;
        this.annotation  = annotation;
    }

    public List<double[]> getPoints()    { return points; }
    public String getColorHex()          { return colorHex; }
    public double getStrokeWidth()       { return strokeWidth; }
    public boolean isEraser() { return "#00000000".equals(colorHex); }
    public boolean isAnnotation()        { return annotation; }
}
