package com.classroom.ui;

import com.classroom.model.ShapeData;
import com.classroom.model.StrokeData;
import javafx.event.EventType;
import javafx.scene.Node;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.Pane;
import javafx.scene.paint.Color;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static javafx.scene.input.MouseEvent.*;
import static org.junit.jupiter.api.Assertions.*;

class WhiteboardPagesTest {
    private final List<StrokeData> sent = new ArrayList<>();
    private final WhiteboardPane board = new WhiteboardPane(true, sent::add);
    private final WhiteboardPages pages = new WhiteboardPages(board);
    private final UUID first = pages.activeId();

    private static StrokeData ink(int x, boolean annotation) {
        return new StrokeData(List.of(new double[]{x, 20}, new double[]{x, 40}), "#202020", 3, annotation);
    }

    private static ShapeData box(int x, boolean annotation) {
        return new ShapeData(ShapeData.ShapeType.RECT, x, 60, 90, 50, "#DD2200", 3, null, 0, annotation);
    }

    private void assertFresh() {
        assertTrue(pages.currentContents().strokes.isEmpty());
        assertTrue(pages.currentContents().shapes.isEmpty());
        assertFalse(board.canUndo().get());
        assertFalse(board.canRedo().get());
        assertNull(board.undo());
        assertNull(board.redo());
    }

    @Test void undoClearOnOnePageDoesNotTouchTheRenumberedSurvivor() {
        var a = ink(11, false);
        var annotation = box(50, true);
        board.applyStroke(a);
        board.addShape(annotation);
        board.clearWhiteboard();
        board.clearAnnotations();
        UUID second = pages.addAfterActive();
        assertFresh();
        var b = ink(31, true);
        var base = box(60, false);
        board.applyStroke(b);
        board.addShape(base);
        board.clearAnnotations();
        assertEquals(List.of(b), board.undo().strokes);

        assertTrue(pages.select(first));
        assertTrue(pages.currentContents().shapes.isEmpty());
        assertTrue(pages.currentContents().strokes.isEmpty());
        assertEquals(annotation.getId(), board.undo().shapes.get(0).getId());
        assertEquals(List.of(a), board.undo().strokes);
        assertTrue(board.redo().strokes.isEmpty());
        assertTrue(pages.delete(first));

        assertEquals(second, pages.activeId());
        assertEquals(1, pages.activeNumber());
        assertEquals(List.of(b), pages.currentContents().strokes);
        assertEquals(base.getId(), pages.currentContents().shapes.get(0).getId());
        assertTrue(board.redo().strokes.isEmpty());
        assertEquals(List.of(b), board.undo().strokes);
        assertTrue(board.undo().shapes.isEmpty());
        assertTrue(board.undo().strokes.isEmpty());
        assertNull(board.undo());
    }

    @Test void insertionAndDeletionFollowIdentityEvenWhenMultiplePagesAreBlank() {
        var second = pages.addAfterActive();
        var last = pages.addAfterActive();
        pages.select(first);
        var inserted = pages.addAfterActive();
        assertEquals(List.of(first, inserted, second, last), pages.ids());
        assertEquals(2, pages.activeNumber());
        board.applyStroke(ink(24, false));
        assertTrue(pages.delete(first));
        assertEquals(1, pages.activeNumber());
        assertEquals(inserted, pages.activeId());
        assertFalse(pages.select(first));
        assertFalse(pages.delete(first));
        assertFalse(pages.select(inserted));
        assertNotNull(board.undo());
        assertTrue(pages.delete(inserted));
        assertEquals(second, pages.activeId());
        assertFresh();
        pages.select(last);
        pages.delete(last);
        assertEquals(second, pages.activeId());
        assertEquals(List.of(second), pages.ids());
        board.setCanvasSize(1024, 768);
        board.addShape(box(18, true));
        pages.delete(second);
        assertEquals(1, pages.count());
        assertNotEquals(second, pages.activeId());
        assertEquals(1024, board.getCanvasW());
        assertFresh();
    }

