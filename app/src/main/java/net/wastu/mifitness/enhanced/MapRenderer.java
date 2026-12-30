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
 * Pure Android Canvas 212x720 heading-up dark vector-map JPEG renderer.
 * Fetches OpenFreeMap z14 .pbf tiles (water, parks, landuse, buildings, tiered roads, upright
 * street labels), overlays Google Maps' bold route polyline + destination pin, and adapts
 * JPEG quality so frames stay within Band 10's comfortable transfer budget (~16-28 KB).
 */
final class MapRenderer {

    private static final int BG_COLOR = Color.parseColor("#0b121c");
    private static final int PARK_COLOR = Color.parseColor("#133224");
    private static final int LANDUSE_COLOR = Color.parseColor("#111b29");
    private static final int BUILDING_COLOR = Color.parseColor("#1b2636");
    private static final int WATER_COLOR = Color.parseColor("#133d63");
    private static final int GRID_COLOR = Color.parseColor("#182230");

    private static final int ROAD_CASING_COLOR = Color.parseColor("#09101a");
    private static final int ROAD_PATH_COLOR = Color.parseColor("#2e4054");
    private static final int ROAD_SERVICE_COLOR = Color.parseColor("#374b63");
    private static final int ROAD_MINOR_COLOR = Color.parseColor("#506885");
    private static final int ROAD_TERTIARY_COLOR = Color.parseColor("#6580a2");
    private static final int ROAD_SECONDARY_COLOR = Color.parseColor("#7f9dc2");
    private static final int ROAD_PRIMARY_COLOR = Color.parseColor("#a2bce0");

    private static final int ROUTE_SHADOW = Color.parseColor("#061326");
    private static final int ROUTE_OUTLINE = Color.parseColor("#ffffff");
    private static final int ROUTE_CORE = Color.parseColor("#1a73e8");
    private static final int TURN_MARKER_COLOR = Color.parseColor("#ffd43b");
    private static final int DEST_PIN_COLOR = Color.parseColor("#ea4335");
    private static final int DEST_PIN_DARK = Color.parseColor("#a50e0e");

    private static final int JPEG_QUALITY_HIGH = 58;
    private static final int JPEG_QUALITY_MED = 42;
    private static final int JPEG_QUALITY_LOW = 28;
    private static final int JPEG_SOFT_CAP = 28_000;
    private static final int JPEG_HARD_CAP = 34_000;
    private static final int MAX_LABELS = 10;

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

        labelFill.setColor(Color.parseColor("#dde6f2"));
        labelFill.setTextSize(11f);
        labelFill.setFakeBoldText(true);
        labelFill.setTextAlign(Paint.Align.CENTER);

        labelHalo.setColor(Color.parseColor("#e00b121c"));
        labelHalo.setStyle(Paint.Style.STROKE);
        labelHalo.setStrokeWidth(3.2f);
        labelHalo.setTextSize(11f);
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

