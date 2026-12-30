package net.wastu.mifitness.enhanced;

import android.content.SharedPreferences;

/** Shared Remote Preferences keys and defaults synced via libxposed service. */
final class NavConfig {

    static final String PREFS_GROUP = "nav_prefs";

    static final String KEY_ENABLED = "nav_enabled";
    static final String KEY_BAND_APP_PKG = "band_app_pkg";
    static final String KEY_ACCENT_COLOR = "accent_color";
    static final String KEY_CLOSE_METERS = "close_meters";
    static final String KEY_VIB_MODE = "vib_mode"; // "band259", "app", "off"
    static final String KEY_SHOW_ETA = "show_eta";
    static final String KEY_SHOW_DOTS = "show_dots";
    static final String KEY_SHOW_CLOCK = "show_clock";
    static final String KEY_LARGE_TEXT = "large_text";
    static final String KEY_AUTO_OPEN = "auto_open";

    static final String PKG_OMB_NAV = "club.touchtech.openmemeband.nav";
    static final String PKG_CUSTOM_NAV = "net.wastu.mifitness.nav";

    static final String ACCENT_YELLOW = "#ffd43b";
    static final String ACCENT_GREEN = "#3ee08f";

    static final String VIB_BAND_259 = "band259";
    static final String VIB_APP = "app";
    static final String VIB_OFF = "off";

    volatile boolean enabled = true;
    volatile String bandAppPkg = PKG_OMB_NAV;
    volatile String accentColor = ACCENT_YELLOW;
    volatile int closeMeters = 50;
    volatile String vibMode = VIB_BAND_259;
    volatile boolean showEta = true;
    volatile boolean showDots = true;
    volatile boolean showClock = true;
    volatile boolean largeText = false;
    volatile boolean autoOpen = true;

    void load(SharedPreferences sp) {
        if (sp == null) return;
        enabled = sp.getBoolean(KEY_ENABLED, true);
        String pkg = sp.getString(KEY_BAND_APP_PKG, PKG_OMB_NAV);
        bandAppPkg = (pkg != null && !pkg.isEmpty()) ? pkg : PKG_OMB_NAV;
        String accent = sp.getString(KEY_ACCENT_COLOR, ACCENT_YELLOW);
        accentColor = (accent != null && accent.startsWith("#")) ? accent : ACCENT_YELLOW;
        closeMeters = Math.max(20, Math.min(200, sp.getInt(KEY_CLOSE_METERS, 50)));
        String vm = sp.getString(KEY_VIB_MODE, VIB_BAND_259);
        vibMode = vm != null ? vm : VIB_BAND_259;
        showEta = sp.getBoolean(KEY_SHOW_ETA, true);
        showDots = sp.getBoolean(KEY_SHOW_DOTS, true);
        showClock = sp.getBoolean(KEY_SHOW_CLOCK, true);
        largeText = sp.getBoolean(KEY_LARGE_TEXT, false);
        autoOpen = sp.getBoolean(KEY_AUTO_OPEN, true);
    }
}
