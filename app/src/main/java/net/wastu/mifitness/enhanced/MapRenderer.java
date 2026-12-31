package net.wastu.mifitness.enhanced;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.CornerPathEffect;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PathEffect;
import android.graphics.RectF;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Dual-theme (dark/light) 212x420 heading-up / route-up vector-map JPEG renderer styled after
 * Google Maps (parks, water, buildings, thin paths, flat blue-gray roads without outlines,
 * outlined blue active route, muted gray traveled trail, directional turn arrow, and labels).
 */
final class MapRenderer {

    static final class Palette {
        final int land;
        final int landuse;
        final int park;
        final int water;
        final int building;
        final int grid;
        final int path;
        final int service;
        final int minor;
        final int tertiary;
        final int secondary;
        final int primary;
        final int traveledCasing;
        final int routeTraveled;
        final int routeCasing;
        final int routeCore;
        final int turnArrow;
        final int turnHalo;
        final int pin;
        final int pinCasing;
        final int pinDot;
        final int label;
        final int labelHalo;

        Palette(int land, int landuse, int park, int water, int building, int grid,
                int path,
                int service, int minor, int tertiary, int secondary, int primary,
                int traveledCasing, int routeTraveled, int routeCasing, int routeCore,
                int turnArrow, int turnHalo, int pin, int pinCasing, int pinDot,
                int label, int labelHalo) {
            this.land = land;
            this.landuse = landuse;
            this.park = park;
            this.water = water;
            this.building = building;
            this.grid = grid;
            this.path = path;
            this.service = service;
            this.minor = minor;
            this.tertiary = tertiary;
            this.secondary = secondary;
            this.primary = primary;
            this.traveledCasing = traveledCasing;
            this.routeTraveled = routeTraveled;
            this.routeCasing = routeCasing;
            this.routeCore = routeCore;
            this.turnArrow = turnArrow;
            this.turnHalo = turnHalo;
            this.pin = pin;
            this.pinCasing = pinCasing;
            this.pinDot = pinDot;
            this.label = label;
            this.labelHalo = labelHalo;
        }
    }

    static final Palette DARK = new Palette(
            0xFF161C24, 0xFF1A212A, 0xFF17352C, 0xFF0E3350, 0xFF212A35, 0xFF1C232B,
            0xFF2C5548,
            0xFF3A4858, 0xFF435366, 0xFF4B5D72, 0xFF4B5D72, 0xFF566A82,
            0xFF232B34, 0xFF8793A1, 0xFF12489C, 0xFF4DA3FF,
            0xFFFFFFFF, 0xFF0B2F6B, 0xFFEA4335, 0xFF090D11, 0xFFFFFFFF,
            0xFFE8EAED, 0xFF161C24);

    // Land, park, water, building and road colors sampled from Google Maps' light style.
    static final Palette LIGHT = new Palette(
            0xFFF7F6F6, 0xFFF2F2F2, 0xFFCBEFD6, 0xFFA0D7EA, 0xFFE7E8EB, 0xFFE2E5E8,
            0xFF91CAB1,
            0xFFBDC9D5, 0xFFBDC9D5, 0xFFB5C1CF, 0xFFB5C1CF, 0xFFADB9C9,
            0xFF66717E, 0xFF8894A2, 0xFF1558B0, 0xFF4285F4,
            0xFFFFFFFF, 0xFF0D3E8A, 0xFFD93025, 0xFFFFFFFF, 0xFFFFFFFF,
            0xFF3C4043, 0xFFFFFFFF);

    private static final int[] ROAD_MINS = {
            MvtDecoder.ROAD_SERVICE, MvtDecoder.ROAD_MINOR, MvtDecoder.ROAD_TERTIARY,
            MvtDecoder.ROAD_SECONDARY, MvtDecoder.ROAD_PRIMARY
    };
    private static final int[] ROAD_MAXS = {
            MvtDecoder.ROAD_SERVICE, MvtDecoder.ROAD_MINOR, MvtDecoder.ROAD_TERTIARY,
            MvtDecoder.ROAD_SECONDARY, MvtDecoder.ROAD_MOTORWAY
    };
    private static final float[] ROAD_BASE_W = {6.0f, 10.0f, 12.0f, 13.5f, 15.0f};

