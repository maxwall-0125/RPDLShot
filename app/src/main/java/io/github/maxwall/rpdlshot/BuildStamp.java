package io.github.maxwall.rpdlshot;

/**
 * 内部改动代码：每次改动递增，用于对应改动记录与备份快照，方便出问题时定位和一键回退。
 * 命名格式：yyyyMMdd-两位序号（同一天内每次改动 +1）。
 */
final class BuildStamp {

    /** 当前代码所对应的内部改动代码。 */
    static final String CODE = "20261222-03";

    /** 本代码对应的改动说明。 */
    static final String NOTE = "截图提速：PNG RGB 直写 + 多线程打包 + 复用像素缓冲 + zlib L1；App 内一键截图退后台等待 300→150ms";

    private BuildStamp() {
    }
}