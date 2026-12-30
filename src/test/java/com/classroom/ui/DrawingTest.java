package com.classroom.ui;

import com.classroom.model.ShapeData;
import com.classroom.model.StrokeData;
import com.classroom.util.InkPath;
import javafx.event.EventType;
import javafx.scene.Group;
import javafx.scene.Node;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.Pane;
import javafx.scene.shape.Polygon;
import org.junit.jupiter.api.Test;

import java.awt.geom.PathIterator;
import java.util.ArrayList;
import java.util.List;

import static com.classroom.model.ShapeData.ShapeType.RECT;
import static javafx.scene.input.MouseEvent.*;
import static org.junit.jupiter.api.Assertions.*;

class DrawingTest {
    private static StrokeData ink(int x, boolean ann) {
        return new StrokeData(List.of(new double[]{x,20}, new double[]{x,40}), "#303030", 3, ann);
    }

    private static ShapeData box(int x, boolean ann) {
        return new ShapeData(RECT, x, 60, 90, 50, "#DD2200", 3, null, 0, ann);
    }

    private static List<String> ids(WhiteboardPane.FullState state) {
        return state.shapes.stream().map(ShapeData::getId).toList();
    }

    private static void mouse(Node node, EventType<MouseEvent> kind, double x, double y) {
        node.fireEvent(new MouseEvent(kind, x, y, x, y, MouseButton.PRIMARY, 1,
                false, false, false, false, kind != MOUSE_RELEASED, false, false,
                false, false, true, null));
    }

    @Test void clearIsOneEditAndKeepsInterleavedOrder() {
        for (boolean ann : List.of(true, false)) {
            var board = new WhiteboardPane(true, null);
            StrokeData a = ink(10, ann), b = ink(25, !ann);
            var erase = new StrokeData(a.getPoints(), "#00000000", 2, ann);
            ShapeData first = box(10, ann), second = box(25, !ann);
            board.applyStroke(a);
            board.addShape(first);
            board.applyStroke(b);
            board.addShape(second);
            board.applyStroke(erase);
            var initial = board.getFullState();
            if (ann) board.clearAnnotations(); else board.clearWhiteboard();
            assertEquals(List.of(b), board.getFullState().strokes);
            assertEquals(List.of(second.getId()), ids(board.getFullState()));
            if (ann) board.clearWhiteboard(); else board.clearAnnotations();
            board.setCanvasSize(1024, 768);
            var once = board.undo();
            assertEquals(1024, once.canvasW);
            assertEquals(List.of(b), once.strokes);
            var all = board.undo();
            assertEquals(initial.strokes, all.strokes);
            assertEquals(ids(initial), ids(all));
            assertEquals(List.of(a, b), board.undo().strokes);
            assertEquals(initial.strokes, board.redo().strokes);
            assertEquals(ids(once), ids(board.redo()));
            assertTrue(board.redo().strokes.isEmpty());
            assertNull(board.redo());
            assertEquals(ids(once), ids(board.undo()));
            assertEquals(initial.strokes, board.undo().strokes);
        }
    }

    @Test void noOpClearRetainsRedoAndRealEditsInvalidateTheBranch() {
        var board = new WhiteboardPane(true, null);
        board.clearWhiteboard();
        assertNull(board.undo());
        board.applyStroke(ink(1, true));
        board.applyStroke(ink(2, false));
        board.undo();
        board.clearWhiteboard();
        assertEquals(2, board.redo().strokes.size());
        board.undo();
        board.clearAnnotations();
        assertNull(board.redo());
        board.undo();
        board.applyStroke(ink(3, false));
        assertNull(board.redo());
    }

    @Test void restoringClearIncludesInkOlderThanUndoLimit() {
        var board = new WhiteboardPane(true, null);
        for (int i = 0; i < 120; i++) board.applyStroke(ink(i, false));
        board.clearWhiteboard();
        assertEquals(120, board.undo().strokes.size());
        for (int i = 0; i < 99; i++) assertNotNull(board.undo());
        assertNull(board.undo());
        assertEquals(21, board.getFullState().strokes.size());
        for (int i = 0; i < 100; i++) assertNotNull(board.redo());
        assertTrue(board.getFullState().strokes.isEmpty());
        assertEquals(120, board.undo().strokes.size());
    }

    @Test void slideSwitchKeepsPendingRedoAndEmptyClearedSlidesIndependent() {
        var pane = new WhiteboardPane(true, null);
        pane.addShape(box(40, false));
        pane.applyStroke(ink(10, true));
        pane.clearWhiteboard();
        pane.clearAnnotations();
        var slide1 = pane.saveSurface();
        pane.resetSurface();
        assertNull(pane.undo());
        pane.applyStroke(ink(60, false));
        pane.undo();
        var slide2 = pane.saveSurface();
        pane.restoreSurface(slide1);
        assertNull(pane.redo());
        assertEquals(1, pane.undo().strokes.size());
        assertEquals(1, pane.undo().shapes.size());
        assertTrue(pane.undo().strokes.isEmpty());
        pane.restoreSurface(slide2);
        assertNull(pane.undo());
        assertEquals(60, pane.redo().strokes.get(0).getPoints().get(0)[0]);
        assertNull(pane.redo());
    }

