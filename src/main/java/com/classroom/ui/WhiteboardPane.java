package com.classroom.ui;

import com.classroom.model.ShapeData;
import com.classroom.model.ShapeData.ShapeType;
import com.classroom.model.StrokeData;
import com.classroom.util.InkPath;
import java.awt.geom.Path2D;
import java.awt.geom.PathIterator;
import javafx.scene.transform.Scale;
import javafx.geometry.Point2D;
import javafx.scene.Cursor;
import javafx.scene.Group;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.application.Platform;
import javafx.scene.input.MouseEvent;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.Pane;
import javafx.scene.layout.StackPane;
import javafx.scene.paint.Color;
import javafx.scene.paint.Paint;
import javafx.scene.paint.ImagePattern;
import javafx.beans.property.ReadOnlyBooleanWrapper;
import javafx.beans.binding.BooleanExpression;
import javafx.collections.FXCollections;
import javafx.scene.shape.*;
import javafx.scene.text.Font;
import javafx.scene.text.Text;

import java.util.*;
import java.util.function.Consumer;

public class WhiteboardPane extends StackPane {

    // ── Drawing mode ──────────────────────────────────────────────────────────
    public enum DrawMode { FREEHAND, ERASER, SHAPE_RECT, SHAPE_ELLIPSE, SHAPE_LINE, SHAPE_ARROW, SHAPE_TEXT, SELECT }

    private static final double HANDLE_SZ = 8.0;
    private static final double MIN_RESIZE_SIZE = 10.0;
    private static final Cursor[] CORNER_CURSORS =
            {Cursor.NW_RESIZE, Cursor.NE_RESIZE, Cursor.SE_RESIZE, Cursor.SW_RESIZE};

    // ── Canvas layers ─────────────────────────────────────────────────────────
    private final Canvas          whiteboardCanvas;
    private final Canvas          annotationCanvas;
    private final GraphicsContext wbGc;
    private final GraphicsContext annGc;

    // Temporary canvas for both roles that renders the teacher's in-progress stroke.
    // Lives on top of all other layers. Cleared atomically when the final stroke commits.
    private final Canvas progressOverlayCanvas;
    private final GraphicsContext progressGc;

    // ── Shape overlay (JavaFX nodes, on top of canvases) ─────────────────────
    private final Pane shapeOverlayPane;

    // ── Mode & drawing state ──────────────────────────────────────────────────
    private final boolean teacherMode;
    private boolean annotationMode = false;
    private DrawMode drawMode      = DrawMode.FREEHAND;
    private Color  currentColor       = Color.BLACK;
    private boolean darkPaper;
    private Paint  canvasBgColor      = Color.WHITE;        // canvas fill (theme-aware)
    private String containerBgStyle   = "#e0e0e0";          // outer pane bg (theme-aware)
    static final double DEFAULT_STROKE_WIDTH = 3.0;
    private double strokeWidth = DEFAULT_STROKE_WIDTH;
    private double zoomLevel       = 1.0;
    private double fitScale        = 1.0;
    private ImageView slideImage;
    // Scale transform with pivot at (0,0) — keeps the Group's bounds non-negative
    // so the centering StackPane positions the canvas symmetrically (no left/top bias).
    private final javafx.scene.transform.Scale scaleTransform =
            new javafx.scene.transform.Scale(1, 1, 0, 0);
    private boolean isTransparentBackground = false;

    // ── Unified Action History ────────────────────────────────────────────────
    // Only layer clears store a snapshot. Other actions keep a single edit.
    private record BoardAction(Type type, StrokeData stroke, ShapeData shape,
                               ShapeData oldShape, FullState before, int position) {
        enum Type { STROKE, SHAPE_ADD, SHAPE_UPDATE, SHAPE_REMOVE, CLEAR_BOARD, CLEAR_ANNOTATIONS }

        BoardAction(Type type, StrokeData stroke, ShapeData shape, ShapeData oldShape) {
            this(type, stroke, shape, oldShape, null, -1);
        }
    }

    // Teacher-only data for an inactive board page or slide. A blank surface
    // can still have a complete undo or redo stack. Never send these stacks.
    record SurfaceState(FullState contents, List<BoardAction> undo, List<BoardAction> redo) {}

    SurfaceState saveSurface() {
        finishPendingEdits();
        return new SurfaceState(getFullState(), List.copyOf(history), List.copyOf(redoStack));
    }

    void restoreSurface(SurfaceState saved) {
        applyFullState(saved.contents);
        history.addAll(saved.undo);
        redoStack.addAll(saved.redo);
        updateHistoryButtons();
    }

    void resetSurface() {
        applyFullState(new FullState(getCanvasW(), getCanvasH(), List.of(), List.of()));
    }

    // Both roles replay committed strokes (including erasers) in draw order.
    // Only the teacher keeps undo actions. Expiring an action must not erase ink.
    private final List<StrokeData> liveStrokes = new ArrayList<>();
    private static final int UNDO_LIMIT = 100;
    private final LinkedList<BoardAction> history   = new LinkedList<>();
    private final LinkedList<BoardAction> redoStack = new LinkedList<>();

    // ── Serializable full-state snapshot for late-join sync ───────────────────
    public static class FullState implements java.io.Serializable {
        private static final long serialVersionUID = 1L;
        public final double canvasW;
        public final double canvasH;
        public final List<StrokeData> strokes;
        public final List<ShapeData>  shapes;

        public FullState(double canvasW, double canvasH,
                         List<StrokeData> strokes, List<ShapeData> shapes) {
            this.canvasW = canvasW;
            this.canvasH = canvasH;
            this.strokes = strokes;
            this.shapes  = shapes;
        }
    }

    // ── Freehand Stroke State ──────────────────────────────────────────────────
    private final List<double[]>         currentPoints = new ArrayList<>();
    // Only the final stroke enters history. Keep transient erasures through a
    // student theme or resolution change until the teacher releases the pointer.
    private final List<StrokeData> eraserPreview = new ArrayList<>();
    private final javafx.animation.PauseTransition trailingErase =
            new javafx.animation.PauseTransition(javafx.util.Duration.millis(16));
    private final List<StrokeData> penPreview = new ArrayList<>();
    private InkPath previewInk = new InkPath();
    private double resolution = 1;
    private final Scale canvasTransform = new Scale(1, 1, 0, 0);
    private static final String ERASER = "#00000000";

    // ── Shape data & nodes ────────────────────────────────────────────────────
    // Insertion-ordered so z-order is preserved
    private final Map<String, ShapeData> shapeDataMap = new LinkedHashMap<>();
    private final Map<String, Group>     shapeNodeMap = new LinkedHashMap<>();

    // ── Selection state (teacher only) ────────────────────────────────────────
    private String               selectedShapeId = null;
    private final javafx.collections.ObservableList<Rectangle> handles = FXCollections.observableArrayList();
    private final ReadOnlyBooleanWrapper undoAvailable = new ReadOnlyBooleanWrapper();
    private final ReadOnlyBooleanWrapper redoAvailable = new ReadOnlyBooleanWrapper();

    BooleanExpression canUndo() { return undoAvailable.getReadOnlyProperty(); }
    BooleanExpression canRedo() { return redoAvailable.getReadOnlyProperty(); }
    BooleanExpression hasSelection() { return javafx.beans.binding.Bindings.isNotEmpty(handles); }

    private void updateHistoryButtons() {
        undoAvailable.set(!history.isEmpty());
        redoAvailable.set(!redoStack.isEmpty());
    }

    // Shape creation drag
    private double       shapeDragX, shapeDragY, shapeEndX, shapeEndY;
    private javafx.scene.Node previewNode = null;

    // ID of the shape currently being drawn via mousePressed → mouseDragged → mouseReleased.
    // Null when not drawing a shape. Used to stream SHAPE_UPDATE in real time during draw.
    private String currentDragShapeId = null;
    private InlineTextEditor editor;
    private boolean creatingShape;

    // SELECT mode drag
    private enum SelectAction { NONE, MOVING, RESIZING }
    private SelectAction selectAction  = SelectAction.NONE;
    private int          pressedHandle = -1;
    private Point2D dragOrigin, resizeDelta;
    private Rectangle resizeHandle;
    private double       origX, origY;
    private ShapeData    origSdCopy;

