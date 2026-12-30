package net.wastu.mifitness.enhanced;

import android.content.ContentValues;
import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.os.Bundle;

import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

final class NoTrackHooks {

    private static final String TAG = "MiFitnessEnhanced/NoTrack";

    private static final Set<String> BLOCKED_TABLES = new HashSet<>(Arrays.asList(
            "events",
            "monitor",
            "events_cloud",
            "onetrack",
            "onetrack_ad"
    ));

    private static final List<String> BLOCKED_HOST_PATTERNS = Arrays.asList(
            "tracking.intl.miui.com",
            "tracking.miui.com",
            "tracking.india.miui.com",
            "tracking.rus.miui.com",
            "data.sec.miui.com",
            "sdkconfig.ad.xiaomi.com",
            "sdkconfig.ad.intl.xiaomi.com",
            "api.ad.intl.xiaomi.com",
            "log.ad.xiaomi.com",
            "app.monetrack.com"
    );

    static void install(ClassLoader cl) {
        hookOneTrack(cl);
        hookDatabaseStorage();
        hookNetworkResolution();
        hookThirdPartyAnalytics(cl);
    }

    private static void hookOneTrack(ClassLoader cl) {
        try {
            Class<?> oneTrack = XposedCtx.findClass("com.xiaomi.onetrack.OneTrack", cl);
            if (oneTrack != null) {
                XposedCtx.hookMethod(oneTrack, "isDisable", new Class<?>[0], chain -> Boolean.TRUE);
                Class<?> cfg = XposedCtx.findClass("com.xiaomi.onetrack.Configuration", cl);
                if (cfg != null) {
                    Method setDisable = oneTrack.getDeclaredMethod("setDisable", boolean.class);
                    XposedCtx.hookMethod(oneTrack, "createInstance", new Class<?>[]{Context.class, cfg}, chain -> {
                        try {
                            setDisable.invoke(null, Boolean.TRUE);
                            XposedCtx.log(TAG, "Flipped OneTrack.setDisable(true) at createInstance");
                        } catch (Throwable t) {
                            XposedCtx.logErr(TAG, "Failed calling setDisable", t);
                        }
                        return chain.proceed();
                    });
                }
                stub(oneTrack, "track", String.class, Map.class);
                stub(oneTrack, "track", String.class, List.class, Map.class);
                stub(oneTrack, "trackPluginEvent", String.class, String.class, Map.class);
                stub(oneTrack, "adTrack", String.class, Map.class);
                stub(oneTrack, "trackEventFromH5", String.class);
                XposedCtx.log(TAG, "Hooked com.xiaomi.onetrack.OneTrack");
            }
        } catch (Throwable t) {
            XposedCtx.logErr(TAG, "Error hooking OneTrack", t);
        }
        try {
            Class<?> eventManager = XposedCtx.findClass("com.xiaomi.onetrack.c.c", cl);
            Class<?> eventClass = XposedCtx.findClass("com.xiaomi.onetrack.f.b", cl);
            if (eventManager != null && eventClass != null) {
                stub(eventManager, "b", eventClass);
                stub(eventManager, "a", eventClass);
                XposedCtx.log(TAG, "Hooked EventManager (com.xiaomi.onetrack.c.c)");
            }
        } catch (Throwable t) {
            XposedCtx.logErr(TAG, "Error hooking EventManager", t);
        }
    }

    private static void hookDatabaseStorage() {
        boolean ok = XposedCtx.hookMethod(
                SQLiteDatabase.class,
                "insertWithOnConflict",
                new Class<?>[]{String.class, String.class, ContentValues.class, int.class},
                chain -> {
                    Object table = chain.getArg(0);
                    if (table instanceof String && BLOCKED_TABLES.contains(table)) {
                        return 1L;
                    }
                    return chain.proceed();
                });
        if (ok) {
            XposedCtx.log(TAG, "Hooked SQLiteDatabase.insertWithOnConflict");
        }
    }

    private static void hookNetworkResolution() {
        boolean ok = XposedCtx.hookMethod(
                InetAddress.class,
                "getAllByName",
                new Class<?>[]{String.class},
                chain -> {
                    Object hostObj = chain.getArg(0);
                    if (hostObj instanceof String) {
                        String lower = ((String) hostObj).toLowerCase(Locale.ROOT);
                        for (String pattern : BLOCKED_HOST_PATTERNS) {
                            if (lower.equals(pattern) || lower.endsWith("." + pattern)) {
                                throw new UnknownHostException("Blocked by MiFitnessEnhanced: " + hostObj);
                            }
                        }
                    }
                    return chain.proceed();
                });
        if (ok) {
            XposedCtx.log(TAG, "Hooked InetAddress.getAllByName");
        }
    }

    private static void hookThirdPartyAnalytics(ClassLoader cl) {
        Class<?> firebase = XposedCtx.findClass("com.google.firebase.analytics.FirebaseAnalytics", cl);
        if (firebase != null) {
            stub(firebase, "logEvent", String.class, Bundle.class);
            XposedCtx.log(TAG, "Hooked FirebaseAnalytics.logEvent");
        }
        Class<?> fb = XposedCtx.findClass("com.facebook.appevents.AppEventsLogger", cl);
        if (fb != null) {
            stub(fb, "logEvent", String.class, Bundle.class);
        }
    }

    private static void stub(Class<?> clazz, String name, Class<?>... params) {
        XposedCtx.hookMethod(clazz, name, params, chain -> null);
    }
}
