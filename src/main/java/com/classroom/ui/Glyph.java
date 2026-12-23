package com.classroom.ui;

import javafx.scene.Group;
import javafx.scene.layout.StackPane;
import javafx.scene.shape.SVGPath;
import javafx.scene.shape.StrokeLineCap;
import javafx.scene.shape.StrokeLineJoin;

/** Vector icons share the control's text color through app.css. */
enum Glyph {
    BRAND("M22 6 C16 -2 3 1 3 10 C3 19 15 22 22 14 M34 12 C28 4 15 7 15 16 C15 25 27 28 34 20"),
    TEACHER("M1 9 L12 3 23 9 12 15 Z M5 12 V17 L12 21 19 17 V12 M23 9 V15"),
    USERS("M13 7 A4 4 0 1 1 5 7 A4 4 0 1 1 13 7 M2 21 V19 C2 13 16 13 16 19 V21 M17 3 C22 4 22 10 17 11 M19 15 Q23 16 22 21"),
    BOARD("M2 3 H22 V18 H2 Z M12 18 V22 M8 22 H16 M6 13 L10 9 13 11 18 7"),
    SLIDES("M2 3 H22 V17 H2 Z M12 17 V21 M8 21 H16 M10 7 L15 10 10 13 Z"),
    CODE("M7 7 L2 12 7 17 M17 7 L22 12 17 17 M14 3 L10 21"),
    FILES("M2 6 V4 H9 L12 7 H22 V20 H2 Z"),
    OPEN("M5 10 H19 V21 H5 Z M8 10 V7 C8 1 16 1 16 7 M12 14 V17"),
    LOCK("M5 10 H19 V21 H5 Z M8 10 V7 C8 1 16 1 16 7 V10 M12 14 V17"),
    WIFI("M2 8 Q12 -1 22 8 M5 12 Q12 5 19 12 M9 16 Q12 13 15 16 M12 19 V20"),
    MOON("M21 15 A10 10 0 0 1 9 3 A10 10 0 0 0 21 15 Z"),
    SUN("M17 12 A5 5 0 1 1 7 12 A5 5 0 1 1 17 12 M12 1 V4 M12 20 V23 M1 12 H4 M20 12 H23 M4 4 L6 6 M18 18 L20 20 M4 20 L6 18 M18 6 L20 4"),
    CLOSE("M5 5 L19 19 M19 5 L5 19"),
    NEXT("M3 12 H21 M14 5 L21 12 14 19"),
    PLUS("M4 12 H20 M12 4 V20"),
    MINUS("M4 12 H20");

    private final String path;
    Glyph(String path) { this.path = path; }

    StackPane view(int size) {
        SVGPath icon = new SVGPath();
        icon.setContent(path);
        icon.setFill(null);
        icon.setStrokeLineCap(StrokeLineCap.ROUND);
        icon.setStrokeLineJoin(StrokeLineJoin.ROUND);
        icon.getStyleClass().add(this == BRAND ? "brand-symbol" : "glyph");
        icon.setStrokeWidth(this == BRAND ? 4 : 1.9);
        double factor = size / (this == BRAND ? 36.0 : 24.0);
        icon.setScaleX(factor);
        icon.setScaleY(factor);
        StackPane frame = new StackPane(new Group(icon));
        frame.setMinSize(size, size);
        frame.setPrefSize(size, size);
        frame.setMaxSize(size, size);
        frame.setMouseTransparent(true);
        return frame;
    }
}
