package com.classroom;

import com.classroom.model.ShapeData;
import com.classroom.model.ShapeData.ShapeType;
import com.classroom.model.StrokeData;
import com.classroom.ui.WhiteboardPane;
import com.classroom.ui.WhiteboardPane.FullState;
import javafx.event.EventType;
import javafx.scene.Cursor;
import javafx.scene.Group;
import javafx.scene.Node;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.Pane;
import javafx.scene.paint.Color;
import javafx.scene.shape.Rectangle;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static javafx.scene.input.MouseEvent.*;
import static org.junit.jupiter.api.Assertions.*;

class WhiteboardPaneTest {
    private static StrokeData stroke(double x, boolean annotation, String color) {
        return new StrokeData(List.of(new double[]{x, 20}, new double[]{x, 80}),
                color, 4, annotation);
    }

    private static ShapeData shape(ShapeType type) {
        return new ShapeData(type, 100, 100, 80, 60, "#336699", 2, "Text", 14, false);
    }

    @Test
    void studentThemeChangesKeepCommittedInkAndErasersButNotPreviews() {
        WhiteboardPane student = new WhiteboardPane(false, null);
        var ink = stroke(20, false, "#FF0000");
        var annotation = stroke(30, true, "#00FF00");
        var eraser = stroke(30, true, "#00000000");
        student.applyStrokeProgress(ink);
        assertTrue(student.getFullState().strokes.isEmpty());
        student.applyStroke(ink);
        student.applyStroke(annotation);
        student.applyStroke(eraser);
        student.setCanvasBgColor(Color.web("#1a2035"), "#0d1117");
        student.setCanvasBgColor(Color.WHITE, "#e0e0e0");
        assertEquals(List.of(ink, annotation, eraser), student.getFullState().strokes);
        assertNull(student.undo());
        assertNull(student.redo());
    }

    @Test
    void resizePreservesSnapshotAndSubsequentStrokesAndRespectsLayerClears() {
        WhiteboardPane student = new WhiteboardPane(false, null);
        var first = stroke(1100, false, "#001122");
        var next = stroke(1150, true, "#FF0044");
        var box = shape(ShapeType.RECT);
        var snapshot = new FullState(1280, 720, List.of(first), List.of(box));
        student.applyFullState(snapshot);
        student.applyStroke(next);
        student.setCanvasSize(800, 500);
        student.setCanvasSize(1920, 1080);
        assertEquals(List.of(first, next), student.getFullState().strokes);
        assertTrue(student.getShapeDataMap().containsKey(box.getId()));
        assertNull(student.undo(), "Receiving a snapshot must not enable student undo");

        student.clearWhiteboard();
        student.setCanvasSize(1280, 720);
        assertEquals(List.of(next), student.getFullState().strokes);
        assertTrue(student.getShapeDataMap().isEmpty());
        student.applyStroke(first);
        student.clearAnnotations();
        student.setCanvasSize(1024, 768);
        assertEquals(List.of(first), student.getFullState().strokes);
        student.applyFullState(new FullState(800, 500, List.of(next), List.of()));
        assertEquals(List.of(next), student.getFullState().strokes);
    }

    @Test
    void undoLimitDoesNotTrimVisibleInkOrLateJoinState() {
        WhiteboardPane teacher = new WhiteboardPane(true, null);
        WhiteboardPane student = new WhiteboardPane(false, null);
        List<StrokeData> ink = new ArrayList<>();
        for (int i = 0; i < 125; i++) {
            ink.add(stroke(i + 10, false, "#204060"));
            teacher.applyStroke(ink.get(i));
        }
        teacher.setCanvasSize(1280, 720);
        student.applyFullState(teacher.getFullState());
        assertEquals(ink, student.getFullState().strokes);
        student.applyFullState(teacher.undo());
        assertEquals(ink.subList(0, 124), student.getFullState().strokes);
        student.applyFullState(teacher.redo());
        assertEquals(ink, student.getFullState().strokes);
        for (int i = 0; i < 100; i++) assertNotNull(teacher.undo());
        assertNull(teacher.undo());
        assertEquals(ink.subList(0, 25), teacher.getFullState().strokes);
    }