    // ── Callbacks ─────────────────────────────────────────────────────────────
    private final Consumer<StrokeData> onStrokeDrawn;
    private Consumer<ShapeData> onShapeAdded;
    private Consumer<ShapeData> onShapeUpdated;
    private Consumer<String>    onShapeRemoved;

    // Teacher-side only: fired continuously during freehand drag with current in-progress stroke.
    // Never called on the student side (set to null in student constructor).
    private Consumer<StrokeData> onStrokeProgress;

    // Throttle STROKE_PROGRESS to ~60fps so we do not fire a network message for every pixel.
    // nanoTime() is used instead of currentTimeMillis() because currentTimeMillis() has
    // ~10–15 ms resolution on Windows, which would effectively cap updates at ~33–67fps.
    // nanoTime() is a monotonic, high-resolution counter with nanosecond resolution
    // that is not subject to system-time adjustments.
    private long lastStrokeProgressNs = 0L;
    private static final long STROKE_PROGRESS_INTERVAL_NS = 16_000_000L; // 16 ms ≈ 60 fps

    // Index into currentPoints of the first point NOT yet sent in a STROKE_PROGRESS message.
    // Reset to 0 on mousePressed. Advanced to currentPoints.size() after each progress send.
    // This allows each STROKE_PROGRESS to carry only the NEW delta points, keeping the
    // payload constant-sized (≈1–3 points) regardless of how long the stroke has been
    // in progress — preventing quadratic serialization growth that causes lag after ~1s.
    private int lastProgressPointIndex = 0;

    // Throttle SHAPE_UPDATE-during-drag to ~60fps (same rationale as STROKE_PROGRESS above)
    private long lastShapeDragNs = 0L;
    private static final long SHAPE_DRAG_INTERVAL_NS = 16_000_000L;

    // ── Constructor ───────────────────────────────────────────────────────────
    public WhiteboardPane(boolean teacherMode, Consumer<StrokeData> onStrokeDrawn) {
        this.teacherMode   = teacherMode;
        this.onStrokeDrawn = onStrokeDrawn;

        whiteboardCanvas = new Canvas(800, 500);
        annotationCanvas = new Canvas(800, 500);
        wbGc  = whiteboardCanvas.getGraphicsContext2D();
        annGc = annotationCanvas.getGraphicsContext2D();

        progressOverlayCanvas = new Canvas(800, 500);
        progressGc = progressOverlayCanvas.getGraphicsContext2D();
        progressOverlayCanvas.setMouseTransparent(true); // never captures mouse events

        shapeOverlayPane = new Pane();
        shapeOverlayPane.setMinSize(800, 500);
        shapeOverlayPane.setPrefSize(800, 500);
        shapeOverlayPane.setMaxSize(800, 500);
        // FREEHAND mode: overlay is transparent so canvas receives events
        shapeOverlayPane.setMouseTransparent(true);

        // Keep logical layout and input independent of backing resolution.
        for (Canvas layer : List.of(whiteboardCanvas, annotationCanvas, progressOverlayCanvas)) {
            layer.setManaged(false);
            layer.getTransforms().add(canvasTransform);
        }
        getChildren().addAll(whiteboardCanvas, annotationCanvas, shapeOverlayPane, progressOverlayCanvas);
        // Protruding shapes and handles must not change the scrollable page bounds.
        Rectangle pageClip = new Rectangle();
        pageClip.widthProperty().bind(prefWidthProperty());
        pageClip.heightProperty().bind(prefHeightProperty());
        setClip(pageClip);
        setStyle("-fx-background-color: " + containerBgStyle + ";");
        setMinSize(800, 500);
        setPrefSize(800, 500);
        setMaxSize(800, 500);
        // Register the pivot-(0,0) Scale transform once; setZoom() only updates its x/y values.
        this.getTransforms().add(scaleTransform);

        redrawAll();

        if (teacherMode) {
            setupCanvasHandlers();
            setupOverlayHandlers();
        }
    }

    // ── Shape callback wiring (called from TeacherUI after construction) ──────
    public void setShapeCallbacks(Consumer<ShapeData> onAdded,
                                   Consumer<ShapeData> onUpdated,
                                   Consumer<String>    onRemoved) {
        this.onShapeAdded   = onAdded;
        this.onShapeUpdated = onUpdated;
        this.onShapeRemoved = onRemoved;
    }

    public void setStrokeProgressCallback(Consumer<StrokeData> callback) {
        this.onStrokeProgress = callback;
    }

    // ── FREEHAND canvas mouse handlers ────────────────────────────────────────
    private void sendProgress() {
        if (onStrokeProgress == null || currentPoints.size() <= lastProgressPointIndex) return;
        int from = Math.max(0, lastProgressPointIndex - 1);
        onStrokeProgress.accept(strokeFrom(from));
        lastStrokeProgressNs = System.nanoTime();
        lastProgressPointIndex = currentPoints.size();
    }

    private void setupCanvasHandlers() {
        trailingErase.setOnFinished(e -> sendProgress());
        annotationCanvas.setOnMousePressed(e -> {
            if ((drawMode != DrawMode.FREEHAND && drawMode != DrawMode.ERASER)
                    || !e.isPrimaryButtonDown()) return;
            e.consume();
            currentPoints.clear();
            lastProgressPointIndex = 0;
            lastStrokeProgressNs = 0;
            clearStrokeProgress();
            double x = e.getX() / resolution, y = e.getY() / resolution;
            currentPoints.add(new double[]{x, y});
            if (drawMode == DrawMode.ERASER) {
                erase(activeGc(), currentPoints, strokeWidth, annotationMode);
                sendProgress();
            } else {
                drawDot(progressGc, currentPoints.get(0), visibleInk(currentColor), strokeWidth);
                previewInk.append(new Path2D.Double(), x, y);
            }
        });
        annotationCanvas.setOnMouseDragged(e -> {
            if (currentPoints.isEmpty() || !e.isPrimaryButtonDown()) return;
            e.consume();
            appendPoint(e);
            if (onStrokeProgress == null) return;
            if (lastProgressPointIndex <= 1 || System.nanoTime() - lastStrokeProgressNs >= STROKE_PROGRESS_INTERVAL_NS) {
                trailingErase.stop();
                sendProgress();
            } else if (drawMode == DrawMode.ERASER && trailingErase.getStatus() != javafx.animation.Animation.Status.RUNNING) {
                // Deliver the last short movement even if the trackpad pauses.
                trailingErase.playFromStart();
            }
        });
        annotationCanvas.setOnMouseReleased(e -> {
            if (currentPoints.isEmpty()) return;
            e.consume();
            appendPoint(e);
            finishStroke();
        });
    }

    private void finishStroke() {
        if (currentPoints.isEmpty()) return;
        trailingErase.stop();
        StrokeData stroke = strokeFrom(0);
        currentPoints.clear();
        clearStrokeProgress();
        recordStroke(stroke);
        // Erasing already affected the target. Paint final pen strokes in one pass.
        if (!stroke.isEraser()) drawStrokeOnly(stroke);
        if (onStrokeDrawn != null) onStrokeDrawn.accept(stroke);
    }

    /** Commit to the outgoing page before its ID changes. A later mouse release
     * sees idle handlers, so it cannot create an edit on the incoming page. */
    void finishPendingEdits() {
        finishText(true);
        finishStroke();
        if (creatingShape) {
            creatingShape = false;
            // An empty text placement has no content to save.
            if (drawMode != DrawMode.SHAPE_TEXT) finalizeShape(shapeEndX, shapeEndY);
        }
        if (selectAction != SelectAction.NONE) finishSelectionEdit();
    }

    private StrokeData strokeFrom(int from) {
        return new StrokeData(new ArrayList<>(currentPoints.subList(from, currentPoints.size())),
                drawMode == DrawMode.ERASER ? ERASER : toHex(currentColor), strokeWidth, annotationMode);
    }

