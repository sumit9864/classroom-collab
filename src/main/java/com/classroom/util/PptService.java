package com.classroom.util;

import com.classroom.model.ShapeData;
import com.classroom.model.SlideData;
import com.classroom.model.StrokeData;
import org.apache.poi.sl.usermodel.ShapeType;
import org.apache.poi.xslf.usermodel.*;
import org.openxmlformats.schemas.drawingml.x2006.main.CTLineEndProperties;
import org.openxmlformats.schemas.drawingml.x2006.main.STLineEndType;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.geom.AffineTransform;
import java.awt.geom.Area;
import java.nio.file.Files;
import javafx.application.Platform;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.io.*;
import java.lang.ref.SoftReference;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

public class PptService {

    private static final int TARGET_WIDTH = 1920; // render width in pixels (Full HD)

    /**
     * Maximum number of slides this service will render in a single session.
     * At 1920px wide, a heavy slide renders to ~2 MB of PNG bytes; 200 slides = ~400 MB worst case.
     * The SoftReference window (Fix D) lowers actual resident memory, but this hard cap
     * prevents OutOfMemoryError for pathological decks.
     */
    public static final int MAX_RENDERABLE_SLIDES = 200;

    /**
     * Number of slides to keep as strong references around the current index.
     * Window is [currentIndex - WINDOW_HALF, currentIndex + WINDOW_HALF].
     * Slides outside this window are held only via SoftReference and may be
     * reclaimed by the GC under memory pressure.
     */
    private static final int WINDOW_HALF = 1;

    /**
     * SoftReference array — one entry per slide. Slides inside the strong-reference
     * window also have a SoftReference (for uniform lookup), but the GC won't collect
     * them because they are also reachable from {@link #strongWindow}.
     *
     * On GC eviction, re-navigating to that slide triggers a background re-render
     * on the render executor — a 100–500ms delay acceptable under memory pressure.
     */
    @SuppressWarnings("unchecked")
    private SoftReference<byte[]>[] slideRefs;

    /**
     * Strong-reference window: holds byte[] references for slides near the current index.
     * These prevent the GC from collecting the most-needed slides even under memory pressure.
     * Updated on every slide navigation.
     */
    private byte[][] strongWindow;

    private int currentIndex  = 0;
    private int totalSlides   = 0;
    private boolean loaded    = false;
    private File loadedFile   = null;  // reference to the currently loaded .pptx file

    // Rendering metadata — stored for on-demand re-render of evicted slides
    private double renderScale;
    private int renderHeight;

