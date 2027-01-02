package com.classroom.ui;

import com.classroom.model.CodeData;
import com.classroom.model.FileShareData;
import com.classroom.model.Message;
import com.classroom.model.MessageType;
import com.classroom.model.ShapeData;
import com.classroom.model.SlideData;
import com.classroom.model.StrokeData;
import com.classroom.server.TeacherServer;
import com.classroom.util.PptService;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.image.Image;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.stage.FileChooser;
import javafx.stage.Stage;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import javafx.animation.PauseTransition;
import javafx.util.Duration;

public class TeacherUI {

    private AppTheme theme;
    private Workspace workspace;

    private TextArea codeEditor;
    private TextArea lineNumbers;
    private HBox     codeArea;

    // ── Core state ─────────────────────────────────────────────────────────
    private final Stage stage;
    private TeacherServer server;
    private final ListView<String> studentListView;
    private WhiteboardPane whiteboardPane;
    private WhiteboardPages whiteboardPages;
    private WhiteboardPane pptWhiteboardPane;

    // Phase 3 — PPT
    private PptService pptService;
    private Label      slideCountLabel;
    private Button     prevSlideBtn;
    private Button     nextSlideBtn;

    // Toolbars (shown/hidden on tab switch)

    private TabPane tabPane;
    private Tab     whiteboardTab;
    private Tab     pptTab;
    private Tab     codeTab;
    private Tab     fileTab;
    private ZoomView fileView;

    // ── Per-slide markings store (PPT export) ─────────────────────────────────
    private final Map<Integer, WhiteboardPane.SurfaceState> slideMarkingsMap = new HashMap<>();

    // Phase 5 — File sharing UI refs
    private final java.util.concurrent.ExecutorService fileSender =
            java.util.concurrent.Executors.newFixedThreadPool(2, task -> {
                Thread worker = new Thread(task, "file-sender");
                worker.setDaemon(true);
                return worker;
            });
    private VBox  fileListBox;       // holds one HBox per file transfer
    private Label fileEmptyLabel;    // shown when no files have been shared yet
    private boolean fileTabHasItems = false;

    // ── Helpers ────────────────────────────────────────────────────────────
    private void shareProgress(StrokeData stroke, String sender) {
        if (server == null) return;
        Message msg = new Message(MessageType.STROKE_PROGRESS, stroke, sender);
        // An eraser delta affects the actual backing layer. Keep every segment in
        // order with drawing commits, slide changes and undo snapshots.
        if (stroke.isEraser()) server.broadcast(msg);
        else server.broadcastLatest("STROKE_PROGRESS_" + sender, msg);
    }

    private WhiteboardPane getActivePane() {
        Tab sel = tabPane.getSelectionModel().getSelectedItem();
        if (pptTab  != null && sel == pptTab)  return pptWhiteboardPane;
        if (codeTab != null && sel == codeTab) return null;
        if (fileTab != null && sel == fileTab) return null;
        return whiteboardPane;
    }

    private String getActiveSender() {
        if (tabPane != null && pptTab != null &&
                tabPane.getSelectionModel().getSelectedItem() == pptTab) return "Teacher_PPT";
        return "Teacher";
    }

    public TeacherUI(Stage stage, TeacherServer server) {
        this.stage = stage;
        this.server = server;
        this.studentListView = new ListView<>();
        studentListView.setPlaceholder(new Label("No students connected"));
    }

    public void setServer(TeacherServer server) { this.server = server; }

    public void show() { show(false); }