    private void appendPoint(MouseEvent event) {
        double x = event.getX() / resolution, y = event.getY() / resolution;
        double[] last = currentPoints.get(currentPoints.size() - 1);
        if (last[0] == x && last[1] == y) return;
        currentPoints.add(new double[]{x, y});
        if (drawMode == DrawMode.ERASER) {
            erase(activeGc(), currentPoints.subList(currentPoints.size() - 2, currentPoints.size()),
                    strokeWidth, annotationMode);
        } else {
            Path2D.Double part = new Path2D.Double();
            previewInk.append(part, x, y);
            paintPath(progressGc, part, visibleInk(currentColor), strokeWidth);
        }
    }

    // ── Shape overlay mouse handlers ──────────────────────────────────────────
    private void setupOverlayHandlers() {
        shapeOverlayPane.setOnMousePressed(e -> {
            if (!e.isPrimaryButtonDown()) return;
            e.consume(); // prevent ScrollPane from capturing the drag
            if (drawMode == DrawMode.SELECT) {
                clearHandles();
                selectedShapeId = null;
            } else if (drawMode != DrawMode.FREEHAND && drawMode != DrawMode.ERASER) {
                if (drawMode == DrawMode.SHAPE_TEXT) {
                    var hit = pick(e);
                    if (hit != null && hit.getType() == ShapeType.TEXT) {
                        startText(hit, true);
                        return;
                    }
                }
                creatingShape = true;
                shapeEndX = shapeDragX = e.getX();
                shapeEndY = shapeDragY = e.getY();
                startPreview(e.getX(), e.getY());

                // A directionless arrow has no geometry to display or share yet.
                if (drawMode != DrawMode.SHAPE_TEXT && drawMode != DrawMode.SHAPE_ARROW) {
                    beginShape(shapeDragX, shapeDragY);
                }
            }
        });
        shapeOverlayPane.setOnMouseDragged(e -> {
            if (!e.isPrimaryButtonDown()) return;
            e.consume(); // prevent ScrollPane from panning
            if (creatingShape) {
                shapeEndX = e.getX();
                shapeEndY = e.getY();
                if (drawMode == DrawMode.SHAPE_ARROW && currentDragShapeId == null) {
                    if (e.getX() != shapeDragX || e.getY() != shapeDragY) beginShape(e.getX(), e.getY());
                    return;
                }
                updatePreview(e.getX(), e.getY());

                // Update the tracked shape geometry and broadcast SHAPE_UPDATE (throttled)
                if (currentDragShapeId != null) {
                    ShapeData sd = shapeDataMap.get(currentDragShapeId);
                    if (sd != null) {
                        updateShapeGeometry(sd, shapeDragX, shapeDragY, e.getX(), e.getY());
                        syncNodeFromData(sd);
                        long now = System.nanoTime();
                        if (now - lastShapeDragNs >= SHAPE_DRAG_INTERVAL_NS) {
                            lastShapeDragNs = now;
                            if (onShapeUpdated != null) onShapeUpdated.accept(sd.copy());
                        }
                    }
                }
            }
        });
        shapeOverlayPane.setOnMouseReleased(e -> {
            e.consume(); // prevent ScrollPane from capturing the event
            if (creatingShape) {
                creatingShape = false;
                finalizeShape(e.getX(), e.getY());
            }
        });
    }

    private void beginShape(double x, double y) {
        ShapeData shape = createShapeFromBounds(shapeDragX, shapeDragY, x, y);
        if (shape == null) return;
        currentDragShapeId = shape.getId();
        shapeDataMap.put(currentDragShapeId, shape);
        rebuildNode(shape);
        if (onShapeAdded != null) onShapeAdded.accept(shape.copy());
    }

    // ── Shape preview (dashed outline while dragging) ─────────────────────────
    private void startPreview(double x, double y) {
        if (previewNode != null) shapeOverlayPane.getChildren().remove(previewNode);
        Color c = visibleInk(currentColor);
        switch (drawMode) {
            case SHAPE_TEXT: {
                Rectangle guide = new Rectangle(x, y, 1, 1);
                InlineTextEditor.styleGuide(guide, zoomLevel * fitScale);
                previewNode = guide;
                break;
            }
            case SHAPE_RECT: {
                Rectangle r = new Rectangle(x, y, 1, 1);
                r.setStroke(c); r.setFill(Color.TRANSPARENT); r.setStrokeWidth(strokeWidth);
                r.getStrokeDashArray().addAll(6.0, 3.0);
                previewNode = r; break;
            }
            case SHAPE_ELLIPSE: {
                Ellipse el = new Ellipse(x, y, 0.5, 0.5);
                el.setStroke(c); el.setFill(Color.TRANSPARENT); el.setStrokeWidth(strokeWidth);
                el.getStrokeDashArray().addAll(6.0, 3.0);
                previewNode = el; break;
            }
            case SHAPE_LINE: {
                Line ln = new Line(x, y, x, y);
                ln.setStroke(c); ln.setStrokeWidth(strokeWidth);
                ln.getStrokeDashArray().addAll(6.0, 3.0);
                previewNode = ln; break;
            }
            default: return;
        }
        shapeOverlayPane.getChildren().add(previewNode);
    }

    private void updatePreview(double x, double y) {
        if (previewNode == null) return;
        double x0 = Math.min(shapeDragX, x), y0 = Math.min(shapeDragY, y);
        double w  = Math.abs(x - shapeDragX),   h  = Math.abs(y - shapeDragY);
        if (previewNode instanceof Rectangle) {
            Rectangle r = (Rectangle) previewNode;
            r.setX(x0); r.setY(y0); r.setWidth(w); r.setHeight(h);
        } else if (previewNode instanceof Ellipse) {
            Ellipse el = (Ellipse) previewNode;
            el.setCenterX(x0 + w / 2); el.setCenterY(y0 + h / 2);
            el.setRadiusX(w / 2); el.setRadiusY(h / 2);
        } else if (previewNode instanceof Line) {
            Line ln = (Line) previewNode;
            ln.setEndX(x); ln.setEndY(y);
        }
    }

    private void finalizeShape(double x, double y) {
        // Remove preview outline
        if (previewNode != null) {
            shapeOverlayPane.getChildren().remove(previewNode);
            previewNode = null;
        }

        if (drawMode == DrawMode.SHAPE_TEXT) {
            double width = Math.abs(x - shapeDragX);
            double height = Math.abs(y - shapeDragY);
            width = Math.min(getCanvasW(), width < 5 ? 200 : Math.max(60, width));
            height = Math.min(getCanvasH(), Math.max(36, height));
            double left = Math.max(0, Math.min(Math.min(shapeDragX, x), getCanvasW() - width));
            double top = Math.max(0, Math.min(Math.min(shapeDragY, y), getCanvasH() - height));
            startText(new ShapeData(ShapeType.TEXT, left, top, width, height,
                    toHex(currentColor), strokeWidth, "", 16, annotationMode), false);
            return;
        }

        // For shapes tracked via currentDragShapeId (RECT, ELLIPSE, LINE, ARROW)
        if (currentDragShapeId != null) {
            ShapeData sd = shapeDataMap.get(currentDragShapeId);
            if (sd != null) {
                // Apply final geometry
                updateShapeGeometry(sd, shapeDragX, shapeDragY, x, y);

                // Min-size guard: silently remove tiny accidental shapes (click without drag)
                boolean tooSmall = switch (sd.getType()) {
                    case RECT, ELLIPSE -> sd.getW() < 5 || sd.getH() < 5;
                    case LINE, ARROW -> sd.getW() == 0 && sd.getH() == 0;
                    default -> false;
                };

                if (tooSmall) {
                    // Remove locally
                    Group g = shapeNodeMap.remove(sd.getId());
                    if (g != null) shapeOverlayPane.getChildren().remove(g);
                    shapeDataMap.remove(sd.getId());
                    // Tell students to remove the zero-size shape they received on mousePressed
                    if (onShapeRemoved != null) onShapeRemoved.accept(sd.getId());
                } else {
                    syncNodeFromData(sd);
                    // Record to history NOW (single undo action covers the entire draw gesture)
                    recordAction(new BoardAction(BoardAction.Type.SHAPE_ADD, null, sd.copy(), null));
                    // Broadcast final update (committed geometry)
                    if (onShapeUpdated != null) onShapeUpdated.accept(sd.copy());
                }
            }
            currentDragShapeId = null;
        }
    }

