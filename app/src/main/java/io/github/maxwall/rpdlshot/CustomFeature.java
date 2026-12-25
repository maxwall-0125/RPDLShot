package io.github.maxwall.rpdlshot;

/**
 * code-20261225-27：左卡两个「自定义功能」槽位的候选功能定义。
 * code-20261225-30：接入「真实光源」；「截图延时」「截图震动」已经实际生效，
 * code-20261225-55：「自动复制」已接入截图流程（成功后写入系统剪贴板）；
 * 其余开关型功能目前仍为选择界面与控件展示。
 */
final class CustomFeature {
    static final String NONE = "none";
    static final String DELAY = "delay";
    static final String REAL_LIGHT = "real_light";
    static final String BOOT = "boot";
    static final String VIBRATE = "vibrate";
    static final String COPY = "copy";
    static final String TIMESTAMP = "timestamp";
    static final String JPEG = "jpeg";
    static final int TYPE_NONE = 0;
    static final int TYPE_SWITCH = 1;
    static final int TYPE_SLIDER = 2;
    static final int SLIDER_MAX = 5;
    static final int DELAY_DEFAULT = 3;
    /**
     * 列表顺序：已命名功能在前，「自定义（不显示）」在最后用于清空槽位。
     * 弹窗使用两列小卡片布局，NONE 独占最后一行。
     */
    static final String[] IDS = {
            DELAY, REAL_LIGHT, VIBRATE, BOOT, COPY, JPEG, NONE
    };

    private CustomFeature() {
    }

    static boolean isValid(String id) {
        if (id == null) {
            return false;
        }
        for (String s : IDS) {
            if (s.equals(id)) {
                return true;
            }
        }
        return false;
    }

    static int typeOf(String id) {
        if (DELAY.equals(id)) {
            return TYPE_SLIDER;
        }
        if (REAL_LIGHT.equals(id) || BOOT.equals(id) || VIBRATE.equals(id) || COPY.equals(id)
                || TIMESTAMP.equals(id) || JPEG.equals(id)) {
            return TYPE_SWITCH;
        }
        return TYPE_NONE;
    }

    static int labelRes(String id) {
        if (DELAY.equals(id)) return R.string.custom_delay;
        if (REAL_LIGHT.equals(id)) return R.string.custom_real_light;
        if (BOOT.equals(id)) return R.string.custom_boot;
        if (VIBRATE.equals(id)) return R.string.custom_vibrate;
        if (COPY.equals(id)) return R.string.custom_copy;
        if (TIMESTAMP.equals(id)) return R.string.custom_timestamp;
        if (JPEG.equals(id)) return R.string.custom_jpeg;
        return R.string.custom_slot_none;
    }

    static int iconRes(String id) {
        if (DELAY.equals(id)) return R.drawable.ic_opt_delay;
        if (REAL_LIGHT.equals(id)) return R.drawable.ic_opt_light;
        if (BOOT.equals(id)) return R.drawable.ic_opt_power;
        if (VIBRATE.equals(id)) return R.drawable.ic_opt_vibrate;
        if (COPY.equals(id)) return R.drawable.ic_hint_copy;
        if (TIMESTAMP.equals(id)) return R.drawable.ic_opt_timestamp;
        if (JPEG.equals(id)) return R.drawable.ic_opt_only_image;
        return R.drawable.ic_opt_custom;
    }

    static boolean defaultOn(String id) {
        // code-20261225-57：按需求「默认开启即复制」——「自动复制」未手动设置过时默认开启（截图与录屏共用）
        // code-20261225-59：开关型功能收进自定义菜单后仍需保持自身开关状态；「截图震动」默认关闭，避免从未开启时随默认状态触发
        return COPY.equals(id);
    }

    static int defaultSliderValue(String id) {
        return DELAY.equals(id) ? DELAY_DEFAULT : 0;
    }
}