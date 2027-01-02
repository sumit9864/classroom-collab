package com.classroom.ui;

import com.classroom.client.StudentClient;
import com.classroom.model.*;
import com.classroom.server.TeacherServer;
import com.classroom.util.PptService;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.paint.Color;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.Pane;
import javafx.scene.canvas.Canvas;
import javafx.scene.control.*;
import javafx.scene.image.ImageView;
import javafx.scene.image.WritableImage;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xslf.usermodel.XSLFAutoShape;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;

import static com.classroom.model.MessageType.*;
import static org.junit.jupiter.api.Assertions.*;

/** Run on a desktop with mvn -Dtest=ClassroomUiIT test. No external server is needed. */
class ClassroomUiIT {
    @TempDir Path temp;

    @BeforeAll static void startup() {
        Platform.startup(() -> Platform.setImplicitExit(false));
    }

    @AfterAll static void shutdown() { Platform.exit(); }

    private static void fx(Runnable action) throws Exception {
        var task = new FutureTask<Void>(action, null);
        Platform.runLater(task);
        try { task.get(12, TimeUnit.SECONDS); }
        catch (ExecutionException e) { throw new AssertionError(e.getCause()); }
    }

    private static void await(BooleanSupplier check) throws Exception {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        boolean[] result = new boolean[1];
        do {
            fx(() -> result[0] = check.getAsBoolean());
            if (result[0]) return;
            Thread.sleep(25);
        } while (System.nanoTime() < until);
        fail("Timed out waiting for classroom state");
    }

    // Access existing controls without exposing mutable UI state to production callers.
    @SuppressWarnings("unchecked")
    private static <T> T field(Object obj, String name) {
        try {
            var f = obj.getClass().getDeclaredField(name);
            f.setAccessible(true);
            return (T) f.get(obj);
        } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
    }

    private static void call(Object obj, String name, Object arg) {
        try {
            var m = obj.getClass().getDeclaredMethod(name, arg.getClass());
            m.setAccessible(true);
            m.invoke(obj, arg);
        } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
    }

    private static Button zoom(Stage stage, String id) {
        return (Button) stage.getScene().lookup("#zoom-" + id);
    }

    private static void render(Stage stage) {
        stage.getScene().getRoot().applyCss();
        stage.getScene().getRoot().layout();
    }

    private static Stage login() {
        var s = new Stage();
        s.setScene(new LoginScreen().buildScene(s));
        s.show();
        render(s);
        return s;
    }

    private static ButtonBase control(Stage s, String id) {
        return (ButtonBase) s.getScene().lookup("#" + id);
    }

    private static TextField input(Stage s, String id) {
        return (TextField) s.getScene().lookup("#" + id);
    }

    private static String error(Stage s) {
        return ((Label) s.getScene().lookup("#login-error")).getText();
    }

    private static void join(Stage s, String port, String name) {
        control(s, "role-student").fire();
        input(s, "student-name").setText(name);
        input(s, "teacher-ip").setText("127.0.0.1");
        input(s, "join-port").setText(port);
        control(s, "session-submit").fire();
        assertTrue(control(s, "session-submit").isDisabled());
    }

    @Test void setupPreservesValuesAndRejectsInvalidInputsAndBusyPort() throws Exception {
        try (var busy = new java.net.ServerSocket(0)) {
            fx(() -> {
                Stage s = login();
                try {
                    assertEquals("5000", input(s, "host-port").getText());
                    for (String port : List.of("x", "1024", "65536", "")) {
                        input(s, "host-port").setText(port);
                        control(s, "session-submit").fire();
                        assertTrue(error(s).contains("1025"));
                    }
                    String port = Integer.toString(busy.getLocalPort());
                    input(s, "host-port").setText(port);
                    control(s, "session-submit").fire();
                    assertTrue(error(s).contains("in use"));
                    control(s, "role-student").fire();
                    assertEquals("", input(s, "teacher-ip").getText());
                    assertEquals("", input(s, "student-name").getText());
                    for (String name : List.of("", " Teacher ", "TEACHER_PPT")) {
                        input(s, "student-name").setText(name);
                        control(s, "session-submit").fire();
                        assertTrue(error(s).contains("name"));
                    }
                    input(s, "student-name").setText("Riya");
                    control(s, "session-submit").fire();
                    assertTrue(error(s).contains("IP"));
                    control(s, "theme-switch").fire();
                    control(s, "role-teacher").fire();
                    assertEquals(port, input(s, "host-port").getText());
                    control(s, "role-student").fire();
                    assertEquals("Riya", input(s, "student-name").getText());
                    assertEquals("Use light mode", control(s, "theme-switch").getAccessibleText());
                } finally { s.close(); }
            });
        }
    }

    @Test void failedJoinCanRetryAndTwoStudentsFollowLeaveAndRejoin() throws Exception {
        String port;
        try (var free = new java.net.ServerSocket(0)) { port = Integer.toString(free.getLocalPort()); }
        Stage[] windows = new Stage[3];
        try {
            fx(() -> join(windows[1] = login(), port, "Riya"));
            Stage first = windows[1];
            await(() -> !error(first).isBlank());
            fx(() -> {
                assertFalse(control(first, "session-submit").isDisabled());
                assertEquals(port, input(first, "join-port").getText());
                assertEquals("127.0.0.1", input(first, "teacher-ip").getText());
                assertEquals("Riya", input(first, "student-name").getText());
                Stage host = windows[0] = login();
                input(host, "host-port").setText(port);
                control(host, "theme-switch").fire();
                control(host, "session-submit").fire();
                assertEquals("Use light mode", control(host, "theme-switch").getAccessibleText());
                assertTrue(((Label)host.getScene().lookup("#session-address")).getText().endsWith(port));
                Node roster = host.getScene().lookup("#student-roster");
                assertFalse(roster.isManaged());
                control(host, "student-count").fire();
                assertTrue(roster.isVisible() && roster.isManaged());
                control(host, "roster-close").fire();
                assertFalse(roster.isManaged());
                control(host, "student-count").fire();
                control(first, "session-submit").fire();
                join(windows[2] = login(), port, "Akash");
            });
            Stage host = windows[0], second = windows[2];
            await(() -> "2".equals(control(host, "student-count").getText())
                    && control(first, "leave-session") != null && control(second, "leave-session") != null);
            fx(() -> {
                var names = (ListView<?>)host.getScene().lookup("#student-roster .list-view");
                assertTrue(names.getItems().containsAll(List.of("Riya", "Akash")));
                assertNull(control(first, "end-session"));
                assertNull(control(second, "lock-tabs"));
                control(first, "module-3").fire();
                control(host, "lock-tabs").fire();
                control(host, "module-1").fire();
            });
            await(() -> follows(first, 1) && follows(second, 1));
            fx(() -> {
                control(first, "module-3").fire();
                assertTrue(follows(first, 1));
                zoom(first, "in").fire();
                assertEquals("110%", zoom(first, "reset").getText());
                assertEquals("100%", zoom(second, "reset").getText());
                control(first, "theme-switch").fire();
                assertEquals("Use dark mode", control(second, "theme-switch").getAccessibleText());
                control(first, "leave-session").fire();
            });
            await(() -> "1".equals(control(host, "student-count").getText()));
            fx(() -> {
                assertFalse(first.isShowing());
                control(host, "module-2").fire();
                join(windows[1] = login(), port, "Riya");
            });
            Stage rejoined = windows[1];
            await(() -> "2".equals(control(host, "student-count").getText())
                    && follows(second, 2) && follows(rejoined, 2));
            fx(() -> control(host, "lock-tabs").fire());
            await(() -> !control(second, "module-3").isDisabled() && !control(rejoined, "module-0").isDisabled());
            fx(() -> {
                control(second, "module-3").fire();
                assertTrue(((ToggleButton)control(second, "module-3")).isSelected());
                assertTrue(((ToggleButton)control(rejoined, "module-2")).isSelected());
                control(second, "leave-session").fire();
                control(rejoined, "leave-session").fire();
            });
            await(() -> "0".equals(control(host, "student-count").getText()));
            fx(() -> {
                control(host, "end-session").fire();
                assertFalse(host.isShowing());
            });
            try (var available = new java.net.ServerSocket(Integer.parseInt(port))) {
                assertTrue(available.isBound());
            }
        } finally {
            fx(() -> { for (int i = 2; i >= 0; i--) if (windows[i] != null) windows[i].close(); });
        }
    }

    private static boolean follows(Stage s, int index) {
        Node lock = s.getScene().lookup("#lock-notice");
        return lock != null && lock.isVisible()
                && ((ToggleButton)control(s, "module-" + index)).isSelected()
                && control(s, "module-0").isDisabled()
                && ((TabPane)s.getScene().lookup(".modules")).getSelectionModel().getSelectedIndex() == index;
    }