    private static final int JPEG_QUALITY_HIGH = 34;
    private static final int JPEG_QUALITY_MED = 26;
    private static final int JPEG_QUALITY_LOW = 20;
    private static final int JPEG_SOFT_CAP = 12_000;
    private static final int JPEG_HARD_CAP = 18_000;
    private static final int MAX_LABELS = 3;
    private static final float MAX_LABEL_WIDTH = 152f;
    private static final float LABEL_SIDE_MARGIN = 8f;

    private static final float ARROW_HEAD_LEN = 14f;
    private static final float ARROW_HEAD_HALF_W = 10f;

    private final PathEffect routeCorners = new CornerPathEffect(9f);
    private final MapTileStore tileStore = new MapTileStore();
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelHalo = new Paint(Paint.ANTI_ALIAS_FLAG);

    MapRenderer() {
        fillPaint.setStyle(Paint.Style.FILL);
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);

        labelFill.setTextSize(17f);
        labelFill.setFakeBoldText(true);
        labelFill.setTextAlign(Paint.Align.CENTER);

        labelHalo.setStyle(Paint.Style.STROKE);
        labelHalo.setStrokeWidth(4.0f);
        labelHalo.setStrokeJoin(Paint.Join.ROUND);
        labelHalo.setTextSize(17f);
        labelHalo.setFakeBoldText(true);
        labelHalo.setTextAlign(Paint.Align.CENTER);
    }

    void setCacheDir(File dir) {
        tileStore.setCacheDir(dir);
    }

    static final class RenderResult {
        final byte[] jpeg;
        final boolean hasTiles;

        RenderResult(byte[] jpeg, boolean hasTiles) {
            this.jpeg = jpeg;
            this.hasTiles = hasTiles;
        }
    }

    RenderResult render(AnchorMath.Anchor anchor, double[] flatLatLng,
                        double userLat, double userLng,
                        int visTop, int visBot, boolean light, Runnable onTileReady) {
        Palette pal = light ? LIGHT : DARK;
        Bitmap bmp = Bitmap.createBitmap(AnchorMath.IMG_W, AnchorMath.IMG_H, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        c.drawColor(pal.land);

        float roadScale = roadScaleForMpp(anchor.mpp);
        List<TilePlacement> tiles = loadTilesForViewport(anchor, onTileReady);
        if (tiles.isEmpty()) {
            drawFallbackGrid(c, pal);
        } else {
            drawVectorLayers(c, tiles, pal, roadScale);
        }

        List<RectF> reserved = new ArrayList<>();
        drawRoute(c, anchor, flatLatLng, userLat, userLng, pal, roadScale, reserved);

        if (!tiles.isEmpty()) {
            drawLabels(c, tiles, pal, visTop, visBot, reserved);
        }

        byte[] jpg = compress(bmp, JPEG_QUALITY_HIGH);
        if (jpg.length > JPEG_SOFT_CAP) {
            jpg = compress(bmp, JPEG_QUALITY_MED);
        }
        if (jpg.length > JPEG_HARD_CAP) {
            jpg = compress(bmp, JPEG_QUALITY_LOW);
        }
        bmp.recycle();
        return new RenderResult(jpg, !tiles.isEmpty());
    }

    private List<TilePlacement> loadTilesForViewport(AnchorMath.Anchor a, Runnable onTileReady) {
        int[][] corners = {{0, 0}, {AnchorMath.IMG_W, 0}, {0, AnchorMath.IMG_H}, {AnchorMath.IMG_W, AnchorMath.IMG_H}};
        int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE;
        int minY = Integer.MAX_VALUE, maxY = Integer.MIN_VALUE;
        for (int i = 0; i < 4; i++) {
            AnchorMath.Point ll = AnchorMath.unproject(a, corners[i][0], corners[i][1]);
            int tx = MapTileStore.lonToTileX(ll.y, MapTileStore.ZOOM);
            int ty = MapTileStore.latToTileY(ll.x, MapTileStore.ZOOM);
            if (tx < minX) minX = tx;
            if (tx > maxX) maxX = tx;
            if (ty < minY) minY = ty;
            if (ty > maxY) maxY = ty;
        }
        if ((maxX - minX + 1) * (maxY - minY + 1) > 9) {
            minX = MapTileStore.lonToTileX(a.clng, MapTileStore.ZOOM);
            maxX = minX;
            minY = MapTileStore.latToTileY(a.clat, MapTileStore.ZOOM);
            maxY = minY;
        }

        List<TilePlacement> out = new ArrayList<>();
        for (int ty = minY; ty <= maxY; ty++) {
            for (int tx = minX; tx <= maxX; tx++) {
                MvtDecoder.TileData td = tileStore.getTileFast(MapTileStore.ZOOM, tx, ty, onTileReady);
                if (td == null) continue;
                Matrix mat = buildTileMatrix(a, MapTileStore.ZOOM, tx, ty, td.extent);
                out.add(new TilePlacement(td, mat));
            }
        }
        return out;
    }

    private static Matrix buildTileMatrix(AnchorMath.Anchor a, int z, int tx, int ty, int extent) {
        double lat0 = MapTileStore.tileYToLat(ty, z);
        double lon0 = MapTileStore.tileXToLon(tx, z);
        double lat1 = MapTileStore.tileYToLat(ty + 1, z);
        double lon1 = MapTileStore.tileXToLon(tx + 1, z);
        AnchorMath.Point p00 = AnchorMath.project(a, lat0, lon0);
        AnchorMath.Point p10 = AnchorMath.project(a, lat0, lon1);
        AnchorMath.Point p01 = AnchorMath.project(a, lat1, lon0);
        float[] src = {0f, 0f, extent, 0f, 0f, extent};
        float[] dst = {(float) p00.x, (float) p00.y, (float) p10.x, (float) p10.y, (float) p01.x, (float) p01.y};
        Matrix m = new Matrix();
        m.setPolyToPoly(src, 0, dst, 0, 3);
        return m;
    }

    // Cap zoom scale at 1.25 so route blue stays wider than zoomed-in city streets.
    static float roadScaleForMpp(double mpp) {
        if (mpp <= 0.0) return 1.0f;
        return Math.max(0.70f, Math.min(1.25f, 0.8f / (float) mpp));
    }

    private void drawVectorLayers(Canvas c, List<TilePlacement> tiles, Palette pal, float roadScale) {
        fillPaint.setColor(pal.landuse);
        for (TilePlacement tp : tiles) drawPolys(c, tp.tile.landuse, tp.matrix);

        fillPaint.setColor(pal.park);
        for (TilePlacement tp : tiles) drawPolys(c, tp.tile.parks, tp.matrix);

        fillPaint.setColor(pal.water);
        for (TilePlacement tp : tiles) drawPolys(c, tp.tile.water, tp.matrix);

        strokePaint.setColor(pal.water);
        strokePaint.setStrokeWidth(2.5f * roadScale);
        for (TilePlacement tp : tiles) drawLines(c, tp.tile.waterways, tp.matrix, 0, 99);

        fillPaint.setColor(pal.building);
        for (TilePlacement tp : tiles) drawPolys(c, tp.tile.buildings, tp.matrix);

        strokePaint.setColor(pal.path);
        strokePaint.setStrokeWidth(1.5f);
        for (TilePlacement tp : tiles) {
            drawLines(c, tp.tile.roads, tp.matrix, MvtDecoder.ROAD_PATH, MvtDecoder.ROAD_PATH);
        }

        int[] colors = {pal.service, pal.minor, pal.tertiary, pal.secondary, pal.primary};
        for (int b = 0; b < colors.length; b++) {
            strokePaint.setColor(colors[b]);
            strokePaint.setStrokeWidth(ROAD_BASE_W[b] * roadScale);
            for (TilePlacement tp : tiles) {
                drawLines(c, tp.tile.roads, tp.matrix, ROAD_MINS[b], ROAD_MAXS[b]);
            }
        }
    }

    private void drawPolys(Canvas c, List<MvtDecoder.Feature> feats, Matrix m) {
        if (feats.isEmpty()) return;
        Path p = buildPath(feats, 0, 99, true);
        if (p != null) {
            // Default winding fill: MVT holes wind the other way, and overlapping areas must not cancel out.
            p.transform(m);
            c.drawPath(p, fillPaint);
        }
    }

    private void drawLines(Canvas c, List<MvtDecoder.Feature> feats, Matrix m, int minKind, int maxKind) {
        if (feats.isEmpty()) return;
        Path p = buildPath(feats, minKind, maxKind, false);
        if (p != null) {
            p.transform(m);
            c.drawPath(p, strokePaint);
        }
    }

    private static Path buildPath(List<MvtDecoder.Feature> feats, int minKind, int maxKind, boolean close) {
        Path p = null;
        for (MvtDecoder.Feature f : feats) {
            if (f.kind < minKind || f.kind > maxKind) continue;
            if (p == null) p = new Path();
            int off = 0;
            for (int count : f.parts) {
                if (count < 2) {
                    off += count * 2;
                    continue;
                }
                p.moveTo(f.coords[off], f.coords[off + 1]);
                for (int i = 1; i < count; i++) {
                    p.lineTo(f.coords[off + i * 2], f.coords[off + i * 2 + 1]);
                }
                if (close) p.close();
                off += count * 2;
            }
        }
        return p;
    }

    private void drawFallbackGrid(Canvas c, Palette pal) {
        strokePaint.setColor(pal.grid);
        strokePaint.setStrokeWidth(1f);
        for (int x = 26; x < AnchorMath.IMG_W; x += 40) {
            c.drawLine(x, 0, x, AnchorMath.IMG_H, strokePaint);
        }
        for (int y = 30; y < AnchorMath.IMG_H; y += 60) {
            c.drawLine(0, y, AnchorMath.IMG_W, y, strokePaint);
        }
    }

    private void drawRoute(Canvas c, AnchorMath.Anchor anchor, double[] flat,
                           double userLat, double userLng, Palette pal, float roadScale, List<RectF> reserved) {
        // Reserve puck box even if route is absent.
        reserved.add(new RectF(anchor.rx - 30f, anchor.ry - 30f, anchor.rx + 30f, anchor.ry + 30f));
        if (flat == null || flat.length < 4) return;
        int n = flat.length / 2;
        AnchorMath.Point[] pts = new AnchorMath.Point[n];
        for (int i = 0; i < n; i++) {
            pts[i] = AnchorMath.project(anchor, flat[i * 2], flat[i * 2 + 1]);
        }

        AnchorMath.RouteInfo info = AnchorMath.analyzeRoute(flat, userLat, userLng);
        int splitSeg = info != null ? info.segIdx : 0;
        AnchorMath.Point proj = info != null
                ? AnchorMath.project(anchor, info.projLat, info.projLng)
                : pts[0];

        // Junction vertices often overshoot the road by a few metres; square the corner off first.
        int turnIdx = info != null ? info.nextTurnIdx : -1;
        if (turnIdx > splitSeg && turnIdx < n - 1) {
            int[] idx = {turnIdx};
            pts = squareTurn(pts, splitSeg, idx);
            turnIdx = idx[0];
            n = pts.length;
        }

        float coreW = Math.max(12.0f, 15.0f * roadScale);

        // Muted neutral traveled trail behind the puck (never blue).
        if (splitSeg > 0 || (pts[0].x != proj.x || pts[0].y != proj.y)) {
            Path done = new Path();
            done.moveTo((float) pts[0].x, (float) pts[0].y);
            for (int i = 1; i <= splitSeg && i < n; i++) {
                done.lineTo((float) pts[i].x, (float) pts[i].y);
            }
            done.lineTo((float) proj.x, (float) proj.y);
            float trailW = Math.max(8.0f, coreW - 4.0f);
            strokePaint.setStrokeCap(Paint.Cap.BUTT);
            strokePaint.setColor(pal.traveledCasing);
            strokePaint.setStrokeWidth(trailW + 3.0f);
            c.drawPath(done, strokePaint);
            strokePaint.setColor(pal.routeTraveled);
            strokePaint.setStrokeWidth(trailW);
            c.drawPath(done, strokePaint);
            strokePaint.setStrokeCap(Paint.Cap.ROUND);
        }

        Path active = new Path();
        double rem = 0.0;
        AnchorMath.Point prevPt = proj;
        for (int i = splitSeg + 1; i < n; i++) {
            rem += Math.hypot(pts[i].x - prevPt.x, pts[i].y - prevPt.y);
            prevPt = pts[i];
        }
        boolean drawActive = rem > 10.0;
        if (drawActive) {
            // Start flush at proj: the 56 px white Google Maps disc covers the route start cleanly.
            active.moveTo((float) proj.x, (float) proj.y);
            for (int i = splitSeg + 1; i < n; i++) {
                active.lineTo((float) pts[i].x, (float) pts[i].y);
            }
        }

        AnchorMath.Point rp = proj;
        for (int i = splitSeg + 1; i < n; i++) {
            reserveSegment(rp, pts[i], 12f, reserved);
            rp = pts[i];
        }

        if (drawActive) {
            strokePaint.setStrokeCap(Paint.Cap.BUTT);
            strokePaint.setPathEffect(routeCorners);
            strokePaint.setColor(pal.routeCasing);
            strokePaint.setStrokeWidth(coreW + 4.0f);
            c.drawPath(active, strokePaint);
            strokePaint.setColor(pal.routeCore);
            strokePaint.setStrokeWidth(coreW);
            c.drawPath(active, strokePaint);
            strokePaint.setPathEffect(null);
            strokePaint.setStrokeCap(Paint.Cap.ROUND);
        }

        if (turnIdx > 0 && turnIdx < n - 1) {
            drawTurnArrow(c, pts, turnIdx, pal, reserved);
        }

        AnchorMath.Point last = pts[n - 1];
        if (last.x >= -18 && last.x <= AnchorMath.IMG_W + 18
                && last.y >= -18 && last.y <= AnchorMath.IMG_H + 18) {
            drawDestinationPin(c, (float) last.x, (float) last.y, pal);
            reserved.add(new RectF((float) last.x - 18f, (float) last.y - 34f,
                    (float) last.x + 18f, (float) last.y + 4f));
        }
    }

    private static void reserveSegment(AnchorMath.Point a, AnchorMath.Point b, float pad, List<RectF> reserved) {
        double len = Math.hypot(b.x - a.x, b.y - a.y);
        int steps = Math.max(1, (int) Math.ceil(len / 12.0));
        for (int k = 0; k <= steps; k++) {
            double f = k / (double) steps;
            double x = a.x + (b.x - a.x) * f;
            double y = a.y + (b.y - a.y) * f;
            if (x >= -pad && x <= AnchorMath.IMG_W + pad && y >= -pad && y <= AnchorMath.IMG_H + pad) {
                reserved.add(new RectF((float) x - pad, (float) y - pad, (float) x + pad, (float) y + pad));
            }
        }
    }

    private void drawTurnArrow(Canvas c, AnchorMath.Point[] pts, int turnIdx, Palette pal, List<RectF> reserved) {
        AnchorMath.Point turn = pts[turnIdx];
        if (!inView(turn)) return;
        List<AnchorMath.Point> back = walkPoints(pts, turnIdx, -1, 28f);
        List<AnchorMath.Point> fwd = walkPoints(pts, turnIdx, 1, 40f);
        if (back.size() < 2 || fwd.size() < 2) return;

        AnchorMath.Point tip = fwd.get(fwd.size() - 1);
        List<AnchorMath.Point> shaftFwd = trimTail(fwd, ARROW_HEAD_LEN);
        AnchorMath.Point base = shaftFwd.get(shaftFwd.size() - 1);
        double len = Math.hypot(tip.x - base.x, tip.y - base.y);
        if (len < 1.0) return;
        double ux = (tip.x - base.x) / len;
        double uy = (tip.y - base.y) / len;

        Path arrow = new Path();
        AnchorMath.Point start = back.get(back.size() - 1);
        arrow.moveTo((float) start.x, (float) start.y);
        for (int i = back.size() - 2; i >= 0; i--) {
            arrow.lineTo((float) back.get(i).x, (float) back.get(i).y);
        }
        for (int i = 1; i < shaftFwd.size(); i++) {
            arrow.lineTo((float) shaftFwd.get(i).x, (float) shaftFwd.get(i).y);
        }

        Path head = new Path();
        head.moveTo((float) tip.x, (float) tip.y);
        head.lineTo((float) (base.x - uy * ARROW_HEAD_HALF_W), (float) (base.y + ux * ARROW_HEAD_HALF_W));
        head.lineTo((float) (base.x + uy * ARROW_HEAD_HALF_W), (float) (base.y - ux * ARROW_HEAD_HALF_W));
        head.close();

        strokePaint.setStrokeCap(Paint.Cap.BUTT);
        strokePaint.setPathEffect(routeCorners);
        strokePaint.setColor(pal.turnHalo);
        strokePaint.setStrokeWidth(9.0f);
        c.drawPath(arrow, strokePaint);
        strokePaint.setPathEffect(null);
        strokePaint.setStrokeWidth(3.0f);
        c.drawPath(head, strokePaint);

        strokePaint.setPathEffect(routeCorners);
        strokePaint.setColor(pal.turnArrow);
        strokePaint.setStrokeWidth(6.0f);
        c.drawPath(arrow, strokePaint);
        strokePaint.setPathEffect(null);
        fillPaint.setColor(pal.turnArrow);
        c.drawPath(head, fillPaint);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);

        reserved.add(new RectF((float) turn.x - 20f, (float) turn.y - 20f,
                (float) turn.x + 20f, (float) turn.y + 20f));
    }

    /**
     * Replaces the small vertices around a turn with the point where the incoming and outgoing
     * roads meet. Leaves the route as is for U-turns, roundabouts and curves, where that point
     * is not close to the turn. idx[0] is the turn index, updated to match the returned points.
     */
    static AnchorMath.Point[] squareTurn(AnchorMath.Point[] pts, int splitSeg, int[] idx) {
        int t = idx[0];
        int n = pts.length;
        int in = t - 1;
        while (in > splitSeg && dist(pts[in], pts[t]) < 26.0) in--;
        int out = t + 1;
        while (out < n - 1 && dist(pts[out], pts[t]) < 26.0) out++;
        if (out >= n - 1 || in < 0) return pts;

        AnchorMath.Point a = pts[in];
        AnchorMath.Point b = pts[in + 1];
        AnchorMath.Point p = pts[out];
        AnchorMath.Point q = pts[out + 1];
        double dx = b.x - a.x, dy = b.y - a.y;
        double ex = q.x - p.x, ey = q.y - p.y;
        double cross = dx * ey - dy * ex;
        double lens = Math.hypot(dx, dy) * Math.hypot(ex, ey);
        if (lens < 1.0 || Math.abs(cross) < 0.4 * lens) return pts;
        double k = ((p.x - a.x) * ey - (p.y - a.y) * ex) / cross;
        AnchorMath.Point corner = new AnchorMath.Point(a.x + dx * k, a.y + dy * k);
        if (k <= 0.0 || dist(corner, pts[t]) > 16.0) return pts;

        AnchorMath.Point[] res = new AnchorMath.Point[in + 2 + n - out];
        System.arraycopy(pts, 0, res, 0, in + 1);
        res[in + 1] = corner;
        System.arraycopy(pts, out, res, in + 2, n - out);
        idx[0] = in + 1;
        return res;
    }

    private static double dist(AnchorMath.Point a, AnchorMath.Point b) {
        return Math.hypot(a.x - b.x, a.y - b.y);
    }

    private static List<AnchorMath.Point> walkPoints(AnchorMath.Point[] pts, int startIdx, int dir, float target) {
        List<AnchorMath.Point> out = new ArrayList<>();
        out.add(pts[startIdx]);
        float acc = 0f;
        for (int i = startIdx + dir; i >= 0 && i < pts.length && acc < target; i += dir) {
            AnchorMath.Point last = out.get(out.size() - 1);
            float seg = (float) Math.hypot(pts[i].x - last.x, pts[i].y - last.y);
            if (seg < 0.5f) continue;
            if (acc + seg >= target) {
                float f = (target - acc) / seg;
                out.add(new AnchorMath.Point(last.x + (pts[i].x - last.x) * f, last.y + (pts[i].y - last.y) * f));
                break;
            }
            out.add(pts[i]);
            acc += seg;
        }
        return out;
    }

    private static List<AnchorMath.Point> trimTail(List<AnchorMath.Point> pts, double trim) {
        List<AnchorMath.Point> out = new ArrayList<>(pts);
        double left = trim;
        while (out.size() >= 2 && left > 0.0) {
            int lastIdx = out.size() - 1;
            AnchorMath.Point a = out.get(lastIdx - 1);
            AnchorMath.Point b = out.get(lastIdx);
            double seg = Math.hypot(b.x - a.x, b.y - a.y);
            if (seg <= left) {
                out.remove(lastIdx);
                left -= seg;
            } else {
                double f = (seg - left) / seg;
                out.set(lastIdx, new AnchorMath.Point(a.x + (b.x - a.x) * f, a.y + (b.y - a.y) * f));
                break;
            }
        }
        return out;
    }

    private static boolean inView(AnchorMath.Point p) {
        return p.x >= -14 && p.x <= AnchorMath.IMG_W + 14 && p.y >= -14 && p.y <= AnchorMath.IMG_H + 14;
    }

    private void drawDestinationPin(Canvas c, float x, float y, Palette pal) {
        float s = 1.3f;
        Path pin = new Path();
        pin.moveTo(x, y);
        pin.cubicTo(x - 10f * s, y - 12f * s, x - 11f * s, y - 24f * s, x, y - 24f * s);
        pin.cubicTo(x + 11f * s, y - 24f * s, x + 10f * s, y - 12f * s, x, y);
        pin.close();

        strokePaint.setColor(pal.pinCasing);
        strokePaint.setStrokeWidth(4.0f);
        c.drawPath(pin, strokePaint);
        fillPaint.setColor(pal.pin);
        c.drawPath(pin, fillPaint);
        fillPaint.setColor(pal.pinDot);
        c.drawCircle(x, y - 14.5f * s, 3.6f * s, fillPaint);
    }

    private void drawLabels(Canvas c, List<TilePlacement> tiles, Palette pal,
                            int visTop, int visBot, List<RectF> reserved) {
        int vTop = Math.max(0, visTop);
        int vBot = (visBot > vTop && visBot <= AnchorMath.IMG_H) ? visBot : AnchorMath.IMG_H;
        boolean fullStadium = (vBot - vTop) >= 280;
        float topMin = vTop + 48f;
        float botMax = vBot - 10f;

        labelFill.setColor(pal.label);
        labelHalo.setColor(pal.labelHalo);

        List<LabelCand> cands = new ArrayList<>();
        float[] pt = new float[2];
        double[] fracs = {0.2, 0.35, 0.5, 0.65, 0.8};
        for (TilePlacement tp : tiles) {
            for (MvtDecoder.Feature f : tp.tile.labels) {
                if (f.label == null || f.coords.length < 4) continue;
                String text = cleanLabel(f.label);
                if (text.isEmpty()) continue;
                float textW = labelFill.measureText(text);
                if (textW > MAX_LABEL_WIDTH) continue;
                float halfW = textW * 0.5f + 4f;
                int count = f.coords.length / 2;
                for (double fr : fracs) {
                    int idx = Math.min(count - 1, Math.max(0, (int) Math.round(fr * (count - 1))));
                    pt[0] = f.coords[idx * 2];
                    pt[1] = f.coords[idx * 2 + 1];
                    tp.matrix.mapPoints(pt);
                    if (pt[1] < topMin || pt[1] > botMax) continue;
                    float sideInset = LABEL_SIDE_MARGIN;
                    if (fullStadium) {
                        float screenY = pt[1] - vTop;
                        float dTop = Math.max(0f, AnchorMath.STADIUM_R - Math.max(0f, screenY - 14f));
                        float chordHalf = (float) Math.sqrt(Math.max(0.0, AnchorMath.STADIUM_R * AnchorMath.STADIUM_R - dTop * dTop));
                        sideInset = Math.max(LABEL_SIDE_MARGIN, AnchorMath.STADIUM_R - chordHalf + LABEL_SIDE_MARGIN);
                    }
                    if (pt[0] < halfW + sideInset || pt[0] > AnchorMath.IMG_W - sideInset - halfW) {
                        continue;
                    }
                    cands.add(new LabelCand(text, f.kind, pt[0], pt[1], halfW));
                }
            }
        }
        if (cands.isEmpty()) return;
        Collections.sort(cands, Comparator.comparingInt((LabelCand l) -> l.kind).reversed());

        List<RectF> placed = new ArrayList<>(reserved);
        Set<String> seen = new HashSet<>();
        int drawn = 0;
        for (LabelCand l : cands) {
            if (drawn >= MAX_LABELS) break;
            if (seen.contains(l.text)) continue;
            RectF box = new RectF(l.x - l.halfW, l.y - 16f, l.x + l.halfW, l.y + 5f);
            boolean hit = false;
            for (RectF r : placed) {
                if (RectF.intersects(r, box)) {
                    hit = true;
                    break;
                }
            }
            if (hit) continue;
            seen.add(l.text);
            placed.add(box);
            drawn++;
            c.drawText(l.text, l.x, l.y, labelHalo);
            c.drawText(l.text, l.x, l.y, labelFill);
        }
    }

    static String cleanLabel(String s) {
        if (s == null) return "";
        String r = s.trim().replace("Boulevard", "Blvd");
        r = r.replaceFirst("(?i)^(?:jl\\.?|jalan)\\s+", "").trim();
        return r;
    }

    private static byte[] compress(Bitmap bmp, int quality) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(24_576);
        bmp.compress(Bitmap.CompressFormat.JPEG, quality, out);
        return out.toByteArray();
    }

    private static final class TilePlacement {
        final MvtDecoder.TileData tile;
        final Matrix matrix;

        TilePlacement(MvtDecoder.TileData tile, Matrix matrix) {
            this.tile = tile;
            this.matrix = matrix;
        }
    }

    private static final class LabelCand {
        final String text;
        final int kind;
        final float x;
        final float y;
        final float halfW;

        LabelCand(String text, int kind, float x, float y, float halfW) {
            this.text = text;
            this.kind = kind;
            this.x = x;
            this.y = y;
            this.halfW = halfW;
        }
    }
}
