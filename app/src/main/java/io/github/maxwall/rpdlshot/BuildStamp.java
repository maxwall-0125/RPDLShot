package io.github.maxwall.rpdlshot;

/**
 * 内部改动代码：每次改动递增，用于对应改动记录与备份快照，方便出问题时定位和一键回退。
 * 命名格式：yyyyMMdd-两位序号（同一天内每次改动 +1）。
 */
final class BuildStamp {

    /** 当前代码所对应的内部改动代码。 */
    static final String CODE = "20261224-23";

    /** 本代码对应的改动说明。 */
    static final String NOTE = "正式版 v1.7.1δ（versionCode 52）：主界面「版本」及五个开关选项前新增灰色简约线性小图标，底部说明卡「下拉通知栏」「保存到」图标灰色并与上方图标左对齐；移除独立「检查更新」「自动检查」入口，改为单击青绿色版本号检查更新、长按切换自动检查更新；头部 Shizuku 就绪态简化为灰色「Shizuku 已就绪」，未运行红色与未授权橙色保持不变";

    private BuildStamp() {
    }
}