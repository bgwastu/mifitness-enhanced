package net.wastu.mifitness.enhanced;

import android.app.Application;
import android.app.Notification;
import android.content.BroadcastReceiver;
import android.content.ComponentCallbacks;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.text.format.DateFormat;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Drives net.wastu.mifitness.nav on connected Xiaomi wearables from Google Maps' Wear OS Data
 * Layer hook (primary: exact route polyline, live GPS, turn meters, icon) with automatic
 * fallback to ProgressStyle notifications when the Wear OS hook is inactive (>15 s).
 */
final class NavigationBridge {

    private static final String TAG = "MiFitnessEnhanced/Nav";
    private static final String MAPS_PKG = "com.google.android.apps.maps";
    private static final String OLD_OMB_NAV_PKG = "club.touchtech.openmemeband.nav";
    private static final String SELF_PKG = "net.wastu.mifitness.enhanced";
    private static final String STATE_PREFS = "mifitness_enhanced_nav_state";
    private static final String KEY_LAUNCHED_SESSION = "launched_session_id";
    private static final String ROUTE_CACHE_FILE = "mfe_last_route.bin";

    private static final String EXTRA_CHIP = "android.shortCriticalText";
    private static final String EXTRA_PKG = "param_basic_info_package_name";
    private static final String EXTRA_FP = "param_basic_info_fingerprint";
    private static final String EXTRA_CONTENT = "param_basic_info_content";

    private static final int PACKET_APP_STATUS_REQUEST = 6;
    private static final int PACKET_APP_MESSAGE = 9;
    private static final int CORE_CALL_TYPE_WEAR_PACKET = 101;
    private static final long CAP_VIBRATION_PLAY = 0x800L;
    private static final int DOTS = 15;
    private static final int ICON_PX = 96;
    private static final int GRID = 32;
    private static final long MIN_GAP_MS = 1_500L;
    private static final long ACTIVE_WINDOW_MS = 30_000L;
    private static final long WEAR_FRESH_MS = 15_000L;
    private static final long POS_MIN_GAP_MS = 150L;
    private static final long IMG_TIMEOUT_MS = 2_000L;
    private static final long TRIP_STALE_MS = 60_000L;
    private static final long TRIP_WATCHDOG_INTERVAL_MS = 5_000L;
    private static final long NO_GPS_MS = 25_000L;
    private static final double OFF_ROUTE_METERS = 25.0;
    private static final long OFF_ROUTE_HOLD_MS = 2_000L;
    private static final double MIN_COURSE_MOVE_M = 1.8;
    private static final double MOVE_BEARING_SPEED_MPS = 0.6;
    private static final double DOPPLER_MIN_SPEED_MPS = 0.8;
    private static final long DOPPLER_FRESH_MS = 3_000L;

