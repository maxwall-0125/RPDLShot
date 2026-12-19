package io.github.maxwall.rpdlshot;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.ComponentName;
import android.content.ServiceConnection;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ColorSpace;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.util.Log;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import rikka.shizuku.Shizuku;

/**
 * 统一截图入口：MainActivity / 悬浮球 / 快捷磁贴都走这里。
 * 负责 Shizuku 权限检查、UserService 绑定、双屏并发截图、MediaStore 保存与提示音，
 * 以及双屏成功后的“带壳合成图”（_frame.png）生成。
 */
public final class CaptureController {

    public static final int MODE_BOTH = 0;
    public static final int MODE_MAIN = 1;
    public static final int MODE_SUB = 2;

    public static final String PREFS = "prefs";
    public static final String KEY_MODE = "mode";
    public static final String KEY_SOUND = "capture_sound";
    public static final String KEY_BALL = "ball_enabled";
    public static final String KEY_BALL_X = "ball_x";
    public static final String KEY_BALL_Y = "ball_y";
    public static final String KEY_FRAME = "frame_enabled";
    public static final String KEY_FRAME_ONLY = "frame_only";
    /** 外壳配色 index：0=灰彩(16Bit)，1=黑色，2=紫色(GC)，3=紫透(透明紫水晶)，4=蓝透(透明冰蓝水晶)（与 FrameComposer 资产顺序一致；旧版冰蓝/透紫已下线）。 */
    public static final String KEY_COLOR = "frame_color";
    /** 启动时是否自动检查更新（默认开启）。 */
    public static final String KEY_AUTO_UPDATE = "auto_update";

    public static final String SAVE_DIR = "Pictures/RPDLShot";
    private static final String TAG = "RPDLShot";

    private static final ExecutorService WORKERS = Executors.newFixedThreadPool(3);
    private static final AtomicBoolean BUSY = new AtomicBoolean(false);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    public interface Callback {
        void onDone(int savedCount, String message);

        void onError(String message);
    }

    private CaptureController() {
    }

