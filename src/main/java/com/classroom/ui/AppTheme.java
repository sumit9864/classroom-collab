package com.classroom.ui;

import javafx.css.PseudoClass;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Tooltip;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;

/** Each window owns its theme. Switching appearance never changes session data. */
final class AppTheme {
    private static final PseudoClass DARK = PseudoClass.getPseudoClass("dark");
    static {
        for (String file : new String[]{"DMSans_400Regular", "DMSans_700Bold"}) {
            var url = AppTheme.class.getResource("/fonts/" + file + ".ttf");
            if (url != null) Font.loadFont(url.toExternalForm(), 14);
        }
    }

    private boolean dark;
    private final Button toggle = new Button();

    AppTheme(boolean dark) {
        this.dark = dark;
        toggle.setId("theme-switch");
        toggle.getStyleClass().add("theme-switch");
    }

    Button toggle() { return toggle; }
    boolean dark() { return dark; }
    String sheet() { return AppTheme.class.getResource(dark ? "/theme-dark.css" : "/theme-light.css").toExternalForm(); }

    void install(Scene scene, WhiteboardPane... boards) {
        toggle.setOnAction(e -> {
            dark = !dark;
            apply(scene, boards);
        });
        apply(scene, boards);
    }

    private void apply(Scene scene, WhiteboardPane[] boards) {
        String common = AppTheme.class.getResource("/app.css").toExternalForm();
        if (boards.length == 0) scene.getStylesheets().setAll(common);
        else scene.getStylesheets().setAll(sheet(), common);
        scene.getRoot().pseudoClassStateChanged(DARK, dark);
        String title = dark ? "Use light mode" : "Use dark mode";
        toggle.setGraphic((dark ? Glyph.SUN : Glyph.MOON).view(21));
        toggle.setAccessibleText(title);
        toggle.setTooltip(new Tooltip(title));
        for (var board : boards) {
            board.setCanvasBgColor(dark ? Color.web("#1a2035") : Color.WHITE,
                    dark ? "#0d1525" : "#f5f8fd");
        }
    }
}
