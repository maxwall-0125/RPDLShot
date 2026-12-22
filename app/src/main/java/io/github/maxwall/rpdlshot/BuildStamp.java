package io.github.maxwall.rpdlshot;

/**
 * 内部改动代码：每次改动递增，用于对应改动记录与备份快照，方便出问题时定位和一键回退。
 * 命名格式：yyyyMMdd-两位序号（同一天内每次改动 +1）。
 */
final class BuildStamp {

    /** 当前代码所对应的内部改动代码。 */
    static final String CODE = "20261222-01";

    /** 本代码对应的改动说明。 */
    static final String NOTE = "带壳底图整体放大至 2768×3408，两块屏幕接近原始分辨率贴入";

    private BuildStamp() {
    }
}