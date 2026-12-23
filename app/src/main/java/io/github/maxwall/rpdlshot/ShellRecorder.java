package io.github.maxwall.rpdlshot;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.util.Log;

import java.io.IOException;

/**
 * 带壳上下屏录屏核心（code-20261223-32：主屏硬录 + 副屏低频截帧 + 停止后合成）。
 *
 * 录屏阶段：本机实测两路 screenrecord 同时跑会串屏（先启动的一路被另一块屏覆盖），
 *   因此主屏继续用系统原生 screenrecord 硬件录制（1920×1080）；副屏改用 shell 侧
 *   循环 screencap -p -d 保存 PNG 序列（8fps，约 50ms/帧），避免占用第二路录屏编码器，
 *   也避免两路 screenrecord 互相污染。
 * 停止阶段：把副屏 PNG 序列按时间戳编码成 1280×960 10fps 的 sub.mp4，与主屏时间轴对齐；
 *   再交给 DualScreenCompositor 解码两路原始视频、套当前外壳模板逐帧合成，输出 2576×3172 H.264 30fps MP4。
 * 无音轨，最长 5 分钟。
 */
final class ShellRecorder {

    private static final String TAG = "RPDLShot";

    /** 视频输出尺寸：2768×3408 超出本机 H.264 硬件编码上限（4096×2160 面积/块率），改用同比例最大安全规格 2576×3172。 */
    static final int OUT_W = 2576;
    static final int OUT_H = 3172;
    /** 原始主屏硬录码率（只影响 /data/local/tmp 临时 raw，不影响最终带壳文件）。 */
    private static final int BITRATE_MAIN = 12_000_000;
    /** 副屏截帧帧率：越低越不影响游戏帧率；保存时按 10fps 时间轴编码并保持画面。 */
    private static final int SUB_CAPTURE_FPS = 8;
    /** screenrecord 自身保护上限；应用在 5 分钟时主动停止。 */
    private static final int RECORD_TIME_LIMIT_SEC = 305;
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
    private volatile boolean saving = false;
    private volatile int progress = 0;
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

    /** 请求停止：录制中会唤醒计时循环进入合成；合成中不再响应。 */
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

    boolean isSaving() {
        return saving;
    }

    int getProgress() {
        return progress;
    }

