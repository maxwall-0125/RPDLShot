package io.github.maxwall.rpdlshot;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;

/**
 * code-20261225-20：悬浮球透明度滑条（范围由 CaptureController.MIN_BALL_ALPHA 决定，上限 100%）。
 * code-20261225-24：改为无彩色「马赛克条」（透明底棋盘格）显示透明度，不再使用青绿色进度条。
 * code-20261225-25：棋盘格整体改为左浅右深（左侧接近透明、右侧更实），直接由轨道明暗表达透明度。
 * code-20261225-26：透明度下限改为 5%，滑块可拖到更透明的一端。
 * code-20261225-43：棋盘格轨道内高对齐颜色条（视觉厚度以颜色条为准），两行格子重排为等厚。
 * code-20261225-44：外轮廓回到 10dp（与颜色条同高），棋盘格向内收 0.5dp 裁切，使可见色带与颜色条一致。
 * code-20261225-48：圆点中心改为镂空，只保留白色圆环与最外层灰色描边（与颜色条一致）。
 */
public class OpacitySeekBar extends View {

    public interface OnOpacityChangedListener {
        void onOpacityChanged(int percent, boolean fromUser);
    }

    private static final int LEFT_LIGHT = 0xFFFFFFFF;
    private static final int LEFT_DARK = 0xFFE2E8F0;
    private static final int RIGHT_LIGHT = 0xFFAEB9C7;
    private static final int RIGHT_DARK = 0xFF5E6A79;

    private final Paint checkerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint outlinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbOuterPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final Path clipPath = new Path();
    private final Path thumbPath = new Path();
    private final float density;
    private int percent = CaptureController.DEFAULT_BALL_ALPHA;
    private OnOpacityChangedListener listener;

    public OpacitySeekBar(Context context) {
        this(context, null);
    }

    public OpacitySeekBar(Context context, AttributeSet attrs) {
        super(context, attrs);
        density = getResources().getDisplayMetrics().density;
        outlinePaint.setStyle(Paint.Style.STROKE);
        outlinePaint.setStrokeWidth(dp(1f));
        outlinePaint.setColor(0x26000000);
        thumbOuterPaint.setColor(Color.WHITE);
        thumbStrokePaint.setStyle(Paint.Style.STROKE);
        thumbStrokePaint.setStrokeWidth(dp(1f));
        thumbStrokePaint.setColor(0x33000000);
        setClickable(true);
        setFocusable(true);
    }

    public void setOnOpacityChangedListener(OnOpacityChangedListener l) {
        listener = l;
    }

    public int getPercent() {
        return percent;
    }

    public void setPercent(int p) {
        int np = Math.max(CaptureController.MIN_BALL_ALPHA, Math.min(100, p));
        if (np != percent) {
            percent = np;
            invalidate();
        }
    }

    private float dp(float v) {
        return v * density;
    }

    private static int blendColor(int from, int to, float f) {
        f = Math.max(0f, Math.min(1f, f));
        int r = Math.round(Color.red(from) + (Color.red(to) - Color.red(from)) * f);
        int g = Math.round(Color.green(from) + (Color.green(to) - Color.green(from)) * f);
        int b = Math.round(Color.blue(from) + (Color.blue(to) - Color.blue(from)) * f);
        return Color.rgb(r, g, b);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int w = MeasureSpec.getSize(widthMeasureSpec);
        int h = (int) dp(30);
        int hm = MeasureSpec.getMode(heightMeasureSpec);
        if (hm == MeasureSpec.EXACTLY) {
            h = MeasureSpec.getSize(heightMeasureSpec);
        }
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float pad = dp(9f);
        // code-20261225-44：外轮廓 10dp 与颜色条一致；棋盘格向内收 0.5dp，避免深色棋盘格把轨道撑得比颜色条粗
        float trackH = dp(10f);
        float checkerInset = dp(0.5f);
        float left = pad;
        float right = getWidth() - pad;
        if (right <= left) {
            return;
        }
        float cy = getHeight() / 2f;
        float r = trackH / 2f;
        rect.set(left, cy - r, right, cy + r);
        clipPath.reset();
        clipPath.addRoundRect(left, cy - r + checkerInset, right, cy + r - checkerInset,
                r - checkerInset, r - checkerInset, Path.Direction.CW);

        float frac = (percent - CaptureController.MIN_BALL_ALPHA)
                / (float) (100 - CaptureController.MIN_BALL_ALPHA);
        frac = Math.max(0f, Math.min(1f, frac));
        float x = left + (right - left) * frac;

        // 左浅右深的棋盘格（马赛克条），裁切进圆角胶囊
        float cell = dp(5f);
        float top = cy - r + checkerInset;
        float bottom = cy + r - checkerInset;
        canvas.save();
        canvas.clipPath(clipPath);
        int cols = (int) Math.ceil((right - left) / cell);
        int rows = (int) Math.ceil((bottom - top) / cell);
        for (int row = 0; row < rows; row++) {
            float y0 = top + row * cell;
            float y1 = Math.min(bottom, y0 + cell);
            for (int col = 0; col < cols; col++) {
                float x0 = left + col * cell;
                float x1 = Math.min(right, x0 + cell);
                float colFrac = cols <= 1 ? 0f : (col + 0.5f) / cols;
                int light = blendColor(LEFT_LIGHT, RIGHT_LIGHT, colFrac);
                int dark = blendColor(LEFT_DARK, RIGHT_DARK, colFrac);
                checkerPaint.setColor((((row + col) & 1) == 0) ? light : dark);
                canvas.drawRect(x0, y0, x1, y1, checkerPaint);
            }
        }
        canvas.restore();
        canvas.drawRoundRect(rect, r, r, outlinePaint);

        float thumbR = dp(8.5f);
        thumbPath.reset();
        thumbPath.setFillType(Path.FillType.EVEN_ODD);
        thumbPath.addCircle(x, cy, thumbR, Path.Direction.CW);
        thumbPath.addCircle(x, cy, dp(5.6f), Path.Direction.CW);
        canvas.drawPath(thumbPath, thumbOuterPaint);
        canvas.drawCircle(x, cy, thumbR, thumbStrokePaint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!isEnabled()) {
            return false;
        }
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                getParent().requestDisallowInterceptTouchEvent(true);
                updateFromTouch(event.getX());
                return true;
            case MotionEvent.ACTION_MOVE:
                updateFromTouch(event.getX());
                return true;
            case MotionEvent.ACTION_UP:
                updateFromTouch(event.getX());
                getParent().requestDisallowInterceptTouchEvent(false);
                performClick();
                return true;
            case MotionEvent.ACTION_CANCEL:
                getParent().requestDisallowInterceptTouchEvent(false);
                return true;
            default:
                return super.onTouchEvent(event);
        }
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }

    private void updateFromTouch(float x) {
        float pad = dp(9f);
        float left = pad;
        float right = getWidth() - pad;
        if (right <= left) {
            return;
        }
        float frac = (x - left) / (right - left);
        frac = Math.max(0f, Math.min(1f, frac));
        int np = CaptureController.MIN_BALL_ALPHA + Math.round(
                frac * (100 - CaptureController.MIN_BALL_ALPHA));
        np = Math.max(CaptureController.MIN_BALL_ALPHA, Math.min(100, np));
        if (np != percent) {
            percent = np;
            invalidate();
        }
        if (listener != null) {
            listener.onOpacityChanged(percent, true);
        }
    }
}