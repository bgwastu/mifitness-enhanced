package net.wastu.mifitness.enhanced;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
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
 * Pure OLED black 212x720 heading-up / route-up vector-map JPEG renderer.
 * Drops buildings/landuse/paths so the blue active route, directional white turn arrow,
 * red destination pin, and bezel-safe street labels read clearly at a glance.
 */
final class MapRenderer {

    private static final int BG_COLOR = Color.parseColor("#000000");
    private static final int PARK_COLOR = Color.parseColor("#141414");
    private static final int WATER_COLOR = Color.parseColor("#0c1a24");
    private static final int GRID_COLOR = Color.parseColor("#161616");

    private static final int ROAD_SERVICE_COLOR = Color.parseColor("#484848");
    private static final int ROAD_MINOR_COLOR = Color.parseColor("#686868");
    private static final int ROAD_TERTIARY_COLOR = Color.parseColor("#828282");
    private static final int ROAD_SECONDARY_COLOR = Color.parseColor("#9c9c9c");
    private static final int ROAD_PRIMARY_COLOR = Color.parseColor("#b5b5b5");

    private static final int ROUTE_CASING = Color.parseColor("#000000");
    private static final int ROUTE_CORE = Color.parseColor("#4da3ff");
    private static final int ROUTE_TRAVELED = Color.parseColor("#333333");
    private static final int TURN_ARROW_COLOR = Color.parseColor("#f5f7fa");
    private static final int DEST_PIN_COLOR = Color.parseColor("#ea4335");
    private static final int DEST_PIN_DARK = Color.parseColor("#8e1111");

    private static final int JPEG_QUALITY_HIGH = 34;
    private static final int JPEG_QUALITY_MED = 26;
    private static final int JPEG_QUALITY_LOW = 20;
    private static final int JPEG_SOFT_CAP = 12_000;
    private static final int JPEG_HARD_CAP = 18_000;
    private static final int MAX_LABELS = 6;
    private static final float MAX_LABEL_WIDTH = 140f;
    private static final float LABEL_SIDE_MARGIN = 20f;
    private static final float LABEL_TOP_MIN = 44f;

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

        labelFill.setColor(Color.parseColor("#d1d5db"));
        labelFill.setTextSize(15f);
        labelFill.setFakeBoldText(true);
        labelFill.setTextAlign(Paint.Align.CENTER);

