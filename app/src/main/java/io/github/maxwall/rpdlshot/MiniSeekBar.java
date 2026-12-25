package io.github.maxwall.rpdlshot;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;

/**
 * code-20261225-27：自定义功能槽位的通用滑块（当前用于「截图延时」0-5 秒，仅界面展示）。
 * 与右侧胶囊滑块风格一致：浅灰轨道 + 青绿进度 + 白色圆形滑块。
 */
public class MiniSeekBar extends View {

    public interface OnValueChangedListener {
        void onValueChanged(int value, boolean fromUser);
    }

    private static final int TRACK_BG = 0xFFE2E8F0;
    private static final int TRACK_FG = 0xFF1F8F82;

    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbInnerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final float density;
    private int max = CustomFeature.SLIDER_MAX;
    private int value = 0;
    private OnValueChangedListener listener;

    public MiniSeekBar(Context context) {
        this(context, null);
    }

    public MiniSeekBar(Context context, AttributeSet attrs) {
        super(context, attrs);
        density = getResources().getDisplayMetrics().density;
        trackPaint.setColor(TRACK_BG);
        fillPaint.setColor(TRACK_FG);
        thumbPaint.setColor(Color.WHITE);
        thumbStrokePaint.setStyle(Paint.Style.STROKE);
        thumbStrokePaint.setStrokeWidth(dp(1f));
        thumbStrokePaint.setColor(0x33000000);
        thumbInnerPaint.setColor(TRACK_FG);
        setClickable(true);
        setFocusable(true);
    }

    public void setOnValueChangedListener(OnValueChangedListener l) {
        listener = l;
    }

    public void setMax(int m) {
        max = Math.max(1, m);
        if (value > max) value = max;
        invalidate();
    }

    public int getValue() {
        return value;
    }

    public void setValue(int v) {
        int nv = Math.max(0, Math.min(max, v));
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
        int h = (int) dp(34);
        if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) {
            h = MeasureSpec.getSize(heightMeasureSpec);
        }
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float pad = dp(9f);
        float left = pad;
        float right = getWidth() - pad;
        if (right <= left) return;
        float cy = getHeight() / 2f;
        float trackH = dp(8f);
        float r = trackH / 2f;
        float frac = max <= 0 ? 0f : Math.max(0f, Math.min(1f, value / (float) max));
        float x = left + (right - left) * frac;

        rect.set(left, cy - r, right, cy + r);
        canvas.drawRoundRect(rect, r, r, trackPaint);
        if (x > left) {
            rect.set(left, cy - r, x, cy + r);
            canvas.drawRoundRect(rect, r, r, fillPaint);
        }
        float thumbR = dp(8.5f);
        canvas.drawCircle(x, cy, thumbR, thumbPaint);
        canvas.drawCircle(x, cy, thumbR, thumbStrokePaint);
        canvas.drawCircle(x, cy, dp(4.4f), thumbInnerPaint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!isEnabled()) return false;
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
        if (right <= left) return;
        float frac = (x - left) / (right - left);
        frac = Math.max(0f, Math.min(1f, frac));
        int nv = Math.round(frac * max);
        nv = Math.max(0, Math.min(max, nv));
        if (nv != value) {
            value = nv;
            invalidate();
        }
        if (listener != null) {
            listener.onValueChanged(value, true);
        }
    }
}