    @Test void updateDeleteUndoRedoPreserveOverlappingShapeDepth() {
        var pane = new WhiteboardPane(true, null);
        var a = box(10, false);
        var b = box(20, true);
        pane.addShape(a);
        pane.addShape(b);
        var moved = a.copy();
        moved.setX(35);
        pane.updateShape(moved);
        pane.removeShape(a.getId());
        var restored = pane.undo();
        assertEquals(List.of(a.getId(), b.getId()), ids(restored));
        assertEquals(35, restored.shapes.get(0).getX());
        var group = (Group)((Pane)pane.getChildren().get(2)).getChildren().get(0);
        assertEquals(35, ((javafx.scene.shape.Rectangle)group.getChildren().get(0)).getX());
        assertEquals(10, pane.undo().shapes.get(0).getX());
        assertEquals(35, pane.redo().shapes.get(0).getX());
        assertEquals(List.of(b.getId()), ids(pane.redo()));
    }

    @Test void arrowStartsOnMotionAndClickOrReturnToOriginLeavesNoEdit() {
        var teacher = new WhiteboardPane(true, null);
        var student = new WhiteboardPane(false, null);
        var added = new ArrayList<ShapeData>();
        teacher.setShapeCallbacks(shape -> { added.add(shape); student.addShape(shape); },
                student::updateShape, student::removeShape);
        teacher.setDrawMode(WhiteboardPane.DrawMode.SHAPE_ARROW);
        var layer = (Pane)teacher.getChildren().get(2);
        mouse(layer, MOUSE_PRESSED, 60, 50);
        mouse(layer, MOUSE_DRAGGED, 60, 50);
        assertTrue(layer.getChildren().isEmpty());
        mouse(layer, MOUSE_RELEASED, 60, 50);
        assertTrue(added.isEmpty());
        assertNull(teacher.undo());
        mouse(layer, MOUSE_PRESSED, 60, 50);
        mouse(layer, MOUSE_DRAGGED, 58, 50);
        assertEquals(-2, added.get(0).getW());
        assertEquals(3, added.get(0).getStrokeWidth());
        assertEquals(1, student.getFullState().shapes.size());
        Group arrow = (Group)layer.getChildren().get(0);
        assertEquals(58, ((Polygon)arrow.getChildren().get(1)).getPoints().get(0));
        mouse(layer, MOUSE_DRAGGED, 60, 50);
        assertFalse(arrow.isVisible());
        mouse(layer, MOUSE_RELEASED, 60, 50);
        assertTrue(student.getFullState().shapes.isEmpty());
        assertNull(teacher.undo());
        mouse(layer, MOUSE_PRESSED, 60, 50);
        mouse(layer, MOUSE_DRAGGED, 110, 100);
        mouse(layer, MOUSE_RELEASED, 120, 110);
        assertEquals(60, student.getFullState().shapes.get(0).getW());
        assertTrue(teacher.undo().shapes.isEmpty());
        assertEquals(ids(student.getFullState()), ids(teacher.redo()));
    }

    @Test void penRecordsReleaseAndSingleClickAtDefaultWidth() {
        var collected = new ArrayList<StrokeData>();
        var board = new WhiteboardPane(true, collected::add);
        Node input = board.getChildren().get(1);
        mouse(input, MOUSE_PRESSED, 20, 35);
        mouse(input, MOUSE_DRAGGED, 30, 40);
        mouse(input, MOUSE_RELEASED, 50, 42);
        assertEquals(3, collected.get(0).getStrokeWidth());
        assertArrayEquals(new double[]{50, 42}, collected.get(0).getPoints().get(2));
        mouse(input, MOUSE_PRESSED, 80, 65);
        mouse(input, MOUSE_RELEASED, 80, 65);
        assertEquals(1, collected.get(1).getPoints().size());
        assertEquals(1, board.undo().strokes.size());
        assertEquals(collected, board.redo().strokes);
    }

    @Test void penFiltersJitterButKeepsBothEnds() {
        var points = new ArrayList<double[]>();
        for (int i = 0; i <= 60; i++) points.add(new double[]{i, (i % 2 == 0 ? 1 : -1)});
        var path = InkPath.curve(points);
        var it = path.getPathIterator(null, 0.02);
        double[] p = new double[6];
        assertEquals(PathIterator.SEG_MOVETO, it.currentSegment(p));
        assertEquals(0, p[0]);
        assertEquals(1, p[1]);
        int middle = 0;
        for (; !it.isDone(); it.next()) {
            it.currentSegment(p);
            if (p[0] >= 14 && p[0] < 51) {
                assertTrue(Math.abs(p[1]) < 0.3);
                middle++;
            }
        }
        assertTrue(middle > 0);
        assertEquals(60, path.getCurrentPoint().getX());
        assertEquals(1, path.getCurrentPoint().getY());
    }
}
