package com.example.screenlens;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityService.ScreenshotResult;
import android.annotation.SuppressLint;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.hardware.HardwareBuffer;
import android.os.Build;
import android.os.Handler;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Log;
import android.view.Display;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.view.WindowInsets;
import android.view.accessibility.AccessibilityEvent;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.ProgressBar;

import com.google.mlkit.common.model.DownloadConditions;
import com.google.mlkit.nl.languageid.LanguageIdentification;
import com.google.mlkit.nl.languageid.LanguageIdentifier;
import com.google.mlkit.nl.translate.TranslateLanguage;
import com.google.mlkit.nl.translate.Translation;
import com.google.mlkit.nl.translate.Translator;
import com.google.mlkit.nl.translate.TranslatorOptions;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions;

import java.util.concurrent.atomic.AtomicBoolean;

public final class ScreenCaptureService extends AccessibilityService {
    public static final String ACTION_START = "com.example.screenlens.START";
    public static final String ACTION_STOP = "com.example.screenlens.STOP";
    public static final String ACTION_STATE_CHANGED = "com.example.screenlens.STATE_CHANGED";
    private static final String PREFS = "screen_lens";
    private static final String PREF_BUBBLE_ENABLED = "bubble_enabled";
    private static final String TAG = "ScreenLens";
    private static final int MAX_CAPTURE_EDGE = 1440;
    private static volatile boolean running;

