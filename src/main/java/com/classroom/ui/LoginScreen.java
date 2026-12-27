package com.classroom.ui;

import com.classroom.client.StudentClient;
import com.classroom.server.TeacherServer;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.scene.shape.SVGPath;
import javafx.scene.transform.Scale;
import javafx.stage.Stage;

/** Local session setup. The two forms retain their values when the role changes. */
public class LoginScreen {
    private final AppTheme theme = new AppTheme(false);
    private final TextField hostPort = input("host-port", "Port", "5000", "");
    private final TextField name = input("student-name", "Your name", "", "Enter your name");
    private final TextField address = input("teacher-ip", "Teacher’s IP address", "", "e.g. 192.168.1.5");
    private final TextField joinPort = input("join-port", "Port", "5000", "");
    private final Label error = label("", "form-error");
    private final Button submit = new Button();
    private final Pane card = new Pane();

    private static TextField input(String id, String title, String initial, String prompt) {
        TextField field = new TextField(initial);
        field.setId(id);
        field.setAccessibleText(title);
        field.setPromptText(prompt);
        field.getStyleClass().add("login-field");
        return field;
    }

    private static Label label(String s, String style) {
        Label l = new Label(s);
        l.getStyleClass().add(style);
        return l;
    }

    private static void place(Pane parent, Region node, int x, int y, int w, int h) {
        node.setPrefSize(w, h);
        node.setMinSize(0, 0);
        node.relocate(x, y);
        parent.getChildren().add(node);
    }

    private static void field(Pane form, TextField input, int x, int y, int w) {
        Label title = label(input.getAccessibleText(), "form-label");
        title.setLabelFor(input);
        place(form, title, x, y, w, 27);
        place(form, input, x, y + 36, w, 60);
    }

    private static ToggleButton role(String text, Glyph glyph, ToggleGroup group) {
        var b = new ToggleButton(text, glyph.view(23));
        b.setToggleGroup(group);
        b.getStyleClass().add("role-toggle");
        b.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(b, Priority.ALWAYS);
        b.setPrefWidth(260);
        return b;
    }

    public Scene buildScene(Stage stage) {
        ToggleGroup roles = new ToggleGroup();
        var teacher = role("Teacher", Glyph.TEACHER, roles);
        var student = role("Student", Glyph.USERS, roles);
        teacher.setId("role-teacher");
        student.setId("role-student");
        teacher.setSelected(true);
        var selector = new HBox(teacher, student);
        selector.getStyleClass().add("role-picker");
        teacher.setMaxHeight(Double.MAX_VALUE);
        student.setMaxHeight(Double.MAX_VALUE);

        Pane host = new Pane(), join = new Pane();
        field(host, hostPort, 0, 0, 534);
        place(host, label("Choose a port between 1025 and 65535.", "form-helper"), 0, 104, 534, 29);
        var tip = label("Once the session starts, share your IP address\nand port with your students.", "network-tip");
        tip.setGraphic(Glyph.WIFI.view(23));
        place(host, tip, 0, 156, 534, 67);
        field(join, name, 0, 0, 534);
        field(join, address, 0, 126, 360);
        field(join, joinPort, 378, 126, 156);

        Label title = label("", "form-title"), hint = label("", "form-hint");
        var fields = new StackPane();
        card.getStyleClass().add("session-card");
        place(card, selector, 59, 71, 534, 64);
        place(card, title, 59, 173, 534, 61);
        place(card, hint, 59, 236, 534, 46);
        place(card, fields, 59, 318, 534, 224);
        error.setId("login-error");
        place(card, error, 59, 543, 534, 35);
        submit.setId("session-submit");
        submit.setGraphic(Glyph.NEXT.view(23));
        submit.setContentDisplay(ContentDisplay.RIGHT);
        submit.getStyleClass().add("btn-primary");
        submit.setDefaultButton(true);
        place(card, submit, 59, 579, 534, 60);
        Runnable update = () -> {
            boolean hosting = teacher.isSelected();
            fields.getChildren().setAll(hosting ? host : join);
            title.setText(hosting ? "Start a session" : "Join a session");
            hint.setText(hosting ? "Host a class on this computer." : "Use the connection details from your teacher.");
            submit.setText(hosting ? "Start session" : "Join session");
            error.setText("");
        };
        roles.selectedToggleProperty().addListener((o, old, selected) -> {
            if (selected == null) old.setSelected(true);
            else update.run();
        });
        update.run();
        submit.setOnAction(e -> {
            if (card.isDisabled()) return;
            error.setText("");
            boolean hosting = teacher.isSelected();
            if (!hosting) {
                String user = name.getText().strip();
                if (user.isEmpty()) { fail(name, "Enter your name."); return; }
                if (user.equalsIgnoreCase("Teacher") || user.equalsIgnoreCase("Teacher_PPT")) {
                    fail(name, "That name is reserved. Choose another name."); return;
                }
                if (address.getText().isBlank()) { fail(address, "Enter the teacher’s IP address."); return; }
            }
            TextField portField = hosting ? hostPort : joinPort;
            int port;
            try { port = Integer.parseInt(portField.getText().trim()); }
            catch (NumberFormatException invalid) { port = -1; }
            if (port < 1025 || port > 65535) { fail(portField, "Enter a port from 1025 to 65535."); return; }
            if (hosting) host(stage, port);
            else join(stage, port);
        });
        var root = new SetupLayout(card, theme.toggle());
        stage.setMinWidth(640);
        stage.setMinHeight(540);
        Scene scene = new Scene(root, 1080, 680);
        theme.install(scene);
        return scene;
    }

