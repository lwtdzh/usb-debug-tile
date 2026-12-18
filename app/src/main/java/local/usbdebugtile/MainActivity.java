package local.usbdebugtile;

import android.app.Activity;
import android.app.StatusBarManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Icon;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

public final class MainActivity extends Activity {
    private TextView status;
    private TextView feedback;
    private Button rootButton;
    private Button shizukuButton;
    private ShizukuGrant shizuku;
    private boolean busy;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        shizuku = new ShizukuGrant(this, this::grantFinished);
        buildScreen();
        updatePermission();
        if (saved == null && !DebugSettings.canWrite(this)) {
            Toast.makeText(this, "Grant permission using one of the methods below.", Toast.LENGTH_LONG).show();
        }
    }

    @Override protected void onResume() {
        super.onResume();
        updatePermission();
    }

    @Override protected void onDestroy() {
        shizuku.close();
        super.onDestroy();
    }

    private void buildScreen() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(getColor(R.color.page));
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            scroll.setOnApplyWindowInsetsListener((view, insets) -> {
                android.graphics.Insets bars = insets.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                return insets;
            });
        }
        LinearLayout page = column();
        page.setPadding(dp(22), dp(22), dp(22), dp(28));
        scroll.addView(page, new ScrollView.LayoutParams(-1, -2));

        TextView overline = text("QUICK SETTINGS", 12, R.color.accent);
        overline.setTypeface(Typeface.DEFAULT_BOLD);
        overline.setLetterSpacing(.14f);
        add(page, overline, 0);
        TextView title = text("USB Debugging Tile", 30, R.color.ink);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        add(page, title, 5);
        add(page, text("Toggle USB debugging from Control Center. The tile’s highlight tracks USB debugging, not Developer Options.",
                15, R.color.muted), 8);

        status = text("", 14, R.color.accent);
        status.setTypeface(Typeface.DEFAULT_BOLD);
        status.setPadding(dp(14), dp(10), dp(14), dp(10));
        status.setBackground(background(R.color.badge, 12, false));
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        add(page, status, 16);
        add(page, button("Add to Quick Settings", this::requestTile, true), 10);

        LinearLayout options = column();
        options.setBackground(background(R.color.card, 18, true));
        options.setPadding(dp(16), dp(16), dp(16), dp(16));
        add(page, options, 18);
        TextView grantTitle = text("Grant permission once", 20, R.color.ink);
        grantTitle.setTypeface(Typeface.DEFAULT_BOLD);
        add(options, grantTitle, 0);
        add(options, text("Choose one method to grant WRITE_SECURE_SETTINGS. Root and Shizuku are not needed after setup.",
                14, R.color.muted), 6);
        rootButton = button("Grant with root", () -> {
            if (busy || DebugSettings.canWrite(this)) return;
            grantStarted("Waiting for root approval…");
            final String command = DebugSettings.grantCommand(this);
            new Thread(() -> {
                String result = grantViaRoot(command);
                runOnUiThread(() -> grantFinished(result));
            }, "root-permission-grant").start();
        }, false);
        add(options, rootButton, 12);
        shizukuButton = button("Grant with Shizuku", () -> {
            if (busy || DebugSettings.canWrite(this)) return;
            grantStarted("Waiting for Shizuku…");
            shizuku.request();
        }, false);
        add(options, shizukuButton, 5);

        TextView manualTitle = text("Manual ADB", 16, R.color.ink);
        manualTitle.setTypeface(Typeface.DEFAULT_BOLD);
        add(options, manualTitle, 14);
        add(options, text("With USB debugging on, run this once in your computer’s terminal:",
                14, R.color.muted), 4);
        String command = "adb shell " + DebugSettings.grantCommand(this);
        TextView commandView = text(command, 13, R.color.ink);
        commandView.setTypeface(Typeface.MONOSPACE);
        commandView.setTextIsSelectable(true);
        commandView.setPadding(dp(12), dp(10), dp(12), dp(10));
        commandView.setBackground(background(R.color.code, 10, false));
        add(options, commandView, 7);
        add(options, button("Copy ADB command", () -> copy(command), false), 5);

        feedback = text("", 14, R.color.muted);
        feedback.setVisibility(View.GONE);
        feedback.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        add(page, feedback, 12);
        setContentView(scroll);
    }

    private void requestTile() {
        if (Build.VERSION.SDK_INT >= 33) {
            StatusBarManager manager = getSystemService(StatusBarManager.class);
            if (manager != null) {
                try {
                    manager.requestAddTileService(new ComponentName(this, UsbDebugTile.class),
                            getString(R.string.tile_name), Icon.createWithResource(this, R.drawable.ic_usb),
                            getMainExecutor(), result -> {
                                if (result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED
                                        || result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED) {
                                    showFeedback("USB debugging is in Quick Settings.");
                                } else if (result != StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED) {
                                    showTileEditHelp();
                                }
                            });
                    return;
                } catch (RuntimeException ignored) {
                    // Some vendor Control Centers only support adding tiles from Edit.
                }
            }
        }
        showTileEditHelp();
    }

    private void showTileEditHelp() {
        Toast.makeText(this, "Open Control Center, tap Edit, and add USB debugging.", Toast.LENGTH_LONG).show();
    }

    private void copy(String command) {
        ClipboardManager clipboard = getSystemService(ClipboardManager.class);
        if (clipboard != null) {
            clipboard.setPrimaryClip(ClipData.newPlainText("USB Debugging Tile permission command", command));
            if (Build.VERSION.SDK_INT < 33) showFeedback("ADB command copied.");
        }
    }

    private void updatePermission() {
        boolean granted = DebugSettings.canWrite(this);
        status.setText(granted ? "Permission granted" : "Permission needed");
        rootButton.setEnabled(!busy && !granted);
        shizukuButton.setEnabled(!busy && !granted);
    }

    private void grantStarted(String message) {
        busy = true;
        updatePermission();
        showFeedback(message);
    }

    private void grantFinished(String result) {
        if (isDestroyed() || isFinishing()) return;
        busy = false;
        updatePermission();
        showFeedback(DebugSettings.canWrite(this) ? "Permission granted. The Quick Settings tile is ready."
                : result == null ? "Permission was not granted. Try another method." : result);
    }

    private void showFeedback(String message) {
        if (isDestroyed() || isFinishing()) return;
        feedback.setText(message);
        feedback.setVisibility(View.VISIBLE);
    }

    private String grantViaRoot(String command) {
        File output = null;
        java.lang.Process process = null;
        try {
            output = File.createTempFile("root-grant-", ".log", getCacheDir());
            process = new ProcessBuilder("su", "-c", command).redirectErrorStream(true)
                    .redirectOutput(output).start();
            if (!process.waitFor(45, TimeUnit.SECONDS)) {
                return "Root approval timed out. Try again or choose another method.";
            }
            if (process.exitValue() == 0) return null;
            try (FileInputStream in = new FileInputStream(output)) {
                byte[] buffer = new byte[240];
                int count = in.read(buffer);
                if (count > 0) {
                    String text = new String(buffer, 0, count, StandardCharsets.UTF_8).trim();
                    if (!text.isEmpty()) return "Root grant failed: " + text;
                }
            }
            return "Root grant was denied. Check your root manager or choose another method.";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "Root grant was interrupted.";
        } catch (IOException | SecurityException e) {
            return "Root access is unavailable. Check your root manager or choose another method.";
        } finally {
            if (process != null && process.isAlive()) process.destroyForcibly();
            if (output != null) output.delete();
        }
    }

    private LinearLayout column() {
        LinearLayout view = new LinearLayout(this);
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }

    private TextView text(String content, int size, int color) {
        TextView view = new TextView(this);
        view.setText(content);
        view.setTextSize(size);
        view.setTextColor(getColor(color));
        return view;
    }

    private Button button(String label, Runnable action, boolean primary) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextSize(15);
        button.setTypeface(Typeface.DEFAULT_BOLD);
        button.setGravity(Gravity.CENTER);
        button.setMinHeight(dp(48));
        button.setPadding(dp(10), dp(8), dp(10), dp(8));
        int ink = primary ? 0xffffffff : getColor(R.color.accent);
        button.setTextColor(new ColorStateList(new int[][] {{-android.R.attr.state_enabled}, {}},
                new int[] {getColor(R.color.muted), ink}));
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(primary ? 0x33ffffff : 0x26204bc0),
                background(primary ? R.color.launcher_blue : R.color.badge, 11, false), null));
        button.setOnClickListener(view -> action.run());
        return button;
    }

    private GradientDrawable background(int color, int radius, boolean border) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(getColor(color));
        drawable.setCornerRadius(dp(radius));
        if (border) drawable.setStroke(dp(1), getColor(R.color.line));
        return drawable;
    }

    private void add(LinearLayout parent, View view, int top) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(top);
        parent.addView(view, params);
    }

    private int dp(int value) { return Math.round(getResources().getDisplayMetrics().density * value); }
}
