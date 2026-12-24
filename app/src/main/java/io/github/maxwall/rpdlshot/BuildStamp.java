package io.github.maxwall.rpdlshot;

/**
 * 内部改动代码：每次改动递增，用于对应改动记录与备份快照，方便出问题时定位和一键回退。
 * 命名格式：yyyyMMdd-两位序号（同一天内每次改动 +1）。
 */
final class BuildStamp {

    /** 当前代码所对应的内部改动代码。 */
    static final String CODE = "20261224-10";

    /** 本代码对应的改动说明。 */
    static final String NOTE = "Release v1.7.1β（versionCode 50）：录屏切换方案A单路双屏镜像硬录；修复下屏开头黑屏；录屏合成后新增分享气泡；说明 RP Duo Lite 性能限制，暂不启用 60fps / 2768×3408 成片";

    private BuildStamp() {
    }
}