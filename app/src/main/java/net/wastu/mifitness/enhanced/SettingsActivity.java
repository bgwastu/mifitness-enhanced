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
import android.widget.TextView;

import androidx.annotation.NonNull;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.Collections;
import java.util.List;

import io.github.libxposed.service.XposedService;
import io.github.libxposed.service.XposedServiceHelper;

/**
 * Zero-options Setup Checklist UI. Opens the G-Navigation Band 10 map automatically on trip start
 * and closes automatically when Google Maps navigation ends.
 */
public class SettingsActivity extends Activity {

    static final String ACTION_INSTALL_RPK = "net.wastu.mifitness.enhanced.INSTALL_RPK";
    static final String ACTION_QUERY_STATUS = "net.wastu.mifitness.enhanced.QUERY_STATUS";
    static final String ACTION_STATUS_UPDATE = "net.wastu.mifitness.enhanced.STATUS_UPDATE";

    private static final String MI_FITNESS_PKG = "com.xiaomi.wearable";
    private static final String MAPS_PKG = "com.google.android.apps.maps";

    private static final int BG_DARK = Color.parseColor("#0b0e14");
    private static final int CARD_BG = Color.parseColor("#161b22");
    private static final int CARD_BORDER = Color.parseColor("#262d3a");
    private static final int DIVIDER = Color.parseColor("#21262d");
    private static final int TEXT_MAIN = Color.parseColor("#f0f6fc");
    private static final int TEXT_SUB = Color.parseColor("#8b949e");
    private static final int ACCENT = Color.parseColor("#ffd43b");
    private static final int GREEN_BG = Color.parseColor("#122e22");
    private static final int GREEN_FG = Color.parseColor("#3ee08f");
    private static final int AMBER_BG = Color.parseColor("#33270d");
    private static final int BLUE_BG = Color.parseColor("#13263d");
    private static final int BLUE_FG = Color.parseColor("#58a6ff");
    private static final int RED_BG = Color.parseColor("#38181c");
    private static final int RED_FG = Color.parseColor("#ff7b72");
    private static final int GRAY_BG = Color.parseColor("#21262d");

    private final Handler main = new Handler(Looper.getMainLooper());
    private XposedService xposedService;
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
    private boolean justFinished;

