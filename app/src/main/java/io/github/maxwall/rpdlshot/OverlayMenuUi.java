package io.github.maxwall.rpdlshot;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * code-20261225-31：悬浮球 / 录屏胶囊长按菜单的公共卡片样式，
 * 对齐主界面「自定义功能」弹窗（白底圆角卡 + 强调色竖条标题 + 浅灰磁贴）。
 */
final class OverlayMenuUi {
    static final int CARD_BG = 0xFFFFFFFF;
    static final int CARD_STROKE = 0xFFE3E7EE;
    static final int ROW_DIVIDER = 0xFFECEFF3;
    static final int TEXT_TITLE = 0xFF1A2230;
    static final int TEXT_BODY = 0xFF333D4D;
    static final int TEXT_SUB = 0xFF5C6675;
    static final int TEXT_HINT = 0xFF8A93A3;
    static final int ACCENT = 0xFF1F9E8C;
    static final int ACCENT_DARK = 0xFF1F8F82;
    static final int TILE_BG = 0xFFF4F6FA;
    static final int TILE_SELECTED_BG = 0xFFE9F7F4;
    static final int GHOST_STROKE = 0xFFCFD7E3;

    private OverlayMenuUi() {
    }

    static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    static LinearLayout newCard(Context c) {
        LinearLayout root = new LinearLayout(c);
        root.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(CARD_BG);
        bg.setCornerRadius(dp(c, 20));
        bg.setStroke(dp(c, 1), CARD_STROKE);
        root.setBackground(bg);
        root.setPadding(dp(c, 14), dp(c, 12), dp(c, 14), dp(c, 12));
        return root;
    }

    static LinearLayout newHeader(Context c, CharSequence title, Runnable onClose) {
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        View bar = new View(c);
        GradientDrawable barBg = new GradientDrawable();
        barBg.setColor(ACCENT);
        barBg.setCornerRadius(dp(c, 2));
        bar.setBackground(barBg);
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(dp(c, 4), dp(c, 16));
        barLp.rightMargin = dp(c, 8);
        row.addView(bar, barLp);

        TextView tv = new TextView(c);
        tv.setText(title);
        tv.setTextColor(TEXT_TITLE);
        tv.setTextSize(16);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setSingleLine(true);
        row.addView(tv, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        if (onClose != null) {
            TextView close = new TextView(c);
            close.setText("✕");
            close.setTextColor(TEXT_HINT);
            close.setTextSize(14);
            close.setGravity(Gravity.CENTER);
            close.setClickable(true);
            close.setFocusable(true);
            close.setOnClickListener(v -> onClose.run());
            int size = dp(c, 26);
            row.addView(close, new LinearLayout.LayoutParams(size, size));
        }
        return row;
    }

    static LinearLayout newRow(Context c) {
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        return row;
    }

    /**
     * 磁贴卡片：单行高 42dp；带副文案时建议高 56dp。
     * 选中态与自定义菜单一致：浅青底 + 青绿描边 + 粗体 + 右侧 ✓。
     */
    static View newTile(Context c, int iconRes, CharSequence title, CharSequence sub,
                        boolean selected, Runnable onClick) {
        boolean twoLine = sub != null && sub.length() > 0;
        LinearLayout tile = new LinearLayout(c);
        tile.setOrientation(LinearLayout.HORIZONTAL);
        tile.setGravity(Gravity.CENTER_VERTICAL);
        tile.setPadding(dp(c, 10), 0, dp(c, 8), 0);
        tile.setClickable(true);
        tile.setFocusable(true);

        GradientDrawable content = new GradientDrawable();
        content.setColor(selected ? TILE_SELECTED_BG : TILE_BG);
        content.setCornerRadius(dp(c, 11));
        if (selected) {
            content.setStroke(dp(c, 1), ACCENT);
        }
        RippleDrawable ripple = new RippleDrawable(
                ColorStateList.valueOf(0x261F9E8C), content, null);
        tile.setBackground(ripple);
        tile.setOnClickListener(v -> onClick.run());

        ImageView icon = new ImageView(c);
        icon.setImageResource(iconRes);
        icon.setColorFilter(selected ? ACCENT_DARK : TEXT_SUB);
        tile.addView(icon, new LinearLayout.LayoutParams(dp(c, 18), dp(c, 18)));

        LinearLayout texts = new LinearLayout(c);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams textsLp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        textsLp.leftMargin = dp(c, 8);
        tile.addView(texts, textsLp);

        TextView label = new TextView(c);
        label.setText(title);
        label.setTextColor(selected ? ACCENT_DARK : TEXT_BODY);
        label.setTextSize(twoLine ? 13 : 12);
        label.setTypeface(selected ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        label.setSingleLine(true);
        texts.addView(label, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        if (twoLine) {
            TextView desc = new TextView(c);
            desc.setText(sub);
            desc.setTextColor(selected ? 0xCC1F8F82 : TEXT_HINT);
            desc.setTextSize(11);
            desc.setSingleLine(true);
            desc.setPadding(0, dp(c, 1), 0, 0);
            texts.addView(desc, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT));
        }

        if (selected) {
            TextView check = new TextView(c);
            check.setText("✓");
            check.setTextColor(ACCENT_DARK);
            check.setTextSize(13);
            check.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams checkLp = new LinearLayout.LayoutParams(
                    dp(c, 16), LinearLayout.LayoutParams.WRAP_CONTENT);
            checkLp.leftMargin = dp(c, 4);
            tile.addView(check, checkLp);
        }
        return tile;
    }

    /** 底部通栏虚线轻操作项（如「关闭悬浮球」），与自定义弹窗清空项同款。 */
    static View newDashedTile(Context c, int iconRes, CharSequence title, Runnable onClick) {
        LinearLayout tile = new LinearLayout(c);
        tile.setOrientation(LinearLayout.HORIZONTAL);
        tile.setGravity(Gravity.CENTER);
        tile.setPadding(dp(c, 10), 0, dp(c, 10), 0);
        tile.setClickable(true);
        tile.setFocusable(true);

        GradientDrawable content = new GradientDrawable();
        content.setColor(0x00000000);
        content.setCornerRadius(dp(c, 11));
        content.setStroke(dp(c, 1), GHOST_STROKE, dp(c, 4), dp(c, 3));
        RippleDrawable ripple = new RippleDrawable(
                ColorStateList.valueOf(0x1F1F9E8C), content, null);
        tile.setBackground(ripple);
        tile.setOnClickListener(v -> onClick.run());

        ImageView icon = new ImageView(c);
        icon.setImageResource(iconRes);
        icon.setColorFilter(TEXT_HINT);
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(c, 15), dp(c, 15));
        iconLp.rightMargin = dp(c, 6);
        tile.addView(icon, iconLp);

        TextView label = new TextView(c);
        label.setText(title);
        label.setTextColor(TEXT_HINT);
        label.setTextSize(12);
        label.setSingleLine(true);
        tile.addView(label, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        return tile;
    }
}