    /**
     * Creates a ShapeData from the current draw mode and bounding coordinates.
     * Returns null for SHAPE_TEXT and any non-shape mode.
     * The shape is given a fresh UUID. Its geometry may be zero-size on mousePressed.
     */
    private ShapeData createShapeFromBounds(double x1, double y1, double x2, double y2) {
        String hex = toHex(currentColor);
        switch (drawMode) {
            case SHAPE_RECT:
                return new ShapeData(ShapeType.RECT,
                    Math.min(x1, x2), Math.min(y1, y2),
                    Math.abs(x2 - x1), Math.abs(y2 - y1),
                    hex, strokeWidth, null, 0, annotationMode);
            case SHAPE_ELLIPSE:
                return new ShapeData(ShapeType.ELLIPSE,
                    Math.min(x1, x2), Math.min(y1, y2),
                    Math.abs(x2 - x1), Math.abs(y2 - y1),
                    hex, strokeWidth, null, 0, annotationMode);
            case SHAPE_LINE:
                return new ShapeData(ShapeType.LINE,
                    x1, y1, x2 - x1, y2 - y1,
                    hex, strokeWidth, null, 0, annotationMode);
            case SHAPE_ARROW:
                return new ShapeData(ShapeType.ARROW,
                    x1, y1, x2 - x1, y2 - y1,
                    hex, strokeWidth, null, 0, annotationMode);
            default:
                return null;
        }
    }

    /**
     * Updates the mutable geometry fields of a ShapeData to reflect the current drag bounds.
     * Does not trigger any callbacks or history recording — pure data mutation.
     */
    private void updateShapeGeometry(ShapeData sd, double x1, double y1, double x2, double y2) {
        switch (sd.getType()) {
            case RECT:
            case ELLIPSE:
                sd.setX(Math.min(x1, x2));
                sd.setY(Math.min(y1, y2));
                sd.setW(Math.abs(x2 - x1));
                sd.setH(Math.abs(y2 - y1));
                break;
            case LINE:
            case ARROW:
                sd.setX(x1);
                sd.setY(y1);
                sd.setW(x2 - x1);
                sd.setH(y2 - y1);
                break;
            default:
                break;
        }
    }

    // ── Shape node construction ───────────────────────────────────────────────
    private ShapeData pick(MouseEvent e) {
        var point = shapeOverlayPane.sceneToLocal(e.getSceneX(), e.getSceneY());
        Collection<ShapeData> candidates = shapeDataMap.values();
        if (textToolActive()) {
            candidates = candidates.stream().filter(shape -> shape.getType() == ShapeType.TEXT).toList();
        }
        return ShapePicker.pick(candidates, point.getX(), point.getY(),
                zoomLevel * fitScale, selectedShapeId, e.isAltDown() || e.isControlDown());
    }

    private void startText(ShapeData shape, boolean existing) {
        finishText(true);
        clearHandles();
        selectedShapeId = null;
        if (existing) shapeNodeMap.get(shape.getId()).setVisible(false);
        InlineTextEditor input = new InlineTextEditor(this, shape, existing, this::previewText, this::finishText);
        editor = input;
        InlineTextEditor.styleGuide(input.outline, zoomLevel * fitScale);
        getChildren().addAll(input, input.outline);
        input.requestFocus();
        input.positionCaret(input.getLength());
        Platform.runLater(() -> {
            if (editor == input) input.requestFocus();
        });
    }

    boolean editingText() { return editor != null; }

    boolean textToolActive() { return drawMode == DrawMode.SHAPE_TEXT; }

    private void previewText(InlineTextEditor input) {
        if (editor != input || (!input.published && input.draft.getText().isBlank())) return;
        var callback = input.original == null && !input.published ? onShapeAdded : onShapeUpdated;
        input.published = true;
        if (callback != null) callback.accept(input.draft.copy());
    }

    /** Escape rolls back a live preview. Finishing produces at most one undo action. */
    void finishText(boolean commit) {
        InlineTextEditor input = editor;
        if (input == null) return;
        editor = null;
        input.detach();
        getChildren().removeAll(input, input.outline);
        ShapeData draft = input.draft;
        ShapeData original = input.original;
        String id = draft.getId();
        if (original != null) shapeNodeMap.get(id).setVisible(true);

        if (!commit || (original != null && Objects.equals(draft.getText(), original.getText()))) {
            if (input.published) {
                if (original == null && onShapeRemoved != null) onShapeRemoved.accept(id);
                if (original != null && onShapeUpdated != null) onShapeUpdated.accept(original.copy());
            }
            return;
        }
        if (draft.getText().isBlank()) {
            if (original != null) removeShape(id);
            if ((original != null || input.published) && onShapeRemoved != null) onShapeRemoved.accept(id);
            return;
        }
        if (original == null) addShape(draft.copy());
        else updateShape(draft.copy());
        var callback = original == null && !input.published ? onShapeAdded : onShapeUpdated;
        if (callback != null) callback.accept(draft.copy());
        if (drawMode == DrawMode.SELECT) selectShape(id);
    }

    /** Builds a Group node from ShapeData. Optionally attaches interactive handlers. */
    private Group buildGroup(ShapeData sd) {
        Group g = new Group();
        Color c = visibleInk(Color.web(sd.getStrokeHex()));
        switch (sd.getType()) {
            case RECT: {
                Rectangle r = new Rectangle(sd.getX(), sd.getY(), sd.getW(), sd.getH());
                r.setStroke(c); r.setFill(Color.TRANSPARENT); r.setStrokeWidth(sd.getStrokeWidth());
                g.getChildren().add(r);
                break;
            }
            case ELLIPSE: {
                Ellipse el = new Ellipse(
                        sd.getX() + sd.getW() / 2, sd.getY() + sd.getH() / 2,
                        sd.getW() / 2, sd.getH() / 2);
                el.setStroke(c); el.setFill(Color.TRANSPARENT); el.setStrokeWidth(sd.getStrokeWidth());
                g.getChildren().add(el);
                break;
            }
            case LINE: {
                Line ln = new Line(sd.getX(), sd.getY(),
                        sd.getX() + sd.getW(), sd.getY() + sd.getH());
                ln.setStroke(c); ln.setStrokeWidth(sd.getStrokeWidth());
                g.getChildren().add(ln);
                break;
            }
            case ARROW: {
                Line ln = new Line();
                ln.setStroke(c);
                ln.setStrokeWidth(sd.getStrokeWidth());
                ln.setStrokeLineCap(StrokeLineCap.BUTT);
                Polygon head = new Polygon();
                head.setFill(c);
                head.setStroke(c);
                g.getChildren().addAll(ln, head);
                positionArrow(g, sd);
                break;
            }
            case TEXT: {
                // Retain the hit area for moving or reopening blank parts of the box.
                Rectangle hitArea = new Rectangle(sd.getX(), sd.getY(), sd.getW(), sd.getH());
                hitArea.setFill(Color.TRANSPARENT);
                Text txt = new Text(sd.getX() + 4, sd.getY() + 4, sd.getText());
                // Use the same top inset as the editor, independent of the OS font's baseline.
                txt.setTextOrigin(javafx.geometry.VPos.TOP);
                txt.setFill(c);
                txt.setFont(Font.font(sd.getFontSize()));
                txt.setWrappingWidth(sd.getW() - 8);
                g.getChildren().addAll(hitArea, txt);
                break;
            }
        }
        if (teacherMode) wireGroupInteraction(g, sd.getId());
        return g;
    }