    // Single-threaded executor — all POI rendering runs here, never on FX thread
    private final ExecutorService renderExecutor =
            Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "ppt-render");
                t.setDaemon(true);
                return t;
            });

    /**
     * Loads and renders all slides of the given .pptx file on the background render thread.
     * Calls onSuccess (on FX thread) when all slides are ready, or onError with a message on failure.
     */
    @SuppressWarnings("unchecked")
    public void loadAsync(File file, Runnable onSuccess, Consumer<String> onError) {
        renderExecutor.submit(() -> {
            try (InputStream input = Files.newInputStream(file.toPath());
                 XMLSlideShow pptx = new XMLSlideShow(input)) {

                List<XSLFSlide> slides = pptx.getSlides();
                if (slides.isEmpty()) {
                    javafx.application.Platform.runLater(() ->
                        onError.accept("The selected file contains no slides."));
                    return;
                }

                // Guard: reject decks that exceed the renderable limit before touching heap
                if (slides.size() > MAX_RENDERABLE_SLIDES) {
                    final int count = slides.size();
                    javafx.application.Platform.runLater(() -> onError.accept(
                        "This presentation has " + count + " slides. Maximum supported is "
                        + MAX_RENDERABLE_SLIDES + ". Please split the deck into smaller parts."));
                    return;
                }

                Dimension pgSize = pptx.getPageSize();
                if (pgSize.width <= 0 || pgSize.height <= 0) throw new IOException("Invalid slide size");
                double scale = TARGET_WIDTH / (double) pgSize.width;
                int imgH = (int) Math.round(pgSize.height * scale);
                if (imgH < 1 || imgH > 8192) throw new IOException("Unsupported slide proportions");

                SoftReference<byte[]>[] refs = new SoftReference[slides.size()];

                // Keep the first slide alive even if later rendering triggers GC.
                byte[] first = renderSlide(slides.get(0), scale, imgH);
                refs[0] = new SoftReference<>(first);
                for (int i = 1; i < slides.size(); i++) {
                    if (Thread.currentThread().isInterrupted()) return;
                    refs[i] = new SoftReference<>(renderSlide(slides.get(i), scale, imgH));
                }

                // Publish the whole deck in one FX turn. A failed replacement leaves
                // the existing presentation, its annotations and export source intact.
                Platform.runLater(() -> {
                    slideRefs = refs;
                    totalSlides = refs.length;
                    currentIndex = 0;
                    renderScale = scale;
                    renderHeight = imgH;
                    loaded = true;
                    loadedFile = file;
                    updateStrongWindow();
                    strongWindow[WINDOW_HALF] = first;
                    onSuccess.run();
                });
            } catch (Exception e) {
                String msg = "Failed to load PPTX: " + e.getMessage();
                javafx.application.Platform.runLater(() -> onError.accept(msg));
            }
        });
    }

    /**
     * Renders a single slide to PNG bytes. Used during initial load and for
     * on-demand re-rendering of GC-evicted slides.
     */
    private byte[] renderSlide(XSLFSlide slide, double scale, int imgH) throws IOException {
        BufferedImage img = new BufferedImage(
                TARGET_WIDTH, imgH, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        try {
            // Quality rendering hints
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,
                               RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_RENDERING,
                               RenderingHints.VALUE_RENDER_QUALITY);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                               RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS,
                               RenderingHints.VALUE_FRACTIONALMETRICS_ON);

            // White background — POI does not guarantee background fill
            g.setPaint(Color.WHITE);
            g.fillRect(0, 0, TARGET_WIDTH, imgH);

            // Scale transform and render
            AffineTransform at = AffineTransform.getScaleInstance(scale, scale);
            g.setTransform(at);
            org.apache.poi.sl.draw.DrawFactory.getInstance(g)
                    .getDrawable(slide).draw(g);

        } finally {
            g.dispose();
        }

        // Encode to PNG bytes
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ImageIO.write(img, "PNG", baos);
        return baos.toByteArray();
    }

    /**
     * Updates the strong-reference window around {@link #currentIndex}.
     * Slides at indices [currentIndex - WINDOW_HALF, currentIndex + WINDOW_HALF]
     * are pinned in the {@link #strongWindow} array so the GC cannot collect them.
     * All other slides are reachable only via SoftReference and may be evicted
     * under memory pressure.
     */
    private void updateStrongWindow() {
        int windowSize = WINDOW_HALF * 2 + 1;
        strongWindow = new byte[windowSize][];
        for (int offset = -WINDOW_HALF; offset <= WINDOW_HALF; offset++) {
            int idx = currentIndex + offset;
            if (idx >= 0 && idx < totalSlides) {
                SoftReference<byte[]> ref = slideRefs[idx];
                byte[] bytes = (ref != null) ? ref.get() : null;
                if (bytes != null) {
                    strongWindow[offset + WINDOW_HALF] = bytes;
                }
            }
        }
    }

    public SlideData getCurrentSlideData() {
        if (!loaded) return null;
        return new SlideData(strongWindow[WINDOW_HALF], currentIndex, totalSlides);
    }

    private SlideData select(int index, byte[] png) {
        currentIndex = index;
        slideRefs[index] = new SoftReference<>(png);
        updateStrongWindow();
        strongWindow[WINDOW_HALF] = png;
        return getCurrentSlideData();
    }

    /** A cache miss never blocks JavaFX or advances the index on a failed read. */
    public void navigate(int delta, Consumer<SlideData> ready, Consumer<String> error) {
        int index = currentIndex + delta;
        if (!loaded || index < 0 || index >= totalSlides) return;
        byte[] cached = slideRefs[index].get();
        if (cached != null) {
            ready.accept(select(index, cached));
            return;
        }
        File source = loadedFile;
        double scale = renderScale;
        int height = renderHeight;
        renderExecutor.submit(() -> {
            try (InputStream input = Files.newInputStream(source.toPath());
                 XMLSlideShow deck = new XMLSlideShow(input)) {
                byte[] png = renderSlide(deck.getSlides().get(index), scale, height);
                Platform.runLater(() -> ready.accept(select(index, png)));
            } catch (Exception ex) {
                Platform.runLater(() -> error.accept("Cannot restore slide " + (index + 1) + ". " + ex.getMessage()));
            }
        });
    }

    public boolean isLoaded()      { return loaded; }
    public int getCurrentIndex()   { return currentIndex; }
    public int getTotalSlides()    { return totalSlides; }

    /** Shuts down the render executor. Call when the teacher session ends. */
    public void shutdown() {
        renderExecutor.shutdownNow();
    }

    // ── PPT Export ────────────────────────────────────────────────────────────

    /**
     * Exports the loaded .pptx with per-slide vector markings written as native PPTX shapes.
     * Runs on the render executor (background thread). Calls onSuccess or onError on the FX thread.
     */
    public void exportAllSlidesWithMarkings(
            Map<Integer, List<StrokeData>> strokesPerSlide,
            Map<Integer, List<ShapeData>>  shapesPerSlide,
            double canvasWidth,
            double canvasHeight,
            File outputFile,
            Runnable onSuccess,
            Consumer<String> onError) {

        File source = loadedFile;
        renderExecutor.submit(() -> {
            try (InputStream input = Files.newInputStream(source.toPath());
                 XMLSlideShow pptx = new XMLSlideShow(input)) {
                if (outputFile.equals(source) || (outputFile.exists()
                        && Files.isSameFile(source.toPath(), outputFile.toPath()))) {
                    throw new IOException("Choose a different file to keep the original presentation intact.");
                }

                Dimension pageSize = pptx.getPageSize();

                // POI setAnchor() expects coordinates in POINTS (not EMUs).
                // pageSize is already in points. Convert from canvas pixels to points.
                double xFactor = (double) pageSize.width  / canvasWidth;
                double yFactor = (double) pageSize.height / canvasHeight;

                List<XSLFSlide> slides = pptx.getSlides();

                for (int i = 0; i < slides.size(); i++) {
                    XSLFSlide slide = slides.get(i);
                    List<ShapeData>  shapes  = shapesPerSlide.getOrDefault(i, List.of());
                    List<StrokeData> strokes = strokesPerSlide.getOrDefault(i, List.of());
                    addInk(slide, strokes, false, xFactor, yFactor);
                    addInk(slide, strokes, true, xFactor, yFactor);
                    for (ShapeData sd : shapes) addPoiShape(slide, sd, xFactor, yFactor);
                }

                SharedFiles.save(outputFile.toPath(), pptx::write);

                javafx.application.Platform.runLater(onSuccess);

            } catch (Exception e) {
                String msg = "Export failed: " + e.getMessage();
                javafx.application.Platform.runLater(() -> onError.accept(msg));
            }
        });
    }

    private void addPoiShape(XSLFSlide slide, ShapeData sd,
                              double xFactor, double yFactor) {
        double x = sd.getX() * xFactor, y = sd.getY() * yFactor;
        double w = sd.getW() * xFactor, h = sd.getH() * yFactor;
        Rectangle2D.Double anchor = new Rectangle2D.Double(
                Math.min(x, x + w), Math.min(y, y + h), Math.abs(w), Math.abs(h));
        java.awt.Color color = parseHex(sd.getStrokeHex());

        switch (sd.getType()) {
            case RECT -> {
                XSLFAutoShape shape = slide.createAutoShape();
                shape.setShapeType(ShapeType.RECT);
                shape.setAnchor(anchor);
                shape.setLineColor(color);
                shape.setLineWidth(sd.getStrokeWidth() * xFactor);
                shape.setFillColor(null);
            }
            case ELLIPSE -> {
                XSLFAutoShape shape = slide.createAutoShape();
                shape.setShapeType(ShapeType.ELLIPSE);
                shape.setAnchor(anchor);
                shape.setLineColor(color);
                shape.setLineWidth(sd.getStrokeWidth() * xFactor);
                shape.setFillColor(null);
            }
            case LINE -> {
                XSLFAutoShape line = slide.createAutoShape();
                line.setShapeType(ShapeType.LINE);
                line.setAnchor(anchor);
                line.setFlipHorizontal(w < 0);
                line.setFlipVertical(h < 0);
                line.setLineColor(color);
                line.setLineWidth(sd.getStrokeWidth() * xFactor);
                line.setFillColor(null);
            }
            case ARROW -> {
                XSLFAutoShape arrow = slide.createAutoShape();
                arrow.setShapeType(ShapeType.LINE);
                arrow.setAnchor(anchor);
                arrow.setFlipHorizontal(w < 0);
                arrow.setFlipVertical(h < 0);
                arrow.setLineColor(color);
                arrow.setLineWidth(sd.getStrokeWidth() * xFactor);
                arrow.setFillColor(null);
                // Add arrowhead at the tail end of the line via XML bean
                // (getSpPr() is protected in XSLFSimpleShape, so access through the XML object)
                org.openxmlformats.schemas.presentationml.x2006.main.CTShape ctShape =
                        (org.openxmlformats.schemas.presentationml.x2006.main.CTShape) arrow.getXmlObject();
                var spPr = ctShape.getSpPr();
                var ln = spPr.isSetLn() ? spPr.getLn() : spPr.addNewLn();
                CTLineEndProperties endArrow = ln.addNewTailEnd();
                endArrow.setType(STLineEndType.ARROW);
            }
            case TEXT -> {
                XSLFTextBox tb = slide.createTextBox();
                tb.setAnchor(anchor);
                XSLFTextRun run = tb.setText(sd.getText() != null ? sd.getText() : "");
                run.setFontColor(color);
                run.setFontSize(sd.getFontSize() * xFactor);
            }
        }
    }

    /** Walk backwards so an eraser cuts only earlier ink on the same layer.
     * Ordinary strokes stay editable centre lines. Where an eraser intersects,
     * save the surviving outline as a filled native freeform. */
    private void addInk(XSLFSlide slide, List<StrokeData> strokes, boolean annotations,
                        double xFactor, double yFactor) {
        Area erased = new Area();
        java.util.Deque<Runnable> drawing = new java.util.ArrayDeque<>();
        for (int i = strokes.size() - 1; i >= 0; i--) {
            StrokeData stroke = strokes.get(i);
            List<double[]> points = stroke.getPoints();
            if (stroke.isAnnotation() != annotations || points.isEmpty()) continue;
            boolean eraser = "#00000000".equals(stroke.getColorHex());
            double width = stroke.getStrokeWidth() * xFactor;
            Path2D.Double path = new Path2D.Double();
            if (eraser) {
                path.moveTo(points.get(0)[0] * xFactor, points.get(0)[1] * yFactor);
                for (int j = 1; j < points.size(); j++) {
                    path.lineTo(points.get(j)[0] * xFactor, points.get(j)[1] * yFactor);
                }
                if (points.size() == 1) {
                    erased.add(new Area(new Rectangle2D.Double(points.get(0)[0] * xFactor - width,
                            points.get(0)[1] * yFactor - width, 2 * width, 2 * width)));
                } else {
                    erased.add(new Area(new BasicStroke((float) (2 * width), BasicStroke.CAP_SQUARE,
                            BasicStroke.JOIN_ROUND).createStrokedShape(path)));
                }
                continue;
            }
            Color color = parseHex(stroke.getColorHex());
            if (points.size() == 1) {
                double cx = points.get(0)[0] * xFactor, cy = points.get(0)[1] * yFactor;
                Area dot = new Area(new java.awt.geom.Ellipse2D.Double(cx - width / 2, cy - width / 2, width, width));
                dot.subtract(erased);
                if (!dot.isEmpty()) drawing.addFirst(() -> addOutline(slide, dot, color));
                continue;
            }
            // Build the desktop curve in logical coordinates before flattening for POI.
            path.append(InkPath.curve(points).getPathIterator(
                    AffineTransform.getScaleInstance(xFactor, yFactor), 0.05), false);
            BasicStroke pen = new BasicStroke((float) width, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND);
            if (!erased.isEmpty() && erased.intersects(pen.createStrokedShape(path).getBounds2D())) {
                Area visible = new Area(pen.createStrokedShape(path));
                visible.subtract(erased);
                if (visible.isEmpty()) continue;
                drawing.addFirst(() -> addOutline(slide, visible, color));
            } else {
                drawing.addFirst(() -> {
                    XSLFFreeformShape shape = slide.createFreeform();
                    shape.setPath(path);
                    shape.setLineColor(color);
                    shape.setLineWidth(width);
                    shape.setFillColor(null);
                });
            }
        }
        drawing.forEach(Runnable::run);
    }

    private static void addOutline(XSLFSlide slide, Area area, Color color) {
        Path2D.Double outline = new Path2D.Double();
        outline.append(area.getPathIterator(null, 0.05), false);
        XSLFFreeformShape shape = slide.createFreeform();
        shape.setPath(outline);
        shape.setLineColor(null);
        shape.setFillColor(color);
    }

    private java.awt.Color parseHex(String hex) {
        if (hex == null || hex.isEmpty()) return java.awt.Color.BLACK;
        try {
            return java.awt.Color.decode(hex.startsWith("#") ? hex : "#" + hex);
        } catch (NumberFormatException e) {
            return java.awt.Color.BLACK;
        }
    }
}
