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
import java.util.LinkedHashMap;
import javax.imageio.ImageWriteParam;
import javax.imageio.IIOImage;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

public class PptService {

    private static final int TARGET_WIDTH = 1920; // render width in pixels (Full HD)

    public static final int MAX_RENDERABLE_SLIDES = 200;

    // Only the single rendering worker touches POI or the LRU cache.
    private final ExecutorService renderExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "ppt-render");
        t.setDaemon(true);
        return t;
    });
    private Deck deck;
    private volatile boolean closed;
    private volatile SlideData current;
    private File loadedFile;

    private final class Deck implements Closeable {
        final XMLSlideShow show;
        final double scale;
        final int height;
        final int count;
        final Map<Integer, byte[]> cache = new LinkedHashMap<>(8, 0.75f, true) {
            @Override protected boolean removeEldestEntry(Map.Entry<Integer, byte[]> eldest) {
                return size() > 5;
            }
        };

        Deck(XMLSlideShow show) throws IOException {
            this.show = show;
            count = show.getSlides().size();
            if (count == 0) throw new IOException("The selected file contains no slides.");
            if (count > MAX_RENDERABLE_SLIDES) {
                throw new IOException("This presentation has " + count + " slides. Please split it into decks of up to "
                        + MAX_RENDERABLE_SLIDES + " slides.");
            }
            Dimension page = show.getPageSize();
            if (page.width <= 0 || page.height <= 0) throw new IOException("Invalid slide size.");
            scale = TARGET_WIDTH / (double)page.width;
            height = (int)Math.round(page.height * scale);
            if (height < 1 || height > 8192) throw new IOException("Unsupported slide proportions.");
        }

        SlideData page(int index) throws IOException {
            byte[] png = cache.get(index);
            if (png == null) {
                png = renderSlide(show.getSlides().get(index), scale, height);
                cache.put(index, png);
            }
            return new SlideData(png, index, count);
        }

        @Override public void close() throws IOException {
            cache.clear();
            show.close();
        }
    }

    private static void release(Closeable resource) {
        if (resource == null) return;
        try { resource.close(); }
        catch (IOException ex) { System.err.println("Could not close slides: " + ex.getMessage()); }
    }

    /** Render just the first page. A failed replacement keeps the existing deck usable. */
    public void loadAsync(File file, Runnable onSuccess, Consumer<String> onError) {
        renderExecutor.execute(() -> {
            if (closed) return;
            XMLSlideShow candidate = null;
            try {
                try (InputStream input = Files.newInputStream(file.toPath())) {
                    candidate = new XMLSlideShow(input);
                }
                Deck next = new Deck(candidate);
                SlideData first = next.page(0);
                if (closed) return;
                Deck old = deck;
                deck = next;
                candidate = null;
                Platform.runLater(() -> {
                    if (closed) return;
                    loadedFile = file;
                    current = first;
                    onSuccess.run();
                    prefetch(next, first, 1);
                });
                release(old);
            } catch (Exception ex) {
                Platform.runLater(() -> {
                    if (!closed) onError.accept("Failed to load PPTX: " + ex.getMessage());
                });
            } finally {
                release(candidate);
            }
        });
    }

    /** Queue only one page ahead. Skip obsolete work if a different page was requested. */
    private void prefetch(Deck source, SlideData displayed, int step) {
        int index = displayed.getSlideIndex() + step;
        if (closed || index < 0 || index >= source.count) return;
        renderExecutor.execute(() -> {
            if (closed || source != deck || displayed != current) return;
            try { source.page(index); }
            catch (Exception ignored) {
                // Explicit navigation retries this slide and reports any failure then.
            }
        });
    }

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

        // Low compression effort keeps the slide lossless and avoids a disk cache.
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        var writer = ImageIO.getImageWritersByFormatName("png").next();
        try (var out = new MemoryCacheImageOutputStream(bytes)) {
            writer.setOutput(out);
            var options = writer.getDefaultWriteParam();
            options.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            options.setCompressionQuality(0.85f);
            writer.write(null, new IIOImage(img, null, null), options);
        } finally {
            writer.dispose();
            img.flush();
        }
        return bytes.toByteArray();
    }

    public SlideData getCurrentSlideData() { return current; }

    public void navigate(int delta, Consumer<SlideData> ready, Consumer<String> error) {
        SlideData previous = current;
        if (closed || previous == null) return;
        int index = previous.getSlideIndex() + delta;
        if (index < 0 || index >= previous.getTotalSlides()) return;
        renderExecutor.execute(() -> {
            if (closed) return;
            Deck source = deck;
            try {
                SlideData next = source.page(index);
                Platform.runLater(() -> {
                    if (closed || current != previous) return;
                    current = next;
                    ready.accept(next);
                    prefetch(source, next, Integer.signum(delta));
                });
            } catch (Exception ex) {
                Platform.runLater(() -> {
                    if (!closed && current == previous) error.accept("Cannot display slide "
                            + (index + 1) + ". " + ex.getMessage());
                });
            }
        });
    }

    public boolean isLoaded() { return current != null; }
    public int getCurrentIndex() { return current == null ? 0 : current.getSlideIndex(); }
    public int getTotalSlides() { return current == null ? 0 : current.getTotalSlides(); }

    public synchronized void shutdown() {
        if (closed) return;
        closed = true;
        renderExecutor.execute(() -> { release(deck); deck = null; });
        renderExecutor.shutdown();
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
                tb.setLeftInset(4 * xFactor);
                tb.setRightInset(4 * xFactor);
                tb.setTopInset(4 * yFactor);
                tb.setBottomInset(4 * yFactor);
                tb.setText(sd.getText() != null ? sd.getText() : "");
                for (var paragraph : tb.getTextParagraphs()) {
                    for (var run : paragraph.getTextRuns()) {
                        run.setFontColor(color);
                        run.setFontSize(sd.getFontSize() * xFactor);
                    }
                }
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