    RenderResult render(AnchorMath.Anchor anchor, double[] flatLatLng, Runnable onTileReady) {
        Bitmap bmp = Bitmap.createBitmap(AnchorMath.IMG_W, AnchorMath.IMG_H, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        c.drawColor(BG_COLOR);

        List<TilePlacement> tiles = loadTilesForViewport(anchor, onTileReady);
        if (tiles.isEmpty()) {
            drawFallbackGrid(c);
        } else {
            drawVectorLayers(c, tiles);
        }

        drawRoute(c, anchor, flatLatLng);

        if (!tiles.isEmpty()) {
            drawLabels(c, tiles);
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
        double[] cLat = new double[4];
        double[] cLng = new double[4];
        int[][] corners = {{0, 0}, {AnchorMath.IMG_W, 0}, {0, AnchorMath.IMG_H}, {AnchorMath.IMG_W, AnchorMath.IMG_H}};
        int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE;
        int minY = Integer.MAX_VALUE, maxY = Integer.MIN_VALUE;
        for (int i = 0; i < 4; i++) {
            AnchorMath.Point ll = AnchorMath.unproject(a, corners[i][0], corners[i][1]);
            cLat[i] = ll.x;
            cLng[i] = ll.y;
            int tx = MapTileStore.lonToTileX(ll.y, MapTileStore.ZOOM);
            int ty = MapTileStore.latToTileY(ll.x, MapTileStore.ZOOM);
            if (tx < minX) minX = tx;
            if (tx > maxX) maxX = tx;
            if (ty < minY) minY = ty;
            if (ty > maxY) maxY = ty;
        }
        // Safety bound: max 4 tiles (2x2) around a 212x720 strip at z14.
        if ((maxX - minX + 1) * (maxY - minY + 1) > 4) {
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

    private void drawVectorLayers(Canvas c, List<TilePlacement> tiles) {
        fillPaint.setColor(LANDUSE_COLOR);
        for (TilePlacement tp : tiles) drawPolys(c, tp.tile.landuse, tp.matrix);

        fillPaint.setColor(PARK_COLOR);
        for (TilePlacement tp : tiles) drawPolys(c, tp.tile.parks, tp.matrix);

        fillPaint.setColor(WATER_COLOR);
        for (TilePlacement tp : tiles) drawPolys(c, tp.tile.water, tp.matrix);

        strokePaint.setColor(WATER_COLOR);
        strokePaint.setStrokeWidth(3.5f);
        for (TilePlacement tp : tiles) drawLines(c, tp.tile.waterways, tp.matrix, 0);

        fillPaint.setColor(BUILDING_COLOR);
        for (TilePlacement tp : tiles) drawPolys(c, tp.tile.buildings, tp.matrix);

        // Road passes: minor first, then casing + fill for secondary and major arterials.
        drawRoadBand(c, tiles, MvtDecoder.ROAD_PATH, MvtDecoder.ROAD_PATH, ROAD_PATH_COLOR, 1.5f);
        drawRoadBand(c, tiles, MvtDecoder.ROAD_SERVICE, MvtDecoder.ROAD_SERVICE, ROAD_SERVICE_COLOR, 2.0f);
        drawRoadBand(c, tiles, MvtDecoder.ROAD_MINOR, MvtDecoder.ROAD_MINOR, ROAD_MINOR_COLOR, 3.2f);
        drawRoadBand(c, tiles, MvtDecoder.ROAD_TERTIARY, MvtDecoder.ROAD_TERTIARY, ROAD_CASING_COLOR, 6.4f);
        drawRoadBand(c, tiles, MvtDecoder.ROAD_TERTIARY, MvtDecoder.ROAD_TERTIARY, ROAD_TERTIARY_COLOR, 4.6f);
        drawRoadBand(c, tiles, MvtDecoder.ROAD_SECONDARY, MvtDecoder.ROAD_SECONDARY, ROAD_CASING_COLOR, 8.2f);
        drawRoadBand(c, tiles, MvtDecoder.ROAD_SECONDARY, MvtDecoder.ROAD_SECONDARY, ROAD_SECONDARY_COLOR, 6.0f);
        drawRoadBand(c, tiles, MvtDecoder.ROAD_PRIMARY, MvtDecoder.ROAD_MOTORWAY, ROAD_CASING_COLOR, 10.6f);
        drawRoadBand(c, tiles, MvtDecoder.ROAD_PRIMARY, MvtDecoder.ROAD_MOTORWAY, ROAD_PRIMARY_COLOR, 7.6f);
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

    private void drawRoute(Canvas c, AnchorMath.Anchor anchor, double[] flatLatLng) {
        if (flatLatLng == null || flatLatLng.length < 4) return;
        Path path = new Path();
        AnchorMath.Point first = AnchorMath.project(anchor, flatLatLng[0], flatLatLng[1]);
        path.moveTo((float) first.x, (float) first.y);
        AnchorMath.Point last = first;
        for (int i = 2; i < flatLatLng.length; i += 2) {
            AnchorMath.Point p = AnchorMath.project(anchor, flatLatLng[i], flatLatLng[i + 1]);
            path.lineTo((float) p.x, (float) p.y);
            last = p;
        }
        strokePaint.setColor(ROUTE_SHADOW);
        strokePaint.setStrokeWidth(12f);
        c.drawPath(path, strokePaint);
        strokePaint.setColor(ROUTE_OUTLINE);
        strokePaint.setStrokeWidth(9.5f);
        c.drawPath(path, strokePaint);
        strokePaint.setColor(ROUTE_CORE);
        strokePaint.setStrokeWidth(6.5f);
        c.drawPath(path, strokePaint);

        // Start marker dot when visible.
        if (inView(first)) {
            fillPaint.setColor(ROUTE_SHADOW);
            c.drawCircle((float) first.x, (float) first.y, 6f, fillPaint);
            fillPaint.setColor(ROUTE_OUTLINE);
            c.drawCircle((float) first.x, (float) first.y, 4.5f, fillPaint);
        }

        // Next upcoming turn marker ("penanda belok") along the route ahead of the anchor.
        AnchorMath.Point turnPt = findNextTurnMarker(anchor, flatLatLng);
        if (turnPt != null && inView(turnPt)) {
            fillPaint.setColor(ROUTE_SHADOW);
            c.drawCircle((float) turnPt.x, (float) turnPt.y, 9.5f, fillPaint);
            fillPaint.setColor(ROUTE_OUTLINE);
            c.drawCircle((float) turnPt.x, (float) turnPt.y, 8f, fillPaint);
            fillPaint.setColor(TURN_MARKER_COLOR);
            c.drawCircle((float) turnPt.x, (float) turnPt.y, 5.5f, fillPaint);
            fillPaint.setColor(BG_COLOR);
            c.drawCircle((float) turnPt.x, (float) turnPt.y, 2f, fillPaint);
        }

        // Classic Google Maps red teardrop destination pin ("penanda tujuan").
        if (last.x >= -14 && last.x <= AnchorMath.IMG_W + 14
                && last.y >= -14 && last.y <= AnchorMath.IMG_H + 14) {
            drawDestinationPin(c, (float) last.x, (float) last.y);
        }
    }

    private static boolean inView(AnchorMath.Point p) {
        return p.x >= -12 && p.x <= AnchorMath.IMG_W + 12 && p.y >= -12 && p.y <= AnchorMath.IMG_H + 12;
    }

    private static AnchorMath.Point findNextTurnMarker(AnchorMath.Anchor a, double[] flatLatLng) {
        int count = flatLatLng.length / 2;
        if (count < 3) return null;
        int closest = 0;
        double bestDist = Double.MAX_VALUE;
        for (int i = 0; i < count; i++) {
            double d = AnchorMath.distanceMeters(a.clat, a.clng, flatLatLng[i * 2], flatLatLng[i * 2 + 1]);
            if (d < bestDist) {
                bestDist = d;
                closest = i;
            }
        }
        double traveled = 0.0;
        for (int i = closest + 1; i < count - 1; i++) {
            double lat0 = flatLatLng[(i - 1) * 2], lng0 = flatLatLng[(i - 1) * 2 + 1];
            double lat1 = flatLatLng[i * 2], lng1 = flatLatLng[i * 2 + 1];
            double lat2 = flatLatLng[(i + 1) * 2], lng2 = flatLatLng[(i + 1) * 2 + 1];
            double seg = AnchorMath.distanceMeters(lat0, lng0, lat1, lng1);
            traveled += seg;
            if (traveled > 650.0) break;
            if (traveled < 30.0) continue;
            double segNext = AnchorMath.distanceMeters(lat1, lng1, lat2, lng2);
            if (seg < 5.0 || segNext < 5.0) continue;
            double b1 = AnchorMath.bearingDeg(lat0, lng0, lat1, lng1);
            double b2 = AnchorMath.bearingDeg(lat1, lng1, lat2, lng2);
            if (Math.abs(AnchorMath.signedAngle(b2 - b1)) >= 28.0) {
                return AnchorMath.project(a, lat1, lng1);
            }
        }
        return null;
    }

    private void drawDestinationPin(Canvas c, float x, float y) {
        Path pin = new Path();
        pin.moveTo(x, y);
        pin.cubicTo(x - 10f, y - 12f, x - 11f, y - 24f, x, y - 24f);
        pin.cubicTo(x + 11f, y - 24f, x + 10f, y - 12f, x, y);
        pin.close();

        strokePaint.setColor(ROUTE_OUTLINE);
        strokePaint.setStrokeWidth(3.6f);
        c.drawPath(pin, strokePaint);
        fillPaint.setColor(DEST_PIN_COLOR);
        c.drawPath(pin, fillPaint);
        fillPaint.setColor(DEST_PIN_DARK);
        c.drawCircle(x, y - 14.5f, 3.6f, fillPaint);
    }

    private void drawLabels(Canvas c, List<TilePlacement> tiles) {
        List<LabelCand> cands = new ArrayList<>();
        float[] pt = new float[2];
        for (TilePlacement tp : tiles) {
            for (MvtDecoder.Feature f : tp.tile.labels) {
                if (f.label == null || f.coords.length < 4) continue;
                int midIdx = (f.coords.length / 4) * 2;
                pt[0] = f.coords[midIdx];
                pt[1] = f.coords[midIdx + 1];
                tp.matrix.mapPoints(pt);
                if (pt[0] < 36 || pt[0] > AnchorMath.IMG_W - 36 || pt[1] < 24 || pt[1] > AnchorMath.IMG_H - 24) {
                    continue;
                }
                cands.add(new LabelCand(shorten(f.label), f.kind, pt[0], pt[1]));
            }
        }
        if (cands.isEmpty()) return;
        Collections.sort(cands, Comparator.comparingInt((LabelCand l) -> l.kind).reversed());

        List<RectF> placed = new ArrayList<>(MAX_LABELS);
        Set<String> seen = new HashSet<>();
        for (LabelCand l : cands) {
            if (placed.size() >= MAX_LABELS) break;
            if (!seen.add(l.text)) continue;
            float halfW = Math.min(82f, labelFill.measureText(l.text) * 0.5f + 5f);
            RectF box = new RectF(l.x - halfW, l.y - 12f, l.x + halfW, l.y + 5f);
            boolean hit = false;
            for (RectF r : placed) {
                if (RectF.intersects(r, box)) {
                    hit = true;
                    break;
                }
            }
            if (hit) continue;
            placed.add(box);
            c.drawText(l.text, l.x, l.y, labelHalo);
            c.drawText(l.text, l.x, l.y, labelFill);
        }
    }

    private static String shorten(String s) {
        String clean = s.replace("Jalan ", "Jl. ").replace("Boulevard", "Blvd");
        return clean.length() <= 18 ? clean : clean.substring(0, 17) + "...";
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

        LabelCand(String text, int kind, float x, float y) {
            this.text = text;
            this.kind = kind;
            this.x = x;
            this.y = y;
        }
    }
}