    void show(boolean dark) {
        theme = new AppTheme(dark);
        ToggleButton syncTabsBtn = new ToggleButton("Lock tabs", Glyph.OPEN.view(17));
        syncTabsBtn.getStyleClass().add("btn-sync");
        syncTabsBtn.setId("lock-tabs");
        syncTabsBtn.setOnAction(e -> {
            boolean locked = syncTabsBtn.isSelected();
            syncTabsBtn.setText(locked ? "Unlock tabs" : "Lock tabs");
            syncTabsBtn.setGraphic((locked ? Glyph.LOCK : Glyph.OPEN).view(17));
            if (server != null) server.broadcast(new Message(MessageType.TAB_SWITCH,
                    locked ? tabPane.getSelectionModel().getSelectedIndex() : -1, "Teacher"));
        });

        whiteboardPane = new WhiteboardPane(true, stroke -> {
            if (server != null) {
                MessageType type = stroke.isAnnotation()
                        ? MessageType.ANNOTATION_STROKE : MessageType.WHITEBOARD_STROKE;
                server.broadcast(new Message(type, stroke, "Teacher"));
            }
        });
        // Keep shape creation, resizing and deletion on the same FIFO for both panes.
        // WhiteboardPane throttles drag events. The preview queue can overtake SHAPE_ADD.
        whiteboardPane.setShapeCallbacks(
                shape -> { if (server != null) server.broadcast(new Message(MessageType.SHAPE_ADD, shape, "Teacher")); },
                shape -> { if (server != null) server.broadcast(new Message(MessageType.SHAPE_UPDATE, shape, "Teacher")); },
                id    -> { if (server != null) server.broadcast(new Message(MessageType.SHAPE_REMOVE, id, "Teacher")); }
        );
        whiteboardPane.setStrokeProgressCallback(stroke -> shareProgress(stroke, "Teacher"));
        whiteboardPane.setCanvasSize(1280, 720);
        whiteboardPages = new WhiteboardPages(whiteboardPane);

        pptWhiteboardPane = new WhiteboardPane(true, stroke -> {
            if (server != null) {
                MessageType type = stroke.isAnnotation()
                        ? MessageType.ANNOTATION_STROKE : MessageType.WHITEBOARD_STROKE;
                server.broadcast(new Message(type, stroke, "Teacher_PPT"));
            }
        });
        pptWhiteboardPane.setShapeCallbacks(
                shape -> { if (server != null) server.broadcast(new Message(MessageType.SHAPE_ADD, shape, "Teacher_PPT")); },
                shape -> { if (server != null) server.broadcast(new Message(MessageType.SHAPE_UPDATE, shape, "Teacher_PPT")); },
                id    -> { if (server != null) server.broadcast(new Message(MessageType.SHAPE_REMOVE, id, "Teacher_PPT")); }
        );
        pptWhiteboardPane.setTransparentBackground(true);
        pptWhiteboardPane.setStrokeProgressCallback(stroke -> shareProgress(stroke, "Teacher_PPT"));

        if (server != null) {
            server.setStateSupplier(() -> new Message(MessageType.FULL_STATE, whiteboardPages.currentContents(), "Teacher"));
            server.setPptWhiteboardStateSupplier(() -> new Message(MessageType.FULL_STATE, pptWhiteboardPane.getFullState(), "Teacher_PPT"));
        }
        pptWhiteboardPane.setCanvasSize(1280, 720);
        pptWhiteboardPane.setDisable(true); // no annotations until a slide is loaded

        // ── TAB 1: WHITEBOARD ──────────────────────────────────────────────
        ZoomView boardView = new ZoomView(whiteboardPane, false);
        whiteboardTab = new Tab("  Whiteboard  ", boardView);
        whiteboardTab.setClosable(false);

        // ── TAB 2: PPT SHARING ─────────────────────────────────────────────
        Button loadPptBtn = new Button("Load PPTX...");
        loadPptBtn.getStyleClass().add("btn-primary");
        Label pptFileLabel = new Label("No file loaded");
        pptFileLabel.getStyleClass().add("lbl-subtitle");
        HBox.setHgrow(pptFileLabel, Priority.ALWAYS);
        pptFileLabel.setMinWidth(0);
        pptFileLabel.setPrefWidth(0);
        pptFileLabel.setMaxWidth(Double.MAX_VALUE);
        Tooltip pptTip = new Tooltip();
        pptTip.textProperty().bind(pptFileLabel.textProperty());
        pptFileLabel.setTooltip(pptTip);

        prevSlideBtn = new Button("\u2190 Prev"); prevSlideBtn.setDisable(true);
        slideCountLabel = new Label("\u2014 / \u2014");
        slideCountLabel.getStyleClass().add("lbl-section");
        slideCountLabel.setPadding(new Insets(0, 6, 0, 6));
        nextSlideBtn = new Button("Next \u2192"); nextSlideBtn.setDisable(true);
        Button exportPptBtn = new Button("Export PPT");
        exportPptBtn.setDisable(true); // enabled only when a PPT is loaded

        HBox pptControls = new HBox(10, loadPptBtn, pptFileLabel,
                new Separator(javafx.geometry.Orientation.VERTICAL),
                prevSlideBtn, slideCountLabel, nextSlideBtn,
                new Separator(javafx.geometry.Orientation.VERTICAL),
                exportPptBtn);
        pptControls.setAlignment(Pos.CENTER_LEFT);
        pptControls.getStyleClass().add("ppt-controls");

        ZoomView slideView = new ZoomView(pptWhiteboardPane, true);
        VBox pptPanel = new VBox(pptControls, slideView);
        VBox.setVgrow(slideView, Priority.ALWAYS);
        pptTab = new Tab("  PPT Sharing  ", pptPanel);
        pptTab.setClosable(false);

        // ── TAB 3: CODE SHARING ────────────────────────────────────────────
        Label codeStatusLabel = new Label("Changes broadcast automatically");
        codeStatusLabel.getStyleClass().add("lbl-subtitle");
        HBox.setHgrow(codeStatusLabel, Priority.ALWAYS);

        Button clearCodeBtn = new Button("Clear");
        clearCodeBtn.getStyleClass().add("btn-danger");

        HBox codeControls = new HBox(10, codeStatusLabel, clearCodeBtn);
        codeControls.setAlignment(Pos.CENTER_LEFT);
        codeControls.getStyleClass().add("code-toolbar");

        codeEditor = new TextArea();
        codeEditor.setPromptText("Type or paste code here \u2014 it broadcasts to students automatically...");
        codeEditor.setWrapText(false);
        codeEditor.getStyleClass().add("code-text");
        HBox.setHgrow(codeEditor, Priority.ALWAYS);

        lineNumbers = new TextArea("1");
        lineNumbers.setEditable(false);
        lineNumbers.setFocusTraversable(false);
        lineNumbers.setWrapText(false);
        lineNumbers.getStyleClass().add("code-text");

        codeEditor.textProperty().addListener((obs, old, text) -> {
            int lines = codeEditor.getParagraphs().size();
            StringBuilder sb = new StringBuilder();
            for (int i = 1; i <= lines; i++) { if (i > 1) sb.append("\n"); sb.append(i); }
            lineNumbers.setText(sb.toString());
        });

        codeArea = new HBox(lineNumbers, codeEditor);
        codeArea.getStyleClass().add("code-panel");
        VBox.setVgrow(codeArea, Priority.ALWAYS);

        codeEditor.setTextFormatter(new TextFormatter<>(change -> {
            if (change.getText().contains("\t")) change.setText(change.getText().replace("\t", "    "));
            return change;
        }));
        codeEditor.addEventFilter(javafx.scene.input.KeyEvent.KEY_PRESSED, e -> {
            if (e.getCode() == javafx.scene.input.KeyCode.TAB) {
                e.consume();
                codeEditor.replaceSelection("    ");
            }
        });

        PauseTransition codeShareDebounce = new PauseTransition(Duration.millis(300));
        codeShareDebounce.setOnFinished(evt -> {
            if (server == null) return;
            String code = codeEditor.getText();
            server.broadcast(new Message(MessageType.CODE_SHARE, new CodeData(code, "Plain Text"), "Teacher"));
            codeStatusLabel.setText("Last synced: " + java.time.LocalTime.now().withNano(0));
            codeStatusLabel.getStyleClass().setAll("label", "text-success");
        });
        codeEditor.textProperty().addListener((obs, oldVal, newVal) -> codeShareDebounce.playFromStart());

        clearCodeBtn.setOnAction(e -> {
            codeEditor.clear();
            codeShareDebounce.stop();
            if (server != null) server.broadcast(new Message(MessageType.CODE_SHARE, new CodeData("", "Plain Text"), "Teacher"));
            codeStatusLabel.setText("Code cleared");
            codeStatusLabel.getStyleClass().setAll("label", "text-error");
        });

        VBox codePanel = new VBox(codeControls, codeArea);
        VBox.setVgrow(codePanel, Priority.ALWAYS);
        codeTab = new Tab("  Code Sharing  ", codePanel);
        codeTab.setClosable(false);

        // ── TAB 4: FILE SHARING ────────────────────────────────────────────
        fileTab = buildFileTab();

        // ── TABPANE ────────────────────────────────────────────────────────
        tabPane = new TabPane(whiteboardTab, pptTab, codeTab, fileTab);
        tabPane.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        ZoomBar zoom = new ZoomBar(tabPane);
        zoom.registerBoard(whiteboardTab, boardView);
        zoom.register(pptTab, slideView::setZoom);
        zoom.registerCode(codeTab, codeEditor, lineNumbers);
        zoom.register(fileTab, fileView::setZoom);

        DrawingTools drawing = new DrawingTools(whiteboardPane, pptWhiteboardPane, this::edit, (w, h) -> {
            whiteboardPane.setCanvasSize(w, h);
            if (server != null) server.broadcast(new Message(MessageType.CANVAS_RESIZE, new double[]{w, h}, "Teacher"));
        });
        tabPane.getSelectionModel().selectedItemProperty().addListener((obs, oldTab, newTab) -> {
            whiteboardPane.finishText(true);
            pptWhiteboardPane.finishText(true);
            drawing.showFor(getActivePane());

            if (syncTabsBtn.isSelected() && server != null) {
                server.broadcast(new Message(MessageType.TAB_SWITCH, tabPane.getSelectionModel().getSelectedIndex(), "Teacher"));
            }
        });
        workspace = new Workspace(tabPane, zoom, theme, true, sessionAddress());
        workspace.teacher(stage, syncTabsBtn, studentListView, drawing);
        workspace.addEventFilter(javafx.scene.input.KeyEvent.KEY_PRESSED, drawing::shortcut);

        // ── PPT SERVICE ────────────────────────────────────────────────────
        pptService = new PptService();
        if (server != null) {
            server.setTabStateSupplier(() -> syncTabsBtn.isSelected()
                    ? new Message(MessageType.TAB_SWITCH, tabPane.getSelectionModel().getSelectedIndex(), "Teacher")
                    : null);
            server.setPptStateSupplier(() ->
                    pptService.isLoaded() ? new Message(MessageType.PPT_SLIDE, pptService.getCurrentSlideData(), "Teacher") : null);
            server.setCodeStateSupplier(() -> {
                if (codeEditor == null) return null;
                String code = codeEditor.getText();
                if (code == null || code.isBlank()) return null;
                return new Message(MessageType.CODE_SHARE, new CodeData(code, "Plain Text"), "Teacher");
            });
        }

        java.util.function.IntConsumer navigate = delta -> {
            if (delta == 0 || !pptService.isLoaded() || loadPptBtn.isDisabled()) return;
            int before = pptService.getCurrentIndex();
            if (before + delta < 0 || before + delta >= pptService.getTotalSlides()) return;
            loadPptBtn.setDisable(true);
            exportPptBtn.setDisable(true);
            prevSlideBtn.setDisable(true);
            nextSlideBtn.setDisable(true);
            slideCountLabel.setText("Loading " + (before + delta + 1) + "…");
            pptService.navigate(delta, sd -> {
                saveSlideMarkings(before);
                displayAndBroadcastSlide(sd);
                restoreCurrentSlideMarkings();
                loadPptBtn.setDisable(false);
                exportPptBtn.setDisable(false);
                updateNavButtons();
            }, error -> {
                loadPptBtn.setDisable(false);
                exportPptBtn.setDisable(false);
                updateNavButtons();
                showAlert(Alert.AlertType.ERROR, "Slide unavailable", "Could not change slide", error);
            });
        };

        loadPptBtn.setOnAction(e -> {
            FileChooser fc = new FileChooser();
            fc.setTitle("Open PowerPoint File");
            fc.getExtensionFilters().add(new FileChooser.ExtensionFilter("PowerPoint Files", "*.pptx"));
            File file = fc.showOpenDialog(stage);
            if (file == null) return;
            loadPptBtn.setDisable(true);
            String previousName = pptFileLabel.getText();
            prevSlideBtn.setDisable(true);
            nextSlideBtn.setDisable(true);
            exportPptBtn.setDisable(true);
            pptFileLabel.setText("Opening first slide…");
            pptFileLabel.getStyleClass().setAll("label", "text-muted");
            pptService.loadAsync(file,
                    () -> {
                        slideMarkingsMap.clear();  // new file — discard any previous slide markings
                        loadPptBtn.setDisable(false);
                        pptFileLabel.setText(file.getName());
                        pptFileLabel.getStyleClass().clear();
                        prevSlideBtn.setDisable(false);
                        nextSlideBtn.setDisable(false);
                        exportPptBtn.setDisable(false);
                        displayAndBroadcastSlide(pptService.getCurrentSlideData());
                        updateNavButtons();
                    },
                    errorMsg -> {
                        loadPptBtn.setDisable(false);
                        pptFileLabel.setText(previousName);
                        if (pptService.isLoaded()) {
                            exportPptBtn.setDisable(false);
                            updateNavButtons();
                        }
                        pptFileLabel.getStyleClass().setAll("label", "text-error");
                        showAlert(Alert.AlertType.ERROR, "PPTX Load Error",
                                "Could not load the selected file", errorMsg);
                    }
            );
        });

        prevSlideBtn.setOnAction(e -> navigate.accept(-1));
        nextSlideBtn.setOnAction(e -> navigate.accept(1));

        exportPptBtn.setOnAction(e -> {
            if (!pptService.isLoaded()) return;
            saveSlideMarkings(pptService.getCurrentIndex());  // capture the slide currently on screen

            FileChooser fc = new FileChooser();
            fc.setTitle("Export PPT with Markings");
            fc.getExtensionFilters().add(
                    new FileChooser.ExtensionFilter("PowerPoint Files", "*.pptx"));
            fc.setInitialFileName("exported_with_markings.pptx");
            File outputFile = fc.showSaveDialog(exportPptBtn.getScene().getWindow());
            if (outputFile == null) return;

            // Only visible contents are exported.
            Map<Integer, List<StrokeData>> strokesPerSlide = new HashMap<>();
            Map<Integer, List<ShapeData>>  shapesPerSlide  = new HashMap<>();
            slideMarkingsMap.forEach((idx, m) -> {
                strokesPerSlide.put(idx, m.contents().strokes);
                shapesPerSlide.put(idx, m.contents().shapes);
            });

            exportPptBtn.setDisable(true);
            exportPptBtn.setText("Exporting...");
            loadPptBtn.setDisable(true);

            pptService.exportAllSlidesWithMarkings(
                    strokesPerSlide,
                    shapesPerSlide,
                    pptWhiteboardPane.getCanvasW(),
                    pptWhiteboardPane.getCanvasH(),
                    outputFile,
                    () -> {
                        exportPptBtn.setDisable(false);
                        exportPptBtn.setText("Export PPT");
                        loadPptBtn.setDisable(false);
                        showAlert(Alert.AlertType.INFORMATION, "Export Complete",
                                "PPT exported successfully.", outputFile.getAbsolutePath());
                    },
                    err -> {
                        exportPptBtn.setDisable(false);
                        exportPptBtn.setText("Export PPT");
                        loadPptBtn.setDisable(false);
                        showAlert(Alert.AlertType.ERROR, "Export Failed",
                                "Could not export PPT.", err);
                    }
            );
        });

        stage.setOnHidden(e -> {
            codeShareDebounce.stop();
            fileSender.shutdownNow();
            if (pptService != null) pptService.shutdown();
            if (server != null) server.stop();
        });

        workspace.open(stage, 900, whiteboardPane, pptWhiteboardPane);
        stage.setTitle("Classroom Collaboration — Teacher");
        stage.setMaximized(true);
        stage.show();

        stage.getScene().addEventFilter(javafx.scene.input.KeyEvent.KEY_PRESSED, e -> {
            if (tabPane.getSelectionModel().getSelectedItem() != pptTab) return;
            if (pptService == null || !pptService.isLoaded() || pptWhiteboardPane.editingText() || e.getTarget() instanceof TextInputControl) return;
            switch (e.getCode()) {
                case HOME -> { navigate.accept(-pptService.getCurrentIndex()); e.consume(); }
                case END -> { navigate.accept(pptService.getTotalSlides() - 1 - pptService.getCurrentIndex()); e.consume(); }
                case RIGHT, DOWN, PAGE_DOWN -> { navigate.accept(1); e.consume(); }
                case LEFT, UP, PAGE_UP -> { navigate.accept(-1); e.consume(); }
                default -> { }
            }
        });

        refreshStudentList();
    }

