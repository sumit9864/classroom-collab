package com.classroom.ui;

import com.classroom.ui.WhiteboardPane.DrawMode;
import javafx.beans.binding.Bindings;
import javafx.geometry.Pos;
import javafx.geometry.Side;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.scene.shape.Circle;
import javafx.scene.shape.Line;

import java.util.Locale;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** One teacher tool selection for both drawing surfaces. Each surface owns its history. */
final class DrawingTools {
    enum Edit { UNDO, REDO, CLEAR_BOARD, CLEAR_ANNOTATIONS }

    final HBox rail = new HBox(8);
    final HBox bar = new HBox(5);
    private final VBox tools = new VBox(4), colors = new VBox(3);
    private final WhiteboardPane board, slides;
    private final ToggleGroup modes = new ToggleGroup();
    private final Button undo = icon("undo", "Undo", Glyph.UNDO);
    private final Button redo = icon("redo", "Redo", Glyph.REDO);
    private final Button delete = icon("delete-shape", "Delete shape", Glyph.DELETE);
    private final ComboBox<String> size = new ComboBox<>();
    private final Line sample = new Line(0, 0, 24, 0);
    private final InkPalette palette;
    private final MenuButton width = new MenuButton();
    private final MenuButton clear = new MenuButton("Clear", Glyph.LAYERS.view(18));
    private final MenuItem clearBoard = new MenuItem("Clear board");
    private final MenuItem clearAnnotations = new MenuItem("Clear annotations");
    private WhiteboardPane active;

    DrawingTools(WhiteboardPane board, WhiteboardPane slides, Consumer<Edit> edit,
                 BiConsumer<Double, Double> resize) {
        this.board = board;
        this.slides = slides;
        rail.setId("drawing-rail");
        rail.setAlignment(Pos.CENTER);
        tools.getStyleClass().addAll("floating", "tools");
        tools.setMaxHeight(Region.USE_PREF_SIZE);
        tools.setAlignment(Pos.CENTER);
        tool("select", "Select and resize", Glyph.SELECT, DrawMode.SELECT);
        tool("pen", "Freehand", Glyph.PEN, DrawMode.FREEHAND);
        tool("eraser", "Eraser", Glyph.ERASER, DrawMode.ERASER);
        tools.getChildren().add(rule());
        tool("rectangle", "Rectangle", Glyph.RECT, DrawMode.SHAPE_RECT);
        tool("ellipse", "Ellipse", Glyph.ELLIPSE, DrawMode.SHAPE_ELLIPSE);
        tool("line", "Line", Glyph.LINE, DrawMode.SHAPE_LINE);
        tool("arrow", "Arrow", Glyph.ARROW, DrawMode.SHAPE_ARROW);
        tool("text", "Text box", Glyph.TEXT, DrawMode.SHAPE_TEXT);
        delete.setOnAction(e -> active.deleteSelectedShape());
        tools.getChildren().addAll(rule(), delete);

        colors.setId("quick-colors");
        colors.getStyleClass().addAll("floating", "swatches");
        colors.setAlignment(Pos.CENTER);
        colors.setMaxHeight(Region.USE_PREF_SIZE);
        palette = new InkPalette(this::applyInk);
        palette.setPopupSide(Side.RIGHT);
        swatch("Blue", "#2354ff");
        swatch("Black", "#000000");
        swatch("Red", "#ef5151");
        swatch("Green", "#009969");
        swatch("Purple", "#8052e2");
        swatch("Orange", "#f38a19");
        colors.getChildren().addAll(rule(), palette);
        rail.getChildren().addAll(tools, colors);

        bar.setId("drawing-controls");
        bar.getStyleClass().addAll("floating", "drawing-controls");
        bar.setAlignment(Pos.CENTER);
        undo.setOnAction(e -> edit.accept(Edit.UNDO));
        redo.setOnAction(e -> edit.accept(Edit.REDO));
        configureWidth();
        configureSize(resize);
        clear.setId("clear-menu");
        clear.setPopupSide(Side.TOP);
        clear.setAccessibleText("Clear a drawing layer");
        clear.setTooltip(new Tooltip("Choose which layer to clear"));
        clearBoard.setId("clear-board");
        clearAnnotations.setId("clear-annotations");
        clearBoard.setOnAction(e -> edit.accept(Edit.CLEAR_BOARD));
        clearAnnotations.setOnAction(e -> edit.accept(Edit.CLEAR_ANNOTATIONS));
        clear.getItems().addAll(clearBoard, clearAnnotations);
        bar.getChildren().addAll(undo, redo, divider(), layers(), divider(), width,
                divider(), size, divider(), clear);
        applyInk(Color.BLACK);
        showFor(board);
    }

