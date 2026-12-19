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
}
