package net.wastu.mifitness.map;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;

import org.json.JSONObject;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Runs sparse-map rendering, GPS tracking, and BRouter routing strictly in the companion
 * process (never inside com.xiaomi.wearable:device).
 *
 * IPC handshake: sends an explicit non-ordered Intent carrying a reply Messenger to
 * com.xiaomi.wearable (received by NavigationBridge when active). Subsequent packets flow
 * directly over Binder Messenger with sliding-window W=2 chunk acks.
 */
public class MapForegroundService extends Service implements LocationListener {

    static final String ACTION_BIND_RELAY = "net.wastu.mifitness.enhanced.BIND_MAP_RELAY";
    static final String EXTRA_MESSENGER = "messenger";
    static final String EXTRA_DEST_LAT = "dest_lat";
    static final String EXTRA_DEST_LNG = "dest_lng";
    static final String EXTRA_MAP_MODE = "map_mode";
    static final String EXTRA_AUTO_RESET = "auto_reset";

    static final int MSG_HELLO = 1;
    static final int MSG_BAND_JSON = 2;
    static final int MSG_RELAY_JSON = 3;
    static final int MSG_RESET_REQUEST = 4;

    private static final String CHANNEL_ID = "map_companion";
    private static final int NOTIF_ID = 4102;
    private static final long POS_MIN_GAP_MS = 800L;

    static volatile int statImages;
    static volatile int statPos;
    static volatile int statSessionImages;
    static volatile String statStatus = "Idle";

    private final ExecutorService bg = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final MapRenderer renderer = new MapRenderer();
    private final SparseMapProtocol protocol = new SparseMapProtocol();
    private final ArrayDeque<String> inFlightChunks = new ArrayDeque<>();

    private Messenger relayOut;
    private Messenger selfMessenger;
    private BRouterClient brouter;
    private LocationManager locMgr;

    private double destLat;
    private double destLng;
    private boolean hasDest;
    private boolean mapMode = true;
    private boolean autoReset = true;
    private List<double[]> route = new ArrayList<>();
    private boolean routeDirty;
    private long lastPosAt;
    private long activeImgId = -1L;
    private int activeImgInFlight;

    @Override
    public void onCreate() {
        super.onCreate();
        selfMessenger = new Messenger(new Handler(Looper.getMainLooper(), this::handleRelayMsg));
        brouter = new BRouterClient(this);
        brouter.bind();
        locMgr = (LocationManager) getSystemService(LOCATION_SERVICE);
        createChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) return START_NOT_STICKY;
        if ("STOP".equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        startForeground(NOTIF_ID, buildNotif("Sparse-map companion active"));
        mapMode = intent.getBooleanExtra(EXTRA_MAP_MODE, true);
        autoReset = intent.getBooleanExtra(EXTRA_AUTO_RESET, true);
        if (intent.hasExtra(EXTRA_DEST_LAT) && intent.hasExtra(EXTRA_DEST_LNG)) {
            destLat = intent.getDoubleExtra(EXTRA_DEST_LAT, 0.0);
            destLng = intent.getDoubleExtra(EXTRA_DEST_LNG, 0.0);
            hasDest = true;
            routeDirty = true;
        }
        statStatus = mapMode ? "Map mode active" : "Text mode active";
        handshakeRelay();
        startLocation();
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        try {
            if (locMgr != null) locMgr.removeUpdates(this);
        } catch (Throwable ignored) {
        }
        if (brouter != null) brouter.unbind();
        bg.shutdownNow();
        statStatus = "Idle";
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return selfMessenger != null ? selfMessenger.getBinder() : null;
    }

    private void handshakeRelay() {
        Intent bind = new Intent(ACTION_BIND_RELAY);
        bind.setPackage("com.xiaomi.wearable");
        bind.putExtra(EXTRA_MESSENGER, selfMessenger);
        sendBroadcast(bind);
    }

    private boolean handleRelayMsg(Message msg) {
        if (msg.what == MSG_HELLO && msg.replyTo != null) {
            relayOut = msg.replyTo;
            sendRelayJson(mapMode ? "{\"t\":\"cfg\",\"view\":\"map\"}" : "{\"t\":\"cfg\",\"view\":\"text\"}");
            return true;
        }
        if (msg.what == MSG_BAND_JSON && msg.obj instanceof String) {
            onBandJson((String) msg.obj);
            return true;
        }
        return false;
    }