    /**
     * Updates the visual JavaFX nodes inside a group DIRECTLY from ShapeData,
     * avoiding the need to tear down and rebuild the Group during drags.
     */
    private void syncNodeFromData(ShapeData sd) {
        Group g = shapeNodeMap.get(sd.getId());
        if (g == null) return;
        switch (sd.getType()) {
            case RECT:
                for (javafx.scene.Node n : g.getChildren()) {
                    if (n instanceof Rectangle) {
                        Rectangle r = (Rectangle) n;
                        r.setX(sd.getX()); r.setY(sd.getY()); r.setWidth(sd.getW()); r.setHeight(sd.getH());
                        break;
                    }
                }
                break;
            case ELLIPSE:
                for (javafx.scene.Node n : g.getChildren()) {
                    if (n instanceof Ellipse) {
                        Ellipse el = (Ellipse) n;
                        el.setCenterX(sd.getX() + sd.getW() / 2);
                        el.setCenterY(sd.getY() + sd.getH() / 2);
                        el.setRadiusX(sd.getW() / 2); el.setRadiusY(sd.getH() / 2);
                        break;
                    }
                }
                break;
            case LINE:
                for (javafx.scene.Node n : g.getChildren()) {
                    if (n instanceof Line) {
                        Line ln = (Line) n;
                        ln.setStartX(sd.getX()); ln.setStartY(sd.getY());
                        ln.setEndX(sd.getX() + sd.getW()); ln.setEndY(sd.getY() + sd.getH());
                        break;
                    }
                }
                break;
            case ARROW: {
                positionArrow(g, sd);
                break;
            }
            case TEXT:
                for (javafx.scene.Node n : g.getChildren()) {
                    if (n instanceof Rectangle) {
                        Rectangle r = (Rectangle) n;
                        r.setX(sd.getX()); r.setY(sd.getY()); r.setWidth(sd.getW()); r.setHeight(sd.getH());
                    } else if (n instanceof Text) {
                        Text t = (Text) n;
                        t.setText(sd.getText() != null ? sd.getText() : "");
                        t.setX(sd.getX() + 4); t.setY(sd.getY() + 4);
                        t.setWrappingWidth(sd.getW() - 8);
                    }
                }
                break;
        }
    }

    /** Keep the shape at its original depth when editing or undoing. */
    private void rebuildNode(ShapeData sd) {
        Group fresh = buildGroup(sd);
        Group old = shapeNodeMap.put(sd.getId(), fresh);
        int index = old == null ? -1 : shapeOverlayPane.getChildren().indexOf(old);
        if (index >= 0) shapeOverlayPane.getChildren().set(index, fresh);
        else shapeOverlayPane.getChildren().add(shapeDataMap.size() - 1, fresh);
    }

    // ── Interactive move (teacher SELECT mode) ────────────────────────────────
    private void wireGroupInteraction(Group g, String id) {
        // Single-click: select & start move
        g.setOnMousePressed(e -> {
            if (drawMode != DrawMode.SELECT || !e.isPrimaryButtonDown()) return;
            e.consume();
            ShapeData hit = pick(e);
            selectShape(hit == null ? id : hit.getId());
            selectAction = SelectAction.MOVING;
            dragOrigin = shapeOverlayPane.sceneToLocal(e.getSceneX(), e.getSceneY());
            ShapeData sd = shapeDataMap.get(selectedShapeId);
            if (sd != null) { 
                origX = sd.getX(); origY = sd.getY();
                origSdCopy = sd.copy(); 
            }
        });
        g.setOnMouseDragged(e -> {
            if (drawMode != DrawMode.SELECT || selectAction != SelectAction.MOVING) return;
            e.consume();
            var delta = shapeOverlayPane.sceneToLocal(e.getSceneX(), e.getSceneY()).subtract(dragOrigin);
            ShapeData sd = shapeDataMap.get(selectedShapeId);
            if (sd == null) return;
            sd.setX(origX + delta.getX()); sd.setY(origY + delta.getY());
            syncNodeFromData(sd);
            updateHandles();
            // Stream position to students while dragging (throttled)
            long nowDrag = System.nanoTime();
            if (nowDrag - lastShapeDragNs >= SHAPE_DRAG_INTERVAL_NS) {
                lastShapeDragNs = nowDrag;
                if (onShapeUpdated != null) onShapeUpdated.accept(sd.copy());
            }
        });
        g.setOnMouseReleased(e -> {
            if (drawMode != DrawMode.SELECT || selectAction != SelectAction.MOVING) return;
            e.consume();
            finishSelectionEdit();
        });

        // Double-click: edit text content (TEXT shapes only, SELECT mode)
        g.setOnMouseClicked(e -> {
            if (drawMode != DrawMode.SELECT || e.getClickCount() != 2
                    || e.isAltDown() || e.isControlDown()) return;
            ShapeData sd = shapeDataMap.get(selectedShapeId);
            if (sd == null || sd.getType() != ShapeType.TEXT) return;
            e.consume();
            startText(sd, true);
        });
    }

    // ── Resize handles ────────────────────────────────────────────────────────
    private void selectShape(String id) {
        selectedShapeId = id;
        clearHandles();
        ShapeData sd = shapeDataMap.get(id);
        if (sd == null) return;
        int count = handlePositions(sd).length;
        for (int i = 0; i < count; i++) handles.add(makeHandle());
        updateHandles();
        shapeOverlayPane.getChildren().addAll(handles);
    }

    private void clearHandles() {
        shapeOverlayPane.getChildren().removeAll(handles);
        handles.clear();
    }

    private void updateHandles() {
        if (selectedShapeId == null) return;
        ShapeData sd = shapeDataMap.get(selectedShapeId);
        if (sd == null) return;
        double[][] pts = handlePositions(sd);
        for (int i = 0; i < handles.size() && i < pts.length; i++) {
            handles.get(i).setCursor(pts.length == 2 ? Cursor.CROSSHAIR : CORNER_CURSORS[i]);
            double scale = zoomLevel * fitScale;
            double size = HANDLE_SZ / scale;
            Rectangle handle = handles.get(i);
            handle.setWidth(size);
            handle.setHeight(size);
            handle.setStrokeWidth(1.5 / scale);
            handle.setX(pts[i][0] - size / 2);
            handle.setY(pts[i][1] - size / 2);
        }
    }

    private double[][] handlePositions(ShapeData sd) {
        if (sd.getType() == ShapeType.LINE || sd.getType() == ShapeType.ARROW) {
            return new double[][]{
                {sd.getX(),           sd.getY()},
                {sd.getX() + sd.getW(), sd.getY() + sd.getH()}
            };
        }
        double x = sd.getX(), y = sd.getY(), w = sd.getW(), h = sd.getH();
        return new double[][]{{x, y}, {x + w, y}, {x + w, y + h}, {x, y + h}};
    }

    private Rectangle makeHandle() {
        Rectangle h = new Rectangle(HANDLE_SZ, HANDLE_SZ);
        h.setFill(Color.WHITE);
        h.setStroke(Color.DODGERBLUE);
        h.setStrokeWidth(1.5);

        h.setOnMousePressed(e -> {
            if (drawMode != DrawMode.SELECT || !e.isPrimaryButtonDown()) return;
            ShapeData sd = shapeDataMap.get(selectedShapeId);
            if (sd == null) return;
            e.consume();
            selectAction = SelectAction.RESIZING;
            resizeHandle = h;
            pressedHandle = handles.indexOf(h);
            dragOrigin = shapeOverlayPane.sceneToLocal(e.getSceneX(), e.getSceneY());
            origSdCopy = sd.copy();
        });
        h.setOnMouseDragged(e -> {
            if (selectAction != SelectAction.RESIZING) return;
            e.consume();
            ShapeData sd = shapeDataMap.get(selectedShapeId);
            if (sd == null) return;
            resizeDelta = shapeOverlayPane.sceneToLocal(e.getSceneX(), e.getSceneY()).subtract(dragOrigin);
            applyResize(sd, false);
            // Stream resize to students while dragging (throttled)
            long nowResize = System.nanoTime();
            if (nowResize - lastShapeDragNs >= SHAPE_DRAG_INTERVAL_NS) {
                lastShapeDragNs = nowResize;
                if (onShapeUpdated != null) onShapeUpdated.accept(sd.copy());
            }
        });
        h.setOnMouseReleased(e -> {
            if (selectAction != SelectAction.RESIZING) return;
            e.consume();
            resizeDelta = shapeOverlayPane.sceneToLocal(e.getSceneX(), e.getSceneY()).subtract(dragOrigin);
            finishSelectionEdit();
        });
        return h;
    }

