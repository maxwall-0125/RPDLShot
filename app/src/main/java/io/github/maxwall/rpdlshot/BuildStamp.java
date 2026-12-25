package io.github.maxwall.rpdlshot;

/**
 * 内部改动代码：每次改动递增，用于对应改动记录与备份快照，方便出问题时定位和一键回退。
 * 命名格式：yyyyMMdd-两位序号（同一天内每次改动 +1）。
 */
final class BuildStamp {

    /** 当前代码所对应的内部改动代码。 */
    static final String CODE = "20261225-19";

    /** 本代码对应的改动说明。 */
    static final String NOTE = "正式版 v1.7.2（versionCode 53）：界面精简为 2 张主卡 + 透明页脚，移除底部「立即截图」与「游戏内悬浮球」开关；打开应用自动启动悬浮截图前台服务，关闭应用后悬浮球独立常驻（stopWithTask=false + 看门狗兜底），首次进入弹窗引导开启悬浮球；四个开关选项统一为 4 字（带壳合成 / 仅存合成 / 悬浮截图 / 截图音效），副文案与底部说明默认隐藏、点击对应小图标时在主文案后短暂显示；小图标增加按压反馈，Shizuku 就绪态由标题首字母 R 的青绿色表示；录屏新增系统内录并修复录屏时掌机声音被降低的问题";

    private BuildStamp() {
    }
}