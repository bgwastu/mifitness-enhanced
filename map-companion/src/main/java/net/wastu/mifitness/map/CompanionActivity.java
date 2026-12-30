package net.wastu.mifitness.map;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Isolated companion UI (separate process from Mi Fitness) for sharing Google Maps links,
 * managing Java/Indonesia BRouter .rd5 tiles, and toggling Text vs Sparse-Map mode.
 */
public class CompanionActivity extends Activity {

    private final ExecutorService bg = Executors.newSingleThreadExecutor();
    private TextView status;
    private EditText destInput;
    private Switch mapModeToggle;
    private Switch autoResetToggle;
    private BRouterClient brouter;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        brouter = new BRouterClient(this);

        int pad = dp(16);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#0e1014"));
        root.setPadding(pad, dp(40), pad, pad);

        TextView title = new TextView(this);
        title.setText("Band Map Companion");
        title.setTextSize(22);
        title.setTextColor(Color.WHITE);
        root.addView(title);

        status = new TextView(this);
        status.setText("Status: " + MapForegroundService.statStatus);
        status.setTextColor(Color.parseColor("#9aa0a6"));
        status.setPadding(0, dp(4), 0, dp(16));
        root.addView(status);

        destInput = new EditText(this);
        destInput.setHint("Paste Google Maps link or lat,lng");
        destInput.setHintTextColor(Color.parseColor("#6e7681"));
        destInput.setTextColor(Color.WHITE);
        destInput.setBackgroundColor(Color.parseColor("#1a1d24"));
        destInput.setPadding(dp(12), dp(10), dp(12), dp(10));
        root.addView(destInput);

        mapModeToggle = new Switch(this);
        mapModeToggle.setText("Sparse-map mode (off = Text only)");
        mapModeToggle.setTextColor(Color.WHITE);
        mapModeToggle.setChecked(true);
        mapModeToggle.setPadding(0, dp(12), 0, dp(4));
        root.addView(mapModeToggle);

        autoResetToggle = new Switch(this);
        autoResetToggle.setText("Reset link after 80 images (>200m to turn)");
        autoResetToggle.setTextColor(Color.WHITE);
        autoResetToggle.setChecked(true);
        autoResetToggle.setPadding(0, dp(4), 0, dp(12));
        root.addView(autoResetToggle);

        Button startBtn = button("Start Map Session", "#ffd43b", "#000000");
        startBtn.setOnClickListener(v -> startSession());
        root.addView(startBtn);

        Button stopBtn = button("Stop Session", "#262b36", "#ffffff");
        stopBtn.setOnClickListener(v -> {
            Intent s = new Intent(this, MapForegroundService.class).setAction("STOP");
            startService(s);
            status.setText("Status: Stopped");
        });
        root.addView(stopBtn);

        Button dlTiles = button("Download Java/ID BRouter Tiles (.rd5)", "#1a1d24", "#ffd43b");
        dlTiles.setOnClickListener(v -> downloadJavaTiles());
        root.addView(dlTiles);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.parseColor("#0e1014"));
        scroll.addView(root);
        setContentView(scroll);

        handleShareIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleShareIntent(intent);
    }

    @Override
    protected void onDestroy() {
        bg.shutdownNow();
        super.onDestroy();
    }

    private void handleShareIntent(Intent intent) {
        if (intent == null) return;
        String raw = null;
        if (Intent.ACTION_SEND.equals(intent.getAction())) {
            raw = intent.getStringExtra(Intent.EXTRA_TEXT);
        } else if (intent.getDataString() != null) {
            raw = intent.getDataString();
        }
        if (raw != null && !raw.isEmpty()) {
            destInput.setText(raw);
            double[] coords = ShareLinkParser.parse(raw);
            if (coords != null) {
                status.setText("Parsed destination: " + coords[0] + ", " + coords[1]);
            }
        }
    }

    private void startSession() {
        Intent svc = new Intent(this, MapForegroundService.class);
        svc.putExtra(MapForegroundService.EXTRA_MAP_MODE, mapModeToggle.isChecked());
        svc.putExtra(MapForegroundService.EXTRA_AUTO_RESET, autoResetToggle.isChecked());
        double[] coords = ShareLinkParser.parse(destInput.getText().toString());
        if (coords != null) {
            svc.putExtra(MapForegroundService.EXTRA_DEST_LAT, coords[0]);
            svc.putExtra(MapForegroundService.EXTRA_DEST_LNG, coords[1]);
        }
        startForegroundService(svc);
        status.setText("Started (" + (coords != null ? "route set" : "free roam") + ")");
    }

    private void downloadJavaTiles() {
        status.setText("Downloading E105_S10.rd5 & E110_S10.rd5...");
        bg.execute(() -> {
            try {
                long total = 0;
                for (String tile : BRouterClient.JAVA_TILES) {
                    total += brouter.downloadTile(tile);
                }
                long mb = total / (1024 * 1024);
                runOnUiThread(() -> status.setText("Downloaded Java .rd5 tiles (" + mb + " MB)"));
            } catch (Throwable t) {
                runOnUiThread(() -> status.setText("Tile download failed: " + t.getMessage()));
            }
        });
    }

    private Button button(String text, String bgHex, String fgHex) {
        Button b = new Button(this);
        b.setText(text);
        b.setBackgroundColor(Color.parseColor(bgHex));
        b.setTextColor(Color.parseColor(fgHex));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        b.setLayoutParams(lp);
        return b;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
