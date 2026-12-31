package net.wastu.mifitness.enhanced;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;

/** Fast pure-JVM regression tests for navigation math, classification, protocol, and protobuf parsing. */
public class NavigationCoreTest {

    private static double dLat(double m) {
        return m / AnchorMath.M_PER_DEG;
    }

    private static double dLng(double lat, double m) {
        return m / (AnchorMath.M_PER_DEG * Math.cos(Math.toRadians(lat)));
    }

    @Test
    public void layoutAndStripGeometryMatchBand10() {
        AnchorMath.Layout full = AnchorMath.layoutFor(520);
        assertEquals(318, full.viewH);
        assertEquals(202, full.dockH);
        assertEquals(235, full.arrowY);
        assertFalse(full.compact);
        assertEquals(-100.0, AnchorMath.panTopY(AnchorMath.RY0, full.viewH, full.arrowY), 1e-6);
        assertTrue(AnchorMath.IMG_H - AnchorMath.RY0 >= full.viewH - full.arrowY);

        AnchorMath.Layout compact = AnchorMath.layoutFor(303);
        assertTrue(compact.compact);
        assertEquals(104, compact.dockH);
    }

    @Test
    public void planViewFramesDestinationWithLateralShift() {
        double lat0 = -6.5685, lng0 = 107.7612;
        AnchorMath.Layout l = AnchorMath.layoutFor(520);
        double[] r = {lat0, lng0, lat0 + dLat(80), lng0, lat0 + dLat(80), lng0 + dLng(lat0, 122)};

        // 18:15 geometry: tightens from 1.6 -> 1.25 with rx shifted left within +-24 px.
        AnchorMath.View v1 = AnchorMath.planView(r, lat0, lng0, 0, 8, 80, 146, false, 1.6, false, 10_000, l.viewH, l.arrowY);
        assertTrue(v1.dest);
        assertEquals(1.25, v1.mpp, 1e-6);
        assertTrue(v1.rx >= 82 && v1.rx <= 96);

        // 18:16 geometry: widens 1.0 -> 1.25 with rx shifted within +-24 px so the pin stays safely inside the curve.
        AnchorMath.View v2 = AnchorMath.planView(r, lat0, lng0, 0, 8, 80, 146, false, 1.0, true, 10_000, l.viewH, l.arrowY);
        assertTrue(v2.dest);
        assertEquals(1.25, v2.mpp, 1e-6);
        assertTrue(v2.rx >= 82 && v2.rx <= 96);
    }

    @Test
    public void planViewTightensOnStraightApproachAndRespectsGuards() {
        double lat0 = -6.5685, lng0 = 107.7612;
        AnchorMath.Layout l = AnchorMath.layoutFor(520);
        double[] dists = {200, 150, 120, 100, 60, 25, 5};
        // With v3.3.0 forward headroom (arrowY=235 - PIN_TOP_SAFE=67 = 168 px, 0.9x margin = 151 px) and 0.5 floor:
        double[] expected = {1.6, 1.0, 0.8, 0.8, 0.5, 0.5, 0.5};
        for (int i = 0; i < dists.length; i++) {
            double[] r = {lat0, lng0, lat0 + dLat(dists[i]), lng0};
            AnchorMath.View v = AnchorMath.planView(r, lat0, lng0, 0, 10, -1, (int) dists[i], false, 1.6, true, 10_000, l.viewH, l.arrowY);
            assertTrue("d=" + dists[i], v.dest);
            assertEquals("d=" + dists[i], expected[i], v.mpp, 1e-6);
        }

        // Corridor slice end is not a real destination.
        double[] slice = {lat0, lng0, lat0 + dLat(200), lng0};
        assertFalse(AnchorMath.planView(slice, lat0, lng0, 0, 14, -1, 2000, false, 1.6, false, 10_000, l.viewH, l.arrowY).dest);

        // Off-route zooms out >= 1.6.
        AnchorMath.View off = AnchorMath.planView(slice, lat0, lng0, 0, 6, 80, 150, true, 0.8, true, 10_000, l.viewH, l.arrowY);
        assertFalse(off.dest);
        assertTrue(off.mpp >= 1.6);

        // City speed (8 m/s = 29 km/h) stays tight (<= 1.0 m/px); high speed (28 m/s = 101 km/h) zooms out >= 1.6.
        assertTrue(AnchorMath.planView(null, lat0, lng0, 0, 8, -1, -1, false, 0.8, false, 10_000, l.viewH, l.arrowY).mpp <= 1.0);
        assertEquals(0.8, AnchorMath.planView(null, lat0, lng0, 0, 28, -1, -1, false, 0.8, false, 1_000, l.viewH, l.arrowY).mpp, 1e-6);
        assertTrue(AnchorMath.planView(null, lat0, lng0, 0, 28, -1, -1, false, 0.8, false, 5_000, l.viewH, l.arrowY).mpp >= 1.6);
    }

