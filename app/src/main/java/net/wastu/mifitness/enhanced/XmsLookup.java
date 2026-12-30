package net.wastu.mifitness.enhanced;

import android.content.Context;

import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.result.MethodData;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

/**
 * Resolves Mi Fitness XMS and MiWearCoreClient members via direct reflection first,
 * falling back to DexKit 2.3.1 (cached per host versionName:versionCode) if renamed.
 */
final class XmsLookup {

    private static final String TAG = "MiFitnessEnhanced/Lookup";

    static final String XMS_SERVICE_CLASS = "com.xiaomi.xms.wearable.WearableXmsService";
    static final String DEVICE_MODEL_EXT_CLASS = "com.xiaomi.xms.wearable.extensions.DeviceModelExtKt";
    static final String DEVICE_MODEL_CLASS = "com.xiaomi.fitness.device.manager.export.WearableDeviceModel";
    static final String DEVICE_MANAGER_CLASS = "com.xiaomi.fitness.device.manager.export.WearableDeviceManager";
    static final String DEVICE_MANAGER_EXT_CLASS = "com.xiaomi.fitness.device.manager.export.DeviceManagerExtKt";
    static final String CORE_CLIENT_CLASS = "com.xiaomi.wearable.core.client.IMiWearCoreClient";
    static final String CORE_CALLBACK_CLASS = "com.xiaomi.wearable.core.ICallback";

    Class<?> xmsServiceClass;
    Class<?> deviceModelClass;
    Method syncPhoneAppStatus;
    Method sendPhoneMessage;
    Method launchApp;
    Method getInstalledWatchApp;
    Method isSupportThirdPartyApp;
    Class<?> appInfoClass;
    Field infoPkgField;
    Field infoFpField;
    Class<?> callbackClass;
    Class<?> coreCallbackClass;
    Method coreCallMethod;
    Method coreCapsV1Method;
    Method coreCapsV2Method;
    Method coreCapsV3Method;
    Object coreClientInstance;
    Object kotlinUnit;

    boolean hasCoreClient() {
        return coreClientInstance != null && coreCallMethod != null && coreCallbackClass != null;
    }

    static XmsLookup resolve(ClassLoader cl, Context ctx, String sourceDir) {
        XmsLookup out = new XmsLookup();
        out.xmsServiceClass = XposedCtx.findClass(XMS_SERVICE_CLASS, cl);
        out.deviceModelClass = XposedCtx.findClass(DEVICE_MODEL_CLASS, cl);

        Class<?> dme = XposedCtx.findClass(DEVICE_MODEL_EXT_CLASS, cl);
        if (dme != null) {
            out.readDeviceModelExt(dme);
        }

        // Fallback to DexKit only when reflection misses something (e.g. future obfuscation)
        if ((out.xmsServiceClass == null || !out.hasRequiredXms()) && sourceDir != null) {
            out.resolveViaDexKit(cl, ctx, sourceDir);
        }

        if (out.xmsServiceClass == null || out.deviceModelClass == null || !out.hasRequiredXms()) {
            XposedCtx.log(TAG, "Required XMS classes/methods missing, nav bridge disabled");
            return null;
        }

        if (!out.resolveAppInfoFields()) {
            XposedCtx.log(TAG, "Could not locate package/fingerprint fields on " + out.appInfoClass.getName());
            return null;
        }

        out.callbackClass = out.sendPhoneMessage.getParameterTypes()[4];
        Class<?> unitClass = XposedCtx.findClass("kotlin.Unit", cl);
        if (unitClass != null) {
            try {
                out.kotlinUnit = unitClass.getField("INSTANCE").get(null);
            } catch (Throwable ignored) {
            }
        }
        out.resolveCoreClient(cl);
        return out;
    }

    private boolean hasRequiredXms() {
        return syncPhoneAppStatus != null
                && sendPhoneMessage != null
                && launchApp != null
                && appInfoClass != null;
    }

    private void readDeviceModelExt(Class<?> dme) {
        for (Method m : dme.getDeclaredMethods()) {
            String name = m.getName();
            int count = m.getParameterTypes().length;
            if ("syncPhoneAppStatus".equals(name) && count == 3) {
                syncPhoneAppStatus = m;
                appInfoClass = m.getParameterTypes()[1];
            } else if ("sendPhoneMessage".equals(name) && count == 5) {
                sendPhoneMessage = m;
            } else if ("launchApp".equals(name) && count == 5) {
                launchApp = m;
            } else if ("getInstalledWatchApp".equals(name) && count == 2) {
                getInstalledWatchApp = m;
            } else if ("isSupportThirdPartyApp".equals(name) && count == 1) {
                isSupportThirdPartyApp = m;
            }
        }
    }

