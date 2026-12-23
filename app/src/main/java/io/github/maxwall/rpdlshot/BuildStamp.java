package io.github.maxwall.rpdlshot;

/**
 * 内部改动代码：每次改动递增，用于对应改动记录与备份快照，方便出问题时定位和一键回退。
 * 命名格式：yyyyMMdd-两位序号（同一天内每次改动 +1）。
 */
final class BuildStamp {

    /** 当前代码所对应的内部改动代码。 */
    static final String CODE = "20261223-31";

    /** 本代码对应的改动说明。 */
    static final String NOTE = "界面回到 v1.7.1；录屏入口隐藏到左上 rpdlshot 标题点击弹出新录屏悬浮球（计时/合成进度）；合成修复上下屏流错位与帧同步";

    private BuildStamp() {
    }
}