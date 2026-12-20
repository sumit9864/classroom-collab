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
import javafx.scene.text.Font;
import javafx.scene.text.Text;
import javafx.util.Duration;

import java.util.function.Consumer;

/** One local editing session. Its temporary text is separate from the undo history. */
final class InlineTextEditor extends TextArea {
    final ShapeData original;
    final ShapeData draft;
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
        var ink = javafx.scene.paint.Color.web(shape.getStrokeHex());
        if (ink.getBrightness() > 0.75 && ink.getGreen() > 0.60) getStyleClass().add("light-ink");
        setPromptText("Type here…");
        setFont(Font.font(shape.getFontSize()));
        setStyle("-fx-font-family: 'System'; -fx-font-size: " + shape.getFontSize()
                + "px; -fx-text-fill: " + shape.getStrokeHex() + ";");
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

    private void resizeToText() {
        measure.setText(getText().isEmpty() ? " " : getText());
        double height = Math.max(minHeight, Math.ceil(measure.getLayoutBounds().getHeight()) + 12);
        draft.setH(height);
        double w = Math.max(60, draft.getW()), h = Math.min(availableHeight, Math.max(32, height + 10));
        // Keep the caret accessible for a box placed at the edge of the page.
        resizeRelocate(draft.getX(), draft.getY(), w, h);
    }

    void detach() {
        timer.stop();
        if (scene != null) scene.removeEventFilter(MouseEvent.MOUSE_PRESSED, outside);
    }
}