    private void fail(TextField field, String message) {
        error.setText(message);
        field.requestFocus();
        field.selectAll();
    }

    private void host(Stage stage, int port) {
        var ui = new TeacherUI(stage, null);
        var server = new TeacherServer(port, ui::refreshStudentList);
        ui.setServer(server);
        try { server.start(); }
        catch (java.io.IOException failure) {
            server.stop();
            fail(hostPort, failure.getCause() instanceof java.net.BindException
                    ? "Port " + port + " is already in use. Choose another port."
                    : "Could not start the session. Check the port and retry.");
            return;
        }
        ui.show(theme.dark());
    }

    private void join(Stage stage, int port) {
        var ui = new StudentUI(stage, null);
        var client = new StudentClient(address.getText().strip(), port, name.getText().strip(), ui::handleMessage);
        ui.setClient(client);
        card.setDisable(true);
        submit.setText("Connecting…");
        Thread worker = new Thread(() -> {
            try {
                client.connect(() -> {
                    if (stage.isShowing()) ui.show(theme.dark());
                    else client.disconnect();
                });
            } catch (Exception failure) {
                Platform.runLater(() -> {
                    card.setDisable(false);
                    submit.setText("Join session");
                    if (stage.isShowing()) fail(address, "Could not join. Check the IP address, port and network.");
                });
            }
        }, "classroom-join");
        worker.setDaemon(true);
        worker.start();
    }

    /** Lay out the reference design in logical units. Collapse the introduction
     * before shrinking the actual input controls below a comfortable size. */
    private static final class SetupLayout extends Pane {
        private final Pane brand = new Pane(), intro = new Pane(), waves = new Pane(), card;
        private final Button theme;

        SetupLayout(Pane card, Button theme) {
            this.card = card;
            this.theme = theme;
            getStyleClass().add("setup");
            var logo = new StackPane(Glyph.BRAND.view(40));
            logo.getStyleClass().add("logo-tile");
            place(brand, logo, 0, 0, 56, 56);
            place(brand, label("Classroom Collab", "setup-brand"), 74, 0, 320, 56);
            place(intro, label("One workspace for", "headline"), 0, 0, 660, 78);
            place(intro, label("the whole class.", "headline-accent"), 0, 77, 660, 78);
            SVGPath underline = new SVGPath();
            underline.setContent("M299 166 Q385 149 495 158");
            underline.getStyleClass().add("underline");
            underline.setManaged(false);
            intro.getChildren().add(underline);
            place(intro, label("Teachers and students connect over the same\nlocal network. No account or internet required.", "setup-description"), 0, 208, 660, 90);
            feature("Whiteboard", "Live drawings and notes", Glyph.BOARD, 0, 370);
            feature("Slides", "Annotated presentations", Glyph.SLIDES, 307, 370);
            feature("Code", "Shared code examples", Glyph.CODE, 0, 476);
            feature("Files", "Handouts and resources", Glyph.FILES, 307, 476);
            for (int i = 0; i < 14; i++) {
                var wave = new javafx.scene.shape.CubicCurve(-75, 854+i*15, 225, 880+i*22,
                        382, 1209-i*9, 596, 1050-i*10);
                var tail = new javafx.scene.shape.CubicCurve(596, 1050-i*10, 785, 939-i*9,
                        764, 808-i*7, 963, 833-i*15);
                for (var curve : new javafx.scene.shape.CubicCurve[]{wave, tail}) {
                    curve.setManaged(false);
                    curve.getStyleClass().add("wave");
                    waves.getChildren().add(curve);
                }
            }
            waves.setMouseTransparent(true);
            getChildren().addAll(waves, brand, intro, card, theme);
            for (var n : getChildren()) {
                n.setManaged(false);
                n.getTransforms().add(new Scale());
            }
        }

        private void feature(String title, String text, Glyph icon, int x, int y) {
            var tile = new StackPane(icon.view(25));
            tile.getStyleClass().add("feature-icon");
            place(intro, tile, x, y, 48, 48);
            place(intro, label(title, "feature-name"), x+63, y-2, 232, 28);
            place(intro, label(text, "feature-info"), x+63, y+26, 232, 26);
        }

        private void position(Region r, double x, double y, double w, double h, double scale) {
            var zoom = (Scale) r.getTransforms().get(0);
            zoom.setX(scale);
            zoom.setY(scale);
            r.resizeRelocate(x, y, w, h);
        }

        @Override protected void layoutChildren() {
            double w = getWidth(), h = getHeight();
            boolean compact = w < 990 || (h < 610 && w < 1220);
            double scale = Math.min(1.25, Math.min(w / (compact ? 785 : 1510), h / (compact ? 830 : 790)));
            if (!compact) scale = Math.min(scale, Math.max(.78, Math.min(w/1680, h/1050)));
            double side = (w - 652*scale) / 2;
            double y = (h - 696*scale) / 2;
            intro.setVisible(!compact);
            double left = Math.max(25, w/2 - 736*scale);
            position(waves, 0, h-1050*scale, 980, 1050, scale);
            position(brand, compact ? side : left, compact ? 12 : Math.min(h*.072, h/2-326*scale), 410, 56, scale);
            position(intro, left, h/2-253*scale, 660, 540, scale);
            position(card, compact ? side : w/2+61*scale, y+(compact ? 24*scale : 0), 652, 696, scale);
            double iconScale = Math.max(.8, scale);
            double top = Math.max(4, Math.min(h*.072, (y - 48*iconScale) / 2));
            position(theme, w-75*iconScale, compact ? 12 : top, 53, 48, iconScale);
        }
    }
}
