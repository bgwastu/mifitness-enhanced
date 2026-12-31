package net.wastu.mifitness.enhanced;

/**
 * Shared geometry, adaptive layout, speed-zoom hysteresis, and polyline projection math
 * for heading-up / route-up 212x720 map strips paired with bandapp/nav/src/common/anchor.js.
 */
final class AnchorMath {

    static final double M_PER_DEG = 111_320.0;
    static final int IMG_W = 212;
    static final int IMG_H = 420;
    static final int DEFAULT_PAGE_H = 520;
    static final int RX0 = 106;
    static final int RY0 = 335;
    static final int NEW_Y_MARGIN = 20;
    static final int X_LIMIT = 60;
    static final double TURN_LIMIT = 15.0;
    static final double DEFAULT_MPP = 0.8;
    static final double[] MPP_STEPS = {0.5, 0.6, 0.8, 1.0, 1.25, 1.6, 2.0, 2.4};
    static final double DEST_CAP_MPP = 1.6;
    static final double DEST_FIT_MAX_M = 400.0;
    static final double DEST_SLICE_TOL_M = 300.0;
    static final int RX_SHIFT_MAX = 24;
    static final int PIN_TOP_SAFE = 67;   // compact clock bottom (26) + margin (8) + pin height (33)
    static final int PIN_BOT_MARGIN = 12;
    static final int STADIUM_R = 106;
    static final int PIN_HALF_W_MARGIN = 20; // pin half width (12) + margin (8)
    static final long ZOOM_OUT_HOLD_MS = 4_000L;
    static final double ZOOM_DEADBAND = 1.18;

    private static final double RAD = Math.PI / 180.0;

    private AnchorMath() {
    }

    static final class View {
        final double mpp;
        final int rx;
        final boolean dest;

        View(double mpp, int rx, boolean dest) {
            this.mpp = mpp;
            this.rx = rx;
            this.dest = dest;
        }
    }

    static final class Layout {
        final int pageH;
        final int dockH;
        final int dockTop;
        final int viewH;
        final int arrowY;
        final boolean compact;

        Layout(int pageH, int dockH, int dockTop, int viewH, int arrowY, boolean compact) {
            this.pageH = pageH;
            this.dockH = dockH;
            this.dockTop = dockTop;
            this.viewH = viewH;
            this.arrowY = arrowY;
            this.compact = compact;
        }
    }

    static Layout layoutFor(int rawPageH) {
        int h = rawPageH > 0 ? Math.max(212, Math.min(620, rawPageH)) : DEFAULT_PAGE_H;
        boolean compact = h < 420;
        int dockH = compact ? 104 : 202;
        int dockTop = Math.max(96, h - dockH);
        int viewH = dockTop;
        int arrowY = (int) Math.round(dockTop * 0.74);
        return new Layout(h, dockH, dockTop, viewH, arrowY, compact);
    }

