package net.wastu.mifitness.enhanced;

import android.app.Activity;
import android.app.BroadcastOptions;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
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

/** Minimal status UI for Mi Fitness Enhanced (no user options, no clutter). */
public class SettingsActivity extends Activity {

    static final String ACTION_INSTALL_RPK = "net.wastu.mifitness.enhanced.INSTALL_RPK";
    static final String ACTION_QUERY_STATUS = "net.wastu.mifitness.enhanced.QUERY_STATUS";
    static final String ACTION_STATUS_UPDATE = "net.wastu.mifitness.enhanced.STATUS_UPDATE";

    private static final String MI_FITNESS_PKG = "com.xiaomi.wearable";
    private static final String MAPS_PKG = "com.google.android.apps.maps";

    private static final int BG_DARK = Color.parseColor("#0d0f12");
    private static final int CARD_BG = Color.parseColor("#16191e");
    private static final int CARD_BORDER = Color.parseColor("#272b33");
    private static final int DIVIDER = Color.parseColor("#22262e");
    private static final int TEXT_MAIN = Color.parseColor("#f5f7fa");
    private static final int TEXT_SUB = Color.parseColor("#9ca3af");
    private static final int BTN_PRIMARY_BG = Color.parseColor("#f5f7fa");
    private static final int BTN_PRIMARY_FG = Color.parseColor("#0d0f12");
    private static final int GREEN_BG = Color.parseColor("#132a21");
    private static final int GREEN_FG = Color.parseColor("#34d399");
    private static final int NEUTRAL_BG = Color.parseColor("#22262e");
    private static final int NEUTRAL_FG = Color.parseColor("#d1d5db");
    private static final int RED_BG = Color.parseColor("#2d171a");
    private static final int RED_FG = Color.parseColor("#f87171");

    // XposedServiceHelper clears its internal cache after the first registerListener() call,
    // so hold the bound service process-wide to avoid showing "Inactive" after reopening.
    private static volatile XposedService sXposedService;
    private static boolean sListenerRegistered;
    private static WeakReference<SettingsActivity> sCurrent = new WeakReference<>(null);

    private final Handler main = new Handler(Looper.getMainLooper());
    private boolean receiverRegistered;

    private boolean statusLoaded;
    private boolean bandConnected;
    private boolean appInstalled;
    private int installedVc = -1;
    private boolean installing;
    private String stepText = "";
    private int stepCur;
    private int stepMax;
    private String errorText = "";

    private LinearLayout cardBody;
    private final Runnable queryTimeout = () -> {
        if (!statusLoaded && !installing) {
            errorText = "No reply from Mi Fitness";
            render();
        }
    };

