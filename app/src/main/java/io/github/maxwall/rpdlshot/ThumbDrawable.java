package io.github.maxwall.rpdlshot;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

/**
 * 20261223-16：固定 dp 尺寸的外壳缩略图 Drawable（含右上角选中角标）。
 * 未选中时灰度+淡透明（似见非见）、选中恢复原色；去掉四周描边。
 */
public class ThumbDrawable extends Drawable {

    private static final float RADIUS_DP = 11f;
    private static final float STROKE_NORMAL_DP = 1f;
    private static final float BADGE_SIZE_DP = 13f;
    private static final float BADGE_MARGIN_DP = 3f;
    private static final float CHECK_STROKE_DP = 1.8f;
    private static final int GRAY_ALPHA = 64;

    private final Bitmap bitmap;
    private final int widthPx;
    private final int heightPx;
    private final int imageWidthPx;
    private final int imageHeightPx;
    private final float density;
    private final int accentColor;
    private final int normalStrokeColor;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint badgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint checkPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path checkPath = new Path();
    private final Rect dst = new Rect();
    private final RectF frame = new RectF();
    private final ColorFilter grayFilter;

    private boolean selected;

    public ThumbDrawable(Bitmap bitmap, int widthPx, int heightPx,
                         int imageWidthPx, int imageHeightPx,
                         float density, int accentColor, int normalStrokeColor) {
        this.bitmap = bitmap;
        this.widthPx = widthPx;
        this.heightPx = heightPx;
        this.imageWidthPx = imageWidthPx;
        this.imageHeightPx = imageHeightPx;
        this.density = density;
        this.accentColor = accentColor;
        this.normalStrokeColor = normalStrokeColor;
        ColorMatrix gray = new ColorMatrix();
        gray.setSaturation(0f);
        // 20261223-22：未选中再提亮一档（v' = 0.82*v + 46），叠加更低的 alpha，呈淡淡灰、似见非见
        ColorMatrix lighten = new ColorMatrix(new float[]{
                0.82f, 0f, 0f, 0f, 46f,
                0f, 0.82f, 0f, 0f, 46f,
                0f, 0f, 0.82f, 0f, 46f,
                0f, 0f, 0f, 1f, 0f
        });
        gray.postConcat(lighten);
        this.grayFilter = new ColorMatrixColorFilter(gray);
        this.paint.setColorFilter(grayFilter);
        this.paint.setAlpha(GRAY_ALPHA);
    }

    public void setSelected(boolean selected) {
        if (this.selected != selected) {
            this.selected = selected;
            paint.setColorFilter(selected ? null : grayFilter);
            paint.setAlpha(selected ? 255 : GRAY_ALPHA);
            invalidateSelf();
        }
    }

    @Override
    public int getIntrinsicWidth() {
        return widthPx;
    }

    @Override
    public int getIntrinsicHeight() {
        return heightPx;
    }

    @Override
    public void draw(Canvas canvas) {
        Rect b = getBounds();
        if (b.width() <= 0 || b.height() <= 0) {
            return;
        }
        int left = b.left + (b.width() - imageWidthPx) / 2;
        int top = b.top + (b.height() - imageHeightPx) / 2;
        dst.set(left, top, left + imageWidthPx, top + imageHeightPx);
        canvas.drawBitmap(bitmap, null, dst, paint);

        if (selected) {
            float badgeSize = BADGE_SIZE_DP * density;
            float margin = BADGE_MARGIN_DP * density;
            float cx = b.right - margin - badgeSize / 2f;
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
        paint.setAlpha(alpha);
    }

    @Override
    public void setColorFilter(ColorFilter colorFilter) {
        // 灰度/原色由选中态统一控制，忽略外部滤镜。
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}