    @Test void keyboardAndCompactLayoutsKeepSessionControlsReachable() throws Exception {
        fx(() -> {
            Stage s = login();
            try {
                for (int width : List.of(640, 990, 1366)) {
                    var root = s.getScene().getRoot();
                    root.resize(width, width == 1366 ? 768 : 540);
                    render(s);
                    Node card = root.lookup(".session-card");
                    Node theme = control(s, "theme-switch");
                    assertFalse(theme.getBoundsInParent().intersects(card.localToParent(card.getLayoutBounds())));
                    assertTrue(card.localToParent(card.getLayoutBounds()).getMaxX() <= width);
                    assertTrue(card.localToParent(card.getLayoutBounds()).getMaxY() <= root.getLayoutBounds().getHeight());
                }
                TextField port = input(s, "host-port");
                port.setText("1");
                port.requestFocus();
                port.fireEvent(new javafx.scene.input.KeyEvent(javafx.scene.input.KeyEvent.KEY_PRESSED,
                        "", "", javafx.scene.input.KeyCode.ENTER, false, false, false, false));
                assertTrue(error(s).contains("1025"));
                assertSame(port, s.getScene().getFocusOwner());
                port.fireEvent(new javafx.scene.input.KeyEvent(javafx.scene.input.KeyEvent.KEY_PRESSED,
                        "", "", javafx.scene.input.KeyCode.TAB, false, false, false, false));
                assertSame(control(s, "session-submit"), s.getScene().getFocusOwner());
                new TeacherUI(s, null).show();
                control(s, "student-count").fire();
                control(s, "module-1").fire();
                var root = s.getScene().getRoot();
                root.resize(900, 540);
                render(s);
                Node slides = ((TabPane)root.lookup(".modules")).getTabs().get(1).getContent();
                for (Node b : slides.lookupAll(".ppt-controls .button")) {
                    assertTrue(b.getLayoutBounds().getWidth() >= Math.floor(b.prefWidth(-1)),
                            () -> ((Button)b).getText() + " is clipped");
                }
                assertTrue(root.lookup("#student-roster").getBoundsInParent().getMaxX() <= 900);
                for (int i = 0; i < 4; i++) {
                    control(s, "module-" + i).fire();
                    assertEquals(i, ((TabPane)root.lookup(".modules")).getSelectionModel().getSelectedIndex());
                }
            } finally { s.close(); }
        });
    }

    private static ZoomView boardView(Stage stage) {
        return (ZoomView) ((TabPane) stage.getScene().lookup(".modules")).getTabs().get(0).getContent();
    }

    private static void layout(Stage stage, int width, int height) {
        stage.getScene().getRoot().resize(width, height);
        render(stage);
        render(stage);
    }

    private static void assertFits(Stage stage, WhiteboardPane board) {
        ZoomView view = boardView(stage);
        var viewport = view.getViewportBounds();
        var origin = view.localToScene(0, 0);
        var bounds = board.localToScene(board.getLayoutBounds());
        double scale = Math.min(viewport.getWidth()/board.getCanvasW(), viewport.getHeight()/board.getCanvasH());
        assertTrue(((ToggleButton)control(stage, "zoom-fit")).isSelected());
        assertEquals(scale, board.getZoom(), 0.00001);
        assertEquals(Math.round(100 * scale) + "%", zoom(stage, "reset").getText());
        assertEquals(board.getCanvasW()*scale, bounds.getWidth(), .05);
        assertEquals(board.getCanvasH()*scale, bounds.getHeight(), .05);
        assertEquals(origin.getX() + viewport.getWidth()/2, bounds.getCenterX(), .55);
        assertEquals(origin.getY() + viewport.getHeight()/2, bounds.getCenterY(), .55);
        assertTrue(view.lookupAll(".scroll-bar").stream().noneMatch(Node::isVisible));
    }

    private static void preset(Stage host, int index) {
        ((ComboBox<?>)host.getScene().lookup("#board-size")).getSelectionModel().select(index);
    }

    @Test void pageHistoryDrivesTheExistingToolbarAndFinishesTypingBeforeSwitching() throws Exception {
        fx(() -> {
            Stage host = new Stage();
            var teacher = new TeacherUI(host, null);
            teacher.show();
            try {
                WhiteboardPages pages = field(teacher, "whiteboardPages");
                WhiteboardPane board = field(teacher, "whiteboardPane");
                WhiteboardPane slides = field(teacher, "pptWhiteboardPane");
                var first = pages.activeId();
                assertEquals(1, pages.count());
                assertEquals(1280, board.getCanvasW());
                slides.applyStroke(new StrokeData(List.of(new double[]{32, 48}), "#333333", 3, true));
                slides.clearAnnotations();
                control(host, "tool-text").fire();
                var layer = board.getChildren().get(2);
                drag(layer, 15, 30, 265, 110);
                var editor = (TextArea)board.lookup("#inline-text");
                editor.setText("Draft");
                assertEquals("Draft", pages.currentContents().shapes.get(0).getText());
                assertTrue(board.editingText());
                editor.appendText(" on page one");
                var second = pages.addAfterActive();
                assertNull(board.lookup("#inline-text"));
                assertTrue(control(host, "undo").isDisabled());
                assertTrue(control(host, "redo").isDisabled());
                assertTrue(board.getShapeDataMap().isEmpty());
                assertEquals(1280, board.getCanvasW());
                preset(host, 1);
                assertEquals(1024, board.getCanvasW());
                control(host, "tool-pen").fire();
                control(host, "layer-annotate").fire();
                drag(board.getChildren().get(1), 30, 20, 65, 100);
                press(host, "Undo");
                assertFalse(control(host, "redo").isDisabled());

                pages.select(first);
                render(host);
                assertFits(host, board);
                var sizes = (ComboBox<?>) host.getScene().lookup("#board-size");
                assertEquals(2, sizes.getSelectionModel().getSelectedIndex());
                assertEquals("Draft on page one", pages.currentContents().shapes.get(0).getText());
                assertTrue(control(host, "redo").isDisabled());
                press(host, "Undo");
                assertTrue(board.getShapeDataMap().isEmpty());
                assertTrue(control(host, "undo").isDisabled());
                assertFalse(control(host, "redo").isDisabled());
                pages.select(second);
                render(host);
                assertFits(host, board);
                assertEquals(1, sizes.getSelectionModel().getSelectedIndex());
                press(host, "Redo");
                assertTrue(board.getFullState().strokes.get(0).isAnnotation());
                assertTrue(board.getShapeDataMap().isEmpty());
                assertEquals(1, slides.undo().strokes.size());
                assertEquals(1, pages.currentContents().strokes.size());
                assertTrue(pages.delete(second));
                press(host, "Redo");
                assertEquals("Draft on page one", pages.currentContents().shapes.get(0).getText());
                assertTrue(pages.currentContents().strokes.isEmpty());
            } finally { host.close(); }
        });
    }

    @Test void midResizeSwitchCommitsGeometryOnTheOriginalPageAndClearsSelection() throws Exception {
        fx(() -> {
            var host = new Stage();
            var teacher = new TeacherUI(host, null);
            teacher.show();
            try {
                WhiteboardPages pages = field(teacher, "whiteboardPages");
                WhiteboardPane board = field(teacher, "whiteboardPane");
                var first = pages.activeId();
                zoom(host, "reset").fire();
                render(host);
                var layer = (Pane)board.getChildren().get(2);
                control(host, "tool-rectangle").fire();
                drag(layer, 160, 120, 350, 270);
                control(host, "tool-select").fire();
                Node group = layer.getChildren().get(0);
                drag(group, 160, 120, 160, 120);
                var handle = layer.getChildren().get(3);
                pointer(handle, MouseEvent.MOUSE_PRESSED, 350, 270, 1, false);
                pointer(handle, MouseEvent.MOUSE_DRAGGED, 90, 50, 1, false);
                pages.addAfterActive();
                pointer(handle, MouseEvent.MOUSE_RELEASED, 15, 16, 1, false);
                assertTrue(control(host, "delete-shape").isDisabled());
                assertTrue(layer.getChildren().isEmpty());
                assertNull(board.undo());
                pages.select(first);
                var shape = pages.currentContents().shapes.get(0);
                assertEquals(90, shape.getX(), .01);
                assertEquals(50, shape.getY(), .01);
                assertEquals(70, shape.getW(), .01);
                assertEquals(70, shape.getH(), .01);
                assertEquals(190, board.undo().shapes.get(0).getW(), .01);
                assertTrue(board.undo().shapes.isEmpty());
                assertNull(board.undo());
            } finally { host.close(); }
        });
    }

    @Test void existingLateJoinSnapshotContainsOnlyTheActivePageAndNoTeacherHistory() throws Exception {
        var server = new TeacherServer(0, () -> {});
        server.start();
        Stage[] windows = new Stage[2];
        StudentUI[] peer = new StudentUI[1];
        WhiteboardPane[] boards = new WhiteboardPane[2];
        var client = new StudentClient("127.0.0.1", server.getPort(), "Guest", message -> {
            if (message.getType() != DISCONNECT) peer[0].handleMessage(message);
        });
        try {
            fx(() -> {
                var teacher = new TeacherUI(windows[0] = new Stage(), server);
                teacher.show();
                WhiteboardPages pages = field(teacher, "whiteboardPages");
                WhiteboardPane board = boards[0] = field(teacher, "whiteboardPane");
                drag(board.getChildren().get(1), 10, 15, 25, 30);
                pages.addAfterActive();
                preset(windows[0], 0);
                control(windows[0], "layer-annotate").fire();
                render(windows[0]);
                drag(board.getChildren().get(1), 85, 30, 98, 50);
                board.clearAnnotations();
                board.undo();
                peer[0] = new StudentUI(windows[1] = new Stage(), client);
                peer[0].show();
                boards[1] = field(peer[0], "whiteboardPane");
            });
            client.connect();
            await(() -> boards[1].getCanvasW() == 800 && !boards[1].getFullState().strokes.isEmpty());
            fx(() -> {
                var snapshot = boards[1].getFullState();
                assertEquals(1, snapshot.strokes.size());
                assertArrayEquals(new double[]{85, 30}, snapshot.strokes.get(0).getPoints().get(0), .01);
                assertTrue(snapshot.strokes.get(0).isAnnotation());
                assertNull(boards[1].undo());
                assertNull(boards[1].redo());
                assertTrue(boards[0].canRedo().get());
                press(windows[0], "Redo");
            });
            await(() -> boards[1].getFullState().strokes.isEmpty());
        } finally {
            client.disconnect();
            fx(() -> { for (int i = 1; i >= 0; i--) if (windows[i] != null) windows[i].close(); });
            server.stop();
        }
    }

