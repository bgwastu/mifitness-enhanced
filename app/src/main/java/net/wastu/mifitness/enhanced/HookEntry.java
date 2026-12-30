package net.wastu.mifitness.enhanced;

import androidx.annotation.NonNull;

import io.github.libxposed.api.XposedModule;

public class HookEntry extends XposedModule {

    private static final String TAG = "MiFitnessEnhanced";
    private static final String TARGET_MI_FITNESS = "com.xiaomi.wearable";
    private static final String TARGET_MAPS = "com.google.android.apps.maps";

    @Override
    public void onModuleLoaded(@NonNull ModuleLoadedParam param) {
        XposedCtx.attach(this);
        XposedCtx.log(TAG, "Loaded in " + param.getProcessName()
                + " via " + getFrameworkName() + " " + getFrameworkVersion()
                + " (API " + getApiVersion() + ")");
    }

    @Override
    public void onPackageReady(@NonNull PackageReadyParam param) {
        String pkg = param.getPackageName();
        XposedCtx.attach(this);
        if (TARGET_MI_FITNESS.equals(pkg)) {
            ClassLoader cl = param.getClassLoader();
            NoTrackHooks.install(cl);
            if (android.os.Build.VERSION.SDK_INT < 28 || android.app.Application.getProcessName().endsWith(":device")) {
                NotificationHooks.install(cl, param.getApplicationInfo().sourceDir);
            }
        } else if (TARGET_MAPS.equals(pkg)) {
            MapsWearHook.install(param.getClassLoader(), param.getApplicationInfo().sourceDir);
        }
    }
}
