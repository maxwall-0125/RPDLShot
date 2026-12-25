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
 * 带壳上下屏录屏核心（code-20261223-38：主屏 screenrecord + 副屏镜像虚拟屏硬件编码 + 停止后合成）。
 *
 * 录屏阶段：本机实测两路 screenrecord 同时跑会串屏（先启动的一路被另一块屏覆盖），
 *   因此主屏继续用系统原生 screenrecord 硬件录制（1920×1080）；副屏改用 shell 侧
 *   多路并行 screencap raw -d 截帧（单路约 0.24s/帧，6 路并行约 15fps），raw 临时帧
 *   写内存盘 /tmp 后由后台线程立即转 JPEG 落盘，避免 5 分钟录制占满存储。
 * 停止阶段：把副屏 JPEG 序列按真实时间戳编码成 1280×960 30fps 的 sub.mp4，与主屏时间轴对齐；
 *   再交给 DualScreenCompositor 解码两路原始视频、套当前外壳模板逐帧合成，输出低清低码率 H.264 30fps MP4（code-35）。
 * 无音轨，最长 5 分钟。
 */
final class ShellRecorder {

    private static final String TAG = "RPDLShot";

    /** code-20261223-35：回退最初的 1384×1704 低清规格，优先保证掌机端流畅播放与快速合成。 */
    static final int OUT_W = 1384;
    static final int OUT_H = 1704;
    static final int OUT_BITRATE = 6_000_000;
    /** code-20261224-12：高分辨率成片改为设备硬件编码器可支持的同比例上限 2160×2660（30fps），
     *  合成时旋转编码为 2660×2160 并写旋转信息；只增加停止后的合成耗时，录制规格不变。 */
    static final int HIGH_OUT_W = 2160;
    static final int HIGH_OUT_H = 2660;
    static final int HIGH_OUT_BITRATE = 16_000_000;
    /** 原始主屏硬录码率（只影响 /data/local/tmp 临时 raw，不影响最终带壳文件）。 */
    private static final int BITRATE_MAIN = 12_000_000;
    /** code-20261223-36：副屏并发 raw 截帧路数；6 路实测约 15fps，兼顾流畅度与游戏性能。 */
    private static final int SUB_CAPTURE_WORKERS = 6;
    /** screenrecord 自身保护上限；应用在 5 分钟时主动停止。 */
    private static final int RECORD_TIME_LIMIT_SEC = 305;
    static final long MAX_DURATION_MS = 5 * 60 * 1000L;
    /** code-20261224-09：方案 A 单路双屏镜像虚拟屏（与厂商系统录屏一致，1920×2040），16Mbps 原始硬录。 */
    private static final boolean USE_DUAL_MIRROR = true;
    private static final int DUAL_W = 1920;
    private static final int DUAL_H = 2040;
    private static final int DUAL_FPS = 30;
    private static final int BITRATE_DUAL_MIRROR = 16_000_000;
    private static final String DUAL_DISPLAY_NAME = "Recording Dual Display";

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
        ParcelFileDescriptor dualPfd = null;
        ParcelFileDescriptor dualAudioPfd = null;
        try {
            // 给主界面退到后台留时间，避免把本应用界面录进开头
            Thread.sleep(450);
            if (!running) {
                message = ctx.getString(R.string.recording_cancelled);
                return;
            }
            svc = CaptureController.acquireService(ctx);
            if (USE_DUAL_MIRROR) {
                // code-20261224-09：方案 A——由 Shizuku shell 身份的 CaptureService 创建 1920×2040 双屏镜像虚拟屏，
                // 开始录屏时只跑一路硬件编码，不再同时跑 screenrecord + 副屏镜像两路采集。
                int rc = svc.startDualMirror(DUAL_W, DUAL_H, DUAL_FPS, BITRATE_DUAL_MIRROR,
                        0, DUAL_DISPLAY_NAME);
                if (rc != 0) throw new IOException("dual mirror start failed: " + rc);
                startElapsedMs = SystemClock.elapsedRealtime();
                if (listener != null) listener.onStarted();
                while (running) {
                    if (SystemClock.elapsedRealtime() - startElapsedMs >= MAX_DURATION_MS) {
                        hitLimit = true;
                        break;
                    }
                    try {
                        Thread.sleep(80);
                    } catch (InterruptedException ie) {
                        if (!running) break;
                    }
                }
                saving = true;
                progress = 0;
                Thread.interrupted();
                startElapsedMs = 0L;
                int stopRc = svc.stopDualMirror();
                Log.i(TAG, "dual mirror stopped rc=" + stopRc);
                dualPfd = svc.openDualMirrorFile();
                if (dualPfd == null) throw new IOException("openDualMirrorFile returned null");
                long dualLen = dualPfd.getStatSize();
                if (dualLen <= 0) throw new IOException("dual recording empty: " + dualLen);
                long dualDurUs = probeDurationUs(dualPfd);
                Log.i(TAG, "plan A raw size=" + dualLen + " dur=" + (dualDurUs / 1000) + "ms");
                // probe 用的 dup 共享文件偏移，重新打开保证合成解码器从文件头读取。
                closeQuietly(dualPfd);
                dualPfd = svc.openDualMirrorFile();
                if (dualPfd == null) throw new IOException("openDualMirrorFile returned null");
                // code-20261225-01：系统内录 PCM（shell 侧 REMOTE_SUBMIX 采集）→ 合成时写入 AAC 音轨。
                long audioStartAbs = svc.getDualMirrorAudioStartWallMs();
                long videoFirstAbs = svc.getDualMirrorFirstFrameWallMs();
                long audioTrimUs = 0L;
                if (audioStartAbs > 0L && videoFirstAbs > audioStartAbs) {
                    audioTrimUs = (videoFirstAbs - audioStartAbs) * 1000L;
                }
                try {
                    dualAudioPfd = svc.openDualMirrorAudioFile();
                } catch (Throwable t) {
                    Log.w(TAG, "openDualMirrorAudioFile failed", t);
                    dualAudioPfd = null;
                }
                long audioLen = dualAudioPfd != null ? dualAudioPfd.getStatSize() : 0L;
                if (audioLen <= 0L) {
                    closeQuietly(dualAudioPfd);
                    dualAudioPfd = null;
                }
                Log.i(TAG, "plan A audio size=" + audioLen + " startAbs=" + audioStartAbs
                        + " videoFirstAbs=" + videoFirstAbs
                        + " trimUs=" + audioTrimUs);
                final boolean highRes = CaptureController.isRecordHighRes(ctx);
                final int outW = highRes ? HIGH_OUT_W : OUT_W;
                final int outH = highRes ? HIGH_OUT_H : OUT_H;
                final int outBitrate = highRes ? HIGH_OUT_BITRATE : OUT_BITRATE;
                Log.i(TAG, "compose spec " + outW + "x" + outH + " bitrate=" + outBitrate
                        + " highRes=" + highRes);
                DualScreenCompositor compositor = new DualScreenCompositor(
                        ctx, color, dualPfd, dualAudioPfd, audioTrimUs,
                        outputPfd.getFileDescriptor(), pct -> progress = pct,
                        outW, outH, outBitrate);
                boolean composed = compositor.compose();
                if (composed) {
                    ok = true;
                    message = ctx.getString(hitLimit
                            ? R.string.recording_saved_limit : R.string.recording_saved, fileName);
                } else {
                    message = ctx.getString(R.string.recording_failed);
                }
                return;
            }
            // code-20261223-32/36：先起副屏镜像，再起主屏 screenrecord；两路不能同时跑 screenrecord
            int rSub = svc.startSubFrames(SUB_CAPTURE_WORKERS, RECORD_TIME_LIMIT_SEC);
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
            final long subStartAbs = fsvc.getRecordStartElapsedMs(CaptureService.ROLE_SUB);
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
            // code-20261223-38：副屏已直接镜像硬录，按主/副屏首帧墙钟差裁剪副屏开头，保证上下屏同步。
            long subTrimMs = Math.max(0L, Math.min(mainDurMs,
                    mainStartAbs + delayMs - subStartAbs));
            long subTrimUs = subTrimMs * 1000L;
            Log.i(TAG, "record timing mainStart=" + mainStartAbs + " mainDelay=" + delayMs
                    + " mainDur=" + mainDurMs + " subStart=" + subStartAbs
                    + " subTrimMs=" + subTrimMs);
            subPfd = fsvc.openRecordFile(CaptureService.ROLE_SUB);
            final long subLen = subPfd.getStatSize();
            if (subLen <= 0) {
                throw new IOException("sub recording empty: " + subLen);
            }
            final boolean highRes = CaptureController.isRecordHighRes(ctx);
            final int outW = highRes ? HIGH_OUT_W : OUT_W;
            final int outH = highRes ? HIGH_OUT_H : OUT_H;
            final int outBitrate = highRes ? HIGH_OUT_BITRATE : OUT_BITRATE;
            Log.i(TAG, "compose spec " + outW + "x" + outH + " bitrate=" + outBitrate
                    + " highRes=" + highRes);
            DualScreenCompositor compositor = new DualScreenCompositor(
                    ctx, color, mainPfd, subPfd, outputPfd.getFileDescriptor(), subTrimUs,
                    pct -> progress = pct, outW, outH, outBitrate);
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
            closeQuietly(dualPfd);
            closeQuietly(dualAudioPfd);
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