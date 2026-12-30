package net.wastu.mifitness.enhanced;

import android.app.Notification;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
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

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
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

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Forwards Google Maps turn-by-turn notifications to OpenMemeBand's Navigate Vela quick-app
 * (club.touchtech.openmemeband.nav) through Mi Fitness's own XMS interconnect helpers.
 *
 * Verified against Mi Fitness 3.60.0i: both NotifySyncService and WearableXmsService live in
 * com.xiaomi.wearable:device, and DeviceModelExtKt / WearableXmsService keep un-obfuscated names.
 * Only the info-struct class (param 1 of syncPhoneAppStatus) and callback interface (param 4 of
 * sendPhoneMessage / launchApp) are obfuscated, so both are resolved from method signatures.
 */
final class NavigationBridge {

    private static final String TAG = "[MiFitnessEnhanced/Nav] ";
    private static final String MAPS_PKG = "com.google.android.apps.maps";
    private static final String NAV_APP = "club.touchtech.openmemeband.nav";

    private static final String XMS_SERVICE_CLASS = "com.xiaomi.xms.wearable.WearableXmsService";
    private static final String DEVICE_MODEL_EXT_CLASS = "com.xiaomi.xms.wearable.extensions.DeviceModelExtKt";
    private static final String DEVICE_MODEL_CLASS = "com.xiaomi.fitness.device.manager.export.WearableDeviceModel";
    private static final String DEVICE_MANAGER_CLASS = "com.xiaomi.fitness.device.manager.export.WearableDeviceManager";
    private static final String DEVICE_MANAGER_EXT_CLASS = "com.xiaomi.fitness.device.manager.export.DeviceManagerExtKt";

    private static final String EXTRA_CHIP = "android.shortCriticalText";
    private static final String EXTRA_PKG = "param_basic_info_package_name";
    private static final String EXTRA_FP = "param_basic_info_fingerprint";
    private static final String EXTRA_CONTENT = "param_basic_info_content";

    private static final int PACKET_APP_STATUS_REQUEST = 6;
    private static final int PACKET_APP_MESSAGE = 9;
    private static final int DOTS = 15;
    private static final int ICON_PX = 96;
    private static final int GRID = 32;
    private static final long MIN_GAP_MS = 1_500L;

    private static final Pattern LEADING_DISTANCE = Pattern.compile(
            "^\\s*\\d+(?:[.,]\\d+)?\\s*(?:m|km|ft|mi|yd)\\b\\s*[\\u00b7,\\-\\u2013]?",
            Pattern.CASE_INSENSITIVE
    );

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static ClassLoader classLoader;
    private static Method syncPhoneAppStatusMethod;
    private static Method sendPhoneMessageMethod;
    private static Method launchAppMethod;
    private static Method getInstalledWatchAppMethod;
    private static Class<?> appInfoClass;
    private static Field infoPkgField;
    private static Field infoFpField;
    private static Object noopCallback;
    private static Object kotlinUnit;
    private static boolean xmsReady;

    // All mutable navigation and interconnect state is only touched on MAIN
    private static Context appContext;
    private static Object cachedModel;
    private static String cachedDid;
    private static byte[] navFingerprint;
    private static boolean queryingApps;
    private static boolean pendingLaunch;

    private static String navKey;
    private static Step currentStep;
    private static IconGrid currentIcon;
    private static String iconSentKey;
    private static String lastSentCore;
    private static long lastSentAt;
    private static boolean dirty;
    private static boolean sendScheduled;

    private static final Runnable SEND_RUNNABLE = NavigationBridge::runScheduledSend;

    static void install(ClassLoader cl) {
        classLoader = cl;
        if (!resolveXmsMethods(cl)) {
            return;
        }
        Class<?> xmsClass = XposedHelpers.findClassIfExists(XMS_SERVICE_CLASS, cl);
        Class<?> modelClass = XposedHelpers.findClassIfExists(DEVICE_MODEL_CLASS, cl);
        if (xmsClass == null || modelClass == null) {
            XposedBridge.log(TAG + "WearableXmsService or WearableDeviceModel missing, nav bridge disabled");
            return;
        }
        try {
            XposedHelpers.findAndHookMethod(xmsClass, "isServiceConnected", String.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (NAV_APP.equals(param.args[0])) {
                        param.setResult(Boolean.TRUE);
                    }
                }
            });

