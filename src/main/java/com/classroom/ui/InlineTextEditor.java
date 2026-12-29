package com.classroom.ui;

import com.classroom.model.ShapeData;
import javafx.animation.Animation;
import javafx.animation.PauseTransition;
import javafx.event.EventHandler;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.TextArea;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseEvent;
import javafx.scene.paint.Color;
import javafx.scene.shape.Rectangle;
import javafx.scene.shape.StrokeLineCap;
import javafx.scene.shape.StrokeType;
import javafx.scene.text.Font;
import javafx.scene.text.Text;
import javafx.util.Duration;

import java.util.function.Consumer;

/** One local editing session. Its temporary text is separate from the undo history. */
final class InlineTextEditor extends TextArea {
    final ShapeData original;
    final ShapeData draft;
    final Rectangle outline = new Rectangle();
    boolean published;
    private final PauseTransition timer = new PauseTransition(Duration.millis(50));
    private final Text measure = new Text();
    private final double minHeight;
    private final double availableHeight;
    private final EventHandler<MouseEvent> outside;
    private final Scene scene;

    InlineTextEditor(WhiteboardPane page, ShapeData shape, boolean existing,
                     Consumer<InlineTextEditor> preview, Consumer<Boolean> finish) {
        original = existing ? shape.copy() : null;
        draft = shape.copy();
        minHeight = shape.getH();
        availableHeight = Math.max(32, page.getCanvasH() - shape.getY());
        scene = page.getScene();
        setManaged(false);
        setId("inline-text");
        getStyleClass().add("inline-text");
        setWrapText(true);
        // Keep the guide above the TextArea skin and out of its scrolling viewport.
        outline.setId("text-guide");
        outline.setManaged(false);
        outline.setMouseTransparent(true);
        outline.xProperty().bind(layoutXProperty());
        outline.yProperty().bind(layoutYProperty());
        outline.widthProperty().bind(widthProperty());
        outline.heightProperty().bind(heightProperty());
        setPromptText("Type here…");
        setFont(Font.font(shape.getFontSize()));
        updateInk(page);
        setText(shape.getText());
        measure.setFont(Font.font(shape.getFontSize()));
        measure.setWrappingWidth(Math.max(1, shape.getW() - 8));
        resizeToText();
        timer.setOnFinished(e -> preview.accept(this));
        textProperty().addListener((o, before, after) -> {
            draft.setText(after);
            resizeToText();
            if (!published && !after.isBlank()) preview.accept(this);
            else if (timer.getStatus() != Animation.Status.RUNNING) timer.playFromStart();
        });
        addEventFilter(KeyEvent.KEY_PRESSED, e -> {
            if (e.getCode() == KeyCode.ESCAPE || (e.getCode() == KeyCode.ENTER && e.isShortcutDown())) {
                e.consume();
                finish.accept(e.getCode() != KeyCode.ESCAPE);
            }
        });
        outside = e -> {
            if (e.getTarget() instanceof Node node) {
                for (Node n = node; n != null; n = n.getParent()) {
                    if (n == this) return;
                    // The click that finishes typing must not immediately start
                    // a second, empty text box at the click position.
                    if (n == page && page.textToolActive()) e.consume();
                }
            }
            finish.accept(true);
        };
        if (scene != null) scene.addEventFilter(MouseEvent.MOUSE_PRESSED, outside);
        focusedProperty().addListener((o, hadFocus, focused) -> {
            if (!focused && getParent() != null) finish.accept(true);
        });
    }

    void updateInk(WhiteboardPane page) {
        setStyle("-fx-font-family: 'System'; -fx-font-size: " + draft.getFontSize()
                + "px; -fx-text-fill: " + page.textInk(draft.getStrokeHex()) + ";");
    }

    static void styleGuide(Rectangle guide, double scale) {
        double pixel = 1 / Math.max(0.01, scale);
        guide.setFill(null);
        guide.setStroke(Color.BLACK);
        guide.setStrokeType(StrokeType.INSIDE);
        guide.setStrokeLineCap(StrokeLineCap.BUTT);
        guide.setStrokeWidth(1.35 * pixel);
        guide.getStrokeDashArray().setAll(3 * pixel, 2 * pixel);
    }

    private void resizeToText() {
        measure.setText(getText().isEmpty() ? " " : getText());
        double height = Math.max(minHeight, Math.ceil(measure.getLayoutBounds().getHeight()) + 12);
        draft.setH(height);
        // Reserve the extra line padding only when content needs it. A box
        // drawn taller than the text stays at the exact size the teacher drew.
        double w = Math.max(16, draft.getW());
        double h = Math.min(availableHeight, Math.max(minHeight,
                Math.ceil(measure.getLayoutBounds().getHeight()) + 22));
        // Keep the caret accessible for a box placed at the edge of the page.
        resizeRelocate(draft.getX(), draft.getY(), w, h);
    }

    void detach() {
        timer.stop();
        if (scene != null) scene.removeEventFilter(MouseEvent.MOUSE_PRESSED, outside);
    }
}
