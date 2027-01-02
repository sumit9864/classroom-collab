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
    PREVIOUS("M15 5 L8 12 15 19"),
    FORWARD("M9 5 L16 12 9 19"),
    PAGES("M3 3 H10 V10 H3 Z M14 3 H21 V10 H14 Z M3 14 H10 V21 H3 Z M14 14 H21 V21 H14 Z"),
    MORE("M3 12 H4 M11.5 12 H12.5 M20 12 H21"),
    NEXT("M3 12 H21 M14 5 L21 12 14 19"),
    FIT("M3 9 V3 H9 M15 3 H21 V9 M21 15 V21 H15 M9 21 H3 V15 M3 3 L10 10 M21 21 L14 14"),
    PLUS("M4 12 H20 M12 4 V20"),
    MINUS("M4 12 H20"),
    SELECT("M4 3 L21 11 13 13 10 21 Z"),
    PEN("M3 21 L4 16 17 3 Q18 2 19 3 L21 5 Q22 6 21 7 L8 20 Z M15 5 L19 9"),
    ERASER("M7 20 L2 15 Q1 14 2 13 L12 3 Q13 2 14 3 L21 10 Q22 11 21 12 L13 20 Z M7 8 L16 17 M13 20 H22"),
    RECT("M5 4 H19 Q22 4 22 7 V17 Q22 20 19 20 H5 Q2 20 2 17 V7 Q2 4 5 4 Z"),
    ELLIPSE("M22 12 A10 7 0 1 1 2 12 A10 7 0 1 1 22 12"),
    LINE("M4 20 L20 4"),
    ARROW("M4 20 L20 4 M7 4 H20 V17"),
    TEXT("M4 7 V4 H20 V7 M12 4 V20 M8 20 H16"),
    DELETE("M3 6 H21 M9 6 V3 H15 V6 M5 6 L6 21 H18 L19 6 M10 10 V17 M14 10 V17"),
    CHECK("M4 12 L9 17 20 6"),
    UNDO("M9 4 L3 10 9 16 M3 10 H15 C23 10 23 21 15 21 H11"),
    REDO("M15 4 L21 10 15 16 M21 10 H9 C1 10 1 21 9 21 H13"),
    LAYERS("M2 7 L12 2 22 7 12 12 Z M2 12 L12 17 22 12 M2 17 L12 22 22 17");

    private final String path;
    Glyph(String path) { this.path = path; }

    StackPane view(int size) {
        SVGPath icon = new SVGPath();
        icon.setContent(path);
        icon.setFill(null);
        icon.setStrokeLineCap(StrokeLineCap.ROUND);
        icon.setStrokeLineJoin(StrokeLineJoin.ROUND);
        icon.getStyleClass().add(this == BRAND ? "brand-symbol" : "glyph");
        icon.setStrokeWidth(this == BRAND ? 4 : this == MORE ? 3 : 1.9);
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
