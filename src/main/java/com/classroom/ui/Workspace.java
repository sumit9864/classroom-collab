package com.classroom.ui;

import javafx.beans.binding.Bindings;
import javafx.beans.value.ObservableBooleanValue;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.scene.shape.Circle;
import javafx.stage.Screen;
import javafx.stage.Stage;

/** Shared window chrome. The existing tab selection model still drives all
 * four modules, including incoming TAB_SWITCH messages and local zoom. */
final class Workspace extends BorderPane {
    private static final String[] NAMES = {"Whiteboard", "Slides", "Code", "Files"};
    private static final Glyph[] ICONS = {Glyph.BOARD, Glyph.SLIDES, Glyph.CODE, Glyph.FILES};
    private final ToggleButton[] navigation = new ToggleButton[NAMES.length];
    private final Label lockNotice = new Label("Tabs locked by teacher", Glyph.LOCK.view(16));
    private final HBox actions;
    private final HBox footer;
    private final TabPane tabs;
    private final AppTheme theme;

    Workspace(TabPane tabs, ZoomBar zoom, AppTheme theme, boolean teacher, String address) {
        this.tabs = tabs;
        this.theme = theme;
        getStyleClass().add("workspace");
        Label title = new Label("Classroom Collab");
        title.getStyleClass().add("wordmark");
        showWhen(title, widthProperty().greaterThanOrEqualTo(1280));
        Label role = new Label(teacher ? "Teacher" : "Student");
        role.getStyleClass().add("role-badge");
        HBox brand = panel(Glyph.BRAND.view(32), title, role);
        brand.getStyleClass().add("brand");
        HBox modules = panel();
        modules.setId("modules");
        ToggleGroup group = new ToggleGroup();
        for (int i = 0; i < NAMES.length; i++) {
            int index = i;
            ToggleButton b = new ToggleButton(NAMES[i], ICONS[i].view(19));
            navigation[i] = b;
            b.setToggleGroup(group);
            b.setId("module-" + i);
            b.setAccessibleText(NAMES[i]);
            b.setTooltip(new Tooltip(NAMES[i]));
            b.contentDisplayProperty().bind(Bindings.when(widthProperty().lessThan(1080))
                    .then(ContentDisplay.GRAPHIC_ONLY).otherwise(ContentDisplay.LEFT));
            b.setOnAction(e -> {
                tabs.getSelectionModel().select(index);
                b.setSelected(true);
            });
            modules.getChildren().add(b);
        }
        navigation[0].setSelected(true);
        tabs.getSelectionModel().selectedIndexProperty().addListener((o, old, selected) -> {
            if (selected.intValue() >= 0) navigation[selected.intValue()].setSelected(true);
        });
        lockNotice.setId("lock-notice");
        lockNotice.getStyleClass().add("floating");
        lockNotice.setVisible(false);
        lockNotice.managedProperty().bind(lockNotice.visibleProperty());
        lockNotice.setTooltip(new Tooltip("Tabs locked by teacher"));
        lockNotice.setAccessibleText("Tabs locked by teacher");
        lockNotice.contentDisplayProperty().bind(Bindings.when(widthProperty().lessThan(1460))
                .then(ContentDisplay.GRAPHIC_ONLY).otherwise(ContentDisplay.LEFT));
        actions = panel(theme.toggle(), divider());
        actions.setId("session-actions");
        HBox header = new HBox(11, brand, modules, lockNotice, gap(), actions);
        header.setAlignment(Pos.CENTER_LEFT);
        VBox top = new VBox(header);
        top.getStyleClass().add("workspace-header");
        setTop(top);

        tabs.getStyleClass().add("modules");
        tabs.setMinSize(0, 0);
        tabs.setFocusTraversable(false);
        setCenter(tabs);
        Label ip = new Label(address, Glyph.WIFI.view(17));
        ip.setId("session-address");
        ip.setMaxWidth(215);
        ip.setTooltip(new Tooltip(address));
        HBox addressBox = panel(ip);
        addressBox.getStyleClass().add("address-panel");
        zoom.getStyleClass().add("floating");
        footer = new HBox(8, addressBox, gap(), zoom);
        footer.getStyleClass().add("workspace-footer");
        footer.setAlignment(Pos.CENTER_LEFT);
        setBottom(footer);
    }

