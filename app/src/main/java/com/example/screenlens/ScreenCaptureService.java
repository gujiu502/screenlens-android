package com.example.screenlens;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.provider.Settings;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.TextView;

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
import com.google.mlkit.vision.text.latin.TextRecognizerOptions;

import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

public final class ScreenCaptureService extends Service {
    public static final String ACTION_START = "com.example.screenlens.START";
    public static final String ACTION_STOP = "com.example.screenlens.STOP";
    public static final String ACTION_STATE_CHANGED = "com.example.screenlens.STATE_CHANGED";
    public static final String EXTRA_RESULT_CODE = "resultCode";
    public static final String EXTRA_RESULT_DATA = "resultData";

    private static final String CHANNEL_ID = "screen_capture";
    private static final int NOTIFICATION_ID = 41;
    private static volatile boolean running;

    private final Handler mainHandler = new Handler(android.os.Looper.getMainLooper());
    private final AtomicBoolean captureRequested = new AtomicBoolean();
    private WindowManager windowManager;
    private HandlerThread captureThread;
    private Handler captureHandler;
    private MediaProjection projection;
    private VirtualDisplay virtualDisplay;
    private ImageReader imageReader;
    private CaptureBubbleView bubble;
    private SelectionView selection;
    private View resultOverlay;
    private TextRecognizer latinRecognizer;
    private TextRecognizer chineseRecognizer;
    private LanguageIdentifier languageIdentifier;
    private int captureWidth;
    private int captureHeight;
    private int densityDpi;

    public static boolean isRunning() {
        return running;
    }