    private void finishSelectionEdit() {
        ShapeData sd = shapeDataMap.get(selectedShapeId);
        if (sd != null && origSdCopy != null) {
            if (selectAction == SelectAction.RESIZING && resizeDelta != null) {
                applyResize(sd, true);
            }
            if (sd.getX() != origSdCopy.getX() || sd.getY() != origSdCopy.getY()
                    || sd.getW() != origSdCopy.getW() || sd.getH() != origSdCopy.getH()) {
                recordAction(new BoardAction(BoardAction.Type.SHAPE_UPDATE, null, sd.copy(), origSdCopy));
            }
            if (onShapeUpdated != null) onShapeUpdated.accept(sd.copy());
        }
        selectAction = SelectAction.NONE;
        origSdCopy = null;
        resizeDelta = null;
        resizeHandle = null;
    }

    private void applyResize(ShapeData sd, boolean finishing) {
        // Always measure from the press, even after the moving corner changes sides.
        double[][] original = handlePositions(origSdCopy);
        double[] start = original[pressedHandle];
        double x = start[0] + resizeDelta.getX();
        double y = start[1] + resizeDelta.getY();
        if (original.length == 2) {
            // Lines and arrows have ordered endpoints and signed deltas.
            if (pressedHandle == 0) updateShapeGeometry(sd, x, y, original[1][0], original[1][1]);
            else updateShapeGeometry(sd, original[0][0], original[0][1], x, y);
        } else {
            double[] fixed = original[(pressedHandle + 2) % 4];
            boolean left = x < fixed[0] || (x == fixed[0] && start[0] < fixed[0]);
            boolean top = y < fixed[1] || (y == fixed[1] && start[1] < fixed[1]);

            // Allow a smooth crossing. Text needs room for its wrapping inset even in preview.
            double minimum = finishing || sd.getType() == ShapeType.TEXT ? MIN_RESIZE_SIZE : 0;
            // A newly drawn box may be smaller than the resize minimum. A click
            // or a drag on just one axis must not enlarge the untouched dimension.
            double width = x == start[0] ? origSdCopy.getW() : Math.max(minimum, Math.abs(x - fixed[0]));
            double height = y == start[1] ? origSdCopy.getH() : Math.max(minimum, Math.abs(y - fixed[1]));
            sd.setX(left ? fixed[0] - width : fixed[0]);
            sd.setY(top ? fixed[1] - height : fixed[1]);
            sd.setW(width);
            sd.setH(height);

            // Keep the captured JavaFX node and cursor on the corner under the pointer.
            int movingCorner = top ? (left ? 0 : 1) : (left ? 3 : 2);
            Collections.swap(handles, handles.indexOf(resizeHandle), movingCorner);
        }
        syncNodeFromData(sd);
        updateHandles();
    }

    // ── Public shape API (student receives these via network) ─────────────────
    public void addShape(ShapeData sd) {
        if (shapeDataMap.containsKey(sd.getId())) {
            updateShape(sd);
            return;
        }
        if (teacherMode) recordAction(new BoardAction(BoardAction.Type.SHAPE_ADD, null, sd.copy(), null));
        shapeDataMap.put(sd.getId(), sd);
        rebuildNode(sd);
    }

    public void updateShape(ShapeData sd) {
        ShapeData old = shapeDataMap.get(sd.getId());
        if (old == null) {
            addShape(sd);
            return;
        }
        if (teacherMode) {
            if (old.getType() == sd.getType() && old.isAnnotation() == sd.isAnnotation()
                    && old.getX() == sd.getX() && old.getY() == sd.getY()
                    && old.getW() == sd.getW() && old.getH() == sd.getH()
                    && old.getStrokeWidth() == sd.getStrokeWidth() && old.getFontSize() == sd.getFontSize()
                    && Objects.equals(old.getStrokeHex(), sd.getStrokeHex())
                    && Objects.equals(old.getText(), sd.getText())) return;
            recordAction(new BoardAction(BoardAction.Type.SHAPE_UPDATE, null, sd.copy(), old.copy()));
        }
        shapeDataMap.put(sd.getId(), sd);
        rebuildNode(sd);
        if (sd.getId().equals(selectedShapeId)) updateHandles();
    }

    public void removeShape(String id) {
        ShapeData old = shapeDataMap.get(id);
        if (old == null) return;
        if (teacherMode) {
            int index = new ArrayList<>(shapeDataMap.keySet()).indexOf(id);
            recordAction(new BoardAction(BoardAction.Type.SHAPE_REMOVE, null, old.copy(), null, null, index));
        }
        silentRemoveShape(id);
    }

    /** Teacher clicked "Delete Shape" button. */
    public void deleteSelectedShape() {
        finishText(true);
        if (selectedShapeId == null) return;
        String id = selectedShapeId;
        clearHandles();
        selectedShapeId = null;
        removeShape(id);
        if (onShapeRemoved != null) onShapeRemoved.accept(id);
    }

    /** Returns a full snapshot of current whiteboard state for late-joining students. */
    public FullState getFullState() {
        List<ShapeData> shapes = new ArrayList<>(shapeDataMap.size());
        // A late join during typing sees the same preview as existing students.
        ShapeData preview = editor != null && editor.published ? editor.draft : null;
        for (ShapeData shape : shapeDataMap.values()) {
            shapes.add(preview != null && shape.getId().equals(preview.getId()) ? preview.copy() : shape.copy());
        }
        if (preview != null && editor.original == null) shapes.add(preview.copy());
        return new FullState(getCanvasW(), getCanvasH(), new ArrayList<>(liveStrokes), shapes);
    }

    /** Read-only view of all currently live shapes on this whiteboard. Used by TeacherUI for PPT export. */
    public java.util.Map<String, ShapeData> getShapeDataMap() {
        return java.util.Collections.unmodifiableMap(shapeDataMap);
    }

    /** Received snapshots never create local undo history. */
    public void applyFullState(FullState state) {
        finishText(false);
        creatingShape = false;
        history.clear();
        redoStack.clear();
        updateHistoryButtons();
        replaceContents(state, true);
    }

    private void replaceContents(FullState state, boolean resize) {
        trailingErase.stop();
        clearStrokeProgress();
        currentPoints.clear();
        currentDragShapeId = null;
        previewNode = null;
        selectAction = SelectAction.NONE;
        origSdCopy = null;
        resizeDelta = null;
        resizeHandle = null;
        selectedShapeId = null;
        handles.clear();
        shapeOverlayPane.getChildren().clear();
        shapeNodeMap.clear();
        shapeDataMap.clear();
        liveStrokes.clear();
        liveStrokes.addAll(state.strokes);
        if (resize) setCanvasSize(state.canvasW, state.canvasH);
        else redrawAll();
        for (ShapeData sd : state.shapes) silentAddShape(sd);
    }

    public void setDrawMode(DrawMode mode) {
        finishText(true);
        this.drawMode = mode;
        boolean shapeOrSelect = (mode != DrawMode.FREEHAND && mode != DrawMode.ERASER);
        shapeOverlayPane.setMouseTransparent(!shapeOrSelect || !teacherMode);
        if (mode != DrawMode.SELECT) {
            clearHandles();
            selectedShapeId = null;
        }
    }

    // ── History & Undo/Redo API ───────────────────────────────────────────────
    /**
     * Records an action into the undo history.
     * NO-OP on non-teacher boards (student-side WhiteboardPane instances have
     * teacherMode=false). Student boards must never build their own local history
     * because the teacher drives all undo/redo and sends the authoritative
     * post-operation FullState. Building student-local history would cause the
     * student's undo() calls to diverge from the teacher's state.
     */
    private void recordAction(BoardAction action) {
        if (!teacherMode) return;   // ← student boards never record history
        history.addLast(action);
        if (history.size() > UNDO_LIMIT) history.removeFirst();
        redoStack.clear();
        updateHistoryButtons();
    }

    private void recordStroke(StrokeData stroke) {
        liveStrokes.add(stroke);
        if (teacherMode) recordAction(new BoardAction(BoardAction.Type.STROKE, stroke, null, null));
    }

    public void applyStroke(StrokeData stroke) {
        if (stroke.getPoints().isEmpty()) return;
        // A student may have joined partway through the gesture. Replay the
        // authoritative eraser once, including any segments they missed.
        if (!eraserPreview.isEmpty()) {
            eraserPreview.clear();
            clearStrokeProgress();
            recordStroke(stroke);
            redrawAll();
            return;
        }
        clearStrokeProgress();
        recordStroke(stroke);
        drawStrokeOnly(stroke);
    }

