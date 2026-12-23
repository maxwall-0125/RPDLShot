package io.github.maxwall.rpdlshot;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

/**
 * 外壳颜色块背景：支持纯色 / 水晶渐变、选中描边，以及选中时右上角的白色圆形对勾徽标。
 * 使用 Canvas 绘制，避免 TextView 背景无法在角标位置叠加对勾的限制。
 */
public class ColorChipDrawable extends Drawable {

    private static final float RADIUS_DP = 12f;
    private static final float STROKE_SELECTED_DP = 2f;
    private static final float STROKE_NORMAL_DP = 1f;
    private static final float BADGE_SIZE_DP = 14f;
    private static final float BADGE_MARGIN_DP = 3.5f;
    private static final float CHECK_STROKE_DP = 1.8f;

    private final int solidColor;
    private final int[] gradientColors;
    private final boolean selected;
    private final float density;
    private final int accentColor;
    private final int normalStrokeColor;

    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint badgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint checkPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final RectF shaderBounds = new RectF();
    private final Path checkPath = new Path();
    private Shader shader;

    public ColorChipDrawable(int solidColor, int[] gradientColors, boolean selected,
                             float density, int accentColor, int normalStrokeColor) {
        this.solidColor = solidColor;
        this.gradientColors = gradientColors;
        this.selected = selected;
        this.density = density;
        this.accentColor = accentColor;
        this.normalStrokeColor = normalStrokeColor;
    }

    @Override
    protected void onBoundsChange(Rect bounds) {
        shader = null;
    }

    @Override
    public void draw(Canvas canvas) {
        Rect b = getBounds();
        if (b.width() <= 0 || b.height() <= 0) {
            return;
        }
        float radius = RADIUS_DP * density;
        float strokeW = (selected ? STROKE_SELECTED_DP : STROKE_NORMAL_DP) * density;
        float inset = strokeW / 2f;
        rect.set(b.left + inset, b.top + inset, b.right - inset, b.bottom - inset);
        float r = Math.max(0f, radius - inset);

        if (gradientColors != null && gradientColors.length >= 2) {
            if (shader == null || !shaderBounds.equals(rect)) {
                shader = new LinearGradient(rect.left, rect.top, rect.right, rect.bottom,
                        gradientColors, null, Shader.TileMode.CLAMP);
                shaderBounds.set(rect);
            }
            fillPaint.setShader(shader);
        } else {
            fillPaint.setShader(null);
            fillPaint.setColor(solidColor);
        }
        canvas.drawRoundRect(rect, r, r, fillPaint);

        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeWidth(strokeW);
        strokePaint.setColor(selected ? accentColor : normalStrokeColor);
        canvas.drawRoundRect(rect, r, r, strokePaint);

        if (selected) {
            float badgeSize = BADGE_SIZE_DP * density;
            float margin = BADGE_MARGIN_DP * density;
            float cx = b.right - margin - badgeSize / 2f;
            float cy = b.top + margin + badgeSize / 2f;
            badgePaint.setStyle(Paint.Style.FILL);
            badgePaint.setColor(Color.WHITE);
            canvas.drawCircle(cx, cy, badgeSize / 2f, badgePaint);

            checkPath.reset();
            checkPath.moveTo(cx - badgeSize * 0.21f, cy + badgeSize * 0.02f);
            checkPath.lineTo(cx - badgeSize * 0.05f, cy + badgeSize * 0.18f);
            checkPath.lineTo(cx + badgeSize * 0.22f, cy - badgeSize * 0.17f);
            checkPaint.setStyle(Paint.Style.STROKE);
            checkPaint.setStrokeWidth(CHECK_STROKE_DP * density);
            checkPaint.setStrokeCap(Paint.Cap.ROUND);
            checkPaint.setStrokeJoin(Paint.Join.ROUND);
            checkPaint.setColor(accentColor);
            canvas.drawPath(checkPath, checkPaint);
        }
    }

    @Override
    public void setAlpha(int alpha) {
        // 整块透明度由 RadioButton 的 View alpha 统一控制。
    }

    @Override
    public void setColorFilter(ColorFilter colorFilter) {
        // 颜色由外壳色卡决定，不受外部滤镜影响。
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}