    @Test void independentRedoBranchesPreserveShapeOrderAndEraserOperations() {
        var back = box(40, true);
        var front = box(41, false);
        var erase = new StrokeData(ink(12, false).getPoints(), "#00000000", 9, false);
        board.applyStroke(ink(12, false));
        board.applyStroke(erase);
        board.addShape(back);
        board.addShape(front);
        board.removeShape(back.getId());
        board.undo();
        UUID second = pages.addAfterActive();
        board.applyStroke(ink(50, true));
        board.undo();
        pages.select(first);
        assertEquals(List.of(back.getId(), front.getId()), pages.currentContents().shapes.stream()
                .map(ShapeData::getId).toList());
        assertTrue(pages.currentContents().strokes.get(1).isEraser());
        var changed = front.copy();
        changed.setX(400);
        board.updateShape(changed);
        assertNull(board.redo());
        pages.select(second);
        assertNull(board.undo());
        assertEquals(50, board.redo().strokes.get(0).getPoints().get(0)[0]);
        assertTrue(pages.currentContents().shapes.isEmpty());
        pages.select(first);
        assertEquals(400, pages.currentContents().shapes.get(1).getX());
        assertEquals(41, board.undo().shapes.get(1).getX());
        board.undo();
        board.undo();
        assertEquals(1, board.undo().strokes.size());
        assertTrue(board.redo().strokes.get(1).isEraser());
    }

    @Test void historyLimitAppliesSeparatelyAndDoesNotExpireVisibleInk() {
        board.applyStroke(ink(1, true));
        UUID second = pages.addAfterActive();
        for (int i = 0; i < 105; i++) board.applyStroke(ink(i, false));
        pages.select(first);
        assertTrue(board.undo().strokes.isEmpty());
        pages.select(second);
        for (int i = 0; i < 100; i++) assertNotNull(board.undo());
        assertNull(board.undo());
        assertEquals(5, pages.currentContents().strokes.size());
        pages.select(first);
        assertEquals(1, board.redo().strokes.size());
        pages.select(second);
        assertEquals(6, board.redo().strokes.size());
    }

    private static void mouse(Node node, EventType<MouseEvent> type, double x, double y) {
        node.fireEvent(new MouseEvent(type, x, y, x, y, MouseButton.PRIMARY, 1,
                false, false, false, false, type != MOUSE_RELEASED, false, false,
                false, false, true, null));
    }

    @Test void aPageChangeCommitsThePendingStrokeBeforeTheIdChangesOnlyOnce() {
        var owners = new ArrayList<UUID>();
        var current = new java.util.concurrent.atomic.AtomicReference<WhiteboardPages>();
        var surface = new WhiteboardPane(true, stroke -> {
            owners.add(current.get().activeId());
            sent.add(stroke);
        });
        var book = new WhiteboardPages(surface);
        current.set(book);
        var original = book.activeId();
        surface.setCurrentColor(Color.BLUE);
        surface.setStrokeWidth(7);
        surface.setAnnotationMode(true);
        Node input = surface.getChildren().get(1);
        mouse(input, MOUSE_PRESSED, 20, 15);
        mouse(input, MOUSE_DRAGGED, 40, 42);
        assertFalse(book.select(original));
        assertFalse(book.select(UUID.randomUUID()));
        assertTrue(sent.isEmpty());
        UUID second = book.addAfterActive();
        mouse(input, MOUSE_RELEASED, 50, 46);
        assertEquals(List.of(original), owners);
        assertEquals(1, sent.size());
        assertTrue(book.currentContents().strokes.isEmpty());
        assertNull(surface.undo());
        mouse(input, MOUSE_PRESSED, 80, 12);
        mouse(input, MOUSE_RELEASED, 85, 13);
        assertEquals(2, sent.size());
        assertTrue(sent.get(1).isAnnotation());
        assertEquals(7, sent.get(1).getStrokeWidth());
        assertEquals(sent.get(0).getColorHex(), sent.get(1).getColorHex());
        book.select(original);
        assertArrayEquals(new double[]{40,42}, book.currentContents().strokes.get(0).getPoints().get(1));
        assertTrue(surface.undo().strokes.isEmpty());
        assertNull(surface.undo());
        book.select(second);
        assertEquals(80, book.currentContents().strokes.get(0).getPoints().get(0)[0]);
    }

    @Test void unfinishedShapesAndLateReleaseCannotLeakIntoAnotherPage() {
        var layer = (Pane) board.getChildren().get(2);
        board.setDrawMode(WhiteboardPane.DrawMode.SHAPE_ARROW);
        mouse(layer, MOUSE_PRESSED, 150, 60);
        mouse(layer, MOUSE_DRAGGED, 50, 30);
        UUID second = pages.addAfterActive();
        mouse(layer, MOUSE_RELEASED, 20, 20);
        assertFresh();
        board.setDrawMode(WhiteboardPane.DrawMode.SHAPE_RECT);
        mouse(layer, MOUSE_PRESSED, 80, 80);
        pages.select(first);
        assertEquals(-100, pages.currentContents().shapes.get(0).getW());
        assertEquals(-30, pages.currentContents().shapes.get(0).getH());
        assertTrue(board.undo().shapes.isEmpty());
        assertNull(board.undo());
        pages.select(second);
        assertFresh();
    }
}
