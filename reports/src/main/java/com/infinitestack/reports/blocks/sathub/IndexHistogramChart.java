package com.infinitestack.reports.blocks.sathub;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.util.Locale;

import com.infinitestack.reports.blocks.car.PropertyMapRenderer;

/**
 * Histogram of an index over the valid pixels of an area, as a PNG for the PDF: {@value #BINS} equal
 * bins over the value range of the map, height = share of the pixels. The range is the map's and not
 * the data's, so the histograms of two dates can be compared side by side. Values outside it are
 * counted in the first or last bin. Like the other charts, a host JRE without fonts gets no labels.
 */
class IndexHistogramChart {

    static final int BINS = 40;

    private static final Color BAR = new Color(0x2E7D32);
    private static final Color GRID = new Color(0xE0E0E0);
    private static final Color AXIS = new Color(0x9E9E9E);
    private static final Color TEXT = new Color(0x424242);
    private static final int LEFT = 52;
    private static final int RIGHT = 16;
    private static final int TOP = 14;
    private static final int BOTTOM = 30;

    /** Percent of the valid pixels (NaN skipped) in each bin; all zero without pixels. */
    static double[] shares(float[] values, boolean[] valid, double min, double max) {
        double[] out = new double[BINS];
        int n = 0;
        for (int i = 0; i < values.length; i++) {
            if (!valid[i] || Float.isNaN(values[i])) continue;
            int bin = (int) Math.floor((values[i] - min) / (max - min) * BINS);
            out[Math.max(0, Math.min(BINS - 1, bin))]++;
            n++;
        }
        for (int b = 0; n > 0 && b < BINS; b++) out[b] *= 100.0 / n;
        return out;
    }

    byte[] render(float[] values, boolean[] valid, double min, double max, int width, int height) {
        double[] shares = shares(values, valid, min, max);
        double top = 0;
        for (double s : shares) top = Math.max(top, s);
        double step = IndexSeriesChart.niceStep(Math.max(top, 1) / 4);
        double hi = Math.max(step, Math.ceil(top / step) * step);

        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, width, height);
            int plotW = width - LEFT - RIGHT;
            int plotH = height - TOP - BOTTOM;
            for (double v = 0; v <= hi + step / 2; v += step) {
                int y = TOP + (int) Math.round(plotH * (hi - v) / hi);
                g.setColor(GRID);
                g.drawLine(LEFT, y, LEFT + plotW, y);
                text(g, String.format(Locale.ROOT, step < 1 ? "%.1f%%" : "%.0f%%", v), LEFT - 6, y + 4, false);
            }
            g.setColor(BAR);
            for (int b = 0; b < BINS; b++) {
                int x0 = LEFT + (int) Math.round(plotW * b / (double) BINS);
                int x1 = LEFT + (int) Math.round(plotW * (b + 1) / (double) BINS);
                int h = (int) Math.round(plotH * shares[b] / hi);
                g.fillRect(x0 + 1, TOP + plotH - h, x1 - x0 - 2, h);
            }
            g.setColor(AXIS);
            g.drawLine(LEFT, TOP + plotH, LEFT + plotW, TOP + plotH);
            for (int i = 0; i <= 10; i++) {
                int x = LEFT + (int) Math.round(plotW * i / 10.0);
                g.setColor(AXIS);
                g.drawLine(x, TOP + plotH, x, TOP + plotH + 4);
                text(g, String.format(Locale.ROOT, "%.2f", min + (max - min) * i / 10), x, TOP + plotH + 18, true);
            }
            return PropertyMapRenderer.png(image);
        } finally {
            g.dispose();
        }
    }

    private static void text(Graphics2D g, String text, int x, int y, boolean center) {
        try {
            g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 11));
            int width = g.getFontMetrics().stringWidth(text);
            g.setColor(TEXT);
            g.drawString(text, center ? x - width / 2 : x - width, y);
        } catch (Throwable fontFailure) { // NOSONAR: font errors are Errors (UnsatisfiedLinkError, InternalError)
            // skip the label
        }
    }
}
