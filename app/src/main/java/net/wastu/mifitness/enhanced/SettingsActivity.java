package net.wastu.mifitness.enhanced;

import android.app.Activity;
import android.app.BroadcastOptions;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import androidx.annotation.NonNull;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.util.Collections;
import java.util.List;

import io.github.libxposed.service.XposedService;
import io.github.libxposed.service.XposedServiceHelper;

/** Minimal dual-theme status UI for Mi Fitness Enhanced (no clutter, keeps state across refreshes). */
public class SettingsActivity extends Activity {

    static final String ACTION_INSTALL_RPK = "net.wastu.mifitness.enhanced.INSTALL_RPK";
    static final String ACTION_QUERY_STATUS = "net.wastu.mifitness.enhanced.QUERY_STATUS";
    static final String ACTION_STATUS_UPDATE = "net.wastu.mifitness.enhanced.STATUS_UPDATE";

    private static final String MI_FITNESS_PKG = "com.xiaomi.wearable";
    private static final String MAPS_PKG = "com.google.android.apps.maps";

    private static final class Palette {
        final int bg;
        final int card;
        final int divider;
        final int text;
        final int text2;
        final int neutralBg;
        final int neutralFg;
        final int redBg;
        final int redFg;
        final int btnBg;
        final int btnFg;
        final int switchOn;

        Palette(int bg, int card, int divider, int text, int text2,
                int neutralBg, int neutralFg, int redBg, int redFg,
                int btnBg, int btnFg, int switchOn) {
            this.bg = bg;
            this.card = card;
            this.divider = divider;
            this.text = text;
            this.text2 = text2;
            this.neutralBg = neutralBg;
            this.neutralFg = neutralFg;
            this.redBg = redBg;
            this.redFg = redFg;
            this.btnBg = btnBg;
            this.btnFg = btnFg;
            this.switchOn = switchOn;
        }
    }

    private static final Palette DARK = new Palette(
            Color.parseColor("#0C0D0E"), Color.parseColor("#17181A"), Color.parseColor("#26282B"),
            Color.parseColor("#F3F4F6"), Color.parseColor("#A5A9B0"),
            Color.parseColor("#26282B"), Color.parseColor("#C9CCD1"),
            Color.parseColor("#30191A"), Color.parseColor("#FF8080"),
            Color.parseColor("#F3F4F6"), Color.parseColor("#17181A"),
            Color.parseColor("#1E9E6A"));

    private static final Palette LIGHT = new Palette(
            Color.parseColor("#F3F4F6"), Color.parseColor("#FFFFFF"), Color.parseColor("#E8EAED"),
            Color.parseColor("#17181A"), Color.parseColor("#5B6068"),
            Color.parseColor("#E8EAED"), Color.parseColor("#4B5158"),
            Color.parseColor("#FBE7E6"), Color.parseColor("#B3261E"),
            Color.parseColor("#17181A"), Color.parseColor("#FFFFFF"),
            Color.parseColor("#04724D"));

    // Hold XposedService and last watch status process-wide so theme flips/resumes never flash "Inactive".
    private static volatile XposedService sXposedService;
    private static boolean sListenerRegistered;
    private static WeakReference<SettingsActivity> sCurrent = new WeakReference<>(null);
    private static boolean sStatusLoaded;
    private static boolean sBandConnected;
    private static boolean sAppInstalled;
    private static int sInstalledVc = -1;
    private static boolean sInstalling;
    private static String sStepText = "";
    private static int sStepCur;
    private static int sStepMax;
    private static String sErrorText = "";

    private final Handler main = new Handler(Looper.getMainLooper());
    private boolean receiverRegistered;
    private Palette pal;
    private LinearLayout statusCard;
    private LinearLayout toggleCard;

    private final Runnable queryTimeout = () -> {
        if (!sInstalling) {
            if (!sStatusLoaded) {
                sErrorText = "No reply from Mi Fitness";
            }
            render();
        }
    };

