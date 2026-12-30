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

/** Neutral dark Setup Checklist UI (zero user options, monochrome base palette). */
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
        root.setPadding(dp(18), dp(58), dp(18), dp(28));
        scroll.addView(root);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(0, 0, 0, dp(22));

        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        titles.addView(text("Mi Fitness Enhanced", 22, TEXT_MAIN, true));
        TextView subtitle = text("Google Maps for Smart Band 10", 13, TEXT_SUB, false);
        subtitle.setPadding(0, dp(2), 0, 0);
        titles.addView(subtitle);
        header.addView(titles);

        overallBadge = pill("Checking", NEUTRAL_BG, TEXT_SUB);
        header.addView(overallBadge);
        root.addView(header);

        LinearLayout setupCard = card();
        LinearLayout setupHead = new LinearLayout(this);
        setupHead.setOrientation(LinearLayout.HORIZONTAL);
        setupHead.setGravity(Gravity.CENTER_VERTICAL);
        setupHead.setPadding(0, 0, 0, dp(10));
        TextView setupTitle = text("SETUP", 11, TEXT_SUB, true);
        setupTitle.setLetterSpacing(0.10f);
        setupTitle.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        setupHead.addView(setupTitle);

        TextView refreshBtn = pill("Refresh", NEUTRAL_BG, NEUTRAL_FG);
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
                "Starts the Band 10 map automatically with Google Maps and closes when your trip ends.",
                12, TEXT_SUB, false);
        note.setGravity(Gravity.CENTER);
        note.setPadding(dp(16), dp(6), dp(16), 0);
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
                : (mapsOk ? "Direct feed from Google Maps active" : "Grant Google Maps scope to continue");
        checklistBody.addView(statusRow(
                "2. Google Maps Hook",
                mDetail,
                mapsOk ? "Ready" : "Required",
                mapsOk ? GREEN_BG : NEUTRAL_BG,
                mapsOk ? GREEN_FG : TEXT_MAIN));
        if (vectorOk && !mapsOk) {
            Button reqBtn = styledButton("Enable Google Maps Hook", BTN_PRIMARY_BG, BTN_PRIMARY_FG);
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
        int btnBg = BTN_PRIMARY_BG;
        int btnFg = BTN_PRIMARY_FG;

        if (installing) {
            badgeText = "Installing";
            badgeBg = NEUTRAL_BG;
            badgeFg = TEXT_MAIN;
            detail = stepText.isEmpty() ? "Sending app to Band 10..." : stepText;
            btnLabel = "Installing...";
            btnBg = NEUTRAL_BG;
            btnFg = TEXT_SUB;
        } else if (!statusLoaded) {
            badgeText = "Checking";
            badgeBg = NEUTRAL_BG;
            badgeFg = TEXT_SUB;
            detail = errorText.isEmpty() ? "Checking Band 10 via Mi Fitness..." : errorText;
            btnLabel = "Install on Band 10";
        } else if (!bandConnected) {
            badgeText = "Offline";
            badgeBg = RED_BG;
            badgeFg = RED_FG;
            detail = "Connect Band 10 in Mi Fitness, then tap Refresh.";
            btnLabel = "Band 10 Offline";
            btnBg = NEUTRAL_BG;
            btnFg = TEXT_SUB;
        } else if (appInstalled && installedVc >= NavConfig.BAND_APP_VERSION_CODE) {
            badgeText = "v" + installedVc + " Ready";
            badgeBg = GREEN_BG;
            badgeFg = GREEN_FG;
            detail = justFinished
                    ? "Updated to " + NavConfig.BAND_APP_VERSION_NAME + "."
                    : "Watch app " + NavConfig.BAND_APP_VERSION_NAME + " is installed.";
            btnLabel = "Reinstall " + NavConfig.BAND_APP_VERSION_NAME;
            btnBg = NEUTRAL_BG;
            btnFg = NEUTRAL_FG;
        } else if (appInstalled) {
            badgeText = "v" + installedVc + " -> v" + NavConfig.BAND_APP_VERSION_CODE;
            badgeBg = NEUTRAL_BG;
            badgeFg = TEXT_MAIN;
            detail = "Neutral dark redesign with live traffic color and trip duration.";
            btnLabel = "Update to " + NavConfig.BAND_APP_VERSION_NAME;
        } else {
            badgeText = "Not installed";
            badgeBg = NEUTRAL_BG;
            badgeFg = TEXT_MAIN;
            detail = "One-tap install of Google Maps watch app (" + NavConfig.BAND_APP_VERSION_NAME + ").";
            btnLabel = "Install on Band 10";
        }

        checklistBody.addView(statusRow("3. Band 10 App", detail, badgeText, badgeBg, badgeFg));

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
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(8));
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
        action.setAlpha(canClick ? 1f : 0.6f);
        action.setOnClickListener(v -> startInstall());
        checklistBody.addView(action);
    }

    private void startInstall() {
        justFinished = false;
        errorText = "";
        installing = true;
        stepText = "Reading watch app...";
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
            setPill(overallBadge, "Ready", GREEN_BG, GREEN_FG);
        } else if (installing) {
            setPill(overallBadge, "Installing", NEUTRAL_BG, TEXT_MAIN);
        } else {
            setPill(overallBadge, "Setup", NEUTRAL_BG, NEUTRAL_FG);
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
        b.setBackground(roundRect(bg, 12, bg == NEUTRAL_BG ? CARD_BORDER : 0, bg == NEUTRAL_BG ? 1 : 0));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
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
