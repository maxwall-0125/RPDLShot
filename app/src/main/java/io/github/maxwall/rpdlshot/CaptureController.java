package io.github.maxwall.rpdlshot;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.ComponentName;
import android.content.ServiceConnection;
import android.graphics.Bitmap;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.media.SoundPool;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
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

    /** 常驻复用的 Shizuku UserService 连接：截图后不解绑，省去每次 fork :capture 进程、握手与 dumpsys 的固定开销。 */
    private static volatile ICapture cachedService;
    /** 防止预热与截图并发重复绑定同一 UserService。 */
    private static final AtomicBoolean BINDING = new AtomicBoolean(false);

    // ---- 快门音效：SoundPool 低延迟播放，避免按下后还要等 MediaPlayer 准备完成 ----
    private static SoundPool soundPool;
    private static Integer shutterSoundId;
    private static boolean shutterLoaded;

    public interface Callback {
        void onDone(int savedCount, String message, Uri shareUri);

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

    /**
     * 后台预热 UserService：主界面进入 / 悬浮球启动时就提前绑定并常驻，把首次截图的进程冷启动 + 握手
     * 开销前移到停留期间，避免第一次按下截图时才拉起进程。未授权或已有缓存时直接返回；绑定失败静默忽略，
     * 真正截图时会自行重绑。
     */
    public static void warmUp(Context ctx) {
        ensureSoundPool(ctx);
        if (!isReady(ctx) || cachedService != null) return;
        final Context c = ctx.getApplicationContext();
        WORKERS.execute(() -> {
            if (!BINDING.compareAndSet(false, true)) return;
            try {
                final CompletableFuture<ICapture> ready = new CompletableFuture<>();
                ServiceConnection conn = new ServiceConnection() {
                    @Override
                    public void onServiceConnected(ComponentName name, android.os.IBinder binder) {
                        ready.complete(ICapture.Stub.asInterface(binder));
                    }

                    @Override
                    public void onServiceDisconnected(ComponentName name) {
                        cachedService = null;
                        ready.completeExceptionally(new IOException("UserService disconnected"));
                    }
                };
                Shizuku.bindUserService(buildArgs(c), conn);
                cachedService = ready.get(12, TimeUnit.SECONDS);
                // 提前解析并缓存两块屏的 display id，把首次截图的 dumpsys 开销一并前移
                try {
                    cachedService.prepare();
                } catch (Throwable ignored) {
                }
            } catch (Throwable t) {
                Log.w(TAG, "warmUp failed", t);
            } finally {
                BINDING.set(false);
            }
        });
    }

    private static Shizuku.UserServiceArgs buildArgs(Context ctx) {
        // version 绑定应用 versionCode：APK 覆盖升级后 version 变化，Shizuku 会销毁旧常驻 :capture
        // 进程并按新 dex 重新拉起，避免旧进程一直跑升级前的旧代码。
        return new Shizuku.UserServiceArgs(new ComponentName(ctx, CaptureService.class))
                .daemon(true)
                .processNameSuffix("capture")
                .version(BuildConfig.VERSION_CODE);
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
        capture(ctx, getMode(ctx), false, cb);
    }

    /** 按指定模式截图（0 双屏 / 1 仅主屏 / 2 仅副屏）。 */
    public static void capture(Context ctx, int mode, Callback cb) {
        capture(ctx, mode, false, cb);
    }

    /**
     * 按指定模式截图。
     *
     * @param collapseFirst 为 true 时（快捷磁贴路径），先经 shell 收起通知栏 / QS 面板，留收起间隔后再截，避免把面板截进图里。
     */
    public static void capture(final Context context, final int mode, final boolean collapseFirst, final Callback cb) {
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

        final Shizuku.UserServiceArgs args = buildArgs(ctx);

        WORKERS.execute(() -> {
            final long t0 = System.currentTimeMillis();
            boolean success = false;
            int saved = 0;
            String resultMsg = null;
            ICapture service = null;
            Uri shareUri = null;
            try {
                service = cachedService;
                final boolean fresh = service == null;
                if (service == null) {
                    final CompletableFuture<ICapture> ready = new CompletableFuture<>();
                    final ServiceConnection conn = new ServiceConnection() {
                        @Override
                        public void onServiceConnected(ComponentName name, android.os.IBinder binder) {
                            ready.complete(ICapture.Stub.asInterface(binder));
                        }

                        @Override
                        public void onServiceDisconnected(ComponentName name) {
                            cachedService = null;
                            ready.completeExceptionally(new IOException("UserService disconnected"));
                        }
                    };
                    Shizuku.bindUserService(args, conn);
                    service = ready.get(12, TimeUnit.SECONDS);
                    cachedService = service;
                }
                final long tBind = System.currentTimeMillis();
                final ICapture svc = service;
                Log.i(TAG, "perf: bind/reuse=" + (tBind - t0) + "ms"
                        + (fresh ? " (fresh)" : " (cached)"));

                // 磁贴路径：先收起通知栏 / QS 面板，留一小段收起动画间隔，避免面板被截进图里
                if (collapseFirst) {
                    try {
                        svc.collapsePanel();
                        Thread.sleep(160);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                    }
                }

                final String stamp = new SimpleDateFormat("yyMMdd_HHmmss", Locale.getDefault())
                        .format(new Date());
                final Future<Bitmap> mainF =
                        mode == MODE_SUB ? null : WORKERS.submit(() -> shot(svc, CaptureService.ROLE_MAIN));
                final Future<Bitmap> subF =
                        mode == MODE_MAIN ? null : WORKERS.submit(() -> shot(svc, CaptureService.ROLE_SUB));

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
                final long tShot = System.currentTimeMillis();
                Log.i(TAG, "perf: shot both=" + (tShot - tBind) + "ms");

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
                Uri frameUri = null;
                if (frameAttempted) {
                    Bitmap frameBmp = null;
                    try {
                        frameBmp = FrameComposer.compose(ctx, main, sub, frameColor);
                        if (frameBmp != null) {
                            frameUri = save(ctx, frameBmp, "R_" + stamp + "_frame");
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
                final long tFrame = System.currentTimeMillis();

                // 上下屏原图落盘：
                // 仅 frame 模式且 frame 成功 -> 跳过 _main/_sub（它们只用于内存合成，不写入相册）；
                // 其余情况（常规三张、frame 合成失败回退、缺屏、单屏、带壳关闭）-> 照常保存成功的原图。
                boolean skipOriginals = frameOnlyActive && frameSaved;
                Uri mainUri = null;
                Uri subUri = null;
                if (!skipOriginals) {
                    if (main != null) {
                        mainUri = save(ctx, main, "R_" + stamp + "_main");
                        saved++;
                    }
                    if (sub != null) {
                        subUri = save(ctx, sub, "R_" + stamp + "_sub");
                        saved++;
                    }
                }

                if (frameUri != null) shareUri = frameUri;
                else if (mainUri != null) shareUri = mainUri;
                else shareUri = subUri;

                success = saved > 0;
                final long tEnd = System.currentTimeMillis();
                Log.i(TAG, "perf: frame=" + (tFrame - tShot) + "ms save=" + (tEnd - tFrame)
                        + "ms total=" + (tEnd - t0) + "ms saved=" + saved);
                // 快门声在触发入口（按下瞬间）即已播放，这里不再重复响。
                resultMsg = buildResultMessage(ctx, mode, saved, mainErr, subErr,
                        frameSaved, frameAttempted, frameOnlyActive && frameSaved);
            } catch (Exception e) {
                Log.e(TAG, "capture failed", e);
                resultMsg = ctx.getString(R.string.error);
            } finally {
                // 常驻复用：截图后不解绑 UserService，保留 cachedService 供下次直接使用；
                // 仅当本次未拿到 service（绑定失败 / 连接断开）时清空缓存，下次重新绑定。
                if (service == null) {
                    cachedService = null;
                }
                BUSY.set(false);
            }

            final int count = saved;
            final boolean ok = success;
            final String msg = resultMsg != null ? resultMsg : ctx.getString(R.string.error);
            final Uri resultUri = shareUri;
            MAIN.post(() -> {
                if (cb != null) {
                    if (ok) cb.onDone(count, msg, resultUri);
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
     * 生成极简结果提示：成功统一「截图成功」；双屏只成一屏时指明失败屏；全失败给一句重试提示。
     * 注意：仅保留带壳图模式下 saved 也为 1，但两屏都成功，不能按“只成一屏”处理。
     */
    private static String buildResultMessage(Context ctx, int mode, int saved,
                                             String mainErr, String subErr,
                                             boolean frameSaved, boolean frameAttempted,
                                             boolean frameOnlySaved) {
        if (saved <= 0) {
            return ctx.getString(R.string.error);
        }
        // 双屏只成一屏（非仅壳图场景）：明确告诉用户是哪一屏失败
        if (mode == MODE_BOTH && saved == 1 && !frameOnlySaved) {
            return mainErr != null
                    ? ctx.getString(R.string.partial_main)  // 主屏失败
                    : ctx.getString(R.string.partial_sub);  // 副屏失败
        }
        // 双屏全成、仅保留带壳图、单屏成功：统一一句成功提示
        return ctx.getString(R.string.capture_success);
    }

    private static Bitmap shot(ICapture service, int role) throws Exception {
        try (InputStream in = new ParcelFileDescriptor.AutoCloseInputStream(service.capture(role))) {
            byte[] raw = readAll(in);
            Bitmap bmp = decodeRaw(raw);
            if (bmp == null || bmp.getWidth() <= 0 || bmp.getHeight() <= 0) {
                throw new IOException("raw decode failed role=" + role + " bytes=" + raw.length);
            }
            Log.i(TAG, "shot role=" + role + " " + bmp.getWidth() + "x" + bmp.getHeight());
            return bmp;
        }
    }

    /** 读尽管道流全部字节。 */
    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(64 * 1024);
        byte[] buf = new byte[32768];
        int n;
        while ((n = in.read(buf)) != -1) {
            bos.write(buf, 0, n);
        }
        return bos.toByteArray();
    }

    /** 解析 screencap 原始帧：16 字节头（宽/高/格式/保留，小端）+ RGBA_8888 像素。 */
    private static Bitmap decodeRaw(byte[] data) {
        if (data == null || data.length < 16) return null;
        ByteBuffer head = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        int w = head.getInt();
        int h = head.getInt();
        head.getInt(); // 格式
        head.getInt(); // 保留
        if (w <= 0 || h <= 0 || w > 4096 || h > 4096) return null;
        int pixelBytes = w * h * 4;
        if (data.length < 16 + pixelBytes) return null;
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        // copyPixelsFromBuffer 的 native 路径要求 direct buffer；heap buffer 在此机型上装载会失败，
        // 先把像素段拷入 direct ByteBuffer 再一次性装载。
        ByteBuffer direct = ByteBuffer.allocateDirect(pixelBytes);
        direct.put(data, 16, pixelBytes);
        direct.position(0);
        bmp.copyPixelsFromBuffer(direct);
        return bmp;
    }

    /** 通过 MediaStore 保存到 Pictures/RPDLShot，兼容 Android 10+ 分区存储；返回可分享的 Uri。 */
    private static Uri save(Context ctx, Bitmap image, String name) throws Exception {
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
        return uri;
    }

    /** 按下截图触发瞬间即响快门声；受“音效”开关控制。SoundPool 播放接近零延迟。 */
    public static void playShutter(Context ctx) {
        if (ctx == null) return;
        if (!ctx.getSharedPreferences(PREFS, 0).getBoolean(KEY_SOUND, true)) return;
        try {
            ensureSoundPool(ctx);
            if (soundPool != null && shutterLoaded && shutterSoundId != null) {
                soundPool.play(shutterSoundId, 1f, 1f, 1, 0, 1f);
            } else {
                playSuccess(ctx); // 样本尚未异步加载完成时兜底走 MediaPlayer
            }
        } catch (RuntimeException ex) {
            Log.e(TAG, "shutter sound failed", ex);
        }
    }

    private static synchronized void ensureSoundPool(Context ctx) {
        if (soundPool != null) return;
        AudioAttributes attrs = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build();
        soundPool = new SoundPool.Builder()
                .setAudioAttributes(attrs)
                .setMaxStreams(1)
                .build();
        shutterLoaded = false;
        soundPool.setOnLoadCompleteListener((pool, sampleId, status) -> {
            if (status == 0) shutterLoaded = true;
        });
        shutterSoundId = soundPool.load(ctx.getApplicationContext(), R.raw.capture_ok, 1);
    }

    /** MediaPlayer 兜底播放：仅在 SoundPool 样本尚未加载完成时使用。 */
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