    private final BroadcastReceiver statusReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || !ACTION_STATUS_UPDATE.equals(intent.getAction())) return;
            if (Build.VERSION.SDK_INT >= 34 && !MI_FITNESS_PKG.equals(getSentFromPackage())) return;
            main.removeCallbacks(queryTimeout);
            sStatusLoaded = true;
            sBandConnected = intent.getBooleanExtra("connected", false);
            sAppInstalled = intent.getBooleanExtra("installed", false);
            sInstalledVc = intent.getIntExtra("installedVc", -1);
            sInstalling = intent.getBooleanExtra("installing", false);
            sStepText = safe(intent.getStringExtra("step"));
            sStepCur = intent.getIntExtra("cur", 0);
            sStepMax = intent.getIntExtra("max", 0);
            sErrorText = safe(intent.getStringExtra("error"));
            render();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        int night = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        pal = (night == Configuration.UI_MODE_NIGHT_NO) ? LIGHT : DARK;

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(pal.bg);
        scroll.setFillViewport(true);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(24), dp(20), dp(24));
        scroll.addView(root);

        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int top;
            int bot;
            if (Build.VERSION.SDK_INT >= 30) {
                Insets bars = insets.getInsets(WindowInsets.Type.systemBars());
                top = bars.top;
                bot = bars.bottom;
            } else {
                top = insets.getSystemWindowInsetTop();
                bot = insets.getSystemWindowInsetBottom();
            }
            v.setPadding(dp(20), top + dp(24), dp(20), bot + dp(24));
            return insets;
        });

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(0, 0, 0, dp(16));

        TextView title = text("Mi Fitness Enhanced", 24, pal.text, true);
        title.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        header.addView(title);

        ImageButton refreshBtn = new ImageButton(this);
        refreshBtn.setContentDescription("Refresh");
        refreshBtn.setImageResource(android.R.drawable.ic_popup_sync);
        refreshBtn.setColorFilter(pal.text2);
        refreshBtn.setBackground(null);
        refreshBtn.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int pad = dp(12);
        refreshBtn.setPadding(pad, pad, pad, pad);
        refreshBtn.setLayoutParams(new LinearLayout.LayoutParams(dp(48), dp(48)));
        refreshBtn.setOnClickListener(v -> {
            sErrorText = "";
            queryWatchStatus();
        });
        header.addView(refreshBtn);
        root.addView(header);

        statusCard = card();
        root.addView(statusCard);

        toggleCard = card();
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = dp(12);
        toggleCard.setLayoutParams(tlp);
        root.addView(toggleCard);

        setContentView(scroll);
        root.requestApplyInsets();
        registerStatusReceiver();
        bindXposedOnce();
        render();
    }

    @Override
    protected void onResume() {
        super.onResume();
        sCurrent = new WeakReference<>(this);
        render();
        if (!sInstalling) {
            queryWatchStatus();
        }
    }

    @Override
    protected void onDestroy() {
        main.removeCallbacks(queryTimeout);
        if (sCurrent.get() == this) {
            sCurrent.clear();
        }
        if (receiverRegistered) {
            try {
                unregisterReceiver(statusReceiver);
            } catch (Throwable ignored) {
            }
            receiverRegistered = false;
        }
        super.onDestroy();
    }

    private void bindXposedOnce() {
        sCurrent = new WeakReference<>(this);
        if (sListenerRegistered) return;
        sListenerRegistered = true;
        XposedServiceHelper.registerListener(new XposedServiceHelper.OnServiceListener() {
            @Override
            public void onServiceBind(@NonNull XposedService service) {
                sXposedService = service;
                SettingsActivity act = sCurrent.get();
                if (act != null) {
                    act.runOnUiThread(() -> {
                        act.render();
                        act.queryWatchStatus();
                    });
                }
            }

            @Override
            public void onServiceDied(@NonNull XposedService service) {
                sXposedService = null;
                SettingsActivity act = sCurrent.get();
                if (act != null) {
                    act.runOnUiThread(act::render);
                }
            }
        });
    }

    private void registerStatusReceiver() {
        if (receiverRegistered) return;
        IntentFilter filter = new IntentFilter(ACTION_STATUS_UPDATE);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(statusReceiver, filter, Context.RECEIVER_EXPORTED);
        } else {
            registerReceiver(statusReceiver, filter);
        }
        receiverRegistered = true;
    }

    private void queryWatchStatus() {
        // Keep last known values visible until Mi Fitness replies or times out.
        main.removeCallbacks(queryTimeout);
        main.postDelayed(queryTimeout, 9_000L);
        sendToMiFitness(new Intent(ACTION_QUERY_STATUS).setPackage(MI_FITNESS_PKG));
    }

    private void render() {
        statusCard.removeAllViews();
        toggleCard.removeAllViews();

        XposedService svc = sXposedService;
        boolean mapsOk = false;
        boolean xposedOk = false;
        if (svc != null) {
            try {
                List<String> scope = svc.getScope();
                mapsOk = scope != null && scope.contains(MAPS_PKG);
                xposedOk = true;
            } catch (Throwable ignored) {
                sXposedService = null;
            }
        }
        boolean hookLive = xposedOk || sStatusLoaded;

        statusCard.addView(hookLive
                ? plainRow("Xposed", "Active")
                : pillRow("Xposed", "Inactive", pal.redBg, pal.redFg));
        statusCard.addView(divider());

        if (mapsOk) {
            statusCard.addView(plainRow("Google Maps", "Ready"));
        } else if (xposedOk) {
            statusCard.addView(pillRow("Google Maps", "Missing", pal.redBg, pal.redFg));
            Button scopeBtn = styledButton("Grant Scope");
            scopeBtn.setOnClickListener(v -> svc.requestScope(
                    Collections.singletonList(MAPS_PKG),
                    new XposedService.OnScopeEventListener() {
                        @Override
                        public void onScopeRequestApproved(@NonNull List<String> approved) {
                            runOnUiThread(() -> render());
                        }

                        @Override
                        public void onScopeRequestFailed(@NonNull String message) {
                            runOnUiThread(() -> {
                                sErrorText = message;
                                render();
                            });
                        }
                    }));
            statusCard.addView(scopeBtn);
        } else {
            statusCard.addView(pillRow("Google Maps", "Unknown", pal.neutralBg, pal.neutralFg));
        }
        statusCard.addView(divider());

        String verLabel = NavConfig.BAND_APP_VERSION_NAME.startsWith("v")
                ? NavConfig.BAND_APP_VERSION_NAME.substring(1)
                : NavConfig.BAND_APP_VERSION_NAME;
        if (sInstalling) {
            statusCard.addView(pillRow("Watch App", "Installing", pal.neutralBg, pal.neutralFg));
        } else if (!sStatusLoaded) {
            statusCard.addView(sErrorText.isEmpty()
                    ? pillRow("Watch App", "Checking", pal.neutralBg, pal.neutralFg)
                    : pillRow("Watch App", "Offline", pal.redBg, pal.redFg));
        } else if (!sBandConnected) {
            statusCard.addView(pillRow("Watch App", "Offline", pal.redBg, pal.redFg));
        } else if (sAppInstalled && sInstalledVc >= NavConfig.BAND_APP_VERSION_CODE) {
            statusCard.addView(plainRow("Watch App", verLabel));
        } else if (sAppInstalled) {
            statusCard.addView(pillRow("Watch App", "Update", pal.neutralBg, pal.neutralFg));
        } else {
            statusCard.addView(pillRow("Watch App", "Missing", pal.redBg, pal.redFg));
        }

        if (sInstalling) {
            ProgressBar bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
            bar.setIndeterminate(sStepMax <= 0);
            bar.setProgressTintList(ColorStateList.valueOf(pal.btnBg));
            bar.setProgressBackgroundTintList(ColorStateList.valueOf(pal.divider));
            bar.setIndeterminateTintList(ColorStateList.valueOf(pal.btnBg));
            if (sStepMax > 0) {
                bar.setMax(sStepMax);
                bar.setProgress(Math.min(sStepCur, sStepMax));
            }
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(6));
            blp.bottomMargin = dp(10);
            bar.setLayoutParams(blp);
            statusCard.addView(bar);

            if (!sStepText.isEmpty()) {
                TextView step = text(sStepText, 12, pal.text2, false);
                step.setPadding(0, 0, 0, dp(12));
                statusCard.addView(step);
            }
        }

        if (!sErrorText.isEmpty() && !sInstalling) {
            TextView err = text(sErrorText, 13, pal.redFg, false);
            err.setPadding(0, 0, 0, dp(12));
            statusCard.addView(err);
        }

        boolean needsAction = sStatusLoaded && sBandConnected
                && (!sAppInstalled || sInstalledVc < NavConfig.BAND_APP_VERSION_CODE);
        if (needsAction && !sInstalling) {
            String label = sAppInstalled
                    ? "Update to " + NavConfig.BAND_APP_VERSION_NAME
                    : "Install " + NavConfig.BAND_APP_VERSION_NAME;
            Button btn = styledButton(label);
            btn.setOnClickListener(v -> startInstall());
            statusCard.addView(btn);
        }

        toggleCard.addView(alarmSyncRow(svc));
    }

    private LinearLayout alarmSyncRow(XposedService svc) {
        LinearLayout row = baseRow();
        TextView label = text("Alarm & Timer Sync", 16, pal.text, false);
        label.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        label.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(label);

        Switch sw = new Switch(this);
        boolean enabled = true;
        boolean writable = false;
        if (svc != null) {
            try {
                enabled = svc.getRemotePreferences(NavConfig.PREFS_NAME)
                        .getBoolean(NavConfig.PREF_ALARM_SYNC, true);
                writable = true;
            } catch (Throwable ignored) {
            }
        }
        sw.setChecked(enabled);
        sw.setEnabled(writable);
        int[][] states = new int[][]{
                new int[]{android.R.attr.state_checked},
                new int[]{}
        };
        sw.setThumbTintList(new ColorStateList(states, new int[]{Color.WHITE, Color.WHITE}));
        sw.setTrackTintList(new ColorStateList(states, new int[]{pal.switchOn, pal.divider}));
        if (writable) {
            final XposedService target = svc;
            sw.setOnCheckedChangeListener((buttonView, isChecked) -> {
                try {
                    target.getRemotePreferences(NavConfig.PREFS_NAME)
                            .edit()
                            .putBoolean(NavConfig.PREF_ALARM_SYNC, isChecked)
                            .apply();
                } catch (Throwable t) {
                    sErrorText = t.getMessage() != null ? t.getMessage() : "Failed saving preference";
                    render();
                }
            });
        }
        row.addView(sw);
        return row;
    }

    private void startInstall() {
        sErrorText = "";
        sInstalling = true;
        sStepText = "Reading package...";
        sStepCur = 0;
        sStepMax = 1;
        render();

        try (InputStream in = getAssets().open("mfe-nav.rpk");
             ByteArrayOutputStream out = new ByteArrayOutputStream(160_000)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            Intent i = new Intent(ACTION_INSTALL_RPK).setPackage(MI_FITNESS_PKG);
            i.putExtra("rpk", out.toByteArray());
            i.putExtra("pkg", NavConfig.BAND_APP_PKG);
            i.putExtra("vc", NavConfig.BAND_APP_VERSION_CODE);
            sendToMiFitness(i);
        } catch (Throwable t) {
            sInstalling = false;
            sErrorText = t.getMessage() != null ? t.getMessage() : "Install failed";
            render();
        }
    }

    private void sendToMiFitness(Intent intent) {
        if (Build.VERSION.SDK_INT >= 34) {
            Bundle opts = BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle();
            sendBroadcast(intent, null, opts);
        } else {
            sendBroadcast(intent);
        }
    }

    private LinearLayout baseRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(56));
        return row;
    }

    private LinearLayout plainRow(String title, String value) {
        LinearLayout row = baseRow();
        TextView t = text(title, 16, pal.text, false);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        t.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(t);
        row.addView(text(value, 14, pal.text2, false));
        return row;
    }

    private LinearLayout pillRow(String title, String badge, int bg, int fg) {
        LinearLayout row = baseRow();
        TextView t = text(title, 16, pal.text, false);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        t.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(t);
        TextView tv = text(badge, 13, fg, true);
        tv.setPadding(dp(10), dp(5), dp(10), dp(5));
        tv.setBackground(roundRect(bg, 99));
        row.addView(tv);
        return row;
    }

    private Button styledButton(String label) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        b.setTypeface(null, Typeface.BOLD);
        b.setTextColor(pal.btnFg);
        b.setBackground(roundRect(pal.btnBg, 14));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(50));
        lp.topMargin = dp(12);
        lp.bottomMargin = dp(12);
        b.setLayoutParams(lp);
        return b;
    }

    private LinearLayout card() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(roundRect(pal.card, 20));
        box.setPadding(dp(18), 0, dp(18), 0);
        return box;
    }

    private View divider() {
        View v = new View(this);
        v.setBackgroundColor(pal.divider);
        v.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));
        return v;
    }

    private TextView text(String s, int sp, int color, boolean bold) {
        TextView tv = new TextView(this);
        tv.setText(s);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTextColor(color);
        if (bold) tv.setTypeface(null, Typeface.BOLD);
        return tv;
    }

    private GradientDrawable roundRect(int fill, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private static String safe(String s) {
        return s != null ? s : "";
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