    public void applyStrokeProgress(StrokeData delta) {
        if (delta.getPoints().isEmpty()) return;
        if (delta.isEraser()) {
            eraserPreview.add(delta);
            drawStrokeOnly(delta);
            return;
        }
        penPreview.add(delta);
        paintProgress(delta);
    }

    private void paintProgress(StrokeData delta) {
        Path2D.Double path = new Path2D.Double();
        for (double[] p : delta.getPoints()) previewInk.append(path, p[0], p[1]);
        paintPath(progressGc, path, visibleInk(Color.web(delta.getColorHex())), delta.getStrokeWidth());
    }

    public void clearStrokeProgress() {
        if (!eraserPreview.isEmpty()) {
            eraserPreview.clear();
            redrawAll();
        }
        clearPenPreview();
    }

    private void clearPenPreview() {
        penPreview.clear();
        previewInk = new InkPath();
        progressGc.clearRect(0, 0, getCanvasW(), getCanvasH());
    }

    private static void drawDot(GraphicsContext gc, double[] p, Paint color, double width) {
        gc.setFill(color);
        gc.fillOval(p[0] - width / 2, p[1] - width / 2, width, width);
    }

    private static void paintPath(GraphicsContext gc, Path2D.Double path, Paint color, double width) {
        gc.setStroke(color);
        gc.setLineWidth(width);
        gc.setLineCap(StrokeLineCap.ROUND);
        gc.setLineJoin(StrokeLineJoin.ROUND);
        gc.beginPath();
        double[] p = new double[6];
        for (PathIterator it = path.getPathIterator(null); !it.isDone(); it.next()) {
            switch (it.currentSegment(p)) {
                case PathIterator.SEG_MOVETO -> gc.moveTo(p[0], p[1]);
                case PathIterator.SEG_LINETO -> gc.lineTo(p[0], p[1]);
                case PathIterator.SEG_QUADTO -> gc.quadraticCurveTo(p[0], p[1], p[2], p[3]);
                default -> throw new IllegalArgumentException("Unexpected ink segment");
            }
        }
        gc.stroke();
    }

    private void erase(GraphicsContext gc, List<double[]> points, double width, boolean annotation) {
        double[] first = points.get(0);
        if (!annotation && !isTransparentBackground) {
            if (points.size() == 1) drawDot(gc, first, canvasBgColor, 2 * width);
            else {
                Path2D.Double line = new Path2D.Double();
                line.moveTo(first[0], first[1]);
                for (int i = 1; i < points.size(); i++) line.lineTo(points.get(i)[0], points.get(i)[1]);
                paintPath(gc, line, canvasBgColor, 2 * width);
            }
            return;
        }
        gc.clearRect(first[0] - width, first[1] - width, 2 * width, 2 * width);
        for (int i = 1; i < points.size(); i++) {
            double[] a = points.get(i - 1), b = points.get(i);
            double dx = b[0] - a[0], dy = b[1] - a[1];
            int steps = (int) Math.ceil(Math.max(Math.abs(dx), Math.abs(dy)));
            for (int j = 1; j <= steps; j++) {
                gc.clearRect(a[0] + dx * j / steps - width, a[1] + dy * j / steps - width,
                        2 * width, 2 * width);
            }
        }
    }

    private void drawStrokeOnly(StrokeData stroke) {
        GraphicsContext gc = stroke.isAnnotation() ? annGc : wbGc;
        List<double[]> points = stroke.getPoints();
        if (points.isEmpty()) return;
        double width = stroke.getStrokeWidth();
        if (ERASER.equals(stroke.getColorHex())) {
            erase(gc, points, width, stroke.isAnnotation());
        } else if (points.size() == 1) {
            drawDot(gc, points.get(0), visibleInk(Color.web(stroke.getColorHex())), width);
        } else {
            paintPath(gc, InkPath.curve(points), visibleInk(Color.web(stroke.getColorHex())), width);
        }
    }

    public void clearWhiteboard() { clearLayer(false, true); }

    public void clearAnnotations() { clearLayer(true, true); }

    private void clearLayer(boolean annotations, boolean remember) {
        finishText(true);
        clearStrokeProgress();
        var ids = shapeDataMap.values().stream().filter(s -> s.isAnnotation() == annotations)
                .map(ShapeData::getId).toList();
        // Clearing an empty layer must keep any pending redo.
        if (ids.isEmpty() && liveStrokes.stream().noneMatch(s -> s.isAnnotation() == annotations)) return;
        if (teacherMode && remember) {
            var type = annotations ? BoardAction.Type.CLEAR_ANNOTATIONS : BoardAction.Type.CLEAR_BOARD;
            recordAction(new BoardAction(type, null, null, null, getFullState(), -1));
        }
        liveStrokes.removeIf(s -> s.isAnnotation() == annotations);
        ids.forEach(this::silentRemoveShape);
        redrawAll();
    }

    public FullState undo() {
        finishText(true);
        if (history.isEmpty()) return null;
        BoardAction action = history.removeLast();
        redoStack.addLast(action);
        updateHistoryButtons();
        switch (action.type) {
            case STROKE -> {
                liveStrokes.remove(liveStrokes.size() - 1);
                redrawAll();
            }
            case SHAPE_ADD -> silentRemoveShape(action.shape.getId());
            case SHAPE_UPDATE -> silentUpdateShape(action.oldShape);
            case SHAPE_REMOVE -> {
                List<ShapeData> ordered = new ArrayList<>(shapeDataMap.values());
                ordered.add(action.position, action.shape.copy());
                shapeDataMap.clear();
                for (ShapeData sd : ordered) shapeDataMap.put(sd.getId(), sd);
                Group group = buildGroup(action.shape);
                shapeNodeMap.put(action.shape.getId(), group);
                shapeOverlayPane.getChildren().add(action.position, group);
            }
            case CLEAR_BOARD, CLEAR_ANNOTATIONS -> replaceContents(action.before, false);
        }
        return getFullState();
    }

    public FullState redo() {
        finishText(true);
        if (redoStack.isEmpty()) return null;
        BoardAction action = redoStack.removeLast();
        history.addLast(action);
        updateHistoryButtons();
        switch (action.type) {
            case STROKE -> {
                liveStrokes.add(action.stroke);
                drawStrokeOnly(action.stroke);
            }
            case SHAPE_ADD -> silentAddShape(action.shape);
            case SHAPE_UPDATE -> silentUpdateShape(action.shape);
            case SHAPE_REMOVE -> silentRemoveShape(action.shape.getId());
            case CLEAR_BOARD -> clearLayer(false, false);
            case CLEAR_ANNOTATIONS -> clearLayer(true, false);
        }
        return getFullState();
    }

    private void silentRemoveShape(String id) {
        if (id.equals(selectedShapeId)) { clearHandles(); selectedShapeId = null; }
        Group g = shapeNodeMap.remove(id);
        if (g != null) shapeOverlayPane.getChildren().remove(g);
        shapeDataMap.remove(id);
    }

    private void silentUpdateShape(ShapeData sd) {
        shapeDataMap.put(sd.getId(), sd.copy());
        rebuildNode(sd);
        if (sd.getId().equals(selectedShapeId)) updateHandles();
    }

    private void silentAddShape(ShapeData sd) {
        ShapeData copy = sd.copy();
        shapeDataMap.put(copy.getId(), copy);
        rebuildNode(copy);
    }

    private void redrawAll() {
        if (getCanvasW() == 0 || getCanvasH() == 0) return;
        if (isTransparentBackground) {
            wbGc.clearRect(0, 0, getCanvasW(), getCanvasH());
        } else {
            wbGc.setFill(canvasBgColor);
            wbGc.fillRect(0, 0, getCanvasW(), getCanvasH());
        }
        annGc.clearRect(0, 0, getCanvasW(), getCanvasH());
        annGc.beginPath();
        for (StrokeData stroke : liveStrokes) drawStrokeOnly(stroke);
        for (StrokeData preview : eraserPreview) drawStrokeOnly(preview);
        if (drawMode == DrawMode.ERASER && !currentPoints.isEmpty()) {
            erase(activeGc(), currentPoints, strokeWidth, annotationMode);
        }
    }