            XposedHelpers.findAndHookMethod(xmsClass, "handlePacket", modelClass, android.content.Intent.class, int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                android.content.Intent intent = (android.content.Intent) param.args[1];
                                if (intent == null) {
                                    return;
                                }
                                int type = (int) param.args[2];
                                if (type != PACKET_APP_STATUS_REQUEST && type != PACKET_APP_MESSAGE) {
                                    return;
                                }
                                String pkg = intent.getStringExtra(EXTRA_PKG);
                                if (!NAV_APP.equals(pkg)) {
                                    return;
                                }
                                Object model = param.args[0];
                                byte[] fp = type == PACKET_APP_STATUS_REQUEST ? intent.getByteArrayExtra(EXTRA_FP) : null;
                                byte[] content = type == PACKET_APP_MESSAGE ? intent.getByteArrayExtra(EXTRA_CONTENT) : null;
                                if (type == PACKET_APP_MESSAGE) {
                                    // Do not hand OpenMemeBand payloads to AmapConnectProvider or an unbonded binder
                                    param.setResult(null);
                                }
                                MAIN.post(() -> {
                                    rememberModel(model);
                                    if (fp != null && fp.length > 0) {
                                        navFingerprint = fp.clone();
                                    }
                                    if (type == PACKET_APP_STATUS_REQUEST) {
                                        XposedBridge.log(TAG + "Band asked status for Navigate (fp=" + (fp != null ? fp.length : 0) + "b)");
                                    } else {
                                        onBandMessage(content);
                                    }
                                });
                            } catch (Throwable t) {
                                XposedBridge.log(TAG + "handlePacket hook failed: " + t);
                            }
                        }
                    });
            xmsReady = true;
            XposedBridge.log(TAG + "Hooked " + XMS_SERVICE_CLASS + " for " + NAV_APP);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Error hooking " + XMS_SERVICE_CLASS + ": " + t);
        }
    }

    static boolean isNavigationNotification(StatusBarNotification sbn) {
        if (!xmsReady || sbn == null || !MAPS_PKG.equals(sbn.getPackageName())) {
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
        IconGrid ic = renderIcon(ctx, n);
        String key = sbn.getKey();
        MAIN.post(() -> {
            appContext = ctx;
            if (ic != null) {
                currentIcon = ic;
            }
            String iconKey = ic != null ? ic.key : (currentIcon != null ? currentIcon.key : null);
            Step next = parsed.withIconKey(iconKey);
            boolean starting = navKey == null;
            navKey = key;
            if (!starting && next.equals(currentStep)) {
                return;
            }
            currentStep = next;
            if (starting) {
                iconSentKey = null;
                lastSentCore = null;
                pendingLaunch = true;
                XposedBridge.log(TAG + "Navigation started");
                ensureReadyAndLaunch();
            }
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
            XposedBridge.log(TAG + "Navigation ended");
            navKey = null;
            currentStep = null;
            currentIcon = null;
            iconSentKey = null;
            lastSentCore = null;
            pendingLaunch = false;
            dirty = false;
            if (sendScheduled) {
                MAIN.removeCallbacks(SEND_RUNNABLE);
                sendScheduled = false;
            }
            sendJson("{\"t\":\"end\"}");
        });
    }

    private static void onBandMessage(byte[] content) {
        if (content == null || content.length == 0) {
            return;
        }
        String type;
        try {
            type = new JSONObject(new String(content, StandardCharsets.UTF_8)).optString("t");
        } catch (Throwable t) {
            return;
        }
        if ("hello".equals(type)) {
            sendJson("{\"t\":\"welcome\"}");
            resetSendCache();
            sendClock();
            sendNow();
        } else if ("need".equals(type)) {
            resetSendCache();
            sendNow();
        }
    }

    private static void resetSendCache() {
        iconSentKey = null;
        lastSentCore = null;
    }

    private static void ensureReadyAndLaunch() {
        Object model = resolveModel();
        if (model == null) {
            XposedBridge.log(TAG + "No connected device model yet");
            return;
        }
        if (navFingerprint == null) {
            queryInstalledApps(model);
            return;
        }
        announceOnline(model, navFingerprint);
        if (pendingLaunch && navKey != null) {
            pendingLaunch = false;
            launchNavApp(model, navFingerprint);
        }
    }

    private static void queryInstalledApps(Object model) {
        if (queryingApps || getInstalledWatchAppMethod == null || kotlinUnit == null) {
            return;
        }
        Class<?> fn2 = getInstalledWatchAppMethod.getParameterTypes()[1];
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
                    return kotlinUnit;
                }
                return null;
            });
            getInstalledWatchAppMethod.invoke(null, model, cb);
        } catch (Throwable t) {
            queryingApps = false;
            XposedBridge.log(TAG + "getInstalledWatchApp failed: " + t);
        }
    }

    private static void onAppListResult(Object listObj, Object codeObj) {
        queryingApps = false;
        if (!(listObj instanceof List)) {
            XposedBridge.log(TAG + "getInstalledWatchApp returned no list (code=" + codeObj + ")");
            return;
        }
        for (Object item : (List<?>) listObj) {
            if (item == null) {
                continue;
            }
            try {
                Object pkg = XposedHelpers.callMethod(item, "getPackageName");
                if (NAV_APP.equals(pkg)) {
                    Object fp = XposedHelpers.callMethod(item, "getFingerprint");
                    if (fp instanceof byte[] && ((byte[]) fp).length > 0) {
                        navFingerprint = ((byte[]) fp).clone();
                        XposedBridge.log(TAG + "Found Navigate on band (fp=" + navFingerprint.length + "b)");
                        Object model = resolveModel();
                        if (model != null) {
                            announceOnline(model, navFingerprint);
                            if (pendingLaunch && navKey != null) {
                                pendingLaunch = false;
                                launchNavApp(model, navFingerprint);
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
                XposedBridge.log(TAG + "Error reading WatchAppItemEntity: " + t);
            }
        }
        XposedBridge.log(TAG + NAV_APP + " not found in band app list (code=" + codeObj + ")");
    }

    private static void announceOnline(Object model, byte[] fp) {
        if (syncPhoneAppStatusMethod == null || appInfoClass == null || infoPkgField == null) {
            return;
        }
        try {
            Object info = appInfoClass.getDeclaredConstructor().newInstance();
            infoPkgField.set(info, NAV_APP);
            if (infoFpField != null && fp != null) {
                infoFpField.set(info, fp);
            }
            syncPhoneAppStatusMethod.invoke(null, model, info, Boolean.TRUE);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "syncPhoneAppStatus failed: " + t);
        }
    }

    private static void launchNavApp(Object model, byte[] fp) {
        if (launchAppMethod == null || noopCallback == null) {
            return;
        }
        try {
            launchAppMethod.invoke(null, model, NAV_APP, NAV_APP, fp, noopCallback);
            XposedBridge.log(TAG + "Launched " + NAV_APP);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "launchApp failed: " + t);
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
            XposedBridge.log(TAG + "sendClock failed: " + t);
        }
    }

    private static void sendNow() {
        Step s = currentStep;
        if (s == null) {
            sendJson("{\"t\":\"idle\"}");
            return;
        }
        try {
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
            String core = msg.toString();
            IconGrid ic = currentIcon;
            boolean withIcon = ic != null && ic.key.equals(s.iconKey) && !ic.key.equals(iconSentKey);
            if (!withIcon && core.equals(lastSentCore)) {
                return;
            }
            if (withIcon) {
                msg.put("g", ic.grid);
            }
            if (sendJson(msg.toString())) {
                lastSentAt = System.currentTimeMillis();
                lastSentCore = core;
                if (withIcon) {
                    iconSentKey = ic.key;
                }
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "sendNow failed: " + t);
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
        if (sendPhoneMessageMethod == null || noopCallback == null) {
            return false;
        }
        try {
            byte[] payload = json.getBytes(StandardCharsets.UTF_8);
            sendPhoneMessageMethod.invoke(null, model, NAV_APP, navFingerprint, payload, noopCallback);
            return true;
        } catch (Throwable t) {
            XposedBridge.log(TAG + "sendPhoneMessage failed: " + t);
            return false;
        }
    }

    private static void rememberModel(Object model) {
        if (model == null) {
            return;
        }
        String did = didOf(model);
        if (did != null && !did.equals(cachedDid)) {
            cachedDid = did;
            navFingerprint = null;
            resetSendCache();
        }
        cachedModel = model;
    }

    private static Object resolveModel() {
        if (cachedModel != null) {
            return cachedModel;
        }
        try {
            Class<?> mgrClass = classLoader.loadClass(DEVICE_MANAGER_CLASS);
            Class<?> extClass = classLoader.loadClass(DEVICE_MANAGER_EXT_CLASS);
            Object companion = XposedHelpers.getStaticObjectField(mgrClass, "Companion");
            Object mgr = XposedHelpers.callStaticMethod(extClass, "getInstance", companion);
            for (String m : new String[]{"getCurrentDeviceModel", "getDeviceModels", "getDeviceList", "getLocalDeviceModels"}) {
                try {
                    Object r = XposedHelpers.callMethod(mgr, m);
                    if (r instanceof List) {
                        for (Object item : (List<?>) r) {
                            if (item != null) {
                                rememberModel(item);
                                return item;
                            }
                        }
                    } else if (r != null) {
                        rememberModel(r);
                        return r;
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "resolveModel failed: " + t);
        }
        return null;
    }

    private static String didOf(Object model) {
        try {
            Object did = XposedHelpers.callMethod(model, "getDid");
            return did instanceof String ? (String) did : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean resolveXmsMethods(ClassLoader cl) {
        Class<?> dme = XposedHelpers.findClassIfExists(DEVICE_MODEL_EXT_CLASS, cl);
        if (dme == null) {
            XposedBridge.log(TAG + DEVICE_MODEL_EXT_CLASS + " not found, nav bridge disabled");
            return false;
        }
        for (Method m : dme.getDeclaredMethods()) {
            String name = m.getName();
            int count = m.getParameterTypes().length;
            if ("syncPhoneAppStatus".equals(name) && count == 3) {
                syncPhoneAppStatusMethod = m;
                appInfoClass = m.getParameterTypes()[1];
            } else if ("sendPhoneMessage".equals(name) && count == 5) {
                sendPhoneMessageMethod = m;
            } else if ("launchApp".equals(name) && count == 5) {
                launchAppMethod = m;
            } else if ("getInstalledWatchApp".equals(name) && count == 2) {
                getInstalledWatchAppMethod = m;
            }
        }
        if (syncPhoneAppStatusMethod == null || sendPhoneMessageMethod == null || launchAppMethod == null || appInfoClass == null) {
            XposedBridge.log(TAG + "Required DeviceModelExtKt methods missing, nav bridge disabled");
            return false;
        }
        for (Field f : appInfoClass.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) {
                continue;
            }
            f.setAccessible(true);
            if (infoPkgField == null && f.getType() == String.class) {
                infoPkgField = f;
            } else if (infoFpField == null && f.getType() == byte[].class) {
                infoFpField = f;
            }
        }
        if (infoPkgField == null) {
            XposedBridge.log(TAG + "Could not locate package field on " + appInfoClass.getName());
            return false;
        }
        try {
            Class<?> cbClass = sendPhoneMessageMethod.getParameterTypes()[4];
            noopCallback = Proxy.newProxyInstance(cl, new Class<?>[]{cbClass}, (proxy, method, args) -> {
                String name = method.getName();
                if ("toString".equals(name)) return "NavXmsCallback";
                if ("hashCode".equals(name)) return System.identityHashCode(proxy);
                if ("equals".equals(name)) return proxy == args[0];
                if ("onError".equals(name) && args != null && args.length > 0) {
                    XposedBridge.log(TAG + "XMS call error code=" + args[0]);
                }
                return null;
            });
            Class<?> unitClass = XposedHelpers.findClassIfExists("kotlin.Unit", cl);
            if (unitClass != null) {
                kotlinUnit = XposedHelpers.getStaticObjectField(unitClass, "INSTANCE");
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Failed creating XMS proxies: " + t);
            return false;
        }
        return true;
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
            // Android 16+/17 ProgressStyle live-update layout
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
        int progress = max > 0 ? Math.max(0, Math.min(100, e.getInt(Notification.EXTRA_PROGRESS, 0) * 100 / max)) : -1;
        List<String> traffic = parseTraffic(e);
        return new Step(distance, instruction, eta, progress, null, traffic);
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
            if (!(item instanceof Bundle)) {
                continue;
            }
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
        if (segs.size() < 2) {
            return null;
        }
        Map<Integer, Long> totals = new HashMap<>();
        long totalLen = 0;
        for (int[] seg : segs) {
            totalLen += seg[0];
            Long prev = totals.get(seg[1]);
            totals.put(seg[1], (prev != null ? prev : 0L) + seg[0]);
        }
        if (totals.size() <= 1 || totalLen <= 0) {
            return null;
        }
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

    private static IconGrid renderIcon(Context ctx, Notification n) {
        try {
            Icon largeIcon = n.getLargeIcon();
            if (largeIcon == null) {
                return null;
            }
            Drawable drawable = largeIcon.loadDrawable(ctx);
            if (drawable == null) {
                return null;
            }
            Bitmap bmp = Bitmap.createBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888);
            drawable.setBounds(0, 0, ICON_PX, ICON_PX);
            drawable.draw(new Canvas(bmp));
            int[] px = new int[ICON_PX * ICON_PX];
            bmp.getPixels(px, 0, ICON_PX, 0, 0, ICON_PX, ICON_PX);
            bmp.recycle();
            String grid = encodeAlphaGrid(px, ICON_PX);
            return new IconGrid(Integer.toHexString(grid.hashCode()), grid);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "renderIcon failed: " + t);
            return null;
        }
    }

    @SuppressWarnings("deprecation")
    private static Integer findInt(Bundle b, String keyPart) {
        for (String k : b.keySet()) {
            if (k.toLowerCase(Locale.ROOT).contains(keyPart)) {
                Object v = b.get(k);
                if (v instanceof Integer) {
                    return (Integer) v;
                }
            }
        }
        return null;
    }

    private static String str(Bundle e, String key) {
        CharSequence cs = e.getCharSequence(key);
        return cs != null ? cs.toString().trim() : "";
    }

    private static String[] splitNonEmpty(String s, char sep) {
        if (s.isEmpty()) {
            return new String[0];
        }
        List<String> out = new ArrayList<>();
        int start = 0;
        for (int i = 0; i <= s.length(); i++) {
            if (i == s.length() || s.charAt(i) == sep) {
                String part = s.substring(start, i).trim();
                if (!part.isEmpty()) {
                    out.add(part);
                }
                start = i + 1;
            }
        }
        return out.toArray(new String[0]);
    }

    private static final class IconGrid {
        final String key;
        final String grid;

        IconGrid(String key, String grid) {
            this.key = key;
            this.grid = grid;
        }
    }

    static final class Step {
        final String distance;
        final String instruction;
        final List<String> eta;
        final int progress;
        final String iconKey;
        final List<String> traffic;

        Step(String distance, String instruction, List<String> eta, int progress, String iconKey, List<String> traffic) {
            this.distance = distance;
            this.instruction = instruction;
            this.eta = eta;
            this.progress = progress;
            this.iconKey = iconKey;
            this.traffic = traffic;
        }

        Step withIconKey(String key) {
            return new Step(distance, instruction, eta, progress, key, traffic);
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof Step)) return false;
            Step s = (Step) o;
            return progress == s.progress
                    && Objects.equals(distance, s.distance)
                    && Objects.equals(instruction, s.instruction)
                    && Objects.equals(eta, s.eta)
                    && Objects.equals(iconKey, s.iconKey)
                    && Objects.equals(traffic, s.traffic);
        }

        @Override
        public int hashCode() {
            return Objects.hash(distance, instruction, eta, progress, iconKey, traffic);
        }
    }
}