    void teacher(Stage stage, ToggleButton lock, ListView<String> students,
                 DrawingTools drawing) {
        ToggleButton count = new ToggleButton("", Glyph.USERS.view(20));
        count.setId("student-count");
        count.setAccessibleText("Connected students");
        count.setTooltip(new Tooltip("Show or hide connected students"));
        count.textProperty().bind(Bindings.size(students.getItems()).asString());
        var end = new Button("End session");
        end.setId("end-session");
        end.getStyleClass().add("end");
        end.setOnAction(e -> stage.close());
        actions.getChildren().addAll(lock, divider(), status("Live"), divider(), count, divider(), end);
        Button close = new Button("", Glyph.CLOSE.view(17));
        close.setId("roster-close");
        close.setAccessibleText("Close student list");
        close.setOnAction(e -> { count.setSelected(false); count.requestFocus(); });
        Label title = new Label("Connected students");
        title.getStyleClass().add("roster-title");
        HBox row = new HBox(6, title, gap(), close);
        row.setAlignment(Pos.CENTER_LEFT);
        VBox roster = new VBox(9, row, students);
        roster.setId("student-roster");
        roster.getStyleClass().addAll("floating", "roster");
        students.setCellFactory(v -> new ListCell<>() {
            @Override protected void updateItem(String name, boolean empty) {
                super.updateItem(name, empty);
                setText(empty ? null : name);
                setGraphic(empty ? null : new Circle(4, Color.web("#12ad78")));
                setTooltip(empty ? null : new Tooltip(name));
            }
        });
        students.setMinSize(0, 0);
        VBox.setVgrow(students, Priority.ALWAYS);
        showWhen(roster, count.selectedProperty());
        BorderPane.setMargin(roster, new javafx.geometry.Insets(0, 0, 0, 12));
        setRight(roster);
        setLeft(drawing.rail);
        BorderPane.setMargin(drawing.rail, new javafx.geometry.Insets(0, 14, 0, 0));
        footer.getChildren().addAll(1, java.util.List.of(gap(), drawing.bar));
        var compact = javafx.css.PseudoClass.getPseudoClass("compact");
        var shortWindow = javafx.css.PseudoClass.getPseudoClass("short");
        widthProperty().addListener((o, old, w) -> pseudoClassStateChanged(compact, w.doubleValue() < 1120));
        heightProperty().addListener((o, old, h) -> pseudoClassStateChanged(shortWindow, h.doubleValue() < 610));
    }

    void student(Stage stage, String name) {
        Label user = new Label(name);
        user.setId("session-name");
        user.setTooltip(new Tooltip(name));
        user.setMinWidth(0);
        user.setMaxWidth(130);
        var leave = new Button("Leave");
        leave.setId("leave-session");
        leave.getStyleClass().add("leave");
        leave.setOnAction(e -> stage.close());
        actions.getChildren().addAll(status("Connected"), divider(), user, divider(), leave);
    }

    void follow(int index) {
        lockNotice.setVisible(index >= 0);
        // Update the native tabs too, so keyboard navigation respects the lock.
        if (index >= 0) {
            tabs.getTabs().get(index).setDisable(false);
            tabs.getSelectionModel().select(index);
        }
        for (int i = 0; i < navigation.length; i++) {
            boolean disabled = index >= 0 && i != index;
            navigation[i].setDisable(disabled);
            tabs.getTabs().get(i).setDisable(disabled);
        }
    }

    void open(Stage stage, int minimumWidth, WhiteboardPane board, WhiteboardPane slides) {
        if (stage.isShowing() && stage.getWidth() < minimumWidth) {
            stage.setHeight(Math.max(stage.getHeight(), 540));
            stage.setWidth(minimumWidth);
        }
        stage.setMinWidth(minimumWidth);
        stage.setMinHeight(540);
        Scene scene = stage.getScene();
        if (scene == null) {
            var bounds = Screen.getPrimary().getVisualBounds();
            scene = new Scene(this, bounds.getWidth(), bounds.getHeight());
            stage.setScene(scene);
        } else scene.setRoot(this);
        theme.install(scene, board, slides);
    }

    private static void showWhen(Node node, ObservableBooleanValue visible) {
        node.visibleProperty().bind(visible);
        node.managedProperty().bind(visible);
    }

    private static Region gap() {
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        return spacer;
    }

    private static Region divider() {
        Region rule = new Region();
        rule.getStyleClass().add("rule");
        return rule;
    }

    private static Label status(String text) {
        var label = new Label(text, new Circle(4.5, Color.web("#10b575")));
        label.getStyleClass().add("live");
        return label;
    }

    private static HBox panel(Node... nodes) {
        HBox box = new HBox(4, nodes);
        box.setAlignment(Pos.CENTER);
        box.getStyleClass().add("floating");
        return box;
    }
}
