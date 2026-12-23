package io.github.maxwall.rpdlshot;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.util.Log;

import java.io.IOException;

/**
 * 带壳上下屏录屏核心（code-20261223-29：双屏硬录 + 停止后合成）。
 *
 * 录屏阶段：不再每次抓屏/合成/编码，只经 Shizuku 拉起两路系统原生 screenrecord
 *   （主屏 1920×1080、副屏 1280×960，各自硬编 30fps），App 进程只做计时，
 *   尽量不影响游戏帧率。
 * 停止阶段：向 screenrecord 发 SIGINT 等它们写好 MP4；再交给 DualScreenCompositor
 *   解码两路原始视频、套当前外壳模板逐帧合成，输出 2576×3172（本机硬件编码上限内、贴近 2768×3408 原画的同比例规格）H.264 30fps MP4。
 * 无音轨，最长 5 分钟。
 */
final class ShellRecorder {

    private static final String TAG = "RPDLShot";

    /** 视频输出尺寸：2768×3408 超出本机 H.264 硬件编码上限（4096×2160 面积/块率），改用同比例最大安全规格 2576×3172。 */
    static final int OUT_W = 2576;
    static final int OUT_H = 3172;
    /** 原始双屏硬录码率（只影响 /data/local/tmp 临时 raw，不影响最终带壳文件）。 */
    private static final int BITRATE_MAIN = 12_000_000;
    private static final int BITRATE_SUB = 8_000_000;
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
            int rMain = svc.startScreenRecord(CaptureService.ROLE_MAIN,
                    BITRATE_MAIN, RECORD_TIME_LIMIT_SEC);
            int rSub = svc.startScreenRecord(CaptureService.ROLE_SUB,
                    BITRATE_SUB, RECORD_TIME_LIMIT_SEC);
            if (rMain != 0 || rSub != 0) {
                throw new IOException("screenrecord start failed: main=" + rMain + " sub=" + rSub);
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
            // 两路并行发 SIGINT 并等退出，避免两路时长相差过大
            Thread stopMain = new Thread(() -> stopRecorder(fsvc, CaptureService.ROLE_MAIN), "rpdl-stop-main");
            Thread stopSub = new Thread(() -> stopRecorder(fsvc, CaptureService.ROLE_SUB), "rpdl-stop-sub");
            stopMain.start();
            stopSub.start();
            try {
                stopMain.join(8000);
                stopSub.join(8000);
            } catch (InterruptedException ie) {
                Thread.interrupted();
            }
            startElapsedMs = 0L;

            mainPfd = fsvc.openRecordFile(CaptureService.ROLE_MAIN);
            subPfd = fsvc.openRecordFile(CaptureService.ROLE_SUB);
            final long mainLen = mainPfd.getStatSize();
            final long subLen = subPfd.getStatSize();
            if (mainLen <= 0 || subLen <= 0) {
                throw new IOException("raw recording empty: main=" + mainLen + " sub=" + subLen);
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