    @Test
    public void analyzeRouteHandlesRoundaboutTurnsAndDoubleTurns() {
        double lat0 = -6.5685, lng0 = 107.7612;

        // Clockwise roundabout exit right: north 100 m, tiny 10 m left swerve, then 50 m east.
        double[] rbRight = {
                lat0, lng0,
                lat0 + dLat(100), lng0,
                lat0 + dLat(106), lng0 + dLng(lat0, -8),
                lat0 + dLat(106), lng0 + dLng(lat0, 50)
        };
        AnchorMath.RouteInfo rb = AnchorMath.analyzeRoute(rbRight, lat0 + dLat(20), lng0);
        assertNotNull(rb);
        assertEquals("r", AnchorMath.cueForTurnAngle(rb.nextTurnAngleDeg));
        assertEquals("", rb.secondTurnCue);

        // Normal left turn: segBearingDeg stays locked north (0 deg) until passing the corner.
        double[] left = {lat0, lng0, lat0 + dLat(80), lng0, lat0 + dLat(80), lng0 + dLng(lat0, -60)};
        AnchorMath.RouteInfo li = AnchorMath.analyzeRoute(left, lat0 + dLat(70), lng0);
        assertEquals("l", AnchorMath.cueForTurnAngle(li.nextTurnAngleDeg));
        assertEquals(0.0, li.segBearingDeg, 1.0);

        // U-turn.
        double[] uturn = {lat0, lng0, lat0 + dLat(80), lng0, lat0 + dLat(86), lng0 + dLng(lat0, 10), lat0, lng0 + dLng(lat0, 10)};
        assertEquals("u", AnchorMath.cueForTurnAngle(AnchorMath.analyzeRoute(uturn, lat0 + dLat(10), lng0).nextTurnAngleDeg));

        // Genuine close double turn (right then 45 m later left).
        double[] dbl = {lat0, lng0, lat0 + dLat(60), lng0, lat0 + dLat(60), lng0 + dLng(lat0, 45), lat0 + dLat(120), lng0 + dLng(lat0, 45)};
        AnchorMath.RouteInfo dri = AnchorMath.analyzeRoute(dbl, lat0 + dLat(10), lng0);
        assertEquals("r", AnchorMath.cueForTurnAngle(dri.nextTurnAngleDeg));
        assertEquals("l", dri.secondTurnCue);

        // Tiny 6 m jog left-then-straight back must be ignored.
        double[] chicane = {
                lat0, lng0,
                lat0 + dLat(60), lng0,
                lat0 + dLat(65), lng0 + dLng(lat0, -4),
                lat0 + dLat(120), lng0
        };
        assertEquals(-1, AnchorMath.analyzeRoute(chicane, lat0 + dLat(10), lng0).nextTurnIdx);
    }

