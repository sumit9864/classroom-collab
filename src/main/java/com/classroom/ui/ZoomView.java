package com.classroom.ui;

import javafx.application.Platform;
import javafx.beans.property.ReadOnlyDoubleProperty;
import javafx.beans.property.ReadOnlyDoubleWrapper;
import javafx.geometry.Bounds;
import javafx.geometry.Pos;
import javafx.scene.Group;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.transform.Scale;

/** The Group exposes transformed bounds to ScrollPane. A fitted slide has one
 * logical coordinate space even when the teacher and student windows differ. */
final class ZoomView extends ScrollPane {
    private final Region content;
    private final boolean fitSlide;
    private boolean fittingBoard;
    private final ReadOnlyDoubleWrapper fittedScale = new ReadOnlyDoubleWrapper(1);
    private final Scale fileScale = new Scale(1, 1, 0, 0);
    private final StackPane holder;
    private double focusX, focusY;
    private boolean restoreFocus;

    ZoomView(Region content, boolean fitSlide) {
        this.content = content;
        this.fitSlide = fitSlide;
        boolean board = content instanceof WhiteboardPane;
        if (!board) content.getTransforms().add(fileScale);
        holder = new StackPane(new Group(content));
        holder.setAlignment(board ? Pos.CENTER : Pos.TOP_LEFT);
        holder.setSnapToPixel(false);
        holder.setMinSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
        holder.getStyleClass().add("canvas-holder");
        setContent(holder);
        setFitToWidth(true);
        setFitToHeight(true);
        setMinSize(0, 0);
        setPannable(false);
        if (!board) {
            viewportBoundsProperty().addListener((o, old, bounds) ->
                content.setMinWidth(Math.floor(bounds.getWidth() / fileScale.getX())));
        }
        if (board) {
            content.prefWidthProperty().addListener(o -> requestLayout());
            content.prefHeightProperty().addListener(o -> requestLayout());
        }
    }

    boolean isFittingBoard() { return fittingBoard; }

    ReadOnlyDoubleProperty fittedScaleProperty() { return fittedScale.getReadOnlyProperty(); }

    void fitBoard() {
        fittingBoard = true;
        restoreFocus = false;
        // A previously scrolled manual view must not reduce the fitting area.
        setHbarPolicy(ScrollBarPolicy.NEVER);
        setVbarPolicy(ScrollBarPolicy.NEVER);
        setHvalue(0);
        setVvalue(0);
        requestLayout();
    }

    @Override protected void layoutChildren() {
        // Measure once after both dimensions have settled, before ScrollPane
        // chooses the viewport and its bars. The page itself stays in board units.
        if (fittingBoard || fitSlide) {
            WhiteboardPane board = (WhiteboardPane) content;
            double width = getWidth() - snappedLeftInset() - snappedRightInset();
            double height = getHeight() - snappedTopInset() - snappedBottomInset();
            double scale = Math.min(width / board.getCanvasW(), height / board.getCanvasH());
            if (scale > 0 && Double.isFinite(scale)) {
                if (fitSlide) board.setFitScale(scale);
                else {
                    board.setFittedZoom(scale);
                    fittedScale.set(scale);
                }
            }
        }
        super.layoutChildren();
    }

    void setZoom(double level) {
        if (fittingBoard) {
            fittingBoard = false;
            setHbarPolicy(ScrollBarPolicy.AS_NEEDED);
            setVbarPolicy(ScrollBarPolicy.AS_NEEDED);
        }
        Bounds vp = getViewportBounds();
        if (content instanceof WhiteboardPane && !restoreFocus && vp.getWidth() > 0 && vp.getHeight() > 0) {
            focusX = centre(getHvalue(), holder.getWidth(), vp.getWidth());
            focusY = centre(getVvalue(), holder.getHeight(), vp.getHeight());
            restoreFocus = true;
            Platform.runLater(this::restoreCentre);
        }
        if (content instanceof WhiteboardPane board) {
            board.setZoom(level);
        } else {
            fileScale.setX(level);
            fileScale.setY(level);
            content.setMinWidth(Math.floor(vp.getWidth() / level));
        }
        requestLayout();
    }

    private static double centre(double scroll, double size, double viewport) {
        if (size <= viewport) return 0.5;
        return (scroll * (size - viewport) + viewport / 2) / size;
    }

    private static double scrollTo(double centre, double size, double viewport) {
        if (size <= viewport) return 0;
        return Math.max(0, Math.min(1, (centre * size - viewport / 2) / (size - viewport)));
    }

    private void restoreCentre() {
        if (!restoreFocus) return;
        restoreFocus = false;
        if (getScene() == null) return;
        getScene().getRoot().layout();
        Bounds vp = getViewportBounds();
        if (vp.getWidth() <= 0 || vp.getHeight() <= 0) return;
        setHvalue(scrollTo(focusX, holder.getWidth(), vp.getWidth()));
        setVvalue(scrollTo(focusY, holder.getHeight(), vp.getHeight()));
    }
}
