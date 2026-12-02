package com.example.screenlens;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

public final class MainActivity extends Activity {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable startTimeout = () -> {
        starting = false;
        if (!ScreenCaptureService.isRunning()) {
            startFailed = true;
            ScreenCaptureService.setBubbleEnabled(this, false);
        }
        updateState();
    };
    private TextView statusTitle;
    private TextView statusBody;
    private Button action;
    private boolean visitedSettings;
    private boolean settingsFailed;
    private boolean starting;
    private boolean startFailed;

    private final BroadcastReceiver stateReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (ScreenCaptureService.isRunning()) {
                starting = false;
                startFailed = false;
                handler.removeCallbacks(startTimeout);
            }
            updateState();
        }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        visitedSettings = state != null && state.getBoolean("visited_settings");
        setContentView(buildContent());
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    @Override protected void onStart() {
        super.onStart();
        IntentFilter filter = new IntentFilter(ScreenCaptureService.ACTION_STATE_CHANGED);
        String permission = getPackageName() + ".CONTROL";
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(stateReceiver, filter, permission, null, RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(stateReceiver, filter, permission, null);
        }
    }

    @Override protected void onResume() {
        super.onResume();
        updateState();
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putBoolean("visited_settings", visitedSettings);
    }

    @Override protected void onStop() {
        unregisterReceiver(stateReceiver);
        super.onStop();
    }

    @Override protected void onDestroy() {
        handler.removeCallbacks(startTimeout);
        super.onDestroy();
    }

    private View buildContent() {
        LinearLayout page = ScreenUi.column(this);
        page.setPadding(dp(22), dp(18), dp(22), dp(28));

        TextView brand = ScreenUi.label(this, "屏译球", 20, ScreenUi.TEXT, true);
        ScreenUi.icon(brand, R.drawable.ic_scan, ScreenUi.ACCENT);
        page.addView(brand);

        TextView title = ScreenUi.label(this, "截屏翻译", 36, ScreenUi.TEXT, true);
        title.setAccessibilityHeading(true);
        ScreenUi.add(page, title, 22);
        ScreenUi.add(page, ScreenUi.label(this,
                "点击悬浮球后框选画面，将识别到的文字翻译为中文。", 16, ScreenUi.MUTED, false), 5);

        LinearLayout example = new LinearLayout(this);
        example.setGravity(Gravity.CENTER_VERTICAL);
        example.setPadding(dp(14), dp(17), dp(14), dp(17));
        example.setBackground(ScreenUi.shape(this, ScreenUi.PANEL, 16, ScreenUi.LINE));
        TextView source = ScreenUi.label(this, "Good morning", 17, ScreenUi.TEXT, true);
        source.setGravity(Gravity.CENTER);
        source.setPadding(dp(6), dp(14), dp(6), dp(14));
        source.setBackground(ScreenUi.shape(this, ScreenUi.BG, 9, ScreenUi.ACCENT));
        example.addView(source, new LinearLayout.LayoutParams(0, -2, 1));
        TextView arrow = ScreenUi.label(this, "→", 22, ScreenUi.ACCENT, true);
        arrow.setGravity(Gravity.CENTER);
        example.addView(arrow, new LinearLayout.LayoutParams(dp(32), -2));
        TextView target = ScreenUi.label(this, "早上好", 17, ScreenUi.BG, true);
        target.setGravity(Gravity.CENTER);
        target.setPadding(dp(6), dp(14), dp(6), dp(14));
        target.setBackground(ScreenUi.shape(this, ScreenUi.ACCENT, 9, 0));
        example.addView(target, new LinearLayout.LayoutParams(0, -2, 1));
        example.setContentDescription("翻译示例：Good morning，早上好。");
        example.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        source.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        arrow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        target.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        ScreenUi.add(page, example, 20);

        LinearLayout status = ScreenUi.column(this);
        status.setPadding(dp(16), dp(15), dp(16), dp(15));
        status.setBackground(ScreenUi.shape(this, ScreenUi.PANEL, 16, ScreenUi.LINE));
        statusTitle = ScreenUi.label(this, "", 19, ScreenUi.TEXT, true);
        statusTitle.setAccessibilityHeading(true);
        statusTitle.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        statusBody = ScreenUi.label(this, "", 15, ScreenUi.MUTED, false);
        action = ScreenUi.button(this, "", true);
        action.setOnClickListener(view -> {
            if (ScreenCaptureService.isRunning()) {
                ScreenCaptureService.setBubbleEnabled(this, false);
            } else if (ScreenCaptureService.isAccessibilityEnabled(this)) {
                starting = true;
                startFailed = false;
                ScreenCaptureService.setBubbleEnabled(this, true);
                handler.postDelayed(startTimeout, 2500);
                updateState();
            } else {
                requestPermission();
            }
        });
        status.addView(statusTitle);
        ScreenUi.add(status, statusBody, 6);
        ScreenUi.add(status, action, 14);
        ScreenUi.add(page, status, 19);

        View divider = new View(this);
        divider.setBackgroundColor(ScreenUi.LINE);
        LinearLayout.LayoutParams line = new LinearLayout.LayoutParams(-1, dp(1));
        line.topMargin = dp(22);
        page.addView(divider, line);
        TextView privacy = ScreenUi.label(this, "本地处理 · 保护隐私", 17, ScreenUi.TEXT, true);
        ScreenUi.icon(privacy, R.drawable.ic_lock, ScreenUi.ACCENT);
        ScreenUi.add(page, privacy, 16);
        ScreenUi.add(page, ScreenUi.label(this,
                "截图只在内存中处理，不保存或上传。首次翻译一种语言时需要下载语言模型。", 14, ScreenUi.MUTED, false), 6);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(ScreenUi.BG);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        scroll.addView(page);
        scroll.setOnApplyWindowInsetsListener((view, insets) -> {
            android.graphics.Insets safe = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
            return insets;
        });
        return scroll;
    }

    private void requestPermission() {
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("前往系统授权")
                .setIcon(R.drawable.ic_lock)
                .setMessage("请在 Android 无障碍设置中启用“屏译球”。回来后，点“启动悬浮球”。只有点击悬浮球才会截屏，应用不读取其他应用的控件内容。")
                .setNegativeButton("取消", null)
                .setPositiveButton("打开设置", (ignored, which) -> {
                    try {
                        startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
                        visitedSettings = true;
                        settingsFailed = false;
                    } catch (ActivityNotFoundException | SecurityException error) {
                        settingsFailed = true;
                        updateState();
                    }
                }).create();
        dialog.show();
        dialog.getWindow().setBackgroundDrawable(ScreenUi.shape(this, ScreenUi.PANEL, 23, ScreenUi.LINE));
    }

    private void updateState() {
        boolean running = ScreenCaptureService.isRunning();
        boolean allowed = ScreenCaptureService.isAccessibilityEnabled(this);
        int color = running ? ScreenUi.GOOD : ScreenUi.ACCENT;
        if (running) {
            statusTitle.setText("悬浮球运行中");
            statusBody.setText("点击“译”再框选文字。拖动可移动，长按可关闭。");
            action.setText("停止悬浮球");
        } else if (starting) {
            statusTitle.setText("正在启动悬浮球…");
            statusBody.setText("正在等待 Android 无障碍服务响应。");
            action.setText("正在启动");
        } else if (allowed) {
            statusTitle.setText(startFailed ? "未能显示悬浮球" : "已授权 · 未启动");
            statusBody.setText(startFailed ? "确认系统中的屏译球服务已启用，然后重试。" : "启动后，在需要翻译的画面点击悬浮球。");
            action.setText(startFailed ? "重试启动" : "启动悬浮球");
            if (startFailed) color = ScreenUi.WARNING;
        } else {
            statusTitle.setText(settingsFailed ? "无法打开系统设置" : visitedSettings ? "还未授权" : "尚未授权");
            statusBody.setText(settingsFailed ? "请从 Android 设置打开无障碍服务。" : "启用 Android 无障碍服务后，才能使用悬浮翻译。");
            action.setText("了解并授权");
            if (settingsFailed) color = ScreenUi.WARNING;
        }
        ScreenUi.icon(statusTitle, running ? R.drawable.ic_check : R.drawable.ic_lock, color);
        ScreenUi.styleButton(action, allowed && !running);
        ScreenUi.icon(action, running ? R.drawable.ic_stop : allowed ? R.drawable.ic_play : R.drawable.ic_lock,
                allowed && !running ? ScreenUi.BG : ScreenUi.ACCENT);
        action.setEnabled(!starting);
    }

    private int dp(int amount) { return ScreenUi.dp(this, amount); }
}
