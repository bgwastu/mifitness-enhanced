package net.wastu.mifitness.enhanced;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import androidx.annotation.NonNull;

import java.lang.ref.WeakReference;

import io.github.libxposed.service.XposedService;
import io.github.libxposed.service.XposedServiceHelper;

/** Minimal dual-theme status UI for Mi Fitness Enhanced (no clutter, keeps state across refreshes). */
public class SettingsActivity extends Activity {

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
    private static String sErrorText = "";

    private Palette pal;
    private LinearLayout statusCard;
    private LinearLayout toggleCard;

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

        TextView title = text("Mi Fitness Enhanced", 24, pal.text, true);
        title.setPadding(0, 0, 0, dp(16));
        root.addView(title);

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
        bindXposedOnce();
        render();
    }

    @Override
    protected void onResume() {
        super.onResume();
        sCurrent = new WeakReference<>(this);
        render();
    }

    @Override
    protected void onDestroy() {
        if (sCurrent.get() == this) {
            sCurrent.clear();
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
                    act.runOnUiThread(act::render);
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

    private void render() {
        statusCard.removeAllViews();
        toggleCard.removeAllViews();

        XposedService svc = sXposedService;
        statusCard.addView(svc != null
                ? plainRow("Xposed", "Active")
                : pillRow("Xposed", "Inactive", pal.redBg, pal.redFg));
        if (!sErrorText.isEmpty()) {
            TextView err = text(sErrorText, 13, pal.redFg, false);
            err.setPadding(0, 0, 0, dp(12));
            statusCard.addView(err);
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
                enabled = svc.getRemotePreferences(AlarmBridge.PREFS_NAME)
                        .getBoolean(AlarmBridge.PREF_ALARM_SYNC, true);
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
        // The stock track is mostly transparent, which makes an active switch look disabled.
        GradientDrawable track = roundRect(Color.WHITE, 99);
        track.setSize(dp(48), dp(26));
        sw.setTrackDrawable(track);
        sw.setTrackTintList(new ColorStateList(states, new int[]{pal.switchOn, pal.divider}));
        if (writable) {
            final XposedService target = svc;
            sw.setOnCheckedChangeListener((buttonView, isChecked) -> {
                try {
                    target.getRemotePreferences(AlarmBridge.PREFS_NAME)
                            .edit()
                            .putBoolean(AlarmBridge.PREF_ALARM_SYNC, isChecked)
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

    private LinearLayout card() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(roundRect(pal.card, 20));
        box.setPadding(dp(18), 0, dp(18), 0);
        return box;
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

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