    private void tool(String id, String title, Glyph glyph, DrawMode mode) {
        ToggleButton button = new ToggleButton("", glyph.view(20));
        describe(button, "tool-" + id, title);
        button.setToggleGroup(modes);
        button.setSelected(mode == DrawMode.FREEHAND);
        if (mode == DrawMode.SELECT)
            button.setTooltip(new Tooltip("Select and resize · Alt-click cycles overlaps · Double-click edits text"));
        if (mode == DrawMode.SHAPE_TEXT)
            button.setTooltip(new Tooltip("Text box · Click or drag to type · Ctrl+Enter saves · Esc cancels"));
        button.setOnAction(e -> {
            button.setSelected(true);
            board.setDrawMode(mode);
            slides.setDrawMode(mode);
            // Keep the rail's width stable so changing tool never shifts the drawing.
            colors.setVisible(mode != DrawMode.ERASER && mode != DrawMode.SELECT);
        });
        tools.getChildren().add(button);
    }

    private HBox layers() {
        ToggleGroup layers = new ToggleGroup();
        ToggleButton base = new ToggleButton("Board"), notes = new ToggleButton("Annotate");
        base.setId("layer-board");
        notes.setId("layer-annotate");
        for (var button : new ToggleButton[]{base, notes}) {
            button.setToggleGroup(layers);
            button.setOnAction(e -> {
                button.setSelected(true);
                board.finishText(true);
                slides.finishText(true);
                board.setAnnotationMode(button == notes);
                slides.setAnnotationMode(button == notes);
            });
        }
        base.setSelected(true);
        var box = new HBox(2, base, notes);
        box.getStyleClass().add("layers");
        return box;
    }

    private void swatch(String name, String hex) {
        Color ink = Color.web(hex);
        var dot = new Circle(10, ink);
        var check = Glyph.CHECK.view(14);
        var button = new ToggleButton("", new StackPane(dot, check));
        describe(button, "ink-" + name.toLowerCase(Locale.ROOT), name);
        button.setUserData(ink);
        check.visibleProperty().bind(button.selectedProperty());
        button.setOnAction(e -> palette.choose(ink));
        colors.getChildren().add(button);
    }

    private void applyInk(Color ink) {
        board.setCurrentColor(ink);
        slides.setCurrentColor(ink);
        sample.setStroke(ink);
        boolean matched = false;
        for (Node n : colors.getChildren()) {
            if (n instanceof ToggleButton chip) {
                chip.setSelected(ink.equals(chip.getUserData()));
                matched |= chip.isSelected();
            }
        }
        palette.markCustom(!matched, ink);
    }

