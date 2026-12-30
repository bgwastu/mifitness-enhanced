package net.wastu.mifitness.enhanced;

import android.content.SharedPreferences;

/** Minimal Remote Preferences config synced via libxposed service (3 options only). */
final class NavConfig {

    static final String PREFS_GROUP = "nav_prefs";
    static final String BAND_APP_PKG = "net.wastu.mifitness.nav";
    static final int BAND_APP_VERSION_CODE = 3;
    static final String ACCENT_COLOR = "#ffd43b";
    static final int CLOSE_METERS = 50;

    static final String KEY_ENABLED = "nav_enabled";
    static final String KEY_DEFAULT_VIEW = "default_view"; // "map" or "text"
    static final String KEY_VIBRATE = "vibrate";

    static final String VIEW_MAP = "map";
    static final String VIEW_TEXT = "text";

    volatile boolean enabled = true;
    volatile String defaultView = VIEW_MAP;
    volatile boolean vibrate = true;

    void load(SharedPreferences sp) {
        if (sp == null) return;
        enabled = sp.getBoolean(KEY_ENABLED, true);
        String v = sp.getString(KEY_DEFAULT_VIEW, VIEW_MAP);
        defaultView = VIEW_TEXT.equals(v) ? VIEW_TEXT : VIEW_MAP;
        vibrate = sp.getBoolean(KEY_VIBRATE, true);
    }
}
