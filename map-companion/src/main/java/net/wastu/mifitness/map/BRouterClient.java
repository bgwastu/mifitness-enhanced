package net.wastu.mifitness.map;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Bundle;
import android.os.IBinder;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import btools.routingapp.IBRouterService;

/**
 * Binds BRouter's IBRouterService AIDL (when installed) and manages offline Java/Indonesia
 * .rd5 routing tiles in Android/media/<pkg>/segments4/.
 */
final class BRouterClient {

    static final String BROUTER_PKG = "btools.routingapp";
    static final String BROUTER_SVC = "btools.routingapp.BRouterService";
    static final String[] JAVA_TILES = {"E105_S10.rd5", "E110_S10.rd5"};
    static final String SEGMENTS_BASE_URL = "https://brouter.de/brouter/segments4/";

    private static final Pattern TRKPT = Pattern.compile("lat=\"(-?\\d+\\.\\d+)\"\\s+lon=\"(-?\\d+\\.\\d+)\"");

    private final Context ctx;
    private volatile IBRouterService service;
    private boolean bound;

    private final ServiceConnection conn = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
            service = IBRouterService.Stub.asInterface(binder);
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            service = null;
        }
    };

    BRouterClient(Context ctx) {
        this.ctx = ctx.getApplicationContext();
    }

    void bind() {
        if (bound) return;
        try {
            Intent intent = new Intent();
            intent.setComponent(new ComponentName(BROUTER_PKG, BROUTER_SVC));
            bound = ctx.bindService(intent, conn, Context.BIND_AUTO_CREATE);
        } catch (Throwable ignored) {
            bound = false;
        }
    }

    void unbind() {
        if (!bound) return;
        try {
            ctx.unbindService(conn);
        } catch (Throwable ignored) {
        }
        bound = false;
        service = null;
    }

    boolean isConnected() {
        return service != null;
    }

    /** Routes between two lat/lng points on a background thread. Returns trackpoints or null on error. */
    List<double[]> route(double fromLat, double fromLng, double toLat, double toLng, String profile) {
        IBRouterService s = service;
        if (s == null) return null;
        try {
            Bundle params = new Bundle();
            params.putString("v", profile != null ? profile : "motorcar");
            params.putInt("fast", 1);
            params.putString("trackFormat", "gpx");
            params.putString("turnInstructionFormat", "osmand");
            params.putString("lonlats", String.format(Locale.ROOT,
                    "%.6f,%.6f|%.6f,%.6f", fromLng, fromLat, toLng, toLat));
            String gpx = s.getTrackFromParams(params);
            if (gpx == null || gpx.isEmpty()) return null;
            return parseGpxPoints(gpx);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static List<double[]> parseGpxPoints(String gpx) {
        List<double[]> pts = new ArrayList<>();
        Matcher m = TRKPT.matcher(gpx);
        while (m.find()) {
            try {
                pts.add(new double[]{Double.parseDouble(m.group(1)), Double.parseDouble(m.group(2))});
            } catch (NumberFormatException ignored) {
            }
        }
        return pts;
    }

    File segmentsDir() {
        File[] dirs = ctx.getExternalMediaDirs();
        File base = (dirs != null && dirs.length > 0 && dirs[0] != null) ? dirs[0] : ctx.getFilesDir();
        File seg = new File(base, "segments4");
        if (!seg.exists()) seg.mkdirs();
        return seg;
    }

    /** Downloads one .rd5 tile (e.g. E105_S10.rd5) into segments4/. Run on background thread. */
    long downloadTile(String fileName) throws Exception {
        File dest = new File(segmentsDir(), fileName);
        File tmp = new File(segmentsDir(), fileName + ".part");
        HttpURLConnection http = (HttpURLConnection) new URL(SEGMENTS_BASE_URL + fileName).openConnection();
        http.setConnectTimeout(15_000);
        http.setReadTimeout(30_000);
        try (InputStream in = http.getInputStream();
             FileOutputStream out = new FileOutputStream(tmp)) {
            byte[] buf = new byte[32_768];
            long total = 0;
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
                total += n;
            }
            if (!tmp.renameTo(dest)) {
                throw new IllegalStateException("Rename failed for " + dest);
            }
            return total;
        } finally {
            http.disconnect();
            if (tmp.exists()) tmp.delete();
        }
    }
}
