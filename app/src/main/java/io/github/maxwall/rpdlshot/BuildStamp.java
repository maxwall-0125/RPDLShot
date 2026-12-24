package io.github.maxwall.rpdlshot;

/**
 * 内部改动代码：每次改动递增，用于对应改动记录与备份快照，方便出问题时定位和一键回退。
 * 命名格式：yyyyMMdd-两位序号（同一天内每次改动 +1）。
 */
final class BuildStamp {

    /** 当前代码所对应的内部改动代码。 */
    static final String CODE = "20261224-09";

    /** 本代码对应的改动说明。 */
    static final String NOTE = "切换方案A：Shizuku shell 身份创建 1920×2040 双屏镜像虚拟屏单路硬录，停止后单路解码裁出上下屏并套壳合成（code07 双路方案留作回退基线）";

    private BuildStamp() {
    }
}