    /** Shizuku 服务在运行且本应用已被授权。 */
    public static boolean isReady(Context ctx) {
        try {
            return Shizuku.pingBinder()
                    && Shizuku.checkSelfPermission() == android.content.pm.PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 供 Activity 注册授权结果监听。 */
    public static void addPermissionListener(Shizuku.OnRequestPermissionResultListener l) {
        Shizuku.addRequestPermissionResultListener(l);
    }

    public static void removePermissionListener(Shizuku.OnRequestPermissionResultListener l) {
        Shizuku.removeRequestPermissionResultListener(l);
    }

    public static void requestPermission(int code) {
        Shizuku.requestPermission(code);
    }

    public static int getMode(Context ctx) {
        return ctx.getSharedPreferences(PREFS, 0).getInt(KEY_MODE, MODE_BOTH);
    }

    /** 当前外壳配色 index（未设置或越界时回退 0=灰彩；旧版冰蓝/透紫已下线，读到也兜底为 0）。 */
    public static int getColor(Context ctx) {
        int c = ctx.getSharedPreferences(PREFS, 0).getInt(KEY_COLOR, 0);
        return (c >= 0 && c <= 4) ? c : 0;
    }

    /** 按当前设置里的模式截图。 */
    public static void capture(Context ctx, Callback cb) {
        capture(ctx, getMode(ctx), cb);
    }

    /** 按指定模式截图（0 双屏 / 1 仅主屏 / 2 仅副屏）。 */
    public static void capture(final Context context, final int mode, final Callback cb) {
        final Context ctx = context.getApplicationContext();
        if (!BUSY.compareAndSet(false, true)) {
            postError(cb, ctx.getString(R.string.busy));
            return;
        }
        if (!Shizuku.pingBinder()) {
            BUSY.set(false);
            postError(cb, ctx.getString(R.string.start));
            return;
        }
        if (Shizuku.checkSelfPermission() != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            BUSY.set(false);
            postError(cb, ctx.getString(R.string.permission));
            return;
        }

        final CompletableFuture<ICapture> ready = new CompletableFuture<>();
        final ServiceConnection conn = new ServiceConnection() {
            @Override
            public void onServiceConnected(ComponentName name, android.os.IBinder binder) {
                ready.complete(ICapture.Stub.asInterface(binder));
            }

            @Override
            public void onServiceDisconnected(ComponentName name) {
                ready.completeExceptionally(new IOException("UserService disconnected"));
            }
        };

        final Shizuku.UserServiceArgs args = new Shizuku.UserServiceArgs(
                        new ComponentName(ctx, CaptureService.class))
                .daemon(false)
                .processNameSuffix("capture")
                .version(1);

        WORKERS.execute(() -> {
            boolean success = false;
            int saved = 0;
            String resultMsg = null;
            try {
                Shizuku.bindUserService(args, conn);
                ICapture service = ready.get(12, TimeUnit.SECONDS);

                final String stamp = String.valueOf(System.currentTimeMillis());
                final Future<Bitmap> mainF =
                        mode == MODE_SUB ? null : WORKERS.submit(() -> shot(service, CaptureService.ROLE_MAIN));
                final Future<Bitmap> subF =
                        mode == MODE_MAIN ? null : WORKERS.submit(() -> shot(service, CaptureService.ROLE_SUB));

                // 两屏独立获取：任一屏失败/超时都不影响另一屏保存，避免“一屏失败、两屏全丢”
                Bitmap main = null;
                Bitmap sub = null;
                String mainErr = null;
                String subErr = null;
                if (mainF != null) {
                    try {
                        main = mainF.get(12, TimeUnit.SECONDS);
                    } catch (Exception e) {
                        mainErr = rootMessage(e);
                        Log.e(TAG, "main screen capture failed", e);
                    }
                }
                if (subF != null) {
                    try {
                        sub = subF.get(12, TimeUnit.SECONDS);
                    } catch (Exception e) {
                        subErr = rootMessage(e);
                        Log.e(TAG, "sub screen capture failed", e);
                    }
                }

                // 带壳合成与“仅保留带壳图”开关（在保存原图前读取，决定原图是否落盘）
                boolean frameEnabled = ctx.getSharedPreferences(PREFS, 0).getBoolean(KEY_FRAME, true);
                boolean frameOnly = ctx.getSharedPreferences(PREFS, 0).getBoolean(KEY_FRAME_ONLY, false);
                int frameColor = getColor(ctx);
                boolean bothScreensOk = main != null && sub != null;
                // 双屏都成功且开启“带壳合成”才尝试合成；在当前后台线程同步合成，避免占满固定 3 线程池。
                boolean frameAttempted = mode == MODE_BOTH && bothScreensOk && frameEnabled;
                // “仅保留带壳图”只在本次确实能合成 frame 时生效；否则回退为保存原图，避免一张都没有。
                boolean frameOnlyActive = frameOnly && frameAttempted;

                boolean frameSaved = false;
                if (frameAttempted) {
                    Bitmap frameBmp = null;
                    try {
                        frameBmp = FrameComposer.compose(ctx, main, sub, frameColor);
                        if (frameBmp != null) {
                            save(ctx, frameBmp, "RPDL_" + stamp + "_frame");
                            frameSaved = true;
                            saved++;
                        }
                    } catch (Throwable t) {
                        Log.e(TAG, "frame compose/save failed", t);
                    } finally {
                        if (frameBmp != null) {
                            try {
                                frameBmp.recycle();
                            } catch (Exception ignored) {
                            }
                        }
                    }
                }

                // 上下屏原图落盘：
                // 仅 frame 模式且 frame 成功 -> 跳过 _main/_sub（它们只用于内存合成，不写入相册）；
                // 其余情况（常规三张、frame 合成失败回退、缺屏、单屏、带壳关闭）-> 照常保存成功的原图。
                boolean skipOriginals = frameOnlyActive && frameSaved;
                if (!skipOriginals) {
                    if (main != null) {
                        save(ctx, main, "RPDL_" + stamp + "_main");
                        saved++;
                    }
                    if (sub != null) {
                        save(ctx, sub, "RPDL_" + stamp + "_sub");
                        saved++;
                    }
                }

                success = saved > 0;
                if (success && ctx.getSharedPreferences(PREFS, 0).getBoolean(KEY_SOUND, true)) {
                    playSuccess(ctx);
                }
                resultMsg = buildResultMessage(ctx, mode, saved, mainErr, subErr,
                        frameSaved, frameAttempted, frameOnlyActive && frameSaved);
            } catch (Exception e) {
                Log.e(TAG, "capture failed", e);
                resultMsg = ctx.getString(R.string.error);
            } finally {
                try {
                    Shizuku.unbindUserService(args, conn, true);
                } catch (RuntimeException e) {
                    Log.w(TAG, "unbind failed", e);
                }
                BUSY.set(false);
            }

            final int count = saved;
            final boolean ok = success;
            final String msg = resultMsg != null ? resultMsg : ctx.getString(R.string.error);
            MAIN.post(() -> {
                if (cb != null) {
                    if (ok) cb.onDone(count, msg);
                    else cb.onError(msg);
                }
            });
        });
    }

    /** 取异常链最底层的简短信息，便于在提示里说明是哪一屏、什么原因失败。 */
    private static String rootMessage(Throwable t) {
        Throwable c = t;
        while (c.getCause() != null && c.getCause() != c) {
            c = c.getCause();
        }
        String m = c.getMessage();
        return m == null || m.isEmpty() ? c.getClass().getSimpleName() : m;
    }

    /**
     * 按模式与各屏成功情况生成结果提示：双屏全成（含/不含带壳图）/ 仅一屏成功（指明失败屏）/ 单屏模式。
     *
     * @param frameSaved      带壳合成图是否确实保存成功
     * @param frameAttempted  本次是否尝试了带壳合成（双屏都成功且开关开启）
     */
    private static String buildResultMessage(Context ctx, int mode, int saved,
                                             String mainErr, String subErr,
                                             boolean frameSaved, boolean frameAttempted,
                                             boolean frameOnlySaved) {
        if (mode == MODE_BOTH) {
            // “仅保留带壳图”成功：本次只落盘了 _frame.png（saved=1），不能误报成“只成功一屏”
            if (frameOnlySaved) {
                return ctx.getString(R.string.saved_frame_only);
            }
            if (saved >= 2) {
                if (frameSaved) {
                    return ctx.getString(R.string.saved_both_frame);
                }
                String base = ctx.getString(R.string.saved_both);
                // 开关开着、双屏原图都在，但带壳图合成失败：原图已保存，额外提示一句
                if (frameAttempted) {
                    return base + " " + ctx.getString(R.string.frame_failed);
                }
                return base;
            }
            if (saved == 1) {
                // 只成功一屏：明确告诉用户是哪一屏失败，避免误以为双屏都已保存
                return mainErr == null
                        ? ctx.getString(R.string.partial_sub)   // 主屏成功、副屏失败
                        : ctx.getString(R.string.partial_main); // 副屏成功、主屏失败
            }
            return ctx.getString(R.string.error);
        }
        // 单屏模式（仅主屏 / 仅副屏）
        return ctx.getString(R.string.saved, saved);
    }

    private static Bitmap shot(ICapture service, int role) throws Exception {
        try (InputStream in = new ParcelFileDescriptor.AutoCloseInputStream(service.capture(role))) {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB);
            Bitmap bmp = BitmapFactory.decodeStream(in, null, opts);
            if (bmp == null || bmp.getWidth() <= 0 || bmp.getHeight() <= 0) {
                throw new IOException("decode failed role=" + role);
            }
            Log.i(TAG, "shot role=" + role + " " + bmp.getWidth() + "x" + bmp.getHeight());
            return bmp;
        }
    }

    /** 通过 MediaStore 保存到 Pictures/RPDLShot，兼容 Android 10+ 分区存储。 */
    private static void save(Context ctx, Bitmap image, String name) throws Exception {
        ContentResolver resolver = ctx.getContentResolver();
        ContentValues values = new ContentValues();
        values.put(MediaStore.Images.Media.DISPLAY_NAME, name + ".png");
        values.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
        values.put(MediaStore.Images.Media.RELATIVE_PATH, SAVE_DIR);
        values.put(MediaStore.Images.Media.IS_PENDING, 1);

        Uri uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
        if (uri == null) throw new IOException("MediaStore insert failed");
        try (OutputStream out = resolver.openOutputStream(uri)) {
            if (out == null || !image.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                throw new IOException("compress failed");
            }
        } catch (Exception e) {
            resolver.delete(uri, null, null);
            throw e;
        }
        values.clear();
        values.put(MediaStore.Images.Media.IS_PENDING, 0);
        resolver.update(uri, values, null, null);
    }

    private static void playSuccess(Context ctx) {
        MediaPlayer player = null;
        try {
            AudioAttributes attrs = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build();
            player = MediaPlayer.create(ctx, R.raw.capture_ok, attrs, 0);
            if (player == null) return;
            player.setOnCompletionListener(MediaPlayer::release);
            player.setOnErrorListener((mp, what, extra) -> {
                mp.release();
                return true;
            });
            player.start();
        } catch (RuntimeException ex) {
            if (player != null) player.release();
        }
    }

    private static void postError(Callback cb, String msg) {
        MAIN.post(() -> {
            if (cb != null) cb.onError(msg);
        });
    }

    /** 后台场景（悬浮球/磁贴）统一发一条结果通知，点击打开主界面。 */
    public static void notifyResult(Context ctx, String title, String text) {
        try {
            String channelId = "capture_result";
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                android.app.NotificationManager nm =
                        (android.app.NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
                android.app.NotificationChannel ch = new android.app.NotificationChannel(
                        channelId, "截图结果", android.app.NotificationManager.IMPORTANCE_LOW);
                ch.setDescription("双屏截图完成提示");
                nm.createNotificationChannel(ch);

                Intent open = new Intent(ctx, MainActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                int piFlags = android.app.PendingIntent.FLAG_IMMUTABLE
                        | android.app.PendingIntent.FLAG_UPDATE_CURRENT;
                android.app.PendingIntent pi = android.app.PendingIntent.getActivity(ctx, 0, open, piFlags);

                android.app.Notification n = new android.app.Notification.Builder(ctx, channelId)
                        .setSmallIcon(R.drawable.ic_tile)
                        .setContentTitle(title)
                        .setContentText(text)
                        .setAutoCancel(true)
                        .setContentIntent(pi)
                        .build();
                nm.notify((int) (System.currentTimeMillis() % 100000), n);
            }
        } catch (Throwable t) {
            Log.w(TAG, "notify failed", t);
        }
    }
}
