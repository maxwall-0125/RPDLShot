package io.github.maxwall.rpdlshot;

/**
 * 内部改动代码：每次改动递增，用于对应改动记录与备份快照，方便出问题时定位和一键回退。
 * 命名格式：yyyyMMdd-两位序号（同一天内每次改动 +1）。
 */
final class BuildStamp {

    /** 当前代码所对应的内部改动代码。 */
    static final String CODE = "20261223-33";

    /** 本代码对应的改动说明。 */
    static final String NOTE = "修复停止录屏后合成失败（主屏硬解 configure 失败时自动回退软件解码；probe 后重开主屏 fd）；录屏胶囊去掉 FLAG_SECURE 避免成品顶部出现黑块，并迁移旧圆球坐标到新胶囊默认位；其余沿用 code-32：主屏 screenrecord + 副屏 screencap 截帧、立即截图位置恢复、132×52dp 低透明度录屏胶囊";

    private BuildStamp() {
    }
}