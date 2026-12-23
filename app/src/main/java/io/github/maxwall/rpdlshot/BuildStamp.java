package io.github.maxwall.rpdlshot;

/**
 * 内部改动代码：每次改动递增，用于对应改动记录与备份快照，方便出问题时定位和一键回退。
 * 命名格式：yyyyMMdd-两位序号（同一天内每次改动 +1）。
 */
final class BuildStamp {

    /** 当前代码所对应的内部改动代码。 */
    static final String CODE = "20261223-35";

    /** 本代码对应的改动说明。 */
    static final String NOTE = "录屏回退低清低码率规格（1384×1704、30fps、6Mbps）以保证流畅解码与快速合成；录屏胶囊去掉青绿色外描边，贴边/非贴边不透明度提高到85%/95%并加深底色；其余沿用 code-34";

    private BuildStamp() {
    }
}