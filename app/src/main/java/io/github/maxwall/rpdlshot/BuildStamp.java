package io.github.maxwall.rpdlshot;

/**
 * 内部改动代码：每次改动递增，用于对应改动记录与备份快照，方便出问题时定位和一键回退。
 * 命名格式：yyyyMMdd-两位序号（同一天内每次改动 +1）。
 */
final class BuildStamp {

    /** 当前代码所对应的内部改动代码。 */
    static final String CODE = "20261227-01";

    /** 本代码对应的改动说明。 */
    static final String NOTE = "Release RPDLShot v1.7.5：页脚图标收进半透明胶囊、右下角版本号改小写 v；小恐龙 1:1 复刻原版造型、原版手感（可变跳高/空中速降/下蹲）与分块判定、死亡定格与惊讶眼；四款小游戏统一新增 HI 最高分";

    private BuildStamp() {
    }
}