    // Exercise the real selection and drag handlers on detached JavaFX nodes.
    private static void mouse(Node node, EventType<MouseEvent> type, double x, double y) {
        node.fireEvent(new MouseEvent(type, x, y, x, y, MouseButton.PRIMARY, 1,
                false, false, false, false, type != MOUSE_RELEASED, false, false,
                false, false, true, null));
    }

    private static Rectangle selectHandle(WhiteboardPane board, int index) {
        board.setDrawMode(WhiteboardPane.DrawMode.SELECT);
        Pane overlay = (Pane) board.getChildren().stream().filter(Pane.class::isInstance)
                .findFirst().orElseThrow();
        Group group = (Group) overlay.getChildren().get(0);
        mouse(group, MOUSE_PRESSED, 100, 100);
        mouse(group, MOUSE_RELEASED, 100, 100);
        return overlay.getChildren().stream().filter(Rectangle.class::isInstance)
                .map(Rectangle.class::cast).skip(index).findFirst().orElseThrow();
    }

    private static void assertGeometry(ShapeData s, double x, double y, double w, double h) {
        assertArrayEquals(new double[]{x, y, w, h},
                new double[]{s.getX(), s.getY(), s.getW(), s.getH()}, 1e-8);
    }

    @Test
    void everyBoxCornerCanCrossEitherAxisBothAxesAndReturnInOneDrag() {
        for (var type : List.of(ShapeType.RECT, ShapeType.ELLIPSE, ShapeType.TEXT)) {
            for (int i = 0; i < 4; i++) {
                var teacher = new WhiteboardPane(true, null);
                var student = new WhiteboardPane(false, null);
                var box = shape(type);
                teacher.setShapeCallbacks(null, s -> student.updateShape(s.copy()), null);
                teacher.addShape(box);
                student.addShape(box.copy());
                teacher.setZoom(1.5);
                var handle = selectHandle(teacher, i);
                double x = i == 0 || i == 3 ? 100 : 180;
                double y = i < 2 ? 100 : 160;
                double fixedX = 280 - x, fixedY = 260 - y;
                double beyondX = fixedX + (fixedX - x) / 2;
                double beyondY = fixedY + (fixedY - y) / 2;
                mouse(handle, MOUSE_PRESSED, x * 1.5, y * 1.5);
                mouse(handle, MOUSE_DRAGGED, beyondX * 1.5, y * 1.5);
                assertGeometry(box, Math.min(beyondX, fixedX), 100, 40, 60);
                mouse(handle, MOUSE_DRAGGED, x * 1.5, beyondY * 1.5);
                assertGeometry(box, 100, Math.min(beyondY, fixedY), 80, 30);
                mouse(handle, MOUSE_DRAGGED, x * 1.5, y * 1.5);
                assertGeometry(box, 100, 100, 80, 60);
                mouse(handle, MOUSE_DRAGGED, beyondX * 1.5, beyondY * 1.5);
                mouse(handle, MOUSE_RELEASED, beyondX * 1.5, beyondY * 1.5);
                double minX = Math.min(beyondX, fixedX), minY = Math.min(beyondY, fixedY);
                assertGeometry(box, minX, minY, 40, 30);
                assertEquals(beyondX, handle.getX() + handle.getWidth() / 2, 1e-8);
                assertEquals(beyondY, handle.getY() + handle.getHeight() / 2, 1e-8);
                assertGeometry(student.getShapeDataMap().get(box.getId()), minX, minY, 40, 30);
                assertGeometry(teacher.undo().shapes.get(0), 100, 100, 80, 60);
                assertGeometry(teacher.redo().shapes.get(0), minX, minY, 40, 30);
            }
        }
    }

