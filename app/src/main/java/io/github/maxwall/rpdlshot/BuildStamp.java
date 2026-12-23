package io.github.maxwall.rpdlshot;

/**
 * 内部改动代码：每次改动递增，用于对应改动记录与备份快照，方便出问题时定位和一键回退。
 * 命名格式：yyyyMMdd-两位序号（同一天内每次改动 +1）。
 */
final class BuildStamp {

    /** 当前代码所对应的内部改动代码。 */
    static final String CODE = "20261223-34";

    /** 本代码对应的改动说明。 */
    static final String NOTE = "修复录屏合成慢与画面卡顿：硬解改用只含 mime/宽高/csd 的精简 MediaFormat 尝试，避免 QC2 完整元数据导致 coded.size err -22；录屏胶囊收紧到 76×30dp，只包住红点与计时文字并重置旧尺寸坐标；其余沿用 code-33";

    private BuildStamp() {
    }
}