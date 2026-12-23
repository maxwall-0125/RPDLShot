package io.github.maxwall.rpdlshot;

/**
 * 内部改动代码：每次改动递增，用于对应改动记录与备份快照，方便出问题时定位和一键回退。
 * 命名格式：yyyyMMdd-两位序号（同一天内每次改动 +1）。
 */
final class BuildStamp {

    /** 当前代码所对应的内部改动代码。 */
    static final String CODE = "20261224-02";

    /** 本代码对应的改动说明。 */
    static final String NOTE = "Release v1.7.1α（versionCode 41）：带壳上下屏录屏、录屏胶囊不入画与双悬浮窗互斥正式上线；其余沿用code-20261224-01";

    private BuildStamp() {
    }
}