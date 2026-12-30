package net.wastu.mifitness.enhanced;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.GZIPInputStream;

/**
 * Fetches and caches OpenFreeMap z14 vector tiles (.pbf) directly inside Mi Fitness's cache dir.
 * Never blocks map rendering on HTTP: returns memory/disk hits immediately and downloads misses
 * asynchronously on a 2-thread pool, firing onReady once ready so the map fills in streets fast.
 */
final class MapTileStore {

    private static final String TAG = "MiFitnessEnhanced/Tiles";
    private static final String URL_FMT = "https://tiles.openfreemap.org/planet/latest/%d/%d/%d.pbf";
    private static final String USER_AGENT = "MiFitnessEnhanced/3.0 (+https://github.com/bgwastu/mifitness-enhanced)";
    static final int ZOOM = 14;
    private static final int MEM_CACHE_MAX = 12;
    private static final int DISK_CACHE_MAX = 40;
    private static final long DISK_TTL_MS = 7L * 24L * 60L * 60L * 1000L;
    private static final long FAIL_COOLDOWN_MS = 20_000L;
    private static final int CONNECT_TIMEOUT_MS = 2_000;
    private static final int READ_TIMEOUT_MS = 3_500;
    private static final int MAX_TILE_BYTES = 2 * 1024 * 1024;

    private static final ExecutorService FETCH_EXEC = Executors.newFixedThreadPool(2);

    private volatile File cacheDir;
    private final LinkedHashMap<String, MvtDecoder.TileData> memCache =
            new LinkedHashMap<>(MEM_CACHE_MAX, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, MvtDecoder.TileData> eldest) {
                    return size() > MEM_CACHE_MAX;
                }
            };
    private final Set<String> inFlight = new HashSet<>();
    private final Map<String, Long> failUntil = new HashMap<>();

    void setCacheDir(File baseCacheDir) {
        if (baseCacheDir == null) return;
        File dir = new File(baseCacheDir, "mfe_tiles");
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        cacheDir = dir;
    }

    /** Returns cached tile immediately (0 ms network wait), or null while enqueueing async fetch. */
    MvtDecoder.TileData getTileFast(int z, int x, int y, Runnable onReady) {
        int n = 1 << z;
        int wrappedX = ((x % n) + n) % n;
        if (y < 0 || y >= n) return null;
        String key = z + "_" + wrappedX + "_" + y;

        synchronized (memCache) {
            MvtDecoder.TileData hit = memCache.get(key);
            if (hit != null) return hit;
        }

        byte[] disk = readDisk(key);
        if (disk != null) {
            MvtDecoder.TileData decoded = decodeRaw(disk, z, wrappedX, y);
            if (decoded != null) {
                synchronized (memCache) {
                    failUntil.remove(key);
                    memCache.put(key, decoded);
                }
                return decoded;
            }
        }

        synchronized (memCache) {
            if (inFlight.contains(key)) return null;
            Long cooldown = failUntil.get(key);
            if (cooldown != null && System.currentTimeMillis() < cooldown) return null;
            inFlight.add(key);
        }

        FETCH_EXEC.execute(() -> {
            boolean ok = false;
            try {
                byte[] raw = download(z, wrappedX, y);
                if (raw != null) {
                    writeDisk(key, raw);
                    MvtDecoder.TileData decoded = decodeRaw(raw, z, wrappedX, y);
                    if (decoded != null) {
                        synchronized (memCache) {
                            failUntil.remove(key);
                            memCache.put(key, decoded);
                        }
                        ok = true;
                    }
                }
            } finally {
                synchronized (memCache) {
                    inFlight.remove(key);
                    if (!ok) failUntil.put(key, System.currentTimeMillis() + FAIL_COOLDOWN_MS);
                }
            }
            if (ok && onReady != null) onReady.run();
        });
        return null;
    }

    private MvtDecoder.TileData decodeRaw(byte[] raw, int z, int x, int y) {
        byte[] plain = maybeGunzip(raw);
        return plain != null ? MvtDecoder.decode(plain, z, x, y) : null;
    }

    private byte[] readDisk(String key) {
        File dir = cacheDir;
        if (dir == null) return null;
        File f = new File(dir, key + ".pbf");
        if (!f.isFile()) return null;
        if (System.currentTimeMillis() - f.lastModified() > DISK_TTL_MS) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
            return null;
        }
        try (FileInputStream in = new FileInputStream(f)) {
            return readAll(in);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private void writeDisk(String key, byte[] raw) {
        File dir = cacheDir;
        if (dir == null) return;
        File tmp = new File(dir, key + ".tmp");
        File dst = new File(dir, key + ".pbf");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(raw);
            out.flush();
            if (!tmp.renameTo(dst)) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
            pruneDisk(dir);
        } catch (Throwable ignored) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        }
    }

    private void pruneDisk(File dir) {
        File[] files = dir.listFiles((d, name) -> name.endsWith(".pbf"));
        if (files == null || files.length <= DISK_CACHE_MAX) return;
        Arrays.sort(files, Comparator.comparingLong(File::lastModified));
        int remove = files.length - DISK_CACHE_MAX;
        for (int i = 0; i < remove; i++) {
            //noinspection ResultOfMethodCallIgnored
            files[i].delete();
        }
    }

    private byte[] download(int z, int x, int y) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(String.format(java.util.Locale.ROOT, URL_FMT, z, x, y));
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestProperty("User-Agent", USER_AGENT);
            conn.setRequestProperty("Accept-Encoding", "gzip");
            int code = conn.getResponseCode();
            if (code != 200) {
                XposedCtx.log(TAG, "Tile " + z + "/" + x + "/" + y + " HTTP " + code);
                return null;
            }
            InputStream in = conn.getInputStream();
            if ("gzip".equalsIgnoreCase(conn.getContentEncoding())) {
                in = new GZIPInputStream(in);
            }
            byte[] bytes = readAll(in);
            in.close();
            return bytes;
        } catch (Throwable t) {
            XposedCtx.log(TAG, "Tile fetch failed " + z + "/" + x + "/" + y + ": " + t.getMessage());
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static byte[] maybeGunzip(byte[] raw) {
        if (raw.length >= 2 && (raw[0] & 0xff) == 0x1f && (raw[1] & 0xff) == 0x8b) {
            try (GZIPInputStream gz = new GZIPInputStream(new ByteArrayInputStream(raw))) {
                return readAll(gz);
            } catch (Throwable ignored) {
                return null;
            }
        }
        return raw;
    }

    private static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream(32_768);
        byte[] buf = new byte[8192];
        int n;
        int total = 0;
        while ((n = in.read(buf)) != -1) {
            total += n;
            if (total > MAX_TILE_BYTES) return null;
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    static int lonToTileX(double lon, int z) {
        return (int) Math.floor((lon + 180.0) / 360.0 * (1 << z));
    }

    static int latToTileY(double lat, int z) {
        double clamped = Math.max(-85.05112878, Math.min(85.05112878, lat));
        double rad = Math.toRadians(clamped);
        return (int) Math.floor((1.0 - Math.log(Math.tan(rad) + 1.0 / Math.cos(rad)) / Math.PI) / 2.0 * (1 << z));
    }

    static double tileXToLon(double x, int z) {
        return x / (1 << z) * 360.0 - 180.0;
    }

    static double tileYToLat(double y, int z) {
        double n = Math.PI - 2.0 * Math.PI * y / (1 << z);
        return Math.toDegrees(Math.atan(Math.sinh(n)));
    }
}
