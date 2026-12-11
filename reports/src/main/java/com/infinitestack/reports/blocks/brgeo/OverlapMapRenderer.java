package com.infinitestack.reports.blocks.brgeo;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.List;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.infinitestack.reports.blocks.car.PropertyMapRenderer;
import com.infinitestack.reports.blocks.car.PropertyMapRenderer.Viewport;

/**
 * Draws the layers that cross an area (polygons and lines), the outline of the area and numbered
 * points, as a PNG. Projection, north arrow, scale and PNG come from {@link PropertyMapRenderer};
 * like there, a host JRE without fonts gets the map without the numbers.
 */
class OverlapMapRenderer {

    /** How a layer is drawn: filled polygons, only the outline of the polygons, or lines. */
    enum Style { FILL, OUTLINE, LINE }

    /** GeoJSON geometries drawn in one color and style. */
    record Layer(Color color, Style style, List<String> geometries) {}

    /** A numbered point, the number of the check list of the report. */
    record Mark(int number, double lon, double lat) {}

    static final Color AREA_COLOR = new Color(0x111111);

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int FILL_ALPHA = 115;

    private final PropertyMapRenderer decorations = new PropertyMapRenderer();

    byte[] render(Viewport view, String area, List<Layer> layers, List<Mark> marks) {
        BufferedImage image = new BufferedImage(view.width(), view.height(), BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, view.width(), view.height());
            for (Layer layer : layers) {
                for (String geometry : layer.geometries()) {
                    Path2D path = layer.style() == Style.LINE ? lines(view, geometry) : PropertyMapRenderer.path(view, geometry);
                    if (path == null) continue;
                    Color c = layer.color();
                    if (layer.style() == Style.FILL) {
                        g.setColor(new Color(c.getRed(), c.getGreen(), c.getBlue(), FILL_ALPHA));
                        g.fill(path);
                    }
                    g.setColor(c);
                    g.setStroke(new BasicStroke(layer.style() == Style.FILL ? 1.2f : 2.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                    g.draw(path);
                }
            }
            Path2D outline = PropertyMapRenderer.path(view, area);
            if (outline != null) {
                g.setColor(AREA_COLOR);
                g.setStroke(new BasicStroke(3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.draw(outline);
            }
            for (Mark mark : marks) draw(g, view, mark);
            decorations.drawDecorations(g, view);
            return PropertyMapRenderer.png(image);
        } finally {
            g.dispose();
        }
    }

    private static void draw(Graphics2D g, Viewport view, Mark mark) {
        double x = view.x(mark.lon());
        double y = view.y(mark.lat());
        Ellipse2D circle = new Ellipse2D.Double(x - 11, y - 11, 22, 22);
        g.setColor(Color.WHITE);
        g.fill(circle);
        g.setColor(AREA_COLOR);
        g.setStroke(new BasicStroke(1.6f));
        g.draw(circle);
        try {
            String text = String.valueOf(mark.number());
            g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 13));
            g.drawString(text, (float) (x - g.getFontMetrics().stringWidth(text) / 2.0), (float) y + 5);
        } catch (Throwable fontFailure) { // NOSONAR: font errors are Errors (UnsatisfiedLinkError, InternalError)
            // the circle stays without its number
        }
    }

    /** The lines of a LineString, MultiLineString or collection; null when there is none. */
    static Path2D lines(Viewport view, String geoJson) {
        if (geoJson == null) return null;
        try {
            Path2D path = new Path2D.Double();
            add(view, JSON.readTree(geoJson), path);
            return path.getCurrentPoint() == null ? null : path;
        } catch (IOException e) {
            throw new IllegalArgumentException("invalid GeoJSON: " + e.getMessage(), e);
        }
    }

    private static void add(Viewport view, JsonNode node, Path2D path) {
        switch (node.path("type").asText()) {
            case "LineString" -> addLine(view, node.path("coordinates"), path);
            case "MultiLineString" -> node.path("coordinates").forEach(line -> addLine(view, line, path));
            case "GeometryCollection" -> node.path("geometries").forEach(member -> add(view, member, path));
            default -> { /* points and polygons are not lines */ }
        }
    }

    private static void addLine(Viewport view, JsonNode line, Path2D path) {
        for (int i = 0; i < line.size(); i++) {
            double x = view.x(line.get(i).get(0).asDouble());
            double y = view.y(line.get(i).get(1).asDouble());
            if (i == 0) path.moveTo(x, y); else path.lineTo(x, y);
        }
    }
}