    private final Handler mainHandler = new Handler(android.os.Looper.getMainLooper());
    private final AtomicBoolean capturePending = new AtomicBoolean();
    private final AtomicBoolean operationInFlight = new AtomicBoolean();
    private final Runnable captureTimeout = () -> {
        if (capturePending.compareAndSet(true, false)) {
            failOperation("未能取得画面，请再试一次");
        }
    };
    private final Runnable recognitionTimeout = () -> {
        if (operationInFlight.get()) {
            if (this.activeTranslator != null) closeTranslator(this.activeTranslator);
            failOperation("处理超时，请缩小选区后重试");
        }
    };
    private final BroadcastReceiver commandReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (ACTION_START.equals(intent.getAction())) showBubble();
            else if (ACTION_STOP.equals(intent.getAction())) hideBubble();
        }
    };
    private int operationId;
    private boolean connected;
    private WindowManager windowManager;
    private CaptureBubbleView bubble;
    private SelectionView selection;
    private View resultOverlay;
    private TextRecognizer chineseRecognizer;
    private LanguageIdentifier languageIdentifier;
    private Translator activeTranslator;

    public static boolean isRunning() {
        return running;
    }

    public static boolean isAccessibilityEnabled(Context context) {
        String enabled = Settings.Secure.getString(context.getContentResolver(),
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        if (enabled == null) return false;
        ComponentName expected = new ComponentName(context, ScreenCaptureService.class);
        TextUtils.SimpleStringSplitter services = new TextUtils.SimpleStringSplitter(':');
        services.setString(enabled);
        while (services.hasNext()) {
            ComponentName actual = ComponentName.unflattenFromString(services.next());
            if (expected.equals(actual)) return true;
        }
        return false;
    }

    public static void setBubbleEnabled(Context context, boolean enabled) {
        context.getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putBoolean(PREF_BUBBLE_ENABLED, enabled).apply();
        context.sendBroadcast(new Intent(enabled ? ACTION_START : ACTION_STOP)
                .setPackage(context.getPackageName()));
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    @Override public void onCreate() {
        super.onCreate();
        windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
        chineseRecognizer = TextRecognition.getClient(new ChineseTextRecognizerOptions.Builder().build());
        languageIdentifier = LanguageIdentification.getClient();
        IntentFilter commands = new IntentFilter();
        commands.addAction(ACTION_START);
        commands.addAction(ACTION_STOP);
        String permission = getPackageName() + ".CONTROL";
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(commandReceiver, commands, permission, null, RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(commandReceiver, commands, permission, null);
        }
    }

    @Override protected void onServiceConnected() {
        super.onServiceConnected();
        connected = true;
        if (getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(PREF_BUBBLE_ENABLED, false)) {
            showBubble();
        }
    }

    private void requestCapture() {
        if (!running || !operationInFlight.compareAndSet(false, true)) return;
        int id = ++operationId;
        removeResultOverlay();
        if (bubble != null) bubble.setVisibility(View.INVISIBLE);
        capturePending.set(true);
        mainHandler.postDelayed(captureTimeout, 3000);
        mainHandler.postDelayed(() -> {
            if (isCurrent(id) && capturePending.get()) captureHiddenScreen(id);
        }, 100);
    }

    private void captureHiddenScreen(int id) {
        try {
            takeScreenshot(Display.DEFAULT_DISPLAY, getMainExecutor(), new TakeScreenshotCallback() {
                @Override public void onSuccess(ScreenshotResult result) {
                    if (id != operationId || !capturePending.compareAndSet(true, false)) {
                        result.getHardwareBuffer().close();
                        return;
                    }
                    mainHandler.removeCallbacks(captureTimeout);
                    HardwareBuffer buffer = result.getHardwareBuffer();
                    try {
                        Bitmap hardware = Bitmap.wrapHardwareBuffer(buffer, result.getColorSpace());
                        if (hardware == null) throw new IllegalStateException("Screenshot bitmap unavailable");
                        int[] size = CaptureSize.fitWithin(hardware.getWidth(), hardware.getHeight(), MAX_CAPTURE_EDGE);
                        Bitmap software = hardware.copy(Bitmap.Config.ARGB_8888, false);
                        if (software == null) throw new IllegalStateException("Screenshot copy unavailable");
                        Bitmap screenshot = software;
                        if (software.getWidth() != size[0] || software.getHeight() != size[1]) {
                            screenshot = Bitmap.createScaledBitmap(software, size[0], size[1], true);
                            software.recycle();
                        }
                        showSelection(screenshot);
                    } catch (RuntimeException | OutOfMemoryError error) {
                        Log.e(TAG, "Unable to copy accessibility screenshot", error);
                        failOperation("截屏资源不足，请关闭部分应用后重试");
                    } finally {
                        buffer.close();
                    }
                }

                @Override public void onFailure(int errorCode) {
                    if (id != operationId || !capturePending.compareAndSet(true, false)) return;
                    Log.e(TAG, "Accessibility screenshot failed: " + errorCode);
                    failOperation(errorCode == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT
                            ? "点击太快了，请稍等一秒" : "当前画面无法截取。部分应用禁止截图。");
                }
            });
        } catch (RuntimeException error) {
            capturePending.set(false);
            Log.e(TAG, "Unable to request accessibility screenshot", error);
            failOperation("截屏服务不可用，请重新开启屏译球服务");
        }
    }

    private void showBubble() {
        if (!connected || bubble != null) return;
        bubble = new CaptureBubbleView(this, this::requestCapture, () -> {
            showToastLike("悬浮翻译已关闭");
            setBubbleEnabled(this, false);
        });
        WindowManager.LayoutParams params = overlayParams(dp(62), dp(62),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);
        params.gravity = Gravity.TOP | Gravity.LEFT;
        params.x = dp(14);
        params.y = dp(180);
        bubble.attach(windowManager, params);
        try {
            windowManager.addView(bubble, params);
            running = true;
        } catch (RuntimeException error) {
            Log.w(TAG, "Unable to show floating control", error);
            bubble = null;
        }
        broadcastState();
    }

    private void showSelection(Bitmap screenshot) {
        if (!running || screenshot.isRecycled()) {
            if (!screenshot.isRecycled()) screenshot.recycle();
            finishOperation();
            return;
        }
        int id = operationId;
        selection = new SelectionView(this, screenshot, new SelectionView.Callback() {
            @Override public void onSelected(Rect bitmapRect, Rect screenRect) {
                removeSelectionOverlay();
                Bitmap crop;
                try {
                    crop = Bitmap.createBitmap(screenshot, bitmapRect.left, bitmapRect.top,
                            bitmapRect.width(), bitmapRect.height());
                } catch (RuntimeException | OutOfMemoryError error) {
                    screenshot.recycle();
                    failOperation("无法处理选区，请重试");
                    return;
                }
                if (crop != screenshot) screenshot.recycle();
                mainHandler.postDelayed(recognitionTimeout, 25000);
                showResult(screenRect, "正在识别文字…", false, false);
                if (isCurrent(id)) recognizeAndTranslate(crop, screenRect, id);
                else crop.recycle();
            }

            @Override public void onCancel() {
                removeSelectionOverlay();
                screenshot.recycle();
                finishOperation();
            }
        });
        WindowManager.LayoutParams params = overlayParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);
        params.setFitInsetsTypes(0);
        params.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        try {
            windowManager.addView(selection, params);
            selection.focusControls();
        } catch (RuntimeException error) {
            Log.e(TAG, "Unable to show selection overlay", error);
            screenshot.recycle();
            selection = null;
            failOperation("无法显示选区，请重新开启屏译球服务");
        }
    }

    private boolean isCurrent(int id) {
        return running && operationInFlight.get() && id == operationId;
    }

    private void recognizeAndTranslate(Bitmap crop, Rect screenRect, int id) {
        InputImage input = InputImage.fromBitmap(crop, 0);
        chineseRecognizer.process(input).addOnCompleteListener(task -> {
            crop.recycle();
            if (!isCurrent(id)) return;
            if (!task.isSuccessful()) {
                Log.e(TAG, "OCR failed", task.getException());
                showResult(screenRect, "文字识别失败，请重试", true, true);
                return;
            }
            finishRecognition(task.getResult().getText().trim(), screenRect, id);
        });
    }

    private void finishRecognition(String text, Rect screenRect, int id) {
        if (!isCurrent(id)) return;
        if (text.isEmpty()) {
            showResult(screenRect, "没有识别到文字\n请缩小选区并确保文字清晰", true, true);
            return;
        }
        showResult(screenRect, "正在识别语言…", false, false);
        languageIdentifier.identifyLanguage(text)
                .addOnSuccessListener(code -> translate(text, code, screenRect, id))
                .addOnFailureListener(error -> {
                    if (!isCurrent(id)) return;
                    Log.e(TAG, "Language identification failed", error);
                    showResult(screenRect, "无法识别语言", true, true);
                });
    }

    private void translate(String text, String languageCode, Rect screenRect, int id) {
        if (!isCurrent(id)) return;
        if (languageCode == null || "und".equals(languageCode)) {
            showResult(screenRect, "语言不明确\n\n" + text, true, true);
            return;
        }
        String source = TranslateLanguage.fromLanguageTag(languageCode);
        if (TranslateLanguage.CHINESE.equals(source)) {
            showResult(screenRect, text, false, true);
            return;
        }
        if (source == null) {
            showResult(screenRect, "暂不支持此语言：" + languageCode + "\n\n" + text, true, true);
            return;
        }

        Translator translator = Translation.getClient(new TranslatorOptions.Builder()
                .setSourceLanguage(source)
                .setTargetLanguage(TranslateLanguage.CHINESE)
                .build());
        activeTranslator = translator;
        showResult(screenRect, "首次使用该语言时需下载模型…", false, false);
        if (!isCurrent(id)) return;
        mainHandler.removeCallbacks(recognitionTimeout);
        mainHandler.postDelayed(recognitionTimeout, 90000);
        translator.downloadModelIfNeeded(new DownloadConditions.Builder().build())
                .onSuccessTask(unused -> isCurrent(id)
                        ? translator.translate(text) : com.google.android.gms.tasks.Tasks.forCanceled())
                .addOnSuccessListener(translated -> {
                    closeTranslator(translator);
                    if (isCurrent(id)) showResult(screenRect, translated, false, true);
                })
                .addOnFailureListener(error -> {
                    Log.e(TAG, "Translation failed", error);
                    closeTranslator(translator);
                    if (isCurrent(id)) showResult(screenRect, "翻译失败，请检查网络后重试", true, true);
                });
    }

    private void closeTranslator(Translator translator) {
        if (activeTranslator == translator) {
            activeTranslator = null;
            translator.close();
        }
    }

    private void showResult(Rect anchor, String text, boolean error, boolean terminal) {
        if (!running) return;
        removeResultOverlay();
        int edge = error ? ScreenUi.WARNING : ScreenUi.ACCENT;
        LinearLayout card = ScreenUi.column(this);
        card.setPadding(dp(16), dp(14), dp(16), dp(14));
        card.setBackground(ScreenUi.shape(this, ScreenUi.PANEL, 20, edge));
        String title = error ? "无法完成翻译" : terminal ? "翻译结果" : text;
        TextView heading = ScreenUi.label(this, title, 18, ScreenUi.TEXT, true);
        heading.setAccessibilityHeading(true);
        heading.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        if (terminal) {
            ScreenUi.icon(heading, error ? R.drawable.ic_warning : R.drawable.ic_check,
                    error ? ScreenUi.WARNING : ScreenUi.GOOD);
        } else {
            ProgressBar spinner = new ProgressBar(this);
            spinner.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(ScreenUi.ACCENT));
            spinner.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            card.addView(spinner, new LinearLayout.LayoutParams(dp(26), dp(26)));
        }
        ScreenUi.add(card, heading, terminal ? 0 : 5);

        android.util.DisplayMetrics metrics = new android.util.DisplayMetrics();
        windowManager.getDefaultDisplay().getRealMetrics(metrics);
        TextView value = ScreenUi.label(this,
                terminal ? text : "首次翻译一种语言时需要下载模型。", 16, ScreenUi.MUTED, false);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(value);
        int width = Math.min(metrics.widthPixels - dp(24), Math.max(dp(278), anchor.width()));
        value.measure(View.MeasureSpec.makeMeasureSpec(width - dp(32), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        LinearLayout.LayoutParams bodySize = new LinearLayout.LayoutParams(-1,
                Math.min(value.getMeasuredHeight(), Math.max(dp(48), metrics.heightPixels / 5)));
        bodySize.topMargin = dp(8);
        card.addView(scroll, bodySize);

        Button close = ScreenUi.button(this, terminal ? "关闭" : "取消", true);
        ScreenUi.icon(close, R.drawable.ic_close, ScreenUi.BG);
        close.setOnClickListener(v -> {
            if (terminal) removeResultOverlay();
            else cancelOperation();
        });
        ScreenUi.add(card, close, 12);
        WindowManager.LayoutParams params = overlayParams(width, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN);
        params.gravity = Gravity.TOP | Gravity.LEFT;
        params.x = Math.max(dp(12), Math.min(anchor.left, metrics.widthPixels - width - dp(12)));
        card.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(metrics.heightPixels - dp(56), View.MeasureSpec.AT_MOST));
        params.y = Math.max(dp(24), Math.min(anchor.top, metrics.heightPixels - card.getMeasuredHeight() - dp(24)));
        try {
            windowManager.addView(card, params);
            resultOverlay = card;
            close.requestFocus();
        } catch (RuntimeException overlayError) {
            Log.e(TAG, "Unable to show result overlay", overlayError);
            cancelOperation();
            showToastLike(text);
        }
        if (terminal) finishOperation();
    }

    private void failOperation(String message) {
        showResult(new Rect(dp(18), dp(100), dp(18), dp(100)), message, true, true);
    }

    private void cancelOperation() {
        operationId++;
        removeResultOverlay();
        if (this.activeTranslator != null) closeTranslator(this.activeTranslator);
        finishOperation();
    }

    private void finishOperation() {
        mainHandler.removeCallbacks(captureTimeout);
        mainHandler.removeCallbacks(recognitionTimeout);
        operationInFlight.set(false);
        if (running && bubble != null && bubble.isAttachedToWindow()) bubble.setVisibility(View.VISIBLE);
    }

    private void showToastLike(String message) {
        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_SHORT).show();
    }

    private WindowManager.LayoutParams overlayParams(int width, int height, int flags) {
        return new WindowManager.LayoutParams(width, height,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                flags, PixelFormat.TRANSLUCENT);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void removeSelectionOverlay() {
        if (selection != null) {
            if (selection.isAttachedToWindow()) windowManager.removeView(selection);
            selection = null;
        }
    }

    private void removeResultOverlay() {
        if (resultOverlay != null) {
            if (resultOverlay.isAttachedToWindow()) windowManager.removeView(resultOverlay);
            resultOverlay = null;
        }
    }

    private void broadcastState() {
        sendBroadcast(new Intent(ACTION_STATE_CHANGED).setPackage(getPackageName()));
    }

    private void hideBubble() {
        running = false;
        operationId++;
        mainHandler.removeCallbacks(captureTimeout);
        mainHandler.removeCallbacks(recognitionTimeout);
        capturePending.set(false);
        operationInFlight.set(false);
        if (selection != null) selection.recycleScreenshot();
        removeSelectionOverlay();
        removeResultOverlay();
        if (bubble != null) {
            if (bubble.isAttachedToWindow()) windowManager.removeView(bubble);
            bubble = null;
        }
        if (activeTranslator != null) {
            activeTranslator.close();
            activeTranslator = null;
        }
        broadcastState();
    }

    @Override public void onDestroy() {
        connected = false;
        hideBubble();
        mainHandler.removeCallbacksAndMessages(null);
        unregisterReceiver(commandReceiver);
        chineseRecognizer.close();
        languageIdentifier.close();
        super.onDestroy();
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {}

    @Override public void onInterrupt() {}

    private static final class CaptureBubbleView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Runnable click;
        private final Runnable longClick;
        private final Runnable longPressCheck;
        private final int touchSlop;
        private WindowManager manager;
        private WindowManager.LayoutParams params;
        private float downRawX;
        private float downRawY;
        private int downX;
        private int downY;
        private boolean moved;
        private boolean pressed;
        private boolean longPressed;

        CaptureBubbleView(Context context, Runnable click, Runnable longClick) {
            super(context);
            this.click = click;
            this.longClick = longClick;
            this.longPressCheck = () -> {
                if (pressed && !moved) {
                    longPressed = true;
                    performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                    performLongClick();
                }
            };
            touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
            setContentDescription("点击截屏翻译，长按关闭");
            setOnClickListener(view -> this.click.run());
            setLongClickable(true);
            setFocusable(true);
            setElevation(12 * getResources().getDisplayMetrics().density);
        }

        void attach(WindowManager manager, WindowManager.LayoutParams params) {
            this.manager = manager;
            this.params = params;
        }

        @Override protected void onDraw(Canvas canvas) {
            float d = getResources().getDisplayMetrics().density;
            paint.setColor(ScreenUi.ACCENT);
            paint.setStyle(Paint.Style.FILL);
            canvas.drawCircle(getWidth() / 2f, getHeight() / 2f, Math.min(getWidth(), getHeight()) / 2f - d, paint);
            paint.setColor(ScreenUi.BG);
            paint.setTextAlign(Paint.Align.CENTER);
            paint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
            paint.setTextSize(20 * d);
            Paint.FontMetrics fm = paint.getFontMetrics();
            float baseline = getHeight() / 2f - (fm.ascent + fm.descent) / 2f;
            canvas.drawText("译", getWidth() / 2f, baseline, paint);
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downRawX = event.getRawX();
                    downRawY = event.getRawY();
                    downX = params.x;
                    downY = params.y;
                    moved = false;
                    pressed = true;
                    longPressed = false;
                    postDelayed(longPressCheck, ViewConfiguration.getLongPressTimeout());
                    return true;
                case MotionEvent.ACTION_MOVE:
                    int dx = Math.round(event.getRawX() - downRawX);
                    int dy = Math.round(event.getRawY() - downRawY);
                    if (Math.abs(dx) > touchSlop || Math.abs(dy) > touchSlop) {
                        moved = true;
                        removeCallbacks(longPressCheck);
                    }
                    if (moved) {
                        Rect bounds = manager.getCurrentWindowMetrics().getBounds();
                        params.x = Math.max(0, Math.min(downX + dx, bounds.width() - getWidth()));
                        params.y = Math.max(0, Math.min(downY + dy, bounds.height() - getHeight()));
                        manager.updateViewLayout(this, params);
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    pressed = false;
                    removeCallbacks(longPressCheck);
                    if (!moved && !longPressed) {
                        performClick();
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    pressed = false;
                    removeCallbacks(longPressCheck);
                    return true;
                default:
                    return super.onTouchEvent(event);
            }
        }

        @Override public boolean performClick() {
            super.performClick();
            return true;
        }

        @Override public boolean performLongClick() {
            super.performLongClick();
            longClick.run();
            return true;
        }
    }

    private static final class SelectionView extends FrameLayout {
        interface Callback {
            void onSelected(Rect bitmapRect, Rect screenRect);
            void onCancel();
        }

        private final Bitmap screenshot;
        private final Callback callback;
        private final Button cancel;
        private final Surface surface;

        SelectionView(Context context, Bitmap screenshot, Callback callback) {
            super(context);
            this.screenshot = screenshot;
            this.callback = callback;

            surface = new Surface(context);
            addView(surface, new LayoutParams(-1, -1));
            surface.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);

            LinearLayout toolbar = new LinearLayout(context);
            toolbar.setGravity(Gravity.CENTER_VERTICAL);
            toolbar.setPadding(dp(10), dp(4), dp(10), dp(4));
            toolbar.setBackground(ScreenUi.shape(context, ScreenUi.PANEL, 14, ScreenUi.LINE));
            cancel = ScreenUi.button(context, "取消", false);
            cancel.setOnClickListener(view -> callback.onCancel());
            toolbar.addView(cancel, new LinearLayout.LayoutParams(-2, -2));
            TextView help = ScreenUi.label(context, "拖动选择文字", 16, ScreenUi.TEXT, true);
            help.setGravity(Gravity.CENTER);
            toolbar.addView(help, new LinearLayout.LayoutParams(0, -2, 1));
            LayoutParams top = new LayoutParams(-1, -2, Gravity.TOP);
            top.setMargins(dp(12), dp(32), dp(12), 0);
            addView(toolbar, top);

            Button center = ScreenUi.button(context, "选择中央", true);
            ScreenUi.icon(center, R.drawable.ic_scan, ScreenUi.BG);
            center.setOnClickListener(view -> surface.chooseCenter());
            LayoutParams bottom = new LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            addView(center, bottom);
            setOnApplyWindowInsetsListener((view, insets) -> {
                android.graphics.Insets safe = insets.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                top.setMargins(safe.left + dp(12), safe.top + dp(12), safe.right + dp(12), 0);
                bottom.bottomMargin = safe.bottom + dp(14);
                toolbar.setLayoutParams(top);
                center.setLayoutParams(bottom);
                return insets;
            });
        }

        void focusControls() { cancel.requestFocus(); }

        @Override public boolean dispatchKeyEvent(KeyEvent event) {
            if (event.getKeyCode() == KeyEvent.KEYCODE_BACK || event.getKeyCode() == KeyEvent.KEYCODE_ESCAPE) {
                if (event.getAction() == KeyEvent.ACTION_UP) callback.onCancel();
                return true;
            }
            return super.dispatchKeyEvent(event);
        }

        private int dp(int value) { return ScreenUi.dp(getContext(), value); }

        void recycleScreenshot() {
            if (!screenshot.isRecycled()) screenshot.recycle();
        }

        private final class Surface extends View {
            private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            private final RectF selected = new RectF();
            private final Rect destination = new Rect();
            private float startX;
            private float startY;

            Surface(Context context) { super(context); }

            @Override protected void onDraw(Canvas canvas) {
                if (screenshot.isRecycled()) return;
                destination.set(0, 0, getWidth(), getHeight());
                canvas.drawBitmap(screenshot, null, destination, paint);
                canvas.drawColor(0x99101725);
                if (selected.isEmpty()) return;
                canvas.save();
                canvas.clipRect(selected);
                canvas.drawBitmap(screenshot, null, destination, paint);
                canvas.restore();
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(dp(3));
                paint.setColor(0xFF7DE7E2);
                canvas.drawRoundRect(selected, dp(8), dp(8), paint);
                paint.setStyle(Paint.Style.FILL);
            }

            void chooseCenter() {
                selected.set(getWidth() * .12f, getHeight() * .32f,
                        getWidth() * .88f, getHeight() * .68f);
                submit();
            }

            @Override public boolean onTouchEvent(MotionEvent event) {
                float x = Math.max(0, Math.min(event.getX(), getWidth()));
                float y = Math.max(0, Math.min(event.getY(), getHeight()));
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        startX = x;
                        startY = y;
                        selected.setEmpty();
                        invalidate();
                        return true;
                    case MotionEvent.ACTION_MOVE:
                    case MotionEvent.ACTION_UP:
                        selected.set(Math.min(startX, x), Math.min(startY, y),
                                Math.max(startX, x), Math.max(startY, y));
                        if (event.getActionMasked() == MotionEvent.ACTION_UP) submit();
                        invalidate();
                        return true;
                    case MotionEvent.ACTION_CANCEL:
                        selected.setEmpty();
                        invalidate();
                        return true;
                    default:
                        return true;
                }
            }

            private void submit() {
                if (selected.width() < dp(32) || selected.height() < dp(24)) {
                    selected.setEmpty();
                    return;
                }
                float scaleX = screenshot.getWidth() / (float) getWidth();
                float scaleY = screenshot.getHeight() / (float) getHeight();
                int left = Math.min(screenshot.getWidth() - 1, Math.round(selected.left * scaleX));
                int top = Math.min(screenshot.getHeight() - 1, Math.round(selected.top * scaleY));
                Rect bitmapRect = new Rect(left, top,
                        Math.max(left + 1, Math.round(selected.right * scaleX)),
                        Math.max(top + 1, Math.round(selected.bottom * scaleY)));
                Rect screenRect = new Rect(Math.round(selected.left), Math.round(selected.top),
                        Math.round(selected.right), Math.round(selected.bottom));
                callback.onSelected(bitmapRect, screenRect);
            }
        }
    }
}
