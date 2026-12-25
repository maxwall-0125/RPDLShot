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

    // code-20261223-36：副屏改为多路并行 raw screencap（临时文件放 /tmp）并即时转 JPEG 序列，
    // 停止后编码为 30fps 时间轴 sub.mp4；workers 为并发截帧路数。返回 0 启动成功，-1 失败。
    int startSubFrames(int workers, int timeLimitSec) = 9;

    // 停止副屏截帧并等待队列里已抓到的帧压缩收尾。
    void stopSubFrames() = 10;

    // 把副屏 JPEG 序列编码成与主屏时间轴对齐的 /data/local/tmp/rpdl_rec_sub.mp4。
    // mainFirstFrameDelayMs：主屏 screenrecord 从进程启动到 MP4 第一帧的估计延迟；
    // durationMs：主屏原始视频时长。返回 0 成功，负值失败。
    int buildSubVideo(long mainFirstFrameDelayMs, int durationMs) = 11;

    // 某路录制的起始 elapsedRealtime（毫秒），用于计算主/副屏时间轴偏移；未启动返回 0。
    long getRecordStartElapsedMs(int role) = 12;

    // code-20261224-08：在 shell 身份进程（拥有 CAPTURE_VIDEO_OUTPUT）中验证方案 A 双屏镜像虚拟屏。
    int startDualMirror(int width, int height, int fps, int bitrate, int mirrorDisplayId, String displayName) = 13;
    int stopDualMirror() = 14;
    ParcelFileDescriptor openDualMirrorFile() = 15;

    // code-20261225-01：系统内录验证——双屏镜像录制期间 shell 侧 REMOTE_SUBMIX 采集的 PCM 文件
    // （48kHz 立体声 16-bit 裸 PCM）。无音频文件/采集失败时返回 null。
    ParcelFileDescriptor openDualMirrorAudioFile() = 16;
    // 视频第一帧墙钟时间（elapsedRealtime），用于与音频起点对齐；未知返回 0。
    long getDualMirrorFirstFrameWallMs() = 17;
    // 内录音频起点墙钟时间（elapsedRealtime）；未启动返回 0。
    long getDualMirrorAudioStartWallMs() = 18;

    // code-20261225-11：悬浮球常驻看门狗。开启后由常驻的 shell 侧进程在应用被系统回收/划掉后
    // 自动 am start-foreground-service 拉起 FloatingBallService（需该服务 exported）。
    void setBallWatchdog(boolean enabled) = 19;
}