    private static final Pattern TURN_VERB_PREFIX = Pattern.compile(
            "^(?:at\\s+the\\s+roundabout,?\\s+|di\\s+bundaran,?\\s+)?(?:turn|exit|take|slight(?:ly)?|sharp(?:ly)?|keep|stay|bear|continue|go|belok(?:\\s+(?:tajam|sedikit))?|keluar|tetap|ambil|serong|lurus)\\b.*?(?:\\b(?:onto|into|on|ke|menuju|di)\\s+)(.+)$",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern LEADING_DISTANCE = Pattern.compile(
            "^\\s*\\d+(?:[.,]\\d+)?\\s*(?:m|km|ft|mi|yd)\\b\\s*[\\u00b7,\\-\\u2013]?",
            Pattern.CASE_INSENSITIVE
    );

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService MAP_EXEC = Executors.newSingleThreadExecutor();
    private static final MapRenderer MAP_RENDERER = new MapRenderer();
    private static final SparseMapProtocol MAP_PROTO = new SparseMapProtocol();

    private static ClassLoader classLoader;
    private static XmsLookup xms;
    private static Object launchCallback;
    private static Object sendCallback;
    private static Object coreCallback;
    private static boolean xmsReady;
    private static boolean receiverRegistered;

    // Mutable navigation state is touched only on MAIN
    private static Context appContext;
    private static Object cachedModel;
    private static String cachedDid;
    private static byte[] navFingerprint;
    private static int installedVersionCode = -1;
    private static boolean queryingApps;
    private static boolean pendingLaunch;
    private static boolean pendingStatusReply;
    private static boolean pendingPostInstallVerify;
    private static boolean oldNavUninstallSent;
    private static int autoInstallTriedVc = -1;
    private static int autoCheckRetries;
    private static boolean installingRpk;
    private static String installStep = "";
    private static int installCur;
    private static int installMax;
    private static String installError = "";
    private static long lastBandActivityAt;
    private static long lastWearOsAt;
    private static long lastPosAt;
    private static Boolean cachedVib259Supported;

    private static String activeSessionId;
    private static long activeSessionStartedAt;
    private static String activeNotifKey;
    private static String currentNotifInstr = "";
    private static long lastTripSignalAt;
    private static Step currentStep;
    private static String currentTrafficColor = "";
    private static List<String> currentTrafficDots;
    private static String lastTrafficLog = "";
    private static IconData currentIcon;
    private static String iconSentKey;
    private static String lastSentCore;
    private static long lastSentAt;
    private static boolean dirty;
    private static boolean sendScheduled;
    private static String lastVibKey;
    private static IconClassifier.Maneuver lastVibManeuver;
    private static long lastVibAt;
    private static int lastVibTurnM = -1;
    private static boolean offRouteVibSent;
    private static String pendingVibCue = "";

    private static double[] currentRoute;
    private static long routeCacheTriedSid;
    private static boolean routeDirty;
    private static boolean hasRouteInfo;
    private static double lastRouteBrg;
    private static double lastSegBrg;
    private static double lastProjLat;
    private static double lastProjLng;
    private static double lastCrossTrackM;
    private static double dispLat;
    private static double dispLng;
    private static boolean hasDispLoc;
    private static double lastMapBrg;
    private static AnchorMath.View lastView = new AnchorMath.View(AnchorMath.DEFAULT_MPP, AnchorMath.RX0, false);
    private static double zoomSpd = 6.0;
    private static long lastZoomChangeAt;
    private static int bandScreenH = AnchorMath.DEFAULT_PAGE_H;
    private static int polyTurnMeters = -1;
    private static int polyRemMeters = -1;
    private static double polyTurnAngleDeg;
    private static String secondTurnCue = "";
    private static double lastLat, lastLng, lastBrg, lastSpd, lastGpsBrg;
    private static double courseAnchorLat, courseAnchorLng;
    private static boolean hasCourseAnchor;
    private static double lastMoveBrg;
    private static boolean hasMoveBrg;
    private static double lastDopplerBrg;
    private static long lastDopplerAt;
    private static boolean passiveLocRegistered;
    private static LocationListener passiveLocListener;
    private static boolean hasLastLoc;
    private static long lastLocAt;
    private static long noLocSince;
    private static boolean lastNoGpsSent;
    private static long offRouteSince;
    private static boolean offRoute;
    private static long nextImgSeq = System.currentTimeMillis() / 100L;
    private static long lastStateLogAt;
    private static long lastRouteReqAt;
    private static String lastCueLog = "";
    private static boolean bandReady;
    private static boolean lastFrameHadTiles;
    private static boolean refreshWhenIdle;
    private static long activeImgId = -1L;
    private static long activeImgStartedAt;
    private static int activeImgInFlight;
    private static String activeImgWhy = "";
    private static int lastThemeMode = -1;
    private static boolean themeCbRegistered;
    private static final ArrayDeque<String> pendingChunks = new ArrayDeque<>();

    private static final Runnable SEND_RUNNABLE = NavigationBridge::runScheduledSend;
    private static final Runnable TRIP_WATCHDOG = NavigationBridge::checkTripStale;

    static void install(ClassLoader cl, String sourceDir) {
        classLoader = cl;
        xms = XmsLookup.resolve(cl, null, sourceDir);
        if (xms == null) {
            return;
        }
        try {
            launchCallback = makeXmsCallback(cl, "launchApp");
            sendCallback = makeXmsCallback(cl, "sendPhoneMessage");
            coreCallback = makeCoreCallback(cl);

            // Some wearables report isSupportThirdPartyApp=false in Mi Fitness 3.60.0i, which makes
            // XmsComponent$XmsDataHandler silently drop all 20/6 and 20/9 packets.
            if (xms.isSupportThirdPartyApp != null) {
                XposedCtx.hook(xms.isSupportThirdPartyApp, chain -> Boolean.TRUE);
                XposedCtx.log(TAG, "Hooked DeviceModelExtKt.isSupportThirdPartyApp -> true");
            }

            XposedCtx.hookMethod(xms.xmsServiceClass, "onCreate", new Class<?>[0], chain -> {
                Object res = chain.proceed();
                Context ctx = ((android.app.Service) chain.getThisObject()).getApplicationContext();
                MAIN.post(() -> {
                    appContext = ctx;
                    ensureReceiver(ctx);
                });
                return res;
            });

            XposedCtx.hookMethod(Application.class, "onCreate", new Class<?>[0], chain -> {
                Object res = chain.proceed();
                Application app = (Application) chain.getThisObject();
                String proc = Build.VERSION.SDK_INT >= 28 ? Application.getProcessName() : "";
                if (proc.endsWith(":device")) {
                    MAIN.post(() -> {
                        if (appContext == null) appContext = app;
                        ensureReceiver(app);
                    });
                }
                return res;
            });

            XposedCtx.hookMethod(xms.xmsServiceClass, "isServiceConnected",
                    new Class<?>[]{String.class}, chain -> {
                        if (NavConfig.BAND_APP_PKG.equals(chain.getArg(0))) {
                            return Boolean.TRUE;
                        }
                        return chain.proceed();
                    });

            XposedCtx.hookMethod(xms.xmsServiceClass, "handlePacket",
                    new Class<?>[]{xms.deviceModelClass, Intent.class, int.class}, chain -> {
                        try {
                            Intent intent = (Intent) chain.getArg(1);
                            if (intent != null) {
                                int type = (int) chain.getArg(2);
                                String pkg = intent.getStringExtra(EXTRA_PKG);
                                if ((type == PACKET_APP_STATUS_REQUEST || type == PACKET_APP_MESSAGE)
                                        && NavConfig.BAND_APP_PKG.equals(pkg)) {
                                    Object model = chain.getArg(0);
                                    byte[] fp = type == PACKET_APP_STATUS_REQUEST ? intent.getByteArrayExtra(EXTRA_FP) : null;
                                    byte[] content = type == PACKET_APP_MESSAGE ? intent.getByteArrayExtra(EXTRA_CONTENT) : null;
                                    MAIN.post(() -> {
                                        rememberModel(model);
                                        lastBandActivityAt = System.currentTimeMillis();
                                        if (fp != null && fp.length > 0) {
                                            navFingerprint = fp.clone();
                                        }
                                        if (type == PACKET_APP_STATUS_REQUEST) {
                                            XposedCtx.log(TAG, "Band asked status for " + NavConfig.BAND_APP_PKG);
                                        } else {
                                            onBandMessage(content);
                                        }
                                    });
                                    if (type == PACKET_APP_MESSAGE) {
                                        return null;
                                    }
                                }
                            }
                        } catch (Throwable t) {
                            XposedCtx.logErr(TAG, "handlePacket hook failed", t);
                        }
                        return chain.proceed();
                    });

            xmsReady = true;
            XposedCtx.log(TAG, "Hooked " + xms.xmsServiceClass.getName() + " for " + NavConfig.BAND_APP_PKG);
        } catch (Throwable t) {
            XposedCtx.logErr(TAG, "Error hooking WearableXmsService", t);
        }
    }

    private static void ensureReceiver(Context ctx) {
        if (receiverRegistered || ctx == null) return;
        String proc = Build.VERSION.SDK_INT >= 28 ? Application.getProcessName() : "";
        if (!proc.endsWith(":device")) return;
        receiverRegistered = true;
        MAP_RENDERER.setCacheDir(ctx.getCacheDir());
        IntentFilter filter = new IntentFilter();
        filter.addAction(MapsWearHook.ACTION_ROUTE);
        filter.addAction(MapsWearHook.ACTION_GUIDANCE);
        filter.addAction(MapsWearHook.ACTION_STOPPED);
        filter.addAction(SettingsActivity.ACTION_INSTALL_RPK);
        filter.addAction(SettingsActivity.ACTION_QUERY_STATUS);

        BroadcastReceiver rx = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent intent) {
                if (intent == null || intent.getAction() == null) return;
                String action = intent.getAction();
                String from = Build.VERSION.SDK_INT >= 34 ? getSentFromPackage() : null;

                if (SettingsActivity.ACTION_QUERY_STATUS.equals(action)) {
                    if (Build.VERSION.SDK_INT >= 34 && !SELF_PKG.equals(from)) return;
                    MAIN.post(NavigationBridge::handleStatusQuery);
                    return;
                }

                if (SettingsActivity.ACTION_INSTALL_RPK.equals(action)) {
                    if (Build.VERSION.SDK_INT >= 34 && !SELF_PKG.equals(from)) return;
                    byte[] rpk = intent.getByteArrayExtra("rpk");
                    String pkg = intent.getStringExtra("pkg");
                    int vc = intent.getIntExtra("vc", 1);
                    MAIN.post(() -> handleInstallRequest(pkg, vc, rpk));
                    return;
                }

                if (Build.VERSION.SDK_INT >= 34 && !MAPS_PKG.equals(from)) return;
                if (!xmsReady) return;

                if (MapsWearHook.ACTION_ROUTE.equals(action)) {
                    onWearRoute(intent);
                } else if (MapsWearHook.ACTION_GUIDANCE.equals(action)) {
                    onWearGuidance(intent);
                } else if (MapsWearHook.ACTION_STOPPED.equals(action)) {
                    onWearStopped();
                }
            }
        };
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                ctx.registerReceiver(rx, filter, Context.RECEIVER_EXPORTED);
            } else {
                ctx.registerReceiver(rx, filter);
            }
            XposedCtx.log(TAG, "Registered direct Maps + RPK receiver");
            lastThemeMode = isLightMode() ? 1 : 0;
            registerThemeCallback(ctx);
            scheduleAutoCheck(5_000L);
        } catch (Throwable t) {
            receiverRegistered = false;
            XposedCtx.logErr(TAG, "Failed registering receiver", t);
        }
    }

    static boolean isLightMode() {
        try {
            int mask = Resources.getSystem().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
            return mask == Configuration.UI_MODE_NIGHT_NO;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void registerThemeCallback(Context ctx) {
        if (themeCbRegistered || ctx == null) return;
        themeCbRegistered = true;
        try {
            ctx.registerComponentCallbacks(new ComponentCallbacks() {
                @Override
                public void onConfigurationChanged(Configuration newConfig) {
                    MAIN.post(NavigationBridge::syncTheme);
                }

                @Override
                public void onLowMemory() {
                }
            });
        } catch (Throwable t) {
            themeCbRegistered = false;
            XposedCtx.logErr(TAG, "Failed registering theme callback", t);
        }
    }

    private static void syncTheme() {
        int cur = isLightMode() ? 1 : 0;
        if (lastThemeMode == -1) {
            lastThemeMode = cur;
            return;
        }
        if (cur == lastThemeMode) return;
        lastThemeMode = cur;
        XposedCtx.log(TAG, "Theme changed -> " + (cur == 1 ? "light" : "dark"));
        if (activeSessionId == null) return;
        if (currentStep != null && bandReady) {
            resetSendCache();
            sendNow();
        }
        if (bandReady && canRenderMap()) {
            activeImgId = -1L;
            activeImgStartedAt = 0L;
            activeImgInFlight = 0;
            pendingChunks.clear();
            MAP_PROTO.resetSession();
            maybePushMap(true, "none");
        }
    }

    private static String stateJson(String type) {
        return "{\"t\":\"" + type + "\",\"th\":" + (isLightMode() ? 1 : 0) + "}";
    }

    private static void scheduleAutoCheck(long delayMs) {
        MAIN.postDelayed(() -> {
            if (installingRpk) return;
            Object model = resolveModel();
            if (model == null) {
                if (autoCheckRetries < 6) {
                    autoCheckRetries++;
                    scheduleAutoCheck(10_000L);
                }
                return;
            }
            if (!queryingApps && autoInstallTriedVc != NavConfig.BAND_APP_VERSION_CODE) {
                queryInstalledApps(model);
            }
        }, delayMs);
    }

    private static void maybeAutoInstallAsync(boolean installed, int currentVc) {
        if (installingRpk) {
            XposedCtx.log(TAG, "Auto-install skipped: install already running");
            return;
        }
        if (activeSessionId != null) {
            XposedCtx.log(TAG, "Auto-install deferred: trip active");
            return;
        }
        if (installed && currentVc >= NavConfig.BAND_APP_VERSION_CODE) {
            autoInstallTriedVc = NavConfig.BAND_APP_VERSION_CODE;
            return;
        }
        if (autoInstallTriedVc == NavConfig.BAND_APP_VERSION_CODE) {
            XposedCtx.log(TAG, "Auto-install skipped: already tried vc=" + autoInstallTriedVc);
            return;
        }
        autoInstallTriedVc = NavConfig.BAND_APP_VERSION_CODE;
        io.github.libxposed.api.XposedModule mod = XposedCtx.module();
        if (mod == null) {
            XposedCtx.log(TAG, "Auto-install skipped: module handle null");
            return;
        }
        String apkPath;
        try {
            apkPath = mod.getModuleApplicationInfo().sourceDir;
        } catch (Throwable t) {
            XposedCtx.logErr(TAG, "Cannot locate module APK for auto-install", t);
            return;
        }
        if (apkPath == null || apkPath.isEmpty()) {
            XposedCtx.log(TAG, "Auto-install skipped: empty module sourceDir");
            return;
        }
        XposedCtx.log(TAG, "Auto-installing " + NavConfig.BAND_APP_PKG + " "
                + NavConfig.BAND_APP_VERSION_NAME + " (current vc=" + (installed ? currentVc : -1) + ")");
        new Thread(() -> {
            byte[] rpk = readBundledRpk(apkPath);
            if (rpk == null || rpk.length == 0) {
                XposedCtx.log(TAG, "Auto-install aborted: assets/mfe-nav.rpk missing");
                return;
            }
            MAIN.post(() -> {
                if (!installingRpk && activeSessionId == null && resolveModel() != null) {
                    handleInstallRequest(NavConfig.BAND_APP_PKG, NavConfig.BAND_APP_VERSION_CODE, rpk);
                }
            });
        }, "mfe-auto-install").start();
    }

    private static byte[] readBundledRpk(String apkPath) {
        try (java.util.zip.ZipFile zf = new java.util.zip.ZipFile(apkPath)) {
            java.util.zip.ZipEntry entry = zf.getEntry("assets/mfe-nav.rpk");
            if (entry == null) return null;
            try (java.io.InputStream in = zf.getInputStream(entry);
                 java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(160_000)) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
                return out.toByteArray();
            }
        } catch (Throwable t) {
            XposedCtx.logErr(TAG, "Failed reading assets/mfe-nav.rpk", t);
            return null;
        }
    }

    private static void onWearRoute(Intent i) {
        long sid = i.getLongExtra("sid", 0L);
        double[] poly = i.getDoubleArrayExtra("poly");
        MAIN.post(() -> {
            long now = System.currentTimeMillis();
            lastWearOsAt = now;
            if (activeSessionId != null) lastTripSignalAt = now;
            if (poly != null && poly.length >= 4) {
                currentRoute = poly;
                routeCacheTriedSid = sid;
                routeDirty = true;
                saveRouteCache(sid, poly);
                XposedCtx.log(TAG, "Wear route received: " + (poly.length / 2) + " pts (sid=" + sid + ")");
                if (hasLastLoc) {
                    maybePushMap(false, "");
                }
            }
        });
    }

    private static void onWearGuidance(Intent i) {
        long sid = i.getLongExtra("sid", 0L);
        boolean hasLoc = i.getBooleanExtra("hasLoc", false);
        double lat = i.getDoubleExtra("lat", 0.0);
        double lng = i.getDoubleExtra("lng", 0.0);
        double brg = i.getDoubleExtra("brg", 0.0);
        double spd = i.getDoubleExtra("spd", 0.0);
        String dist = safeStr(i.getStringExtra("dist"));
        String eta = safeStr(i.getStringExtra("eta"));
        String instr = safeStr(i.getStringExtra("instr"));
        int turnM = i.getIntExtra("turnM", -1);
        int remS = i.getIntExtra("remS", -1);
        int remM = i.getIntExtra("remM", -1);
        byte[] iconPng = i.getByteArrayExtra("icon");

        IconData decodedIcon = decodePngIcon(iconPng);
        MAIN.post(() -> {
            long now = System.currentTimeMillis();
            lastWearOsAt = now;
            lastTripSignalAt = now;
            if (decodedIcon != null) currentIcon = decodedIcon;
            IconData useIcon = decodedIcon != null ? decodedIcon : currentIcon;
            String effectiveInstr = pickEffectiveInstruction(instr, currentNotifInstr);
            IconClassifier.Maneuver m = (IconClassifier.isArrivalText(dist) || IconClassifier.isArrivalText(effectiveInstr))
                    ? IconClassifier.Maneuver.DESTINATION
                    : IconClassifier.classify(
                            effectiveInstr,
                            useIcon != null ? useIcon.pixels : null,
                            useIcon != null ? useIcon.size : 0,
                            useIcon != null ? useIcon.size : 0,
                            remM);
            List<String> etaList = new ArrayList<>(1);
            if (!eta.isEmpty()) etaList.add(eta);
            Step next = new Step(dist, instr, etaList, -1, remM, remS, turnM,
                    useIcon != null ? useIcon.key : null, m, currentTrafficDots);
            String sessionId = "wear:" + sid;
            boolean starting = activeSessionId == null || !activeSessionId.equals(sessionId);
            activeSessionId = sessionId;
            if (starting) {
                resetForNewTrip(sessionId);
                ensureReadyAndLaunch();
            }
            if (currentRoute == null && routeCacheTriedSid != sid) {
                routeCacheTriedSid = sid;
                double[] cached = loadRouteCache(sid);
                if (cached != null) {
                    currentRoute = cached;
                    routeDirty = true;
                    XposedCtx.log(TAG, "Restored cached route: " + (cached.length / 2) + " pts (sid=" + sid + ")");
                }
            }
            currentStep = next;
            syncTheme();
            maybeTriggerVibration(next);
            scheduleSend();

            if (hasLoc) {
                applyLocationFix(lat, lng, spd, false, 0.0, now);
                if (currentRoute == null && appContext != null && now - lastRouteReqAt >= 5_000L) {
                    lastRouteReqAt = now;
                    requestRouteFromMaps(appContext);
                }
                if (now - lastStateLogAt >= 5_000L) {
                    lastStateLogAt = now;
                    XposedCtx.log(TAG, String.format(Locale.ROOT,
                            "Guidance: spd=%.1f xtk=%.1f dopBrg=%.0f moveBrg=%.0f segBrg=%.0f mapBrg=%.0f turnM=%d polyTurnM=%d cue=%s",
                            lastSpd, hasRouteInfo ? lastCrossTrackM : -1.0,
                            (now - lastDopplerAt <= DOPPLER_FRESH_MS) ? lastDopplerBrg : -1.0,
                            hasMoveBrg ? lastMoveBrg : -1.0, hasRouteInfo ? lastSegBrg : -1.0,
                            lastMapBrg, turnM, polyTurnMeters, m.cueCode));
                }
            } else if (noLocSince == 0L) {
                noLocSince = now;
            }
        });
    }

    private static void applyLocationFix(double lat, double lng, double spd,
                                         boolean hasDopplerBrg, double dopplerBrg, long now) {
        lastLat = lat;
        lastLng = lng;
        lastLocAt = now;
        noLocSince = 0L;
        if (lastNoGpsSent) {
            lastNoGpsSent = false;
            scheduleSend();
        }
        if (!hasCourseAnchor) {
            courseAnchorLat = lat;
            courseAnchorLng = lng;
            hasCourseAnchor = true;
        } else {
            double moved = AnchorMath.distanceMeters(courseAnchorLat, courseAnchorLng, lat, lng);
            if (moved >= MIN_COURSE_MOVE_M) {
                lastMoveBrg = AnchorMath.bearingDeg(courseAnchorLat, courseAnchorLng, lat, lng);
                hasMoveBrg = true;
                courseAnchorLat = lat;
                courseAnchorLng = lng;
            }
        }
        lastSpd = Double.isFinite(spd) ? Math.max(0.0, spd) : 0.0;
        if (lastSpd >= 2.0) zoomSpd = lastSpd;
        if (hasDopplerBrg && lastSpd >= DOPPLER_MIN_SPEED_MPS && Double.isFinite(dopplerBrg)) {
            lastDopplerBrg = AnchorMath.normAngle(dopplerBrg);
            lastDopplerAt = now;
        }
        hasLastLoc = true;
        updateRouteState(now);
        boolean snapToRoute = hasRouteInfo && !offRoute && lastCrossTrackM <= OFF_ROUTE_METERS;
        dispLat = snapToRoute ? lastProjLat : lastLat;
        dispLng = snapToRoute ? lastProjLng : lastLng;
        hasDispLoc = true;

        // Pure GNSS Doppler / movement heading -- never read rawBrg (poisoned by pocketed phone compass).
        boolean hasRawHeading = false;
        double rawHeading = 0.0;
        if (lastSpd >= DOPPLER_MIN_SPEED_MPS && lastDopplerAt > 0L && now - lastDopplerAt <= DOPPLER_FRESH_MS) {
            rawHeading = lastDopplerBrg;
            hasRawHeading = true;
        } else if (hasMoveBrg && lastSpd >= MOVE_BEARING_SPEED_MPS) {
            rawHeading = lastMoveBrg;
            hasRawHeading = true;
        }

        if (snapToRoute) {
            // Lock arrow and map onto the current road segment unless heading turns >45 deg off it.
            if (hasRawHeading && Math.abs(AnchorMath.signedAngle(rawHeading - lastSegBrg)) > 45.0) {
                lastGpsBrg = rawHeading;
            } else {
                lastGpsBrg = lastSegBrg;
            }
        } else if (hasRawHeading) {
            lastGpsBrg = rawHeading;
        } else if (hasRouteInfo) {
            lastGpsBrg = lastRouteBrg;
        } else if (hasMoveBrg) {
            lastGpsBrg = lastMoveBrg;
        }
        lastMapBrg = lastGpsBrg;
        lastBrg = lastGpsBrg;
        if (bandReady) {
            if (now - lastPosAt >= POS_MIN_GAP_MS) {
                lastPosAt = now;
                sendJson(SparseMapProtocol.formatPosJson(dispLat, dispLng, lastBrg, lastSpd));
            }
            maybePushMap(false, "");
        }
    }

    private static void registerPassiveLocation() {
        if (passiveLocRegistered || appContext == null) return;
        try {
            LocationManager lm = (LocationManager) appContext.getSystemService(Context.LOCATION_SERVICE);
            if (lm == null) return;
            if (passiveLocListener == null) {
                passiveLocListener = loc -> {
                    if (activeSessionId == null || loc == null) return;
                    long now = System.currentTimeMillis();
                    if (loc.getTime() > 0L && now - loc.getTime() > 5_000L) return;
                    double spd = loc.hasSpeed() ? loc.getSpeed() : lastSpd;
                    boolean hasBear = loc.hasBearing() && spd >= DOPPLER_MIN_SPEED_MPS;
                    double bear = hasBear ? loc.getBearing() : 0.0;
                    MAIN.post(() -> {
                        if (activeSessionId == null) return;
                        applyLocationFix(loc.getLatitude(), loc.getLongitude(), spd, hasBear, bear, now);
                    });
                };
            }
            lm.requestLocationUpdates(LocationManager.PASSIVE_PROVIDER, 0L, 0f, passiveLocListener, Looper.getMainLooper());
            passiveLocRegistered = true;
        } catch (Throwable ignored) {
            passiveLocRegistered = false;
        }
    }

    private static void unregisterPassiveLocation() {
        if (!passiveLocRegistered || appContext == null || passiveLocListener == null) return;
        try {
            LocationManager lm = (LocationManager) appContext.getSystemService(Context.LOCATION_SERVICE);
            if (lm != null) lm.removeUpdates(passiveLocListener);
        } catch (Throwable ignored) {
        }
        passiveLocRegistered = false;
    }

    private static void requestRouteFromMaps(Context ctx) {
        try {
            Intent req = new Intent(MapsWearHook.ACTION_REQUEST_ROUTE).setPackage(MAPS_PKG);
            if (Build.VERSION.SDK_INT >= 34) {
                android.os.Bundle opts = android.app.BroadcastOptions.makeBasic()
                        .setShareIdentityEnabled(true).toBundle();
                ctx.sendBroadcast(req, null, opts);
            } else {
                ctx.sendBroadcast(req);
            }
            XposedCtx.log(TAG, "Requested active route corridor from Google Maps");
        } catch (Throwable t) {
            XposedCtx.logErr(TAG, "requestRouteFromMaps failed", t);
        }
    }

    private static void onWearStopped() {
        MAIN.post(() -> {
            if (activeSessionId == null) return;
            XposedCtx.log(TAG, "Wear OS navigation stopped");
            endSession();
        });
    }

    static boolean isNavigationNotification(StatusBarNotification sbn) {
        if (!xmsReady || sbn == null || !MAPS_PKG.equals(sbn.getPackageName())) {
            return false;
        }
        Notification n = sbn.getNotification();
        if (n == null || n.extras == null) return false;
        String title = str(n.extras, Notification.EXTRA_TITLE);
        String text = str(n.extras, Notification.EXTRA_TEXT);
        String sub = str(n.extras, Notification.EXTRA_SUB_TEXT).replace('\u00a0', ' ').trim();
        boolean isNav = Notification.CATEGORY_NAVIGATION.equals(n.category) || splitNonEmpty(sub, '\u00b7').length >= 3;
        return isNav && (!title.isEmpty() || !text.isEmpty());
    }

    static void onNavigationPosted(NotificationListenerService listener, StatusBarNotification sbn) {
        Context ctx = listener.getApplicationContext();
        MAIN.post(() -> {
            appContext = ctx;
            ensureReceiver(ctx);
        });
        // Track active notification key even while Wear OS feed is active so closing Maps closes the watch app.
        Notification n = sbn.getNotification();
        if (n == null || n.extras == null) return;
        String key = sbn.getKey();
        // Always extract live traffic segment color and maneuver text from ProgressStyle, even while Wear OS is active.
        TrafficInfo traffic = extractTraffic(n.extras);
        Step parsed = parseStep(n.extras);
        MAIN.post(() -> {
            activeNotifKey = key;
            currentNotifInstr = parsed.instruction;
            if (activeSessionId != null) lastTripSignalAt = System.currentTimeMillis();
            if (traffic != null) {
                currentTrafficColor = traffic.currentHex;
                currentTrafficDots = traffic.dots;
                if (!traffic.summary.equals(lastTrafficLog)) {
                    lastTrafficLog = traffic.summary;
                    XposedCtx.log(TAG, "Traffic updated: " + traffic.summary);
                }
            }
            if (activeSessionId != null && currentStep != null
                    && System.currentTimeMillis() - lastWearOsAt < WEAR_FRESH_MS) {
                String eff = pickEffectiveInstruction(currentStep.instruction, currentNotifInstr);
                if (!eff.equals(currentStep.instruction)) {
                    IconClassifier.Maneuver m = IconClassifier.classify(
                            eff,
                            currentIcon != null ? currentIcon.pixels : null,
                            currentIcon != null ? currentIcon.size : 0,
                            currentIcon != null ? currentIcon.size : 0,
                            currentStep.remainingMeters);
                    if (m != currentStep.maneuver) {
                        currentStep = currentStep.withIconAndManeuver(currentStep.iconKey, m);
                        maybeTriggerVibration(currentStep);
                    }
                }
                scheduleSend();
            }
        });
        if (System.currentTimeMillis() - lastWearOsAt < WEAR_FRESH_MS) {
            return;
        }
        IconData ic = renderIcon(ctx, n);
        MAIN.post(() -> {
            if (System.currentTimeMillis() - lastWearOsAt < WEAR_FRESH_MS) {
                return;
            }
            // Don't let a notification refresh during a long red light wipe active Wear OS state (moveBrg, route, map anchor).
            if (activeSessionId != null && activeSessionId.startsWith("wear:")) {
                return;
            }
            lastTripSignalAt = System.currentTimeMillis();
            if (ic != null) currentIcon = ic;
            IconData useIcon = ic != null ? ic : currentIcon;
            IconClassifier.Maneuver m = IconClassifier.classify(
                    parsed.instruction,
                    useIcon != null ? useIcon.pixels : null,
                    useIcon != null ? useIcon.size : 0,
                    useIcon != null ? useIcon.size : 0,
                    parsed.remainingMeters);
            Step next = parsed.withIconAndManeuver(useIcon != null ? useIcon.key : null, m);
            boolean starting = activeSessionId == null;
            activeSessionId = key;
            if (starting) {
                resetForNewTrip(key);
                ensureReadyAndLaunch();
            } else if (next.equals(currentStep)) {
                return;
            }
            currentStep = next;
            syncTheme();
            maybeTriggerVibration(next);
            scheduleSend();
        });
    }

    static void onNavigationRemoved(StatusBarNotification sbn) {
        if (!xmsReady || sbn == null || !MAPS_PKG.equals(sbn.getPackageName())) return;
        String key = sbn.getKey();
        Notification n = sbn.getNotification();
        boolean isNavCat = n != null && Notification.CATEGORY_NAVIGATION.equals(n.category);
        MAIN.post(() -> {
            if (activeSessionId == null) return;
            boolean matchesKey = activeNotifKey != null && activeNotifKey.equals(key);
            if (!matchesKey && !isNavCat) return;
            XposedCtx.log(TAG, "Navigation ended (notification removed)");
            endSession();
        });
    }

    private static void resetForNewTrip(String sessionId) {
        iconSentKey = null;
        lastSentCore = null;
        lastVibKey = null;
        lastVibManeuver = null;
        lastVibAt = 0L;
        lastVibTurnM = -1;
        offRouteVibSent = false;
        pendingVibCue = "";
        pendingChunks.clear();
        bandReady = false;
        lastFrameHadTiles = false;
        refreshWhenIdle = false;
        activeImgId = -1L;
        activeImgStartedAt = 0L;
        activeImgInFlight = 0;
        activeImgWhy = "";
        hasRouteInfo = false;
        polyTurnMeters = -1;
        polyRemMeters = -1;
        polyTurnAngleDeg = 0.0;
        secondTurnCue = "";
        hasCourseAnchor = false;
        hasMoveBrg = false;
        lastDopplerAt = 0L;
        lastLocAt = 0L;
        noLocSince = 0L;
        lastNoGpsSent = false;
        registerPassiveLocation();
        offRouteSince = 0L;
        offRoute = false;
        lastView = new AnchorMath.View(AnchorMath.DEFAULT_MPP, AnchorMath.RX0, false);
        zoomSpd = 6.0;
        lastZoomChangeAt = 0L;
        currentTrafficColor = "";
        currentTrafficDots = null;
        MAP_PROTO.resetSession();
        activeSessionStartedAt = System.currentTimeMillis();
        lastTripSignalAt = activeSessionStartedAt;
        MAIN.removeCallbacks(TRIP_WATCHDOG);
        MAIN.postDelayed(TRIP_WATCHDOG, TRIP_WATCHDOG_INTERVAL_MS);
        pendingLaunch = shouldAutoLaunch(sessionId);
        XposedCtx.log(TAG, "Navigation started (autoLaunch=" + pendingLaunch + ")");
    }

    private static void checkTripStale() {
        if (activeSessionId == null) return;
        long now = System.currentTimeMillis();
        long silent = now - lastTripSignalAt;
        if (silent > TRIP_STALE_MS) {
            XposedCtx.log(TAG, "Navigation ended (no trip updates for " + (silent / 1000L) + "s)");
            endSession();
            return;
        }
        boolean noGps = isNoGps(now);
        // Keep watch link (and vc=12 pos timer) alive when Maps throttles updates while stationary.
        if (bandReady) {
            if (hasLastLoc && !noGps && now - lastPosAt >= 4_500L) {
                lastPosAt = now;
                double pLat = hasDispLoc ? dispLat : lastLat;
                double pLng = hasDispLoc ? dispLng : lastLng;
                sendJson(SparseMapProtocol.formatPosJson(pLat, pLng, lastBrg, lastSpd));
            }
            sendJson("{\"t\":\"hb\"}");
        }
        if (noGps != lastNoGpsSent) {
            lastNoGpsSent = noGps;
            scheduleSend();
        }
        MAIN.postDelayed(TRIP_WATCHDOG, TRIP_WATCHDOG_INTERVAL_MS);
    }

    private static boolean isNoGps(long now) {
        if (noLocSince > 0L && now - noLocSince >= NO_GPS_MS) return true;
        return lastSpd >= 2.0 && lastLocAt > 0L && (now - lastLocAt > NO_GPS_MS);
    }

    private static void updateRouteState(long now) {
        if (currentRoute == null || currentRoute.length < 4 || !hasLastLoc) {
            hasRouteInfo = false;
            lastCrossTrackM = 0.0;
            hasDispLoc = false;
            polyTurnMeters = -1;
            polyTurnAngleDeg = 0.0;
            secondTurnCue = "";
            offRouteSince = 0L;
            offRoute = false;
            return;
        }
        AnchorMath.RouteInfo ri = AnchorMath.analyzeRoute(currentRoute, lastLat, lastLng);
        if (ri == null) {
            hasRouteInfo = false;
            return;
        }
        hasRouteInfo = true;
        lastRouteBrg = ri.routeBearingDeg;
        lastSegBrg = ri.segBearingDeg;
        lastProjLat = ri.projLat;
        lastProjLng = ri.projLng;
        lastCrossTrackM = ri.crossTrackM;
        polyTurnMeters = ri.nextTurnDistM;
        polyRemMeters = (int) Math.round(ri.remainingMeters);
        polyTurnAngleDeg = ri.nextTurnAngleDeg;
        secondTurnCue = ri.secondTurnCue;
        if (ri.crossTrackM > OFF_ROUTE_METERS) {
            if (offRouteSince == 0L) offRouteSince = now;
            offRoute = (now - offRouteSince >= OFF_ROUTE_HOLD_MS);
            if (offRoute && !offRouteVibSent) {
                offRouteVibSent = true;
                sendRawVibration(IconClassifier.OFF_ROUTE_PATTERN, "OFF_ROUTE", "offRoute");
            }
        } else {
            offRouteSince = 0L;
            offRoute = false;
            offRouteVibSent = false;
        }
    }

    private static void endSession() {
        MAIN.removeCallbacks(TRIP_WATCHDOG);
        clearLaunchedSession();
        activeSessionId = null;
        activeSessionStartedAt = 0L;
        activeNotifKey = null;
        currentNotifInstr = "";
        lastTripSignalAt = 0L;
        lastWearOsAt = 0L;
        lastBandActivityAt = 0L;
        currentStep = null;
        currentIcon = null;
        iconSentKey = null;
        lastSentCore = null;
        lastVibKey = null;
        lastVibManeuver = null;
        lastVibAt = 0L;
        lastVibTurnM = -1;
        offRouteVibSent = false;
        pendingVibCue = "";
        pendingLaunch = false;
        currentRoute = null;
        routeCacheTriedSid = 0L;
        deleteRouteCache();
        hasRouteInfo = false;
        lastCrossTrackM = 0.0;
        hasDispLoc = false;
        polyTurnMeters = -1;
        polyRemMeters = -1;
        polyTurnAngleDeg = 0.0;
        secondTurnCue = "";
        hasCourseAnchor = false;
        hasMoveBrg = false;
        lastDopplerAt = 0L;
        unregisterPassiveLocation();
        lastGpsBrg = 0.0;
        lastMapBrg = 0.0;
        lastBrg = 0.0;
        hasLastLoc = false;
        lastLocAt = 0L;
        noLocSince = 0L;
        lastNoGpsSent = false;
        offRouteSince = 0L;
        offRoute = false;
        lastView = new AnchorMath.View(AnchorMath.DEFAULT_MPP, AnchorMath.RX0, false);
        zoomSpd = 6.0;
        lastZoomChangeAt = 0L;
        bandReady = false;
        currentTrafficColor = "";
        currentTrafficDots = null;
        lastTrafficLog = "";
        pendingChunks.clear();
        activeImgId = -1L;
        activeImgStartedAt = 0L;
        activeImgInFlight = 0;
        activeImgWhy = "";
        dirty = false;
        if (sendScheduled) {
            MAIN.removeCallbacks(SEND_RUNNABLE);
            sendScheduled = false;
        }
        sendJson(stateJson("end"));
    }

    private static boolean shouldAutoLaunch(String sessionId) {
        if (System.currentTimeMillis() - lastBandActivityAt < ACTIVE_WINDOW_MS) {
            XposedCtx.log(TAG, "Band app active in last 30s, skipping 20/4 launch");
            return false;
        }
        if (sessionId != null && sessionId.equals(readLaunchedSession())) {
            XposedCtx.log(TAG, "Session already launched before restart, skipping 20/4 launch");
            return false;
        }
        return true;
    }

    private static void maybeTriggerVibration(Step s) {
        if (s.maneuver == IconClassifier.Maneuver.UNKNOWN || s.maneuver == IconClassifier.Maneuver.STRAIGHT) {
            return;
        }
        String dkey = IconClassifier.dedupKey(s.maneuver, s.instruction);
        if (dkey.equals(lastVibKey)) {
            return;
        }
        int leadMeters = (int) Math.max(70, Math.min(220, Math.round(lastSpd * 7.0)));
        int turnM = s.turnMeters >= 0 ? s.turnMeters : polyTurnMeters;
        boolean inWindow = s.maneuver == IconClassifier.Maneuver.DESTINATION
                || (turnM >= 0 ? turnM <= leadMeters : IconClassifier.isCloseDistance(s.distance, leadMeters));
        if (!inWindow) {
            return;
        }
        long now = System.currentTimeMillis();
        // Suppress duplicate buzz when Google Maps renames the same turn ("Turn left" -> road name) right after reroute.
        if (s.maneuver == lastVibManeuver && now - lastVibAt < 10_000L
                && (turnM < 0 || lastVibTurnM < 0 || turnM <= lastVibTurnM + 40)) {
            lastVibKey = dkey;
            return;
        }
        lastVibKey = dkey;
        lastVibManeuver = s.maneuver;
        lastVibAt = now;
        lastVibTurnM = turnM;
        String tag = s.maneuver == IconClassifier.Maneuver.DESTINATION ? "arrival" : "turn<" + leadMeters + "m";
        if (sendNativeVibration(s.maneuver, tag)) {
            pendingVibCue = "";
            return;
        }
        pendingVibCue = s.maneuver.cueCode;
    }

    private static boolean sendNativeVibration(IconClassifier.Maneuver m, String reason) {
        List<Integer> pattern = IconClassifier.patternFor(m);
        if (pattern.isEmpty()) return false;
        return sendRawVibration(pattern, m.name(), reason);
    }

    private static boolean sendRawVibration(List<Integer> pattern, String label, String reason) {
        if (xms == null || !xms.hasCoreClient() || cachedDid == null || cachedDid.isEmpty()) {
            return false;
        }
        if (!isVib259Supported(cachedDid)) {
            return false;
        }
        try {
            byte[] packet = ProtoWriter.vibrationPlay(pattern);
            int rc = (int) xms.coreCallMethod.invoke(
                    xms.coreClientInstance,
                    CORE_CALL_TYPE_WEAR_PACKET,
                    cachedDid,
                    packet,
                    Boolean.FALSE,
                    coreCallback,
                    5_000);
            XposedCtx.log(TAG, "Sent 2/59 " + label + " (" + reason + ") rc=" + rc);
            return rc >= 0;
        } catch (Throwable t) {
            XposedCtx.logErr(TAG, "Native 2/59 call failed", t);
            return false;
        }
    }

    private static boolean isVib259Supported(String did) {
        if (cachedVib259Supported != null) return cachedVib259Supported;
        try {
            int c1 = xms.coreCapsV1Method != null ? (Integer) xms.coreCapsV1Method.invoke(xms.coreClientInstance, did) : 0;
            int c2 = xms.coreCapsV2Method != null ? (Integer) xms.coreCapsV2Method.invoke(xms.coreClientInstance, did) : 0;
            long c3 = xms.coreCapsV3Method != null ? (Long) xms.coreCapsV3Method.invoke(xms.coreClientInstance, did) : 0L;
            boolean ok = ((c1 | c2) & (int) CAP_VIBRATION_PLAY) != 0 || (c3 & CAP_VIBRATION_PLAY) != 0L;
            if (c1 == 0 && c2 == 0 && c3 == 0L) ok = true;
            cachedVib259Supported = ok;
            XposedCtx.log(TAG, "Band caps v1=0x" + Integer.toHexString(c1)
                    + " v2=0x" + Integer.toHexString(c2)
                    + " v3=0x" + Long.toHexString(c3)
                    + " vib259=" + ok);
            return ok;
        } catch (Throwable t) {
            cachedVib259Supported = Boolean.TRUE;
            return true;
        }
    }

    private static void onBandMessage(byte[] content) {
        if (content == null || content.length == 0) return;
        JSONObject obj;
        try {
            obj = new JSONObject(new String(content, StandardCharsets.UTF_8));
        } catch (Throwable t) {
            return;
        }
        String type = obj.optString("t");
        if (!"imgack".equals(type)) {
            XposedCtx.log(TAG, "Band msg: " + type + (obj.has("why") ? " why=" + obj.optString("why") : "")
                    + (obj.has("m") ? " m=" + obj.optString("m") : "")
                    + (obj.has("msg") ? " msg=" + obj.optString("msg") : ""));
        }
        if ("hello".equals(type) || "hi".equals(type)) {
            if (obj.has("h")) {
                bandScreenH = Math.max(212, Math.min(620, obj.optInt("h", AnchorMath.DEFAULT_PAGE_H)));
            }
            lastThemeMode = isLightMode() ? 1 : 0;
            if (activeSessionId == null || currentStep == null) {
                bandReady = false;
                sendJson(stateJson("idle"));
                return;
            }
            boolean alreadySendingFirst = bandReady && activeImgId != -1L
                    && (System.currentTimeMillis() - activeImgStartedAt < 4_000L);
            bandReady = true;
            sendJson(stateJson("welcome"));
            resetSendCache();
            sendClock();
            sendNow();
            if (hasLastLoc) {
                lastPosAt = System.currentTimeMillis();
                double pLat = hasDispLoc ? dispLat : lastLat;
                double pLng = hasDispLoc ? dispLng : lastLng;
                sendJson(SparseMapProtocol.formatPosJson(pLat, pLng, lastBrg, lastSpd));
            }
            if (!alreadySendingFirst && canRenderMap()) {
                activeImgId = -1L;
                activeImgStartedAt = 0L;
                activeImgInFlight = 0;
                pendingChunks.clear();
                MAP_PROTO.resetSession();
                maybePushMap(true, "none");
            }
        } else if ("need".equals(type)) {
            if (activeSessionId == null || currentStep == null) {
                sendJson(stateJson("idle"));
                return;
            }
            bandReady = true;
            resetSendCache();
            sendNow();
        } else if ("mapreq".equals(type)) {
            if (activeSessionId == null) {
                sendJson(stateJson("idle"));
                return;
            }
            bandReady = true;
            if (canRenderMap()) {
                maybePushMap(true, obj.optString("why", "stale"));
            }
        } else if ("imgack".equals(type)) {
            long msgId = obj.has("id") ? obj.optLong("id", -1L) : -1L;
            if (activeImgId < 0L || (msgId >= 0L && msgId != activeImgId)) return;
            if (activeImgInFlight > 0) activeImgInFlight--;
            pumpMapChunks();
        } else if ("imgok".equals(type) || "imgerr".equals(type)) {
            long msgId = obj.has("id") ? obj.optLong("id", -1L) : -1L;
            if (activeImgId < 0L || (msgId >= 0L && msgId != activeImgId)) return;
            activeImgId = -1L;
            activeImgStartedAt = 0L;
            activeImgInFlight = 0;
            pendingChunks.clear();
            if ("imgok".equals(type) && refreshWhenIdle && bandReady && activeSessionId != null && canRenderMap()) {
                refreshWhenIdle = false;
                if (!lastFrameHadTiles) {
                    MAP_PROTO.resetSession();
                    maybePushMap(true, "none");
                } else {
                    maybePushMap(false, "");
                }
            }
        }
    }

    private static boolean canRenderMap() {
        if (!hasLastLoc) return false;
        if (currentRoute != null) return true;
        // Never freeze on an old JPEG if a route corridor missed a process restart.
        return activeSessionStartedAt > 0L && (System.currentTimeMillis() - activeSessionStartedAt > 3_000L);
    }

    private static void maybePushMap(boolean forceReq, String reqWhy) {
        if (!bandReady || activeSessionId == null || !canRenderMap()) return;
        long now = System.currentTimeMillis();
        double pLat = hasDispLoc ? dispLat : lastLat;
        double pLng = hasDispLoc ? dispLng : lastLng;
        AnchorMath.Layout layout = AnchorMath.layoutFor(bandScreenH);
        int turnM = (currentStep != null && currentStep.turnMeters >= 0) ? currentStep.turnMeters : polyTurnMeters;
        int remM = currentStep != null ? currentStep.remainingMeters : -1;
        AnchorMath.View plan = AnchorMath.planView(
                currentRoute, pLat, pLng, lastMapBrg, zoomSpd, turnM, remM, offRoute,
                lastView.mpp, lastView.dest, now - lastZoomChangeAt, layout.viewH, layout.arrowY);
        String why = MAP_PROTO.shouldSendImage(
                pLat, pLng, lastMapBrg, lastSpd, plan.mpp, routeDirty, forceReq, reqWhy, now, layout.arrowY);
        if (why.isEmpty()) return;

        if (activeImgId != -1L) {
            boolean timedOut = now - activeImgStartedAt > IMG_TIMEOUT_MS;
            boolean urgentTurn = ("turn".equals(why) || "reroute".equals(why) || "stale".equals(why))
                    && ("progress".equals(activeImgWhy) || "zoom".equals(activeImgWhy))
                    && (now - activeImgStartedAt >= 200L);
            if (!timedOut && !urgentTurn) {
                refreshWhenIdle = true;
                return;
            }
            if (timedOut) {
                XposedCtx.log(TAG, "Map image id=" + activeImgId + " timed out after " + IMG_TIMEOUT_MS + "ms, resetting");
            } else {
                XposedCtx.log(TAG, "Preempting id=" + activeImgId + " (" + activeImgWhy + ") for " + why);
            }
            activeImgId = -1L;
            activeImgStartedAt = 0L;
            activeImgInFlight = 0;
            pendingChunks.clear();
        }

        refreshWhenIdle = false;
        routeDirty = false;
        if (Math.abs(plan.mpp / lastView.mpp - 1.0) > 0.05) {
            lastZoomChangeAt = now;
        }
        lastView = plan;
        AnchorMath.Anchor anchor = new AnchorMath.Anchor(
                pLat, pLng, plan.rx, AnchorMath.RY0, lastMapBrg, plan.mpp);
        double[] routeCopy = currentRoute;
        double uLat = pLat, uLng = pLng;
        final int visTop = AnchorMath.RY0 - layout.arrowY;
        final int visBot = visTop + layout.viewH;
        final boolean frameLight = isLightMode();
        long imgId = ++nextImgSeq;
        MAP_PROTO.recordImageSent(anchor, now);
        activeImgId = imgId;
        activeImgStartedAt = now;
        activeImgWhy = why;

        MAP_EXEC.execute(() -> {
            long t0 = System.currentTimeMillis();
            try {
                MapRenderer.RenderResult res = MAP_RENDERER.render(anchor, routeCopy, uLat, uLng, visTop, visBot, frameLight, () -> MAIN.post(() -> {
                    if (bandReady && activeSessionId != null && canRenderMap() && !lastFrameHadTiles) {
                        if (activeImgId != -1L) {
                            refreshWhenIdle = true;
                        } else {
                            MAP_PROTO.resetSession();
                            maybePushMap(true, "none");
                        }
                    }
                }));
                List<String> chunks = SparseMapProtocol.buildImageChunks(imgId, res.jpeg, anchor, frameLight);
                long dt = System.currentTimeMillis() - t0;
                XposedCtx.log(TAG, "Rendered map id=" + imgId + " why=" + why + " th=" + (frameLight ? "l" : "d")
                        + " mpp=" + plan.mpp + " rx=" + plan.rx + " dest=" + plan.dest
                        + " tiles=" + res.hasTiles + " jpg=" + res.jpeg.length + "b chunks=" + chunks.size() + " in " + dt + "ms");
                MAIN.post(() -> {
                    lastFrameHadTiles = res.hasTiles;
                    if (activeImgId != imgId) return;
                    activeImgInFlight = 0;
                    pendingChunks.clear();
                    pendingChunks.addAll(chunks);
                    pumpMapChunks();
                });
            } catch (Throwable t) {
                XposedCtx.logErr(TAG, "Map render failed id=" + imgId, t);
                MAIN.post(() -> {
                    if (activeImgId == imgId) {
                        activeImgId = -1L;
                        activeImgStartedAt = 0L;
                        activeImgInFlight = 0;
                        pendingChunks.clear();
                    }
                });
            }
        });
    }

    private static void pumpMapChunks() {
        while (activeImgInFlight < SparseMapProtocol.WINDOW_SIZE && !pendingChunks.isEmpty()) {
            String next = pendingChunks.pollFirst();
            if (next != null) {
                activeImgInFlight++;
                sendJson(next);
            }
        }
    }

    private static void resetSendCache() {
        iconSentKey = null;
        lastSentCore = null;
    }

    private static void ensureReadyAndLaunch() {
        Object model = resolveModel();
        if (model == null) return;
        if (navFingerprint == null) {
            queryInstalledApps(model);
            return;
        }
        announceOnline(model, navFingerprint);
        if (pendingLaunch && activeSessionId != null) {
            pendingLaunch = false;
            launchNavApp(model, navFingerprint, activeSessionId);
        }
    }

    private static void queryInstalledApps(Object model) {
        if (queryingApps || xms.getInstalledWatchApp == null || xms.kotlinUnit == null) return;
        Class<?> fn2 = xms.getInstalledWatchApp.getParameterTypes()[1];
        queryingApps = true;
        try {
            Object cb = Proxy.newProxyInstance(classLoader, new Class<?>[]{fn2}, (proxy, method, args) -> {
                String name = method.getName();
                if ("toString".equals(name)) return "NavAppListCallback";
                if ("hashCode".equals(name)) return System.identityHashCode(proxy);
                if ("equals".equals(name)) return proxy == args[0];
                if ("invoke".equals(name)) {
                    Object listObj = args != null && args.length > 0 ? args[0] : null;
                    Object codeObj = args != null && args.length > 1 ? args[1] : null;
                    MAIN.post(() -> onAppListResult(listObj, codeObj));
                    return xms.kotlinUnit;
                }
                return null;
            });
            xms.getInstalledWatchApp.invoke(null, model, cb);
        } catch (Throwable t) {
            queryingApps = false;
            XposedCtx.logErr(TAG, "getInstalledWatchApp failed", t);
        }
    }

    private static void handleStatusQuery() {
        Object model = resolveModel();
        if (model == null) {
            broadcastStatus(false, false, -1, installingRpk, installStep, installCur, installMax, installError, false);
            return;
        }
        pendingStatusReply = true;
        if (installingRpk) {
            broadcastStatus(true, installedVersionCode >= 0 || navFingerprint != null, installedVersionCode,
                    true, installStep, installCur, installMax, "", false);
            return;
        }
        if (queryingApps) return;
        queryInstalledApps(model);
    }

    private static void handleInstallRequest(String pkg, int vc, byte[] rpk) {
        if (installingRpk) {
            broadcastStatus(resolveModel() != null, installedVersionCode >= 0, installedVersionCode,
                    true, installStep, installCur, installMax, "", false);
            return;
        }
        Object model = resolveModel();
        installingRpk = true;
        installError = "";
        installStep = "Preparing watch...";
        installCur = 0;
        installMax = 1;
        broadcastStatus(model != null, installedVersionCode >= 0, installedVersionCode,
                true, installStep, installCur, installMax, "", false);

        RpkInstaller.installAsync(xms, cachedDid, pkg, vc, rpk, coreCallback, new RpkInstaller.Listener() {
            @Override
            public void onProgress(String step, int cur, int max) {
                MAIN.post(() -> {
                    installStep = step;
                    installCur = cur;
                    installMax = max;
                    broadcastStatus(cachedModel != null, installedVersionCode >= 0, installedVersionCode,
                            true, step, cur, max, "", false);
                });
            }

            @Override
            public void onDone(boolean ok, String msg) {
                MAIN.post(() -> {
                    if (!ok) {
                        installingRpk = false;
                        installError = msg != null ? msg : "Install failed";
                        broadcastStatus(cachedModel != null, installedVersionCode >= 0, installedVersionCode,
                                false, "", 0, 0, installError, false);
                        return;
                    }
                    navFingerprint = null;
                    installedVersionCode = -1;
                    pendingPostInstallVerify = true;
                    installStep = "Verifying version...";
                    broadcastStatus(cachedModel != null, false, -1,
                            true, installStep, installMax, installMax, "", false);
                    MAIN.postDelayed(() -> {
                        Object m = resolveModel();
                        if (m == null) {
                            installingRpk = false;
                            pendingPostInstallVerify = false;
                            installError = "Watch disconnected during verification";
                            broadcastStatus(false, false, -1, false, "", 0, 0, installError, false);
                            return;
                        }
                        queryInstalledApps(m);
                    }, 1_500L);
                });
            }
        });
    }

    private static void broadcastStatus(boolean connected, boolean installed, int installedVc,
                                        boolean installing, String step, int cur, int max,
                                        String error, boolean done) {
        Context ctx = appContext;
        if (ctx == null) return;
        try {
            Intent i = new Intent(SettingsActivity.ACTION_STATUS_UPDATE).setPackage(SELF_PKG);
            i.putExtra("connected", connected);
            i.putExtra("installed", installed);
            i.putExtra("installedVc", installedVc);
            i.putExtra("installing", installing);
            i.putExtra("step", step != null ? step : "");
            i.putExtra("cur", cur);
            i.putExtra("max", max);
            i.putExtra("error", error != null ? error : "");
            i.putExtra("done", done);
            if (Build.VERSION.SDK_INT >= 34) {
                android.os.Bundle opts = android.app.BroadcastOptions.makeBasic()
                        .setShareIdentityEnabled(true).toBundle();
                ctx.sendBroadcast(i, null, opts);
            } else {
                ctx.sendBroadcast(i);
            }
        } catch (Throwable t) {
            XposedCtx.logErr(TAG, "broadcastStatus failed", t);
        }
    }

    private static void onAppListResult(Object listObj, Object codeObj) {
        queryingApps = false;
        boolean verify = pendingPostInstallVerify;
        boolean reply = pendingStatusReply || verify;
        pendingPostInstallVerify = false;
        pendingStatusReply = false;
        if (!(listObj instanceof List)) {
            XposedCtx.log(TAG, "getInstalledWatchApp returned no list (code=" + codeObj + ")");
            if (verify) installingRpk = false;
            if (reply) {
                boolean connected = resolveModel() != null && !"-6".equals(String.valueOf(codeObj));
                String err = verify ? "Could not verify install (code=" + codeObj + ")" : "";
                broadcastStatus(connected, installedVersionCode >= 0, installedVersionCode,
                        installingRpk, installStep, installCur, installMax, err, false);
            }
            return;
        }
        Object navItem = null;
        byte[] navFp = null;
        int navVc = -1;
        boolean foundOldOmb = false;
        byte[] oldOmbFp = null;
        for (Object item : (List<?>) listObj) {
            if (item == null) continue;
            try {
                Object pkg = item.getClass().getMethod("getPackageName").invoke(item);
                if (NavConfig.BAND_APP_PKG.equals(pkg)) {
                    Object fp = item.getClass().getMethod("getFingerprint").invoke(item);
                    if (fp instanceof byte[] && ((byte[]) fp).length > 0) {
                        navItem = item;
                        navFp = ((byte[]) fp).clone();
                        navVc = readVersionCode(item);
                    }
                } else if (OLD_OMB_NAV_PKG.equals(pkg)) {
                    foundOldOmb = true;
                    Object fp = item.getClass().getMethod("getFingerprint").invoke(item);
                    if (fp instanceof byte[] && ((byte[]) fp).length > 0) {
                        oldOmbFp = ((byte[]) fp).clone();
                    }
                }
            } catch (Throwable t) {
                XposedCtx.logErr(TAG, "Error reading WatchAppItemEntity", t);
            }
        }
        if (foundOldOmb && !oldNavUninstallSent && xms != null && cachedDid != null) {
            oldNavUninstallSent = true;
            XposedCtx.log(TAG, "Removing old " + OLD_OMB_NAV_PKG + " from watch");
            RpkInstaller.uninstallAsync(xms, cachedDid, OLD_OMB_NAV_PKG, oldOmbFp, coreCallback,
                    () -> MAIN.postDelayed(() -> {
                        Object m = resolveModel();
                        if (m != null) queryInstalledApps(m);
                    }, 3_000L));
        }
        if (navItem != null && navFp != null) {
            navFingerprint = navFp;
            installedVersionCode = navVc;
            XposedCtx.log(TAG, "Found " + NavConfig.BAND_APP_PKG + " on band (vc=" + navVc + ", fp=" + navFingerprint.length + "b)");
            if (verify) installingRpk = false;
            if (reply) {
                boolean ok = verify && navVc == NavConfig.BAND_APP_VERSION_CODE;
                String err = (verify && !ok) ? "Watch still reports v" + navVc + " (expected v" + NavConfig.BAND_APP_VERSION_CODE + ")" : "";
                broadcastStatus(true, true, navVc, installingRpk, "", 0, 0, err, ok);
            }
            if (!verify) {
                maybeAutoInstallAsync(true, navVc);
            }
            Object model = resolveModel();
            if (model != null) {
                announceOnline(model, navFingerprint);
                if (pendingLaunch && activeSessionId != null) {
                    pendingLaunch = false;
                    launchNavApp(model, navFingerprint, activeSessionId);
                }
                if (activeSessionId != null && currentStep != null) {
                    resetSendCache();
                    sendClock();
                    sendNow();
                }
            }
            return;
        }
        navFingerprint = null;
        installedVersionCode = -1;
        XposedCtx.log(TAG, NavConfig.BAND_APP_PKG + " not installed on watch yet (code=" + codeObj + ")");
        if (verify) installingRpk = false;
        if (reply) {
            String err = verify ? "Upload sent, watch has not listed the app yet" : "";
            broadcastStatus(true, false, -1, installingRpk, "", 0, 0, err, false);
        }
        if (!verify) {
            maybeAutoInstallAsync(false, -1);
        }
    }

    private static int readVersionCode(Object item) {
        try {
            Object v = item.getClass().getMethod("getVersionCode").invoke(item);
            if (v instanceof Number) return ((Number) v).intValue();
        } catch (Throwable ignored) {
        }
        return 1;
    }

    private static void announceOnline(Object model, byte[] fp) {
        try {
            Object info = xms.appInfoClass.getDeclaredConstructor().newInstance();
            xms.infoPkgField.set(info, NavConfig.BAND_APP_PKG);
            if (xms.infoFpField != null && fp != null) xms.infoFpField.set(info, fp);
            xms.syncPhoneAppStatus.invoke(null, model, info, Boolean.TRUE);
        } catch (Throwable t) {
            XposedCtx.logErr(TAG, "syncPhoneAppStatus failed", t);
        }
    }

    private static void launchNavApp(Object model, byte[] fp, String sessionId) {
        try {
            xms.launchApp.invoke(null, model, NavConfig.BAND_APP_PKG, NavConfig.BAND_APP_PKG, fp, launchCallback);
            saveLaunchedSession(sessionId);
            XposedCtx.log(TAG, "Launched " + NavConfig.BAND_APP_PKG);
        } catch (Throwable t) {
            XposedCtx.logErr(TAG, "launchApp failed", t);
        }
    }

    private static void scheduleSend() {
        dirty = true;
        if (sendScheduled) return;
        long wait = Math.max(0L, lastSentAt + MIN_GAP_MS - System.currentTimeMillis());
        sendScheduled = true;
        MAIN.postDelayed(SEND_RUNNABLE, wait);
    }

    private static void runScheduledSend() {
        sendScheduled = false;
        dirty = false;
        if (activeSessionId == null) return;
        sendNow();
        if (dirty && activeSessionId != null) scheduleSend();
    }

    private static void sendClock() {
        try {
            int offsetMin = TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60_000;
            boolean h24 = appContext == null || DateFormat.is24HourFormat(appContext);
            sendJson(new JSONObject().put("t", "clock").put("o", offsetMin).put("h24", h24).toString());
        } catch (Throwable ignored) {
        }
    }

    private static void sendNow() {
        Step s = currentStep;
        if (s == null) {
            sendJson(stateJson("idle"));
            return;
        }
        try {
            String dur = formatDuration(s.remSeconds);
            int turnM = s.turnMeters >= 0 ? s.turnMeters : polyTurnMeters;
            if (turnM < 0 && s.distance.isEmpty() && hasRouteInfo && polyRemMeters >= 0 && polyRemMeters <= 400
                    && s.maneuver != IconClassifier.Maneuver.DESTINATION) {
                turnM = polyRemMeters;
            }
            boolean noGps = isNoGps(System.currentTimeMillis());
            String instr = stripTurnVerb(s.instruction);
            String cue = s.maneuver.cueCode;
            // Avoid mysterious dot icon: fall back to polyline turn geometry, then straight arrow.
            if ("q".equals(cue) || cue.isEmpty()) {
                if (hasRouteInfo && Math.abs(polyTurnAngleDeg) >= 28.0 && (turnM < 0 || turnM <= 300)) {
                    cue = AnchorMath.cueForTurnAngle(polyTurnAngleDeg);
                } else {
                    cue = "s";
                }
            }
            if (!cue.equals(lastCueLog)) {
                lastCueLog = cue;
                XposedCtx.log(TAG, "Cue=" + cue + " (raw=" + s.maneuver.name()
                        + ") polyAng=" + Math.round(polyTurnAngleDeg)
                        + " instr=\"" + instr + "\" turnM=" + turnM);
            }
            int th = isLightMode() ? 1 : 0;
            JSONObject msg = new JSONObject()
                    .put("t", "nav")
                    .put("th", th)
                    .put("d", s.distance)
                    .put("i", shortRoadName(instr))
                    .put("e", new JSONArray(s.eta))
                    .put("dur", dur)
                    .put("tcol", currentTrafficColor)
                    .put("p", s.progress)
                    .put("k", s.iconKey != null ? s.iconKey : "")
                    .put("m", cue)
                    .put("spd", Math.round(lastSpd * 10.0) / 10.0);
            if (turnM >= 0) msg.put("tm", turnM);
            if (!secondTurnCue.isEmpty()) msg.put("then", secondTurnCue);
            if (offRoute) msg.put("off", 1);
            if (noGps) msg.put("ngps", 1);
            if (s.remainingMeters >= 0) msg.put("rm", s.remainingMeters);
            if (s.traffic != null) msg.put("tc", new JSONArray(s.traffic));

            String core = msg.toString();
            IconData ic = currentIcon;
            boolean withIcon = ic != null && ic.key.equals(s.iconKey) && !ic.key.equals(iconSentKey);
            boolean withVib = !pendingVibCue.isEmpty();
            if (!withIcon && !withVib && core.equals(lastSentCore)) return;
            if (withIcon) msg.put("g", ic.grid);
            if (withVib) msg.put("v", pendingVibCue);
            if (sendJson(msg.toString())) {
                lastSentAt = System.currentTimeMillis();
                lastSentCore = core;
                if (withIcon) iconSentKey = ic.key;
                if (withVib) pendingVibCue = "";
            }
        } catch (Throwable t) {
            XposedCtx.logErr(TAG, "sendNow failed", t);
        }
    }

    private static boolean sendJson(String json) {
        Object model = resolveModel();
        if (model == null) return false;
        if (navFingerprint == null) {
            queryInstalledApps(model);
            return false;
        }
        try {
            byte[] payload = json.getBytes(StandardCharsets.UTF_8);
            xms.sendPhoneMessage.invoke(null, model, NavConfig.BAND_APP_PKG, navFingerprint, payload, sendCallback);
            return true;
        } catch (Throwable t) {
            XposedCtx.logErr(TAG, "sendPhoneMessage failed", t);
            return false;
        }
    }

    private static void rememberModel(Object model) {
        if (model == null) return;
        String did = didOf(model);
        if (did != null && !did.equals(cachedDid)) {
            cachedDid = did;
            navFingerprint = null;
            cachedVib259Supported = null;
            autoInstallTriedVc = -1;
            resetSendCache();
        }
        cachedModel = model;
    }

    private static Object resolveModel() {
        if (cachedModel != null) return cachedModel;
        Object model = XmsLookup.resolveDeviceModel(classLoader);
        if (model != null) rememberModel(model);
        return model;
    }

    private static String didOf(Object model) {
        try {
            Object did = model.getClass().getMethod("getDid").invoke(model);
            return did instanceof String ? (String) did : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static SharedPreferences statePrefs() {
        return appContext != null ? appContext.getSharedPreferences(STATE_PREFS, Context.MODE_PRIVATE) : null;
    }

    private static String readLaunchedSession() {
        SharedPreferences sp = statePrefs();
        return sp != null ? sp.getString(KEY_LAUNCHED_SESSION, null) : null;
    }

    private static void saveLaunchedSession(String id) {
        SharedPreferences sp = statePrefs();
        if (sp != null) sp.edit().putString(KEY_LAUNCHED_SESSION, id).apply();
    }

    private static void clearLaunchedSession() {
        SharedPreferences sp = statePrefs();
        if (sp != null) sp.edit().remove(KEY_LAUNCHED_SESSION).apply();
    }

    private static void saveRouteCache(long sid, double[] poly) {
        Context ctx = appContext;
        if (ctx == null || poly == null || poly.length < 4) return;
        java.io.File f = new java.io.File(ctx.getCacheDir(), ROUTE_CACHE_FILE);
        try (java.io.DataOutputStream out = new java.io.DataOutputStream(
                new java.io.BufferedOutputStream(new java.io.FileOutputStream(f)))) {
            out.writeLong(sid);
            out.writeInt(poly.length);
            for (double v : poly) out.writeDouble(v);
        } catch (Throwable ignored) {
        }
    }

    private static double[] loadRouteCache(long sid) {
        Context ctx = appContext;
        if (ctx == null) return null;
        java.io.File f = new java.io.File(ctx.getCacheDir(), ROUTE_CACHE_FILE);
        if (!f.isFile()) return null;
        try (java.io.DataInputStream in = new java.io.DataInputStream(
                new java.io.BufferedInputStream(new java.io.FileInputStream(f)))) {
            long savedSid = in.readLong();
            if (savedSid != sid) return null;
            int len = in.readInt();
            if (len < 4 || len > 20_000 || (len % 2) != 0) return null;
            double[] poly = new double[len];
            for (int i = 0; i < len; i++) poly[i] = in.readDouble();
            return poly;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void deleteRouteCache() {
        Context ctx = appContext;
        if (ctx == null) return;
        try {
            new java.io.File(ctx.getCacheDir(), ROUTE_CACHE_FILE).delete();
        } catch (Throwable ignored) {
        }
    }

    private static Object makeXmsCallback(ClassLoader cl, String label) {
        return Proxy.newProxyInstance(cl, new Class<?>[]{xms.callbackClass}, (proxy, method, args) -> {
            String name = method.getName();
            if ("toString".equals(name)) return "NavXmsCb(" + label + ")";
            if ("hashCode".equals(name)) return System.identityHashCode(proxy);
            if ("equals".equals(name)) return proxy == args[0];
            if ("onError".equals(name)) {
                XposedCtx.log(TAG, label + " onError code=" + (args != null && args.length > 0 ? args[0] : "?"));
            } else if ("onResult".equals(name) && "launchApp".equals(label)) {
                XposedCtx.log(TAG, "launchApp onResult=" + (args != null && args.length > 0 ? args[0] : "null"));
            }
            return null;
        });
    }

    private static Object makeCoreCallback(ClassLoader cl) {
        if (xms.coreCallbackClass == null) return null;
        final Binder dummyBinder = new Binder();
        return Proxy.newProxyInstance(cl, new Class<?>[]{xms.coreCallbackClass}, (proxy, method, args) -> {
            String name = method.getName();
            if ("toString".equals(name)) return "NavCoreCb";
            if ("hashCode".equals(name)) return System.identityHashCode(proxy);
            if ("equals".equals(name)) return proxy == args[0];
            if ("asBinder".equals(name)) return dummyBinder;
            if ("onCallback".equals(name) && args != null && args.length > 0 && args[0] != null) {
                XposedCtx.log(TAG, "core onCallback=" + args[0]);
            }
            return null;
        });
    }

    private static IconData decodePngIcon(byte[] png) {
        if (png == null || png.length < 16) return null;
        try {
            Bitmap src = BitmapFactory.decodeByteArray(png, 0, png.length);
            if (src == null) return null;
            Bitmap bmp = Bitmap.createScaledBitmap(src, ICON_PX, ICON_PX, true);
            if (bmp != src) src.recycle();
            int[] px = new int[ICON_PX * ICON_PX];
            bmp.getPixels(px, 0, ICON_PX, 0, 0, ICON_PX, ICON_PX);
            bmp.recycle();
            String grid = encodeAlphaGrid(px, ICON_PX);
            return new IconData(Integer.toHexString(grid.hashCode()), grid, px, ICON_PX);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static Step parseStep(Bundle e) {
        String title = str(e, Notification.EXTRA_TITLE);
        String text = str(e, Notification.EXTRA_TEXT);
        String sub = str(e, Notification.EXTRA_SUB_TEXT).replace('\u00a0', ' ').trim();
        String chip = str(e, EXTRA_CHIP);
        String[] dotted = splitNonEmpty(sub, '\u00b7');

        String distance;
        String instruction;
        List<String> eta = new ArrayList<>();
        if (text.isEmpty()) {
            String[] lead = splitLeadingDistance(title);
            distance = !chip.isEmpty() ? chip : lead[0];
            instruction = !lead[0].isEmpty() ? lead[1] : title;
            if (!sub.isEmpty()) eta.add(sub);
        } else {
            distance = title;
            instruction = text;
            if (dotted.length >= 2) {
                for (String part : dotted) eta.add(part);
            } else if (!sub.isEmpty()) {
                eta.add(sub);
            }
        }
        int max = e.getInt(Notification.EXTRA_PROGRESS_MAX, 0);
        int raw = e.getInt(Notification.EXTRA_PROGRESS, 0);
        int progress = max > 0 ? Math.max(0, Math.min(100, raw * 100 / max)) : -1;
        int remainingMeters = max > 0 ? Math.max(0, max - raw) : -1;
        return new Step(distance, instruction, eta, progress, remainingMeters, -1, -1, null,
                IconClassifier.Maneuver.UNKNOWN, parseTraffic(e));
    }

    static String formatDuration(int sec) {
        if (sec <= 0) return "";
        if (sec < 60) return "1 min";
        int mins = (sec + 30) / 60;
        if (mins < 60) return mins + " min";
        int h = mins / 60;
        int m = mins % 60;
        if (h >= 10 || m == 0) return h + "h";
        return h + "h " + m + "m";
    }

    static String stripTurnVerb(String instr) {
        if (instr == null || instr.isEmpty()) return "";
        Matcher m = TURN_VERB_PREFIX.matcher(instr.trim());
        return m.matches() ? m.group(1).trim() : instr.trim();
    }

    /** Shortens display road names for 1-line motorcycle glances ("Jl. Mesjid Agung / Jl. X" -> "Mesjid Agung"). */
    static String shortRoadName(String road) {
        if (road == null) return "";
        String r = road.trim();
        int slash = r.indexOf('/');
        if (slash >= 4) {
            r = r.substring(0, slash).trim();
        }
        String stripped = r.replaceFirst("(?i)^(?:towards?|menuju|ke|at)\\s+", "")
                .replaceFirst("(?i)^(?:jl\\.?|jalan)\\s+", "")
                .trim();
        return stripped.length() >= 3 ? stripped : r;
    }

    /** Uses Google Maps' notification verb when Wear OS sends only a bare road name, guarded by road-name match. */
    static String pickEffectiveInstruction(String wearInstr, String notifInstr) {
        String w = wearInstr != null ? wearInstr.trim() : "";
        String n = notifInstr != null ? notifInstr.trim() : "";
        if (IconClassifier.hasTextCue(w) || n.isEmpty() || !IconClassifier.hasTextCue(n)) {
            return w;
        }
        if (w.isEmpty()) return n;
        String wKey = normRoadKey(w);
        String nKey = normRoadKey(stripTurnVerb(n));
        if (wKey.length() >= 4 && nKey.length() >= 4 && (nKey.contains(wKey) || wKey.contains(nKey))) {
            return n;
        }
        return w;
    }

    private static String normRoadKey(String s) {
        return s.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
    }

    @SuppressWarnings("deprecation")
    private static TrafficInfo extractTraffic(Bundle e) {
        Object raw = e.get("android.progressSegments");
        if (!(raw instanceof List)) return null;
        List<int[]> segs = new ArrayList<>();
        for (Object item : (List<?>) raw) {
            if (!(item instanceof Bundle)) continue;
            Bundle b = (Bundle) item;
            Integer len = findInt(b, "length");
            Integer color = findInt(b, "color");
            if (len != null && color != null && len > 0) segs.add(new int[]{len, color});
        }
        if (segs.isEmpty()) return null;
        int progress = Math.max(0, e.getInt(Notification.EXTRA_PROGRESS, 0));
        int curColor = segs.get(0)[1];
        long cursor = 0;
        for (int[] seg : segs) {
            cursor += seg[0];
            if (progress < cursor) {
                curColor = seg[1];
                break;
            }
            curColor = seg[1];
        }
        String hex = classifyTrafficColor(curColor);
        StringBuilder sb = new StringBuilder();
        sb.append("cur=").append(String.format(Locale.ROOT, "#%06x", curColor & 0xffffff))
                .append("->").append(hex).append(" segs=").append(segs.size());
        return new TrafficInfo(hex, trafficDots(segs), sb.toString());
    }

    /** Maps Google Maps RGB segment color to traffic code ("g" / "a" / "r"), or empty when unknown. */
    static String classifyTrafficColor(int argb) {
        int r = (argb >>> 16) & 0xff;
        int g = (argb >>> 8) & 0xff;
        int b = argb & 0xff;
        if (r >= 165 && g < 130 && b < 130) return "r"; // heavy jam
        if (r >= 180 && g >= 130 && b < 140) return "a"; // slow traffic (orange-amber, not yellow)
        if (g > r + 20 && g > b + 20) return "g";        // clear traffic (ignore #0f53ff route blue)
        return "";
    }

    private static final class TrafficInfo {
        final String currentHex;
        final List<String> dots;
        final String summary;

        TrafficInfo(String currentHex, List<String> dots, String summary) {
            this.currentHex = currentHex;
            this.dots = dots;
            this.summary = summary;
        }
    }

    static String[] splitLeadingDistance(String s) {
        Matcher m = LEADING_DISTANCE.matcher(s);
        if (!m.find()) return new String[]{"", s};
        String lead = m.group().trim();
        while (!lead.isEmpty()) {
            char c = lead.charAt(lead.length() - 1);
            if (c == '\u00b7' || c == ',' || c == '-' || c == '\u2013') {
                lead = lead.substring(0, lead.length() - 1).trim();
            } else break;
        }
        return new String[]{lead, s.substring(m.end()).trim()};
    }

    @SuppressWarnings("deprecation")
    static List<String> parseTraffic(Bundle e) {
        Object raw = e.get("android.progressSegments");
        if (!(raw instanceof List)) return null;
        List<int[]> segs = new ArrayList<>();
        for (Object item : (List<?>) raw) {
            if (!(item instanceof Bundle)) continue;
            Bundle b = (Bundle) item;
            Integer len = findInt(b, "length");
            Integer color = findInt(b, "color");
            if (len != null && color != null && len > 0) segs.add(new int[]{len, color});
        }
        return trafficDots(segs);
    }

    static List<String> trafficDots(List<int[]> segs) {
        if (segs.size() < 2) return null;
        Map<Integer, Long> totals = new HashMap<>();
        long totalLen = 0;
        for (int[] seg : segs) {
            totalLen += seg[0];
            Long prev = totals.get(seg[1]);
            totals.put(seg[1], (prev != null ? prev : 0L) + seg[0]);
        }
        if (totals.size() <= 1 || totalLen <= 0) return null;
        int usualColor = segs.get(0)[1];
        long best = -1;
        for (Map.Entry<Integer, Long> entry : totals.entrySet()) {
            if (entry.getValue() > best) {
                best = entry.getValue();
                usualColor = entry.getKey();
            }
        }
        List<String> dots = new ArrayList<>(DOTS);
        for (int i = 0; i < DOTS; i++) {
            double at = ((i + 0.5) / DOTS) * totalLen;
            double end = 0;
            int color = segs.get(segs.size() - 1)[1];
            for (int[] seg : segs) {
                end += seg[0];
                if (at < end) {
                    color = seg[1];
                    break;
                }
            }
            dots.add(color == usualColor ? "" : String.format(Locale.ROOT, "#%06x", color & 0xffffff));
        }
        return dots;
    }

    static String encodeAlphaGrid(int[] pixels, int size) {
        int cell = size / GRID;
        StringBuilder sb = new StringBuilder(GRID * (GRID / 4));
        for (int gy = 0; gy < GRID; gy++) {
            long row = 0L;
            for (int gx = 0; gx < GRID; gx++) {
                int on = 0;
                for (int y = gy * cell; y < (gy + 1) * cell; y++) {
                    for (int x = gx * cell; x < (gx + 1) * cell; x++) {
                        if (((pixels[y * size + x] >>> 24) & 0xff) > 127) on++;
                    }
                }
                row = (row << 1) | (on * 2 >= cell * cell ? 1L : 0L);
            }
            sb.append(String.format(Locale.ROOT, "%08x", row));
        }
        return sb.toString();
    }

    private static IconData renderIcon(Context ctx, Notification n) {
        try {
            Icon largeIcon = n.getLargeIcon();
            if (largeIcon == null) return null;
            Drawable drawable = largeIcon.loadDrawable(ctx);
            if (drawable == null) return null;
            Bitmap bmp = Bitmap.createBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888);
            drawable.setBounds(0, 0, ICON_PX, ICON_PX);
            drawable.draw(new Canvas(bmp));
            int[] px = new int[ICON_PX * ICON_PX];
            bmp.getPixels(px, 0, ICON_PX, 0, 0, ICON_PX, ICON_PX);
            bmp.recycle();
            String grid = encodeAlphaGrid(px, ICON_PX);
            return new IconData(Integer.toHexString(grid.hashCode()), grid, px, ICON_PX);
        } catch (Throwable ignored) {
            return null;
        }
    }

    @SuppressWarnings("deprecation")
    private static Integer findInt(Bundle b, String keyPart) {
        for (String k : b.keySet()) {
            if (k.toLowerCase(Locale.ROOT).contains(keyPart)) {
                Object v = b.get(k);
                if (v instanceof Integer) return (Integer) v;
            }
        }
        return null;
    }

    private static String safeStr(String s) {
        return s != null ? s.replace('\u00a0', ' ').trim() : "";
    }

    private static String str(Bundle e, String key) {
        CharSequence cs = e.getCharSequence(key);
        return cs != null ? cs.toString().trim() : "";
    }

    private static String[] splitNonEmpty(String s, char sep) {
        if (s.isEmpty()) return new String[0];
        List<String> out = new ArrayList<>();
        int start = 0;
        for (int i = 0; i <= s.length(); i++) {
            if (i == s.length() || s.charAt(i) == sep) {
                String part = s.substring(start, i).trim();
                if (!part.isEmpty()) out.add(part);
                start = i + 1;
            }
        }
        return out.toArray(new String[0]);
    }

    private static final class IconData {
        final String key;
        final String grid;
        final int[] pixels;
        final int size;

        IconData(String key, String grid, int[] pixels, int size) {
            this.key = key;
            this.grid = grid;
            this.pixels = pixels;
            this.size = size;
        }
    }

    static final class Step {
        final String distance;
        final String instruction;
        final List<String> eta;
        final int progress;
        final int remainingMeters;
        final int remSeconds;
        final int turnMeters;
        final String iconKey;
        final IconClassifier.Maneuver maneuver;
        final List<String> traffic;

        Step(String distance, String instruction, List<String> eta, int progress,
             int remainingMeters, int remSeconds, int turnMeters, String iconKey,
             IconClassifier.Maneuver maneuver, List<String> traffic) {
            this.distance = distance;
            this.instruction = instruction;
            this.eta = eta;
            this.progress = progress;
            this.remainingMeters = remainingMeters;
            this.remSeconds = remSeconds;
            this.turnMeters = turnMeters;
            this.iconKey = iconKey;
            this.maneuver = maneuver;
            this.traffic = traffic;
        }

        Step withIconAndManeuver(String nextIconKey, IconClassifier.Maneuver nextManeuver) {
            return new Step(distance, instruction, eta, progress, remainingMeters, remSeconds, turnMeters,
                    nextIconKey, nextManeuver, traffic);
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof Step)) return false;
            Step other = (Step) o;
            return progress == other.progress
                    && remainingMeters == other.remainingMeters
                    && remSeconds == other.remSeconds
                    && turnMeters == other.turnMeters
                    && Objects.equals(distance, other.distance)
                    && Objects.equals(instruction, other.instruction)
                    && Objects.equals(eta, other.eta)
                    && Objects.equals(iconKey, other.iconKey)
                    && maneuver == other.maneuver
                    && Objects.equals(traffic, other.traffic);
        }

        @Override
        public int hashCode() {
            return Objects.hash(distance, instruction, eta, progress, remainingMeters, remSeconds, turnMeters,
                    iconKey, maneuver, traffic);
        }
    }
}
