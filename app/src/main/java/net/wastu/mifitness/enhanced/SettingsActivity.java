package net.wastu.mifitness.enhanced;

import android.app.Activity;
import android.app.BroadcastOptions;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import androidx.annotation.NonNull;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.Collections;
import java.util.List;

import io.github.libxposed.service.XposedService;
import io.github.libxposed.service.XposedServiceHelper;

/** Minimal 2-card settings UI backed by libxposed Remote Preferences ("nav_prefs"). */
public class SettingsActivity extends Activity {

    static final String ACTION_INSTALL_RPK = "net.wastu.mifitness.enhanced.INSTALL_RPK";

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

        // Card 1: Setup & Status
        LinearLayout c1 = card("Setup");
        c1.addView(toggle("Enable Google Maps navigation", cfg.enabled, v -> putBool(NavConfig.KEY_ENABLED, v)));

        if (xposedService != null) {
            List<String> scope = xposedService.getScope();
            boolean mapsOk = scope != null && scope.contains("com.google.android.apps.maps");
            TextView scopeTxt = new TextView(this);
            scopeTxt.setText("Google Maps hook: " + (mapsOk ? "ready" : "needs permission"));
            scopeTxt.setTextColor(Color.parseColor(mapsOk ? "#3ee08f" : "#ffd43b"));
            scopeTxt.setPadding(0, dp(8), 0, dp(4));
            c1.addView(scopeTxt);
            if (!mapsOk) {
                Button reqBtn = button("Enable Google Maps Scope", "#ffd43b", "#000000");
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

        Button installBtn = button("Install Nav App on Band 10", "#262b36", "#ffffff");
        installBtn.setOnClickListener(v -> sendBundledRpk());
        c1.addView(installBtn);
        content.addView(c1);

        // Card 2: Band Display (2 minimal options)
        LinearLayout c2 = card("Band Display");
        RadioGroup viewGroup = new RadioGroup(this);
        RadioButton mapOpt = radio("Sparse Map (tap band to switch)", NavConfig.VIEW_MAP.equals(cfg.defaultView));
        RadioButton textOpt = radio("Turn Arrows (Halo+)", NavConfig.VIEW_TEXT.equals(cfg.defaultView));
        viewGroup.addView(mapOpt);
        viewGroup.addView(textOpt);
        viewGroup.setOnCheckedChangeListener((g, id) ->
                putString(NavConfig.KEY_DEFAULT_VIEW, id == textOpt.getId() ? NavConfig.VIEW_TEXT : NavConfig.VIEW_MAP));
        c2.addView(viewGroup);
        c2.addView(toggle("Vibration alerts (Band 10 Morse)", cfg.vibrate, v -> putBool(NavConfig.KEY_VIBRATE, v)));
        content.addView(c2);
    }

    private void sendBundledRpk() {
        try (InputStream in = getAssets().open("mfe-nav.rpk");
             ByteArrayOutputStream out = new ByteArrayOutputStream(65_536)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            Intent i = new Intent(ACTION_INSTALL_RPK).setPackage("com.xiaomi.wearable");
            i.putExtra("rpk", out.toByteArray());
            i.putExtra("pkg", NavConfig.BAND_APP_PKG);
            i.putExtra("vc", NavConfig.BAND_APP_VERSION_CODE);
            if (Build.VERSION.SDK_INT >= 34) {
                Bundle opts = BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle();
                sendBroadcast(i, null, opts);
            } else {
                sendBroadcast(i);
            }
            statusText.setText("Sent mfe-nav.rpk to Mi Fitness (check band)");
        } catch (Throwable t) {
            statusText.setText("RPK install trigger failed: " + t.getMessage());
        }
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

    private Button button(String text, String bgHex, String fgHex) {
        Button b = new Button(this);
        b.setText(text);
        b.setBackgroundColor(Color.parseColor(bgHex));
        b.setTextColor(Color.parseColor(fgHex));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(10);
        b.setLayoutParams(lp);
        return b;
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

    private void putString(String k, String v) {
        if (prefs != null) prefs.edit().putString(k, v).apply();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
