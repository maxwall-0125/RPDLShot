package io.github.maxwall.rpdlshot;

import android.os.ParcelFileDescriptor;
import android.util.Log;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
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
        System.exit(0);
    }

    /**
     * 经 Shizuku shell 进程执行 {@code pm install -r <apk>} 覆盖安装更新包。
     * 由 UserService（shell 身份）调用；实际安装由 system_server 完成，可读应用私有目录。
     *
     * @return 0 安装成功；1 pm 退出码非 0；2 输出未确认 Success；-1 异常
     */
    @Override
    public int installApk(String apkPath) {
        Process p = null;
        try {
            p = new ProcessBuilder("pm", "install", "-r", apkPath).start();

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
                Log.e(TAG, "pm install timeout: " + apkPath);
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
            if (p != null) p.destroy();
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

    public ParcelFileDescriptor capture(int role) {
        if (role != ROLE_MAIN && role != ROLE_SUB) {
            throw new IllegalArgumentException("bad role " + role);
        }
        try {
            final String id = resolveDisplayId(role);
            ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
            new Thread(() -> {
                Process p = null;
                try (OutputStream out = new ParcelFileDescriptor.AutoCloseOutputStream(pipe[1])) {
                    p = new ProcessBuilder("/system/bin/screencap", "-p", "-d", id).start();
                    final Process proc = p;

                    // 单独排空 stderr 并留存少量内容，避免管道写满阻塞，同时便于失败时排障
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

                    long total = 0;
                    try (InputStream in = p.getInputStream()) {
                        byte[] buf = new byte[32768];
                        int n;
                        while ((n = in.read(buf)) != -1) {
                            out.write(buf, 0, n);
                            total += n;
                        }
                    }

                    int code;
                    try {
                        code = p.waitFor();
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        code = -1;
                    }
                    try {
                        drain.join(1000);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                    }

                    if (total == 0 || code != 0) {
                        Log.e(TAG, "screencap role=" + role + " id=" + id + " exit=" + code
                                + " bytes=" + total + " err=" + errBuf);
                    } else {
                        Log.i(TAG, "screencap role=" + role + " id=" + id + " bytes=" + total);
                    }
                } catch (Exception e) {
                    Log.e(TAG, "capture failed role=" + role + " id=" + id, e);
                } finally {
                    if (p != null) p.destroy();
                }
            }, "screencap-" + role).start();
            return pipe[0];
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
