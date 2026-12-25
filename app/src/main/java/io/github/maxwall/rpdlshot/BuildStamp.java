package io.github.maxwall.rpdlshot;

/**
 * 内部改动代码：每次改动递增，用于对应改动记录与备份快照，方便出问题时定位和一键回退。
 * 命名格式：yyyyMMdd-两位序号（同一天内每次改动 +1）。
 */
final class BuildStamp {

    /** 当前代码所对应的内部改动代码。 */
    static final String CODE = "20261225-78";

    /** 本代码对应的改动说明。 */
    static final String NOTE = "Release RPDLShot v1.7.4：新增黑白像素打方块与贪吃蛇，四页小游戏循环切换，模式图标外沿与内部实体化不可触碰";

    private BuildStamp() {
    }
}