    private boolean resolveAppInfoFields() {
        if (appInfoClass == null) return false;
        for (Field f : appInfoClass.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) continue;
            f.setAccessible(true);
            if (infoPkgField == null && f.getType() == String.class) {
                infoPkgField = f;
            } else if (infoFpField == null && f.getType() == byte[].class) {
                infoFpField = f;
            }
        }
        return infoPkgField != null;
    }

    private void resolveCoreClient(ClassLoader cl) {
        try {
            Class<?> iface = XposedCtx.findClass(CORE_CLIENT_CLASS, cl);
            coreCallbackClass = XposedCtx.findClass(CORE_CALLBACK_CLASS, cl);
            if (iface == null || coreCallbackClass == null) return;
            Object companion = iface.getField("Companion").get(null);
            if (companion == null) return;
            Method getInst = companion.getClass().getMethod("getInstance");
            coreClientInstance = getInst.invoke(companion);
            if (coreClientInstance == null) return;
            coreCallMethod = coreClientInstance.getClass().getMethod(
                    "call", int.class, String.class, byte[].class, boolean.class, coreCallbackClass, int.class);
            try {
                coreCapsV1Method = coreClientInstance.getClass().getMethod("getDeviceCapabilities", String.class);
            } catch (Throwable ignored) {
            }
            try {
                coreCapsV2Method = coreClientInstance.getClass().getMethod("getDeviceCapabilitiesV2", String.class);
            } catch (Throwable ignored) {
            }
            try {
                coreCapsV3Method = coreClientInstance.getClass().getMethod("getDeviceCapabilitiesV3", String.class);
            } catch (Throwable ignored) {
            }
            XposedCtx.log(TAG, "Resolved MiWearCoreClient.call for native 2/59 vibration");
        } catch (Throwable t) {
            coreClientInstance = null;
            coreCallMethod = null;
            XposedCtx.logErr(TAG, "MiWearCoreClient unavailable, will fall back to app vibration", t);
        }
    }

    private void resolveViaDexKit(ClassLoader cl, Context ctx, String sourceDir) {
        String cacheKey = hostVersionKey(ctx);
        File cacheFile = ctx != null ? new File(ctx.getCodeCacheDir(), "mfe_xms_dexkit.cache") : null;
        if (cacheFile != null && cacheKey != null && applyCache(cl, cacheFile, cacheKey)) {
            return;
        }
        try {
            System.loadLibrary("dexkit");
        } catch (Throwable t) {
            XposedCtx.logErr(TAG, "DexKit native library load failed", t);
            return;
        }
        try (DexKitBridge bridge = DexKitBridge.create(sourceDir)) {
            String xmsCls = xmsServiceClass != null ? xmsServiceClass.getName() : null;
            String dmeCls = null;
            if (xmsCls == null) {
                List<MethodData> hits = bridge.findMethod(FindMethod.create()
                        .matcher(MethodMatcher.create().usingStrings("onStartCommand error intent is null")));
                if (!hits.isEmpty()) {
                    xmsCls = hits.get(0).getClassName();
                    xmsServiceClass = XposedCtx.findClass(xmsCls, cl);
                }
            }
            if (!hasRequiredXms()) {
                List<MethodData> hits = bridge.findMethod(FindMethod.create()
                        .matcher(MethodMatcher.create()
                                .usingStrings("error :currentDevice is not bluetooth", "packageName", "uri")));
                for (MethodData md : hits) {
                    if (md.getParamCount() == 5) {
                        dmeCls = md.getClassName();
                        Class<?> dme = XposedCtx.findClass(dmeCls, cl);
                        if (dme != null) readDeviceModelExt(dme);
                        break;
                    }
                }
            }
            if (cacheFile != null && cacheKey != null && xmsCls != null && dmeCls != null) {
                String data = cacheKey + "\n" + xmsCls + "\n" + dmeCls + "\n";
                Files.write(cacheFile.toPath(), data.getBytes(StandardCharsets.UTF_8));
            }
            XposedCtx.log(TAG, "DexKit fallback finished (xms=" + (xmsServiceClass != null)
                    + ", dme=" + hasRequiredXms() + ")");
        } catch (Throwable t) {
            XposedCtx.logErr(TAG, "DexKit fallback failed", t);
        }
    }

    private boolean applyCache(ClassLoader cl, File cacheFile, String cacheKey) {
        if (!cacheFile.isFile()) return false;
        try {
            List<String> lines = Files.readAllLines(cacheFile.toPath(), StandardCharsets.UTF_8);
            if (lines.size() < 3 || !cacheKey.equals(lines.get(0))) return false;
            if (xmsServiceClass == null) {
                xmsServiceClass = XposedCtx.findClass(lines.get(1), cl);
            }
            if (!hasRequiredXms()) {
                Class<?> dme = XposedCtx.findClass(lines.get(2), cl);
                if (dme != null) readDeviceModelExt(dme);
            }
            return xmsServiceClass != null && hasRequiredXms();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String hostVersionKey(Context ctx) {
        if (ctx == null) return null;
        try {
            android.content.pm.PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            return ctx.getPackageName() + ":" + pi.versionName + ":" + pi.getLongVersionCode();
        } catch (Throwable ignored) {
            return null;
        }
    }

    static Object resolveDeviceModel(ClassLoader cl) {
        try {
            Class<?> mgrClass = cl.loadClass(DEVICE_MANAGER_CLASS);
            Class<?> extClass = cl.loadClass(DEVICE_MANAGER_EXT_CLASS);
            Object companion = mgrClass.getField("Companion").get(null);
            Object mgr = extClass.getMethod("getInstance", companion.getClass()).invoke(null, companion);
            for (String m : new String[]{"getCurrentDeviceModel", "getDeviceModels", "getDeviceList", "getLocalDeviceModels"}) {
                try {
                    Object r = mgr.getClass().getMethod(m).invoke(mgr);
                    if (r instanceof List) {
                        for (Object item : (List<?>) r) {
                            if (item != null) return item;
                        }
                    } else if (r != null) {
                        return r;
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable t) {
            XposedCtx.logErr(TAG, "resolveDeviceModel failed", t);
        }
        return null;
    }
}