    @Test void fitCentersAllPresetsAndManualZoomStaysLocalToTheWhiteboard() throws Exception {
        fx(() -> {
            Stage s = new Stage();
            var teacher = new TeacherUI(s, null);
            teacher.show();
            try {
                WhiteboardPane board = field(teacher, "whiteboardPane");
                int[][] presets = {{800,500}, {1024,768}, {1280,720}, {1920,1080}};
                for (int index = 0; index < presets.length; index++) {
                    preset(s, index);
                    layout(s, 1419, 899);
                    assertEquals(presets[index][0], board.getCanvasW());
                    assertEquals(presets[index][1], board.getCanvasH());
                    assertFits(s, board);
                    if (index == 0) assertTrue(board.getZoom() > 1);
                    control(s, "student-count").fire();
                    layout(s, 900, 540);
                    assertFits(s, board);
                    if (index == 3) assertTrue(board.getZoom() < .5);
                    control(s, "student-count").fire();
                    layout(s, 1024, 768);
                    assertFits(s, board);
                }
                double fitted = board.getZoom();
                zoom(s, "in").fire();
                render(s);
                assertTrue(board.getZoom() > fitted);
                assertFalse(boardView(s).isFittingBoard());
                zoom(s, "reset").fire();
                layout(s, 900, 540);
                assertEquals(1, board.getZoom());
                assertEquals(1920, board.localToScene(board.getLayoutBounds()).getWidth(), .01);
                assertEquals(2, boardView(s).lookupAll(".scroll-bar").stream().filter(Node::isVisible).count());
                control(s, "module-2").fire();
                assertFalse(control(s, "zoom-fit").isManaged());
                zoom(s, "in").fire();
                control(s, "module-0").fire();
                control(s, "student-count").fire();
                layout(s, 1366, 768);
                assertEquals("100%", zoom(s, "reset").getText());
                assertEquals(1, board.getZoom());
                control(s, "zoom-fit").fire();
                render(s);
                assertFits(s, board);
                control(s, "module-2").fire();
                assertEquals("110%", zoom(s, "reset").getText());
            } finally { s.close(); }
        });
    }

    @Test void fractionalFitKeepsPointerAndHandleCoordinatesAtAllEdges() throws Exception {
        fx(() -> {
            Stage s = new Stage();
            var teacher = new TeacherUI(s, null);
            teacher.show();
            try {
                WhiteboardPane page = field(teacher, "whiteboardPane");
                preset(s, 3);
                control(s, "student-count").fire();
                layout(s, 915, 554);
                assertFits(s, page);
                var view = boardView(s);
                var vp = view.getViewportBounds();
                double scale = vp.getWidth() / 1920;
                double top = (vp.getHeight() - 1080 * scale)/2;
                var ink = page.getChildren().get(1);
                // Derive pointer locations from the viewport without using page.localToScene.
                for (double x : new double[]{10, 1910}) for (double y : new double[]{10, 1070}) {
                    var at = view.localToScene(x * scale, top + y * scale);
                    for (var type : List.of(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED)) {
                        ink.fireEvent(new MouseEvent(type, at.getX(), at.getY(), at.getX(), at.getY(),
                                MouseButton.PRIMARY, 1, false, false, false, false, type == MouseEvent.MOUSE_PRESSED,
                                false, false, false, false, true, null));
                    }
                    var strokes = page.getFullState().strokes;
                    assertArrayEquals(new double[]{x,y}, strokes.get(strokes.size()-1).getPoints().get(0), .01);
                }
                assertEquals(4, page.getFullState().strokes.size());
                control(s, "tool-rectangle").fire();
                Pane overlay = (Pane)page.getChildren().get(2);
                drag(overlay, 1400, 620, 1800, 960);
                control(s, "tool-select").fire();
                Node shape = overlay.getChildren().get(0);
                pointer(shape, MouseEvent.MOUSE_PRESSED, 1400, 620, 1, false);
                pointer(shape, MouseEvent.MOUSE_RELEASED, 1400, 620, 1, false);
                var handle = (javafx.scene.shape.Rectangle)overlay.getChildren().get(3);
                assertEquals(8, handle.getWidth()*scale, .01);
                pointer(handle, MouseEvent.MOUSE_PRESSED, 1800, 960, 1, false);
                control(s, "student-count").fire();
                layout(s, 1366, 768);
                assertFits(s, page);
                assertEquals(8, handle.getWidth()*page.getZoom(), .01);
                pointer(handle, MouseEvent.MOUSE_DRAGGED, 1200, 420, 1, false);
                pointer(handle, MouseEvent.MOUSE_RELEASED, 1200, 420, 1, false);
                var resized = page.getFullState().shapes.get(0);
                assertEquals(1200, resized.getX(), .01);
                assertEquals(420, resized.getY(), .01);
                assertEquals(200, resized.getW(), .01);
                assertEquals(200, resized.getH(), .01);
                press(s, "Undo");
                assertEquals(1800, page.getFullState().shapes.get(0).getX()+
                        page.getFullState().shapes.get(0).getW(), .01);
                control(s, "tool-text").fire();
                drag(overlay, 1550, 940, 1910, 1030);
                var input = (TextArea)page.lookup("#inline-text");
                input.setText("Edge note");
                layout(s, 1100, 600);
                assertEquals("Edge note", input.getText());
                key(input, javafx.scene.input.KeyCode.ENTER, true);
                assertEquals(1550, page.getFullState().shapes.get(1).getX(), .01);
            } finally { s.close(); }
        });
    }

    @Test void livePreviewSurvivesBackingResolutionChangesWithoutCreatingHistory() throws Exception {
        fx(() -> {
            var student = new WhiteboardPane(false, null);
            student.setCanvasSize(800, 500);
            var partial = new StrokeData(List.of(new double[]{10, 60}, new double[]{180, 60}), "#2354FF", 3, false);
            student.applyStrokeProgress(partial);
            assertEquals(1, alpha(student, 3, 70, 60));
            student.setFittedZoom(1.9);
            assertEquals(1600, ((Canvas)student.getChildren().get(3)).getWidth());
            // A node snapshot includes its inverse backing transform and stays in page units.
            assertEquals(1, alpha(student, 3, 70, 60));
            assertEquals(0, alpha(student, 3, 140, 120));
            student.setFittedZoom(.34);
            assertEquals(1, alpha(student, 3, 70, 60));
            assertTrue(student.getFullState().strokes.isEmpty());
            student.applyStroke(partial);
            assertEquals(0, alpha(student, 3, 70, 60));
            assertEquals(1, student.getFullState().strokes.size());
            assertNull(student.undo());
        });
    }

    @Test void liveClassKeepsLogicalInkWhenPresetsShrinkAndGrow() throws Exception {
        var server = new TeacherServer(0, () -> {});
        server.start();
        Stage[] stages = new Stage[2];
        WhiteboardPane[] pages = new WhiteboardPane[2];
        StudentUI[] peer = new StudentUI[1];
        var client = new StudentClient("127.0.0.1", server.getPort(), "Learner", message -> {
            if (message.getType() != DISCONNECT) peer[0].handleMessage(message);
        });
        try {
            fx(() -> {
                Stage host = stages[0] = new Stage(), guest = stages[1] = new Stage();
                var teacher = new TeacherUI(host, server);
                teacher.show();
                peer[0] = new StudentUI(guest, client);
                peer[0].show();
                pages[0] = field(teacher, "whiteboardPane");
                pages[1] = field(peer[0], "whiteboardPane");
                host.setMaximized(false);
                guest.setMaximized(false);
                host.setWidth(1440); host.setHeight(880);
                guest.setWidth(820); guest.setHeight(560);
                preset(host, 3);
                render(host);
                drag(pages[0].getChildren().get(1), 1780, 1000, 1890, 1040);
                control(host, "layer-annotate").fire();
                control(host, "tool-rectangle").fire();
                drag(pages[0].getChildren().get(2), 1600, 810, 1810, 920);
            });
            Stage host = stages[0], guest = stages[1];
            WhiteboardPane teacher = pages[0], student = pages[1];
            client.connect();
            await(() -> student.getCanvasW() == 1920 && student.getShapeDataMap().size() == 1);
            fx(() -> {
                render(host);
                render(guest);
                assertFits(host, teacher);
                assertFits(guest, student);
                assertNotEquals(teacher.getZoom(), student.getZoom(), .01);
                control(guest, "theme-switch").fire();
                zoom(guest, "reset").fire();
                control(host, "student-count").fire();
                preset(host, 0);
            });
            await(() -> student.getCanvasW() == 800);
            fx(() -> {
                render(host);
                render(guest);
                assertFits(host, teacher);
                assertEquals(1, student.getZoom());
                assertEquals(1, student.getFullState().strokes.size());
                assertEquals(1, student.getFullState().shapes.size());
                control(guest, "zoom-fit").fire();
                preset(host, 3);
            });
            await(() -> student.getCanvasW() == 1920);
            fx(() -> {
                render(host);
                render(guest);
                assertFits(host, teacher);
                assertFits(guest, student);
                for (var page : pages) {
                    assertEquals(1080, page.getCanvasH());
                    var state = page.getFullState();
                    assertArrayEquals(new double[]{1890,1040}, state.strokes.get(0).getPoints().get(1), .01);
                    assertEquals(1600, state.shapes.get(0).getX(), .01);
                    assertTrue(state.shapes.get(0).isAnnotation());
                    double green = page.getChildren().get(0).snapshot(null, null)
                            .getPixelReader().getColor(1835, 1020).getGreen();
                    assertTrue(page == student ? green > .8 : green < .2);
                }
                press(host, "Undo");
            });
            await(() -> student.getShapeDataMap().isEmpty());
            fx(() -> {
                assertEquals(1, student.getFullState().strokes.size());
                assertEquals(1920, student.getCanvasW());
                press(host, "Redo");
            });
            await(() -> student.getShapeDataMap().size() == 1);
            fx(() -> {
                assertEquals(1600, student.getFullState().shapes.get(0).getX(), .01);
                assertNull(student.undo());
            });
        } finally {
            client.disconnect();
            fx(() -> { for (int i = 1; i >= 0; i--) if (stages[i] != null) stages[i].close(); });
            server.stop();
        }
    }

