package io.github.maxwall.rpdlshot;

import android.os.ParcelFileDescriptor;

interface ICapture {
    void destroy() = 16777114;

    // role: 0 = 主屏(1920x1080, 16:9)，1 = 副屏(1280x960, 4:3)
    ParcelFileDescriptor capture(int role) = 1;

    // 经 Shizuku shell 进程执行 pm install -r 覆盖安装更新包；返回 0 成功，非 0 失败。
    int installApk(String apkPath) = 2;

    // 经 shell 身份收起通知栏 / 快捷设置面板（cmd statusbar collapse），避免把 QS 面板截进图里。
    void collapsePanel() = 3;

    // 预热：提前解析两块物理屏的 SurfaceFlinger display id 并填入缓存，省去首次截图时的 dumpsys display 开销。
    void prepare() = 4;

    // code-20261223-29：双屏硬录（screenrecord 原生写入 /data/local/tmp/rpdl_rec_<role>.mp4）
    // 返回 0 启动成功，-1 失败。
    int startScreenRecord(int role, int bitRate, int timeLimitSec) = 5;

    // 向 screenrecord 发送 SIGINT 并等待其写完 MP4；返回退出码，-1 表示无进程/异常。
    int stopScreenRecord(int role) = 6;

    // 打开录好的原始视频文件供 App 侧 MediaExtractor 读取。
    ParcelFileDescriptor openRecordFile(int role) = 7;

    // 删除 /data/local/tmp 下两路临时录屏文件。
    void deleteRecordFiles() = 8;
}

