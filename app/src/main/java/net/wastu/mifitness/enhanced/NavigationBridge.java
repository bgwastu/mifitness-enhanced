package net.wastu.mifitness.enhanced;

import android.app.Notification;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Message;
import android.os.Messenger;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Forwards Google Maps turn-by-turn notifications to a Vela quick-app (OpenMemeBand Navigate
 * or custom net.wastu.mifitness.nav) via Mi Fitness's XMS interconnect and optional native
 * Band 10 2/59 vibration command.
 */
final class NavigationBridge {

    private static final String TAG = "MiFitnessEnhanced/Nav";
    private static final String MAPS_PKG = "com.google.android.apps.maps";
    private static final String STATE_PREFS = "mifitness_enhanced_nav_state";
    private static final String KEY_LAUNCHED_SESSION = "launched_session_id";
    private static final String ACTION_BIND_MAP_RELAY = "net.wastu.mifitness.enhanced.BIND_MAP_RELAY";
    private static final String MAP_COMPANION_PKG = "net.wastu.mifitness.map";
    private static final int RELAY_MSG_HELLO = 1;
    private static final int RELAY_MSG_BAND_JSON = 2;
    private static final int RELAY_MSG_RELAY_JSON = 3;
    private static final int RELAY_MSG_RESET_REQUEST = 4;

    private static final String EXTRA_CHIP = "android.shortCriticalText";
    private static final String EXTRA_PKG = "param_basic_info_package_name";
    private static final String EXTRA_FP = "param_basic_info_fingerprint";
    private static final String EXTRA_CONTENT = "param_basic_info_content";
    private static final String EXTRA_PACKET_ID = "param_basic_info_packet_id";

    private static final int PACKET_APP_STATUS_REQUEST = 6;
    private static final int PACKET_APP_MESSAGE = 9;
    private static final int CORE_CALL_TYPE_WEAR_PACKET = 101;
    private static final long CAP_V3_VIBRATION_PLAY = 0x800L;
    private static final int DOTS = 15;
    private static final int ICON_PX = 96;
    private static final int GRID = 32;
    private static final long MIN_GAP_MS = 1_500L;
    private static final long ACTIVE_WINDOW_MS = 30_000L;

    private static final Pattern LEADING_DISTANCE = Pattern.compile(
            "^\\s*\\d+(?:[.,]\\d+)?\\s*(?:m|km|ft|mi|yd)\\b\\s*[\\u00b7,\\-\\u2013]?",
            Pattern.CASE_INSENSITIVE
    );

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static ClassLoader classLoader;
    private static String hostSourceDir;
    private static XmsLookup xms;
    private static Object launchCallback;
    private static Object sendCallback;
    private static Object coreCallback;
    private static boolean xmsReady;

    // Mutable navigation state is touched only on MAIN
    private static Context appContext;
    private static Object cachedModel;
    private static String cachedDid;
    private static String activeTargetPkg;
    private static byte[] navFingerprint;
    private static boolean queryingApps;
    private static boolean pendingLaunch;
    private static long lastBandActivityAt;
    private static Boolean cachedVib259Supported;

    private static String navKey;
    private static Step currentStep;
    private static IconData currentIcon;
    private static String iconSentKey;
    private static String lastSentCore;
    private static long lastSentAt;
    private static boolean dirty;
    private static boolean sendScheduled;
    private static String lastVibKey;
    private static String lastCloseVibKey;
    private static String pendingVibCue = "";
    private static boolean relayRegistered;
    private static Messenger companionOut;
    private static Messenger relayIn;

    private static final Runnable SEND_RUNNABLE = NavigationBridge::runScheduledSend;

