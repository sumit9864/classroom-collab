package com.classroom.ui;

import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TextArea;
import javafx.scene.control.Tooltip;
import javafx.scene.control.ToggleButton;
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
    private final ToggleButton fit = new ToggleButton("Fit", Glyph.FIT.view(16));
    private Tab boardTab;
    private ZoomView boardView;
    private final Button minus = new Button("", Glyph.MINUS.view(19));
    private final Button reset = new Button("100%");
    private final Button plus = new Button("", Glyph.PLUS.view(19));
    private final Map<Tab, Integer> levels = new HashMap<>();
    private final Map<Tab, DoubleConsumer> targets = new HashMap<>();
    private final TabPane tabs;

    ZoomBar(TabPane tabs) {
        super(3);
        this.tabs = tabs;
        setAlignment(Pos.CENTER_RIGHT);
        minus.setId("zoom-out");
        plus.setId("zoom-in");
        reset.setId("zoom-reset");
        reset.setMinWidth(58);
        fit.setId("zoom-fit");
        fit.setAccessibleText("Fit entire whiteboard");
        fit.setTooltip(new Tooltip("Keep the whole whiteboard in view"));
        fit.setOnAction(e -> {
            boardView.fitBoard();
            refresh();
        });
        minus.setAccessibleText("Zoom out");
        plus.setAccessibleText("Zoom in");
        minus.setTooltip(new Tooltip("Zoom out"));
        plus.setTooltip(new Tooltip("Zoom in"));
        reset.setTooltip(new Tooltip("Reset this tab to 100%"));
        reset.setAccessibleText("Reset zoom to 100 percent");
        minus.setOnAction(e -> change(-STEP));
        plus.setOnAction(e -> change(STEP));
        reset.setOnAction(e -> change(0));
        getChildren().addAll(minus, fit, reset, plus);
        tabs.getSelectionModel().selectedItemProperty().addListener((obs, old, next) -> refresh());
    }

    void register(Tab tab, DoubleConsumer target) {
        levels.put(tab, 100);
        targets.put(tab, target);
        target.accept(1);
        refresh();
    }

    void registerBoard(Tab tab, ZoomView view) {
        boardView = view;
        boardTab = tab;
        targets.put(tab, view::setZoom);
        view.fittedScaleProperty().addListener((o, old, scale) -> {
            if (tabs.getSelectionModel().getSelectedItem() == boardTab) refresh();
        });
        view.fitBoard();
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
        // The first manual step moves in the requested direction from the
        // displayed Fit percentage. Subsequent steps stay on the 10% grid.
        int percent = percentage(tab);
        int next = delta > 0 ? (percent / STEP + 1) * STEP : ((percent - 1) / STEP) * STEP;
        int value = delta == 0 ? 100 : Math.max(MIN, Math.min(MAX, next));
        levels.put(tab, value);
        targets.get(tab).accept(value / 100.0);
        refresh();
    }

    private int percentage(Tab tab) {
        if (boardView != null && tab == boardTab && boardView.isFittingBoard())
            return (int) Math.round(100 * boardView.fittedScaleProperty().get());
        return levels.getOrDefault(tab, 100);
    }

    private void refresh() {
        Tab tab = tabs.getSelectionModel().getSelectedItem();
        boolean board = boardView != null && tab == boardTab;
        fit.setVisible(board);
        fit.setManaged(board);
        fit.setSelected(board && boardView.isFittingBoard());
        int percent = percentage(tab);
        reset.setText(percent + "%");
        minus.setDisable(percent <= MIN);
        plus.setDisable(percent >= MAX);
    }
}
