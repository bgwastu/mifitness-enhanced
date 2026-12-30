package net.wastu.mifitness.enhanced;

/**
 * Pure-Java port of TanDuy274/BandNav's anchor.js math for sparse 212x720 heading-up
 * background maps + dead-reckoned arrow placement inside a 212x400 viewport.
 */
final class AnchorMath {

    static final double M_PER_DEG = 111_320.0;
    static final int IMG_W = 212;
    static final int IMG_H = 720;
    static final int VIEW_H = 360;
    static final int RX0 = 106;
    static final int RY0 = 590;
    static final int ARROW_Y = 232;
    static final int ARROW_X_MIN = 30;
    static final int ARROW_X_MAX = 182;
    static final int NEW_Y_MARGIN = 20;
    static final int X_LIMIT = 60;
    static final double TURN_LIMIT = 35.0;
    static final double DEFAULT_MPP = 1.6;

    private static final double RAD = Math.PI / 180.0;

    private AnchorMath() {
    }

    static final class Anchor {
        final double clat;
        final double clng;
        final int rx;
        final int ry;
        final double brg;
        final double mpp;

        Anchor(double clat, double clng, int rx, int ry, double brg, double mpp) {
            this.clat = clat;
            this.clng = clng;
            this.rx = rx;
            this.ry = ry;
            this.brg = normAngle(brg);
            this.mpp = mpp;
        }
    }

    static final class Point {
        final double x;
        final double y;

        Point(double x, double y) {
            this.x = x;
            this.y = y;
        }
    }

    static double normAngle(double deg) {
        double r = deg % 360.0;
        return r < 0.0 ? r + 360.0 : r;
    }

    static double signedAngle(double deg) {
        double r = normAngle(deg);
        return r > 180.0 ? r - 360.0 : r;
    }

    static double arrowAngle(double anchorBrg, double brg) {
        return normAngle(brg - anchorBrg);
    }

    static Point project(Anchor a, double lat, double lng) {
        double dN = (lat - a.clat) * M_PER_DEG;
        double dE = (lng - a.clng) * M_PER_DEG * Math.cos(a.clat * RAD);
        double b = a.brg * RAD;
        double fwd = dE * Math.sin(b) + dN * Math.cos(b);
        double right = dE * Math.cos(b) - dN * Math.sin(b);
        return new Point(a.rx + right / a.mpp, a.ry - fwd / a.mpp);
    }

    static Point unproject(Anchor a, double px, double py) {
        double right = (px - a.rx) * a.mpp;
        double fwd = (a.ry - py) * a.mpp;
        double b = a.brg * RAD;
        double dE = fwd * Math.sin(b) + right * Math.cos(b);
        double dN = fwd * Math.cos(b) - right * Math.sin(b);
        double lat = a.clat + dN / M_PER_DEG;
        double lng = a.clng + dE / (M_PER_DEG * Math.cos(a.clat * RAD));
        return new Point(lat, lng);
    }

    static double panTopY(double y) {
        return Math.min(Math.max(ARROW_Y - y, VIEW_H - IMG_H), 0.0);
    }

    static String positionReason(double x, double y) {
        if (x < 0 || x > IMG_W || y < ARROW_Y || y > IMG_H) return "stale";
        if (y < ARROW_Y + NEW_Y_MARGIN || Math.abs(x - RX0) > X_LIMIT) return "edge";
        return "";
    }

    static String needNew(double x, double y, double angle) {
        String r = positionReason(x, y);
        if (!r.isEmpty()) return r;
        if (Math.abs(signedAngle(angle)) > TURN_LIMIT) return "turn";
        return "";
    }

    static int snap15(double angle) {
        return ((int) Math.round(normAngle(angle) / 15.0) % 24) * 15;
    }

    static double distanceMeters(double lat1, double lng1, double lat2, double lng2) {
        double dN = (lat2 - lat1) * M_PER_DEG;
        double dE = (lng2 - lng1) * M_PER_DEG * Math.cos(((lat1 + lat2) * 0.5) * RAD);
        return Math.hypot(dN, dE);
    }

    static double bearingDeg(double lat1, double lng1, double lat2, double lng2) {
        double dN = (lat2 - lat1) * M_PER_DEG;
        double dE = (lng2 - lng1) * M_PER_DEG * Math.cos(((lat1 + lat2) * 0.5) * RAD);
        return normAngle(Math.toDegrees(Math.atan2(dE, dN)));
    }
}
