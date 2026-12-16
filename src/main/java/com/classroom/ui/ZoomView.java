package com.classroom.ui;

import javafx.application.Platform;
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
        if (fitSlide) {
            widthProperty().addListener(o -> fit());
            heightProperty().addListener(o -> fit());
            content.prefWidthProperty().addListener(o -> fit());
            content.prefHeightProperty().addListener(o -> fit());
        }
    }

    private void fit() {
        if (!fitSlide || getWidth() < 2 || getHeight() < 2) return;
        WhiteboardPane board = (WhiteboardPane) content;
        double width = getWidth() - snappedLeftInset() - snappedRightInset();
        double height = getHeight() - snappedTopInset() - snappedBottomInset();
        // Use the available area before scroll bars. Otherwise crossing 100%
        // would change the base scale when a scroll bar appeared.
        double scale = Math.min(width / board.getCanvasW(), height / board.getCanvasH());
        if (scale > 0) board.setFitScale(scale);
    }

    void setZoom(double level) {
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
        restoreFocus = false;
        if (getScene() == null) return;
        getScene().getRoot().layout();
        Bounds vp = getViewportBounds();
        if (vp.getWidth() <= 0 || vp.getHeight() <= 0) return;
        setHvalue(scrollTo(focusX, holder.getWidth(), vp.getWidth()));
        setVvalue(scrollTo(focusY, holder.getHeight(), vp.getHeight()));
    }
}
