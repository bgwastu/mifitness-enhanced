package net.wastu.mifitness.map;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;

import java.io.ByteArrayOutputStream;
import java.util.List;

/**
 * Renders muted 212x720 heading-up route background JPEGs (10-15 KB) with pure Android Canvas.
 * Draws NO position marker (the band overlays a pre-rotated 28x28 arrow at y=270).
 */
final class MapRenderer {

    private static final int BG_COLOR = Color.parseColor("#0c1016");
    private static final int GRID_COLOR = Color.parseColor("#18202c");
    private static final int OUTLINE_COLOR = Color.parseColor("#e8eef5");
    private static final int ROUTE_COLOR = Color.parseColor("#3b82f6");
    private static final int DEST_COLOR = Color.parseColor("#ffd43b");
    private static final int JPEG_QUALITY = 38;

    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint outlinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint routePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint destPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    MapRenderer() {
        gridPaint.setColor(GRID_COLOR);
        gridPaint.setStrokeWidth(1f);

        outlinePaint.setColor(OUTLINE_COLOR);
        outlinePaint.setStyle(Paint.Style.STROKE);
        outlinePaint.setStrokeWidth(8f);
        outlinePaint.setStrokeCap(Paint.Cap.ROUND);
        outlinePaint.setStrokeJoin(Paint.Join.ROUND);

        routePaint.setColor(ROUTE_COLOR);
        routePaint.setStyle(Paint.Style.STROKE);
        routePaint.setStrokeWidth(5f);
        routePaint.setStrokeCap(Paint.Cap.ROUND);
        routePaint.setStrokeJoin(Paint.Join.ROUND);

        destPaint.setColor(DEST_COLOR);
        destPaint.setStyle(Paint.Style.FILL);
    }

    byte[] render(AnchorMath.Anchor anchor, List<double[]> routeLatLng) {
        Bitmap bmp = Bitmap.createBitmap(AnchorMath.IMG_W, AnchorMath.IMG_H, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        c.drawColor(BG_COLOR);

        // Subtle muted reference grid (helps perceive movement and dead-reckoning)
        for (int x = 26; x < AnchorMath.IMG_W; x += 40) {
            c.drawLine(x, 0, x, AnchorMath.IMG_H, gridPaint);
        }
        for (int y = 30; y < AnchorMath.IMG_H; y += 60) {
            c.drawLine(0, y, AnchorMath.IMG_W, y, gridPaint);
        }

        if (routeLatLng != null && routeLatLng.size() >= 2) {
            Path path = new Path();
            boolean started = false;
            AnchorMath.Point last = null;
            for (double[] pt : routeLatLng) {
                AnchorMath.Point p = AnchorMath.project(anchor, pt[0], pt[1]);
                if (!started) {
                    path.moveTo((float) p.x, (float) p.y);
                    started = true;
                } else {
                    path.lineTo((float) p.x, (float) p.y);
                }
                last = p;
            }
            c.drawPath(path, outlinePaint);
            c.drawPath(path, routePaint);
            if (last != null && last.x >= -10 && last.x <= AnchorMath.IMG_W + 10
                    && last.y >= -10 && last.y <= AnchorMath.IMG_H + 10) {
                c.drawCircle((float) last.x, (float) last.y, 7f, outlinePaint);
                c.drawCircle((float) last.x, (float) last.y, 6f, destPaint);
            }
        }

        ByteArrayOutputStream out = new ByteArrayOutputStream(16_384);
        bmp.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out);
        bmp.recycle();
        return out.toByteArray();
    }
}