    static void install(ClassLoader cl, String sourceDir) {
        classLoader = cl;
        hostSourceDir = sourceDir;
        xms = XmsLookup.resolve(cl, null, sourceDir);
        if (xms == null) {
            return;
        }
        try {
            launchCallback = makeXmsCallback(cl, "launchApp");
            sendCallback = makeXmsCallback(cl, "sendPhoneMessage");
            coreCallback = makeCoreCallback(cl);

            // Band 10 reports isSupportThirdPartyApp=false in Mi Fitness 3.60.0i, which makes
            // XmsComponent$XmsDataHandler silently drop all 20/6 and 20/9 packets.
            if (xms.isSupportThirdPartyApp != null) {
                XposedCtx.hook(xms.isSupportThirdPartyApp, chain -> Boolean.TRUE);
                XposedCtx.log(TAG, "Hooked DeviceModelExtKt.isSupportThirdPartyApp -> true");
            }

            XposedCtx.hookMethod(xms.xmsServiceClass, "isServiceConnected",
                    new Class<?>[]{String.class}, chain -> {
                        String pkg = (String) chain.getArg(0);
                        if (targetPkg().equals(pkg)) {
                            return Boolean.TRUE;
                        }
                        return chain.proceed();
                    });

            // Log incoming XMS start commands for packet 6/9 to diagnose silent 20/6 gaps
            XposedCtx.hookMethod(xms.xmsServiceClass, "onStartCommand",
                    new Class<?>[]{Intent.class, int.class, int.class}, chain -> {
                        try {
                            Intent intent = (Intent) chain.getArg(0);
                            if (intent != null) {
                                int pktId = intent.getIntExtra(EXTRA_PACKET_ID, -1);
                                String pkg = intent.getStringExtra(EXTRA_PKG);
                                if (pktId == PACKET_APP_STATUS_REQUEST || pktId == PACKET_APP_MESSAGE || targetPkg().equals(pkg)) {
                                    boolean hasModel = XmsLookup.resolveDeviceModel(cl) != null;
                                    XposedCtx.log(TAG, "onStartCommand pkt=" + pktId + " pkg=" + pkg + " model=" + hasModel);
                                }
                            }
                        } catch (Throwable ignored) {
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
                                String target = targetPkg();
                                if ((type == PACKET_APP_STATUS_REQUEST || type == PACKET_APP_MESSAGE) && target.equals(pkg)) {
                                    Object model = chain.getArg(0);
                                    byte[] fp = type == PACKET_APP_STATUS_REQUEST ? intent.getByteArrayExtra(EXTRA_FP) : null;
                                    byte[] content = type == PACKET_APP_MESSAGE ? intent.getByteArrayExtra(EXTRA_CONTENT) : null;
                                    MAIN.post(() -> {
                                        rememberModel(model);
                                        syncTargetPkg(target);
                                        lastBandActivityAt = System.currentTimeMillis();
                                        if (fp != null && fp.length > 0) {
                                            navFingerprint = fp.clone();
                                        }
                                        if (type == PACKET_APP_STATUS_REQUEST) {
                                            XposedCtx.log(TAG, "Band asked status for " + target
                                                    + " (fp=" + (fp != null ? fp.length : 0) + "b)");
                                        } else {
                                            onBandMessage(content);
                                        }
                                    });
                                    if (type == PACKET_APP_MESSAGE) {
                                        // Do not hand our app payloads to AmapConnectProvider or an unbonded binder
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
            XposedCtx.log(TAG, "Hooked " + xms.xmsServiceClass.getName() + " for " + targetPkg());
        } catch (Throwable t) {
            XposedCtx.logErr(TAG, "Error hooking WearableXmsService", t);
        }
    }

    static boolean isNavigationNotification(StatusBarNotification sbn) {
        if (!xmsReady || !HookEntry.CONFIG.enabled || sbn == null || !MAPS_PKG.equals(sbn.getPackageName())) {
            return false;
        }
        Notification n = sbn.getNotification();
        if (n == null || n.extras == null) {
            return false;
        }
        String title = str(n.extras, Notification.EXTRA_TITLE);
        String text = str(n.extras, Notification.EXTRA_TEXT);
        String sub = str(n.extras, Notification.EXTRA_SUB_TEXT).replace('\u00a0', ' ').trim();
        boolean isNav = Notification.CATEGORY_NAVIGATION.equals(n.category) || splitNonEmpty(sub, '\u00b7').length >= 3;
        return isNav && (!title.isEmpty() || !text.isEmpty());
    }

    static void onNavigationPosted(NotificationListenerService listener, StatusBarNotification sbn) {
        Notification n = sbn.getNotification();
        if (n == null || n.extras == null) {
            return;
        }
        Context ctx = listener.getApplicationContext();
        Step parsed = parseStep(n.extras);
        IconData ic = renderIcon(ctx, n);
        String key = sbn.getKey();
        MAIN.post(() -> {
            appContext = ctx;
            ensureRelayReceiver(ctx);
            if (!HookEntry.CONFIG.enabled) {
                return;
            }
            syncTargetPkg(targetPkg());
            if (ic != null) {
                currentIcon = ic;
            }
            IconData useIcon = ic != null ? ic : currentIcon;
            String iconKey = useIcon != null ? useIcon.key : null;
            int[] iconPixels = useIcon != null ? useIcon.pixels : null;
            int iconSize = useIcon != null ? useIcon.size : 0;
            IconClassifier.Maneuver maneuver = IconClassifier.classify(
                    parsed.instruction, iconPixels, iconSize, iconSize, parsed.remainingMeters);
            Step next = parsed.withIconAndManeuver(iconKey, maneuver);

            boolean starting = navKey == null;
            navKey = key;
            if (starting) {
                iconSentKey = null;
                lastSentCore = null;
                lastVibKey = null;
                lastCloseVibKey = null;
                pendingVibCue = "";
                pendingLaunch = shouldAutoLaunch(key);
                XposedCtx.log(TAG, "Navigation started (autoLaunch=" + pendingLaunch
                        + ", target=" + activeTargetPkg + ", rem=" + next.remainingMeters + "m)");
                ensureReadyAndLaunch();
            } else if (next.equals(currentStep)) {
                return;
            }
            currentStep = next;
            maybeTriggerVibration(next);
            scheduleSend();
        });
    }

    static void onNavigationRemoved(StatusBarNotification sbn) {
        if (!xmsReady || sbn == null || !MAPS_PKG.equals(sbn.getPackageName())) {
            return;
        }
        String key = sbn.getKey();
        MAIN.post(() -> {
            if (navKey == null || !navKey.equals(key)) {
                return;
            }
            XposedCtx.log(TAG, "Navigation ended");
            clearLaunchedSession();
            navKey = null;
            currentStep = null;
            currentIcon = null;
            iconSentKey = null;
            lastSentCore = null;
            lastVibKey = null;
            lastCloseVibKey = null;
            pendingVibCue = "";
            pendingLaunch = false;
            dirty = false;
            if (sendScheduled) {
                MAIN.removeCallbacks(SEND_RUNNABLE);
                sendScheduled = false;
            }
            sendJson("{\"t\":\"end\"}");
        });
    }

    private static boolean shouldAutoLaunch(String sessionId) {
        if (!HookEntry.CONFIG.autoOpen) {
            return false;
        }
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
        String mode = HookEntry.CONFIG.vibMode;
        if (NavConfig.VIB_OFF.equals(mode) || s.maneuver == IconClassifier.Maneuver.UNKNOWN) {
            return;
        }
        String dkey = IconClassifier.dedupKey(s.maneuver, s.instruction);
        boolean fire = false;
        if (!dkey.equals(lastVibKey)) {
            lastVibKey = dkey;
            lastCloseVibKey = null;
            fire = true;
        } else if (IconClassifier.isCloseDistance(s.distance, HookEntry.CONFIG.closeMeters)
                && !dkey.equals(lastCloseVibKey)) {
            lastCloseVibKey = dkey;
            fire = true;
        }
        if (!fire) {
            return;
        }
        if (NavConfig.VIB_BAND_259.equals(mode) && sendNativeVibration(s.maneuver)) {
            pendingVibCue = "";
            return;
        }
        // Fallback for custom .rpk or when native 2/59 is unavailable
        pendingVibCue = s.maneuver.cueCode;
    }

    private static boolean sendNativeVibration(IconClassifier.Maneuver m) {
        if (xms == null || !xms.hasCoreClient() || cachedDid == null || cachedDid.isEmpty()) {
            return false;
        }
        if (!isVib259Supported(cachedDid)) {
            return false;
        }
        try {
            byte[] packet = ProtoWriter.vibrationPlay(IconClassifier.patternFor(m));
            int rc = (int) xms.coreCallMethod.invoke(
                    xms.coreClientInstance,
                    CORE_CALL_TYPE_WEAR_PACKET,
                    cachedDid,
                    packet,
                    Boolean.FALSE,
                    coreCallback,
                    5_000);
            XposedCtx.log(TAG, "Sent 2/59 " + m.name() + " rc=" + rc);
            return rc >= 0;
        } catch (Throwable t) {
            XposedCtx.logErr(TAG, "Native 2/59 call failed", t);
            return false;
        }
    }

    private static boolean isVib259Supported(String did) {
        if (cachedVib259Supported != null) {
            return cachedVib259Supported;
        }
        try {
            int c1 = xms.coreCapsV1Method != null ? (Integer) xms.coreCapsV1Method.invoke(xms.coreClientInstance, did) : 0;
            int c2 = xms.coreCapsV2Method != null ? (Integer) xms.coreCapsV2Method.invoke(xms.coreClientInstance, did) : 0;
            long c3 = xms.coreCapsV3Method != null ? (Long) xms.coreCapsV3Method.invoke(xms.coreClientInstance, did) : 0L;
            // DeviceConfirm field 2 bit 0x800 may surface in V1, V2, or V3 depending on Mi Fitness version.
            boolean ok = ((c1 | c2) & (int) CAP_V3_VIBRATION_PLAY) != 0 || (c3 & CAP_V3_VIBRATION_PLAY) != 0L;
            if (c1 == 0 && c2 == 0 && c3 == 0L) {
                // Allow a direct attempt when cached capability masks are unpopulated; fall back if rc < 0.
                ok = true;
            }
            cachedVib259Supported = ok;
            XposedCtx.log(TAG, "Band caps v1=0x" + Integer.toHexString(c1)
                    + " v2=0x" + Integer.toHexString(c2)
                    + " v3=0x" + Long.toHexString(c3)
                    + " vib259=" + ok);
            return ok;
        } catch (Throwable t) {
            XposedCtx.logErr(TAG, "getDeviceCapabilities failed", t);
        }
        cachedVib259Supported = Boolean.TRUE;
        return true;
    }

    private static void onBandMessage(byte[] content) {
        if (content == null || content.length == 0) {
            return;
        }
        String raw = new String(content, StandardCharsets.UTF_8);
        String type;
        try {
            type = new JSONObject(raw).optString("t");
        } catch (Throwable t) {
            return;
        }
        if ("hello".equals(type) || "hi".equals(type)) {
            sendJson("{\"t\":\"welcome\"}");
            resetSendCache();
            sendClock();
            sendNow();
            forwardToCompanion(raw);
        } else if ("need".equals(type)) {
            resetSendCache();
            sendNow();
        } else if ("view".equals(type) || "mapreq".equals(type) || "imgok".equals(type)
                || "imgerr".equals(type) || "imgack".equals(type) || "stop".equals(type)) {
            forwardToCompanion(raw);
        }
    }

    private static void resetSendCache() {
        iconSentKey = null;
        lastSentCore = null;
    }

    private static void ensureReadyAndLaunch() {
        Object model = resolveModel();
        if (model == null) {
            XposedCtx.log(TAG, "No connected device model yet");
            return;
        }
        if (navFingerprint == null) {
            queryInstalledApps(model);
            return;
        }
        announceOnline(model, navFingerprint);
        if (pendingLaunch && navKey != null) {
            pendingLaunch = false;
            launchNavApp(model, navFingerprint, navKey);
        }
    }

    private static void queryInstalledApps(Object model) {
        if (queryingApps || xms.getInstalledWatchApp == null || xms.kotlinUnit == null) {
            return;
        }
        String target = targetPkg();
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
                    MAIN.post(() -> onAppListResult(target, listObj, codeObj));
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

    private static void onAppListResult(String target, Object listObj, Object codeObj) {
        queryingApps = false;
        if (!(listObj instanceof List)) {
            XposedCtx.log(TAG, "getInstalledWatchApp returned no list (code=" + codeObj + ")");
            return;
        }
        for (Object item : (List<?>) listObj) {
            if (item == null) continue;
            try {
                Object pkg = item.getClass().getMethod("getPackageName").invoke(item);
                if (target.equals(pkg)) {
                    Object fp = item.getClass().getMethod("getFingerprint").invoke(item);
                    if (fp instanceof byte[] && ((byte[]) fp).length > 0) {
                        navFingerprint = ((byte[]) fp).clone();
                        XposedCtx.log(TAG, "Found " + target + " on band (fp=" + navFingerprint.length + "b)");
                        Object model = resolveModel();
                        if (model != null) {
                            announceOnline(model, navFingerprint);
                            if (pendingLaunch && navKey != null) {
                                pendingLaunch = false;
                                launchNavApp(model, navFingerprint, navKey);
                            }
                            if (navKey != null && currentStep != null) {
                                resetSendCache();
                                sendClock();
                                sendNow();
                            }
                        }
                        return;
                    }
                }
            } catch (Throwable t) {
                XposedCtx.logErr(TAG, "Error reading WatchAppItemEntity", t);
            }
        }
        XposedCtx.log(TAG, target + " not found in band app list (code=" + codeObj + ")");
    }

    private static void announceOnline(Object model, byte[] fp) {
        try {
            Object info = xms.appInfoClass.getDeclaredConstructor().newInstance();
            xms.infoPkgField.set(info, targetPkg());
            if (xms.infoFpField != null && fp != null) {
                xms.infoFpField.set(info, fp);
            }
            xms.syncPhoneAppStatus.invoke(null, model, info, Boolean.TRUE);
        } catch (Throwable t) {
            XposedCtx.logErr(TAG, "syncPhoneAppStatus failed", t);
        }
    }

    private static void launchNavApp(Object model, byte[] fp, String sessionId) {
        String target = targetPkg();
        try {
            xms.launchApp.invoke(null, model, target, target, fp, launchCallback);
            saveLaunchedSession(sessionId);
            XposedCtx.log(TAG, "Launched " + target);
        } catch (Throwable t) {
            XposedCtx.logErr(TAG, "launchApp failed", t);
        }
    }

    private static void scheduleSend() {
        dirty = true;
        if (sendScheduled) {
            return;
        }
        long wait = Math.max(0L, lastSentAt + MIN_GAP_MS - System.currentTimeMillis());
        sendScheduled = true;
        MAIN.postDelayed(SEND_RUNNABLE, wait);
    }

    private static void runScheduledSend() {
        sendScheduled = false;
        dirty = false;
        if (navKey == null) {
            return;
        }
        sendNow();
        if (dirty && navKey != null) {
            scheduleSend();
        }
    }

    private static void sendClock() {
        try {
            int offsetMin = TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60_000;
            boolean h24 = appContext == null || DateFormat.is24HourFormat(appContext);
            JSONObject msg = new JSONObject()
                    .put("t", "clock")
                    .put("o", offsetMin)
                    .put("h24", h24);
            sendJson(msg.toString());
        } catch (Throwable t) {
            XposedCtx.logErr(TAG, "sendClock failed", t);
        }
    }

    private static void sendNow() {
        Step s = currentStep;
        if (s == null) {
            sendJson("{\"t\":\"idle\"}");
            return;
        }
        try {
            boolean custom = NavConfig.PKG_CUSTOM_NAV.equals(targetPkg());
            JSONObject msg = new JSONObject()
                    .put("t", "nav")
                    .put("d", s.distance)
                    .put("i", s.instruction)
                    .put("e", new JSONArray(s.eta))
                    .put("p", s.progress)
                    .put("k", s.iconKey != null ? s.iconKey : "");
            if (s.traffic != null) {
                msg.put("tc", new JSONArray(s.traffic));
            }
            if (custom) {
                msg.put("m", s.maneuver.cueCode);
                if (s.remainingMeters >= 0) {
                    msg.put("rm", s.remainingMeters);
                }
                msg.put("cfg", new JSONObject()
                        .put("accent", HookEntry.CONFIG.accentColor)
                        .put("largeText", HookEntry.CONFIG.largeText)
                        .put("showEta", HookEntry.CONFIG.showEta)
                        .put("showDots", HookEntry.CONFIG.showDots)
                        .put("showClock", HookEntry.CONFIG.showClock)
                        .put("closeM", HookEntry.CONFIG.closeMeters));
            }
            String core = msg.toString();
            IconData ic = currentIcon;
            boolean withIcon = ic != null && ic.key.equals(s.iconKey) && !ic.key.equals(iconSentKey);
            boolean withVib = custom && !pendingVibCue.isEmpty();
            if (!withIcon && !withVib && core.equals(lastSentCore)) {
                return;
            }
            if (withIcon) {
                msg.put("g", ic.grid);
            }
            if (withVib) {
                msg.put("v", pendingVibCue);
            }
            if (sendJson(msg.toString())) {
                lastSentAt = System.currentTimeMillis();
                lastSentCore = core;
                if (withIcon) {
                    iconSentKey = ic.key;
                }
                if (withVib) {
                    pendingVibCue = "";
                }
            }
        } catch (Throwable t) {
            XposedCtx.logErr(TAG, "sendNow failed", t);
        }
    }

    private static boolean sendJson(String json) {
        Object model = resolveModel();
        if (model == null) {
            return false;
        }
        if (navFingerprint == null) {
            queryInstalledApps(model);
            return false;
        }
        try {
            byte[] payload = json.getBytes(StandardCharsets.UTF_8);
            xms.sendPhoneMessage.invoke(null, model, targetPkg(), navFingerprint, payload, sendCallback);
            return true;
        } catch (Throwable t) {
            XposedCtx.logErr(TAG, "sendPhoneMessage failed", t);
            return false;
        }
    }

    private static void syncTargetPkg(String target) {
        if (!target.equals(activeTargetPkg)) {
            activeTargetPkg = target;
            navFingerprint = null;
            lastBandActivityAt = 0L;
            resetSendCache();
        }
    }

    private static String targetPkg() {
        return HookEntry.CONFIG.bandAppPkg;
    }

    private static void rememberModel(Object model) {
        if (model == null) return;
        String did = didOf(model);
        if (did != null && !did.equals(cachedDid)) {
            cachedDid = did;
            navFingerprint = null;
            cachedVib259Supported = null;
            resetSendCache();
        }
        cachedModel = model;
    }

    private static Object resolveModel() {
        if (cachedModel != null) {
            return cachedModel;
        }
        Object model = XmsLookup.resolveDeviceModel(classLoader);
        if (model != null) {
            rememberModel(model);
        }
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

    private static void ensureRelayReceiver(Context ctx) {
        if (relayRegistered || ctx == null) return;
        relayRegistered = true;
        relayIn = new Messenger(new Handler(Looper.getMainLooper(), NavigationBridge::handleCompanionMsg));
        BroadcastReceiver rx = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent intent) {
                if (intent == null || !ACTION_BIND_MAP_RELAY.equals(intent.getAction())) return;
                if (Build.VERSION.SDK_INT >= 34 && !MAP_COMPANION_PKG.equals(getSentFromPackage())) {
                    return;
                }
                Messenger m = intent.getParcelableExtra("messenger", Messenger.class);
                if (m == null) return;
                companionOut = m;
                try {
                    Message hello = Message.obtain(null, RELAY_MSG_HELLO);
                    hello.replyTo = relayIn;
                    m.send(hello);
                    XposedCtx.log(TAG, "Bound map companion relay");
                } catch (Throwable t) {
                    companionOut = null;
                }
            }
        };
        try {
            IntentFilter filter = new IntentFilter(ACTION_BIND_MAP_RELAY);
            if (Build.VERSION.SDK_INT >= 33) {
                ctx.registerReceiver(rx, filter, Context.RECEIVER_EXPORTED);
            } else {
                ctx.registerReceiver(rx, filter);
            }
        } catch (Throwable t) {
            relayRegistered = false;
            XposedCtx.logErr(TAG, "Failed registering map relay receiver", t);
        }
    }

    private static boolean handleCompanionMsg(Message msg) {
        if (msg.what == RELAY_MSG_RELAY_JSON && msg.obj instanceof String) {
            if (!NavConfig.PKG_CUSTOM_NAV.equals(targetPkg())) {
                return true;
            }
            String json = (String) msg.obj;
            try {
                String t = new JSONObject(json).optString("t");
                if ("pos".equals(t) || "img".equals(t) || "cfg".equals(t) || "end".equals(t)) {
                    sendJson(json);
                }
            } catch (Throwable ignored) {
            }
            return true;
        }
        if (msg.what == RELAY_MSG_RESET_REQUEST) {
            XposedCtx.log(TAG, "Companion requested 80-image link reset (deferred to user in Mi Fitness)");
            return true;
        }
        return false;
    }

    private static void forwardToCompanion(String raw) {
        Messenger out = companionOut;
        if (out == null) return;
        try {
            out.send(Message.obtain(null, RELAY_MSG_BAND_JSON, raw));
        } catch (Throwable ignored) {
            companionOut = null;
        }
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

    private static Object makeXmsCallback(ClassLoader cl, String label) {
        return Proxy.newProxyInstance(cl, new Class<?>[]{xms.callbackClass}, (proxy, method, args) -> {
            String name = method.getName();
            if ("toString".equals(name)) return "NavXmsCb(" + label + ")";
            if ("hashCode".equals(name)) return System.identityHashCode(proxy);
            if ("equals".equals(name)) return proxy == args[0];
            if ("onError".equals(name)) {
                Object code = args != null && args.length > 0 ? args[0] : "?";
                XposedCtx.log(TAG, label + " onError code=" + code);
            } else if ("onResult".equals(name) && "launchApp".equals(label)) {
                Object res = args != null && args.length > 0 ? args[0] : "null";
                XposedCtx.log(TAG, "launchApp onResult=" + res);
            }
            return null;
        });
    }

    private static Object makeCoreCallback(ClassLoader cl) {
        if (xms.coreCallbackClass == null) return null;
        return Proxy.newProxyInstance(cl, new Class<?>[]{xms.coreCallbackClass}, (proxy, method, args) -> {
            String name = method.getName();
            if ("toString".equals(name)) return "NavCoreCb";
            if ("hashCode".equals(name)) return System.identityHashCode(proxy);
            if ("equals".equals(name)) return proxy == args[0];
            if ("asBinder".equals(name)) return null;
            if ("onCallback".equals(name) && args != null && args.length > 0 && args[0] != null) {
                XposedCtx.log(TAG, "2/59 onCallback=" + args[0]);
            }
            return null;
        });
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
            // Android 16+/17 ProgressStyle live-update layout (chip, inline lead distance, or title-only)
            String[] lead = splitLeadingDistance(title);
            distance = !chip.isEmpty() ? chip : lead[0];
            instruction = chip.isEmpty() && !lead[0].isEmpty() ? lead[1] : title;
            if (!sub.isEmpty()) {
                eta.add(sub);
            }
        } else {
            distance = title;
            instruction = text;
            if (dotted.length >= 2) {
                for (String part : dotted) {
                    eta.add(part);
                }
            } else if (!sub.isEmpty()) {
                eta.add(sub);
            }
        }
        int max = e.getInt(Notification.EXTRA_PROGRESS_MAX, 0);
        int raw = e.getInt(Notification.EXTRA_PROGRESS, 0);
        int progress = max > 0 ? Math.max(0, Math.min(100, raw * 100 / max)) : -1;
        int remainingMeters = max > 0 ? Math.max(0, max - raw) : -1;
        List<String> traffic = parseTraffic(e);
        return new Step(distance, instruction, eta, progress, remainingMeters, null, IconClassifier.Maneuver.UNKNOWN, traffic);
    }

    static String[] splitLeadingDistance(String s) {
        Matcher m = LEADING_DISTANCE.matcher(s);
        if (!m.find()) {
            return new String[]{"", s};
        }
        String lead = m.group().trim();
        while (!lead.isEmpty()) {
            char c = lead.charAt(lead.length() - 1);
            if (c == '\u00b7' || c == ',' || c == '-' || c == '\u2013') {
                lead = lead.substring(0, lead.length() - 1).trim();
            } else {
                break;
            }
        }
        return new String[]{lead, s.substring(m.end()).trim()};
    }

    @SuppressWarnings("deprecation")
    static List<String> parseTraffic(Bundle e) {
        Object raw = e.get("android.progressSegments");
        if (!(raw instanceof List)) {
            return null;
        }
        List<int[]> segs = new ArrayList<>();
        for (Object item : (List<?>) raw) {
            if (!(item instanceof Bundle)) continue;
            Bundle b = (Bundle) item;
            Integer len = findInt(b, "length");
            Integer color = findInt(b, "color");
            if (len != null && color != null && len > 0) {
                segs.add(new int[]{len, color});
            }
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
                        if (((pixels[y * size + x] >>> 24) & 0xff) > 127) {
                            on++;
                        }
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
        } catch (Throwable t) {
            XposedCtx.logErr(TAG, "renderIcon failed", t);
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
        final String iconKey;
        final IconClassifier.Maneuver maneuver;
        final List<String> traffic;

        Step(String distance, String instruction, List<String> eta, int progress, int remainingMeters,
             String iconKey, IconClassifier.Maneuver maneuver, List<String> traffic) {
            this.distance = distance;
            this.instruction = instruction;
            this.eta = eta;
            this.progress = progress;
            this.remainingMeters = remainingMeters;
            this.iconKey = iconKey;
            this.maneuver = maneuver;
            this.traffic = traffic;
        }

        Step withIconAndManeuver(String nextIconKey, IconClassifier.Maneuver nextManeuver) {
            return new Step(distance, instruction, eta, progress, remainingMeters, nextIconKey, nextManeuver, traffic);
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof Step)) return false;
            Step other = (Step) o;
            return progress == other.progress
                    && remainingMeters == other.remainingMeters
                    && Objects.equals(distance, other.distance)
                    && Objects.equals(instruction, other.instruction)
                    && Objects.equals(eta, other.eta)
                    && Objects.equals(iconKey, other.iconKey)
                    && maneuver == other.maneuver
                    && Objects.equals(traffic, other.traffic);
        }

        @Override
        public int hashCode() {
            return Objects.hash(distance, instruction, eta, progress, remainingMeters, iconKey, maneuver, traffic);
        }
    }
}