    public void setCanvasSize(double w, double h) {
        shapeOverlayPane.setMinSize(w, h);
        shapeOverlayPane.setPrefSize(w, h);
        shapeOverlayPane.setMaxSize(w, h);
        setMinSize(w, h); setPrefSize(w, h); setMaxSize(w, h);
        refreshResolution(true);
    }

    private void refreshResolution(boolean resized) {
        double w = getCanvasW(), h = getCanvasH();
        // Allocate in tiers so resizing a window doesn't reallocate on every pixel.
        double scale = zoomLevel * fitScale;
        double target = scale <= 1 ? 1 : scale <= 1.5 ? 1.5 : scale <= 2 ? 2 : 3;
        // Bound texture use on low-memory desktops.
        target = Math.max(1, Math.min(target, Math.min(3840 / Math.max(w, h), Math.sqrt(8_400_000 / (w * h)))));
        if (!resized && resolution == target) return;
        resolution = target;
        canvasTransform.setX(1 / resolution);
        canvasTransform.setY(1 / resolution);
        for (Canvas layer : List.of(whiteboardCanvas, annotationCanvas, progressOverlayCanvas)) {
            layer.setWidth(Math.ceil(w * resolution));
            layer.setHeight(Math.ceil(h * resolution));
            layer.getGraphicsContext2D().setTransform(resolution, 0, 0, resolution, 0, 0);
        }
        // Reallocating a backing canvas clears the live preview. Restore it
        // without committing a stroke or emitting any additional network events.
        previewInk = new InkPath();
        progressGc.clearRect(0, 0, w, h);
        if (drawMode == DrawMode.FREEHAND && !currentPoints.isEmpty()) {
            drawDot(progressGc, currentPoints.get(0), visibleInk(currentColor), strokeWidth);
            paintProgress(strokeFrom(0));
        }
        for (var delta : penPreview) paintProgress(delta);
        redrawAll();
    }

    // ── Helpers ───────────────────────────────────────────────────────────────
    public double getCanvasW()                 { return getPrefWidth(); }
    public double getCanvasH()                 { return getPrefHeight(); }
    private GraphicsContext activeGc()         { return annotationMode ? annGc : wbGc; }
    // Pure black is the default logical ink. Give it contrast locally on dark paper.
    // The stored and transmitted colors stay unchanged, including on slides.
    private Color visibleInk(Color color) {
        return darkPaper && Color.BLACK.equals(color) ? Color.web("#f1f5ff") : color;
    }

    String textInk(String hex) { return toHex(visibleInk(Color.web(hex))); }

    private static String toHex(Color c) {
        return String.format("#%02X%02X%02X",
                Math.round(c.getRed()*255), Math.round(c.getGreen()*255), Math.round(c.getBlue()*255));
    }

    private static void positionArrow(Group group, ShapeData sd) {
        double length = Math.hypot(sd.getW(), sd.getH());
        group.setVisible(length > 0);
        if (length == 0) return;
        double size = Math.min(length, 14 + sd.getStrokeWidth() * 1.5);
        double x = sd.getX(), y = sd.getY();
        double endX = x + sd.getW(), endY = y + sd.getH();
        Line shaft = (Line) group.getChildren().get(0);
        Polygon head = (Polygon) group.getChildren().get(1);
        shaft.setStartX(x);
        shaft.setStartY(y);
        shaft.setEndX(endX - size * 0.5 * sd.getW() / length);
        shaft.setEndY(endY - size * 0.5 * sd.getH() / length);
        head.getPoints().setAll(computeArrowhead(x, y, endX, endY, size));
    }

    /** Computes the 3 vertices of an arrowhead triangle at the end of line (x1,y1) → (x2,y2). */
    private static Double[] computeArrowhead(double x1, double y1, double x2, double y2, double size) {
        double angle  = Math.atan2(y2 - y1, x2 - x1);
        double spread = Math.toRadians(25);
        double lx = x2 - size * Math.cos(angle - spread);
        double ly = y2 - size * Math.sin(angle - spread);
        double rx = x2 - size * Math.cos(angle + spread);
        double ry = y2 - size * Math.sin(angle + spread);
        return new Double[]{x2, y2, lx, ly, rx, ry};
    }

    public void setAnnotationMode(boolean ann) { this.annotationMode = ann; }
    public void setCurrentColor(Color c)       { this.currentColor = c; }
    public void setStrokeWidth(double w)       { this.strokeWidth = w; }

    public double getZoom() { return zoomLevel; }
    public void setZoom(double level) {
        // Round to 1 decimal place to prevent floating-point drift (e.g. 0.999... or 0.7001...)
        level = Math.round(level * 10.0) / 10.0;
        if (level < 0.5) level = 0.5;
        if (level > 3.0) level = 3.0;
        setFittedZoom(level);
    }

    /** Fit can be fractional and outside the range of the manual zoom buttons. */
    void setFittedZoom(double level) {
        if (zoomLevel == level) return;
        zoomLevel = level;
        updateViewScale();
    }

    void setFitScale(double scale) {
        if (fitScale == scale) return;
        fitScale = scale;
        updateViewScale();
    }

    private void updateViewScale() {
        double scale = zoomLevel * fitScale;
        scaleTransform.setX(scale);
        scaleTransform.setY(scale);
        updateHandles();
        if (editor != null) InlineTextEditor.styleGuide(editor.outline, scale);
        if (drawMode == DrawMode.SHAPE_TEXT && previewNode instanceof Rectangle guide)
            InlineTextEditor.styleGuide(guide, scale);
        refreshResolution(false);
    }

    /** Slide, ink, shapes and handles all inherit the same pivot and transform.
     * The natural slide size depends on the deck, never on the local viewport. */
    void showSlide(Image image) {
        if (image.isError() || image.getWidth() <= 0 || image.getHeight() <= 0) return;
        if (slideImage == null) {
            slideImage = new ImageView();
            slideImage.setMouseTransparent(true);
            slideImage.setSmooth(true);
            slideImage.fitWidthProperty().bind(prefWidthProperty());
            slideImage.fitHeightProperty().bind(prefHeightProperty());
            getChildren().add(0, slideImage);
        }
        double unit = 1280.0 / Math.max(image.getWidth(), image.getHeight());
        slideImage.setImage(image);
        setCanvasSize(image.getWidth() * unit, image.getHeight() * unit);
    }
    
    public void setTransparentBackground(boolean transparent) {
        this.isTransparentBackground = transparent;
        if (transparent) {
            setStyle("-fx-background-color: transparent;");
        } else {
            setStyle("-fx-background-color: " + containerBgStyle + ";");
        }
        redrawAll();
    }

    /**
     * Sets the canvas background color and outer container color for theme switching.
     * Dark theme: canvas=#1a2035, container=#0d1117
     * Light theme: canvas=#ffffff, container=#e0e0e0
     * Triggers a full redraw so existing strokes remain visible.
     */
    public void setCanvasBgColor(Color canvas, String containerHex) {
        boolean dark = !isTransparentBackground && canvas.getBrightness() < .45;
        if (dark != darkPaper) {
            darkPaper = dark;
            for (ShapeData shape : shapeDataMap.values()) {
                if (!Color.BLACK.equals(Color.web(shape.getStrokeHex()))) continue;
                rebuildNode(shape);
                if (editor != null && editor.draft.getId().equals(shape.getId()))
                    shapeNodeMap.get(shape.getId()).setVisible(false);
            }
            if (editor != null) editor.updateInk(this);
        }
        // Tile in board coordinates. Replaying an eraser restores the same dots.
        if (!isTransparentBackground) {
            var tile = new javafx.scene.image.WritableImage(24, 24);
            for (int y = 0; y < 24; y++) for (int x = 0; x < 24; x++)
                tile.getPixelWriter().setColor(x, y, canvas);
            tile.getPixelWriter().setColor(12, 12, canvas.interpolate(Color.web("#8095ba"), .32));
            this.canvasBgColor = new ImagePattern(tile, 0, 0, 24, 24, false);
        } else this.canvasBgColor = canvas;
        this.containerBgStyle = containerHex;
        if (!isTransparentBackground) {
            setStyle("-fx-background-color: " + containerHex + ";");
        }
        redrawAll();
    }
}