    @Test
    public void iconClassifierPrioritizesTextAndMotorcycleHaptics() {
        assertEquals(IconClassifier.Maneuver.RIGHT,
                IconClassifier.classify("At the roundabout, turn right onto Jl. Mesjid Agung/Jl. Wangsa Goparana", null, 0, 0, 300));
        assertEquals(IconClassifier.Maneuver.RIGHT,
                IconClassifier.classify("Di bundaran, belok kanan ke Jl. Mesjid Agung", null, 0, 0, 300));
        assertEquals(IconClassifier.Maneuver.LEFT,
                IconClassifier.classify("At the roundabout, exit left onto Jl. X", null, 0, 0, 300));
        assertEquals(IconClassifier.Maneuver.ROUNDABOUT,
                IconClassifier.classify("At the roundabout, take the 2nd exit onto Jl. X", null, 0, 0, 300));
        assertFalse(IconClassifier.hasTextCue("Jl. Mesjid Agung / Jl. Wangsa Goparana"));
        assertTrue(IconClassifier.hasTextCue("Turn left onto Jl. X"));

        // Enclosed loop icon defers to text or macro polyline angle instead of guessing left/right.
        boolean[] ring = new boolean[16 * 16];
        for (int x = 4; x <= 10; x++) { ring[3 * 16 + x] = true; ring[9 * 16 + x] = true; }
        for (int y = 3; y <= 9; y++) { ring[y * 16 + 4] = true; ring[y * 16 + 10] = true; }
        for (int y = 10; y <= 14; y++) { ring[y * 16 + 7] = true; }
        ring[3 * 16 + 12] = true; ring[3 * 16 + 13] = true; ring[2 * 16 + 12] = true; ring[4 * 16 + 12] = true;
        assertEquals(IconClassifier.Maneuver.UNKNOWN, IconClassifier.directionFromMask(ring));

        assertTrue(IconClassifier.patternFor(IconClassifier.Maneuver.STRAIGHT).isEmpty());
        assertTrue(IconClassifier.patternFor(IconClassifier.Maneuver.UNKNOWN).isEmpty());
        assertEquals(Collections.singletonList(450), IconClassifier.patternFor(IconClassifier.Maneuver.LEFT));
        assertEquals(Collections.singletonList(450), IconClassifier.patternFor(IconClassifier.Maneuver.RIGHT));
        assertEquals(Collections.singletonList(450), IconClassifier.patternFor(IconClassifier.Maneuver.UTURN));
        assertEquals(Collections.singletonList(600), IconClassifier.patternFor(IconClassifier.Maneuver.DESTINATION));
        assertEquals(Collections.singletonList(550), IconClassifier.OFF_ROUTE_PATTERN);

        assertEquals("Museum", MapRenderer.cleanLabel("Jalan Museum"));
        assertEquals("Sudirman", MapRenderer.cleanLabel("Jl. Sudirman"));
        assertEquals(1.25f, MapRenderer.roadScaleForMpp(0.5), 1e-4f);
        assertEquals(0.70f, MapRenderer.roadScaleForMpp(2.4), 1e-4f);
        assertTrue(IconClassifier.isArrivalText("Arrived"));
        assertTrue(IconClassifier.isArrivalText("Tiba"));
        assertTrue(IconClassifier.isArrivalText("Sampai di tujuan"));
        assertFalse(IconClassifier.isArrivalText("50 m"));
        assertTrue(IconClassifier.isCloseDistance("80\u00a0m", 100));
        assertFalse(IconClassifier.isCloseDistance("1.2 km", 220));
        assertTrue(IconClassifier.isCloseDistance("0.1 km", 100));
        assertTrue(IconClassifier.isCloseDistance("200 ft", 70));
    }

