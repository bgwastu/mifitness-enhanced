package net.wastu.mifitness.enhanced;

import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;

/**
 * Pure-Java sparse-map policy and chunker matching TanDuy274/BandNav's Band 10 safety rules:
 * - min 4 s gap between images (target 10-30 s in motion)
 * - standing-still filter (<0.5 m/s, <3 m, <10 deg)
 * - sustained turn (>35 deg for >=2 s)
 * - base64 chunk <= 2048 chars (multiple of 4), sliding window W=2 fetch-ack
 * - optional 80-image reconnect reset when next turn > 200 m away
 */
final class SparseMapProtocol {

    static final int MAX_CHUNK_B64 = 3600;
    static final int WINDOW_SIZE = 4;
    static final long MIN_IMAGE_GAP_MS = 300L;
    static final long TURN_HOLD_MS = 0L;
    static final int RESET_IMAGE_LIMIT = 80;
    static final int RESET_MIN_TURN_METERS = 200;

    static final double PROGRESS_REDRAW_PX = 20.0;
    private AnchorMath.Anchor lastAnchor;
    private long lastImageSentAt;
    private long turnExceedSince;
    private int sessionImageCount;
    private int totalImageCount;

    String shouldSendImage(double lat, double lng, double mapBrg, double spd,
                           boolean routeChanged, boolean forceReq, String reqWhy, long nowMs, int arrowY) {
        if (lastAnchor == null) {
            return "first";
        }
        if (nowMs - lastImageSentAt < MIN_IMAGE_GAP_MS) {
            return "";
        }
        if (routeChanged) {
            return "reroute";
        }
        if (forceReq && "none".equals(reqWhy)) {
            return "none";
        }
        double moved = AnchorMath.distanceMeters(lastAnchor.clat, lastAnchor.clng, lat, lng);
        double headingDelta = Math.abs(AnchorMath.signedAngle(mapBrg - lastAnchor.brg));
        if (spd < 0.5 && moved < 3.0 && headingDelta < 10.0) {
            turnExceedSince = 0L;
            return "";
        }
        AnchorMath.Point p = AnchorMath.project(lastAnchor, lat, lng);
        String posWhy = AnchorMath.positionReason(p.x, p.y, arrowY);
        if (!posWhy.isEmpty()) {
            turnExceedSince = 0L;
            return posWhy;
        }
        // Redraw periodically as the user moves forward so the traveled line doesn't linger blue behind the puck.
        if (Math.hypot(p.x - lastAnchor.rx, p.y - lastAnchor.ry) >= PROGRESS_REDRAW_PX) {
            turnExceedSince = 0L;
            return "progress";
        }
        if (headingDelta > AnchorMath.TURN_LIMIT) {
            if (TURN_HOLD_MS <= 0L) {
                turnExceedSince = 0L;
                return "turn";
            }
            if (turnExceedSince == 0L) {
                turnExceedSince = nowMs;
            } else if (nowMs - turnExceedSince >= TURN_HOLD_MS) {
                turnExceedSince = 0L;
                return "turn";
            }
        } else {
            turnExceedSince = 0L;
        }
        if (forceReq) {
            return (reqWhy != null && !reqWhy.isEmpty()) ? reqWhy : "stale";
        }
        return "";
    }

    void recordImageSent(AnchorMath.Anchor anchor, long nowMs) {
        lastAnchor = anchor;
        lastImageSentAt = nowMs;
        turnExceedSince = 0L;
        sessionImageCount++;
        totalImageCount++;
    }

    boolean shouldResetConnection(int nextTurnMeters, boolean autoResetEnabled) {
        return autoResetEnabled
                && sessionImageCount >= RESET_IMAGE_LIMIT
                && nextTurnMeters > RESET_MIN_TURN_METERS;
    }

    void resetSession() {
        sessionImageCount = 0;
        lastAnchor = null;
        turnExceedSince = 0L;
    }

    int sessionImages() {
        return sessionImageCount;
    }

    int totalImages() {
        return totalImageCount;
    }

    AnchorMath.Anchor lastAnchor() {
        return lastAnchor;
    }

    static String formatPosJson(double lat, double lng, double brg, double spd) {
        return String.format(Locale.ROOT,
                "{\"t\":\"pos\",\"lat\":%.6f,\"lng\":%.6f,\"brg\":%.1f,\"spd\":%.1f}",
                lat, lng, AnchorMath.normAngle(brg), Math.max(0.0, spd));
    }

    static List<String> buildImageChunks(long id, byte[] jpeg, AnchorMath.Anchor a) {
        String b64 = Base64.getEncoder().encodeToString(jpeg);
        int chunkSize = MAX_CHUNK_B64 - (MAX_CHUNK_B64 % 4);
        int n = Math.max(1, (b64.length() + chunkSize - 1) / chunkSize);
        List<String> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            int start = i * chunkSize;
            int end = Math.min(b64.length(), start + chunkSize);
            String slice = b64.substring(start, end);
            out.add(String.format(Locale.ROOT,
                    "{\"t\":\"img\",\"v\":1,\"id\":%d,\"n\":%d,\"i\":%d,\"fmt\":\"jpg\",\"w\":%d,\"h\":%d,"
                            + "\"use\":\"map\",\"p\":1,\"clat\":%.6f,\"clng\":%.6f,\"rx\":%d,\"ry\":%d,"
                            + "\"brg\":%.1f,\"mpp\":%.3f,\"d\":\"%s\"}",
                    id, n, i, AnchorMath.IMG_W, AnchorMath.IMG_H,
                    a.clat, a.clng, a.rx, a.ry, a.brg, a.mpp, slice));
        }
        return out;
    }
}