    private void onBandJson(String raw) {
        try {
            JSONObject obj = new JSONObject(raw);
            String t = obj.optString("t");
            if ("view".equals(t)) {
                mapMode = "map".equals(obj.optString("m"));
                if (mapMode) protocol.resetSession();
            } else if ("imgok".equals(t)) {
                long id = obj.optLong("id", -1L);
                if (id == activeImgId) {
                    activeImgId = -1L;
                    activeImgInFlight = 0;
                    inFlightChunks.clear();
                }
            } else if ("imgerr".equals(t)) {
                activeImgId = -1L;
                activeImgInFlight = 0;
                inFlightChunks.clear();
            } else if ("imgack".equals(t)) {
                if (activeImgInFlight > 0) activeImgInFlight--;
                pumpChunks();
            } else if ("mapreq".equals(t)) {
                String why = obj.optString("why", "stale");
                Location last = lastKnown();
                if (last != null && mapMode) {
                    maybePushMap(last, true, why);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private void startLocation() {
        if (locMgr == null) return;
        try {
            locMgr.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1_000L, 0f, this, Looper.getMainLooper());
        } catch (SecurityException se) {
            statStatus = "Location permission missing";
        } catch (Throwable ignored) {
        }
    }

    private Location lastKnown() {
        if (locMgr == null) return null;
        try {
            return locMgr.getLastKnownLocation(LocationManager.GPS_PROVIDER);
        } catch (Throwable ignored) {
            return null;
        }
    }

    @Override
    public void onLocationChanged(Location loc) {
        if (!mapMode || loc == null) return;
        long now = System.currentTimeMillis();
        if (routeDirty && hasDest) {
            routeDirty = false;
            double fLat = loc.getLatitude();
            double fLng = loc.getLongitude();
            bg.execute(() -> {
                List<double[]> res = brouter.route(fLat, fLng, destLat, destLng, "motorcar");
                if (res != null && res.size() >= 2) {
                    main.post(() -> {
                        route = res;
                        statStatus = "Route: " + res.size() + " pts";
                    });
                } else {
                    // Direct line fallback when BRouter app/tiles are not yet installed
                    List<double[]> line = new ArrayList<>();
                    line.add(new double[]{fLat, fLng});
                    line.add(new double[]{destLat, destLng});
                    main.post(() -> {
                        route = line;
                        statStatus = "Direct line (install BRouter + .rd5 for roads)";
                    });
                }
            });
        }

        double brg = loc.hasBearing() ? loc.getBearing() : 0.0;
        double spd = loc.hasSpeed() ? loc.getSpeed() : 0.0;
        if (now - lastPosAt >= POS_MIN_GAP_MS) {
            lastPosAt = now;
            sendRelayJson(SparseMapProtocol.formatPosJson(loc.getLatitude(), loc.getLongitude(), brg, spd));
            statPos++;
        }
        maybePushMap(loc, false, "");
    }

    private void maybePushMap(Location loc, boolean forceReq, String reqWhy) {
        if (activeImgId != -1L) return;
        long now = System.currentTimeMillis();
        double brg = loc.hasBearing() ? loc.getBearing() : 0.0;
        double spd = loc.hasSpeed() ? loc.getSpeed() : 0.0;
        String why = protocol.shouldSendImage(
                loc.getLatitude(), loc.getLongitude(), brg, spd, false, forceReq, reqWhy, now);
        if (why.isEmpty()) return;

        AnchorMath.Anchor anchor = new AnchorMath.Anchor(
                loc.getLatitude(), loc.getLongitude(),
                AnchorMath.RX0, AnchorMath.RY0, brg, 1.125);
        List<double[]> routeSnap = new ArrayList<>(route);
        long imgId = (now / 100L) % 100_000_000L;
        protocol.recordImageSent(anchor, now);
        statImages = protocol.totalImages();
        statSessionImages = protocol.sessionImages();

        if (protocol.shouldResetConnection(hasDest ? (int) AnchorMath.distanceMeters(
                loc.getLatitude(), loc.getLongitude(), destLat, destLng) : 999, autoReset)) {
            sendRelayEmpty(MSG_RESET_REQUEST);
            protocol.resetSession();
            return;
        }

        bg.execute(() -> {
            byte[] jpg = renderer.render(anchor, routeSnap);
            List<String> chunks = SparseMapProtocol.buildImageChunks(imgId, jpg, anchor);
            main.post(() -> {
                activeImgId = imgId;
                activeImgInFlight = 0;
                inFlightChunks.clear();
                inFlightChunks.addAll(chunks);
                pumpChunks();
            });
        });
    }

    private void pumpChunks() {
        while (activeImgInFlight < SparseMapProtocol.WINDOW_SIZE && !inFlightChunks.isEmpty()) {
            String next = inFlightChunks.pollFirst();
            if (next != null) {
                activeImgInFlight++;
                sendRelayJson(next);
            }
        }
    }

    private void sendRelayJson(String json) {
        Messenger out = relayOut;
        if (out == null) return;
        try {
            Message m = Message.obtain(null, MSG_RELAY_JSON, json);
            out.send(m);
        } catch (Throwable ignored) {
            relayOut = null;
        }
    }

    private void sendRelayEmpty(int what) {
        Messenger out = relayOut;
        if (out == null) return;
        try {
            out.send(Message.obtain(null, what));
        } catch (Throwable ignored) {
            relayOut = null;
        }
    }

    private void createChannel() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) {
            nm.createNotificationChannel(new NotificationChannel(
                    CHANNEL_ID, "Map Companion", NotificationManager.IMPORTANCE_LOW));
        }
    }

    private Notification buildNotif(String text) {
        return new Notification.Builder(this, CHANNEL_ID)
                .setContentTitle("Band Map Companion")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.ic_menu_compass)
                .build();
    }

    @Override
    public void onProviderEnabled(String provider) {
    }

    @Override
    public void onProviderDisabled(String provider) {
    }

    @Override
    public void onStatusChanged(String provider, int status, Bundle extras) {
    }
}
