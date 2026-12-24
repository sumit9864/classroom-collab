package com.classroom.ui;

import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TextArea;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.text.Font;

import java.util.HashMap;
import java.util.Map;
import java.util.function.DoubleConsumer;

/** Local display preferences. Selecting a tab never changes another tab or sends a message. */
final class ZoomBar extends HBox {
    private static final String CODE_FONT = loadCodeFont();

    private static String loadCodeFont() {
        var url = ZoomBar.class.getResource("/fonts/MapleMono-Regular.woff");
        if (url != null) {
            Font font = Font.loadFont(url.toExternalForm(), 14);
            if (font != null) return font.getFamily();
        }
        return "Monospaced";
    }

    private static final int MIN = 50, MAX = 300, STEP = 10;
    private final Button minus = new Button("", Glyph.MINUS.view(19));
    private final Button reset = new Button("100%");
    private final Button plus = new Button("", Glyph.PLUS.view(19));
    private final Map<Tab, Integer> levels = new HashMap<>();
    private final Map<Tab, DoubleConsumer> targets = new HashMap<>();
    private final TabPane tabs;

    ZoomBar(TabPane tabs) {
        super(6);
        this.tabs = tabs;
        setAlignment(Pos.CENTER_RIGHT);
        minus.setId("zoom-out");
        plus.setId("zoom-in");
        reset.setId("zoom-reset");
        reset.setMinWidth(56);
        minus.setAccessibleText("Zoom out");
        plus.setAccessibleText("Zoom in");
        minus.setTooltip(new Tooltip("Zoom out"));
        plus.setTooltip(new Tooltip("Zoom in"));
        reset.setTooltip(new Tooltip("Reset this tab to 100%"));
        reset.setAccessibleText("Reset zoom to 100 percent");
        minus.setOnAction(e -> change(-STEP));
        plus.setOnAction(e -> change(STEP));
        reset.setOnAction(e -> change(0));
        getChildren().addAll(minus, reset, plus);
        tabs.getSelectionModel().selectedItemProperty().addListener((obs, old, next) -> refresh());
    }

    void register(Tab tab, DoubleConsumer target) {
        levels.put(tab, 100);
        targets.put(tab, target);
        target.accept(1);
        refresh();
    }

    void registerCode(Tab tab, TextArea code, TextArea numbers) {
        numbers.getStyleClass().add("line-numbers");
        numbers.setMouseTransparent(true);
        code.scrollTopProperty().addListener((o, old, value) -> numbers.setScrollTop(value.doubleValue()));
        numbers.setMinWidth(Region.USE_PREF_SIZE);
        numbers.setMaxWidth(Region.USE_PREF_SIZE);
        numbers.textProperty().addListener((obs, old, value) -> sizeGutter(numbers));
        register(tab, zoom -> {
            Font font = Font.font(CODE_FONT, 14 * zoom);
            double line = code.getScrollTop() / code.getFont().getSize();
            code.setFont(font);
            numbers.setFont(font);
            sizeGutter(numbers);
            code.setScrollTop(line * font.getSize());
        });
    }

    private static void sizeGutter(TextArea numbers) {
        int digits = Integer.toString(numbers.getParagraphs().size()).length();
        numbers.setPrefWidth(Math.ceil(18 + Math.max(3, digits) * numbers.getFont().getSize() * 0.65));
    }

    private void change(int delta) {
        Tab tab = tabs.getSelectionModel().getSelectedItem();
        if (!targets.containsKey(tab)) return;
        int value = delta == 0 ? 100 : Math.max(MIN, Math.min(MAX, levels.get(tab) + delta));
        levels.put(tab, value);
        targets.get(tab).accept(value / 100.0);
        refresh();
    }

    private void refresh() {
        int percent = levels.getOrDefault(tabs.getSelectionModel().getSelectedItem(), 100);
        reset.setText(percent + "%");
        minus.setDisable(percent <= MIN);
        plus.setDisable(percent >= MAX);
    }
}
