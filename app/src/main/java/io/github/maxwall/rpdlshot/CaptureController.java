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
import android.os.SystemClock;
import android.provider.MediaStore;
import android.util.Log;

import java.io.BufferedOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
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
    /** code-20261225-08：首次进入的悬浮球引导是否已展示过（无论选开启还是稍后都记一次）。 */
    public static final String KEY_BALL_GUIDE_DONE = "ball_guide_done";
    public static final String KEY_BALL_X = "ball_x";
    public static final String KEY_BALL_Y = "ball_y";
    public static final String KEY_FRAME = "frame_enabled";
    public static final String KEY_FRAME_ONLY = "frame_only";
    /** 外壳配色 index：0=灰彩(16Bit)，1=黑色，2=紫色(GC)，3=紫透(透明紫水晶)，4=蓝透(透明冰蓝水晶)（与 FrameComposer 资产顺序一致；旧版冰蓝/透紫已下线）。 */
    public static final String KEY_COLOR = "frame_color";
    /** 启动时是否自动检查更新（默认开启）。 */
    public static final String KEY_AUTO_UPDATE = "auto_update";
    /** code-20261224-11 / -12：录屏成片是否使用 2160×2660 高分辨率（默认关闭，保持 1384×1704 快速合成）。 */
    public static final String KEY_REC_HIGHRES = "rec_high_res";
    /** code-20261224-13：屏幕显示区域是否绘制玻璃反光高光（默认关闭，即无高光）。 */
    public static final String KEY_REAL_LIGHT = "real_light";

    public static final String SAVE_DIR = "Pictures/RPDLShot";
    private static final String TAG = "RPDLShot";

    private static final ExecutorService WORKERS = Executors.newFixedThreadPool(3);
    /** 原图 PNG 编码/落盘专用线程池：与带壳合成、带壳保存并行，不再排队串行。 */
    private static final ExecutorService SAVERS = Executors.newFixedThreadPool(2);
    private static final AtomicBoolean BUSY = new AtomicBoolean(false);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    /** 读取 raw 像素用的 direct buffer，按线程复用（避免每次分配 8MB 且满足 copyPixelsFromBuffer 的 direct 要求）。 */
    private static final ThreadLocal<ByteBuffer> PIXEL_BUFFER = new ThreadLocal<>();

    /** FastPng 压缩参数：等级 1 最快；不做行滤波最省时（code-20261222-02 提速）。 */
    private static final int PNG_LEVEL = 1;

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
                // 预热带壳底图与玻璃反光贴图缓存，避免首次截图时才解码底图
                try {
                    FrameComposer.preload(c, getColor(c));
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
        // version 绑定“versionCode + 内部改动代码”：覆盖升级后 version 变化，Shizuku 会销毁旧常驻 :capture
        // 进程并按新 dex 重新拉起，避免旧进程一直跑升级前的旧代码（内部预览版 versionCode 未变也要生效）。
        int serviceVersion = (BuildConfig.VERSION_CODE * 31 + BuildStamp.CODE.hashCode()) & 0x7fffffff;
        return new Shizuku.UserServiceArgs(new ComponentName(ctx, CaptureService.class))
                .daemon(true)
                .processNameSuffix("capture")
                .version(serviceVersion);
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

    /** code-20261224-11：是否启用高分辨率录屏成片（仅影响停止后的合成，不影响录制规格）。 */
    public static boolean isRecordHighRes(Context ctx) {
        return ctx.getSharedPreferences(PREFS, 0).getBoolean(KEY_REC_HIGHRES, false);
    }

    public static void setRecordHighRes(Context ctx, boolean enabled) {
        ctx.getSharedPreferences(PREFS, 0).edit().putBoolean(KEY_REC_HIGHRES, enabled).apply();
    }

    /** code-20261224-13：是否在屏幕显示区域绘制玻璃反光高光（默认关闭=true 无高光）。 */
    public static boolean isRealLight(Context ctx) {
        return ctx.getSharedPreferences(PREFS, 0).getBoolean(KEY_REAL_LIGHT, false);
    }

    public static void setRealLight(Context ctx, boolean enabled) {
        ctx.getSharedPreferences(PREFS, 0).edit().putBoolean(KEY_REAL_LIGHT, enabled).apply();
    }

    /**
     * 当前外壳配色 index（未设置或越界时回退 0=灰彩）。
     * 五种颜色（灰彩/黑色/紫色/紫透/蓝透）均已上线可选。
     */
    public static int getColor(Context ctx) {
        int c = ctx.getSharedPreferences(PREFS, 0).getInt(KEY_COLOR, 0);
        if (c < 0 || c > 4) {
            return 0;
        }
        return c;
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
        if (RecordingService.isBusy()) {
            postError(cb, ctx.getString(R.string.recording_busy));
            return;
        }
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
            boolean success = false;
            int saved = 0;
            String resultMsg = null;
            ICapture service = null;
            Uri shareUri = null;
            try {
                service = cachedService;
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
                final ICapture svc = service;

                // 磁贴路径：先收起通知栏 / QS 面板，再留足收起动画时间（约 300ms），避免面板被截进图里
                if (collapseFirst) {
                    try {
                        svc.collapsePanel();
                        Thread.sleep(350);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                    }
                }

                // 带壳合成相关设置提前读取：若本次可能需要带壳图，在等 screencap 的同时并行预拷贝底图，
                // 把底图复制（约 20~35ms）移出截图关键路径。
                final boolean frameEnabled = ctx.getSharedPreferences(PREFS, 0).getBoolean(KEY_FRAME, true);
                final boolean frameOnly = ctx.getSharedPreferences(PREFS, 0).getBoolean(KEY_FRAME_ONLY, false);
                final int frameColor = getColor(ctx);

                final String stamp = new SimpleDateFormat("yyMMdd_HHmmss", Locale.getDefault())
                        .format(new Date());
                final Future<Bitmap> mainF =
                        mode == MODE_SUB ? null : WORKERS.submit(() -> shot(ctx, svc, CaptureService.ROLE_MAIN));
                final Future<Bitmap> subF =
                        mode == MODE_MAIN ? null : WORKERS.submit(() -> shot(ctx, svc, CaptureService.ROLE_SUB));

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
                // 带壳合成与“仅保留带壳图”开关已在等待截图前读取，决定原图是否落盘
                boolean bothScreensOk = main != null && sub != null;
                // 双屏都成功且开启“带壳合成”才尝试合成。
                boolean frameAttempted = mode == MODE_BOTH && bothScreensOk && frameEnabled;
                // “仅保留带壳图”只在本次确实能合成 frame 时生效；否则回退为保存原图，避免一张都没有。
                boolean frameOnlyActive = frameOnly && frameAttempted;

                // 原图保存立即并行启动（不等带壳合成）；“仅保留带壳图”模式先只合成，失败时再回退保存原图。
                final Bitmap mainBmp = main;
                final Bitmap subBmp = sub;
                Future<Uri> mainSaveF = null;
                Future<Uri> subSaveF = null;
                if (!frameOnlyActive) {
                    if (mainBmp != null) {
                        mainSaveF = SAVERS.submit(() -> save(ctx, mainBmp, "R_" + stamp + "_main", true));
                    }
                    if (subBmp != null) {
                        subSaveF = SAVERS.submit(() -> save(ctx, subBmp, "R_" + stamp + "_sub", true));
                    }
                }

                // 带壳图在当前线程合成并保存，同时原图在 SAVERS 线程池编码落盘，三张图互不排队。
                // 合成直接复用按配色缓存的底图（屏幕框区域每次整块重画，框外不变），不再每次 copy 整张底图，
                // 因此合成结果无法回收（它是缓存本身）。
                boolean frameSaved = false;
                Uri frameUri = null;
                if (frameAttempted) {
                    try {
                        Bitmap frameBmp = FrameComposer.compose(ctx, main, sub, frameColor, null);
                        if (frameBmp != null) {
                            // 五种底图资产均为无 alpha 的 RGB，合成结果为全不透明，按 RGB 直写（省去 940 万像素 alpha 检查）
                            frameUri = save(ctx, frameBmp, "R_" + stamp + "_frame", true);
                            frameSaved = true;
                        }
                    } catch (Throwable t) {
                        Log.e(TAG, "frame compose/save failed", t);
                    }
                }

                int savedCount = frameSaved ? 1 : 0;
                Uri mainUri = null;
                Uri subUri = null;
                if (frameOnlyActive) {
                    if (!frameSaved) {
                        // 回退：带壳合成/保存失败时保存原图，避免一张都没有
                        if (main != null) {
                            try {
                                mainUri = save(ctx, main, "R_" + stamp + "_main", true);
                                savedCount++;
                            } catch (Exception e) {
                                Log.e(TAG, "main save failed", e);
                            }
                        }
                        if (sub != null) {
                            try {
                                subUri = save(ctx, sub, "R_" + stamp + "_sub", true);
                                savedCount++;
                            } catch (Exception e) {
                                Log.e(TAG, "sub save failed", e);
                            }
                        }
                    }
                } else {
                    if (mainSaveF != null) {
                        try {
                            mainUri = mainSaveF.get(20, TimeUnit.SECONDS);
                            savedCount++;
                        } catch (Exception e) {
                            Log.e(TAG, "main save failed", e);
                        }
                    }
                    if (subSaveF != null) {
                        try {
                            subUri = subSaveF.get(20, TimeUnit.SECONDS);
                            savedCount++;
                        } catch (Exception e) {
                            Log.e(TAG, "sub save failed", e);
                        }
                    }
                }
                saved = savedCount;

                if (frameUri != null) shareUri = frameUri;
                else if (mainUri != null) shareUri = mainUri;
                else shareUri = subUri;

                success = saved > 0;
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

    /**
     * 录屏路径复用截图用的常驻 Shizuku UserService：已有缓存直接返回，否则等待预热绑定结束或自行绑定。
     */

    /** code-20261225-11：通知常驻 shell 侧看门狗开启/关闭悬浮球保活。 */
    static void setBallWatchdog(Context ctx, boolean enabled) {
        try {
            acquireService(ctx).setBallWatchdog(enabled);
        } catch (Throwable t) {
            Log.w(TAG, "setBallWatchdog failed: " + enabled, t);
        }
    }

    static ICapture acquireService(Context ctx) throws Exception {
        ICapture s = cachedService;
        if (s != null) return s;
        long deadline = SystemClock.elapsedRealtime() + 12_000;
        while (BINDING.get() && SystemClock.elapsedRealtime() < deadline) {
            Thread.sleep(50);
            s = cachedService;
            if (s != null) return s;
        }
        s = cachedService;
        if (s != null) return s;
        if (!BINDING.compareAndSet(false, true)) {
            // 另一个线程刚好开始绑定，等它写入缓存
            while (BINDING.get() && SystemClock.elapsedRealtime() < deadline) {
                Thread.sleep(50);
                s = cachedService;
                if (s != null) return s;
            }
            s = cachedService;
            if (s != null) return s;
            throw new IOException("UserService busy");
        }
        try {
            final Context c = ctx.getApplicationContext();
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
            s = ready.get(12, TimeUnit.SECONDS);
            cachedService = s;
            try {
                s.prepare();
            } catch (Throwable ignored) {
            }
            return s;
        } finally {
            BINDING.set(false);
        }
    }

    /**
     * 录屏取帧：与 shot() 同协议读取 raw 帧文件，但复用调用方提供的 Bitmap 与 direct buffer，
     * 避免每帧分配 8MB/5MB 位图触发频繁 GC。
     */
    static Bitmap shotRaw(ICapture service, int role, Bitmap reusable, ByteBuffer[] bufHolder) throws Exception {
        ParcelFileDescriptor pfd = service.capture(role);
        try (ParcelFileDescriptor.AutoCloseInputStream fis =
                     new ParcelFileDescriptor.AutoCloseInputStream(pfd)) {
            FileChannel ch = fis.getChannel();
            ByteBuffer head = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN);
            readFully(ch, head);
            head.flip();
            int w = head.getInt();
            int h = head.getInt();
            head.getInt();
            head.getInt();
            if (w <= 0 || h <= 0 || w > 4096 || h > 4096) {
                throw new IOException("bad raw header " + w + "x" + h + " role=" + role);
            }
            final int pixelBytes = w * h * 4;
            ByteBuffer direct = bufHolder[0];
            if (direct == null || direct.capacity() < pixelBytes) {
                direct = ByteBuffer.allocateDirect(pixelBytes);
                bufHolder[0] = direct;
            }
            direct.clear();
            direct.limit(pixelBytes);
            readFully(ch, direct);
            direct.flip();
            Bitmap bmp = reusable;
            if (bmp == null || bmp.isRecycled()
                    || bmp.getWidth() != w || bmp.getHeight() != h) {
                bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            }
            bmp.copyPixelsFromBuffer(direct);
            return bmp;
        }
    }

    /**
     * 取一屏截图：向 :capture 服务要 raw 帧文件 PFD → 直接读入 direct buffer → 装进 Bitmap。
     * 读文件与装载各一次拷贝（旧实现经 ByteArrayOutputStream 增长 + toByteArray + direct.put 共 4 次拷贝）。
     */
    private static Bitmap shot(Context ctx, ICapture service, int role) throws Exception {
        ParcelFileDescriptor pfd = service.capture(role);
        try (ParcelFileDescriptor.AutoCloseInputStream fis =
                     new ParcelFileDescriptor.AutoCloseInputStream(pfd)) {
            FileChannel ch = fis.getChannel();
            // 16 字节头：宽 / 高 / 格式 / 保留（小端）
            ByteBuffer head = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN);
            readFully(ch, head);
            head.flip();
            int w = head.getInt();
            int h = head.getInt();
            head.getInt(); // 格式
            head.getInt(); // 保留
            if (w <= 0 || h <= 0 || w > 4096 || h > 4096) {
                throw new IOException("bad raw header " + w + "x" + h + " role=" + role);
            }
            final int pixelBytes = w * h * 4;
            ByteBuffer direct = PIXEL_BUFFER.get();
            if (direct == null || direct.capacity() < pixelBytes) {
                direct = ByteBuffer.allocateDirect(pixelBytes);
                PIXEL_BUFFER.set(direct);
            }
            direct.clear();
            direct.limit(pixelBytes);
            readFully(ch, direct);
            direct.flip();
            Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            // copyPixelsFromBuffer 的 native 路径要求 direct buffer；heap buffer 在此机型上装载会失败
            bmp.copyPixelsFromBuffer(direct);
            return bmp;
        }
    }

    /** 把 channel 剩余内容读满 dst；流提前结束（screencap 写失败/截断）抛 EOFException。 */
    private static void readFully(FileChannel ch, ByteBuffer dst) throws IOException {
        while (dst.hasRemaining()) {
            int n = ch.read(dst);
            if (n < 0) {
                throw new EOFException("unexpected EOF, remaining=" + dst.remaining());
            }
        }
    }

    /**
     * 通过 MediaStore 保存到 Pictures/RPDLShot，兼容 Android 10+ 分区存储；返回可分享的 Uri。
     *
     * @param opaque true 表示位图所有像素 alpha 均为 255（原始截图）；false 用于带透明圆角/半透明外壳的带壳图
     */
    private static Uri save(Context ctx, Bitmap image, String name, boolean opaque) throws Exception {
        ContentResolver resolver = ctx.getContentResolver();
        ContentValues values = new ContentValues();
        values.put(MediaStore.Images.Media.DISPLAY_NAME, name + ".png");
        values.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
        values.put(MediaStore.Images.Media.RELATIVE_PATH, SAVE_DIR);
        values.put(MediaStore.Images.Media.IS_PENDING, 1);

        Uri uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
        if (uri == null) throw new IOException("MediaStore insert failed");
        try (OutputStream os = resolver.openOutputStream(uri)) {
            if (os == null) throw new IOException("openOutputStream returned null");
            // 自研轻量 PNG 编码（FastPng）：比 Bitmap.compress(PNG, 100) 快数倍，输出标准无损 PNG
            BufferedOutputStream out = new BufferedOutputStream(os, 64 * 1024);
            FastPng.write(image, out, PNG_LEVEL, FastPng.FILTER_NONE, opaque);
            out.flush();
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