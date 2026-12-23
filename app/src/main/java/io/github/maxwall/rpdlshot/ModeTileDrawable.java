package io.github.maxwall.rpdlshot;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

/**
 * 20261223-16：截图模式选项卡背景。
 * 白底圆角、去掉四周描边；选中时右上角叠加青绿底白色对勾徽标，样式与外壳颜色一致。
 */
public class ModeTileDrawable extends Drawable {

    private static final float RADIUS_DP = 14f;
    private static final float BADGE_SIZE_DP = 13f;
    // 20261223-18：与外壳颜色对勾所在的水平线对齐（比原先下移 3dp）
    private static final float BADGE_MARGIN_DP = 7f;
    private static final float CHECK_STROKE_DP = 1.8f;
    // 20261223-17：62dp 模式图标的可见右缘约在中心 +27dp，对勾左缘紧贴该处
    private static final float BADGE_CENTER_OFFSET_X_DP = 32.5f;

    private final boolean selected;
    private final float density;
    private final int accentColor;
    private final int normalStrokeColor;

    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint badgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint checkPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final Path checkPath = new Path();

    public ModeTileDrawable(boolean selected, float density, int accentColor, int normalStrokeColor) {
        this.selected = selected;
        this.density = density;
        this.accentColor = accentColor;
        this.normalStrokeColor = normalStrokeColor;
    }

    @Override
    public void draw(Canvas canvas) {
        Rect b = getBounds();
        if (b.width() <= 0 || b.height() <= 0) {
            return;
        }
        float radius = RADIUS_DP * density;
        rect.set(b.left, b.top, b.right, b.bottom);
        float r = radius;

        fillPaint.setStyle(Paint.Style.FILL);
        fillPaint.setColor(Color.WHITE);
        canvas.drawRoundRect(rect, r, r, fillPaint);

        if (selected) {
            float badgeSize = BADGE_SIZE_DP * density;
            float margin = BADGE_MARGIN_DP * density;
            // 20261223-17：右上角对勾紧挨图标，而不是贴选项卡外角
            float cx = b.exactCenterX() + BADGE_CENTER_OFFSET_X_DP * density;
            float cy = b.top + margin + badgeSize / 2f;
            badgePaint.setStyle(Paint.Style.FILL);
            badgePaint.setColor(accentColor);
            canvas.drawCircle(cx, cy, badgeSize / 2f, badgePaint);

            checkPath.reset();
            checkPath.moveTo(cx - badgeSize * 0.21f, cy + badgeSize * 0.02f);
            checkPath.lineTo(cx - badgeSize * 0.05f, cy + badgeSize * 0.18f);
            checkPath.lineTo(cx + badgeSize * 0.22f, cy - badgeSize * 0.17f);
            checkPaint.setStyle(Paint.Style.STROKE);
            checkPaint.setStrokeWidth(CHECK_STROKE_DP * density);
            checkPaint.setStrokeCap(Paint.Cap.ROUND);
            checkPaint.setStrokeJoin(Paint.Join.ROUND);
            checkPaint.setColor(Color.WHITE);
            canvas.drawPath(checkPath, checkPaint);
        }
    }

    @Override
    public void setAlpha(int alpha) {
    }

    @Override
    public void setColorFilter(ColorFilter colorFilter) {
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}