        labelHalo.setColor(Color.parseColor("#000000"));
        labelHalo.setStyle(Paint.Style.STROKE);
        labelHalo.setStrokeWidth(4.0f);
        labelHalo.setTextSize(15f);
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
                        double userLat, double userLng, Runnable onTileReady) {
        Bitmap bmp = Bitmap.createBitmap(AnchorMath.IMG_W, AnchorMath.IMG_H, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        c.drawColor(BG_COLOR);

        float roadScale = roadScaleForMpp(anchor.mpp);
        List<TilePlacement> tiles = loadTilesForViewport(anchor, onTileReady);
        if (tiles.isEmpty()) {
            drawFallbackGrid(c);
        } else {
            drawVectorLayers(c, tiles, roadScale);
        }

        List<RectF> reserved = new ArrayList<>();
        drawRoute(c, anchor, flatLatLng, userLat, userLng, roadScale, reserved);

        if (!tiles.isEmpty()) {
            drawLabels(c, tiles, reserved);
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
        // Up to 9 tiles (3x3) so 2.4 m/px highway zoom does not leave blank edges.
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

    // Scale widths by zoom so city streets read thick at 0.5-0.8 m/px without crowding dense tiles at 1.6-2.4.
    private static float roadScaleForMpp(double mpp) {
        if (mpp <= 0.0) return 1.0f;
        return Math.max(0.70f, Math.min(1.45f, 0.8f / (float) mpp));
    }

    private void drawVectorLayers(Canvas c, List<TilePlacement> tiles, float roadScale) {
        fillPaint.setColor(PARK_COLOR);
        for (TilePlacement tp : tiles) drawPolys(c, tp.tile.parks, tp.matrix);

        fillPaint.setColor(WATER_COLOR);
        for (TilePlacement tp : tiles) drawPolys(c, tp.tile.water, tp.matrix);

        strokePaint.setColor(WATER_COLOR);
        strokePaint.setStrokeWidth(2.0f);
        for (TilePlacement tp : tiles) drawLines(c, tp.tile.waterways, tp.matrix, 0);

        drawRoadBand(c, tiles, MvtDecoder.ROAD_SERVICE, MvtDecoder.ROAD_SERVICE, ROAD_SERVICE_COLOR, 5.5f * roadScale);
        drawRoadBand(c, tiles, MvtDecoder.ROAD_MINOR, MvtDecoder.ROAD_MINOR, ROAD_MINOR_COLOR, 10.0f * roadScale);
        drawRoadBand(c, tiles, MvtDecoder.ROAD_TERTIARY, MvtDecoder.ROAD_TERTIARY, ROAD_TERTIARY_COLOR, 13.0f * roadScale);
        drawRoadBand(c, tiles, MvtDecoder.ROAD_SECONDARY, MvtDecoder.ROAD_SECONDARY, ROAD_SECONDARY_COLOR, 15.5f * roadScale);
        drawRoadBand(c, tiles, MvtDecoder.ROAD_PRIMARY, MvtDecoder.ROAD_MOTORWAY, ROAD_PRIMARY_COLOR, 17.5f * roadScale);
    }

    private void drawRoadBand(Canvas c, List<TilePlacement> tiles,
                              int minKind, int maxKind, int color, float width) {
        strokePaint.setColor(color);
        strokePaint.setStrokeWidth(width);
        for (TilePlacement tp : tiles) {
            Path p = buildPath(tp.tile.roads, minKind, maxKind, false);
            if (p != null) {
                p.transform(tp.matrix);
                c.drawPath(p, strokePaint);
            }
        }
    }

    private void drawPolys(Canvas c, List<MvtDecoder.Feature> feats, Matrix m) {
        if (feats.isEmpty()) return;
        Path p = buildPath(feats, 0, 99, true);
        if (p != null) {
            p.setFillType(Path.FillType.EVEN_ODD);
            p.transform(m);
            c.drawPath(p, fillPaint);
        }
    }

    private void drawLines(Canvas c, List<MvtDecoder.Feature> feats, Matrix m, int minKind) {
        if (feats.isEmpty()) return;
        Path p = buildPath(feats, minKind, 99, false);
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

    private void drawFallbackGrid(Canvas c) {
        strokePaint.setColor(GRID_COLOR);
        strokePaint.setStrokeWidth(1f);
        for (int x = 26; x < AnchorMath.IMG_W; x += 40) {
            c.drawLine(x, 0, x, AnchorMath.IMG_H, strokePaint);
        }
        for (int y = 30; y < AnchorMath.IMG_H; y += 60) {
            c.drawLine(0, y, AnchorMath.IMG_W, y, strokePaint);
        }
    }

    private void drawRoute(Canvas c, AnchorMath.Anchor anchor, double[] flat,
                           double userLat, double userLng, float roadScale, List<RectF> reserved) {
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

        // Traveled tail behind projected point in muted neutral gray.
        if (splitSeg > 0 || (pts[0].x != proj.x || pts[0].y != proj.y)) {
            Path done = new Path();
            done.moveTo((float) pts[0].x, (float) pts[0].y);
            for (int i = 1; i <= splitSeg && i < n; i++) {
                done.lineTo((float) pts[i].x, (float) pts[i].y);
            }
            done.lineTo((float) proj.x, (float) proj.y);
            strokePaint.setColor(ROUTE_TRAVELED);
            strokePaint.setStrokeWidth(Math.max(5.0f, 7.0f * roadScale));
            c.drawPath(done, strokePaint);
        }

        // Active upcoming route: start 6 px ahead with BUTT cap; drop tiny stub under 10 px so blue never shows in the chevron.
        Path active = new Path();
        double rem = 0.0;
        AnchorMath.Point prevPt = proj;
        for (int i = splitSeg + 1; i < n; i++) {
            rem += Math.hypot(pts[i].x - prevPt.x, pts[i].y - prevPt.y);
            prevPt = pts[i];
        }
        boolean drawActive = rem > 10.0;
        if (drawActive) {
            double skip = 6.0;
            boolean started = false;
            prevPt = proj;
            for (int i = splitSeg + 1; i < n; i++) {
                double seg = Math.hypot(pts[i].x - prevPt.x, pts[i].y - prevPt.y);
                if (!started) {
                    if (skip <= seg && seg > 1e-6) {
                        double f = skip / seg;
                        active.moveTo((float) (prevPt.x + (pts[i].x - prevPt.x) * f),
                                (float) (prevPt.y + (pts[i].y - prevPt.y) * f));
                        active.lineTo((float) pts[i].x, (float) pts[i].y);
                        started = true;
                    } else {
                        skip -= seg;
                    }
                } else {
                    active.lineTo((float) pts[i].x, (float) pts[i].y);
                }
                prevPt = pts[i];
            }
            if (!started) drawActive = false;
        }
        for (int i = splitSeg + 1; i < n; i++) {
            if (inView(pts[i])) {
                reserved.add(new RectF((float) pts[i].x - 10f, (float) pts[i].y - 10f,
                        (float) pts[i].x + 10f, (float) pts[i].y + 10f));
            }
        }
        if (drawActive) {
            strokePaint.setStrokeCap(Paint.Cap.BUTT);
            strokePaint.setColor(ROUTE_CASING);
            strokePaint.setStrokeWidth(16.0f);
            c.drawPath(active, strokePaint);
            strokePaint.setColor(ROUTE_CORE);
            strokePaint.setStrokeWidth(12.0f);
            c.drawPath(active, strokePaint);
            strokePaint.setStrokeCap(Paint.Cap.ROUND);
        }

        // Directional white turn arrow along the route at the upcoming turn.
        if (info != null && info.nextTurnIdx > 0 && info.nextTurnIdx < n - 1) {
            drawTurnArrow(c, pts, info.nextTurnIdx, reserved);
        }

        // Destination red teardrop pin scaled 1.3x.
        AnchorMath.Point last = pts[n - 1];
        if (last.x >= -18 && last.x <= AnchorMath.IMG_W + 18
                && last.y >= -18 && last.y <= AnchorMath.IMG_H + 18) {
            drawDestinationPin(c, (float) last.x, (float) last.y);
            reserved.add(new RectF((float) last.x - 18f, (float) last.y - 34f,
                    (float) last.x + 18f, (float) last.y + 4f));
        }
    }

    private void drawTurnArrow(Canvas c, AnchorMath.Point[] pts, int turnIdx, List<RectF> reserved) {
        AnchorMath.Point turn = pts[turnIdx];
        if (!inView(turn)) return;
        float preTarget = 28f;
        float postTarget = 28f;

        List<AnchorMath.Point> back = new ArrayList<>();
        back.add(turn);
        float acc = 0f;
        for (int i = turnIdx - 1; i >= 0 && acc < preTarget; i--) {
            float seg = (float) Math.hypot(back.get(back.size() - 1).x - pts[i].x,
                    back.get(back.size() - 1).y - pts[i].y);
            if (seg < 0.5f) continue;
            if (acc + seg >= preTarget) {
                float f = (preTarget - acc) / seg;
                back.add(new AnchorMath.Point(
                        back.get(back.size() - 1).x + (pts[i].x - back.get(back.size() - 1).x) * f,
                        back.get(back.size() - 1).y + (pts[i].y - back.get(back.size() - 1).y) * f));
                break;
            }
            back.add(pts[i]);
            acc += seg;
        }

        List<AnchorMath.Point> fwd = new ArrayList<>();
        fwd.add(turn);
        acc = 0f;
        for (int i = turnIdx + 1; i < pts.length && acc < postTarget; i++) {
            float seg = (float) Math.hypot(pts[i].x - fwd.get(fwd.size() - 1).x,
                    pts[i].y - fwd.get(fwd.size() - 1).y);
            if (seg < 0.5f) continue;
            if (acc + seg >= postTarget) {
                float f = (postTarget - acc) / seg;
                fwd.add(new AnchorMath.Point(
                        fwd.get(fwd.size() - 1).x + (pts[i].x - fwd.get(fwd.size() - 1).x) * f,
                        fwd.get(fwd.size() - 1).y + (pts[i].y - fwd.get(fwd.size() - 1).y) * f));
                break;
            }
            fwd.add(pts[i]);
            acc += seg;
        }

        if (back.size() < 2 || fwd.size() < 2) return;
        Path arrow = new Path();
        AnchorMath.Point start = back.get(back.size() - 1);
        arrow.moveTo((float) start.x, (float) start.y);
        for (int i = back.size() - 2; i >= 0; i--) {
            arrow.lineTo((float) back.get(i).x, (float) back.get(i).y);
        }
        for (int i = 1; i < fwd.size(); i++) {
            arrow.lineTo((float) fwd.get(i).x, (float) fwd.get(i).y);
        }

        AnchorMath.Point tip = fwd.get(fwd.size() - 1);
        AnchorMath.Point prev = fwd.get(fwd.size() - 2);
        double ang = Math.atan2(tip.y - prev.y, tip.x - prev.x);
        float headLen = 12f;
        double a1 = ang + Math.PI * 0.78;
        double a2 = ang - Math.PI * 0.78;
        Path head = new Path();
        head.moveTo((float) tip.x, (float) tip.y);
        head.lineTo((float) (tip.x + Math.cos(a1) * headLen), (float) (tip.y + Math.sin(a1) * headLen));
        head.lineTo((float) (tip.x + Math.cos(a2) * headLen), (float) (tip.y + Math.sin(a2) * headLen));
        head.close();

        strokePaint.setColor(ROUTE_CASING);
        strokePaint.setStrokeWidth(8.5f);
        c.drawPath(arrow, strokePaint);
        c.drawPath(head, strokePaint);

        strokePaint.setColor(TURN_ARROW_COLOR);
        strokePaint.setStrokeWidth(5.0f);
        c.drawPath(arrow, strokePaint);
        fillPaint.setColor(TURN_ARROW_COLOR);
        c.drawPath(head, fillPaint);

        reserved.add(new RectF((float) turn.x - 16f, (float) turn.y - 16f,
                (float) turn.x + 16f, (float) turn.y + 16f));
    }

    private static boolean inView(AnchorMath.Point p) {
        return p.x >= -14 && p.x <= AnchorMath.IMG_W + 14 && p.y >= -14 && p.y <= AnchorMath.IMG_H + 14;
    }

    private void drawDestinationPin(Canvas c, float x, float y) {
        float s = 1.3f;
        Path pin = new Path();
        pin.moveTo(x, y);
        pin.cubicTo(x - 10f * s, y - 12f * s, x - 11f * s, y - 24f * s, x, y - 24f * s);
        pin.cubicTo(x + 11f * s, y - 24f * s, x + 10f * s, y - 12f * s, x, y);
        pin.close();

        strokePaint.setColor(ROUTE_CASING);
        strokePaint.setStrokeWidth(3.6f);
        c.drawPath(pin, strokePaint);
        fillPaint.setColor(DEST_PIN_COLOR);
        c.drawPath(pin, fillPaint);
        fillPaint.setColor(DEST_PIN_DARK);
        c.drawCircle(x, y - 14.5f * s, 3.6f * s, fillPaint);
    }

    private void drawLabels(Canvas c, List<TilePlacement> tiles, List<RectF> reserved) {
        List<LabelCand> cands = new ArrayList<>();
        float[] pt = new float[2];
        double[] fracs = {0.25, 0.4, 0.5, 0.6, 0.75};
        for (TilePlacement tp : tiles) {
            for (MvtDecoder.Feature f : tp.tile.labels) {
                if (f.label == null || f.coords.length < 4) continue;
                String text = shorten(f.label);
                float textW = labelFill.measureText(text);
                if (textW > MAX_LABEL_WIDTH) continue;
                float halfW = textW * 0.5f + 4f;
                int count = f.coords.length / 2;
                for (double fr : fracs) {
                    int idx = Math.min(count - 1, Math.max(0, (int) Math.round(fr * (count - 1))));
                    pt[0] = f.coords[idx * 2];
                    pt[1] = f.coords[idx * 2 + 1];
                    tp.matrix.mapPoints(pt);
                    if (pt[0] < halfW + LABEL_SIDE_MARGIN || pt[0] > AnchorMath.IMG_W - LABEL_SIDE_MARGIN - halfW) {
                        continue;
                    }
                    if (pt[1] < LABEL_TOP_MIN || pt[1] > AnchorMath.IMG_H - 24f) {
                        continue;
                    }
                    cands.add(new LabelCand(text, f.kind, pt[0], pt[1], halfW));
                    break;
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
            RectF box = new RectF(l.x - l.halfW, l.y - 15f, l.x + l.halfW, l.y + 5f);
            boolean hit = false;
            for (RectF r : placed) {
                if (RectF.intersects(r, box)) {
                    hit = true;
                    break;
                }
            }
            if (hit) continue;
            // Record seen only after placement succeeds so blocked duplicates don't hide better spots.
            seen.add(l.text);
            placed.add(box);
            drawn++;
            c.drawText(l.text, l.x, l.y, labelHalo);
            c.drawText(l.text, l.x, l.y, labelFill);
        }
    }

    private static String shorten(String s) {
        return s.replace("Jalan ", "Jl. ").replace("Boulevard", "Blvd").trim();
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
