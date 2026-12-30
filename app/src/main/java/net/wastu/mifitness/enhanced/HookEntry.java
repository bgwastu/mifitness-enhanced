package net.wastu.mifitness.enhanced;

import android.content.SharedPreferences;

import androidx.annotation.NonNull;

import io.github.libxposed.api.XposedModule;

public class HookEntry extends XposedModule {

    private static final String TAG = "MiFitnessEnhanced";
    private static final String TARGET_MI_FITNESS = "com.xiaomi.wearable";
    private static final String TARGET_MAPS = "com.google.android.apps.maps";

    static final NavConfig CONFIG = new NavConfig();
    private SharedPreferences remotePrefs;
    private SharedPreferences.OnSharedPreferenceChangeListener prefsListener;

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
            loadRemoteConfig();
            ClassLoader cl = param.getClassLoader();
            NoTrackHooks.install(cl);
            if (android.os.Build.VERSION.SDK_INT < 28 || android.app.Application.getProcessName().endsWith(":device")) {
                NotificationHooks.install(cl, param.getApplicationInfo().sourceDir);
            }
        } else if (TARGET_MAPS.equals(pkg)) {
            loadRemoteConfig();
            MapsWearHook.install(param.getClassLoader(), param.getApplicationInfo().sourceDir);
        }
    }

    private void loadRemoteConfig() {
        if ((getFrameworkProperties() & PROP_CAP_REMOTE) == 0L) {
            XposedCtx.log(TAG, "Remote preferences unavailable, using defaults");
            return;
        }
        try {
            remotePrefs = getRemotePreferences(NavConfig.PREFS_GROUP);
            CONFIG.load(remotePrefs);
            prefsListener = (sp, key) -> {
                CONFIG.load(sp);
                XposedCtx.log(TAG, "Reloaded nav_prefs key=" + key);
            };
            remotePrefs.registerOnSharedPreferenceChangeListener(prefsListener);
        } catch (Throwable t) {
            XposedCtx.logErr(TAG, "Failed loading remote preferences", t);
        }
    }
}
