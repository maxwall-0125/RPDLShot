package io.github.maxwall.rpdlshot;

/**
 * 内部改动代码：每次改动递增，用于对应改动记录与备份快照，方便出问题时定位和一键回退。
 * 命名格式：yyyyMMdd-两位序号（同一天内每次改动 +1）。
 */
final class BuildStamp {

    /** 当前代码所对应的内部改动代码。 */
    static final String CODE = "20261224-13";

    /** 本代码对应的改动说明。 */
    static final String NOTE = "Release v1.7.1γ（versionCode 51）：录屏胶囊长按菜单新增「高分辨率」2160×2660 / 30fps 成片选项（录制规格不变，合成时长增加）；截屏悬浮球长按菜单新增「真实光源」开关（默认关闭，关闭时截图与录屏成片均不绘制屏幕显示区域高光，开启恢复原有高光）";

    private BuildStamp() {
    }
}