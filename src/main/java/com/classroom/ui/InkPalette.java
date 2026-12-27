package com.classroom.ui;

import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.canvas.Canvas;
import javafx.scene.control.*;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.shape.Circle;
import javafx.scene.layout.StackPane;
import javafx.scene.shape.ArcType;

import java.util.function.Consumer;

/** Continuous grid of ink swatches shared by the board and slide tools. */
final class InkPalette extends MenuButton {
    private static final int CELL = 22, COLS = 13, ROWS = 10;
    private final Canvas grid = new Canvas(COLS * CELL, ROWS * CELL);
    private final Circle chip = new Circle(10, Color.BLACK);
    private final StackPane custom = new StackPane(chip, Glyph.CHECK.view(14));
    private final TextField hex = new TextField();
    private final Consumer<Color> onPick;
    private int selected = 0, hover = -1;

    InkPalette(Consumer<Color> onPick) {
        this.onPick = onPick;
        setId("ink-palette");
        Canvas spectrum = new Canvas(20, 20);
        var g = spectrum.getGraphicsContext2D();
        for (int i = 0; i < 36; i++) {
            g.setFill(Color.hsb(i * 10, .95, .97));
            g.fillArc(0, 0, 20, 20, i * 10, 12, ArcType.ROUND);
        }
        g.setFill(Color.WHITE);
        g.fillOval(6.5, 6.5, 7, 7);
        setGraphic(new StackPane(spectrum, custom));
        setTooltip(new Tooltip("More colors and custom hex"));
        setAccessibleText("More ink colors");
        grid.setId("ink-grid");
        grid.setFocusTraversable(true);
        grid.setAccessibleText("Ink colors. Choose with arrow keys and Enter");
        grid.setStyle("-fx-cursor: hand;");
        grid.setOnMouseMoved(e -> highlight(cell(e.getX(), e.getY())));
        grid.setOnMouseExited(e -> highlight(-1));
        grid.setOnMouseClicked(e -> {
            int index = cell(e.getX(), e.getY());
            if (index >= 0 && e.getButton() == MouseButton.PRIMARY) choose(colorAt(index));
        });
        grid.setOnKeyPressed(e -> {
            int index = Math.max(0, hover < 0 ? selected : hover);
            switch (e.getCode()) {
                case UP -> index -= COLS;
                case DOWN -> index += COLS;
                case LEFT -> index--;
                case RIGHT -> index++;
                case ENTER, SPACE -> { choose(colorAt(index)); e.consume(); return; }
                default -> { return; }
            }
            highlight(Math.min(COLS * ROWS - 1, Math.max(0, index)));
            e.consume();
        });
        hex.setId("ink-hex");
        hex.setPromptText("#RRGGBB");
        hex.setAccessibleText("Custom hexadecimal ink color");
        hex.setPrefColumnCount(8);
        Button apply = new Button("Apply");
        apply.disableProperty().bind(javafx.beans.binding.Bindings.createBooleanBinding(
                () -> !hex.getText().trim().matches("#?[a-fA-F0-9]{6}"), hex.textProperty()));
        apply.setOnAction(e -> choose(Color.web("#" + hex.getText().trim().replace("#", ""))));
        hex.setOnAction(e -> apply.fire());
        HBox footer = new HBox(10, new Label("Hex"), hex, apply);
        footer.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(hex, javafx.scene.layout.Priority.ALWAYS);
        VBox panel = new VBox(10, grid, footer);
        panel.setPadding(new Insets(6));
        getItems().add(new CustomMenuItem(panel, false));
        setOnShowing(e -> {
            hover = -1;
            hex.setText(toHex((Color) chip.getFill()));
            paint();
        });
        setOnShown(e -> {
            var popup = getItems().get(0).getParentPopup();
            var window = getScene().getWindow();
            var bounds = localToScreen(getBoundsInLocal());
            if (popup != null && bounds != null) {
                double top = window.getY() + 5;
                double bottom = window.getY() + window.getHeight() - popup.getHeight() - 5;
                popup.setY(Math.max(top, Math.min(bottom, bounds.getCenterY() - popup.getHeight()/2)));
            }
            grid.requestFocus();
        });
    }

    private static int cell(double x, double y) {
        if (x < 0 || y < 0 || x >= COLS * CELL || y >= ROWS * CELL) return -1;
        return (int)(y / CELL) * COLS + (int)(x / CELL);
    }

    // First column is neutral. Every other column keeps a fixed hue.
    static Color colorAt(int index) {
        int col = index % COLS, row = index / COLS;
        if (col == 0) return Color.gray(row / (ROWS - 1.0));
        return Color.hsb((col - 1) * 30, row <= 4 ? 1 : 1 - (row - 4) * 0.18,
                Math.min(1, (row + 1) * 0.20));
    }

    private static String toHex(Color c) {
        return "#" + c.toString().substring(2, 8).toUpperCase(java.util.Locale.ROOT);
    }

    void markCustom(boolean selected, Color ink) {
        custom.setVisible(selected);
        custom.setStyle("-cc-glyph: " + (ink.getBrightness() > .78 && ink.getGreen() > .55 ? "black" : "white") + ";");
        setAccessibleText(selected ? "Custom ink " + toHex(ink) + ". More colors" : "More ink colors");
        setTooltip(new Tooltip("More colors · " + toHex(ink)));
    }

    void choose(Color color) {
        selected = -1;
        for (int i = 0; i < COLS * ROWS; i++) {
            if (toHex(colorAt(i)).equals(toHex(color))) { selected = i; break; }
        }
        chip.setFill(color);
        hide();
        onPick.accept(color);
    }

    private void highlight(int index) {
        if (index == hover) return;
        hover = index;
        paint();
    }

    private void paint() {
        var g = grid.getGraphicsContext2D();
        for (int i = 0; i < COLS * ROWS; i++) {
            int x = i % COLS * CELL, y = i / COLS * CELL;
            g.setFill(colorAt(i));
            g.fillRect(x, y, CELL, CELL);
            if (i == selected || i == hover) {
                g.setLineWidth(1);
                g.setStroke(Color.BLACK);
                g.strokeRect(x + 0.5, y + 0.5, CELL - 1, CELL - 1);
                int width = i == selected ? 3 : 1;
                g.setLineWidth(width);
                g.setStroke(Color.WHITE);
                double inset = 1 + width / 2.0;
                g.strokeRect(x + inset, y + inset, CELL - 2 * inset, CELL - 2 * inset);
            }
        }
    }
}
