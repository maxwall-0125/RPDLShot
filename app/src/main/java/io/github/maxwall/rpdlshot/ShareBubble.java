package io.github.maxwall.rpdlshot;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.InputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 截图成功后的角落分享气泡：
 *  - 左下角弹出本次截图缩略图 + 「分享」按钮；
 *  - 不点击则 3 秒后自动消失；
 *  - 点分享按钮走系统分享面板（ACTION_SEND）。
 * 气泡为短时 overlay 窗口，不随 Activity 退后台消失，游戏内截图也能看到。
 */
public final class ShareBubble {

    private static final long AUTO_DISMISS_MS = 3000;
    private static final int THUMB_DP = 72;
    private static final int THUMB_TARGET_PX = 144;

    private static final int CARD_BG = 0xFFFFFFFF;
    private static final int CARD_STROKE = 0xFFE3E7EE;
    private static final int ACCENT = 0xFF1F9E8C;
    private static final int ACCENT_BG = 0x1A1F9E8C;

    private static WindowManager wm;
    private static View bubble;
    private static ImageView thumb;
    private static final Handler handler = new Handler(Looper.getMainLooper());
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private static Uri shareUri;
    private static final Runnable dismissTask = ShareBubble::dismiss;

    private ShareBubble() {
    }

    /** 在左下角弹出分享气泡；uri 为 null 时不显示。 */
    public static void show(Context ctx, Uri uri) {
        if (uri == null) return;
        final Context app = ctx.getApplicationContext();
        shareUri = uri;
        handler.removeCallbacks(dismissTask);
        dismiss();

        wm = (WindowManager) app.getSystemService(Context.WINDOW_SERVICE);

        LinearLayout box = new LinearLayout(app);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable card = new GradientDrawable();
        card.setShape(GradientDrawable.RECTANGLE);
        card.setColor(CARD_BG);
        card.setCornerRadius(dp(app, 14));
        card.setStroke(dp(app, 1), CARD_STROKE);
        box.setBackground(card);
        int pad = dp(app, 10);
        box.setPadding(pad, pad, pad, pad);

        thumb = new ImageView(app);
        int thumbSize = dp(app, THUMB_DP);
        LinearLayout.LayoutParams thumbLp = new LinearLayout.LayoutParams(thumbSize, thumbSize);
        thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
        GradientDrawable thumbBg = new GradientDrawable();
        thumbBg.setShape(GradientDrawable.RECTANGLE);
        thumbBg.setCornerRadius(dp(app, 10));
        thumbBg.setColor(0xFFF1F3F7);
        thumb.setBackground(thumbBg);
        box.addView(thumb, thumbLp);

        TextView shareBtn = new TextView(app);
        shareBtn.setText(R.string.share);
        shareBtn.setTextColor(ACCENT);
        shareBtn.setTextSize(15);
        shareBtn.setGravity(Gravity.CENTER);
        GradientDrawable btnBg = new GradientDrawable();
        btnBg.setShape(GradientDrawable.RECTANGLE);
        btnBg.setColor(ACCENT_BG);
        btnBg.setCornerRadius(dp(app, 10));
        shareBtn.setBackground(btnBg);
        int btnPadH = dp(app, 14);
        int btnPadV = dp(app, 10);
        shareBtn.setPadding(btnPadH, btnPadV, btnPadH, btnPadV);
        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        btnLp.leftMargin = dp(app, 10);
        box.addView(shareBtn, btnLp);

        shareBtn.setOnClickListener(v -> {
            dismiss();
            launchShare(app);
        });

        WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.BOTTOM | Gravity.START;
        params.x = dp(app, 16);
        params.y = dp(app, 16);

        try {
            wm.addView(box, params);
            bubble = box;
        } catch (Exception e) {
            bubble = null;
            return;
        }

        loadThumb(app, uri);
        handler.postDelayed(dismissTask, AUTO_DISMISS_MS);
    }

    /** 后台降采样解码缩略图，主线程回填，避免阻塞。 */
    private static void loadThumb(Context app, Uri uri) {
        IO.execute(() -> {
            Bitmap bmp = null;
            try (InputStream in = app.getContentResolver().openInputStream(uri)) {
                if (in != null) {
                    BitmapFactory.Options opts = new BitmapFactory.Options();
                    opts.inJustDecodeBounds = true;
                    BitmapFactory.decodeStream(in, null, opts);
                    in.close();
                    int sample = 1;
                    int max = Math.max(opts.outWidth, opts.outHeight);
                    while (max / sample > THUMB_TARGET_PX) sample *= 2;
                    try (InputStream in2 = app.getContentResolver().openInputStream(uri)) {
                        BitmapFactory.Options o2 = new BitmapFactory.Options();
                        o2.inSampleSize = sample;
                        bmp = BitmapFactory.decodeStream(in2, null, o2);
                    }
                }
            } catch (Throwable ignored) {
            }
            final Bitmap result = bmp;
            handler.post(() -> {
                if (thumb != null && result != null) thumb.setImageBitmap(result);
            });
        });
    }

    private static void launchShare(Context app) {
        if (shareUri == null) return;
        try {
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("image/png");
            send.putExtra(Intent.EXTRA_STREAM, shareUri);
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            Intent chooser = Intent.createChooser(send, app.getString(R.string.share_title));
            chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            app.startActivity(chooser);
        } catch (Exception e) {
            Toast.makeText(app, R.string.share_failed, Toast.LENGTH_SHORT).show();
        }
    }

    /** 移除气泡并清理定时任务。 */
    public static void dismiss() {
        handler.removeCallbacks(dismissTask);
        if (wm != null && bubble != null) {
            try {
                wm.removeView(bubble);
            } catch (Exception ignored) {
            }
        }
        bubble = null;
        thumb = null;
    }

    private static int dp(Context ctx, float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                ctx.getResources().getDisplayMetrics()));
    }
}
