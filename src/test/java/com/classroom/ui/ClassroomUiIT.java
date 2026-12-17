package com.classroom.ui;

import com.classroom.client.StudentClient;
import com.classroom.model.*;
import com.classroom.server.TeacherServer;
import com.classroom.util.PptService;
import javafx.application.Platform;
import javafx.scene.Node;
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
                    && ((ListView<?>)stages[0].getScene().lookup(".left-panel .list-view")).getItems().contains("Student"));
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
            var at = node.localToScene(first ? x : endX, first ? y : endY);
            node.fireEvent(new MouseEvent(type, at.getX(), at.getY(), at.getX(), at.getY(),
                    MouseButton.PRIMARY, 1, false, false, false, false, type != MouseEvent.MOUSE_RELEASED,
                    false, false, false, false, true, null));
        }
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
            boards[0].setDrawMode(WhiteboardPane.DrawMode.SHAPE_RECT);
            Node layer = boards[0].getChildren().stream().filter(Pane.class::isInstance).findFirst().orElseThrow();
            drag(layer, 320, 240, 640, 480);
            boards[0].setDrawMode(WhiteboardPane.DrawMode.FREEHAND);
            boards[0].setCurrentColor(javafx.scene.paint.Color.RED);
            boards[0].setStrokeWidth(8);
            Canvas pen = (Canvas)boards[0].getChildren().get(2);
            drag(pen, 30, 80, 250, 80);
            boards[0].setDrawMode(WhiteboardPane.DrawMode.ERASER);
            drag(pen, 100, 60, 100, 100);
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
            deck.createSlide();
            deck.createSlide();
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
                assertEquals(2, service.getTotalSlides());
                assertEquals(0, service.getCurrentIndex());
                assertTrue(service.getCurrentSlideData().getImageBytes().length > 0);
                service.navigate(1, page -> assertEquals(1, page.getSlideIndex()), Assertions::fail);
                service.navigate(-1, page -> assertEquals(0, page.getSlideIndex()), Assertions::fail);
                assertEquals(0, service.getCurrentIndex());
                service.loadAsync(temp.resolve("missing.pptx").toFile(), () -> error.complete(""), error::complete);
            });
            assertFalse(error.get(5, TimeUnit.SECONDS).isBlank());
            var arrow = new ShapeData(ShapeData.ShapeType.ARROW, 960, 720, -640, -480, "#0044FF", 4, null, 0, false);
            var ink = new StrokeData(List.of(new double[]{60, 90}, new double[]{300, 90}), "#FF0000", 5, false);
            var erase = new StrokeData(List.of(new double[]{180, 80}, new double[]{180, 100}), "#00000000", 8, false);
            fx(() -> service.exportAllSlidesWithMarkings(Map.of(0, List.of(ink, erase)), Map.of(0, List.of(arrow)),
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
                assertTrue(deck.getSlides().get(1).getShapes().isEmpty());
            }
            try (var input = Files.newInputStream(original); var deck = new XMLSlideShow(input)) {
                assertTrue(deck.getSlides().get(0).getShapes().isEmpty());
            }
        } finally { service.shutdown(); }
    }
}