    private void run() {
        boolean ok = false;
        String message = "";
        boolean hitLimit = false;
        ICapture svc = null;
        ParcelFileDescriptor mainPfd = null;
        ParcelFileDescriptor subPfd = null;
        try {
            // 给主界面退到后台留时间，避免把本应用界面录进开头
            Thread.sleep(450);
            if (!running) {
                message = ctx.getString(R.string.recording_cancelled);
                return;
            }
            svc = CaptureController.acquireService(ctx);
            // code-20261223-32：先起副屏截帧（有预卷），再起主屏 screenrecord；两路不能同时跑 screenrecord
            int rSub = svc.startSubFrames(SUB_CAPTURE_FPS, RECORD_TIME_LIMIT_SEC);
            int rMain = svc.startScreenRecord(CaptureService.ROLE_MAIN,
                    BITRATE_MAIN, RECORD_TIME_LIMIT_SEC);
            if (rMain != 0 || rSub != 0) {
                throw new IOException("record start failed: main=" + rMain + " subFrames=" + rSub);
            }
            startElapsedMs = SystemClock.elapsedRealtime();
            if (listener != null) listener.onStarted();

            // 录制阶段：App 侧只轮询计时，不做任何逐帧处理
            while (running) {
                long elapsed = SystemClock.elapsedRealtime() - startElapsedMs;
                if (elapsed >= MAX_DURATION_MS) {
                    hitLimit = true;
                    break;
                }
                try {
                    Thread.sleep(80);
                } catch (InterruptedException ie) {
                    if (!running) break;
                }
            }

            // 进入保存/合成阶段
            saving = true;
            progress = 0;
            Thread.interrupted(); // 清除停止时可能残留的中断标记
            final ICapture fsvc = svc;
            final long stopAbs = SystemClock.elapsedRealtime();
            final long mainStartAbs = fsvc.getRecordStartElapsedMs(CaptureService.ROLE_MAIN);
            // 先停副屏截帧，再向主屏 screenrecord 发 SIGINT 等它写好 MP4
            try {
                fsvc.stopSubFrames();
            } catch (Throwable t) {
                Log.w(TAG, "stopSubFrames failed", t);
            }
            Thread stopMain = new Thread(() -> stopRecorder(fsvc, CaptureService.ROLE_MAIN), "rpdl-stop-main");
            stopMain.start();
            try {
                stopMain.join(8000);
            } catch (InterruptedException ie) {
                Thread.interrupted();
            }
            startElapsedMs = 0L;

            mainPfd = fsvc.openRecordFile(CaptureService.ROLE_MAIN);
            final long mainLen = mainPfd.getStatSize();
            if (mainLen <= 0) {
                throw new IOException("main recording empty: " + mainLen);
            }
            long mainDurUs = probeDurationUs(mainPfd);
            // code-20261223-33：probe 用的 dup 与原 fd 共享文件偏移，可能把读指针带到文件尾；
            // 合成前重新打开一份主屏文件描述符，确保解码器从文件头读取。
            closeQuietly(mainPfd);
            mainPfd = fsvc.openRecordFile(CaptureService.ROLE_MAIN);
            long mainDurMs = mainDurUs > 0 ? mainDurUs / 1000 : 0;
            if (mainDurMs <= 0) {
                // 兜底：个别封装未写 duration 时按墙钟减去固定启动开销估计
                mainDurMs = Math.max(1000, stopAbs - mainStartAbs - 350);
            }
            long wallMainMs = Math.max(0, stopAbs - mainStartAbs);
            long delayMs = Math.max(0, Math.min(1500, wallMainMs - mainDurMs));
            int subRc = fsvc.buildSubVideo(delayMs, (int) Math.min(Integer.MAX_VALUE, mainDurMs));
            if (subRc != 0) {
                throw new IOException("sub video build failed: " + subRc);
            }
            subPfd = fsvc.openRecordFile(CaptureService.ROLE_SUB);
            final long subLen = subPfd.getStatSize();
            if (subLen <= 0) {
                throw new IOException("sub recording empty: " + subLen);
            }
            DualScreenCompositor compositor = new DualScreenCompositor(
                    ctx, color, mainPfd, subPfd, outputPfd.getFileDescriptor(),
                    pct -> progress = pct);
            boolean composed = compositor.compose();
            if (composed) {
                ok = true;
                message = ctx.getString(hitLimit
                        ? R.string.recording_saved_limit : R.string.recording_saved, fileName);
            } else {
                message = ctx.getString(R.string.recording_failed);
            }
        } catch (InterruptedException ie) {
            Thread.interrupted();
            message = ctx.getString(R.string.recording_cancelled);
        } catch (Throwable t) {
            Log.e(TAG, "recording failed", t);
            String detail = t.getMessage();
            message = ctx.getString(R.string.recording_failed)
                    + (detail == null || detail.isEmpty() ? "" : "：" + detail);
        } finally {
            closeQuietly(mainPfd);
            closeQuietly(subPfd);
            if (svc != null) {
                try {
                    svc.deleteRecordFiles();
                } catch (Throwable ignored) {
                }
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

    /** 读取主屏原始 MP4 的视频时长（微秒）；失败返回 -1。使用 dup 的文件描述符，不影响后续合成读取。 */
    private static long probeDurationUs(ParcelFileDescriptor pfd) {
        ParcelFileDescriptor dup = null;
        MediaExtractor ex = new MediaExtractor();
        try {
            dup = ParcelFileDescriptor.dup(pfd.getFileDescriptor());
            ex.setDataSource(dup.getFileDescriptor());
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("video/")) {
                    if (f.containsKey(MediaFormat.KEY_DURATION)) {
                        return f.getLong(MediaFormat.KEY_DURATION);
                    }
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "probeDurationUs failed", t);
        } finally {
            try {
                ex.release();
            } catch (Throwable ignored) {
            }
            if (dup != null) {
                try {
                    dup.close();
                } catch (Throwable ignored) {
                }
            }
        }
        return -1L;
    }

    private static void stopRecorder(ICapture svc, int role) {
        try {
            int code = svc.stopScreenRecord(role);
            Log.i(TAG, "stop screenrecord role=" + role + " code=" + code);
        } catch (Throwable t) {
            Log.w(TAG, "stop screenrecord failed role=" + role, t);
        }
    }

    private static void closeQuietly(ParcelFileDescriptor pfd) {
        if (pfd != null) {
            try {
                pfd.close();
            } catch (Throwable ignored) {
            }
        }
    }
}