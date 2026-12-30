package net.wastu.mifitness.enhanced;

import android.app.Application;
import android.app.BroadcastOptions;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;

import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindClass;
import org.luckypray.dexkit.query.matchers.ClassMatcher;
import org.luckypray.dexkit.result.ClassData;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Hooks Google Maps' Wear OS Data Layer bridge inside com.google.android.apps.maps:
 * - Resolves the sender & transport classes via DexKit string anchors (cached per Maps version)
 * - Injects virtual NodeParcelable("mfe-watch") so Maps emits route/guidance automatically
 * - Intercepts sends to "mfe-watch" (never hits Play Services) and forwards decoded state
 *   directly to Mi Fitness (:device) via explicit non-ordered Intent (zero bridge app).
 */
final class MapsWearHook {

    private static final String TAG = "MiFitnessEnhanced/MapsWear";
    private static final String MI_FITNESS_PKG = "com.xiaomi.wearable";
    private static final String NODE_CLASS = "com.google.android.gms.wearable.internal.NodeParcelable";
    static final String VIRTUAL_NODE_ID = "mfe-watch";
    static final String VIRTUAL_NODE_NAME = "Mi Fitness Watch";

    static final String ACTION_ROUTE = "net.wastu.mifitness.enhanced.MAPS_ROUTE";
    static final String ACTION_GUIDANCE = "net.wastu.mifitness.enhanced.MAPS_GUIDANCE";
    static final String ACTION_STOPPED = "net.wastu.mifitness.enhanced.MAPS_STOPPED";
    static final String ACTION_REQUEST_ROUTE = "net.wastu.mifitness.enhanced.REQUEST_ROUTE";

    private static final long MIN_GUIDANCE_GAP_MS = 200L;
    private static final double CORRIDOR_REFRESH_M = 2_500.0;

    private static volatile Application appContext;
    private static volatile Object virtualNode;
    private static volatile Field nodeIdField;
    private static volatile boolean hooked;
    private static volatile boolean routeReqRegistered;
    private static volatile long lastGuidanceAt;
    private static volatile String lastInstruction = "";
    private static volatile int lastIconHash;
    private static volatile MapsProtoDecoder.RouteData lastFullRoute;
    private static volatile boolean hasCorridorCenter;
    private static volatile double corridorCenterLat;
    private static volatile double corridorCenterLng;

    static void install(ClassLoader cl, String sourceDir) {
        XposedCtx.hookMethod(Application.class, "onCreate", new Class<?>[0], chain -> {
            Object res = chain.proceed();
            if (!hooked) {
                hooked = true;
                Application app = (Application) chain.getThisObject();
                appContext = app;
                registerRouteRequestReceiver(app);
                new Thread(() -> resolveAndHook(cl, app, sourceDir), "mfe-maps-wear").start();
            }
            return res;
        });
    }