    private final BroadcastReceiver statusReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || !ACTION_STATUS_UPDATE.equals(intent.getAction())) return;
            if (Build.VERSION.SDK_INT >= 34 && !MI_FITNESS_PKG.equals(getSentFromPackage())) return;
            main.removeCallbacks(queryTimeout);
            statusLoaded = true;
            bandConnected = intent.getBooleanExtra("connected", false);
            appInstalled = intent.getBooleanExtra("installed", false);
            installedVc = intent.getIntExtra("installedVc", -1);
            installing = intent.getBooleanExtra("installing", false);
            stepText = safe(intent.getStringExtra("step"));
            stepCur = intent.getIntExtra("cur", 0);
            stepMax = intent.getIntExtra("max", 0);
            errorText = safe(intent.getStringExtra("error"));
            render();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(BG_DARK);
        getWindow().setNavigationBarColor(BG_DARK);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG_DARK);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(18), dp(58), dp(18), dp(24));
        scroll.addView(root);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(0, 0, 0, dp(20));

        TextView title = text("Mi Fitness Enhanced", 22, TEXT_MAIN, true);
        title.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        header.addView(title);

        TextView refreshBtn = pill("Refresh", NEUTRAL_BG, NEUTRAL_FG);
        refreshBtn.setOnClickListener(v -> {
            errorText = "";
            queryWatchStatus();
        });
        header.addView(refreshBtn);
        root.addView(header);

        cardBody = card();
        root.addView(cardBody);

        setContentView(scroll);
        registerStatusReceiver();
        bindXposedOnce();
        render();
    }

    @Override
    protected void onResume() {
        super.onResume();
        sCurrent = new WeakReference<>(this);
        render();
        if (!installing) {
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
        statusLoaded = false;
        render();
        main.removeCallbacks(queryTimeout);
        main.postDelayed(queryTimeout, 9_000L);
        sendToMiFitness(new Intent(ACTION_QUERY_STATUS).setPackage(MI_FITNESS_PKG));
    }

    private void render() {
        cardBody.removeAllViews();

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
        // Mi Fitness replying over STATUS_UPDATE also proves the hook is live even if binder died.
        boolean hookLive = xposedOk || statusLoaded;

        cardBody.addView(statusRow(
                "Xposed",
                hookLive ? "Active" : "Inactive",
                hookLive ? GREEN_BG : RED_BG,
                hookLive ? GREEN_FG : RED_FG));
        cardBody.addView(divider());

        cardBody.addView(statusRow(
                "Google Maps",
                mapsOk ? "Ready" : (xposedOk ? "Missing" : "Unknown"),
                mapsOk ? GREEN_BG : (xposedOk ? RED_BG : NEUTRAL_BG),
                mapsOk ? GREEN_FG : (xposedOk ? RED_FG : TEXT_SUB)));
        if (xposedOk && !mapsOk) {
            Button scopeBtn = styledButton("Grant Scope", BTN_PRIMARY_BG, BTN_PRIMARY_FG);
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
                                errorText = message;
                                render();
                            });
                        }
                    }));
            cardBody.addView(scopeBtn);
        }
        cardBody.addView(divider());

        String watchBadge;
        int watchBg;
        int watchFg;
        if (installing) {
            watchBadge = "Installing";
            watchBg = NEUTRAL_BG;
            watchFg = TEXT_MAIN;
        } else if (!statusLoaded) {
            watchBadge = errorText.isEmpty() ? "Checking" : "Offline";
            watchBg = errorText.isEmpty() ? NEUTRAL_BG : RED_BG;
            watchFg = errorText.isEmpty() ? TEXT_SUB : RED_FG;
        } else if (!bandConnected) {
            watchBadge = "Offline";
            watchBg = RED_BG;
            watchFg = RED_FG;
        } else if (appInstalled && installedVc >= NavConfig.BAND_APP_VERSION_CODE) {
            watchBadge = "v" + installedVc;
            watchBg = GREEN_BG;
            watchFg = GREEN_FG;
        } else if (appInstalled) {
            watchBadge = "v" + installedVc + " -> v" + NavConfig.BAND_APP_VERSION_CODE;
            watchBg = NEUTRAL_BG;
            watchFg = TEXT_MAIN;
        } else {
            watchBadge = "Missing";
            watchBg = RED_BG;
            watchFg = RED_FG;
        }
        cardBody.addView(statusRow("Watch App", watchBadge, watchBg, watchFg));

        if (installing) {
            ProgressBar bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
            bar.setIndeterminate(stepMax <= 0);
            bar.setProgressTintList(ColorStateList.valueOf(TEXT_MAIN));
            bar.setProgressBackgroundTintList(ColorStateList.valueOf(CARD_BORDER));
            bar.setIndeterminateTintList(ColorStateList.valueOf(TEXT_MAIN));
            if (stepMax > 0) {
                bar.setMax(stepMax);
                bar.setProgress(Math.min(stepCur, stepMax));
            }
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(6));
            blp.topMargin = dp(8);
            bar.setLayoutParams(blp);
            cardBody.addView(bar);

            if (!stepText.isEmpty()) {
                TextView step = text(stepText, 12, TEXT_SUB, false);
                step.setPadding(0, dp(6), 0, 0);
                cardBody.addView(step);
            }
        }

        if (!errorText.isEmpty() && !installing) {
            TextView err = text(errorText, 12, RED_FG, false);
            err.setPadding(0, dp(6), 0, 0);
            cardBody.addView(err);
        }

        boolean needsAction = statusLoaded && bandConnected
                && (!appInstalled || installedVc < NavConfig.BAND_APP_VERSION_CODE);
        if (needsAction && !installing) {
            String label = appInstalled
                    ? "Update to " + NavConfig.BAND_APP_VERSION_NAME
                    : "Install " + NavConfig.BAND_APP_VERSION_NAME;
            Button btn = styledButton(label, BTN_PRIMARY_BG, BTN_PRIMARY_FG);
            btn.setOnClickListener(v -> startInstall());
            cardBody.addView(btn);
        }

        cardBody.addView(divider());
        cardBody.addView(alarmSyncRow(svc));
    }

    private LinearLayout alarmSyncRow(XposedService svc) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(10), 0, dp(10));

        TextView label = text("Alarm & Timer Sync", 15, TEXT_MAIN, true);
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
        sw.setThumbTintList(new ColorStateList(states, new int[]{TEXT_MAIN, TEXT_SUB}));
        sw.setTrackTintList(new ColorStateList(states, new int[]{GREEN_FG, CARD_BORDER}));
        if (writable) {
            final XposedService target = svc;
            sw.setOnCheckedChangeListener((buttonView, isChecked) -> {
                try {
                    target.getRemotePreferences(NavConfig.PREFS_NAME)
                            .edit()
                            .putBoolean(NavConfig.PREF_ALARM_SYNC, isChecked)
                            .apply();
                } catch (Throwable t) {
                    errorText = t.getMessage() != null ? t.getMessage() : "Failed saving preference";
                    render();
                }
            });
        }
        row.addView(sw);
        return row;
    }

    private void startInstall() {
        errorText = "";
        installing = true;
        stepText = "Reading package...";
        stepCur = 0;
        stepMax = 1;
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
            installing = false;
            errorText = t.getMessage() != null ? t.getMessage() : "Install failed";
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

    private LinearLayout statusRow(String title, String badge, int bg, int fg) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(12), 0, dp(12));

        TextView t = text(title, 15, TEXT_MAIN, true);
        t.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(t);
        row.addView(pill(badge, bg, fg));
        return row;
    }

    private Button styledButton(String label, int bg, int fg) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(15);
        b.setTypeface(null, Typeface.BOLD);
        b.setTextColor(fg);
        b.setBackground(roundRect(bg, 12, 0, 0));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(46));
        lp.topMargin = dp(10);
        b.setLayoutParams(lp);
        return b;
    }

    private LinearLayout card() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(roundRect(CARD_BG, 16, CARD_BORDER, 1));
        box.setPadding(dp(16), dp(6), dp(16), dp(6));
        return box;
    }

    private TextView pill(String label, int bg, int fg) {
        TextView tv = text(label, 12, fg, true);
        tv.setPadding(dp(10), dp(4), dp(10), dp(4));
        tv.setBackground(roundRect(bg, 99, 0, 0));
        return tv;
    }

    private View divider() {
        View v = new View(this);
        v.setBackgroundColor(DIVIDER);
        v.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));
        return v;
    }

    private TextView text(String s, int sp, int color, boolean bold) {
        TextView tv = new TextView(this);
        tv.setText(s);
        tv.setTextSize(sp);
        tv.setTextColor(color);
        if (bold) tv.setTypeface(null, Typeface.BOLD);
        return tv;
    }

    private GradientDrawable roundRect(int fill, int radiusDp, int stroke, int strokeDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(radiusDp));
        if (strokeDp > 0 && stroke != 0) d.setStroke(dp(strokeDp), stroke);
        return d;
    }

    private static String safe(String s) {
        return s != null ? s : "";
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
