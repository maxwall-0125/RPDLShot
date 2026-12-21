package io.github.maxwall.rpdlshot;

/**
 * 内部改动代码：每次改动递增，用于对应改动记录与备份快照，方便出问题时定位和一键回退。
 * 命名格式：yyyyMMdd-两位序号（同一天内每次改动 +1）。
 */
final class BuildStamp {

    /** 当前代码所对应的内部改动代码。 */
    static final String CODE = "20261221-04";

    /** 本代码对应的改动说明。 */
    static final String NOTE = "黑色外壳 v27 与紫色外壳重制 v10 接入，黑色/紫色外壳开放可选（紫色资产替换为实色重制版）";

    private BuildStamp() {
    }
}