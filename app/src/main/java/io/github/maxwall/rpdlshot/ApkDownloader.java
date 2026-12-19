package io.github.maxwall.rpdlshot;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 更新 APK 下载器：下载到应用 cache 私有目录，进度回调，完成后做大小 / MD5 校验。
 * 校验失败会删除临时文件并回调错误。
 */
public final class ApkDownloader {

    private static final String TAG = "RPDLShot";
    private static final String SUBDIR = "update";
    private static final String APK_NAME = "RPDLShot-update.apk";
    private static final int CONNECT_TIMEOUT = 10_000;
    private static final int READ_TIMEOUT = 20_000;

    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    public interface Callback {
        void onProgress(long downloaded, long total);

        void onSuccess(File apk);

        void onError(String message);

        /** 用户主动取消下载（已清理临时文件，不安装）。 */
        default void onCanceled() {
        }
    }

    /** 可取消的下载任务句柄；cancel() 由主线程调用，工作线程轮询标志位退出。 */
    public static final class Task {
        private volatile boolean cancelled = false;

        public void cancel() {
            cancelled = true;
        }

        boolean isCancelled() {
            return cancelled;
        }
    }

    private static final class CanceledException extends Exception {
    }

    private ApkDownloader() {
    }

    /** 下载到 cache 私有目录。info 提供下载地址、期望大小、可选 MD5。返回可取消句柄。 */
    public static Task download(Context ctx, UpdateInfo info, Callback cb) {
        final Context app = ctx.getApplicationContext();
        final Task task = new Task();
        WORKER.execute(() -> {
            File apk = null;
            try {
                // 优先外部私有目录：Shizuku shell 身份可读，便于静默安装；取不到则回退内部 cache。
                File base = app.getExternalCacheDir();
                if (base == null) base = app.getCacheDir();
                File dir = new File(base, SUBDIR);
                if (!dir.exists()) dir.mkdirs();
                apk = new File(dir, APK_NAME);
                if (apk.exists()) apk.delete();

                HttpURLConnection conn = null;
                try {
                    conn = (HttpURLConnection) new URL(info.apkUrl).openConnection();
                    conn.setRequestMethod("GET");
                    conn.setConnectTimeout(CONNECT_TIMEOUT);
                    conn.setReadTimeout(READ_TIMEOUT);
                    conn.setRequestProperty("User-Agent", "RPDLShot-update-downloader");
                    int code = conn.getResponseCode();
                    if (code < 200 || code >= 300) throw new IllegalStateException("HTTP " + code);
                    long total = conn.getContentLength();
                    if (info.apkSize > 0) total = info.apkSize;

                    try (InputStream in = conn.getInputStream();
                         FileOutputStream out = new FileOutputStream(apk)) {
                        byte[] buf = new byte[32_768];
                        long downloaded = 0;
                        int n;
                        while ((n = in.read(buf)) != -1) {
                            if (task.isCancelled()) throw new CanceledException();
                            out.write(buf, 0, n);
                            downloaded += n;
                            final long d = downloaded;
                            final long t = total;
                            MAIN.post(() -> safe(cb, () -> cb.onProgress(d, t)));
                        }
                    }
                } finally {
                    if (conn != null) conn.disconnect();
                }

                // 大小校验
                if (info.apkSize > 0 && apk.length() != info.apkSize) {
                    throw new IllegalStateException("size mismatch: " + apk.length()
                            + " != " + info.apkSize);
                }
                // MD5 校验（可选）
                if (info.apkMd5 != null && !info.apkMd5.isEmpty()) {
                    String md5 = md5(apk);
                    if (!info.apkMd5.equalsIgnoreCase(md5)) {
                        throw new IllegalStateException("md5 mismatch");
                    }
                }

                final File result = apk;
                MAIN.post(() -> safe(cb, () -> cb.onSuccess(result)));
            } catch (CanceledException e) {
                if (apk != null && apk.exists()) apk.delete();
                MAIN.post(() -> safe(cb, cb::onCanceled));
            } catch (Exception e) {
                Log.w(TAG, "apk download failed", e);
                if (apk != null && apk.exists()) apk.delete();
                MAIN.post(() -> safe(cb, () -> cb.onError(app.getString(R.string.update_download_failed))));
            }
        });
        return task;
    }

    private static void safe(Callback cb, Runnable r) {
        if (cb != null) r.run();
    }

    private static String md5(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("MD5");
        try (InputStream in = new java.io.FileInputStream(f)) {
            byte[] buf = new byte[32_768];
            int n;
            while ((n = in.read(buf)) != -1) md.update(buf, 0, n);
        }
        byte[] d = md.digest();
        StringBuilder sb = new StringBuilder();
        for (byte b : d) sb.append(String.format("%02x", b));
        return sb.toString();
    }
}
