package io.github.maxwall.rpdlshot;

/**
 * 内部改动代码：每次改动递增，用于对应改动记录与备份快照，方便出问题时定位和一键回退。
 * 命名格式：yyyyMMdd-两位序号（同一天内每次改动 +1）。
 */
final class BuildStamp {

    /** 当前代码所对应的内部改动代码。 */
    static final String CODE = "20261223-27";

    /** 本代码对应的改动说明。 */
    static final String NOTE = "桌面图标背景色由 #2A4664 改为白色 #FFFFFF";

    private BuildStamp() {
    }
}