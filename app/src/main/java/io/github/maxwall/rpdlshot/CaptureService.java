package io.github.maxwall.rpdlshot;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.util.Log;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 运行在 Shizuku 以 shell 身份启动的 :capture 进程中。
 * 通过 dumpsys display 找到两块物理屏的 SurfaceFlinger display id，再用 screencap -d 分别截图。
 *
 * RP Duo Lite 实测（Android 15）：
 *   主屏（上屏）DisplayDeviceInfo 报物理方向 1080 x 1920，横屏旋转后 screencap 输出 1920 x 1080，
 *               SF display id 为长数字串（如 4630947073007009410），对应 HWC display 0；
 *   副屏（下屏）1280 x 960，SF display id 为长数字串（如 4613330929536132356），对应 HWC display 1。
 * 注意：screencap -d 要的是 SurfaceFlinger display id（即 uniqueId="local:数字" 里的数字），
 *       不是逻辑 displayId（0/2）；该数字可能超过 int 范围，必须按字符串处理。
 * 不写死 id（不同固件/重启后可能变化），按物理分辨率匹配，失败再按短边排序、最后按 HWC 顺序兜底。
 */
public final class CaptureService extends ICapture.Stub {

    private static final String TAG = "RPDLShot";

    // role
    public static final int ROLE_MAIN = 0;
    public static final int ROLE_SUB = 1;

    // 目标物理面板分辨率（宽, 高），匹配时兼容横竖屏报告方向
    private static final int MAIN_W = 1920, MAIN_H = 1080;
    private static final int SUB_W = 1280, SUB_H = 960;

    private final Map<Integer, String> idCache = new HashMap<>();

    /** 一块内置屏：sfId 是 screencap -d 需要的 SurfaceFlinger display id（可能是 19 位长数字串）。 */
    private static final class Disp {
        final String sfId;
        final int w;
        final int h;
        final String name;

        Disp(String sfId, int w, int h, String name) {
            this.sfId = sfId;
            this.w = w;
            this.h = h;
            this.name = name;
        }
    }

    public void destroy() {
        ballWatchdogEnabled = false;
        System.exit(0);
    }

    // ==================== 悬浮球常驻看门狗（code-20261225-11） ====================
    private final Object ballWatchdogLock = new Object();
    private volatile boolean ballWatchdogEnabled = false;
    private Thread ballWatchdogThread;

    @Override
    public void setBallWatchdog(boolean enabled) {
        synchronized (ballWatchdogLock) {
            ballWatchdogEnabled = enabled;
            if (enabled) {
                if (ballWatchdogThread == null || !ballWatchdogThread.isAlive()) {
                    ballWatchdogThread = new Thread(() -> {
                        while (ballWatchdogEnabled) {
                            try {
                                Thread.sleep(600);
                            } catch (InterruptedException e) {
                                break;
                            }
                            if (!ballWatchdogEnabled) break;
                            // 主应用进程不在（被划掉/回收）时，用 shell 身份重新拉起悬浮球前台服务
                            int alive = exec("pidof", "io.github.maxwall.rpdlshot");
                            if (alive != 0) {
                                exec("am", "start-foreground-service", "-n",
                                        "io.github.maxwall.rpdlshot/.FloatingBallService");
                            }
                        }
                    }, "rpdl-ball-watchdog");
                    ballWatchdogThread.setDaemon(true);
                    ballWatchdogThread.start();
                }
            }
        }
    }


    /** 安装包临时落点：/data/local/tmp 下 system_server 可读；外部私有 cache 走 fuse，system_server 无权读取。 */
    private static final String INSTALL_TMP = "/data/local/tmp/rpdl_update.apk";