    @Test void scrollingAndManualZoomKeepTheSameLogicalPointUnderTheViewportCenter() throws Exception {
        Stage[] windows = new Stage[1];
        WhiteboardPane[] pages = new WhiteboardPane[1];
        try {
            fx(() -> {
                var stage = windows[0] = new Stage();
                var teacher = new TeacherUI(stage, null);
                teacher.show();
                pages[0] = field(teacher, "whiteboardPane");
                stage.setMaximized(false);
                stage.setWidth(1000);
                stage.setHeight(650);
                preset(stage, 3);
                render(stage);
                zoom(stage, "reset").fire();
            });
            Stage stage = windows[0];
            WhiteboardPane page = pages[0];
            await(() -> boardView(stage).getViewportBounds().getWidth() < 1000);
            double[] target = new double[2];
            fx(() -> {
                ZoomView view = boardView(stage);
                view.setHvalue(.73);
                view.setVvalue(.68);
                render(stage);
                var center = view.localToScene(view.getViewportBounds().getWidth()/2, view.getViewportBounds().getHeight()/2);
                var local = page.sceneToLocal(center);
                assertTrue(local.getX() > 960 && local.getY() > 540);
                target[0] = local.getX();
                target[1] = local.getY();
                for (int i=0; i<4; i++) zoom(stage, "in").fire();
            });
            fx(() -> {
                render(stage);
                ZoomView view = boardView(stage);
                var center = view.localToScene(view.getViewportBounds().getWidth()/2, view.getViewportBounds().getHeight()/2);
                var local = page.sceneToLocal(center);
                assertEquals(target[0], local.getX(), 1);
                assertEquals(target[1], local.getY(), 1);
                assertEquals(1.4, page.getZoom());
                var layer = page.getChildren().get(1);
                for (var type : List.of(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED)) {
                    layer.fireEvent(new MouseEvent(type, center.getX(), center.getY(), center.getX(), center.getY(),
                            MouseButton.PRIMARY, 1, false, false, false, false, type == MouseEvent.MOUSE_PRESSED,
                            false, false, false, false, true, null));
                }
                assertArrayEquals(target, page.getFullState().strokes.get(0).getPoints().get(0), 1);
                control(stage, "zoom-fit").fire();
                render(stage);
                assertFits(stage, page);
            });
        } finally { fx(() -> { if (windows[0] != null) windows[0].close(); }); }
    }

    @Test void independentZoomOnEveryTabForBothRoles() throws Exception {
        for (boolean teacher : List.of(true, false)) {
            fx(() -> {
                Stage stage = new Stage();
                Object role;
                if (teacher) {
                    var t = new TeacherUI(stage, null);
                    t.show();
                    role = t;
                } else {
                    var s = new StudentUI(stage, null);
                    s.show();
                    role = s;
                }
                try {
                    stage.setMaximized(false);
                    stage.setWidth(950);
                    stage.setHeight(650);
                    render(stage);
                    TabPane tabs = field(role, "tabPane");
                    WhiteboardPane board = field(role, "whiteboardPane");
                    WhiteboardPane slide = field(role, "pptWhiteboardPane");
                    TextArea editor = field(role, teacher ? "codeEditor" : "codeViewer");
                    TextArea gutter = field(role, "lineNumbers");
                    VBox files = field(role, "fileListBox");
                    Button in = zoom(stage, "in"), out = zoom(stage, "out"), reset = zoom(stage, "reset");
                    reset.fire(); // Check manual steps from actual size, independent of display size.
                    in.fire();
                    assertEquals(1.1, board.getZoom());
                    tabs.getSelectionModel().select(1);
                    slide.showSlide(new WritableImage(640, 480));
                    render(stage);
                    var mark = new ShapeData(ShapeData.ShapeType.RECT, 320, 240, 80, 60, "#FF0000", 2, null, 0, true);
                    slide.addShape(mark);
                    ImageView image = (ImageView)slide.getChildren().get(0);
                    double baseWidth = image.localToScene(image.getLayoutBounds()).getWidth();
                    for (int i = 0; i < 5; i++) in.fire();
                    render(stage);
                    var bounds = image.localToScene(image.getLayoutBounds());
                    assertEquals(baseWidth * 1.5, bounds.getWidth(), 0.1);
                    var pt = slide.localToScene(mark.getX(), mark.getY());
                    assertEquals(0.25, (pt.getX() - bounds.getMinX()) / bounds.getWidth(), 0.001);
                    assertEquals(0.25, (pt.getY() - bounds.getMinY()) / bounds.getHeight(), 0.001);
                    assertEquals(320, slide.getFullState().shapes.get(0).getX());
                    assertEquals(1.1, board.getZoom());
                    tabs.getSelectionModel().select(2);
                    editor.setText("abc\ndef\n");
                    render(stage);
                    in.fire();
                    render(stage);
                    assertEquals(15.4, editor.getFont().getSize(), 0.01);
                    assertEquals("Maple Mono", editor.getFont().getFamily());
                    assertEquals(editor.getFont(), gutter.getFont());
                    assertEquals("1\n2\n3", gutter.getText());
                    assertEquals("abc\ndef\n", editor.getText());
                    tabs.getSelectionModel().select(3);
                    render(stage);
                    double initial = files.getLocalToSceneTransform().getMxx();
                    out.fire();
                    assertEquals(0.9 * initial, files.getLocalToSceneTransform().getMxx(), 0.001);
                    for (int i = 0; i < 30; i++) in.fire();
                    assertEquals("300%", reset.getText());
                    assertTrue(in.isDisabled());
                    for (int i = 0; i < 30; i++) out.fire();
                    assertEquals("50%", reset.getText());
                    assertTrue(out.isDisabled());
                    reset.fire();
                    assertEquals("100%", reset.getText());
                    tabs.getSelectionModel().select(1);
                    assertEquals("150%", reset.getText());
                    reset.fire();
                    assertEquals(1, slide.getZoom());
                } finally { stage.close(); }
            });
        }
    }

    @Test void actualLoginFormsStartAndJoinASession() throws Exception {
        Stage[] stages = new Stage[2];
        int port;
        try (var socket = new java.net.ServerSocket(0)) { port = socket.getLocalPort(); }
        try {
            fx(() -> {
                for (int i = 0; i < 2; i++) {
                    stages[i] = new Stage();
                    new com.classroom.Main.Desktop().start(stages[i]);
                }
            });
            await(() -> Arrays.stream(stages).allMatch(s -> s.isShowing() && s.getHeight() > 0));
            fx(() -> {
                for (int i = 0; i < 2; i++) {
                    Stage stage = stages[i];
                    render(stage);
                    if (i == 0) {
                        ((TextField)stage.getScene().lookup(".login-field")).setText(Integer.toString(port));
                    } else {
                        stage.getScene().getRoot().lookupAll(".role-toggle").stream()
                                .map(ToggleButton.class::cast).filter(b -> b.getText().contains("Student"))
                                .findFirst().orElseThrow().fire();
                        render(stage);
                        for (Node node : stage.getScene().getRoot().lookupAll(".login-field")) {
                            TextField input = (TextField) node;
                            if (!input.getText().isEmpty()) input.setText(Integer.toString(port));
                            else input.setText(input.getPromptText().contains("192.") ? "127.0.0.1" : "Student");
                        }
                    }
                    ((Button) stage.getScene().lookup(".btn-primary")).fire();
                }
            });
            await(() -> stages[1].getTitle() != null && stages[1].getTitle().contains("Student")
                    && ((ListView<?>)stages[0].getScene().lookup("#student-roster .list-view")).getItems().contains("Student"));
        } finally {
            fx(() -> {
                if (stages[1] != null) stages[1].close();
                if (stages[0] != null) stages[0].close();
            });
        }
    }

