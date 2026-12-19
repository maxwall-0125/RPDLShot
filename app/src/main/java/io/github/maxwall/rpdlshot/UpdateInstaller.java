package io.github.maxwall.rpdlshot;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;

import androidx.core.content.FileProvider;

import java.io.File;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import rikka.shizuku.Shizuku;

/**
 * 更新安装桥：优先经 Shizuku UserService（shell 身份）执行 {@code pm install -r} 静默覆盖安装；
 * Shizuku 不可用 / 安装失败时，回退到 FileProvider 唤起系统安装器由用户确认。
 */
public final class UpdateInstaller {

    private static final String TAG = "RPDLShot";
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final long BIND_TIMEOUT_SEC = 12;

    public interface Callback {
        /** Shizuku 静默安装成功（无需再弹系统安装页）。 */
        void onSilentSuccess();

        /** 静默不可用或失败，需要拉起系统安装器（APK 已就位）。 */
        void onFallbackToSystem(File apk);

        void onError(String message);
    }

    private UpdateInstaller() {
    }

    /** 入口：先尝试 Shizuku 静默安装，失败回退系统安装器。 */
    public static void install(Context ctx, File apk, Callback cb) {
        final Context app = ctx.getApplicationContext();
        boolean shizukuReady;
        try {
            shizukuReady = Shizuku.pingBinder()
                    && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            shizukuReady = false;
        }

        if (!shizukuReady) {
            MAIN.post(() -> safe(cb, () -> cb.onFallbackToSystem(apk)));
            return;
        }

        final CompletableFuture<ICapture> ready = new CompletableFuture<>();
        final ServiceConnection conn = new ServiceConnection() {
            @Override
            public void onServiceConnected(ComponentName name, IBinder binder) {
                ready.complete(ICapture.Stub.asInterface(binder));
            }

            @Override
            public void onServiceDisconnected(ComponentName name) {
                ready.completeExceptionally(new IllegalStateException("UserService disconnected"));
            }
        };

        final Shizuku.UserServiceArgs args = new Shizuku.UserServiceArgs(
                new ComponentName(app, CaptureService.class))
                .daemon(false)
                .processNameSuffix("capture")
                .version(1);

        WORKER.execute(() -> {
            int result = -1;
            try {
                Shizuku.bindUserService(args, conn);
                ICapture service = ready.get(BIND_TIMEOUT_SEC, TimeUnit.SECONDS);
                result = service.installApk(apk.getAbsolutePath());
            } catch (Exception e) {
                Log.w(TAG, "silent install failed", e);
                result = -1;
            } finally {
                try {
                    Shizuku.unbindUserService(args, conn, true);
                } catch (RuntimeException ignored) {
                }
            }

            final int code = result;
            MAIN.post(() -> {
                if (code == 0) {
                    safe(cb, () -> cb.onSilentSuccess());
                } else {
                    Log.w(TAG, "fallback to system installer, pm result=" + code);
                    safe(cb, () -> cb.onFallbackToSystem(apk));
                }
            });
        });
    }

    /** FileProvider 暴露 APK，唤起系统安装器（兜底路径）。 */
    public static void launchSystemInstaller(Context ctx, File apk) {
        try {
            Uri uri = FileProvider.getUriForFile(ctx,
                    ctx.getPackageName() + ".fileprovider", apk);
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(uri, "application/vnd.android.package-archive");
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            ctx.startActivity(intent);
        } catch (Exception e) {
            Log.e(TAG, "launch system installer failed", e);
            android.widget.Toast.makeText(ctx, R.string.update_install_failed,
                    android.widget.Toast.LENGTH_LONG).show();
        }
    }

    private static void safe(Callback cb, Runnable r) {
        if (cb != null) r.run();
    }
}