    private LinearLayout checklistBody;
    private TextView overallBadge;
    private final Runnable queryTimeout = () -> {
        if (!statusLoaded && !installing) {
            errorText = "Mi Fitness did not reply. Open Mi Fitness and connect Band 10.";
            renderChecklist();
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
            justFinished = intent.getBooleanExtra("done", false);
            renderChecklist();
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
        root.setPadding(dp(16), dp(58), dp(16), dp(28));
        scroll.addView(root);

        // Header
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(0, 0, 0, dp(20));

        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        titles.addView(text("Mi Fitness Enhanced", 23, TEXT_MAIN, true));
        TextView subtitle = text("Google Maps live map for Smart Band 10", 13, TEXT_SUB, false);
        subtitle.setPadding(0, dp(2), 0, 0);
        titles.addView(subtitle);
        header.addView(titles);

        overallBadge = pill("Checking", GRAY_BG, TEXT_SUB);
        header.addView(overallBadge);
        root.addView(header);

        // Single Setup Checklist Card
        LinearLayout setupCard = card();
        LinearLayout setupHead = new LinearLayout(this);
        setupHead.setOrientation(LinearLayout.HORIZONTAL);
        setupHead.setGravity(Gravity.CENTER_VERTICAL);
        setupHead.setPadding(0, 0, 0, dp(10));
        TextView setupTitle = text("SETUP", 12, ACCENT, true);
        setupTitle.setLetterSpacing(0.08f);
        setupTitle.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        setupHead.addView(setupTitle);

        TextView refreshBtn = pill("Refresh", GRAY_BG, TEXT_MAIN);
        refreshBtn.setOnClickListener(v -> {
            justFinished = false;
            errorText = "";
            queryBandStatus();
        });
        setupHead.addView(refreshBtn);
        setupCard.addView(setupHead);

        checklistBody = new LinearLayout(this);
        checklistBody.setOrientation(LinearLayout.VERTICAL);
        setupCard.addView(checklistBody);
        root.addView(setupCard);

        TextView note = text(
                "Zero configuration: starts the Band 10 map automatically when Google Maps begins a trip, "
                        + "buzzes on turns, and closes automatically when navigation stops.",
                12, TEXT_SUB, false);
        note.setGravity(Gravity.CENTER);
        note.setPadding(dp(12), dp(6), dp(12), 0);
        root.addView(note);

        setContentView(scroll);
        registerStatusReceiver();
        renderChecklist();

        XposedServiceHelper.registerListener(new XposedServiceHelper.OnServiceListener() {
            @Override
            public void onServiceBind(@NonNull XposedService service) {
                runOnUiThread(() -> {
                    xposedService = service;
                    renderChecklist();
                    queryBandStatus();
                });
            }

            @Override
            public void onServiceDied(@NonNull XposedService service) {
                runOnUiThread(() -> {
                    xposedService = null;
                    renderChecklist();
                });
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!installing) {
            queryBandStatus();
        }
    }

    @Override
    protected void onDestroy() {
        main.removeCallbacks(queryTimeout);
        if (receiverRegistered) {
            try {
                unregisterReceiver(statusReceiver);
            } catch (Throwable ignored) {
            }
            receiverRegistered = false;
        }
        super.onDestroy();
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

    private void queryBandStatus() {
        statusLoaded = false;
        renderChecklist();
        main.removeCallbacks(queryTimeout);
        main.postDelayed(queryTimeout, 9_000L);
        sendToMiFitness(new Intent(ACTION_QUERY_STATUS).setPackage(MI_FITNESS_PKG));
    }

    private void renderChecklist() {
        checklistBody.removeAllViews();

        boolean vectorOk = xposedService != null;
        boolean mapsOk = false;
        if (vectorOk) {
            try {
                List<String> scope = xposedService.getScope();
                mapsOk = scope != null && scope.contains(MAPS_PKG);
            } catch (Throwable ignored) {
            }
        }
        boolean bandUpToDate = appInstalled && installedVc == NavConfig.BAND_APP_VERSION_CODE;
        updateOverallBadge(vectorOk && mapsOk && bandUpToDate);

        String vDetail = vectorOk
                ? xposedService.getFrameworkName() + " " + xposedService.getFrameworkVersion()
                : "Enable this module in Vector Manager";
        checklistBody.addView(statusRow(
                "1. Xposed Hook",
                vDetail,
                vectorOk ? "Connected" : "Inactive",
                vectorOk ? GREEN_BG : RED_BG,
                vectorOk ? GREEN_FG : RED_FG));
        checklistBody.addView(divider());

        String mDetail = !vectorOk
                ? "Waiting for Xposed service"
                : (mapsOk ? "Reads route, GPS, and live turns directly from Maps" : "Grant Google Maps scope to activate direct feed");
        checklistBody.addView(statusRow(
                "2. Google Maps Hook",
                mDetail,
                mapsOk ? "Ready" : "Required",
                mapsOk ? GREEN_BG : AMBER_BG,
                mapsOk ? GREEN_FG : ACCENT));
        if (vectorOk && !mapsOk) {
            Button reqBtn = styledButton("Enable Google Maps Hook", ACCENT, BG_DARK);
            reqBtn.setOnClickListener(v -> xposedService.requestScope(
                    Collections.singletonList(MAPS_PKG),
                    new XposedService.OnScopeEventListener() {
                        @Override
                        public void onScopeRequestApproved(@NonNull List<String> approved) {
                            runOnUiThread(() -> renderChecklist());
                        }

                        @Override
                        public void onScopeRequestFailed(@NonNull String message) {
                            runOnUiThread(() -> {
                                errorText = "Scope request: " + message;
                                renderChecklist();
                            });
                        }
                    }));
            checklistBody.addView(reqBtn);
        }
        checklistBody.addView(divider());

        String badgeText;
        int badgeBg;
        int badgeFg;
        String detail;
        String btnLabel;
        int btnBg = ACCENT;
        int btnFg = BG_DARK;

        if (installing) {
            badgeText = "Installing";
            badgeBg = BLUE_BG;
            badgeFg = BLUE_FG;
            detail = stepText.isEmpty() ? "Sending app to Band 10..." : stepText;
            btnLabel = "Installing...";
            btnBg = GRAY_BG;
            btnFg = TEXT_SUB;
        } else if (!statusLoaded) {
            badgeText = "Checking";
            badgeBg = GRAY_BG;
            badgeFg = TEXT_SUB;
            detail = errorText.isEmpty() ? "Checking Band 10 via Mi Fitness..." : errorText;
            btnLabel = "Install on Band 10";
        } else if (!bandConnected) {
            badgeText = "Offline";
            badgeBg = RED_BG;
            badgeFg = RED_FG;
            detail = "Open Mi Fitness and connect your Band 10, then tap Refresh.";
            btnLabel = "Band 10 Not Connected";
            btnBg = GRAY_BG;
            btnFg = TEXT_SUB;
        } else if (appInstalled && installedVc >= NavConfig.BAND_APP_VERSION_CODE) {
            badgeText = "v" + installedVc + " Ready";
            badgeBg = GREEN_BG;
            badgeFg = GREEN_FG;
            detail = justFinished
                    ? "Updated to " + NavConfig.BAND_APP_VERSION_NAME + "."
                    : "Watch app " + NavConfig.BAND_APP_VERSION_NAME + " is ready on your Band 10.";
            btnLabel = "Reinstall " + NavConfig.BAND_APP_VERSION_NAME;
            btnBg = GRAY_BG;
            btnFg = TEXT_MAIN;
        } else if (appInstalled) {
            badgeText = "Update v" + installedVc + " -> v" + NavConfig.BAND_APP_VERSION_CODE;
            badgeBg = AMBER_BG;
            badgeFg = ACCENT;
            detail = "G-Navigation layout, big Google Maps arrow, route markers, and auto-close.";
            btnLabel = "Update to " + NavConfig.BAND_APP_VERSION_NAME;
        } else {
            badgeText = "Not installed";
            badgeBg = BLUE_BG;
            badgeFg = BLUE_FG;
            detail = "One-tap install of the watch app (" + NavConfig.BAND_APP_VERSION_NAME + ").";
            btnLabel = "Install on Band 10";
        }

        checklistBody.addView(statusRow("3. Band 10 Nav App", detail, badgeText, badgeBg, badgeFg));

        if (installing) {
            ProgressBar bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
            bar.setIndeterminate(stepMax <= 0);
            bar.setProgressTintList(ColorStateList.valueOf(ACCENT));
            bar.setProgressBackgroundTintList(ColorStateList.valueOf(CARD_BORDER));
            bar.setIndeterminateTintList(ColorStateList.valueOf(ACCENT));
            if (stepMax > 0) {
                bar.setMax(stepMax);
                bar.setProgress(Math.min(stepCur, stepMax));
            }
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(10));
            blp.topMargin = dp(10);
            bar.setLayoutParams(blp);
            checklistBody.addView(bar);
        }

        if (!errorText.isEmpty() && !installing && statusLoaded) {
            TextView err = text(errorText, 12, RED_FG, false);
            err.setPadding(0, dp(8), 0, 0);
            checklistBody.addView(err);
        }

        Button action = styledButton(btnLabel, btnBg, btnFg);
        boolean canClick = !installing && (!statusLoaded || bandConnected);
        action.setEnabled(canClick);
        action.setAlpha(canClick ? 1f : 0.65f);
        action.setOnClickListener(v -> startInstall());
        checklistBody.addView(action);
    }

    private void startInstall() {
        justFinished = false;
        errorText = "";
        installing = true;
        stepText = "Reading bundled watch app...";
        stepCur = 0;
        stepMax = 1;
        renderChecklist();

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
            errorText = "Failed to load bundled app: " + t.getMessage();
            renderChecklist();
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

    private void updateOverallBadge(boolean ready) {
        if (ready) {
            setPill(overallBadge, "All Ready", GREEN_BG, GREEN_FG);
        } else if (installing) {
            setPill(overallBadge, "Installing", BLUE_BG, BLUE_FG);
        } else {
            setPill(overallBadge, "Setup", AMBER_BG, ACCENT);
        }
    }

    private LinearLayout statusRow(String title, String detail, String badge, int bg, int fg) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(0, dp(10), 0, dp(10));

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = text(title, 15, TEXT_MAIN, true);
        t.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        top.addView(t);
        top.addView(pill(badge, bg, fg));
        row.addView(top);

        TextView d = text(detail, 12, TEXT_SUB, false);
        d.setPadding(0, dp(4), 0, 0);
        row.addView(d);
        return row;
    }

    private Button styledButton(String label, int bg, int fg) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(15);
        b.setTypeface(null, Typeface.BOLD);
        b.setTextColor(fg);
        b.setBackground(roundRect(bg, 12, bg == GRAY_BG ? CARD_BORDER : 0, bg == GRAY_BG ? 1 : 0));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(50));
        lp.topMargin = dp(12);
        b.setLayoutParams(lp);
        return b;
    }

    private LinearLayout card() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(roundRect(CARD_BG, 16, CARD_BORDER, 1));
        box.setPadding(dp(16), dp(16), dp(16), dp(16));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(14);
        box.setLayoutParams(lp);
        return box;
    }

    private TextView pill(String label, int bg, int fg) {
        TextView tv = text(label, 11, fg, true);
        setPill(tv, label, bg, fg);
        return tv;
    }

    private void setPill(TextView tv, String label, int bg, int fg) {
        tv.setText(label);
        tv.setTextColor(fg);
        tv.setPadding(dp(10), dp(4), dp(10), dp(4));
        tv.setBackground(roundRect(bg, 99, 0, 0));
    }

    private View divider() {
        View v = new View(this);
        v.setBackgroundColor(DIVIDER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 1);
        lp.topMargin = dp(2);
        lp.bottomMargin = dp(2);
        v.setLayoutParams(lp);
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
