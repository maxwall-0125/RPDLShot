package io.github.maxwall.rpdlshot;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.util.Log;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * 带壳上下屏录屏核心循环（code-20261223-28 第一版）。
 *
 * 每帧：并行经 Shizuku 抓主/副屏 raw 帧 → 复用 Bitmap 装入像素 → 合成到当前外壳模板（1384×1704）
 * → 交给 VideoEncoder 以 H.264 写入 MP4。无音轨，目标 12fps，最长 5 分钟。
 */
final class ShellRecorder {

    private static final String TAG = "RPDLShot";

    /** 视频输出尺寸：带壳底图 2768×3408 的 1/2，兼顾清晰度与掌机编码/合成性能。 */
    static final int OUT_W = 1384;
    static final int OUT_H = 1704;
    static final int TARGET_FPS = 12;
    static final int BITRATE = 6_000_000;
    static final long MAX_DURATION_MS = 5 * 60 * 1000L;

    interface Listener {
        void onStarted();

        void onFinished(boolean ok, String message, Uri uri, String fileName);
    }

    private final Context ctx;
    private final int color;
    private final Uri outputUri;
    private final ParcelFileDescriptor outputPfd;
    private final String fileName;
    private final Listener listener;

    private volatile boolean running = true;
    private volatile long startElapsedMs = 0L;
    private Thread thread;

    ShellRecorder(Context ctx, int color, Uri outputUri, ParcelFileDescriptor outputPfd,
                  String fileName, Listener listener) {
        this.ctx = ctx.getApplicationContext();
        this.color = color;
        this.outputUri = outputUri;
        this.outputPfd = outputPfd;
        this.fileName = fileName;
        this.listener = listener;
    }

    void start() {
        thread = new Thread(this::run, "rpdl-recorder");
        thread.start();
    }

    /** 请求停止：置位并打断等待/睡眠；当前帧处理完后收尾写入 MP4。 */
    void requestStop() {
        running = false;
        Thread t = thread;
        if (t != null) t.interrupt();
    }

    /** 从真正开始出帧起算的录制时长（毫秒）。 */
    long getElapsedMs() {
        long s = startElapsedMs;
        if (s <= 0L) return 0L;
        return Math.max(0L, SystemClock.elapsedRealtime() - s);
    }