    private static void registerRouteRequestReceiver(Application app) {
        if (routeReqRegistered || app == null) return;
        routeReqRegistered = true;
        android.content.IntentFilter f = new android.content.IntentFilter(ACTION_REQUEST_ROUTE);
        android.content.BroadcastReceiver rx = new android.content.BroadcastReceiver() {
            @Override
            public void onReceive(android.content.Context context, Intent intent) {
                if (Build.VERSION.SDK_INT >= 34 && !MI_FITNESS_PKG.equals(getSentFromPackage())) return;
                MapsProtoDecoder.RouteData r = lastFullRoute;
                if (r != null) {
                    sendRouteSlice(app, r, corridorCenterLat, corridorCenterLng, hasCorridorCenter);
                    XposedCtx.log(TAG, "Re-sent route corridor on request (" + (r.fullLatLng.length / 2) + " pts)");
                }
            }
        };
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                app.registerReceiver(rx, f, android.content.Context.RECEIVER_EXPORTED);
            } else {
                app.registerReceiver(rx, f);
            }
        } catch (Throwable t) {
            routeReqRegistered = false;
            XposedCtx.logErr(TAG, "Failed registering route-request receiver", t);
        }
    }

    private static void resolveAndHook(ClassLoader cl, Application app, String sourceDir) {
        try {
            Class<?> nodeClass = XposedCtx.findClass(NODE_CLASS, cl);
            if (nodeClass == null) {
                XposedCtx.log(TAG, "NodeParcelable missing");
                return;
            }
            Constructor<?> nodeCtor = nodeClass.getDeclaredConstructor(String.class, String.class, int.class, boolean.class);
            virtualNode = nodeCtor.newInstance(VIRTUAL_NODE_ID, VIRTUAL_NODE_NAME, 0, Boolean.TRUE);
            for (Field f : nodeClass.getDeclaredFields()) {
                if (!Modifier.isStatic(f.getModifiers()) && f.getType() == String.class) {
                    f.setAccessible(true);
                    nodeIdField = f;
                    break;
                }
            }

            String[] names = resolveClassNames(app, sourceDir);
            if (names == null) {
                XposedCtx.log(TAG, "Wear OS sender/transport not found via DexKit");
                return;
            }
            Class<?> transportCls = XposedCtx.findClass(names[1], cl);
            if (transportCls == null) {
                XposedCtx.log(TAG, "Transport class not loadable: " + names[1]);
                return;
            }
            hookTransport(transportCls);
            XposedCtx.log(TAG, "Hooked Maps Wear OS bridge (sender=" + names[0] + ", transport=" + names[1] + ")");
        } catch (Throwable t) {
            XposedCtx.logErr(TAG, "resolveAndHook failed", t);
        }
    }

    private static String[] resolveClassNames(Application app, String sourceDir) {
        String key = versionKey(app);
        File cache = new File(app.getCodeCacheDir(), "mfe_maps_wear.cache");
        if (key != null && cache.isFile()) {
            try {
                List<String> lines = Files.readAllLines(cache.toPath(), StandardCharsets.UTF_8);
                if (lines.size() >= 3 && key.equals(lines.get(0))) {
                    return new String[]{lines.get(1), lines.get(2)};
                }
            } catch (Throwable ignored) {
            }
        }
        System.loadLibrary("dexkit");
        String senderName = null;
        try (DexKitBridge bridge = DexKitBridge.create(sourceDir)) {
            List<ClassData> hits = bridge.findClass(FindClass.create()
                    .matcher(ClassMatcher.create()
                            .usingStrings("/navigation_route", "/navigation_guidance", "/navigation_stopped")));
            if (!hits.isEmpty()) {
                senderName = hits.get(0).getName();
            }
        } catch (Throwable t) {
            XposedCtx.logErr(TAG, "DexKit scan failed", t);
            return null;
        }
        if (senderName == null) return null;
        Class<?> senderCls = XposedCtx.findClass(senderName, app.getClassLoader());
        if (senderCls == null) return null;
        Class<?> transportCls = findTransportClass(senderCls);
        if (transportCls == null) return null;
        String[] result = new String[]{senderName, transportCls.getName()};
        if (key != null) {
            try {
                Files.write(cache.toPath(), (key + "\n" + result[0] + "\n" + result[1] + "\n").getBytes(StandardCharsets.UTF_8));
            } catch (Throwable ignored) {
            }
        }
        return result;
    }

    private static String versionKey(Application app) {
        try {
            android.content.pm.PackageInfo pi = app.getPackageManager().getPackageInfo(app.getPackageName(), 0);
            return app.getPackageName() + ":" + pi.versionName + ":" + pi.getLongVersionCode();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Class<?> findTransportClass(Class<?> senderCls) {
        for (Field f : senderCls.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) continue;
            Class<?> c = f.getType();
            if (c.isPrimitive() || c.getName().startsWith("java.") || c.getName().startsWith("android.")) continue;
            boolean hasGetNodes = false, hasSendSet = false, hasSendOne = false;
            for (Method m : c.getDeclaredMethods()) {
                Class<?>[] p = m.getParameterTypes();
                if (p.length == 0 && m.getReturnType() == Set.class) hasGetNodes = true;
                if (p.length == 3 && p[0] == String.class && p[1] == byte[].class && p[2] == Set.class) hasSendSet = true;
                if (p.length == 3 && p[0] == String.class && p[1] == String.class && p[2] == byte[].class) hasSendOne = true;
            }
            if (hasGetNodes && hasSendSet && hasSendOne) return c;
        }
        return null;
    }

    private static void hookTransport(Class<?> c) {
        for (Method m : c.getDeclaredMethods()) {
            Class<?>[] p = m.getParameterTypes();
            if (p.length == 0 && m.getReturnType() == Set.class) {
                XposedCtx.hook(m, chain -> {
                    Object res = chain.proceed();
                    Set<Object> out = new HashSet<>();
                    if (res instanceof Set) out.addAll((Set<?>) res);
                    if (virtualNode != null) out.add(virtualNode);
                    return out;
                });
            } else if (p.length == 0 && m.getReturnType() == boolean.class) {
                XposedCtx.hook(m, chain -> Boolean.TRUE);
            } else if (p.length == 1 && p[0] == String.class && m.getReturnType() == boolean.class) {
                XposedCtx.hook(m, chain -> VIRTUAL_NODE_ID.equals(chain.getArg(0)) ? Boolean.TRUE : chain.proceed());
            } else if (p.length == 3 && p[0] == String.class && p[1] == byte[].class && p[2] == Set.class) {
                XposedCtx.hook(m, chain -> {
                    String path = (String) chain.getArg(0);
                    byte[] data = (byte[]) chain.getArg(1);
                    Set<?> nodes = (Set<?>) chain.getArg(2);
                    if (containsVirtualNode(nodes)) {
                        dispatch(path, data);
                        Set<Object> rest = stripVirtualNode(nodes);
                        if (rest.isEmpty()) return null;
                        return chain.proceed(new Object[]{path, data, rest});
                    }
                    return chain.proceed();
                });
            } else if (p.length == 3 && p[0] == String.class && p[1] == String.class && p[2] == byte[].class) {
                XposedCtx.hook(m, chain -> {
                    String nodeId = (String) chain.getArg(0);
                    if (VIRTUAL_NODE_ID.equals(nodeId)) {
                        dispatch((String) chain.getArg(1), (byte[]) chain.getArg(2));
                        return null;
                    }
                    return chain.proceed();
                });
            }
        }
    }

    private static void dispatch(String path, byte[] data) {
        Application app = appContext;
        if (app == null || path == null) return;
        try {
            if ("/navigation_route".equals(path)) {
                MapsProtoDecoder.RouteData r = MapsProtoDecoder.decodeRoute(data);
                if (r == null) return;
                lastFullRoute = r;
                hasCorridorCenter = false;
                sendRouteSlice(app, r, 0.0, 0.0, false);
                XposedCtx.log(TAG, "Sent full-detail route corridor (total=" + (r.fullLatLng.length / 2) + " pts) to Mi Fitness");
            } else if ("/navigation_guidance".equals(path)) {
                MapsProtoDecoder.GuidanceData g = MapsProtoDecoder.decodeGuidance(data);
                if (g == null) return;
                if (g.hasLocation && lastFullRoute != null) {
                    if (!hasCorridorCenter
                            || AnchorMath.distanceMeters(corridorCenterLat, corridorCenterLng, g.lat, g.lng) >= CORRIDOR_REFRESH_M) {
                        corridorCenterLat = g.lat;
                        corridorCenterLng = g.lng;
                        hasCorridorCenter = true;
                        sendRouteSlice(app, lastFullRoute, g.lat, g.lng, true);
                    }
                }
                long now = System.currentTimeMillis();
                int iconHash = g.iconPng != null ? java.util.Arrays.hashCode(g.iconPng) : 0;
                boolean changed = !g.instruction.equals(lastInstruction) || (iconHash != 0 && iconHash != lastIconHash);
                if (!changed && now - lastGuidanceAt < MIN_GUIDANCE_GAP_MS) {
                    return;
                }
                lastGuidanceAt = now;
                lastInstruction = g.instruction;
                if (iconHash != 0) lastIconHash = iconHash;
                Intent i = new Intent(ACTION_GUIDANCE).setPackage(MI_FITNESS_PKG);
                i.putExtra("sid", g.sessionId);
                i.putExtra("hasLoc", g.hasLocation);
                i.putExtra("lat", g.lat);
                i.putExtra("lng", g.lng);
                i.putExtra("brg", g.bearing);
                i.putExtra("spd", g.speed);
                i.putExtra("dist", g.distText);
                i.putExtra("eta", g.etaText);
                i.putExtra("instr", g.instruction);
                i.putExtra("turnM", g.turnMeters);
                i.putExtra("remS", g.remSeconds);
                i.putExtra("remM", g.remMeters);
                if (changed && g.iconPng != null && g.iconPng.length <= 16_384) {
                    i.putExtra("icon", g.iconPng);
                }
                sendShared(app, i);
            } else if ("/navigation_stopped".equals(path)) {
                lastInstruction = "";
                lastIconHash = 0;
                lastGuidanceAt = 0L;
                lastFullRoute = null;
                hasCorridorCenter = false;
                Intent i = new Intent(ACTION_STOPPED).setPackage(MI_FITNESS_PKG);
                sendShared(app, i);
                XposedCtx.log(TAG, "Sent stopped to Mi Fitness");
            }
        } catch (Throwable t) {
            XposedCtx.logErr(TAG, "dispatch failed for " + path, t);
        }
    }

    private static void sendRouteSlice(Application app, MapsProtoDecoder.RouteData r,
                                       double lat, double lng, boolean hasCenter) {
        double[] slice = MapsProtoDecoder.sliceCorridor(r.fullLatLng, lat, lng, hasCenter);
        Intent i = new Intent(ACTION_ROUTE).setPackage(MI_FITNESS_PKG);
        i.putExtra("sid", r.sessionId);
        i.putExtra("destName", r.destName);
        i.putExtra("destLat", r.destLat);
        i.putExtra("destLng", r.destLng);
        i.putExtra("poly", slice);
        sendShared(app, i);
    }

    private static void sendShared(Application app, Intent intent) {
        if (Build.VERSION.SDK_INT >= 34) {
            Bundle opts = BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle();
            app.sendBroadcast(intent, null, opts);
        } else {
            app.sendBroadcast(intent);
        }
    }

    private static boolean containsVirtualNode(Set<?> nodes) {
        if (nodes == null || nodes.isEmpty()) return false;
        for (Object n : nodes) if (isVirtualNode(n)) return true;
        return false;
    }

    private static Set<Object> stripVirtualNode(Set<?> nodes) {
        Set<Object> out = new HashSet<>();
        for (Object n : nodes) if (!isVirtualNode(n)) out.add(n);
        return out;
    }

    private static boolean isVirtualNode(Object n) {
        if (n == null) return false;
        if (n == virtualNode) return true;
        Field f = nodeIdField;
        if (f == null) return false;
        try {
            return VIRTUAL_NODE_ID.equals(f.get(n));
        } catch (Throwable ignored) {
            return false;
        }
    }
}
