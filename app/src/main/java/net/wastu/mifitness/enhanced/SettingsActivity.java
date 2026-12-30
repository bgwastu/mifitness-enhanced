package net.wastu.mifitness.enhanced;

import android.app.Activity;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Bundle;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

import androidx.annotation.NonNull;

import java.util.Collections;
import java.util.List;

import io.github.libxposed.service.XposedService;
import io.github.libxposed.service.XposedServiceHelper;

/**
 * Four-card settings UI (inspired by G Navigation's Watch display screen) backed by
 * libxposed Remote Preferences ("nav_prefs"). Zero AndroidX layout dependencies.
 */
public class SettingsActivity extends Activity {

    private SharedPreferences prefs;
    private XposedService xposedService;
    private TextView statusText;
    private LinearLayout content;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        int pad = dp(16);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#0e1014"));
        root.setPadding(pad, dp(40), pad, pad);

        TextView title = new TextView(this);
        title.setText("Mi Fitness Enhanced");
        title.setTextSize(22);
        title.setTextColor(Color.WHITE);
        root.addView(title);

        statusText = new TextView(this);
        statusText.setText("Connecting to Vector/LSPosed service...");
        statusText.setTextSize(13);
        statusText.setTextColor(Color.parseColor("#9aa0a6"));
        statusText.setPadding(0, dp(4), 0, dp(16));
        root.addView(statusText);

        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        root.addView(content);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.parseColor("#0e1014"));
        scroll.addView(root);
        setContentView(scroll);

        XposedServiceHelper.registerListener(new XposedServiceHelper.OnServiceListener() {
            @Override
            public void onServiceBind(@NonNull XposedService service) {
                runOnUiThread(() -> {
                    try {
                        xposedService = service;
                        prefs = service.getRemotePreferences(NavConfig.PREFS_GROUP);
                        statusText.setText("Connected: " + service.getFrameworkName() + " " + service.getFrameworkVersion());
                        renderCards();
                    } catch (Throwable t) {
                        statusText.setText("Remote prefs unavailable: " + t.getMessage());
                    }
                });
            }

            @Override
            public void onServiceDied(@NonNull XposedService service) {
                runOnUiThread(() -> statusText.setText("Xposed service disconnected"));
            }
        });
    }

    private void renderCards() {
        content.removeAllViews();
        NavConfig cfg = new NavConfig();
        cfg.load(prefs);

        // Card 1: Target band app & auto-launch
        LinearLayout c1 = card("Band App & Mode");
        c1.addView(toggle("Enable Google Maps bridge", cfg.enabled, v -> putBool(NavConfig.KEY_ENABLED, v)));
        c1.addView(toggle("Auto-open app on trip start", cfg.autoOpen, v -> putBool(NavConfig.KEY_AUTO_OPEN, v)));
        RadioGroup appGroup = new RadioGroup(this);
        RadioButton omb = radio("OpenMemeBand Navigate (" + NavConfig.PKG_OMB_NAV + ")", NavConfig.PKG_OMB_NAV.equals(cfg.bandAppPkg));
        RadioButton custom = radio("Custom Halo+ (" + NavConfig.PKG_CUSTOM_NAV + ")", NavConfig.PKG_CUSTOM_NAV.equals(cfg.bandAppPkg));
        appGroup.addView(omb);
        appGroup.addView(custom);
        appGroup.setOnCheckedChangeListener((g, id) -> putString(NavConfig.KEY_BAND_APP_PKG, id == custom.getId() ? NavConfig.PKG_CUSTOM_NAV : NavConfig.PKG_OMB_NAV));
        c1.addView(appGroup);

        if (xposedService != null) {
            List<String> scope = xposedService.getScope();
            boolean mapsEnabled = scope != null && scope.contains("com.google.android.apps.maps");
            TextView scopeTxt = new TextView(this);
            scopeTxt.setText("Google Maps Wear OS hook scope: " + (mapsEnabled ? "enabled" : "not enabled"));
            scopeTxt.setTextColor(Color.parseColor(mapsEnabled ? "#3ee08f" : "#ffd43b"));
            scopeTxt.setPadding(0, dp(8), 0, dp(4));
            c1.addView(scopeTxt);
            if (!mapsEnabled) {
                Button reqBtn = new Button(this);
                reqBtn.setText("Enable Google Maps Scope");
                reqBtn.setBackgroundColor(Color.parseColor("#ffd43b"));
                reqBtn.setTextColor(Color.BLACK);
                reqBtn.setOnClickListener(v -> xposedService.requestScope(
                        Collections.singletonList("com.google.android.apps.maps"),
                        new XposedService.OnScopeEventListener() {
                            @Override
                            public void onScopeRequestApproved(@NonNull List<String> approved) {
                                runOnUiThread(() -> renderCards());
                            }

                            @Override
                            public void onScopeRequestFailed(@NonNull String message) {
                                runOnUiThread(() -> statusText.setText("Scope request: " + message));
                            }
                        }));
                c1.addView(reqBtn);
            }
        }
        content.addView(c1);

        // Card 2: Text & Color
        LinearLayout c2 = card("Text & Color");
        RadioGroup colorGroup = new RadioGroup(this);
        RadioButton yellow = radio("Amber Yellow (#ffd43b)", NavConfig.ACCENT_YELLOW.equalsIgnoreCase(cfg.accentColor));
        RadioButton green = radio("Halo Green (#3ee08f)", NavConfig.ACCENT_GREEN.equalsIgnoreCase(cfg.accentColor));
        colorGroup.addView(yellow);
        colorGroup.addView(green);
        colorGroup.setOnCheckedChangeListener((g, id) -> putString(NavConfig.KEY_ACCENT_COLOR, id == green.getId() ? NavConfig.ACCENT_GREEN : NavConfig.ACCENT_YELLOW));
        c2.addView(colorGroup);
        c2.addView(toggle("Larger street text (custom app)", cfg.largeText, v -> putBool(NavConfig.KEY_LARGE_TEXT, v)));
        content.addView(c2);

        // Card 3: Trip Info
        LinearLayout c3 = card("Trip Info");
        c3.addView(toggle("Show ETA line", cfg.showEta, v -> putBool(NavConfig.KEY_SHOW_ETA, v)));
        c3.addView(toggle("Show progress dots / traffic", cfg.showDots, v -> putBool(NavConfig.KEY_SHOW_DOTS, v)));
        c3.addView(toggle("Show phone clock", cfg.showClock, v -> putBool(NavConfig.KEY_SHOW_CLOCK, v)));
        content.addView(c3);

        // Card 4: Vibration
        LinearLayout c4 = card("Vibration");
        RadioGroup vibGroup = new RadioGroup(this);
        RadioButton v259 = radio("Band 10 native 2/59 Morse", NavConfig.VIB_BAND_259.equals(cfg.vibMode));
        RadioButton vApp = radio("Band app @system.vibrator", NavConfig.VIB_APP.equals(cfg.vibMode));
        RadioButton vOff = radio("Off", NavConfig.VIB_OFF.equals(cfg.vibMode));
        vibGroup.addView(v259);
        vibGroup.addView(vApp);
        vibGroup.addView(vOff);
        vibGroup.setOnCheckedChangeListener((g, id) -> {
            String mode = id == vApp.getId() ? NavConfig.VIB_APP : (id == vOff.getId() ? NavConfig.VIB_OFF : NavConfig.VIB_BAND_259);
            putString(NavConfig.KEY_VIB_MODE, mode);
        });
        c4.addView(vibGroup);

        TextView closeLbl = new TextView(this);
        closeLbl.setText("Close-turn alert distance: " + cfg.closeMeters + " m");
        closeLbl.setTextColor(Color.parseColor("#d0d5dd"));
        closeLbl.setPadding(0, dp(10), 0, dp(4));
        c4.addView(closeLbl);

        SeekBar bar = new SeekBar(this);
        bar.setMax(180); // 20..200 m
        bar.setProgress(Math.max(0, cfg.closeMeters - 20));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int m = progress + 20;
                closeLbl.setText("Close-turn alert distance: " + m + " m");
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                putInt(NavConfig.KEY_CLOSE_METERS, seekBar.getProgress() + 20);
            }
        });
        c4.addView(bar);
        content.addView(c4);
    }

    private LinearLayout card(String heading) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(Color.parseColor("#1a1d24"));
        int p = dp(14);
        box.setPadding(p, p, p, p);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(12);
        box.setLayoutParams(lp);
        TextView h = new TextView(this);
        h.setText(heading);
        h.setTextSize(15);
        h.setTextColor(Color.parseColor("#ffd43b"));
        h.setPadding(0, 0, 0, dp(8));
        box.addView(h);
        return box;
    }

    private Switch toggle(String label, boolean checked, java.util.function.Consumer<Boolean> onChange) {
        Switch sw = new Switch(this);
        sw.setText(label);
        sw.setTextColor(Color.WHITE);
        sw.setChecked(checked);
        sw.setPadding(0, dp(4), 0, dp(4));
        sw.setOnCheckedChangeListener((b, v) -> onChange.accept(v));
        return sw;
    }

    private RadioButton radio(String label, boolean checked) {
        RadioButton rb = new RadioButton(this);
        rb.setText(label);
        rb.setTextColor(Color.WHITE);
        rb.setChecked(checked);
        return rb;
    }

    private void putBool(String k, boolean v) {
        if (prefs != null) prefs.edit().putBoolean(k, v).apply();
    }

    private void putInt(String k, int v) {
        if (prefs != null) prefs.edit().putInt(k, v).apply();
    }

    private void putString(String k, String v) {
        if (prefs != null) prefs.edit().putString(k, v).apply();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