    /**
     * Picks the tightest quantized zoom step (and optional lateral rx shift within +-40 px)
     * that frames the entire remaining route and destination pin inside the stadium safe area,
     * falling back to speed/turn auto-zoom with deadband and 4 s zoom-out hold.
     */
    static View planView(double[] flat, double lat, double lng, double brg,
                         double zoomSpd, int turnM, int remM, boolean offRoute,
                         double currentMpp, boolean destActive, long sinceZoomChangeMs,
                         int viewH, int arrowY) {
        int minY = Math.min(PIN_TOP_SAFE, Math.max(28, arrowY - 40));
        if (!offRoute && flat != null && flat.length >= 4) {
            RouteInfo ri = analyzeRoute(flat, lat, lng);
            if (ri != null) {
                int n = flat.length / 2;
                double along = remainingRouteMeters(flat, n, ri);
                boolean isRealDest = along <= DEST_FIT_MAX_M && !(remM >= 0 && remM > along + DEST_SLICE_TOL_M);
                if (isRealDest) {
                    double cap = destActive ? DEST_CAP_MPP : Math.min(currentMpp, DEST_CAP_MPP);
                    for (double step : MPP_STEPS) {
                        if (step > cap + 1e-6) break;
                        int rx = fitRx(flat, ri.segIdx + 1, n, lat, lng, brg, step, minY, viewH - PIN_BOT_MARGIN, arrowY);
                        if (rx < 0) continue;
                        if (step < currentMpp - 1e-6
                                && fitRx(flat, ri.segIdx + 1, n, lat, lng, brg, step * 0.9, minY, viewH - PIN_BOT_MARGIN, arrowY) < 0) {
                            continue;
                        }
                        return new View(step, rx, true);
                    }
                }
            }
        }

        // Tight city diameter (0.6-1.0 m/px under 40 km/h); widen past 1.6 only at high/highway speed.
        double raw = Math.max(0.6, Math.min(2.4, 0.4 + 0.055 * Math.max(0.0, zoomSpd)));
        if (offRoute) {
            raw = Math.max(raw, 1.6);
        } else if (turnM >= 0) {
            double forwardPx = Math.max(40.0, arrowY - minY);
            raw = Math.min(raw, Math.max(0.6, (turnM + 10.0) / forwardPx));
        }
        // Avoid blank road strips when the active route lies outside the current zoomed-in viewport.
        if (flat != null && flat.length >= 4 && !hasVisibleRoutePoint(flat, lat, lng, brg, snapMpp(raw), viewH, arrowY)) {
            raw = Math.max(raw, 1.6);
        }
        double nextMpp = currentMpp;
        boolean outRatio = raw / currentMpp >= ZOOM_DEADBAND;
        boolean inRatio = raw / currentMpp <= 1.0 / ZOOM_DEADBAND;
        if (inRatio || (outRatio && sinceZoomChangeMs >= ZOOM_OUT_HOLD_MS)) {
            nextMpp = snapMpp(raw);
        }
        return new View(nextMpp, RX0, false);
    }

    private static boolean hasVisibleRoutePoint(double[] flat, double lat, double lng, double brg,
                                                double mpp, int viewH, int arrowY) {
        Anchor a = new Anchor(lat, lng, RX0, arrowY, brg, mpp);
        int n = flat.length / 2;
        for (int i = 0; i < n; i++) {
            Point p = project(a, flat[i * 2], flat[i * 2 + 1]);
            if (p.x >= 0 && p.x <= IMG_W && p.y >= 0 && p.y <= viewH) return true;
        }
        return false;
    }

    private static double remainingRouteMeters(double[] flat, int n, RouteInfo ri) {
        return ri.remainingMeters;
    }

    private static int fitRx(double[] flat, int startIdx, int n,
                             double lat, double lng, double brg, double mpp,
                             int minY, int maxY, int arrowY) {
        double cosLat = Math.cos(lat * RAD);
        double b = brg * RAD;
        double sinB = Math.sin(b);
        double cosB = Math.cos(b);
        double lo = RX0 - RX_SHIFT_MAX;
        double hi = RX0 + RX_SHIFT_MAX;
        for (int i = startIdx; i < n; i++) {
            double dN = (flat[i * 2] - lat) * M_PER_DEG;
            double dE = (flat[i * 2 + 1] - lng) * M_PER_DEG * cosLat;
            double fwd = dE * sinB + dN * cosB;
            double right = dE * cosB - dN * sinB;
            double y = arrowY - fwd / mpp;
            if (y < minY || y > maxY) return -1;
            double d = Math.max(0.0, STADIUM_R - (y - 17.0));
            double sq = STADIUM_R * STADIUM_R - d * d;
            if (sq <= 0.0) return -1;
            double halfW = Math.sqrt(sq) - PIN_HALF_W_MARGIN;
            if (halfW <= 0.0) return -1;
            lo = Math.max(lo, RX0 - halfW - right / mpp);
            hi = Math.min(hi, RX0 + halfW - right / mpp);
            if (lo > hi) return -1;
        }
        double clamped = Math.max(lo, Math.min(hi, RX0));
        return (int) Math.round(clamped);
    }