    private void configureWidth() {
        var slider = new Slider(1, 12, WhiteboardPane.DEFAULT_STROKE_WIDTH);
        slider.setId("stroke-slider");
        slider.setAccessibleText("Stroke width in pixels");
        slider.setPrefWidth(190);
        slider.setBlockIncrement(1);
        slider.setMajorTickUnit(1);
        slider.setMinorTickCount(0);
        slider.setSnapToTicks(true);
        sample.setStrokeLineCap(javafx.scene.shape.StrokeLineCap.ROUND);
        sample.strokeWidthProperty().bind(slider.valueProperty());
        var preview = new StackPane(sample);
        preview.getStyleClass().add("stroke-sample");
        preview.setMinSize(38, 18);
        width.setId("stroke-width");
        width.setPopupSide(Side.TOP);
        width.setTooltip(new Tooltip("Stroke width"));
        width.setGraphic(preview);
        width.textProperty().bind(slider.valueProperty().asString("%.0f px"));
        width.accessibleTextProperty().bind(Bindings.concat("Stroke width ", width.textProperty()));
        var label = new Label();
        label.textProperty().bind(Bindings.concat("Stroke width   ", width.textProperty()));
        var panel = new VBox(10, label, slider);
        panel.setPadding(new javafx.geometry.Insets(8));
        width.getItems().add(new CustomMenuItem(panel, false));
        width.setOnShown(e -> slider.requestFocus());
        slider.valueProperty().addListener((o, old, value) -> {
            double pixels = Math.round(value.doubleValue());
            board.setStrokeWidth(pixels);
            slides.setStrokeWidth(pixels);
        });
    }

    private void configureSize(BiConsumer<Double, Double> resize) {
        size.setId("board-size");
        size.setAccessibleText("Whiteboard size");
        size.setTooltip(new Tooltip("Whiteboard size · Slides keep their own aspect ratio"));
        size.getItems().addAll("800x500 (Small)", "1024x768 (Medium)", "1280x720 (Large)", "1920x1080 (HD)");
        size.setButtonCell(new ListCell<>() {
            @Override protected void updateItem(String value, boolean empty) {
                super.updateItem(value, empty);
                setText(empty || value == null ? "" : value.split(" ")[0].replace("x", " × "));
            }
        });
        // Restoring a page can change its preset without a user resize.
        reflectSize();
        board.prefHeightProperty().addListener((o, old, height) -> reflectSize());
        size.setOnAction(e -> {
            String[] dimensions = size.getValue().split(" ")[0].split("x");
            double w = Double.parseDouble(dimensions[0]), h = Double.parseDouble(dimensions[1]);
            if (w != board.getCanvasW() || h != board.getCanvasH()) resize.accept(w, h);
        });
    }

    private void reflectSize() {
        String prefix = (int) board.getCanvasW() + "x" + (int) board.getCanvasH() + " ";
        for (String item : size.getItems()) {
            if (item.startsWith(prefix)) {
                size.getSelectionModel().select(item);
                return;
            }
        }
    }

    void showFor(WhiteboardPane pane) {
        active = pane;
        rail.setVisible(pane != null);
        rail.setManaged(pane != null);
        bar.setVisible(pane != null);
        bar.setManaged(pane != null);
        size.setDisable(pane != board);
        undo.disableProperty().unbind();
        redo.disableProperty().unbind();
        delete.disableProperty().unbind();
        if (pane != null) {
            undo.disableProperty().bind(pane.canUndo().not());
            redo.disableProperty().bind(pane.canRedo().not());
            delete.disableProperty().bind(pane.hasSelection().not());
        }
    }

    void shortcut(KeyEvent e) {
        if (active == null || active.editingText() || e.getTarget() instanceof TextInputControl
                || e.isAltDown() || e.isConsumed()) return;
        Button target = switch (e.getCode()) {
            case DELETE -> delete;
            case Z -> e.isShortcutDown() ? (e.isShiftDown() ? redo : undo) : null;
            case Y -> e.isShortcutDown() ? redo : null;
            default -> null;
        };
        if (target != null && !target.isDisabled()) {
            target.fire();
            e.consume();
        }
    }

    private static Region rule() {
        Region line = new Region();
        line.getStyleClass().add("rail-rule");
        return line;
    }

    private static Region divider() {
        Region line = new Region();
        line.getStyleClass().add("rule");
        return line;
    }

    private static Button icon(String id, String title, Glyph glyph) {
        Button button = new Button("", glyph.view(19));
        describe(button, id, title);
        return button;
    }

    private static void describe(ButtonBase button, String id, String title) {
        button.setId(id);
        button.setAccessibleText(title);
        button.setTooltip(new Tooltip(title));
    }
}