    @Test
    public void sparseMapProtocolTriggersAndChunkingWork() {
        double lat0 = -6.5685, lng0 = 107.7612;
        int arrowY = AnchorMath.layoutFor(520).arrowY;
        SparseMapProtocol sp = new SparseMapProtocol();

        assertEquals("first", sp.shouldSendImage(lat0, lng0, 0.0, 0.0, 1.6, false, false, "", 1000L, arrowY));
        AnchorMath.Anchor a = new AnchorMath.Anchor(lat0, lng0, AnchorMath.RX0, AnchorMath.RY0, 0.0, 1.0);
        sp.recordImageSent(a, 1000L);

        assertEquals("", sp.shouldSendImage(lat0 + dLat(1), lng0, 0.0, 0.0, 1.0, false, false, "", 4000L, arrowY));
        assertEquals("", sp.shouldSendImage(lat0 + dLat(12), lng0, 0.0, 5.0, 1.0, false, false, "", 4000L, arrowY));
        assertEquals("progress", sp.shouldSendImage(lat0 + dLat(22), lng0, 0.0, 5.0, 1.0, false, false, "", 4000L, arrowY));
        assertEquals("turn", sp.shouldSendImage(lat0 + dLat(5), lng0, 40.0, 5.0, 1.0, false, false, "", 1400L, arrowY));
        assertEquals("", sp.shouldSendImage(lat0, lng0, 0.0, 0.0, 1.6, false, false, "", 1400L, arrowY));
        assertEquals("zoom", sp.shouldSendImage(lat0, lng0, 0.0, 0.0, 1.6, false, false, "", 2000L, arrowY));

        byte[] payload = new byte[6400];
        for (int i = 0; i < payload.length; i++) payload[i] = (byte) (i * 31);
        List<String> chunks = SparseMapProtocol.buildImageChunks(42L, payload, a, false);
        assertTrue(chunks.size() >= 2);
        assertTrue(chunks.get(0).contains("\"th\":0"));
        List<String> lightChunks = SparseMapProtocol.buildImageChunks(43L, payload, a, true);
        assertTrue(lightChunks.get(0).contains("\"th\":1"));
        ByteArrayOutputStream reassembled = new ByteArrayOutputStream();
        for (String c : chunks) {
            int s = c.indexOf("\"d\":\"") + 5;
            int e = c.lastIndexOf("\"}");
            String b64 = c.substring(s, e);
            assertTrue(b64.length() <= SparseMapProtocol.MAX_CHUNK_B64);
            assertEquals(0, b64.length() % 4);
            byte[] part = Base64.getDecoder().decode(b64);
            reassembled.write(part, 0, part.length);
        }
        assertArrayEquals(payload, reassembled.toByteArray());
    }

    @Test
    public void mapsProtoDecoderAndVibrationWriterRoundTrip() {
        byte[] origin = concat(fixed64(1, -6.5685), fixed64(2, 107.7612));
        byte[] delta1 = concat(fixed32(1, 0.001f), fixed32(2, 0.002f));
        byte[] poly = concat(msg(1, origin), msg(2, delta1));
        byte[] dest = concat(str(2, "Dest"), msg(4, origin));
        byte[] routeBody = concat(msg(1, dest), msg(3, poly));
        byte[] routeBytes = concat(varintField(1, 999L), msg(2, routeBody), str(4, "ignored"));

        MapsProtoDecoder.RouteData rd = MapsProtoDecoder.decodeRoute(routeBytes);
        assertNotNull(rd);
        assertEquals(999L, rd.sessionId);
        assertEquals("Dest", rd.destName);
        assertEquals(4, rd.fullLatLng.length);
        assertEquals(-6.5685, rd.fullLatLng[0], 1e-6);
        assertEquals(-6.5675, rd.fullLatLng[2], 1e-5);
        assertEquals(107.7632, rd.fullLatLng[3], 1e-5);

        byte[] loc = concat(msg(1, origin), fixed64(2, 115.0), fixed32(4, 8.5f));
        byte[] guidBody = concat(
                msg(1, loc),
                str(6, "80 m"),
                str(8, "18:15"),
                str(9, "Mesjid Agung"),
                varintField(17, 84),
                varintField(18, 90),
                varintField(19, 320));
        byte[] guidBytes = concat(varintField(1, 999L), msg(2, guidBody), str(4, "ignored"));

        MapsProtoDecoder.GuidanceData gd = MapsProtoDecoder.decodeGuidance(guidBytes);
        assertNotNull(gd);
        assertTrue(gd.hasLocation);
        assertEquals(115.0, gd.bearing, 1e-6);
        assertEquals(8.5, gd.speed, 1e-4);
        assertEquals(84, gd.turnMeters);
        assertEquals(90, gd.remSeconds);
        assertEquals(320, gd.remMeters);

        byte[] vib = ProtoWriter.vibrationPlay(Arrays.asList(260, 180, 260));
        assertTrue(vib.length > 0);
        List<ProtoReader.Field> root = ProtoReader.parse(vib);
        assertNotNull(root);
        assertEquals(3, root.size());
    }