    @Override public void onCreate() {
        super.onCreate();
        windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
        captureThread = new HandlerThread("screen-capture");
        captureThread.start();
        captureHandler = new Handler(captureThread.getLooper());
        latinRecognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS);
        chineseRecognizer = TextRecognition.getClient(new ChineseTextRecognizerOptions.Builder().build());
        languageIdentifier = LanguageIdentification.getClient();
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) return START_NOT_STICKY;
        if (ACTION_STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!ACTION_START.equals(intent.getAction()) || projection != null) return START_NOT_STICKY;

        startCaptureForeground();
        int resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED);
        Intent resultData = Build.VERSION.SDK_INT >= 33
                ? intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent.class)
                : intent.getParcelableExtra(EXTRA_RESULT_DATA);
        if (resultCode != Activity.RESULT_OK || resultData == null || !Settings.canDrawOverlays(this)) {
            stopSelf();
            return START_NOT_STICKY;
        }

        MediaProjectionManager manager = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        projection = manager.getMediaProjection(resultCode, resultData);
        if (projection == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        projection.registerCallback(new MediaProjection.Callback() {
            @Override public void onStop() {
                stopSelf();
            }

            @Override public void onCapturedContentResize(int width, int height) {
                mainHandler.post(() -> resizeCapture(width, height));
            }
        }, mainHandler);

        android.util.DisplayMetrics metrics = new android.util.DisplayMetrics();
        windowManager.getDefaultDisplay().getRealMetrics(metrics);
        densityDpi = metrics.densityDpi;
        resizeCapture(metrics.widthPixels, metrics.heightPixels);
        showBubble();
        running = true;
        broadcastState();
        return START_NOT_STICKY;
    }

    private void startCaptureForeground() {
        NotificationManager notifications = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        notifications.createNotificationChannel(new NotificationChannel(
                CHANNEL_ID, "屏幕翻译", NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, ScreenCaptureService.class).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification notification = new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_app_icon)
                .setContentTitle("屏译球正在运行")
                .setContentText("点击悬浮球框选并翻译")
                .setContentIntent(open)
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(null, "停止", stop).build())
                .build();
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
    }

    private void resizeCapture(int width, int height) {
        if (projection == null || width < 2 || height < 2
                || (width == captureWidth && height == captureHeight)) return;
        captureWidth = width;
        captureHeight = height;

        ImageReader next = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2);
        next.setOnImageAvailableListener(this::onImageAvailable, captureHandler);
        if (virtualDisplay == null) {
            virtualDisplay = projection.createVirtualDisplay("ScreenLens",
                    width, height, densityDpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    next.getSurface(), null, mainHandler);
        } else {
            virtualDisplay.setSurface(null);
            virtualDisplay.resize(width, height, densityDpi);
            virtualDisplay.setSurface(next.getSurface());
        }
        ImageReader old = imageReader;
        imageReader = next;
        if (old != null) old.close();
    }

    private void onImageAvailable(ImageReader reader) {
        Image image;
        try {
            image = reader.acquireLatestImage();
        } catch (IllegalStateException ignored) {
            return;
        }
        if (image == null) return;
        if (!captureRequested.compareAndSet(true, false)) {
            image.close();
            return;
        }

        Bitmap screenshot = imageToBitmap(image, image.getWidth(), image.getHeight());
        image.close();
        mainHandler.post(() -> showSelection(screenshot));
    }

    private Bitmap imageToBitmap(Image image, int width, int height) {
        Image.Plane plane = image.getPlanes()[0];
        ByteBuffer buffer = plane.getBuffer();
        int pixelStride = plane.getPixelStride();
        int paddedWidth = width + (plane.getRowStride() - pixelStride * width) / pixelStride;
        Bitmap padded = Bitmap.createBitmap(paddedWidth, height, Bitmap.Config.ARGB_8888);
        padded.copyPixelsFromBuffer(buffer);
        if (paddedWidth == width) return padded;
        Bitmap exact = Bitmap.createBitmap(padded, 0, 0, width, height);
        padded.recycle();
        return exact;
    }

    private void requestCapture() {
        removeResultOverlay();
        if (bubble != null) bubble.setVisibility(View.INVISIBLE);
        captureRequested.set(true);
        mainHandler.postDelayed(() -> {
            if (captureRequested.compareAndSet(true, false)) {
                if (bubble != null) bubble.setVisibility(View.VISIBLE);
                showToastLike("未能取得画面，请再试一次");
            }
        }, 1800);
    }

    private void showBubble() {
        if (bubble != null) return;
        bubble = new CaptureBubbleView(this, this::requestCapture);
        WindowManager.LayoutParams params = overlayParams(dp(62), dp(62),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);
        params.gravity = Gravity.TOP | Gravity.START;
        params.x = dp(14);
        params.y = dp(180);
        bubble.attach(windowManager, params);
        windowManager.addView(bubble, params);
    }

    private void showSelection(Bitmap screenshot) {
        if (projection == null || screenshot.isRecycled()) return;
        selection = new SelectionView(this, screenshot, new SelectionView.Callback() {
            @Override public void onSelected(Rect bitmapRect, Rect screenRect) {
                removeSelectionOverlay();
                Bitmap crop = Bitmap.createBitmap(screenshot, bitmapRect.left, bitmapRect.top,
                        bitmapRect.width(), bitmapRect.height());
                screenshot.recycle();
                showResult(screenRect, "正在识别文字…", false);
                recognizeAndTranslate(crop, screenRect);
            }

            @Override public void onCancel() {
                removeSelectionOverlay();
                screenshot.recycle();
                if (bubble != null) bubble.setVisibility(View.VISIBLE);
            }
        });
        WindowManager.LayoutParams params = overlayParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);
        try {
            windowManager.addView(selection, params);
        } catch (SecurityException error) {
            screenshot.recycle();
            selection = null;
            if (bubble != null) bubble.setVisibility(View.VISIBLE);
        }
    }

    private void recognizeAndTranslate(Bitmap crop, Rect screenRect) {
        InputImage input = InputImage.fromBitmap(crop, 0);
        AtomicInteger pending = new AtomicInteger(2);
        String[] candidates = new String[2];

        latinRecognizer.process(input).addOnCompleteListener(task -> {
            if (task.isSuccessful()) candidates[0] = task.getResult().getText();
            finishRecognition(crop, screenRect, candidates, pending);
        });
        chineseRecognizer.process(input).addOnCompleteListener(task -> {
            if (task.isSuccessful()) candidates[1] = task.getResult().getText();
            finishRecognition(crop, screenRect, candidates, pending);
        });
    }

    private void finishRecognition(Bitmap crop, Rect screenRect, String[] candidates, AtomicInteger pending) {
        if (pending.decrementAndGet() != 0) return;
        crop.recycle();
        String text = TextChoice.best(candidates[0], candidates[1]);
        if (!running) return;
        if (text.isEmpty()) {
            showResult(screenRect, "没有识别到文字\n请缩小选区并确保文字清晰", true);
            return;
        }
        showResult(screenRect, "正在识别语言…", false);
        languageIdentifier.identifyLanguage(text)
                .addOnSuccessListener(code -> translate(text, code, screenRect))
                .addOnFailureListener(error -> showResult(screenRect, "无法识别语言", true));
    }

    private void translate(String text, String languageCode, Rect screenRect) {
        if (!running) return;
        if (languageCode == null || "und".equals(languageCode)) {
            showResult(screenRect, "语言不明确\n\n" + text, true);
            return;
        }
        String source = TranslateLanguage.fromLanguageTag(languageCode);
        if (TranslateLanguage.CHINESE.equals(source)) {
            showResult(screenRect, text, false);
            return;
        }
        if (source == null) {
            showResult(screenRect, "暂不支持此语言：" + languageCode + "\n\n" + text, true);
            return;
        }

        Translator translator = Translation.getClient(new TranslatorOptions.Builder()
                .setSourceLanguage(source)
                .setTargetLanguage(TranslateLanguage.CHINESE)
                .build());
        showResult(screenRect, "首次使用该语言时需下载模型…", false);
        translator.downloadModelIfNeeded(new DownloadConditions.Builder().build())
                .onSuccessTask(unused -> translator.translate(text))
                .addOnSuccessListener(translated -> {
                    translator.close();
                    showResult(screenRect, translated, false);
                })
                .addOnFailureListener(error -> {
                    translator.close();
                    showResult(screenRect, "翻译失败，请检查网络后重试", true);
                });
    }

    private void showResult(Rect anchor, String text, boolean error) {
        if (!running) return;
        removeResultOverlay();
        FrameLayout card = new FrameLayout(this);
        card.setPadding(dp(18), dp(16), dp(42), dp(16));
        GradientDrawable background = new GradientDrawable();
        background.setColor(error ? 0xFFFFF3F4 : Color.WHITE);
        background.setCornerRadius(dp(20));
        background.setStroke(dp(2), error ? 0xFFE23B4A : 0xFF494FDF);
        card.setBackground(background);

        TextView value = new TextView(this);
        value.setText(text);
        value.setTextColor(0xFF191C1F);
        value.setTextSize(16);
        value.setLineSpacing(dp(3), 1f);
        value.setTextIsSelectable(false);
        card.addView(value, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));

        Button close = new Button(this);
        close.setText("×");
        close.setTextSize(22);
        close.setTextColor(0xFF505A63);
        close.setBackgroundColor(Color.TRANSPARENT);
        close.setContentDescription("关闭翻译");
        close.setPadding(0, 0, 0, 0);
        close.setOnClickListener(v -> removeResultOverlay());
        FrameLayout.LayoutParams closeParams = new FrameLayout.LayoutParams(dp(42), dp(42), Gravity.TOP | Gravity.END);
        closeParams.setMargins(0, -dp(8), -dp(12), 0);
        card.addView(close, closeParams);

        android.util.DisplayMetrics metrics = new android.util.DisplayMetrics();
        windowManager.getDefaultDisplay().getRealMetrics(metrics);
        int width = Math.min(metrics.widthPixels - dp(24), Math.max(dp(220), anchor.width()));
        WindowManager.LayoutParams params = overlayParams(width, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN);
        params.gravity = Gravity.TOP | Gravity.START;
        params.x = Math.max(dp(12), Math.min(anchor.left, metrics.widthPixels - width - dp(12)));
        params.y = Math.max(dp(24), Math.min(anchor.top, metrics.heightPixels - dp(160)));
        try {
            resultOverlay = card;
            windowManager.addView(card, params);
        } catch (SecurityException ignored) {
            resultOverlay = null;
        }
        if (bubble != null) bubble.setVisibility(View.VISIBLE);
    }

    private void showToastLike(String message) {
        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_SHORT).show();
    }

    private WindowManager.LayoutParams overlayParams(int width, int height, int flags) {
        return new WindowManager.LayoutParams(width, height,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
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

    @Override public void onDestroy() {
        running = false;
        captureRequested.set(false);
        removeSelectionOverlay();
        removeResultOverlay();
        if (bubble != null) {
            if (bubble.isAttachedToWindow()) windowManager.removeView(bubble);
            bubble = null;
        }
        if (virtualDisplay != null) virtualDisplay.release();
        if (imageReader != null) imageReader.close();
        if (projection != null) projection.stop();
        latinRecognizer.close();
        chineseRecognizer.close();
        languageIdentifier.close();
        captureThread.quitSafely();
        broadcastState();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) {
        return null;
    }

    private static final class CaptureBubbleView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Runnable click;
        private final int touchSlop;
        private WindowManager manager;
        private WindowManager.LayoutParams params;
        private float downRawX;
        private float downRawY;
        private int downX;
        private int downY;
        private boolean moved;

        CaptureBubbleView(Context context, Runnable click) {
            super(context);
            this.click = click;
            touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
            setContentDescription("截屏翻译");
            setClickable(true);
            setElevation(12 * getResources().getDisplayMetrics().density);
        }

        void attach(WindowManager manager, WindowManager.LayoutParams params) {
            this.manager = manager;
            this.params = params;
        }

        @Override protected void onDraw(Canvas canvas) {
            float d = getResources().getDisplayMetrics().density;
            paint.setColor(0xFF494FDF);
            paint.setStyle(Paint.Style.FILL);
            canvas.drawCircle(getWidth() / 2f, getHeight() / 2f, Math.min(getWidth(), getHeight()) / 2f - d, paint);
            paint.setColor(Color.WHITE);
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
                    return true;
                case MotionEvent.ACTION_MOVE:
                    int dx = Math.round(event.getRawX() - downRawX);
                    int dy = Math.round(event.getRawY() - downRawY);
                    if (Math.abs(dx) > touchSlop || Math.abs(dy) > touchSlop) moved = true;
                    params.x = downX + dx;
                    params.y = downY + dy;
                    manager.updateViewLayout(this, params);
                    return true;
                case MotionEvent.ACTION_UP:
                    if (!moved) {
                        performClick();
                        click.run();
                    }
                    return true;
                default:
                    return super.onTouchEvent(event);
            }
        }

        @Override public boolean performClick() {
            super.performClick();
            return true;
        }
    }

    private static final class SelectionView extends View {
        interface Callback {
            void onSelected(Rect bitmapRect, Rect screenRect);
            void onCancel();
        }

        private final Bitmap screenshot;
        private final Callback callback;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF selection = new RectF();
        private final Rect destination = new Rect();
        private float startX;
        private float startY;
        private boolean drawing;

        SelectionView(Context context, Bitmap screenshot, Callback callback) {
            super(context);
            this.screenshot = screenshot;
            this.callback = callback;
            setContentDescription("拖动框选要翻译的文字，右上角取消");
            setClickable(true);
        }

        @Override protected void onDraw(Canvas canvas) {
            float sx = getWidth() / (float) screenshot.getWidth();
            float sy = getHeight() / (float) screenshot.getHeight();
            destination.set(0, 0, getWidth(), getHeight());
            canvas.drawBitmap(screenshot, null, destination, paint);
            paint.setColor(0x99000000);
            paint.setStyle(Paint.Style.FILL);
            canvas.drawRect(0, 0, getWidth(), getHeight(), paint);
            if (!selection.isEmpty()) {
                canvas.save();
                canvas.clipRect(selection);
                canvas.drawBitmap(screenshot, null, destination, paint);
                canvas.restore();
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(dp(3));
                paint.setColor(0xFF494FDF);
                canvas.drawRoundRect(selection, dp(12), dp(12), paint);
            }
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Color.WHITE);
            paint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
            paint.setTextSize(dp(16));
            paint.setTextAlign(Paint.Align.CENTER);
            canvas.drawText(drawing ? "松手开始翻译" : "拖动框选文字", getWidth() / 2f, dp(54), paint);
            paint.setColor(0xCC16181A);
            canvas.drawRoundRect(getWidth() - dp(84), dp(20), getWidth() - dp(12), dp(64), dp(22), dp(22), paint);
            paint.setColor(Color.WHITE);
            paint.setTextSize(dp(14));
            canvas.drawText("取消", getWidth() - dp(48), dp(48), paint);
            paint.setTextAlign(Paint.Align.LEFT);
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            float x = event.getX();
            float y = event.getY();
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (x >= getWidth() - dp(96) && y <= dp(78)) {
                        performClick();
                        callback.onCancel();
                        return true;
                    }
                    startX = x;
                    startY = y;
                    drawing = true;
                    selection.set(x, y, x, y);
                    invalidate();
                    return true;
                case MotionEvent.ACTION_MOVE:
                    selection.set(Math.min(startX, x), Math.min(startY, y),
                            Math.max(startX, x), Math.max(startY, y));
                    invalidate();
                    return true;
                case MotionEvent.ACTION_UP:
                    drawing = false;
                    selection.set(Math.min(startX, x), Math.min(startY, y),
                            Math.max(startX, x), Math.max(startY, y));
                    if (selection.width() < dp(32) || selection.height() < dp(24)) {
                        selection.setEmpty();
                        invalidate();
                        return true;
                    }
                    float scaleX = screenshot.getWidth() / (float) getWidth();
                    float scaleY = screenshot.getHeight() / (float) getHeight();
                    Rect bitmapRect = new Rect(
                            clamp(Math.round(selection.left * scaleX), 0, screenshot.getWidth() - 1),
                            clamp(Math.round(selection.top * scaleY), 0, screenshot.getHeight() - 1),
                            clamp(Math.round(selection.right * scaleX), 1, screenshot.getWidth()),
                            clamp(Math.round(selection.bottom * scaleY), 1, screenshot.getHeight()));
                    Rect screenRect = new Rect(Math.round(selection.left), Math.round(selection.top),
                            Math.round(selection.right), Math.round(selection.bottom));
                    callback.onSelected(bitmapRect, screenRect);
                    return true;
                default:
                    return true;
            }
        }

        @Override public boolean performClick() {
            super.performClick();
            return true;
        }

        private int dp(int value) {
            return Math.round(value * getResources().getDisplayMetrics().density);
        }

        private static int clamp(int value, int min, int max) {
            return Math.max(min, Math.min(value, max));
        }
    }
}
