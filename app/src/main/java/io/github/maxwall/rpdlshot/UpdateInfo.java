package io.github.maxwall.rpdlshot;

/**
 * 一次 GitHub Release 的更新信息。
 *
 * @param versionCode 远端版本号（从 Release 正文 versionCode=NN 解析，用于与本地 BuildConfig.VERSION_CODE 比较）
 * @param versionName 远端版本名（tag_name，如 v1.5.9）
 * @param apkUrl      APK 资产直链（browser_download_url）
 * @param apkSize     APK 字节数（assets[].size），-1 表示缺失
 * @param apkMd5      APK MD5（从正文 md5=... 解析，可为空表示不校验摘要）
 * @param notes       更新说明（Release 正文节选，可为空）
 * @param prerelease  是否预发布（预发布不提示更新）
 */
public final class UpdateInfo {
    public final int versionCode;
    public final String versionName;
    public final String apkUrl;
    public final long apkSize;
    public final String apkMd5;
    public final String notes;
    public final boolean prerelease;

    public UpdateInfo(int versionCode, String versionName, String apkUrl,
                      long apkSize, String apkMd5, String notes, boolean prerelease) {
        this.versionCode = versionCode;
        this.versionName = versionName;
        this.apkUrl = apkUrl;
        this.apkSize = apkSize;
        this.apkMd5 = apkMd5;
        this.notes = notes;
        this.prerelease = prerelease;
    }

    /** 远端版本高于本地。 */
    public boolean isNewerThan(int localVersionCode) {
        return versionCode > localVersionCode;
    }
}