    @Test(expected = IllegalArgumentException.class)
    public void vibrationPlayRejectsEmptyList() {
        ProtoWriter.vibrationPlay(Collections.emptyList());
    }

    /** Real OSM feature ids exceed 32 bits; reading them as int used to drop about half of all roads. */
    @Test
    public void mvtDecoderKeepsFeaturesWithLargeIds() {
        byte[] geom = {9, 0, 0, 10, 20, 0}; // MoveTo(0,0), LineTo(10,0)
        for (long id : new long[]{7L, 4_724_321_872L, 13_086_633_081L, 1L << 45}) {
            byte[] feature = concat(varintField(1, id), msg(2, new byte[]{0, 0}), varintField(3, 2), msg(4, geom));
            byte[] layer = concat(str(1, "transportation"), msg(2, feature), str(3, "class"), msg(4, str(1, "primary")));
            MvtDecoder.TileData td = MvtDecoder.decode(msg(3, layer), 14, 0, 0);
            assertEquals("id " + id, 1, td.roads.size());
            assertArrayEquals(new int[]{0, 0, 10, 0}, td.roads.get(0).coords);
        }
    }

    @Test
    public void squareTurnRemovesJunctionOvershootOnly() {
        AnchorMath.Point[] kinked = {
                new AnchorMath.Point(100, 300), new AnchorMath.Point(100, 100),
                new AnchorMath.Point(91, 110), new AnchorMath.Point(74, 112),
                new AnchorMath.Point(0, 112), new AnchorMath.Point(-50, 112)};
        int[] idx = {1};
        AnchorMath.Point[] out = MapRenderer.squareTurn(kinked, 0, idx);
        assertEquals(1, idx[0]);
        assertEquals(100, out[1].x, 0.01);
        assertEquals(112, out[1].y, 0.01);
        assertEquals(74, out[2].x, 0.01); // already on the outgoing road, kept

        AnchorMath.Point[] uTurn = {
                new AnchorMath.Point(100, 300), new AnchorMath.Point(100, 100),
                new AnchorMath.Point(80, 100), new AnchorMath.Point(80, 200), new AnchorMath.Point(80, 300)};
        assertSame(uTurn, MapRenderer.squareTurn(uTurn, 0, new int[]{1}));
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] p : parts) out.write(p, 0, p.length);
        return out.toByteArray();
    }

    private static void writeVarint(ByteArrayOutputStream out, long v) {
        while ((v & ~0x7fL) != 0L) {
            out.write((int) ((v & 0x7fL) | 0x80L));
            v >>>= 7;
        }
        out.write((int) v);
    }

    private static byte[] varintField(int field, long val) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeVarint(out, ((long) field << 3));
        writeVarint(out, val);
        return out.toByteArray();
    }

    private static byte[] msg(int field, byte[] body) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeVarint(out, ((long) field << 3) | 2);
        writeVarint(out, body.length);
        out.write(body, 0, body.length);
        return out.toByteArray();
    }

    private static byte[] str(int field, String s) {
        return msg(field, s.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] fixed64(int field, double val) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeVarint(out, ((long) field << 3) | 1);
        byte[] b = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putDouble(val).array();
        out.write(b, 0, b.length);
        return out.toByteArray();
    }

    private static byte[] fixed32(int field, float val) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeVarint(out, ((long) field << 3) | 5);
        byte[] b = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(val).array();
        out.write(b, 0, b.length);
        return out.toByteArray();
    }
}
