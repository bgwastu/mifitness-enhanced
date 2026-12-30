package net.wastu.mifitness.enhanced;

import android.app.Application;

import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindClass;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.matchers.ClassMatcher;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.result.ClassData;
import org.luckypray.dexkit.result.MethodData;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Phase A probe scoped to com.google.android.apps.maps: locates the Wear OS navigation sender
 * and transport wrapper via DexKit string anchors, injects one virtual NodeParcelable
 * ("mfe-band10"), blocks sends to it from hitting GMS, and logs protobuf wire dumps.
 */
final class MapsWearProbe {

    private static final String TAG = "MiFitnessEnhanced/MapsProbe";
    private static final String NODE_CLASS = "com.google.android.gms.wearable.internal.NodeParcelable";
    static final String VIRTUAL_NODE_ID = "mfe-band10";
    static final String VIRTUAL_NODE_NAME = "Smart Band 10";

    private static volatile Object virtualNode;
    private static volatile Field nodeIdField;
    private static volatile boolean hooked;
    private static volatile int loggedCount;

    static void install(ClassLoader cl, String sourceDir) {
        // Wait for Application.onCreate so DexKit sees the full split/base APK context once.
        XposedCtx.hookMethod(Application.class, "onCreate", new Class<?>[0], chain -> {
            Object res = chain.proceed();
            if (!hooked) {
                hooked = true;
                Application app = (Application) chain.getThisObject();
                new Thread(() -> resolveAndHook(cl, app, sourceDir), "mfe-maps-probe").start();
            }
            return res;
        });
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

            System.loadLibrary("dexkit");
            String senderClsName = null;
            try (DexKitBridge bridge = DexKitBridge.create(sourceDir)) {
                List<ClassData> hits = bridge.findClass(FindClass.create()
                        .matcher(ClassMatcher.create()
                                .usingStrings("/navigation_route", "/navigation_guidance", "/navigation_stopped")));
                if (!hits.isEmpty()) {
                    senderClsName = hits.get(0).getName();
                } else {
                    List<MethodData> mhits = bridge.findMethod(FindMethod.create()
                            .matcher(MethodMatcher.create().usingStrings("/navigation_guidance")));
                    for (MethodData md : mhits) {
                        if (md.getParamCount() == 1 || md.getParamCount() == 0) {
                            senderClsName = md.getClassName();
                            break;
                        }
                    }
                }
            }

            if (senderClsName == null) {
                XposedCtx.log(TAG, "Could not locate Wear OS sender class via DexKit");
                return;
            }
            Class<?> senderCls = XposedCtx.findClass(senderClsName, cl);
            if (senderCls == null) {
                XposedCtx.log(TAG, "Sender class not loadable: " + senderClsName);
                return;
            }
            XposedCtx.log(TAG, "Found sender class=" + senderClsName);

            // Locate the transport wrapper field inside senderCls by its method signatures.
            Class<?> transportCls = findTransportClass(senderCls);
            if (transportCls == null) {
                XposedCtx.log(TAG, "Could not locate transport wrapper on " + senderClsName);
                return;
            }
            XposedCtx.log(TAG, "Found transport class=" + transportCls.getName());
            hookTransport(transportCls);
            hookSender(senderCls);
            XposedCtx.log(TAG, "Probe armed with virtual node " + VIRTUAL_NODE_ID);
        } catch (Throwable t) {
            XposedCtx.logErr(TAG, "resolveAndHook failed", t);
        }
    }

    private static Class<?> findTransportClass(Class<?> senderCls) {
        for (Field f : senderCls.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) continue;
            Class<?> c = f.getType();
            if (c.isPrimitive() || c.getName().startsWith("java.") || c.getName().startsWith("android.")) {
                continue;
            }
            boolean hasGetNodes = false;
            boolean hasSendSet = false;
            boolean hasSendOne = false;
            for (Method m : c.getDeclaredMethods()) {
                Class<?>[] p = m.getParameterTypes();
                if (p.length == 0 && m.getReturnType() == Set.class) hasGetNodes = true;
                if (p.length == 3 && p[0] == String.class && p[1] == byte[].class && p[2] == Set.class) hasSendSet = true;
                if (p.length == 3 && p[0] == String.class && p[1] == String.class && p[2] == byte[].class) hasSendOne = true;
            }
            if (hasGetNodes && hasSendSet && hasSendOne) {
                return c;
            }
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
                    if (res instanceof Set) {
                        out.addAll((Set<?>) res);
                    }
                    if (virtualNode != null) {
                        out.add(virtualNode);
                    }
                    return out;
                });
            } else if (p.length == 0 && m.getReturnType() == boolean.class) {
                XposedCtx.hook(m, chain -> Boolean.TRUE);
            } else if (p.length == 1 && p[0] == String.class && m.getReturnType() == boolean.class) {
                XposedCtx.hook(m, chain -> {
                    Object arg = chain.getArg(0);
                    if (VIRTUAL_NODE_ID.equals(arg)) return Boolean.TRUE;
                    return chain.proceed();
                });
            } else if (p.length == 3 && p[0] == String.class && p[1] == byte[].class && p[2] == Set.class) {
                XposedCtx.hook(m, chain -> {
                    String path = (String) chain.getArg(0);
                    byte[] data = (byte[]) chain.getArg(1);
                    Set<?> nodes = (Set<?>) chain.getArg(2);
                    if (containsVirtualNode(nodes)) {
                        logPayload("sendSet:" + m.getName(), path, data);
                        Set<Object> remaining = stripVirtualNode(nodes);
                        if (remaining.isEmpty()) {
                            return null; // Never forward virtual node to Play Services.
                        }
                        return chain.proceed(new Object[]{path, data, remaining});
                    }
                    return chain.proceed();
                });
            } else if (p.length == 3 && p[0] == String.class && p[1] == String.class && p[2] == byte[].class) {
                XposedCtx.hook(m, chain -> {
                    String nodeId = (String) chain.getArg(0);
                    String path = (String) chain.getArg(1);
                    byte[] data = (byte[]) chain.getArg(2);
                    if (VIRTUAL_NODE_ID.equals(nodeId)) {
                        logPayload("sendOne:" + m.getName(), path, data);
                        return null;
                    }
                    return chain.proceed();
                });
            }
        }
    }

    private static void hookSender(Class<?> senderCls) {
        for (Method m : senderCls.getDeclaredMethods()) {
            Class<?>[] p = m.getParameterTypes();
            if (p.length == 3 && p[0] == String.class && p[1] == byte[].class && p[2] == Set.class) {
                XposedCtx.hook(m, chain -> {
                    String path = (String) chain.getArg(0);
                    byte[] data = (byte[]) chain.getArg(1);
                    logPayload("sender:" + m.getName(), path, data);
                    return chain.proceed();
                });
            }
        }
    }

    private static boolean containsVirtualNode(Set<?> nodes) {
        if (nodes == null || nodes.isEmpty()) return false;
        for (Object n : nodes) {
            if (isVirtualNode(n)) return true;
        }
        return false;
    }

    private static Set<Object> stripVirtualNode(Set<?> nodes) {
        Set<Object> out = new HashSet<>();
        for (Object n : nodes) {
            if (!isVirtualNode(n)) out.add(n);
        }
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

    private static void logPayload(String via, String path, byte[] data) {
        if (path == null || !path.startsWith("/navigation_")) return;
        int idx = ++loggedCount;
        int len = data != null ? data.length : 0;
        XposedCtx.log(TAG, "#" + idx + " [" + via + "] path=" + path + " len=" + len);
        if (len > 0 && idx <= 40) {
            XposedCtx.log(TAG, "#" + idx + " tree=" + ProtoReader.dump(data, 5));
            XposedCtx.log(TAG, "#" + idx + " hex=" + ProtoReader.toHex(data, 512));
        }
    }
}