    @Test
    void resizeUsesReleaseLocationAndSupportsAnotherDragOnTheFlippedHandle() {
        var teacher = new WhiteboardPane(true, null);
        var box = shape(ShapeType.RECT);
        box.setH(7);
        teacher.addShape(box);
        var handle = selectHandle(teacher, 0);
        // Grab slightly off centre. The moving edge should retain the grab offset.
        mouse(handle, MOUSE_PRESSED, 102, 101);
        mouse(handle, MOUSE_DRAGGED, 182, 101);
        assertGeometry(box, 180, 100, 0, 7);
        mouse(handle, MOUSE_RELEASED, 185, 101);
        assertGeometry(box, 180, 100, 10, 7);
        assertEquals(Cursor.NE_RESIZE, handle.getCursor());
        mouse(handle, MOUSE_PRESSED, 190, 100);
        mouse(handle, MOUSE_DRAGGED, 225, 130);
        mouse(handle, MOUSE_RELEASED, 225, 130);
        assertGeometry(box, 180, 107, 45, 23);
        assertEquals(Cursor.SE_RESIZE, handle.getCursor());
        assertGeometry(teacher.undo().shapes.get(0), 180, 100, 10, 7);
        assertGeometry(teacher.undo().shapes.get(0), 100, 100, 80, 7);
    }

    @Test
    void laterDragsDoNotMutateShapeMessagesWaitingToBeSent() {
        var teacher = new WhiteboardPane(true, null);
        List<ShapeData> added = new ArrayList<>();
        List<ShapeData> updated = new ArrayList<>();
        teacher.setShapeCallbacks(added::add, updated::add, null);
        teacher.setDrawMode(WhiteboardPane.DrawMode.SHAPE_RECT);
        Node overlay = teacher.getChildren().stream().filter(Pane.class::isInstance)
                .findFirst().orElseThrow();
        mouse(overlay, MOUSE_PRESSED, 100, 100);
        mouse(overlay, MOUSE_DRAGGED, 180, 160);
        mouse(overlay, MOUSE_RELEASED, 180, 160);
        var handle = selectHandle(teacher, 0);
        var snapshot = teacher.getFullState();
        mouse(handle, MOUSE_PRESSED, 100, 100);
        mouse(handle, MOUSE_DRAGGED, 230, 210);
        mouse(handle, MOUSE_RELEASED, 230, 210);
        assertGeometry(added.get(0), 100, 100, 0, 0);
        assertGeometry(snapshot.shapes.get(0), 100, 100, 80, 60);
        assertGeometry(updated.get(0), 100, 100, 80, 60);
        assertGeometry(updated.get(updated.size() - 1), 180, 160, 50, 50);
        assertGeometry(teacher.undo().shapes.get(0), 100, 100, 80, 60);
        assertTrue(teacher.undo().shapes.isEmpty(), "Selection should not consume an undo step");
    }

    @Test
    void lineAndArrowEndpointsStayDirectionalWhenMirrored() {
        for (var type : List.of(ShapeType.LINE, ShapeType.ARROW)) {
            for (int i = 0; i < 2; i++) {
                var teacher = new WhiteboardPane(true, null);
                ShapeData line = shape(type);
                teacher.addShape(line);
                var handle = selectHandle(teacher, i);
                double x = i == 0 ? 100 : 180, y = i == 0 ? 100 : 160;
                double endX = i == 0 ? 200 : 80, endY = i == 0 ? 190 : 70;
                mouse(handle, MOUSE_PRESSED, x, y);
                mouse(handle, MOUSE_DRAGGED, endX, endY);
                mouse(handle, MOUSE_RELEASED, endX, endY);
                assertGeometry(line, i == 0 ? 200 : 100, i == 0 ? 190 : 100, -20, -30);
            }
        }
    }
}
