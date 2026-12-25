package io.github.maxwall.rpdlshot;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;

/**
 * code-20261225-20：悬浮球颜色滑条。
 * code-20261225-24：改为「彩色 + 灰阶」一条完整色卡。
 * code-20261225-25：改为一条连续色带：彩色色相段 → 彩色末尾柔和渐淡到白 → 白到黑灰阶段，
 * code-20261225-45：滑块圆点改为与透明度滑条一致（白色外圈 + 0.33 透明描边 + 灰蓝内芯）。
 * code-20261225-48：圆点中心改为镂空（镂空处透出轨道），只保留白色圆环与最外层灰色描边。
 */
public class HueSeekBar extends View {

    public interface OnColorChangedListener {
        void onColorChanged(int pos, boolean fromUser);
    }

    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint outlinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbOuterPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final Path thumbPath = new Path();
    private final float density;
    private int value = CaptureController.DEFAULT_BALL_POS;
    private OnColorChangedListener listener;
    private LinearGradient gradient;

    public HueSeekBar(Context context) {
        this(context, null);
    }

    public HueSeekBar(Context context, AttributeSet attrs) {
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

    public void setOnColorChangedListener(OnColorChangedListener l) {
        listener = l;
    }

    public int getValue() {
        return value;
    }

    public void setValue(int pos) {
        int nv = Math.max(0, Math.min(CaptureController.BALL_POS_MAX, pos));
        if (nv != value) {
            value = nv;
            invalidate();
        }
    }

    private float dp(float v) {
        return v * density;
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
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        gradient = null;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float pad = dp(9f);
        float trackH = dp(10f);
        float left = pad;
        float right = getWidth() - pad;
        if (right <= left) {
            return;
        }
        float cy = getHeight() / 2f;
        float r = trackH / 2f;
        rect.set(left, cy - r, right, cy + r);

        if (gradient == null) {
            final int n = 61;
            int[] colors = new int[n];
            float[] stops = new float[n];
            for (int i = 0; i < n; i++) {
                stops[i] = i / (float) (n - 1);
                colors[i] = CaptureController.ballSwatchColorAtPos(
                        Math.round(stops[i] * CaptureController.BALL_POS_MAX));
            }
            gradient = new LinearGradient(left, 0, right, 0, colors, stops, Shader.TileMode.CLAMP);
        }
        trackPaint.setShader(gradient);
        canvas.drawRoundRect(rect, r, r, trackPaint);
        canvas.drawRoundRect(rect, r, r, outlinePaint);

        float frac = value / (float) CaptureController.BALL_POS_MAX;
        float x = left + (right - left) * Math.max(0f, Math.min(1f, frac));

        // code-20261225-45：圆点样式与 OpacitySeekBar 完全一致；code-20261225-48：中心镂空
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
        int nv = Math.round(frac * CaptureController.BALL_POS_MAX);
        if (nv != value) {
            value = nv;
            invalidate();
        }
        if (listener != null) {
            listener.onColorChanged(value, true);
        }
    }
}