    private static void drag(Node node, double x, double y, double endX, double endY) {
        for (var type : List.of(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_DRAGGED, MouseEvent.MOUSE_RELEASED)) {
            boolean first = type == MouseEvent.MOUSE_PRESSED;
            // Use page units even when the underlying Canvas has more pixels.
            Node page = node instanceof Canvas ? node.getParent() : node;
            var at = page.localToScene(first ? x : endX, first ? y : endY);
            node.fireEvent(new MouseEvent(type, at.getX(), at.getY(), at.getX(), at.getY(),
                    MouseButton.PRIMARY, 1, false, false, false, false, type != MouseEvent.MOUSE_RELEASED,
                    false, false, false, false, true, null));
        }
    }

    private static void press(Stage stage, String label) {
        if (label.startsWith("Clear")) {
            var menu = (MenuButton)control(stage, "clear-menu");
            menu.show();
            menu.getItems().stream().filter(item -> label.equalsIgnoreCase(item.getText()))
                    .findFirst().orElseThrow().fire();
            menu.hide();
        } else control(stage, label.toLowerCase(Locale.ROOT)).fire();
    }

    @Test void zoomedInputKeepsLogicalCoordinatesAndPenWidthThroughUndo() throws Exception {
        fx(() -> {
            var stage = new Stage();
            var teacher = new TeacherUI(stage, null);
            teacher.show();
            try {
                render(stage);
                WhiteboardPane page = field(teacher, "whiteboardPane");
                var sizes = (ComboBox<?>)stage.getScene().lookup(".combo-box");
                assertEquals("800x500 (Small)", sizes.getItems().get(0));
                assertEquals("1280x720 (Large)", sizes.getValue());
                var width = (MenuButton)control(stage, "stroke-width");
                width.show();
                var content = ((CustomMenuItem)width.getItems().get(0)).getContent();
                assertEquals(3, ((Slider)content.lookup("#stroke-slider")).getValue());
                width.hide();
                zoom(stage, "reset").fire(); // Exercise backing resolution at manual zoom.
                page.setCanvasSize(300, 210);
                page.setZoom(3);
                render(stage);
                Canvas layer = (Canvas)page.getChildren().get(1);
                assertEquals(900, layer.getWidth());
                drag(layer, 30, 70, 140, 70);
                drag(layer, 90, 110, 90, 110);
                var strokes = page.getFullState().strokes;
                assertEquals(3, strokes.get(0).getStrokeWidth());
                assertArrayEquals(new double[]{30, 70}, strokes.get(0).getPoints().get(0), 0.001);
                assertArrayEquals(new double[]{140, 70}, strokes.get(0).getPoints().get(1), 0.001);
                assertEquals(1, strokes.get(1).getPoints().size());
                var image = page.snapshot(null, null);
                assertEquals(900, image.getWidth());
                assertEquals(0, image.getPixelReader().getColor(270, 330).getRed(), 0.01);
                assertEquals(0, image.getPixelReader().getColor(240, 210).getRed(), 0.01);
                press(stage, "Clear Board");
                assertTrue(page.getFullState().strokes.isEmpty());
                page.setZoom(1);
                press(stage, "Undo");
                assertEquals(strokes, page.getFullState().strokes);
                assertEquals(0, page.snapshot(null, null).getPixelReader().getColor(80, 70).getRed(), 0.01);
                press(stage, "Redo");
                assertTrue(page.getFullState().strokes.isEmpty());
            } finally { stage.close(); }
        });
    }

    private static void pointer(Node layer, javafx.event.EventType<MouseEvent> type,
                                double x, double y, int clicks, boolean alt) {
        Node page = layer instanceof Canvas ? layer.getParent() : layer;
        var pt = page.localToScene(x, y);
        boolean down = type == MouseEvent.MOUSE_PRESSED || type == MouseEvent.MOUSE_DRAGGED;
        layer.fireEvent(new MouseEvent(type, pt.getX(), pt.getY(), pt.getX(), pt.getY(),
                MouseButton.PRIMARY, clicks, false, false, alt, false, down, false, false,
                false, false, true, null));
    }

    private static void key(Node input, javafx.scene.input.KeyCode code, boolean shortcut) {
        input.fireEvent(new javafx.scene.input.KeyEvent(javafx.scene.input.KeyEvent.KEY_PRESSED, "", "",
                code, false, shortcut, false, false));
    }

    private static double alpha(WhiteboardPane pane, int index, int x, int y) {
        var params = new javafx.scene.SnapshotParameters();
        params.setFill(javafx.scene.paint.Color.TRANSPARENT);
        var image = pane.getChildren().get(index).snapshot(params, null);
        return image.getPixelReader().getColor(x, y).getOpacity();
    }

    private static void setWidth(Stage s, int width) {
        var button = (MenuButton)control(s, "stroke-width");
        button.show();
        var panel = ((CustomMenuItem)button.getItems().get(0)).getContent();
        ((Slider)panel.lookup("#stroke-slider")).setValue(width);
        button.hide();
        assertEquals(width + " px", button.getText());
    }

    @Test void teacherToolsDrawImmediatelyAndRememberInkAcrossModules() throws Exception {
        fx(() -> {
            Stage s = new Stage();
            TeacherUI teacher = new TeacherUI(s, null);
            teacher.show();
            try {
                render(s);
                WhiteboardPane page = field(teacher, "whiteboardPane");
                WhiteboardPane slides = field(teacher, "pptWhiteboardPane");
                var ink = page.getChildren().get(1);
                var shapes = page.getChildren().get(2);
                assertTrue(((ToggleButton)control(s, "tool-pen")).isSelected());
                assertTrue(((ToggleButton)control(s, "ink-black")).isSelected());
                assertTrue(control(s, "undo").isDisabled());
                drag(ink, 20, 70, 200, 70);
                var stroke = page.getFullState().strokes.get(0);
                assertEquals("#000000", stroke.getColorHex());
                assertEquals(3, stroke.getStrokeWidth());
                control(s, "tool-arrow").fire();
                pointer(shapes, MouseEvent.MOUSE_PRESSED, 40, 120, 1, false);
                assertTrue(page.getShapeDataMap().isEmpty());
                pointer(shapes, MouseEvent.MOUSE_DRAGGED, 190, 120, 1, false);
                pointer(shapes, MouseEvent.MOUSE_RELEASED, 190, 120, 1, false);
                var arrow = page.getFullState().shapes.get(0);
                assertEquals(ShapeData.ShapeType.ARROW, arrow.getType());
                assertEquals("#000000", arrow.getStrokeHex());
                assertEquals(3, arrow.getStrokeWidth());
                control(s, "ink-blue").fire();
                setWidth(s, 7);
                for (String tool : List.of("rectangle", "ellipse", "line", "arrow")) {
                    control(s, "tool-" + tool).fire();
                    assertFalse(((InkPalette)control(s, "ink-palette")).isShowing());
                    drag(shapes, 300, 300, 420, 370);
                    var state = page.getFullState();
                    var shape = state.shapes.get(state.shapes.size()-1);
                    assertEquals("#2354FF", shape.getStrokeHex());
                    assertEquals(7, shape.getStrokeWidth());
                }
                control(s, "tool-eraser").fire();
                assertFalse(s.getScene().lookup("#quick-colors").isVisible());
                control(s, "tool-pen").fire();
                assertTrue(s.getScene().lookup("#quick-colors").isVisible());
                assertTrue(((ToggleButton)control(s, "ink-blue")).isSelected());
                control(s, "module-1").fire();
                assertTrue(s.getScene().lookup("#board-size").isDisabled());
                assertTrue(control(s, "undo").isDisabled());
                assertEquals(Color.web("#2354FF"), field(slides, "currentColor"));
                assertEquals(7d, (double)field(slides, "strokeWidth"));
                control(s, "ink-green").fire();
                for (int module : List.of(2, 3)) {
                    control(s, "module-" + module).fire();
                    assertFalse(s.getScene().lookup("#drawing-rail").isManaged());
                    assertFalse(s.getScene().lookup("#drawing-controls").isManaged());
                }
                control(s, "module-0").fire();
                assertFalse(control(s, "undo").isDisabled());
                assertTrue(s.getScene().lookup("#drawing-rail").isManaged());
                assertFalse(s.getScene().lookup("#board-size").isDisabled());
                drag(ink, 30, 50, 250, 50);
                var last = page.getFullState().strokes.get(1);
                assertEquals("#009969", last.getColorHex());
                assertEquals(7, last.getStrokeWidth());
            } finally { s.close(); }
        });
    }

