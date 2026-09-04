package com.example.screenlens;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

public final class MainActivity extends Activity {
    private TextView statusTitle;
    private TextView statusBody;
    private Button startButton;
    private boolean awaitingAccessibility;

    private final BroadcastReceiver stateReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            updateState();
        }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(Color.BLACK);
        getWindow().setNavigationBarColor(Color.BLACK);
        setContentView(buildContent());
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    @Override protected void onStart() {
        super.onStart();
        IntentFilter filter = new IntentFilter(ScreenCaptureService.ACTION_STATE_CHANGED);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(stateReceiver, filter, RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(stateReceiver, filter);
        }
    }

    @Override protected void onStop() {
        unregisterReceiver(stateReceiver);
        super.onStop();
    }

    @Override protected void onResume() {
        super.onResume();
        if (awaitingAccessibility && ScreenCaptureService.isAccessibilityEnabled(this)) {
            awaitingAccessibility = false;
            ScreenCaptureService.setBubbleEnabled(this, true);
        }
        updateState();
        if (startButton != null) startButton.postDelayed(this::updateState, 250);
    }

    private View buildContent() {
        int p = dp(24);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(p, dp(28), p, dp(36));
        page.setBackgroundColor(Color.BLACK);

        TextView brand = text("SCREEN LENS  ·  屏译球", 13, 0xFF8D969E, Typeface.BOLD);
        brand.setLetterSpacing(0.12f);
        page.addView(brand);

        TextView title = text("圈一下，\n立刻看中文。", 40, Color.WHITE, Typeface.BOLD);
        title.setLetterSpacing(-0.03f);
        page.addView(title, margins(-2, 26, 0, 12));

        TextView subtitle = text("悬浮球截取当前画面，框选文字后在原位置显示中文翻译。", 16, 0xFFB7BBC0, Typeface.NORMAL);
        subtitle.setLineSpacing(dp(3), 1f);
        page.addView(subtitle, margins(0, 0, 0, 24));

        PreviewView preview = new PreviewView(this);
        page.addView(preview, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(210)));

        LinearLayout status = new LinearLayout(this);
        status.setOrientation(LinearLayout.VERTICAL);
        status.setPadding(dp(20), dp(18), dp(20), dp(18));
        status.setBackground(round(0xFF16181A, 20, 0, 0));
        statusTitle = text("尚未启动", 18, Color.WHITE, Typeface.BOLD);
        statusBody = text("首次只需开启一次系统无障碍服务", 14, 0xFF8D969E, Typeface.NORMAL);
        status.addView(statusTitle);
        status.addView(statusBody, margins(0, 5, 0, 0));
        page.addView(status, margins(0, 24, 0, 16));

        startButton = button("开启悬浮翻译", Color.BLACK, Color.WHITE, 0);
        startButton.setOnClickListener(v -> beginSetup());
        page.addView(startButton, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(54)));

        Button stop = button("停止并关闭悬浮窗", Color.WHITE, Color.BLACK, 0xFF3A3D40);
        stop.setOnClickListener(v -> {
            ScreenCaptureService.setBubbleEnabled(this, false);
            startButton.postDelayed(this::updateState, 100);
        });
        page.addView(stop, margins(0, 12, 0, 26));

        TextView flow = text("1  点悬浮球    2  拖框选区    3  查看中文", 14, 0xFF8D969E, Typeface.BOLD);
        page.addView(flow);
        TextView privacy = text("仅在设备内处理。截图不写入相册、不上传；首次翻译某种语言时会下载 ML Kit 模型。", 13, 0xFF5C5E60, Typeface.NORMAL);
        privacy.setLineSpacing(dp(2), 1f);
        page.addView(privacy, margins(0, 12, 0, 0));

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.addView(page);
        return scroll;
    }

    private void beginSetup() {
        if (ScreenCaptureService.isRunning()) {
            showMessage("悬浮翻译已开启", "切到任意 App，点击屏幕边缘的“译”即可框选。\n");
            return;
        }
        if (!ScreenCaptureService.isAccessibilityEnabled(this)) {
            awaitingAccessibility = true;
            new AlertDialog.Builder(this)
                    .setTitle("开启屏译球服务")
                    .setMessage("请在系统列表中找到“屏译球”并开启。此授权只需一次；应用仅在你点击悬浮球后截图，不读取控件内容。")
                    .setNegativeButton("取消", (dialog, which) -> awaitingAccessibility = false)
                    .setPositiveButton("去开启", (dialog, which) -> {
                        ScreenCaptureService.setBubbleEnabled(this, true);
                        startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
                    })
                    .show();
            return;
        }
        ScreenCaptureService.setBubbleEnabled(this, true);
        startButton.postDelayed(this::updateState, 100);
    }

    private void updateState() {
        if (statusTitle == null) return;
        boolean running = ScreenCaptureService.isRunning();
        statusTitle.setText(running ? "悬浮翻译运行中" : "尚未启动");
        boolean enabled = ScreenCaptureService.isAccessibilityEnabled(this);
        statusBody.setText(running ? "切到其他 App，点击“译”开始框选；长按关闭"
                : enabled ? "服务已授权，点击下方按钮即可恢复悬浮球" : "首次只需开启一次系统无障碍服务");
        startButton.setText(running ? "悬浮球已开启" : "开启悬浮翻译");
        startButton.setEnabled(!running);
        startButton.setAlpha(running ? 0.55f : 1f);
    }

    private void showMessage(String title, String body) {
        new AlertDialog.Builder(this).setTitle(title).setMessage(body).setPositiveButton("知道了", null).show();
    }

    private TextView text(String value, float size, int color, int style) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setTypeface(Typeface.create("sans", style));
        return view;
    }

    private Button button(String label, int textColor, int fillColor, int strokeColor) {
        Button button = new Button(this);
        button.setText(label);
        button.setTextSize(16);
        button.setTextColor(textColor);
        button.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        button.setAllCaps(false);
        button.setGravity(Gravity.CENTER);
        button.setBackground(round(fillColor, 999, strokeColor, strokeColor == 0 ? 0 : 1));
        return button;
    }

    private GradientDrawable round(int color, int radiusDp, int strokeColor, int strokeDp) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radiusDp));
        if (strokeDp > 0) drawable.setStroke(dp(strokeDp), strokeColor);
        return drawable;
    }

    private LinearLayout.LayoutParams margins(int left, int top, int right, int bottom) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.setMargins(dp(left), dp(top), dp(right), dp(bottom));
        return params;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private static final class PreviewView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();

        PreviewView(Context context) {
            super(context);
            setBackground(roundStatic(0xFF0A0A0A, context, 28));
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float d = getResources().getDisplayMetrics().density;
            paint.setColor(0xFF25282B);
            paint.setStyle(Paint.Style.FILL);
            for (int i = 0; i < 3; i++) {
                float y = (45 + i * 30) * d;
                canvas.drawRoundRect(28 * d, y, (getWidth() / d - 30 - i * 24) * d, y + 10 * d, 5 * d, 5 * d, paint);
            }
            rect.set(48 * d, 34 * d, getWidth() - 36 * d, 139 * d);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(3 * d);
            paint.setColor(0xFF494FDF);
            canvas.drawRoundRect(rect, 14 * d, 14 * d, paint);

            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Color.WHITE);
            canvas.drawRoundRect(68 * d, 112 * d, getWidth() - 18 * d, 184 * d, 18 * d, 18 * d, paint);
            paint.setColor(0xFF191C1F);
            paint.setTextSize(17 * d);
            paint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
            canvas.drawText("Translation appears here", 86 * d, 154 * d, paint);

            paint.setColor(0xFF494FDF);
            canvas.drawCircle(getWidth() - 40 * d, 38 * d, 27 * d, paint);
            paint.setColor(Color.WHITE);
            paint.setTextAlign(Paint.Align.CENTER);
            paint.setTextSize(18 * d);
            canvas.drawText("译", getWidth() - 40 * d, 45 * d, paint);
            paint.setTextAlign(Paint.Align.LEFT);
        }

        private static GradientDrawable roundStatic(int color, Context context, int radiusDp) {
            GradientDrawable drawable = new GradientDrawable();
            drawable.setColor(color);
            drawable.setCornerRadius(radiusDp * context.getResources().getDisplayMetrics().density);
            return drawable;
        }
    }
}
