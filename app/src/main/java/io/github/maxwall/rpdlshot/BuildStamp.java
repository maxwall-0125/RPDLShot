package io.github.maxwall.rpdlshot;

/**
 * 内部改动代码：每次改动递增，用于对应改动记录与备份快照，方便出问题时定位和一键回退。
 * 命名格式：yyyyMMdd-两位序号（同一天内每次改动 +1）。
 */
final class BuildStamp {

    /** 当前代码所对应的内部改动代码。 */
    static final String CODE = "20261225-59";

    /** 本代码对应的改动说明。 */
    static final String NOTE = "基于 v1.7.3（code-20261225-58）：修复自定义功能开关收进菜单后自动关闭——开关型功能（真实光源/截图震动/自动复制等）改为按自身保存的开关状态生效，不依赖是否放在两个槽位中；换回菜单或再次选入槽位均保持上次打开/关闭状态；截图震动默认关闭（未开启过时不会随默认状态触发）";

    private BuildStamp() {
    }
}