    @Test void layerCommandsShortcutsAndSelectionFollowTheVisibleSurface() throws Exception {
        fx(() -> {
            Stage s = new Stage();
            TeacherUI teacher = new TeacherUI(s, null);
            teacher.show();
            try {
                render(s);
                WhiteboardPane page = field(teacher, "whiteboardPane");
                var shapes = (Pane)page.getChildren().get(2);
                var ink = page.getChildren().get(1);
                control(s, "tool-rectangle").fire();
                drag(shapes, 60, 60, 180, 160);
                control(s, "tool-select").fire();
                assertTrue(control(s, "delete-shape").isDisabled());
                Node rect = shapes.getChildren().get(0);
                pointer(rect, MouseEvent.MOUSE_PRESSED, 60, 60, 1, false);
                pointer(rect, MouseEvent.MOUSE_RELEASED, 60, 60, 1, false);
                assertFalse(control(s, "delete-shape").isDisabled());
                key(page, javafx.scene.input.KeyCode.DELETE, false);
                assertTrue(page.getShapeDataMap().isEmpty());
                assertTrue(control(s, "delete-shape").isDisabled());
                key(page, javafx.scene.input.KeyCode.Z, true);
                assertEquals(1, page.getShapeDataMap().size());
                key(page, javafx.scene.input.KeyCode.Y, true);
                assertTrue(page.getShapeDataMap().isEmpty());
                control(s, "undo").fire();
                control(s, "tool-pen").fire();
                control(s, "layer-annotate").fire();
                drag(ink, 30, 80, 150, 80);
                assertTrue(control(s, "redo").isDisabled());
                control(s, "layer-board").fire();
                press(s, "Clear Board");
                assertTrue(page.getShapeDataMap().isEmpty());
                assertTrue(page.getFullState().strokes.get(0).isAnnotation());
                press(s, "Clear Annotations");
                assertTrue(page.getFullState().strokes.isEmpty());
                control(s, "undo").fire();
                control(s, "undo").fire();
                assertEquals(1, page.getShapeDataMap().size());
                assertEquals(1, page.getFullState().strokes.size());
                control(s, "redo").fire();
                control(s, "redo").fire();
                assertTrue(page.getFullState().strokes.isEmpty());
                assertTrue(page.getShapeDataMap().isEmpty());
                assertTrue(control(s, "redo").isDisabled());
                control(s, "tool-text").fire();
                drag(shapes, 70, 90, 320, 140);
                TextArea text = (TextArea)page.lookup("#inline-text");
                text.setText("Initial text");
                key(text, javafx.scene.input.KeyCode.Z, true);
                assertTrue(page.editingText());
                assertTrue(page.getFullState().strokes.isEmpty());
                text.setText("Saved text");
                control(s, "tool-pen").fire();
                assertFalse(page.editingText());
                assertEquals("Saved text", page.getFullState().shapes.get(0).getText());
                press(s, "Undo");
                assertTrue(page.getShapeDataMap().isEmpty());
            } finally { s.close(); }
        });
    }

    @Test void localContrastAndCompactLayoutPreserveInkAndStudentReadOnlyMode() throws Exception {
        fx(() -> {
            Stage s = new Stage();
            var student = new StudentUI(s, null);
            student.show();
            try {
                render(s);
                assertNull(s.getScene().lookup("#drawing-rail"));
                assertNull(s.getScene().lookup("#drawing-controls"));
                WhiteboardPane page = field(student, "whiteboardPane");
                page.applyStroke(new StrokeData(List.of(new double[]{40, 40}, new double[]{190, 40}), "#000000", 3, false));
                page.addShape(new ShapeData(ShapeData.ShapeType.TEXT, 10, 90, 180, 55, "#000000", 3, "Test", 16, false));
                for (boolean dark : List.of(true, false)) {
                    control(s, "theme-switch").fire();
                    var pixels = page.getChildren().get(0).snapshot(null, null).getPixelReader();
                    assertEquals(dark, pixels.getColor(100, 40).getRed() > .8);
                    var label = (javafx.scene.text.Text)page.getChildren().get(2).lookup("Text");
                    assertEquals(dark, ((Color)label.getFill()).getRed() > .8);
                    assertEquals("#000000", page.getFullState().strokes.get(0).getColorHex());
                    assertEquals("#000000", page.getFullState().shapes.get(0).getStrokeHex());
                    assertNull(page.undo());
                }
            } finally { s.close(); }

            Stage host = new Stage();
            new TeacherUI(host, null).show();
            try {
                var root = host.getScene().getRoot();
                control(host, "student-count").fire();
                for (int width : List.of(900, 1024, 1120, 1366)) {
                    int height = width == 900 ? 510 : 700;
                    root.resize(width, height);
                    render(host);
                    for (String id : List.of("tool-select", "delete-shape", "board-size", "clear-menu", "zoom-in")) {
                        Node n = root.lookup("#" + id);
                        var bounds = n.localToScene(n.getLayoutBounds());
                        assertTrue(bounds.getMinY() >= 0 && bounds.getMaxY() <= height &&
                                bounds.getMinX() >= 0 && bounds.getMaxX() <= width, id + " at " + width);
                    }
                    Node tools = root.lookup("#drawing-rail"), surface = root.lookup(".modules");
                    assertTrue(tools.getBoundsInParent().getMaxX() <= surface.localToParent(surface.getLayoutBounds()).getMinX(),
                            () -> "Rail " + tools.getBoundsInParent() + " board " + surface.localToParent(surface.getLayoutBounds()));
                    var footer = root.lookup("#drawing-controls");
                    assertTrue(footer.localToScene(footer.getLayoutBounds()).getMinY() >=
                            surface.localToScene(surface.getLayoutBounds()).getMaxY());
                }
            } finally { host.close(); }
        });
    }

    @Test void nestedSelectionMovesOnlyInnerObjectAndCanCycleToParent() throws Exception {
        fx(() -> {
            var pane = new WhiteboardPane(true, null);
            pane.setZoom(1.5);
            pane.setDrawMode(WhiteboardPane.DrawMode.SELECT);
            var inner = new ShapeData(ShapeData.ShapeType.ELLIPSE, 80, 70, 80, 60, "#0066ff", 3, null, 0, false);
            var outer = new ShapeData(ShapeData.ShapeType.RECT, 10, 10, 300, 250, "#000000", 3, null, 0, false);
            pane.addShape(inner);
            pane.addShape(outer);
            var layer = (Pane)pane.getChildren().get(2);
            var top = layer.getChildren().get(1);
            drag(top, 120, 100, 135, 110);
            assertEquals(95, inner.getX(), 0.01);
            assertEquals(80, inner.getY(), 0.01);
            assertEquals(10, outer.getX());
            pointer(top, MouseEvent.MOUSE_PRESSED, 135, 110, 1, true);
            pointer(top, MouseEvent.MOUSE_RELEASED, 135, 110, 1, true);
            pane.deleteSelectedShape();
            assertEquals(Set.of(inner.getId()), pane.getShapeDataMap().keySet());
            assertEquals(2, pane.undo().shapes.size());
            assertEquals(80, pane.undo().shapes.get(0).getX());
        });
    }

    @Test void paletteSharesSwatchesAndCustomColorsAcrossDrawingSurfaces() throws Exception {
        fx(() -> {
            Stage stage = new Stage();
            var teacher = new TeacherUI(stage, null);
            teacher.show();
            try {
                render(stage);
                var palette = (InkPalette)stage.getScene().lookup("#ink-palette");
                palette.show();
                var popup = ((CustomMenuItem)palette.getItems().get(0)).getContent();
                var grid = (Canvas)popup.lookup("#ink-grid");
                assertEquals(Color.BLACK, InkPalette.colorAt(0));
                assertEquals(Color.WHITE, InkPalette.colorAt(117));
                assertEquals(Color.RED, InkPalette.colorAt(53));
                pointer(grid, MouseEvent.MOUSE_CLICKED, 33, 99, 1, false);
                assertFalse(palette.isShowing());
                WhiteboardPane board = field(teacher, "whiteboardPane");
                WhiteboardPane slide = field(teacher, "pptWhiteboardPane");
                assertEquals(Color.RED, field(board, "currentColor"));
                assertEquals(Color.RED, field(slide, "currentColor"));
                palette.show();
                TextField hex = (TextField)popup.lookup("#ink-hex");
                hex.setText("invalid");
                hex.fireEvent(new javafx.event.ActionEvent());
                assertTrue(palette.isShowing());
                hex.setText("#5A1D87");
                hex.fireEvent(new javafx.event.ActionEvent());
                assertFalse(palette.isShowing());
                assertEquals(Color.web("#5A1D87"), field(board, "currentColor"));
                assertEquals(Color.web("#5A1D87"), field(slide, "currentColor"));
            } finally { stage.close(); }
        });
    }

    @Test void textGuideIsStableOverInkAndDisappearsAfterEditing() throws Exception {
        fx(() -> {
            Stage stage = new Stage();
            var page = new WhiteboardPane(true, null);
            page.setCanvasSize(300, 160);
            page.setCanvasBgColor(Color.web("#75DCBE"), "#75DCBE");
            var scene = new javafx.scene.Scene(new javafx.scene.Group(page), 910, 500);
            stage.setScene(scene);
            stage.show();
            try {
                page.setDrawMode(WhiteboardPane.DrawMode.SHAPE_TEXT);
                var layer = (Pane)page.getChildren().get(2);
                drag(layer, 30, 30, 250, 120);
                var input = (InlineTextEditor)page.lookup("#inline-text");
                input.setText("abc");
                for (String theme : List.of("light", "dark")) {
                    scene.getStylesheets().setAll(getClass().getResource("/theme-" + theme + ".css").toExternalForm());
                    for (double zoom : new double[]{0.5, 1, 1.3, 3}) {
                        page.setZoom(zoom);
                        input.appendText("d");
                        render(stage);
                        var before = page.snapshot(null, null);
                        input.deletePreviousChar();
                        render(stage);
                        var after = page.snapshot(null, null);
                        assertEquals("abc", input.getText());
                        assertEquals(0xff75dcbe, after.getPixelReader().getArgb((int)(200*zoom), (int)(90*zoom)));
                        int x = (int)(30*zoom), y = (int)(30*zoom);
                        int right = (int)(250*zoom)-1, bottom = (int)(120*zoom)-1;
                        for (int edge = 0; edge < 4; edge++) {
                            int dark = 0;
                            for (int i = 2; i < (edge < 2 ? right-x : bottom-y)-1; i++) {
                                int px = edge < 2 ? x+i : edge == 2 ? x : right;
                                int py = edge < 2 ? (edge == 0 ? y : bottom) : y+i;
                                int pixel = after.getPixelReader().getArgb(px,py);
                                assertEquals(before.getPixelReader().getArgb(px,py), pixel);
                                if (((pixel >> 8) & 255) < 160) dark++;
                            }
                            assertTrue(dark > 6, "Missing edge " + edge + " at zoom " + zoom);
                        }
                    }
                }
                page.setZoom(1);
                page.finishText(true);
                assertNull(page.lookup("#text-guide"));
                var reader = page.snapshot(null, null).getPixelReader();
                for (int x = 29; x <= 251; x++) {
                    assertEquals(0xff75dcbe, reader.getArgb(x, 30));
                    assertEquals(0xff75dcbe, reader.getArgb(x, 120));
                }
            } finally { stage.close(); }
        });
    }

