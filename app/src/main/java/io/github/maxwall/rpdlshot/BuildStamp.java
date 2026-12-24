package io.github.maxwall.rpdlshot;

/**
 * 内部改动代码：每次改动递增，用于对应改动记录与备份快照，方便出问题时定位和一键回退。
 * 命名格式：yyyyMMdd-两位序号（同一天内每次改动 +1）。
 */
final class BuildStamp {

    /** 当前代码所对应的内部改动代码。 */
    static final String CODE = "20261224-07";

    /** 本代码对应的改动说明。 */
    static final String NOTE = "修复下屏开头黑屏：合成副屏流时从裁剪点之前的关键帧开始解码，不再跳过关键帧；撤掉临时预卷与调试输出";

    private BuildStamp() {
    }
}