package io.github.maxwall.rpdlshot;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 应用内更新检查：请求 GitHub Releases API（latest），解析最新正式版的版本号 / APK 资产 / 更新说明，
 * 与本地 BuildConfig.VERSION_CODE 比较。无 Gson 依赖，手写正则提取字段。
 *
 * versionCode 约定：发版时在 Release 正文里写一行 `versionCode=NN`（整数）；
 * 另可带 `md5=<32 位十六进制>` 供下载校验。解析不到 versionCode 时保守地不提示更新。
 */
public final class UpdateChecker {

    private static final String TAG = "RPDLShot";
    private static final String RELEASES_API =
            "https://api.github.com/repos/maxwall-0125/RPDLShot/releases/latest";
    private static final int CONNECT_TIMEOUT = 10_000;
    private static final int READ_TIMEOUT = 15_000;

    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    public interface Callback {
        /** 远端版本高于本地。 */
        void onUpdateAvailable(UpdateInfo info);

        /** 已是最新版本。 */
        void onUpToDate();

        /** 网络 / 解析 / 版本缺失等失败（静默降级，不打断使用）。 */
        void onError(String message);
    }

    private UpdateChecker() {
    }

    /** 后台线程发起检查，回调切主线程。 */
    public static void check(Context ctx, Callback cb) {
        final Context app = ctx.getApplicationContext();
        WORKER.execute(() -> {
            try {
                String json = httpGet(RELEASES_API);
                UpdateInfo info = parse(json);
                MAIN.post(() -> {
                    if (info == null) {
                        // 响应已成功，但缺少 versionCode 元数据或可用 APK 资产：保守视为无更新信息，不打扰用户。
                        Log.w(TAG, "release metadata incomplete (no versionCode/apk asset); treat as up-to-date");
                        safe(cb, cb::onUpToDate);
                    } else if (info.prerelease) {
                        safe(cb, cb::onUpToDate);
                    } else if (!info.isNewerThan(BuildConfig.VERSION_CODE)) {
                        safe(cb, cb::onUpToDate);
                    } else {
                        safe(cb, () -> cb.onUpdateAvailable(info));
                    }
                });
            } catch (Exception e) {
                Log.w(TAG, "update check failed", e);
                MAIN.post(() -> safe(cb, () -> cb.onError(app.getString(R.string.update_check_failed))));
            }
        });
    }

    private static void safe(Callback cb, Runnable r) {
        if (cb != null) r.run();
    }

