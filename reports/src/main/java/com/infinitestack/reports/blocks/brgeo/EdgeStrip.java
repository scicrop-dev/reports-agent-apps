package com.infinitestack.reports.blocks.brgeo;

import java.util.List;

/**
 * The strip along the edge of an area, for Oracle: SDO_BUFFER may give an empty geometry there, so the
 * area cannot be shrunk in the database as it is with PostGIS. Lines are sequences of {longitude, latitude}.
 */
final class EdgeStrip {

    private static final double METRES_PER_DEGREE = 111_195;
    /** Precision of the answer, in metres. */
    private static final double MIN_STEP_M = 0.1;

    private EdgeStrip() {}

    /**
     * Whether some part of the lines, which are inside the area, is farther than {@code toleranceM} from
     * its edge. Walking from a point {@code d} metres from the edge, the distance can only pass the
     * tolerance after {@code toleranceM - d} metres, so that is the step.
     */
    static boolean leaves(List<double[][]> inside, List<double[][]> edge, double toleranceM) {
        for (double[][] line : inside) {
            for (int i = 1; i < line.length; i++) {
                double[] a = line[i - 1];
                double[] b = line[i];
                double length = Math.hypot((b[0] - a[0]) * lonScale(a[1]), (b[1] - a[1]) * METRES_PER_DEGREE);
                for (double walked = 0; ; ) {
                    double t = length == 0 ? 0 : walked / length;
                    double d = distance(a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t, edge);
                    if (d > toleranceM) return true;
                    if (walked >= length) break;
                    walked = Math.min(length, walked + Math.max(MIN_STEP_M, toleranceM - d));
                }
            }
        }
        return false;
    }

    /** Metres from a point to the nearest edge, on a plane centred on the point: exact enough for the tens of metres of the strip. */
    private static double distance(double lon, double lat, List<double[][]> edge) {
        double scale = lonScale(lat);
        double best = Double.POSITIVE_INFINITY;
        for (double[][] ring : edge) {
            for (int i = 1; i < ring.length; i++) {
                double ax = (ring[i - 1][0] - lon) * scale;
                double ay = (ring[i - 1][1] - lat) * METRES_PER_DEGREE;
                double dx = (ring[i][0] - ring[i - 1][0]) * scale;
                double dy = (ring[i][1] - ring[i - 1][1]) * METRES_PER_DEGREE;
                double square = dx * dx + dy * dy;
                double t = square == 0 ? 0 : Math.max(0, Math.min(1, -(ax * dx + ay * dy) / square));
                best = Math.min(best, Math.hypot(ax + t * dx, ay + t * dy));
            }
        }
        return best;
    }

    private static double lonScale(double lat) {
        return METRES_PER_DEGREE * Math.cos(Math.toRadians(lat));
    }
}