    private static double snapMpp(double raw) {
        double best = MPP_STEPS[0];
        double bestRatio = Double.MAX_VALUE;
        for (double s : MPP_STEPS) {
            double r = Math.abs(Math.log(raw / s));
            if (r < bestRatio) {
                bestRatio = r;
                best = s;
            }
        }
        return best;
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

    static final class RouteInfo {
        final int segIdx;
        final double projLat;
        final double projLng;
        final double crossTrackM;
        final double routeBearingDeg;
        final double segBearingDeg;
        final int nextTurnDistM;
        final int nextTurnIdx;
        final double nextTurnAngleDeg;
        final String secondTurnCue;
        final double remainingMeters;

        RouteInfo(int segIdx, double projLat, double projLng, double crossTrackM,
                  double routeBearingDeg, double segBearingDeg, int nextTurnDistM, int nextTurnIdx,
                  double nextTurnAngleDeg, String secondTurnCue, double remainingMeters) {
            this.segIdx = segIdx;
            this.projLat = projLat;
            this.projLng = projLng;
            this.crossTrackM = crossTrackM;
            this.routeBearingDeg = routeBearingDeg;
            this.segBearingDeg = segBearingDeg;
            this.nextTurnDistM = nextTurnDistM;
            this.nextTurnIdx = nextTurnIdx;
            this.nextTurnAngleDeg = nextTurnAngleDeg;
            this.secondTurnCue = secondTurnCue;
            this.remainingMeters = remainingMeters;
        }
    }

    static RouteInfo analyzeRoute(double[] flat, double lat, double lng) {
        if (flat == null || flat.length < 4) return null;
        int n = flat.length / 2;
        double cosLat = Math.cos(lat * RAD);

        int bestSeg = 0;
        double bestDistSq = Double.MAX_VALUE;
        double bestProjLat = flat[0];
        double bestProjLng = flat[1];
        double bestT = 0.0;

        for (int i = 0; i < n - 1; i++) {
            double ax = (flat[i * 2 + 1] - lng) * M_PER_DEG * cosLat;
            double ay = (flat[i * 2] - lat) * M_PER_DEG;
            double bx = (flat[(i + 1) * 2 + 1] - lng) * M_PER_DEG * cosLat;
            double by = (flat[(i + 1) * 2] - lat) * M_PER_DEG;
            double dx = bx - ax;
            double dy = by - ay;
            double lenSq = dx * dx + dy * dy;
            double t = lenSq > 1e-6 ? Math.max(0.0, Math.min(1.0, -(ax * dx + ay * dy) / lenSq)) : 0.0;
            double px = ax + t * dx;
            double py = ay + t * dy;
            double dSq = px * px + py * py;
            if (dSq < bestDistSq) {
                bestDistSq = dSq;
                bestSeg = i;
                bestT = t;
                bestProjLat = flat[i * 2] + t * (flat[(i + 1) * 2] - flat[i * 2]);
                bestProjLng = flat[i * 2 + 1] + t * (flat[(i + 1) * 2 + 1] - flat[i * 2 + 1]);
            }
        }

        double crossTrackM = Math.sqrt(bestDistSq);
        // Look ~30 m ahead along the route for a stable route-up bearing (skip tiny jitter segments).
        double targetLat = flat[(bestSeg + 1) * 2];
        double targetLng = flat[(bestSeg + 1) * 2 + 1];
        double look = distanceMeters(bestProjLat, bestProjLng, targetLat, targetLng);
        int li = bestSeg + 1;
        while (look < 30.0 && li < n - 1) {
            double segL = distanceMeters(flat[li * 2], flat[li * 2 + 1], flat[(li + 1) * 2], flat[(li + 1) * 2 + 1]);
            look += segL;
            li++;
            targetLat = flat[li * 2];
            targetLng = flat[li * 2 + 1];
        }
        double routeBrg = bearingDeg(bestProjLat, bestProjLng, targetLat, targetLng);
        double curSegLen = distanceMeters(
                flat[bestSeg * 2], flat[bestSeg * 2 + 1],
                flat[(bestSeg + 1) * 2], flat[(bestSeg + 1) * 2 + 1]);
        double segBrg = curSegLen >= 5.0
                ? bearingDeg(flat[bestSeg * 2], flat[bestSeg * 2 + 1],
                        flat[(bestSeg + 1) * 2], flat[(bestSeg + 1) * 2 + 1])
                : routeBrg;

        // Scan forward from projected point for upcoming turn + optional second "then" turn (25..80 m after).
        int nextTurnIdx = -1;
        int nextTurnDistM = -1;
        double nextTurnAngle = 0.0;
        String secondCue = "";

        double distSoFar = distanceMeters(bestProjLat, bestProjLng, flat[(bestSeg + 1) * 2], flat[(bestSeg + 1) * 2 + 1]);
        double distFromFirst = 0.0;
        for (int i = bestSeg + 1; i < n - 1; i++) {
            double prevLat = flat[(i - 1) * 2], prevLng = flat[(i - 1) * 2 + 1];
            double curLat = flat[i * 2], curLng = flat[i * 2 + 1];
            double nxtLat = flat[(i + 1) * 2], nxtLng = flat[(i + 1) * 2 + 1];
            double segIn = distanceMeters(prevLat, prevLng, curLat, curLng);
            double segOut = distanceMeters(curLat, curLng, nxtLat, nxtLng);
            if (segIn >= 5.0 && segOut >= 5.0) {
                double localAng = signedAngle(bearingDeg(curLat, curLng, nxtLat, nxtLng) - bearingDeg(prevLat, prevLng, curLat, curLng));
                if (Math.abs(localAng) >= 28.0) {
                    if (nextTurnIdx < 0) {
                        // Measure across the junction so a tiny clockwise roundabout entry swerve doesn't flip right to left.
                        double macroAng = macroTurnAngle(flat, n, i, 25.0, 35.0);
                        if (Math.abs(macroAng) >= 28.0) {
                            nextTurnIdx = i;
                            nextTurnDistM = (int) Math.round(distSoFar);
                            nextTurnAngle = macroAng;
                            distFromFirst = 0.0;
                        }
                    } else if (distFromFirst > 25.0 && distFromFirst <= 80.0) {
                        double secondAng = macroTurnAngle(flat, n, i, 15.0, 25.0);
                        if (Math.abs(secondAng) >= 35.0) {
                            secondCue = cueForTurnAngle(secondAng);
                            break;
                        }
                    }
                }
            }
            if (nextTurnIdx >= 0) {
                distFromFirst += segOut;
                if (distFromFirst > 80.0) break;
            } else {
                distSoFar += segOut;
                if (distSoFar > 5_000.0) break;
            }
        }
        double remMeters = distanceMeters(bestProjLat, bestProjLng, flat[(bestSeg + 1) * 2], flat[(bestSeg + 1) * 2 + 1]);
        for (int i = bestSeg + 1; i < n - 1; i++) {
            remMeters += distanceMeters(flat[i * 2], flat[i * 2 + 1], flat[(i + 1) * 2], flat[(i + 1) * 2 + 1]);
        }
        return new RouteInfo(bestSeg, bestProjLat, bestProjLng, crossTrackM,
                routeBrg, segBrg, nextTurnDistM, nextTurnIdx, nextTurnAngle, secondCue, remMeters);
    }

    static double macroTurnAngle(double[] flat, int n, int idx, double backM, double fwdM) {
        double curLat = flat[idx * 2], curLng = flat[idx * 2 + 1];
        double back = 0.0;
        int bi = idx;
        while (bi > 0 && back < backM) {
            back += distanceMeters(flat[bi * 2], flat[bi * 2 + 1], flat[(bi - 1) * 2], flat[(bi - 1) * 2 + 1]);
            bi--;
        }
        double fwd = 0.0;
        int fi = idx;
        while (fi < n - 1 && fwd < fwdM) {
            fwd += distanceMeters(flat[fi * 2], flat[fi * 2 + 1], flat[(fi + 1) * 2], flat[(fi + 1) * 2 + 1]);
            fi++;
        }
        double inBrg = bearingDeg(flat[bi * 2], flat[bi * 2 + 1], curLat, curLng);
        double outBrg = bearingDeg(curLat, curLng, flat[fi * 2], flat[fi * 2 + 1]);
        return signedAngle(outBrg - inBrg);
    }

    static String cueForTurnAngle(double signedDeg) {
        double abs = Math.abs(signedDeg);
        boolean right = signedDeg > 0;
        if (abs >= 145.0) return "u";
        if (abs >= 115.0) return right ? "hr" : "hl";
        if (abs >= 55.0) return right ? "r" : "l";
        return right ? "sr" : "sl";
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

    static double panTopY(double y, int viewH, int arrowY) {
        return Math.min(Math.max(arrowY - y, viewH - IMG_H), 0.0);
    }

    static String positionReason(double x, double y, int arrowY) {
        if (x < 0 || x > IMG_W || y < arrowY || y > IMG_H) return "stale";
        if (y < arrowY + NEW_Y_MARGIN || Math.abs(x - RX0) > X_LIMIT) return "edge";
        return "";
    }

    static String needNew(double x, double y, double angle, int arrowY) {
        String r = positionReason(x, y, arrowY);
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