    private void run() {
        boolean ok = false;
        String message = "";
        VideoEncoder encoder = null;
        FrameComposer.VideoRenderer renderer = null;
        Bitmap composite = null;
        Bitmap mainBmp = null;
        Bitmap subBmp = null;
        ExecutorService exec = null;
        int frames = 0;
        boolean hitLimit = false;
        try {
            // 给主界面留出退到后台的时间，避免把本应用界面录进开头
            Thread.sleep(350);
            if (!running) {
                message = ctx.getString(R.string.recording_cancelled);
                return;
            }
            ICapture svc = CaptureController.acquireService(ctx);
            renderer = FrameComposer.createVideoRenderer(ctx, color, OUT_W, OUT_H);
            if (renderer == null) {
                throw new IOException("frame template unavailable");
            }
            composite = Bitmap.createBitmap(OUT_W, OUT_H, Bitmap.Config.ARGB_8888);
            encoder = new VideoEncoder(OUT_W, OUT_H, TARGET_FPS, BITRATE,
                    outputPfd.getFileDescriptor());
            encoder.start();

            final ICapture fsvc = svc;
            final Bitmap[] mainHolder = new Bitmap[1];
            final Bitmap[] subHolder = new Bitmap[1];
            final ByteBuffer[] mainBuf = new ByteBuffer[1];
            final ByteBuffer[] subBuf = new ByteBuffer[1];
            exec = Executors.newFixedThreadPool(2);

            startElapsedMs = SystemClock.elapsedRealtime();
            final long startNs = SystemClock.elapsedRealtimeNanos();
            if (listener != null) listener.onStarted();

            int consecutiveFail = 0;
            long lastPtsNs = -1L;
            final long targetFrameNs = 1_000_000_000L / TARGET_FPS;

            while (running) {
                long elapsedMs = SystemClock.elapsedRealtime() - startElapsedMs;
                if (elapsedMs >= MAX_DURATION_MS) {
                    hitLimit = true;
                    break;
                }
                long iterStartNs = SystemClock.elapsedRealtimeNanos();
                Future<Bitmap> mainF = exec.submit(() -> {
                    Bitmap b = CaptureController.shotRaw(fsvc, CaptureService.ROLE_MAIN,
                            mainHolder[0], mainBuf);
                    mainHolder[0] = b;
                    return b;
                });
                Future<Bitmap> subF = exec.submit(() -> {
                    Bitmap b = CaptureController.shotRaw(fsvc, CaptureService.ROLE_SUB,
                            subHolder[0], subBuf);
                    subHolder[0] = b;
                    return b;
                });
                Bitmap m;
                Bitmap s;
                try {
                    m = mainF.get(6, TimeUnit.SECONDS);
                    s = subF.get(6, TimeUnit.SECONDS);
                } catch (InterruptedException ie) {
                    mainF.cancel(true);
                    subF.cancel(true);
                    break;
                } catch (Exception e) {
                    mainF.cancel(true);
                    subF.cancel(true);
                    consecutiveFail++;
                    Log.w(TAG, "record frame capture failed (" + consecutiveFail + ")", e);
                    if (consecutiveFail >= 5) {
                        throw new IOException("screen capture failed: " + e.getMessage(), e);
                    }
                    continue;
                }
                consecutiveFail = 0;
                mainBmp = m;
                subBmp = s;

                renderer.render(composite, mainBmp, subBmp);

                long ptsNs = SystemClock.elapsedRealtimeNanos() - startNs;
                if (ptsNs <= lastPtsNs) ptsNs = lastPtsNs + 1_000_000L;
                lastPtsNs = ptsNs;
                encoder.encodeFrame(composite, ptsNs);
                frames++;

                long spentNs = SystemClock.elapsedRealtimeNanos() - iterStartNs;
                if (spentNs < targetFrameNs) {
                    long sleepNs = targetFrameNs - spentNs;
                    try {
                        Thread.sleep(sleepNs / 1_000_000L, (int) (sleepNs % 1_000_000L));
                    } catch (InterruptedException ie) {
                        break;
                    }
                }
            }

            if (frames <= 0) {
                message = ctx.getString(R.string.recording_failed);
            } else {
                boolean finished = encoder.finish();
                encoder = null;
                if (finished) {
                    ok = true;
                    message = ctx.getString(hitLimit
                            ? R.string.recording_saved_limit : R.string.recording_saved, fileName);
                } else {
                    message = ctx.getString(R.string.recording_failed);
                }
            }
        } catch (InterruptedException ie) {
            message = ctx.getString(R.string.recording_cancelled);
        } catch (Throwable t) {
            Log.e(TAG, "recording failed", t);
            String detail = t.getMessage();
            message = ctx.getString(R.string.recording_failed)
                    + (detail == null || detail.isEmpty() ? "" : "：" + detail);
        } finally {
            if (encoder != null) {
                encoder.release();
            }
            if (exec != null) {
                exec.shutdownNow();
                try {
                    Thread.interrupted();
                    exec.awaitTermination(2, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                }
            }
            if (renderer != null) {
                renderer.recycle();
            }
            if (composite != null && !composite.isRecycled()) {
                composite.recycle();
            }
            if (mainBmp != null && !mainBmp.isRecycled()) {
                mainBmp.recycle();
            }
            if (subBmp != null && !subBmp.isRecycled()) {
                subBmp.recycle();
            }
            try {
                outputPfd.close();
            } catch (Throwable ignored) {
            }
            try {
                ContentResolver resolver = ctx.getContentResolver();
                if (ok) {
                    ContentValues values = new ContentValues();
                    values.put(MediaStore.Video.Media.IS_PENDING, 0);
                    resolver.update(outputUri, values, null, null);
                } else {
                    resolver.delete(outputUri, null, null);
                }
            } catch (Throwable t) {
                Log.w(TAG, "finalize recording MediaStore failed", t);
            }
            if (listener != null) {
                listener.onFinished(ok, message, ok ? outputUri : null, fileName);
            }
        }
    }
}