    /**
     * 经 Shizuku shell 进程执行 {@code pm install -r <apk>} 覆盖安装更新包。
     * 外部私有 cache 目录经 fuse 挂载，system_server 打开文件会被 SELinux 拒绝；
     * 因此先把 APK 搬到 {@link #INSTALL_TMP}，再由 pm 安装该 tmp 路径，结束后清理。
     *
     * @return 0 安装成功；1 pm 退出码非 0 / 输出未确认 Success；-1 异常或搬移失败
     */
    @Override
    public int installApk(String apkPath) {
        // 1) 搬到 system_server 可读的 /data/local/tmp
        int cp = exec("cp", apkPath, INSTALL_TMP);
        if (cp != 0) {
            Log.e(TAG, "installApk copy to tmp failed, cp=" + cp + " src=" + apkPath);
            return -1;
        }

        Process p = null;
        try {
            p = new ProcessBuilder("pm", "install", "-r", INSTALL_TMP).start();

            StringBuilder outBuf = new StringBuilder();
            StringBuilder errBuf = new StringBuilder();
            Thread outDrain = drain(p.getInputStream(), outBuf);
            Thread errDrain = drain(p.getErrorStream(), errBuf);
            outDrain.setDaemon(true);
            errDrain.setDaemon(true);
            outDrain.start();
            errDrain.start();

            boolean finished = p.waitFor(60, java.util.concurrent.TimeUnit.SECONDS);
            if (!finished) {
                p.destroy();
                Log.e(TAG, "pm install timeout: " + INSTALL_TMP);
                return -1;
            }
            int code = p.exitValue();
            try {
                outDrain.join(1000);
                errDrain.join(1000);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
            String out = outBuf.toString();
            Log.i(TAG, "pm install exit=" + code + " out=" + out + " err=" + errBuf);
            if (code == 0 && out.contains("Success")) return 0;
            return out.contains("Success") ? 0 : 1;
        } catch (Exception e) {
            Log.e(TAG, "installApk failed: " + apkPath, e);
            return -1;
        } finally {
            exec("rm", "-f", INSTALL_TMP);
            if (p != null) p.destroy();
        }
    }

    /** 同步执行一条 shell 命令并返回退出码；排空输出避免管道阻塞。失败返回 -1。 */
    private int exec(String... cmd) {
        Process q = null;
        try {
            q = new ProcessBuilder(cmd).start();
            final InputStream in = q.getInputStream();
            final InputStream err = q.getErrorStream();
            Thread drain = new Thread(() -> {
                try (InputStream i = in; InputStream e = err) {
                    byte[] b = new byte[512];
                    while (i.read(b) != -1) { /* 排空 */ }
                    while (e.read(b) != -1) { /* 排空 */ }
                } catch (IOException ignored) {
                }
            });
            drain.setDaemon(true);
            drain.start();
            boolean finished = q.waitFor(15, java.util.concurrent.TimeUnit.SECONDS);
            if (!finished) {
                q.destroy();
                return -1;
            }
            return q.exitValue();
        } catch (Exception e) {
            Log.e(TAG, "exec failed: " + String.join(" ", cmd), e);
            return -1;
        } finally {
            if (q != null) q.destroy();
        }
    }

    /**
     * 经 shell 身份收起通知栏 / 快捷设置面板。磁贴点击后系统默认不自动收起 QS，
     * 需主动调 {@code cmd statusbar collapse}，否则面板会被截进画面。fire-and-forget，不阻塞截图主流程。
     */
    @Override
    public void collapsePanel() {
        Process p = null;
        try {
            p = new ProcessBuilder("/system/bin/cmd", "statusbar", "collapse").start();
            final Process proc = p;
            Thread drain = new Thread(() -> {
                try (InputStream in = proc.getInputStream();
                     InputStream err = proc.getErrorStream()) {
                    byte[] b = new byte[512];
                    while (in.read(b) != -1) { /* 排空 */ }
                    while (err.read(b) != -1) { /* 排空 */ }
                } catch (IOException ignored) {
                }
            });
            drain.setDaemon(true);
            drain.start();
            boolean finished = p.waitFor(3, java.util.concurrent.TimeUnit.SECONDS);
            if (!finished) p.destroy();
        } catch (Exception e) {
            Log.e(TAG, "collapsePanel failed", e);
        } finally {
            if (p != null) p.destroy();
        }
    }

    /**
     * 预热：提前解析两块物理屏的 display id 并填入 idCache。失败静默忽略，首次截图时仍会按兜底流程重解析。
     */
    @Override
    public void prepare() {
        try {
            resolveDisplayId(ROLE_MAIN);
            resolveDisplayId(ROLE_SUB);
        } catch (IOException e) {
            Log.w(TAG, "prepare resolve display id failed", e);
        }
    }

    private Thread drain(InputStream in, StringBuilder buf) {
        return new Thread(() -> {
            try (BufferedReader r = new BufferedReader(new InputStreamReader(in,
                    java.nio.charset.StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null && buf.length() < 2000) {
                    buf.append(line).append('\n');
                }
            } catch (Exception ignored) {
            }
        });
    }

    /** 解析 dumpsys display 中所有 local: 内置屏，返回 sfId + 物理分辨率 + 名称。 */
    private List<Disp> parseLocalDisplays() throws IOException {
        List<Disp> out = new ArrayList<>();
        Pattern unique = Pattern.compile("uniqueId=\"local:(\\d+)\"");
        Pattern nameP = Pattern.compile("DisplayDeviceInfo\\{\"([^\"]*)\"");
        Pattern anySize = Pattern.compile("(\\d+)\\s*[x×]\\s*(\\d+)");

        Process p = new ProcessBuilder("/system/bin/dumpsys", "display").start();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (!line.contains("DisplayDeviceInfo{")) continue;
                Matcher um = unique.matcher(line);
                if (!um.find()) continue;
                String sfId = um.group(1);

                int w = -1, h = -1;
                // 尺寸取 uniqueId 之后第一个 “数字 x 数字”，即该屏物理分辨率
                Matcher sm = anySize.matcher(line);
                if (sm.find(um.end())) {
                    w = Integer.parseInt(sm.group(1));
                    h = Integer.parseInt(sm.group(2));
                }
                String name = "";
                Matcher nm = nameP.matcher(line);
                if (nm.find()) name = nm.group(1);

                if (w > 0 && h > 0) {
                    out.add(new Disp(sfId, w, h, name));
                    Log.i(TAG, "found display sfId=" + sfId + " " + w + "x" + h + " name=" + name);
                }
            }
        } finally {
            p.destroy();
        }
        return out;
    }