    // ════════════════════════════════════════════════════════════════════════
    //  FILE SHARING — Tab builder + send logic
    // ════════════════════════════════════════════════════════════════════════

    /** Builds the complete File Sharing tab content. */
    private Tab buildFileTab() {
        // ── Top toolbar ────────────────────────────────────────────────────
        Button shareFileBtn = new Button("\uD83D\uDCC1  Share File...");
        shareFileBtn.getStyleClass().add("btn-primary");

        Label shareHintLabel = new Label("All connected students will receive the file and can save it.");
        shareHintLabel.getStyleClass().add("lbl-subtitle");
        HBox.setHgrow(shareHintLabel, Priority.ALWAYS);

        HBox fileToolbar = new HBox(12, shareFileBtn, shareHintLabel);
        fileToolbar.setAlignment(Pos.CENTER_LEFT);
        fileToolbar.getStyleClass().add("ppt-controls");

        // ── File list area ─────────────────────────────────────────────────
        fileEmptyLabel = new Label("No files shared yet.\nUse \"Share File...\" to send any file to all students.");
        fileEmptyLabel.getStyleClass().add("lbl-muted");
        fileEmptyLabel.setTextAlignment(javafx.scene.text.TextAlignment.CENTER);

        fileListBox = new VBox(6);
        fileListBox.setPadding(new Insets(10));
        fileListBox.getChildren().add(fileEmptyLabel);

        fileView = new ZoomView(new VBox(fileToolbar, fileListBox), false);

        // ── Wire share button ──────────────────────────────────────────────
        shareFileBtn.setOnAction(e -> {
            if (server == null) {
                showAlert(Alert.AlertType.WARNING, "Not Connected",
                        "No active session", "Start a session before sharing files.");
                return;
            }
            List<String> connected = server.getConnectedNames();
            if (connected.isEmpty()) {
                showAlert(Alert.AlertType.INFORMATION, "No Students Connected",
                        "No students are currently connected",
                        "Wait for students to join before sharing files.");
                return;
            }

            FileChooser fc = new FileChooser();
            fc.setTitle("Choose one or more files to share with all students");
            fc.getExtensionFilters().add(
                    new FileChooser.ExtensionFilter("All Files", "*.*"));
            List<File> chosen = fc.showOpenMultipleDialog(stage);
            if (chosen == null || chosen.isEmpty()) return; // user cancelled

            // Validate every selected file; collect valid ones and report skipped ones
            List<File> valid    = new ArrayList<>();
            List<String> skipped = new ArrayList<>();
            for (File f : chosen) {
                if (!f.exists() || !f.isFile()) {
                    skipped.add(f.getName() + " \u2014 does not exist or is not accessible");
                } else if (f.length() == 0) {
                    skipped.add(f.getName() + " \u2014 file is empty");
                } else {
                    valid.add(f);
                }
            }
            if (!skipped.isEmpty()) {
                showAlert(Alert.AlertType.WARNING,
                        "Some Files Skipped",
                        skipped.size() + " file(s) could not be shared",
                        String.join("\n", skipped));
            }
            if (valid.isEmpty()) return;

            // Single aggregate large-transfer warning (> 100 MB total)
            long totalSize = 0L;
            for (File f : valid) totalSize += f.length();
            if (totalSize > 100L * 1024 * 1024) {
                Alert warn = new Alert(Alert.AlertType.CONFIRMATION);
                warn.setTitle("Large Transfer Warning");
                warn.setHeaderText(valid.size() + " file(s) \u2014 total " + formatFileSize(totalSize));
                warn.setContentText("Sharing " + formatFileSize(totalSize) +
                        " over LAN may take some time and will temporarily slow down " +
                        "whiteboard updates.\n\nContinue?");
                warn.getDialogPane().getStylesheets().add(
                        theme.sheet());
                java.util.Optional<ButtonType> result = warn.showAndWait();
                if (result.isEmpty() || result.get() != ButtonType.OK) return;
            }

            // Limit parallel readers so a large selection cannot spawn hundreds of threads.
            for (File f : valid) {
                sendFileAsync(f);
            }
        });

        Tab tab = new Tab("  \uD83D\uDCC1 Files  ", fileView);
        tab.setClosable(false);
        return tab;
    }

