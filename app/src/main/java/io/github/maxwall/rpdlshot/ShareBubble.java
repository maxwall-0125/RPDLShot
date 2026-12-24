package io.github.maxwall.rpdlshot;

import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Size;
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
 * code-20261224-03：分享气泡同时支持截图与录屏成片，录屏合成结束后复用同一位置与尺寸的气泡。
 *
 * 截图 / 录屏成功后的角落分享气泡：
 *  - 左下角弹出本次截图或录屏缩略图 + 「分享」按钮；
 *  - 不点击则 3 秒后自动消失；
 *  - 点分享按钮走系统分享面板（ACTION_SEND），截图按 image/png、录屏按 video/mp4 分享。
 * 气泡为短时 overlay 窗口，不随 Activity 退后台消失，游戏内截图/录屏也能看到。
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
    private static String shareMime = "image/png";
    private static boolean shareIsVideo = false;
    private static final Runnable dismissTask = ShareBubble::dismiss;

    private ShareBubble() {
    }

    /** 在左下角弹出分享气泡（截图和录屏共用同一布局与位置）；uri 为 null 时不显示。 */
    public static void show(Context ctx, Uri uri) {
        if (uri == null) return;
        final Context app = ctx.getApplicationContext();
        shareUri = uri;
        String mime = null;
        try {
            mime = app.getContentResolver().getType(uri);
        } catch (Throwable ignored) {
        }
        shareIsVideo = mime != null && mime.startsWith("video/");
        shareMime = shareIsVideo ? (mime != null ? mime : "video/mp4") : "image/png";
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

        loadThumb(app, uri, shareIsVideo);
        handler.postDelayed(dismissTask, AUTO_DISMISS_MS);
    }

    /** 后台降采样解码缩略图（视频则取封面帧），主线程回填，避免阻塞。 */
    private static void loadThumb(Context app, Uri uri, boolean video) {
        final Uri requestedUri = uri;
        IO.execute(() -> {
            Bitmap bmp = video ? loadVideoThumb(app, requestedUri) : loadImageThumb(app, requestedUri);
            final Bitmap result = bmp;
            handler.post(() -> {
                if (thumb != null && result != null && requestedUri.equals(shareUri)) {
                    thumb.setImageBitmap(result);
                }
            });
        });
    }

    private static Bitmap loadImageThumb(Context app, Uri uri) {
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
        return bmp;
    }

    /** code-20261224-03：录屏成片缩略图，优先用系统缩略图，失败则取第 1 秒帧。 */
    private static Bitmap loadVideoThumb(Context app, Uri uri) {
        try {
            Bitmap bmp = app.getContentResolver().loadThumbnail(
                    uri, new Size(THUMB_TARGET_PX, THUMB_TARGET_PX), null);
            if (bmp != null) return bmp;
        } catch (Throwable ignored) {
        }
        MediaMetadataRetriever mmr = new MediaMetadataRetriever();
        try {
            mmr.setDataSource(app, uri);
            Bitmap bmp = mmr.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
            if (bmp == null) bmp = mmr.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
            return bmp;
        } catch (Throwable ignored) {
            return null;
        } finally {
            try {
                mmr.release();
            } catch (Throwable ignored) {
            }
        }
    }

    private static void launchShare(Context app) {
        if (shareUri == null) return;
        try {
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType(shareMime != null ? shareMime : "image/png");
            send.putExtra(Intent.EXTRA_STREAM, shareUri);
            send.setClipData(ClipData.newUri(app.getContentResolver(), "RPDLShot", shareUri));
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            Intent chooser = Intent.createChooser(send,
                    app.getString(shareIsVideo ? R.string.share_video_title : R.string.share_title));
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