    /** 最后兜底：dumpsys SurfaceFlinger --display-id，按 HWC display 编号升序返回 sfId。 */
    private List<String> parseSurfaceFlingerIds() throws IOException {
        TreeMap<Integer, String> byHwc = new TreeMap<>();
        Pattern p = Pattern.compile("Display\\s+(\\d+)\\s+\\(HWC display\\s+(\\d+)\\)");
        Process proc = new ProcessBuilder("/system/bin/dumpsys", "SurfaceFlinger", "--display-id").start();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(proc.getInputStream()))) {
            String line;
            while ((line = r.readLine()) != null) {
                Matcher m = p.matcher(line);
                if (m.find()) {
                    byHwc.put(Integer.parseInt(m.group(2)), m.group(1));
                }
            }
        } finally {
            proc.destroy();
        }
        return new ArrayList<>(byHwc.values());
    }

    private static boolean matches(int w, int h, int tw, int th) {
        return (w == tw && h == th) || (w == th && h == tw); // 兼容横竖屏报告方向
    }

    /** 按角色解析 sf display id，带缓存与多级兜底。 */
    private synchronized String resolveDisplayId(int role) throws IOException {
        String cached = idCache.get(role);
        if (cached != null) return cached;

        List<Disp> displays = parseLocalDisplays();

        // 1) 精确匹配目标物理分辨率
        int targetW = role == ROLE_MAIN ? MAIN_W : SUB_W;
        int targetH = role == ROLE_MAIN ? MAIN_H : SUB_H;
        for (Disp d : displays) {
            if (matches(d.w, d.h, targetW, targetH)) {
                idCache.put(role, d.sfId);
                Log.i(TAG, "role " + role + " exact match sfId=" + d.sfId + " (" + d.name + ")");
                return d.sfId;
            }
        }

        // 2) 兜底：按短边排序，短边最大的是主屏，次大的是副屏
        if (!displays.isEmpty()) {
            List<Disp> sorted = new ArrayList<>(displays);
            sorted.sort((a, b) -> Integer.compare(Math.min(b.w, b.h), Math.min(a.w, a.h)));
            if (role == ROLE_MAIN) {
                String id = sorted.get(0).sfId;
                idCache.put(role, id);
                Log.w(TAG, "role main fallback by short-edge -> " + id);
                return id;
            }
            if (role == ROLE_SUB && sorted.size() >= 2) {
                String id = sorted.get(1).sfId;
                idCache.put(role, id);
                Log.w(TAG, "role sub fallback by short-edge -> " + id);
                return id;
            }
        }

        // 3) 最后兜底：SurfaceFlinger 列表按 HWC 编号，0=主屏，1=副屏
        List<String> sfIds = parseSurfaceFlingerIds();
        if (role == ROLE_MAIN && !sfIds.isEmpty()) {
            String id = sfIds.get(0);
            idCache.put(role, id);
            Log.w(TAG, "role main fallback by SF order -> " + id);
            return id;
        }
        if (role == ROLE_SUB && sfIds.size() >= 2) {
            String id = sfIds.get(1);
            idCache.put(role, id);
            Log.w(TAG, "role sub fallback by SF order -> " + id);
            return id;
        }

        throw new IOException("Missing display for role=" + role
                + " (target " + targetW + "x" + targetH + ")");
    }

    // ---------------- code-20261223-29：双屏硬录（screenrecord 原生录制） ----------------

    private final Map<Integer, Process> recProcs = new java.util.concurrent.ConcurrentHashMap<>();

    // code-20261223-36：副屏改为多路并行 raw screencap + 即时 JPEG 落盘，解决单路 PNG 截帧实际不足 2fps 的下屏卡顿。
    private static final String SUB_FRAME_DIR = "/data/local/tmp/rpdl_subframes";
    private static final String SUB_MP4_PATH = "/data/local/tmp/rpdl_rec_sub.mp4";
    private static final String SUB_RAW_TMP_PREFIX = "rpdl_sub_";
    private static final int SUB_RAW_MAX_QUEUE = 96;
    private static final int SUB_JPEG_QUALITY = 82;
    private static final int SUB_VIDEO_FPS = 30;
    // code-20261223-37：副屏中间帧缩到 640×480 再 JPEG 编码，显著降低录制期压缩与停止后合成耗时；
    // 合成阶段 GPU 会自行缩放到外壳下屏区域（约 665×522），清晰度足够且与 1280×960 同 4:3 比例。
    private static final int SUB_ENC_W = 640, SUB_ENC_H = 480;
    private volatile long mainStartAbsMs = 0L;
    private volatile long subStartAbsMs = 0L;
    private volatile boolean subFrameRunning = false;
    private final List<Thread> subCaptureThreads = new ArrayList<>();
    private Thread subCompressThread = null;
    private final LinkedBlockingQueue<SubRawFrame> subRawQueue = new LinkedBlockingQueue<>();
    private final AtomicInteger subDroppedCount = new AtomicInteger();
    private final AtomicInteger subCapturedCount = new AtomicInteger();

    private static final class SubRawFrame {
        final File file;
        final long dtMs;

        SubRawFrame(File file, long dtMs) {
            this.file = file;
            this.dtMs = dtMs;
        }
    }

    private static String recordPath(int role) {
        return role == ROLE_MAIN ? "/data/local/tmp/rpdl_rec_main.mp4"
                : "/data/local/tmp/rpdl_rec_sub.mp4";
    }

    private static String recordPidPath(int role) {
        return role == ROLE_MAIN ? "/data/local/tmp/rpdl_rec_main.pid"
                : "/data/local/tmp/rpdl_rec_sub.pid";
    }

    /** 读取 shell 包装脚本写下的 screenrecord 进程号；读不到返回 -1。 */
    private static long readRecordPid(int role) {
        java.io.File pf = new java.io.File(recordPidPath(role));
        if (!pf.exists()) return -1L;
        try (BufferedReader r = new BufferedReader(new java.io.FileReader(pf))) {
            String line = r.readLine();
            if (line == null) return -1L;
            return Long.parseLong(line.trim());
        } catch (Throwable t) {
            return -1L;
        }
    }

    /**
     * 启动某块屏的原生 screenrecord（不指定 --size，使用该屏原生分辨率：
     * 主屏 1920×1080、副屏 1280×960；实测指定 --size 会报 Encoder failed -38）。
     * 返回 0 启动成功，-1 失败。
     */
    @Override
    public synchronized int startScreenRecord(int role, int bitRate, int timeLimitSec) {
        if (role != ROLE_MAIN && role != ROLE_SUB) return -1;
        try {
            int prev = stopScreenRecordLocked(role);
            if (prev == -2) return -1;
            final String id = resolveDisplayId(role);
            if (role == ROLE_MAIN) {
                mainStartAbsMs = SystemClock.elapsedRealtime();
            }
            File out = new File(recordPath(role));
            if (out.exists()) out.delete();
            File pidFile = new File(recordPidPath(role));
            if (pidFile.exists()) pidFile.delete();
            // Android 的 java.lang.Process 不暴露 pid()，用 sh 包一层：先 echo $$ 记下 PID，
            // 再 exec 成 screenrecord（PID 不变），停止时就能用 kill -2 精确发 SIGINT。
            String cmd = "echo $$ > " + recordPidPath(role) + "; exec /system/bin/screenrecord"
                    + " --display-id " + id
                    + " --bit-rate " + bitRate
                    + " --time-limit " + timeLimitSec
                    + " " + out.getAbsolutePath();
            ProcessBuilder pb = new ProcessBuilder("/system/bin/sh", "-c", cmd);
            pb.redirectErrorStream(true);
            Process p = pb.start();
            recProcs.put(role, p);
            final Process proc = p;
            final int r = role;
            Thread drain = new Thread(() -> {
                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(proc.getInputStream()))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        Log.i(TAG, "screenrecord[" + r + "] " + line);
                    }
                } catch (IOException ignored) {
                }
            });
            drain.setDaemon(true);
            drain.start();
            try {
                // 编码器被占用时 screenrecord 约 200-300ms 后才退出，450ms 可覆盖该失败窗口
                Thread.sleep(450);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
            if (!p.isAlive()) {
                int code = -1;
                try {
                    code = p.exitValue();
                } catch (Throwable ignored) {
                }
                recProcs.remove(role);
                Log.e(TAG, "screenrecord role=" + role + " exited immediately code=" + code);
                return -1;
            }
            Log.i(TAG, "screenrecord started role=" + role + " id=" + id + " pid=" + readRecordPid(role));
            return 0;
        } catch (Throwable t) {
            Log.e(TAG, "startScreenRecord failed role=" + role, t);
            return -1;
        }
    }

    /** 停止并等待 screenrecord 写完 MP4；返回退出码，-1 异常。 */
    @Override
    public int stopScreenRecord(int role) {
        if (role != ROLE_MAIN && role != ROLE_SUB) return -1;
        int code = stopScreenRecordLocked(role);
        if (code == -2) return -1;
        Log.i(TAG, "screenrecord stopped role=" + role + " code=" + code);
        return code;
    }

    /**
     * 向 screenrecord 发送 SIGINT（它靠 SIGINT 收尾写 moov），并最多等 6 秒。
     * 返回退出码；无进程返回 -1；异常/强杀未退返回 -2。
     */
    private int stopScreenRecordLocked(int role) {
        Process p = recProcs.remove(role);
        if (p == null) return -1;
        if (!p.isAlive()) {
            try {
                return p.exitValue();
            } catch (Throwable ignored) {
                return -1;
            }
        }
        try {
            long pid = readRecordPid(role);
            if (pid > 0) {
                Process k = new ProcessBuilder("/system/bin/kill", "-2",
                        String.valueOf(pid)).start();
                k.waitFor(2, java.util.concurrent.TimeUnit.SECONDS);
            }
        } catch (Throwable ignored) {
        }
        try {
            if (!p.waitFor(6, java.util.concurrent.TimeUnit.SECONDS)) {
                p.destroy();
                if (!p.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)) {
                    return -2;
                }
            }
            return p.exitValue();
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            p.destroy();
            return -2;
        } catch (Throwable t) {
            return -2;
        }
    }

    @Override
    public ParcelFileDescriptor openRecordFile(int role) {
        if (role != ROLE_MAIN && role != ROLE_SUB) {
            throw new IllegalArgumentException("bad role " + role);
        }
        try {
            return ParcelFileDescriptor.open(new File(recordPath(role)),
                    ParcelFileDescriptor.MODE_READ_ONLY);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public long getRecordStartElapsedMs(int role) {
        if (role == ROLE_MAIN) return mainStartAbsMs;
        if (role == ROLE_SUB) return subFirstFrameAbsMs > 0 ? subFirstFrameAbsMs : subStartAbsMs;
        return 0L;
    }

    // code-20261223-38：副屏改为 DisplayManager 镜像虚拟屏 + 硬件 H.264 直接录成 sub.mp4，
    // 不再走 screencap 逐帧抓屏（吞吐受限、下屏卡顿抽帧），录屏结束也无需再编码 sub.mp4。
    private DisplayMirrorEncoder subMirrorEncoder;
    private volatile long subFirstFrameAbsMs = 0L;
    private DisplayMirrorEncoder dualMirrorEncoder;
    private static final String DUAL_MIRROR_MP4_PATH = "/data/local/tmp/rpdl_rec_dual.mp4";

    // code-20261225-01 / -02：系统内录验证版。CaptureService 实际以 root 身份运行，root 直接建 AudioRecord
    // 会被 AudioPolicyService 以 capture not allowed 拒绝；改为拉起子进程并降权到 shell(uid 2000)，
    // 借用 com.android.shell 的 CAPTURE_AUDIO_OUTPUT 用 REMOTE_SUBMIX 采集系统播放混音。
    private static final String DUAL_MIRROR_AUDIO_PATH = "/data/local/tmp/rpdl_rec_dual_audio.pcm";
    private static final int DUAL_AUDIO_SAMPLE_RATE = 48000;
    private static final int DUAL_AUDIO_CHANNELS = 2;
    private Process dualAudioProcess;
    private BufferedReader dualAudioReader;
    private volatile long dualAudioStartAbsMs = 0L;
    private volatile long dualAudioBytes = 0L;
    private volatile long dualFirstFrameWallMs = 0L;
    private volatile String dualAudioError = null;

    /** 取当前捕获服务 APK 路径：先问 PackageManager，拿不到再从 classpath 兜底。 */
    private static String resolveOwnApkPath() {
        Process q = null;
        try {
            q = new ProcessBuilder("pm", "path", "io.github.maxwall.rpdlshot").start();
            BufferedReader br = new BufferedReader(new InputStreamReader(q.getInputStream(), "UTF-8"));
            String line;
            while ((line = br.readLine()) != null) {
                line = line.trim();
                if (line.startsWith("package:")) {
                    String path = line.substring("package:".length()).trim();
                    if (path.endsWith("/base.apk")) {
                        Log.e(TAG, "dual audio apk path from pm=" + path);
                        return path;
                    }
                }
            }
            q.waitFor(3, java.util.concurrent.TimeUnit.SECONDS);
        } catch (Throwable t) {
            Log.e(TAG, "pm path probe failed", t);
        } finally {
            if (q != null) q.destroy();
        }
        String prop = null;
        try {
            prop = System.getProperty("java.class.path");
        } catch (Throwable ignored) {
        }
        String env = null;
        try {
            env = System.getenv("CLASSPATH");
        } catch (Throwable ignored) {
        }
        String[] candidates = new String[]{prop, env};
        for (int i = 0; i < candidates.length; i++) {
            String cp = candidates[i];
            Log.e(TAG, "dual audio apk probe " + (i == 0 ? "prop" : "env") + "=" + cp);
            if (cp == null) continue;
            for (String part : cp.split(":")) {
                if (part.endsWith(".apk")) return part;
            }
        }
        try {
            java.net.URL url = CaptureService.class.getProtectionDomain().getCodeSource().getLocation();
            Log.i(TAG, "dual audio apk probe codeSource=" + url);
            if (url != null && url.getPath() != null && url.getPath().endsWith(".apk")) {
                return url.getPath();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private synchronized void startDualMirrorAudio() {
        stopDualMirrorAudio();
        dualAudioStartAbsMs = 0L;
        dualAudioBytes = 0L;
        dualAudioError = null;
        File out = new File(DUAL_MIRROR_AUDIO_PATH);
        if (out.exists()) out.delete();
        try {
            ProcessBuilder pb = new ProcessBuilder("/system/bin/app_process", "/system/bin",
                    "io.github.maxwall.rpdlshot.RemoteSubmixCapture", DUAL_MIRROR_AUDIO_PATH);
            String apkPath = resolveOwnApkPath();
            if (apkPath == null) {
                dualAudioError = "apk path unknown";
                Log.e(TAG, "start dual audio failed: apk path unknown");
                return;
            }
            pb.environment().put("CLASSPATH", apkPath);
            pb.redirectErrorStream(true);
            Process proc = pb.start();
            BufferedReader reader = new BufferedReader(new InputStreamReader(proc.getInputStream(), "UTF-8"));
            dualAudioProcess = proc;
            dualAudioReader = reader;
            final long spawnAbs = SystemClock.elapsedRealtime();
            final long deadline = spawnAbs + 5000L;
            String readyLine = null;
            boolean failed = false;
            while (SystemClock.elapsedRealtime() < deadline) {
                if (reader.ready()) {
                    String line = reader.readLine();
                    if (line == null) {
                        failed = true;
                        break;
                    }
                    Log.i(TAG, "dual audio helper: " + line);
                    if (line.startsWith("AUDIO_READY ")) {
                        readyLine = line;
                        break;
                    }
                    if (line.startsWith("AUDIO_FAIL")) {
                        failed = true;
                        break;
                    }
                } else {
                    boolean exited = false;
                    try {
                        proc.exitValue();
                        exited = true;
                    } catch (IllegalThreadStateException ignored) {
                    }
                    if (exited) {
                        String tail;
                        while ((tail = reader.readLine()) != null) {
                            Log.e(TAG, "dual audio helper: " + tail);
                        }
                        failed = true;
                        break;
                    }
                    try {
                        Thread.sleep(20L);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
            if (readyLine == null) {
                dualAudioError = failed ? "helper failed before ready" : "helper ready timeout";
                Log.e(TAG, "start dual audio failed: " + dualAudioError);
                try {
                    proc.destroyForcibly();
                } catch (Throwable ignored) {
                }
                dualAudioProcess = null;
                dualAudioReader = null;
                return;
            }
            long startAbs = SystemClock.elapsedRealtime();
            String[] parts = readyLine.trim().split(" ");
            if (parts.length >= 2) {
                try {
                    startAbs = Long.parseLong(parts[1]);
                } catch (Throwable ignored) {
                }
            }
            dualAudioStartAbsMs = startAbs;
            Log.i(TAG, "dual audio started source=REMOTE_SUBMIX helper=uid2000 sr=" + DUAL_AUDIO_SAMPLE_RATE
                    + " ch=" + DUAL_AUDIO_CHANNELS + " startAbs=" + dualAudioStartAbsMs);
        } catch (Throwable t) {
            dualAudioError = String.valueOf(t);
            Log.e(TAG, "start dual audio failed", t);
        }
    }

    private synchronized void stopDualMirrorAudio() {
        Process proc = dualAudioProcess;
        if (proc != null) {
            try {
                proc.destroy();
            } catch (Throwable ignored) {
            }
            try {
                if (!proc.waitFor(1500L, TimeUnit.MILLISECONDS)) {
                    proc.destroyForcibly();
                }
            } catch (Throwable ignored) {
                try {
                    proc.destroyForcibly();
                } catch (Throwable ignored2) {
                }
            }
        }
        dualAudioProcess = null;
        BufferedReader reader = dualAudioReader;
        if (reader != null) {
            try {
                reader.close();
            } catch (Throwable ignored) {
            }
        }
        dualAudioReader = null;
        File f = new File(DUAL_MIRROR_AUDIO_PATH);
        dualAudioBytes = f.exists() ? f.length() : 0L;
        Log.i(TAG, "dual audio stopped bytes=" + dualAudioBytes + " err=" + dualAudioError);
    }

    @Override
    public synchronized int startDualMirror(int width, int height, int fps, int bitrate,
                                            int mirrorDisplayId, String displayName) {
        stopDualMirror();
        try {
            File out = new File(DUAL_MIRROR_MP4_PATH);
            if (out.exists()) out.delete();
            Log.i(TAG, "startDualMirror uid=" + android.os.Process.myUid()
                    + " display=" + mirrorDisplayId + "size=" + width + "x" + height);
            // 先起内录音频，再起视频镜像；音频起点略早于视频首帧，合成时按墙钟差裁剪开头。
            startDualMirrorAudio();
            DisplayMirrorEncoder enc = new DisplayMirrorEncoder(width, height, fps, bitrate, out,
                    mirrorDisplayId, displayName,
                    android.media.MediaCodecInfo.CodecProfileLevel.AVCProfileHigh);
            enc.start();
            dualMirrorEncoder = enc;
            return 0;
        } catch (Throwable t) {
            stopDualMirrorAudio();
            dualMirrorEncoder = null;
            Log.e(TAG, "startDualMirror failed", t);
            return -1;
        }
    }

    @Override
    public synchronized int stopDualMirror() {
        DisplayMirrorEncoder enc = dualMirrorEncoder;
        dualMirrorEncoder = null;
        boolean ok = false;
        long ff = 0L;
        if (enc != null) {
            ok = enc.stop();
            ff = enc.getFirstFrameWallMs();
        }
        dualFirstFrameWallMs = ff;
        stopDualMirrorAudio();
        Log.i(TAG, "stopDualMirror ok=" + ok + " firstFrameAbs=" + ff
                + " audioStartAbs=" + dualAudioStartAbsMs + " audioBytes=" + dualAudioBytes
                + " audioErr=" + dualAudioError);
        return enc != null && ok ? 0 : -1;
    }

    @Override
    public ParcelFileDescriptor openDualMirrorFile() {
        try {
            return ParcelFileDescriptor.open(new File(DUAL_MIRROR_MP4_PATH),
                    ParcelFileDescriptor.MODE_READ_ONLY);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public ParcelFileDescriptor openDualMirrorAudioFile() {
        try {
            File f = new File(DUAL_MIRROR_AUDIO_PATH);
            if (!f.exists() || f.length() <= 0) return null;
            return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
        } catch (IOException e) {
            Log.w(TAG, "openDualMirrorAudioFile failed", e);
            return null;
        }
    }

    @Override
    public long getDualMirrorFirstFrameWallMs() {
        return dualFirstFrameWallMs;
    }

    @Override
    public long getDualMirrorAudioStartWallMs() {
        return dualAudioStartAbsMs;
    }

    /**
     * 启动副屏镜像硬录。workers / timeLimitSec 保留旧 AIDL 签名以兼容调用方，
     * 镜像编码不受 workers 影响，时长由 ShellRecorder 主动停止控制。
     * 返回 0 启动成功，-1 失败。
     */
    @Override
    public synchronized int startSubFrames(int workers, int timeLimitSec) {
        stopSubFrames();
        try {
            int logicalId = resolveMirrorDisplayId(ROLE_SUB);
            File out = new File(SUB_MP4_PATH);
            if (out.exists()) out.delete();
            DisplayMirrorEncoder enc = new DisplayMirrorEncoder(
                    SUB_W, SUB_H, 30, 6_000_000, out, logicalId, "rpdl_sub_mirror");
            subStartAbsMs = SystemClock.elapsedRealtime();
            subFirstFrameAbsMs = 0L;
            enc.start();
            subMirrorEncoder = enc;
            Log.i(TAG, "startSubFrames mirror logicalDisplay=" + logicalId
                    + " size=" + SUB_W + "x" + SUB_H);
            return 0;
        } catch (Throwable t) {
            subMirrorEncoder = null;
            Log.e(TAG, "startSubFrames mirror failed", t);
            return -1;
        }
    }

    /** 解析用于镜像的 DisplayManager 逻辑 displayId：主屏 0，副屏取系统里除 0 外的内置屏。 */
    private int resolveMirrorDisplayId(int role) {
        if (role == ROLE_MAIN) return 0;
        try {
            Class<?> dmg = Class.forName("android.hardware.display.DisplayManagerGlobal");
            Object inst = dmg.getMethod("getInstance").invoke(null);
            int[] ids = (int[]) dmg.getMethod("getDisplayIds").invoke(inst);
            Log.i(TAG, "mirror logical display ids=" + java.util.Arrays.toString(ids));
            if (ids != null) {
                for (int id : ids) {
                    if (id != 0) {
                        Log.i(TAG, "resolveMirrorDisplayId sub -> " + id);
                        return id;
                    }
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "resolveMirrorDisplayId reflection failed", t);
        }
        Log.w(TAG, "resolveMirrorDisplayId fallback -> 2");
        return 2;
    }

    @Override
    public void stopSubFrames() {
        DisplayMirrorEncoder enc = subMirrorEncoder;
        subMirrorEncoder = null;
        if (enc != null) {
            boolean ok = enc.stop();
            long ff = enc.getFirstFrameWallMs();
            if (ff > 0) subFirstFrameAbsMs = ff;
            Log.i(TAG, "stopSubFrames mirror ok=" + ok + " firstFrameAbs=" + ff);
        }
    }

    /** code-20261223-38：副屏已由镜像编码器直接写成 sub.mp4，这里只校验文件完整。 */
    @Override
    public int buildSubVideo(long mainFirstFrameDelayMs, int durationMs) {
        File f = new File(SUB_MP4_PATH);
        boolean ok = f.exists() && f.length() > 1000;
        Log.i(TAG, "buildSubVideo mirror passthrough ok=" + ok
                + " size=" + (ok ? f.length() : 0)
                + " delayMs=" + mainFirstFrameDelayMs + " durationMs=" + durationMs);
        return ok ? 0 : -2;
    }


    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) {
                for (File k : kids) deleteRecursive(k);
            }
        }
        f.delete();
    }

    @Override
    public synchronized void deleteRecordFiles() {
        stopSubFrames();
        for (int role : new int[]{ROLE_MAIN, ROLE_SUB}) {
            if (recProcs.get(role) != null) stopScreenRecordLocked(role);
            File f = new File(recordPath(role));
            if (f.exists()) f.delete();
            File pf = new File(recordPidPath(role));
            if (pf.exists()) pf.delete();
        }
        File subMp4 = new File(SUB_MP4_PATH);
        if (subMp4.exists()) subMp4.delete();
        DisplayMirrorEncoder dual = dualMirrorEncoder;
        dualMirrorEncoder = null;
        if (dual != null) {
            try {
                dual.stop();
            } catch (Throwable ignored) {
            }
        }
        stopDualMirrorAudio();
        File dualMp4 = new File(DUAL_MIRROR_MP4_PATH);
        if (dualMp4.exists()) dualMp4.delete();
        File dualAudio = new File(DUAL_MIRROR_AUDIO_PATH);
        if (dualAudio.exists()) dualAudio.delete();
        deleteRecursive(new File(SUB_FRAME_DIR));
    }
    public ParcelFileDescriptor capture(int role) {
        if (role != ROLE_MAIN && role != ROLE_SUB) {
            throw new IllegalArgumentException("bad role " + role);
        }
        try {
            final String id = resolveDisplayId(role);
            // 本机型 screencap 按“文件名扩展名”决定格式：.png 编码 PNG，其余扩展名输出原始 RGBA 帧；
            // 经 stdout 管道时会被当成 PNG。这里直接写 .raw 临时文件锁定 raw 格式，再以文件 PFD 返回，
            // 既省去 screencap 端 PNG 编码、App 端 PNG 解码的往返，也避免大帧跨进程管道截断。
            final File tmp = new File("/data/local/tmp", "rpdl_shot_" + role + ".raw");
            if (tmp.exists()) tmp.delete();
            Process p = new ProcessBuilder(
                    "/system/bin/screencap", "-d", id, tmp.getAbsolutePath()).start();

            final Process proc = p;
            final StringBuilder errBuf = new StringBuilder();
            Thread drain = new Thread(() -> {
                try (InputStream err = proc.getErrorStream()) {
                    byte[] b = new byte[1024];
                    int n;
                    while ((n = err.read(b)) != -1) {
                        if (errBuf.length() < 4000) {
                            errBuf.append(new String(b, 0, n));
                        }
                    }
                } catch (IOException ignored) {
                }
            });
            drain.setDaemon(true);
            drain.start();

            boolean finished;
            try {
                finished = p.waitFor(30, java.util.concurrent.TimeUnit.SECONDS);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                finished = false;
            }
            int code = finished ? p.exitValue() : -1;
            try {
                drain.join(1000);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
            long len = tmp.exists() ? tmp.length() : 0;
            if (len < 16 || code != 0) {
                Log.e(TAG, "screencap role=" + role + " id=" + id + " exit=" + code
                        + " bytes=" + len + " err=" + errBuf);
                throw new IOException("screencap failed code=" + code + " len=" + len);
            }
            Log.i(TAG, "screencap role=" + role + " id=" + id + " bytes=" + len);
            return ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}