    /** Metadata, chunks and completion must all travel on the same ordered queue. */
    private void sendFileAsync(File file) {
        String transferId = UUID.randomUUID().toString();
        String fileName   = file.getName();
        long   fileSize   = file.length();
        int totalChunks = (int) Math.ceil((double) fileSize / FileShareData.CHUNK_SIZE);

        // ── Build UI row for this transfer ─────────────────────────────────
        Label nameLbl = new Label(fileName);
        nameLbl.setMaxWidth(300);
        nameLbl.setTooltip(new Tooltip(file.getAbsolutePath()));

        Label sizeLbl = new Label(formatFileSize(fileSize));
        sizeLbl.getStyleClass().add("lbl-section");
        sizeLbl.setMinWidth(75);

        ProgressBar progressBar = new ProgressBar(0);
        progressBar.setPrefWidth(140);

        Label statusLbl = new Label("Sending...");
        statusLbl.getStyleClass().add("lbl-subtitle");
        HBox.setHgrow(statusLbl, Priority.ALWAYS);

        HBox row = new HBox(12, nameLbl, sizeLbl, progressBar, statusLbl);
        row.setAlignment(Pos.CENTER_LEFT);
        row.setPadding(new Insets(8, 12, 8, 12));
        row.getStyleClass().clear();

        // Swap out empty-state label on first file
        if (!fileTabHasItems) {
            fileTabHasItems = true;
            fileListBox.getChildren().remove(fileEmptyLabel);
        }
        fileListBox.getChildren().add(row);

        // Switch to Files tab so teacher can see progress
        tabPane.getSelectionModel().select(fileTab);

        fileSender.execute(() -> {
            try {
                server.broadcastFileChunk(new Message(MessageType.FILE_SHARE_START,
                        FileShareData.start(transferId, fileName, fileSize, totalChunks), "Teacher"));
                try (FileInputStream input = new FileInputStream(file)) {
                    long remaining = fileSize;
                    for (int i = 0; i < totalChunks; i++) {
                        int wanted = (int) Math.min(remaining, FileShareData.CHUNK_SIZE);
                        byte[] bytes = input.readNBytes(wanted);
                        if (bytes.length != wanted) throw new IOException("File changed during transfer");
                        remaining -= wanted;
                        FileShareData part = FileShareData.chunk(transferId, fileName, fileSize,
                                totalChunks, i, bytes);
                        server.broadcastFileChunk(new Message(MessageType.FILE_CHUNK, part, "Teacher"));
                        double progress = (i + 1.0) / totalChunks;
                        Platform.runLater(() -> progressBar.setProgress(progress));
                    }
                    if (remaining != 0 || input.read() != -1) throw new IOException("File changed during transfer");
                } catch (IOException ex) {
                    // A negative end size prevents a partial file from becoming saveable.
                    server.broadcastFileChunk(new Message(MessageType.FILE_SHARE_COMPLETE,
                            FileShareData.complete(transferId, fileName, -1), "Teacher"));
                    Platform.runLater(() -> {
                        progressBar.setProgress(0);
                        statusLbl.setText("Transfer failed: " + ex.getMessage());
                        statusLbl.getStyleClass().setAll("label", "text-error");
                    });
                    return;
                }
                server.broadcastFileChunk(new Message(MessageType.FILE_SHARE_COMPLETE,
                        FileShareData.complete(transferId, fileName, fileSize), "Teacher"));
                Platform.runLater(() -> {
                    statusLbl.setText("Sent to session");
                    statusLbl.getStyleClass().setAll("label", "text-success-bold");
                });
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        });
    }

    // ════════════════════════════════════════════════════════════════════════
    //  Shared helpers
    // ════════════════════════════════════════════════════════════════════════

    /** Human-readable file size string. */
    private static String formatFileSize(long bytes) {
        if (bytes < 1024L)                return bytes + " B";
        if (bytes < 1024L * 1024)         return String.format("%.1f KB", bytes / 1024.0);
        if (bytes < 1024L * 1024 * 1024)  return String.format("%.1f MB", bytes / (1024.0 * 1024));
        return String.format("%.2f GB", bytes / (1024.0 * 1024 * 1024));
    }

    private void edit(DrawingTools.Edit command) {
        WhiteboardPane pane = getActivePane();
        if (pane == null) return;
        MessageType type;
        WhiteboardPane.FullState result = null;
        switch (command) {
            case UNDO -> {
                result = pane.undo();
                if (result == null) return;
                type = MessageType.UNDO;
            }
            case REDO -> {
                result = pane.redo();
                if (result == null) return;
                type = MessageType.REDO;
            }
            case CLEAR_BOARD -> {
                pane.clearWhiteboard();
                type = MessageType.WHITEBOARD_CLEAR;
            }
            case CLEAR_ANNOTATIONS -> {
                pane.clearAnnotations();
                type = MessageType.ANNOTATION_CLEAR;
            }
            default -> throw new IllegalArgumentException("Unknown edit " + command);
        }
        if (server != null) server.broadcast(new Message(type, result, getActiveSender()));
    }

    private void saveSlideMarkings(int idx) {
        slideMarkingsMap.put(idx, pptWhiteboardPane.saveSurface());
    }

    private void restoreCurrentSlideMarkings() {
        if (pptService == null || !pptService.isLoaded()) return;
        var saved = slideMarkingsMap.get(pptService.getCurrentIndex());
        if (saved == null) return;
        pptWhiteboardPane.restoreSurface(saved);
        if (server != null) {
            server.broadcast(new Message(MessageType.FULL_STATE, saved.contents(), "Teacher_PPT"));
        }
    }

    private void displayAndBroadcastSlide(SlideData sd) {
        if (sd == null) return;
        pptWhiteboardPane.resetSurface();
        if (server != null) {
            server.broadcast(new Message(MessageType.WHITEBOARD_CLEAR, null, "Teacher_PPT"));
            server.broadcast(new Message(MessageType.ANNOTATION_CLEAR, null, "Teacher_PPT"));
        }
        Image fxImg = new Image(new ByteArrayInputStream(sd.getImageBytes()));
        pptWhiteboardPane.showSlide(fxImg);
        pptWhiteboardPane.setDisable(false);
        if (server != null) server.broadcast(new Message(MessageType.PPT_SLIDE, sd, "Teacher"));
    }

    private void updateNavButtons() {
        int idx = pptService.getCurrentIndex(), total = pptService.getTotalSlides();
        prevSlideBtn.setDisable(idx <= 0);
        nextSlideBtn.setDisable(idx >= total - 1);
        slideCountLabel.setText((idx + 1) + " / " + total);
    }

    /** Shows a themed alert dialog. Must be called on the FX thread. */
    private void showAlert(Alert.AlertType type, String title, String header, String content) {
        Alert alert = new Alert(type);
        alert.setTitle(title);
        alert.setHeaderText(header);
        alert.setContentText(content);
        alert.getDialogPane().getStylesheets().add(
                theme.sheet());
        alert.showAndWait();
    }

    private String sessionAddress() {
        if (server == null) return "Offline";
        // Some Linux hosts resolve their own name to a loopback address.
        // Prefer an active LAN interface so the displayed address works from another PC.
        try {
            var interfaces = java.net.NetworkInterface.getNetworkInterfaces();
            while (interfaces.hasMoreElements()) {
                var network = interfaces.nextElement();
                if (!network.isUp() || network.isLoopback() || network.isVirtual()) continue;
                var addresses = network.getInetAddresses();
                while (addresses.hasMoreElements()) {
                    InetAddress address = addresses.nextElement();
                    if (address instanceof java.net.Inet4Address && address.isSiteLocalAddress())
                        return address.getHostAddress() + ":" + server.getPort();
                }
            }
            InetAddress local = InetAddress.getLocalHost();
            if (!local.isLoopbackAddress()) {
                String ip = local.getHostAddress();
                return (local instanceof java.net.Inet6Address ? "[" + ip + "]" : ip) + ":" + server.getPort();
            }
        } catch (IOException ignored) {
            // The host can still run a local session without an available LAN address.
        }
        return "Port " + server.getPort();
    }

    public void refreshStudentList() {
        Platform.runLater(() -> studentListView.getItems().setAll(
                server != null ? server.getConnectedNames() : List.of()));
    }
}