    private static String httpGet(String urlStr) throws Exception {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(CONNECT_TIMEOUT);
            conn.setReadTimeout(READ_TIMEOUT);
            conn.setRequestProperty("Accept", "application/vnd.github+json");
            conn.setRequestProperty("User-Agent", "RPDLShot-update-checker");
            int code = conn.getResponseCode();
            InputStream in = code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream();
            if (in == null) throw new IllegalStateException("HTTP " + code);
            StringBuilder sb = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) sb.append(line).append('\n');
            }
            if (code < 200 || code >= 300) throw new IllegalStateException("HTTP " + code);
            return sb.toString();
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** 解析 Release JSON；缺少 versionCode / 可用 APK 资产时返回 null。 */
    static UpdateInfo parse(String json) {
        if (json == null || json.isEmpty()) return null;

        String tag = jsonString(json, "tag_name");
        String name = jsonString(json, "name");
        boolean prerelease = jsonBoolean(json, "prerelease");
        String body = jsonBody(json);

        // versionCode：正文 `versionCode=NN`
        Matcher vc = Pattern.compile("versionCode\\s*=\\s*(\\d+)").matcher(body == null ? "" : body);
        if (!vc.find()) return null;
        int versionCode = Integer.parseInt(vc.group(1));

        // md5：正文 `md5=<32hex>`（可选）
        String md5 = null;
        Matcher mm = Pattern.compile("md5\\s*=\\s*([0-9a-fA-F]{32})").matcher(body == null ? "" : body);
        if (mm.find()) md5 = mm.group(1).toLowerCase();

        // 按资产块精确配对 name / size / browser_download_url（避免与非 APK 资产的 size 错位）。
        List<String> apkNames = new ArrayList<>();
        List<String> apkUrls = new ArrayList<>();
        List<Long> apkSizes = new ArrayList<>();
        Matcher assetsM = Pattern.compile("\"assets\"\\s*:\\s*\\[(.*?)\\]\\s*,", Pattern.DOTALL)
                .matcher(json);
        if (assetsM.find()) {
            String[] blocks = assetsM.group(1).split("\\}\\s*,\\s*\\{");
            for (String block : blocks) {
                Matcher nm = Pattern.compile("\"name\"\\s*:\\s*\"([^\"]*\\.apk)\"").matcher(block);
                if (!nm.find()) continue;
                String aName = nm.group(1);
                Matcher um = Pattern.compile("\"browser_download_url\"\\s*:\\s*\"([^\"]*\\.apk)\"").matcher(block);
                String aUrl = um.find() ? um.group(1) : null;
                Matcher sm = Pattern.compile("\"size\"\\s*:\\s*(\\d+)").matcher(block);
                long aSize = sm.find() ? Long.parseLong(sm.group(1)) : -1;
                if (aUrl != null) {
                    apkNames.add(aName);
                    apkUrls.add(aUrl);
                    apkSizes.add(aSize);
                }
            }
        }

        int picked = -1;
        // 优先 release 包，其次 debug 包，最后任意 apk
        for (int order = 0; order < 2 && picked < 0; order++) {
            String needle = order == 0 ? "-release.apk" : "-debug.apk";
            for (int i = 0; i < apkNames.size(); i++) {
                if (apkNames.get(i).contains(needle)) { picked = i; break; }
            }
        }
        if (picked < 0 && !apkUrls.isEmpty()) picked = 0;
        if (picked < 0 || picked >= apkUrls.size()) return null;

        long size = apkSizes.get(picked);
        String versionName = (tag != null && !tag.isEmpty()) ? tag : name;
        String notes = cleanNotes(body);

        return new UpdateInfo(versionCode, versionName, apkUrls.get(picked), size, md5, notes, prerelease);
    }

    private static String jsonString(String json, String key) {
        Matcher m = Pattern.compile("\"" + key + "\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"")
                .matcher(json);
        return m.find() ? unescape(m.group(1)) : null;
    }

    private static boolean jsonBoolean(String json, String key) {
        Matcher m = Pattern.compile("\"" + key + "\"\\s*:\\s*(true|false)").matcher(json);
        return m.find() && "true".equals(m.group(1));
    }

    /** 抽取 body 字段；转义感知逐字符匹配，不依赖后续键名（body 内引号均为 \" 转义）。 */
    private static String jsonBody(String json) {
        Matcher m = Pattern.compile("\"body\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"")
                .matcher(json);
        return m.find() ? unescape(m.group(1)) : null;
    }

    private static String unescape(String s) {
        if (s == null) return null;
        return s.replace("\\n", "\n").replace("\\\"", "\"")
                .replace("\\\\", "\\").replace("\\r", "");
    }

    /** 说明文案：去掉 versionCode/md5 元数据行与 Markdown 标记，输出可读纯文本，截断到合理长度。 */
    private static String cleanNotes(String body) {
        if (body == null) return "";
        StringBuilder sb = new StringBuilder();
        for (String raw : body.split("\n")) {
            String line = stripMarkdown(raw);
            if (line == null) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(line);
        }
        String out = sb.toString().trim();
        if (out.length() > 600) out = out.substring(0, 600) + "…";
        return out;
    }

    /**
     * 轻量去除 GitHub Release 正文中的常见 Markdown 标记，转为弹窗可读纯文本；
     * 不引入 Markdown 渲染库。返回 null 表示该行应跳过（空行 / 分隔线 / 元数据行）。
     */
    private static String stripMarkdown(String raw) {
        String t = raw == null ? "" : raw.trim();
        if (t.isEmpty()) return null;
        // 元数据行（versionCode=NN / md5=…）不展示
        if (t.startsWith("versionCode=") || t.startsWith("md5=")) return null;
        // 分隔线（--- / *** / ___）整行跳过
        if (t.matches("(-{3,}|\\*{3,}|_{3,})")) return null;
        // 行首标题 # 序列
        t = t.replaceAll("^#{1,6}\\s*", "");
        // 链接 [text](url) -> 只保留 text
        t = t.replaceAll("\\[([^\\]]*)\\]\\([^)]*\\)", "$1");
        // 行内代码反引号
        t = t.replaceAll("`", "");
        // 加粗 **text** / 删除线 ~~text~~ / 斜体包裹 __text__ -> 保留文字
        t = t.replaceAll("\\*\\*([^*]*)\\*\\*", "$1");
        t = t.replaceAll("~~([^~]*)~~", "$1");
        t = t.replaceAll("__([^_]*)__", "$1");
        // 无序列表前缀 - / * / + -> •；有序列表前缀 1. / 1) -> •
        t = t.replaceAll("^[-*+]\\s+", "• ");
        t = t.replaceAll("^\\d+[.)]\\s+", "• ");
        // 清除残留的孤立 * 强调符号（先配对 ** 再清单个 *）
        t = t.replaceAll("\\*", "");
        t = t.trim();
        return t.isEmpty() ? null : t;
    }
}