    @Test void inlineTypingIsOneEditAndEscapeRestoresOriginal() throws Exception {
        fx(() -> {
            Stage stage = new Stage();
            var page = new WhiteboardPane(true, null);
            var peer = new WhiteboardPane(false, null);
            page.setShapeCallbacks(peer::addShape, peer::updateShape, peer::removeShape);
            stage.setScene(new javafx.scene.Scene(new javafx.scene.Group(page), 900, 600));
            stage.show();
            try {
                page.setDrawMode(WhiteboardPane.DrawMode.SHAPE_TEXT);
                Pane layer = (Pane)page.getChildren().get(2);
                drag(layer, 50, 70, 230, 110);
                render(stage);
                var input = (TextArea)stage.getScene().lookup("#inline-text");
                assertNotNull(input);
                input.setText("One");
                assertEquals("One", peer.getFullState().shapes.get(0).getText());
                input.appendText("\nTwo\nThree");
                key(input, javafx.scene.input.KeyCode.ENTER, true);
                assertFalse(page.editingText());
                var original = page.getFullState().shapes.get(0);
                assertEquals("One\nTwo\nThree", original.getText());
                assertTrue(original.getH() > 40);
                assertEquals(original.getText(), peer.getFullState().shapes.get(0).getText());
                page.setDrawMode(WhiteboardPane.DrawMode.SELECT);
                Node group = layer.getChildren().get(0);
                drag(group, 70, 88, 70, 88);
                pointer(group, MouseEvent.MOUSE_CLICKED, 70, 88, 2, true);
                assertFalse(page.editingText(), "Cycling through overlapping objects must not open the editor");
                pointer(group, MouseEvent.MOUSE_CLICKED, 70, 88, 2, false);
                input = (TextArea)stage.getScene().lookup("#inline-text");
                input.setText("Canceled");
                assertEquals("Canceled", peer.getFullState().shapes.get(0).getText());
                key(input, javafx.scene.input.KeyCode.ESCAPE, false);
                assertEquals(original.getText(), peer.getFullState().shapes.get(0).getText());
                page.setDrawMode(WhiteboardPane.DrawMode.SHAPE_TEXT);
                drag(layer, 70, 88, 70, 88);
                input = (TextArea)stage.getScene().lookup("#inline-text");
                input.setText("Changed");
                input.appendText(" again");
                drag(layer, 500, 500, 500, 500);
                assertFalse(page.editingText(), "Click away should commit without opening another editor");
                assertEquals(1, page.getFullState().shapes.size());
                assertEquals(original.getText(), page.undo().shapes.get(0).getText());
                assertTrue(page.undo().shapes.isEmpty());
                assertNull(page.undo());
                page.redo();
                assertEquals("Changed again", page.redo().shapes.get(0).getText());
                drag(layer, 70, 88, 70, 88);
                ((TextArea)stage.getScene().lookup("#inline-text")).clear();
                page.finishText(true);
                assertTrue(page.getFullState().shapes.isEmpty());
                assertEquals("Changed again", page.undo().shapes.get(0).getText());
            } finally { stage.close(); }
        });
    }

    @Test void annotationEraserIsTemporaryUntilTheFinalStroke() throws Exception {
        fx(() -> {
            var page = new WhiteboardPane(false, null);
            var line = new StrokeData(List.of(new double[]{40, 75}, new double[]{130, 75}), "#110000", 5, true);
            page.applyStroke(line);
            var eraser = new StrokeData(List.of(new double[]{60, 25}, new double[]{60, 100}), "#00000000", 6, true);
            assertEquals(1, alpha(page, 1, 60, 75));
            page.applyStrokeProgress(eraser);
            assertEquals(0, alpha(page, 1, 60, 75));
            assertEquals(1, page.getFullState().strokes.size());
            page.setCanvasBgColor(javafx.scene.paint.Color.BLACK, "#122334");
            assertEquals(0, alpha(page, 1, 60, 75));
            page.clearStrokeProgress();
            assertEquals(1, alpha(page, 1, 60, 75));
            page.applyStrokeProgress(eraser);
            page.applyStroke(eraser);
            assertEquals(0, alpha(page, 1, 60, 75));
            assertEquals(2, page.getFullState().strokes.size());
        });
    }

    private static void testSharedSlide(TeacherUI teacher, StudentUI student, Stage[] windows) throws Exception {
        var bytes = new java.io.ByteArrayOutputStream();
        var image = new java.awt.image.BufferedImage(800, 600, java.awt.image.BufferedImage.TYPE_INT_RGB);
        javax.imageio.ImageIO.write(image, "png", bytes);
        WhiteboardPane[] boards = new WhiteboardPane[2];
        fx(() -> {
            boards[0] = field(teacher, "pptWhiteboardPane");
            boards[1] = field(student, "pptWhiteboardPane");
            TabPane tabs = field(teacher, "tabPane");
            tabs.getSelectionModel().select(1);
            call(teacher, "displayAndBroadcastSlide", new SlideData(bytes.toByteArray(), 0, 1));
            render(windows[0]);
            zoom(windows[0], "in").fire();
            zoom(windows[0], "in").fire();
        });
        await(() -> boards[1].getCanvasH() == 960 && ((TabPane)field(student, "tabPane"))
                .getSelectionModel().getSelectedIndex() == 1);
        fx(() -> {
            zoom(windows[1], "out").fire();
            render(windows[1]);
            control(windows[0], "tool-rectangle").fire();
            Node layer = boards[0].getChildren().stream().filter(Pane.class::isInstance).findFirst().orElseThrow();
            drag(layer, 320, 240, 640, 480);
            control(windows[0], "tool-pen").fire();
            boards[0].setCurrentColor(javafx.scene.paint.Color.RED);
            setWidth(windows[0], 8);
            Canvas pen = (Canvas)boards[0].getChildren().get(2);
            drag(pen, 30, 80, 250, 80);
            control(windows[0], "tool-eraser").fire();
        });
        await(() -> boards[1].getFullState().strokes.size() == 1);
        fx(() -> {
            assertEquals(1, alpha(boards[1], 1, 100, 80));
            var pen = boards[0].getChildren().get(2);
            pointer(pen, MouseEvent.MOUSE_PRESSED, 100, 60, 1, false);
            pointer(pen, MouseEvent.MOUSE_DRAGGED, 100, 100, 1, false);
        });
        // Hold the pointer down until the student actually sees the erasure.
        await(() -> alpha(boards[1], 1, 100, 80) == 0);
        fx(() -> {
            assertEquals(1, boards[1].getFullState().strokes.size());
            pointer(boards[0].getChildren().get(2), MouseEvent.MOUSE_RELEASED, 100, 100, 1, false);
        });
        await(() -> boards[1].getFullState().strokes.size() == 2);
        fx(() -> {
            assertEquals(1.2, boards[0].getZoom());
            assertEquals(0.9, boards[1].getZoom());
            for (var board : boards) {
                ShapeData shape = board.getFullState().shapes.get(0);
                assertEquals(320, shape.getX(), 0.02);
                assertEquals(240, shape.getY(), 0.02);
                assertEquals(320, shape.getW(), 0.02);
                var bounds = board.getChildren().get(0).localToScene(board.getChildren().get(0).getLayoutBounds());
                var pos = board.localToScene(shape.getX(), shape.getY());
                assertEquals(0.25, (pos.getX() - bounds.getMinX()) / bounds.getWidth(), 0.001);
                assertEquals(0.25, (pos.getY() - bounds.getMinY()) / bounds.getHeight(), 0.001);
                var params = new javafx.scene.SnapshotParameters();
                params.setFill(javafx.scene.paint.Color.TRANSPARENT);
                var ink = board.getChildren().get(1).snapshot(params, null).getPixelReader();
                assertEquals(0, ink.getColor(100, 80).getOpacity());
                assertEquals(1, ink.getColor(180, 80).getRed());
            }
        });
        // Use the actual buttons and check the peer after each operation.
        fx(() -> {
            control(windows[0], "tool-pen").fire();
            control(windows[0], "layer-annotate").fire();
            drag(boards[0].getChildren().get(2), 55, 250, 355, 250);
        });
        await(() -> boards[1].getFullState().strokes.size() == 3);
        String[] commands = {"Clear Board", "Clear Annotations", "Undo", "Undo", "Redo", "Redo"};
        int[] expectedInk = {1, 0, 1, 3, 1, 0};
        for (int i = 0; i < commands.length; i++) {
            int step = i;
            fx(() -> press(windows[0], commands[step]));
            await(() -> boards[1].getFullState().strokes.size() == expectedInk[step]);
            fx(() -> {
                var state = boards[1].getFullState();
                assertEquals(expectedInk[step], boards[0].getFullState().strokes.size());
                assertEquals(step == 3 ? 1 : 0, state.shapes.size());
                if (state.strokes.size() == 1) assertTrue(state.strokes.get(0).isAnnotation());
                assertEquals(0.9, boards[1].getZoom());
                assertEquals(1.2, boards[0].getZoom());
            });
        }
    }

