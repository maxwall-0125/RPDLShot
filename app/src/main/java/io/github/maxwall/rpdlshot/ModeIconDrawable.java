package io.github.maxwall.rpdlshot;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.PathEffect;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

/**
 * 截图模式图标：统一的 Retroid Pocket Duo Lite 正面简笔线稿。
 *
 * 几何基于 32×32 viewBox：
 * - 上盖 + 底座双层外框（「上下双屏」外框随带壳开关在实线/虚线间切换；单屏模式恒为虚线）
 * - 上 16:9 / 下 4:3 屏幕（当前模式对应的屏幕高亮，另一块屏幕弱化为浅灰）
 * - 左侧十字键、左右摇杆、右侧 ABXY 四点
 *
 * 使用 Android Canvas 绘制，因此可以原生支持虚线外框，并在任意 dp 尺寸下保持清晰。
 */
public class ModeIconDrawable extends Drawable {

    private static final float VIEW = 32f;

    private static final int ACCENT = 0xFF1F9E8C;
    private static final int NEUTRAL = 0xFF5C6675;
    private static final int MUTED_SELECTED = 0xFFC0C9D2;
    private static final int MUTED_UNSELECTED = 0xFFC3CBD5;

    private final int mode;
    private final int sizePx;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();

    private boolean selected;
    private boolean solidShell;
    private int drawableAlpha = 255;

    public ModeIconDrawable(int mode, int sizePx) {
        this.mode = mode;
        this.sizePx = sizePx;
    }

    /** 选中态决定主色；solidShell 仅在 mode=上下双屏时生效（带壳开关开启=实线）。 */
    public void setVisualState(boolean selected, boolean solidShell) {
        this.selected = selected;
        this.solidShell = solidShell;
        invalidateSelf();
    }

    @Override
    public int getIntrinsicWidth() {
        return sizePx;
    }

    @Override
    public int getIntrinsicHeight() {
        return sizePx;
    }

    @Override
    public void draw(Canvas canvas) {
        Rect bounds = getBounds();
        float scale = Math.min(bounds.width(), bounds.height()) / VIEW;
        if (scale <= 0f) {
            return;
        }
        float ox = bounds.left + (bounds.width() - VIEW * scale) / 2f;
        float oy = bounds.top + (bounds.height() - VIEW * scale) / 2f;

        int tint = selected ? ACCENT : NEUTRAL;
        boolean shellSolid = mode == CaptureController.MODE_BOTH && solidShell;
        PathEffect dash = new DashPathEffect(new float[]{2.2f, 1.5f}, 0f);

        canvas.save();
        canvas.translate(ox, oy);
        canvas.scale(scale, scale);

        // 1. 掌机双层外框：仅「上下双屏 + 带壳开启」用实线，其余一律虚线
        stroke(tint, 1.45f, selected ? 0.46f : 0.42f, shellSolid ? null : dash);
        rect.set(3.4f, 1.7f, 28.6f, 14.2f);
        canvas.drawRoundRect(rect, 2.8f, 2.8f, paint);
        rect.set(2.8f, 15.0f, 29.2f, 30.0f);
        canvas.drawRoundRect(rect, 2.8f, 2.8f, paint);

        // 2. 简笔按键：十字键 + 左右摇杆 + ABXY 四点
        float ctrlAlpha = selected ? 0.42f : 0.52f;
        stroke(tint, 1.15f, ctrlAlpha, null);
        canvas.drawLine(6.4f, 18.35f, 6.4f, 21.25f, paint);
        canvas.drawLine(4.95f, 19.8f, 7.85f, 19.8f, paint);
        stroke(tint, 1.1f, ctrlAlpha, null);
        canvas.drawCircle(6.4f, 24.7f, 1.95f, paint);
        canvas.drawCircle(25.6f, 24.7f, 1.95f, paint);
        fill(tint, ctrlAlpha * 0.78f);
        canvas.drawCircle(6.4f, 24.7f, 0.55f, paint);
        canvas.drawCircle(25.6f, 24.7f, 0.55f, paint);
        fill(tint, ctrlAlpha);
        canvas.drawCircle(25.6f, 18.15f, 0.68f, paint);
        canvas.drawCircle(27.25f, 19.8f, 0.68f, paint);
        canvas.drawCircle(25.6f, 21.45f, 0.68f, paint);
        canvas.drawCircle(23.95f, 19.8f, 0.68f, paint);

        // 3. 上屏（16:9）与下屏（4:3）：当前模式对应的屏幕高亮
        int activeColor = selected ? ACCENT : NEUTRAL;
        boolean topActive = mode == CaptureController.MODE_BOTH || mode == CaptureController.MODE_MAIN;
        boolean bottomActive = mode == CaptureController.MODE_BOTH || mode == CaptureController.MODE_SUB;

        if (topActive) {
            drawActiveScreen(canvas, activeColor, 7.0f, 3.2f, 25.0f, 13.3f, 1.75f);
        } else {
            drawMutedScreen(canvas, 7.0f, 3.2f, 25.0f, 13.3f, 1.75f);
        }
        if (bottomActive) {
            drawActiveScreen(canvas, activeColor, 10.4f, 18.3f, 21.6f, 26.7f, 1.45f);
        } else {
            drawMutedScreen(canvas, 10.4f, 18.3f, 21.6f, 26.7f, 1.45f);
        }

        canvas.restore();
    }

    private void drawActiveScreen(Canvas canvas, int color, float l, float t, float r, float b, float radius) {
        rect.set(l, t, r, b);
        fill(color, 0.16f);
        canvas.drawRoundRect(rect, radius, radius, paint);
        stroke(color, 2.0f, 1f, null);
        canvas.drawRoundRect(rect, radius, radius, paint);
    }

    private void drawMutedScreen(Canvas canvas, float l, float t, float r, float b, float radius) {
        rect.set(l, t, r, b);
        stroke(selected ? MUTED_SELECTED : MUTED_UNSELECTED, 1.55f, 1f, null);
        canvas.drawRoundRect(rect, radius, radius, paint);
    }

    private void stroke(int color, float width, float alphaMul, PathEffect effect) {
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(width);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setPathEffect(effect);
        applyColor(color, alphaMul);
    }

    private void fill(int color, float alphaMul) {
        paint.setStyle(Paint.Style.FILL);
        paint.setPathEffect(null);
        applyColor(color, alphaMul);
    }

    private void applyColor(int color, float alphaMul) {
        paint.setColor(color);
        int alpha = Math.round(Color.alpha(color) * alphaMul * (drawableAlpha / 255f));
        paint.setAlpha(Math.max(0, Math.min(255, alpha)));
    }

    @Override
    public void setAlpha(int alpha) {
        if (drawableAlpha != alpha) {
            drawableAlpha = alpha;
            invalidateSelf();
        }
    }

    @Override
    public void setColorFilter(ColorFilter colorFilter) {
        // 图标颜色由选中态与模式决定，不走外部颜色滤镜。
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}