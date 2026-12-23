package io.github.maxwall.rpdlshot;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

/**
 * 20261223-14：外壳颜色缩略图卡片底（仅白底圆角）。
 * 描边与对勾徽标统一由上层 ThumbDrawable 绘制，避免被缩略图白底遮住。
 */
public class ColorTileDrawable extends Drawable {

    private static final float RADIUS_DP = 12f;

    private final float density;
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();

    public ColorTileDrawable(float density) {
        this.density = density;
    }

    @Override
    public void draw(Canvas canvas) {
        Rect b = getBounds();
        if (b.width() <= 0 || b.height() <= 0) {
            return;
        }
        rect.set(b.left, b.top, b.right, b.bottom);
        fillPaint.setStyle(Paint.Style.FILL);
        fillPaint.setColor(Color.WHITE);
        float r = RADIUS_DP * density;
        canvas.drawRoundRect(rect, r, r, fillPaint);
    }

    @Override
    public void setAlpha(int alpha) {
        // 整块透明度由 RadioButton 的 View alpha 统一控制。
    }

    @Override
    public void setColorFilter(ColorFilter colorFilter) {
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}