    @Test void localSessionLateJoinLockCodeFileAndDisconnect() throws Exception {
        TeacherServer server = new TeacherServer(0, () -> {});
        server.start();
        Stage[] windows = new Stage[2];
        TeacherUI[] teacher = new TeacherUI[1];
        StudentUI[] student = new StudentUI[1];
        var disconnected = new CountDownLatch(1);
        var client = new StudentClient("127.0.0.1", server.getPort(), "Student", message -> {
            if (message.getType() == DISCONNECT) disconnected.countDown();
            else student[0].handleMessage(message);
        });
        // A slow handshake on one socket must not prevent a second student joining.
        try (var slow = new Socket("127.0.0.1", server.getPort())) {
            fx(() -> {
                windows[0] = new Stage();
                windows[1] = new Stage();
                teacher[0] = new TeacherUI(windows[0], server);
                teacher[0].show();
                student[0] = new StudentUI(windows[1], null);
                student[0].show();
                TabPane tabs = field(teacher[0], "tabPane");
                tabs.getSelectionModel().select(2);
                TextArea editor = field(teacher[0], "codeEditor");
                editor.setText("first line\nsecond line");
                ((ToggleButton)windows[0].getScene().lookup(".btn-sync")).fire();
            });
            client.connect();
            await(() -> {
                TabPane tabs = field(student[0], "tabPane");
                TextArea code = field(student[0], "codeViewer");
                return code.getText().equals("first line\nsecond line")
                        && tabs.getSelectionModel().getSelectedIndex() == 2;
            });
            fx(() -> {
                TextArea editor = field(teacher[0], "codeEditor");
                editor.clear();
            });
            await(() -> ((TextArea)field(student[0], "codeViewer")).getText().isEmpty());
            testSharedSlide(teacher[0], student[0], windows);
            WhiteboardPane[] pages = new WhiteboardPane[2];
            fx(() -> {
                pages[0] = field(teacher[0], "whiteboardPane");
                pages[1] = field(student[0], "whiteboardPane");
                ((TabPane)field(teacher[0], "tabPane")).getSelectionModel().select(0);
                render(windows[0]);
                control(windows[0], "tool-text").fire();
                drag(pages[0].getChildren().get(2), 100, 100, 320, 150);
                ((TextArea)pages[0].lookup("#inline-text")).setText("Live");
            });
            await(() -> pages[1].getShapeDataMap().size() == 1);
            fx(() -> ((TextArea)pages[0].lookup("#inline-text")).appendText(" text"));
            await(() -> pages[1].getFullState().shapes.get(0).getText().equals("Live text"));
            fx(() -> {
                assertTrue(pages[0].editingText());
                key(pages[0].lookup("#inline-text"), javafx.scene.input.KeyCode.ESCAPE, false);
            });
            await(() -> pages[1].getShapeDataMap().isEmpty());
            byte[] data = new byte[FileShareData.CHUNK_SIZE * 3 + 47];
            new Random(17).nextBytes(data);
            File file = Files.write(temp.resolve("lecture.bin"), data).toFile();
            fx(() -> call(teacher[0], "sendFileAsync", file));
            await(() -> ((List<?>)field(student[0], "completedFiles")).size() == 1);
            fx(() -> {
                TabPane tabs = field(student[0], "tabPane");
                assertEquals(3, tabs.getSelectionModel().getSelectedIndex());
                var completed = (List<?>)field(student[0], "completedFiles");
                File received = field(completed.get(0), "tempFile");
                try { assertArrayEquals(data, Files.readAllBytes(received.toPath())); }
                catch (IOException e) { throw new AssertionError(e); }
                student[0].handleMessage(new Message(FILE_SHARE_START, FileShareData.start("x", "short", 50, 1), "Teacher"));
                student[0].handleMessage(new Message(FILE_SHARE_COMPLETE, FileShareData.complete("x", "short", 50), "Teacher"));
            });
            await(() -> {
                VBox list = field(student[0], "fileListBox");
                return list.lookupAll(".label").stream().anyMatch(n -> ((Label)n).getText().contains("Incomplete transfer"));
            });
            fx(() -> assertEquals(1, ((List<?>)field(student[0], "completedFiles")).size()));
            server.stop();
            assertTrue(disconnected.await(6, TimeUnit.SECONDS));
            assertFalse(client.isConnected());
        } finally {
            client.disconnect();
            server.stop();
            fx(() -> { for (Stage s : windows) if (s != null) s.close(); });
        }
    }

    @Test void slideNavigationAndExportKeepOriginalGeometry() throws Exception {
        Path original = temp.resolve("slides.pptx"), output = temp.resolve("annotated.pptx");
        try (var deck = new XMLSlideShow(); var stream = Files.newOutputStream(original)) {
            deck.setPageSize(new java.awt.Dimension(720, 540));
            for (int i = 0; i < 8; ++i) deck.createSlide();
            deck.write(stream);
        }
        var service = new PptService();
        var loaded = new CompletableFuture<Void>();
        var exported = new CompletableFuture<Void>();
        var error = new CompletableFuture<String>();
        try {
            fx(() -> service.loadAsync(original.toFile(), () -> loaded.complete(null),
                    reason -> loaded.completeExceptionally(new IOException(reason))));
            loaded.get(18, TimeUnit.SECONDS);
            fx(() -> {
                assertEquals(8, service.getTotalSlides());
                assertEquals(0, service.getCurrentIndex());
                assertTrue(service.getCurrentSlideData().getImageBytes().length > 0);
            });
            // Walk past the image cache limit, then jump back to the evicted first slide.
            for (int target : List.of(1, 2, 3, 4, 5, 6, 7, 0)) {
                int step = target - service.getCurrentIndex();
                var moved = new CompletableFuture<SlideData>();
                fx(() -> service.navigate(step, moved::complete,
                        msg -> moved.completeExceptionally(new IOException(msg))));
                assertEquals(target, moved.get(10, TimeUnit.SECONDS).getSlideIndex());
            }
            fx(() -> {
                assertEquals(0, service.getCurrentIndex());
                service.loadAsync(temp.resolve("missing.pptx").toFile(), () -> error.complete(""), error::complete);
            });
            assertFalse(error.get(5, TimeUnit.SECONDS).isBlank());
            var retained = new CompletableFuture<SlideData>();
            fx(() -> service.navigate(1, retained::complete,
                    msg -> retained.completeExceptionally(new IOException(msg))));
            assertEquals(1, retained.get(10, TimeUnit.SECONDS).getSlideIndex());
            var arrow = new ShapeData(ShapeData.ShapeType.ARROW, 960, 720, -640, -480, "#0044FF", 4, null, 0, false);
            var ink = new StrokeData(List.of(new double[]{60, 90}, new double[]{300, 90}), "#FF0000", 5, false);
            var erase = new StrokeData(List.of(new double[]{180, 80}, new double[]{180, 100}), "#00000000", 8, false);
            var dot = new StrokeData(List.of(new double[]{35, 45}), "#FF0000", 3, true);
            var curved = new StrokeData(List.of(new double[]{5, 5}, new double[]{35, 18},
                    new double[]{40, 55}, new double[]{80, 30}), "#1144EE", 3, false);
            fx(() -> service.exportAllSlidesWithMarkings(Map.of(0, List.of(ink, erase), 1, List.of(dot, curved)), Map.of(0, List.of(arrow)),
                    1280, 960, output.toFile(), () -> exported.complete(null),
                    reason -> exported.completeExceptionally(new IOException(reason))));
            exported.get(12, TimeUnit.SECONDS);
            try (var input = Files.newInputStream(output); var deck = new XMLSlideShow(input)) {
                var shapes = deck.getSlides().get(0).getShapes();
                assertEquals(2, shapes.size(), "eraser must not create a black line");
                var line = (XSLFAutoShape)shapes.get(1);
                assertTrue(line.getFlipHorizontal());
                assertTrue(line.getFlipVertical());
                assertEquals(180, line.getAnchor().getX(), 0.01);
                assertEquals(360, line.getAnchor().getWidth(), 0.01);
                var inkShapes = deck.getSlides().get(1).getShapes();
                assertEquals(2, inkShapes.size());
                var curve = (org.apache.poi.xslf.usermodel.XSLFFreeformShape)inkShapes.get(0);
                var it = curve.getPath().getPathIterator(null);
                int segments = 0;
                while (!it.isDone()) { segments++; it.next(); }
                assertTrue(segments > curved.getPoints().size());
                assertEquals(3 * 720.0 / 1280, inkShapes.get(1).getAnchor().getWidth(), 0.01);
            }
            try (var input = Files.newInputStream(original); var deck = new XMLSlideShow(input)) {
                assertTrue(deck.getSlides().get(0).getShapes().isEmpty());
            }
        } finally { service.shutdown(); }
    }
}
