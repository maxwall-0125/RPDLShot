package io.github.maxwall.rpdlshot;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.View;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * code-20261225-36：左卡两个自定义功能槽位同时为「自定义（不显示）」时，
 * 在两项槽位区域（84dp 高）里显示 Chrome 离线小恐龙（Dino Runner）。
 * 支持手柄 A / 上方向键 / 左摇杆向上跳跃，也支持点击屏幕跳跃；
 * 右上角保留「自定义」小胶囊，点击可重新打开功能选择退出游戏。
 */
public class DinoRunnerView extends View {

    private static final int STATE_RUNNING = 0;
    private static final int STATE_OVER = 1;

    private static final int COLOR_DINO = 0xFF4F5966;
    private static final int COLOR_GROUND = 0xFFBFC8D6;
    private static final int COLOR_HINT = 0xFF8A93A3;
    private static final int COLOR_CHIP_TEXT = 0xFF7E8897;
    private static final int COLOR_CHIP_STROKE = 0xFFDCE3EC;
    private static final int COLOR_OVER = 0xFF3A4352;

    // code-20261225-37：降低跳跃高度并缩小恐龙/仙人掌，避免跳到面板顶部被裁切
    private static final float JUMP_V_DP = 220f;
    private static final float GRAVITY_DP = 900f;
    private static final float BASE_SPEED_DP = 170f;

    /** 小恐龙身体像素图（26 列 × 19 行，'#' 为实心像素，'.' 为透明；头部眼睛处留空）。 */
    private static final String[] DINO_BODY = {
            "................##########",
            "...............###########",
            "...............####.######",
            "...............####.######",
            "...............###########",
            "...............###########",
            "...............######.....",
            "...............#####......",
            "........#############.....",
            ".....#################....",
            "....###################...",
            "...#####################..",
            ".########################.",
            "#########################.",
            "#########################.",
            ".######################...",
            "..#####################...",
            "...##################.....",
            "....################......"
    };

    private final float density;
    private final String chipText;
    private final String jumpHint;
    private final String gameOverText;
    private final String restartHint;

    private final Paint pixelPaint = new Paint();
    private final Paint groundPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint scorePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint chipTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint chipStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotRingPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint overPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF chipRect = new RectF();

    private final List<Obstacle> obstacles = new ArrayList<>();
    private final Random random = new Random();

    private boolean active = true;
    private boolean ticking = false;
    private long lastTickMs = 0;
    private boolean attached = false;

    private float groundY;
    private float dinoX;
    private float dinoH;
    private float pixelUnit;
    private int state = STATE_RUNNING;

    private float dinoY = 0f;      // 离地高度（px，向上为正）
    private float dinoVy = 0f;     // 垂直速度（px/s，向上为正）
    private boolean jumping = false;
    private boolean hasJumped = false;

    private float runTime = 0f;
    private float groundPhase = 0f;
    private float distanceDp = 0f;
    private float speedDp = BASE_SPEED_DP;
    private int score = 0;
    private float nextGapPx = 0f;

    private boolean chipDown = false;
    private Runnable onCustomClickListener;

    private final Runnable tickRunnable = new Runnable() {
        @Override
        public void run() {
            if (!ticking) {
                return;
            }
            long now = SystemClock.uptimeMillis();
            float dt = Math.min(0.05f, Math.max(0f, (now - lastTickMs) / 1000f));
            lastTickMs = now;
            update(dt);
            invalidate();
            postOnAnimation(this);
        }
    };

    private static final class Obstacle {
        float x;
        final float w;
        final float h;
        final boolean big;

        Obstacle(float x, float w, float h, boolean big) {
            this.x = x;
            this.w = w;
            this.h = h;
            this.big = big;
        }
    }

    public DinoRunnerView(Context context) {
        super(context);
        density = getResources().getDisplayMetrics().density;
        chipText = context.getString(R.string.custom_slot_none);
        jumpHint = context.getString(R.string.dino_hint_jump);
        gameOverText = context.getString(R.string.dino_game_over);
        restartHint = context.getString(R.string.dino_hint_restart);

        setClickable(false);
        setFocusable(false);
        setContentDescription("Dino Runner");

        pixelPaint.setAntiAlias(false);
        pixelPaint.setStyle(Paint.Style.FILL);
        pixelPaint.setColor(COLOR_DINO);

        groundPaint.setStyle(Paint.Style.FILL);
        groundPaint.setColor(COLOR_GROUND);

        Typeface monoBold = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD);
        scorePaint.setTypeface(monoBold);
        scorePaint.setTextSize(dp(11));
        scorePaint.setTextAlign(Paint.Align.RIGHT);
        scorePaint.setColor(COLOR_HINT);

        chipTextPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        chipTextPaint.setTextSize(dp(10));
        chipTextPaint.setTextAlign(Paint.Align.CENTER);
        chipTextPaint.setColor(COLOR_CHIP_TEXT);
        chipStrokePaint.setStyle(Paint.Style.STROKE);
        chipStrokePaint.setStrokeWidth(dp(1));
        chipStrokePaint.setColor(COLOR_CHIP_STROKE);
        dotRingPaint.setColor(0xFFE3E7EE);
        dotFillPaint.setStyle(Paint.Style.FILL);

        hintPaint.setTextSize(dp(10));
        hintPaint.setTextAlign(Paint.Align.CENTER);
        hintPaint.setColor(COLOR_HINT);

        overPaint.setTypeface(monoBold);
        overPaint.setTextSize(dp(13));
        overPaint.setTextAlign(Paint.Align.CENTER);
        overPaint.setColor(COLOR_OVER);

        resetGame();
    }

    public void setCustomAreaClickListener(Runnable listener) {
        onCustomClickListener = listener;
    }

    /** code-20261225-38：滑动切到另一款游戏时暂停本页动画。 */
    public void setActive(boolean active) {
        if (this.active == active) {
            return;
        }
        this.active = active;
        if (active) {
            startTicking();
        } else {
            stopTicking();
        }
    }

    private float dp(float value) {
        return value * density;
    }

    private void resetGame() {
        state = STATE_RUNNING;
        obstacles.clear();
        dinoY = 0f;
        dinoVy = 0f;
        jumping = false;
        hasJumped = false;
        runTime = 0f;
        groundPhase = 0f;
        distanceDp = 0f;
        speedDp = BASE_SPEED_DP;
        score = 0;
        nextGapPx = dp(75);
    }

    /** 手柄 A / 上方向键 / 屏幕点击 / 摇杆向上统一入口。 */
    public void onJumpInput() {
        if (state == STATE_OVER) {
            resetGame();
            invalidate();
            return;
        }
        if (!jumping && dinoY <= 0.5f) {
            jumping = true;
            dinoVy = JUMP_V_DP * density;
            hasJumped = true;
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        groundY = h - dp(11);
        dinoX = dp(18);
        dinoH = dp(34);
        pixelUnit = dinoH / 24f;
        chipRect.set(w - dp(9) - dp(48), dp(8), w - dp(9), dp(8) + dp(20));
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        attached = true;
        startTicking();
    }

    @Override
    protected void onDetachedFromWindow() {
        attached = false;
        stopTicking();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (visibility == VISIBLE) {
            startTicking();
        } else {
            stopTicking();
        }
    }

    private void startTicking() {
        if (ticking || !attached || !active || getWindowVisibility() != VISIBLE) {
            return;
        }
        ticking = true;
        lastTickMs = SystemClock.uptimeMillis();
        removeCallbacks(tickRunnable);
        postOnAnimation(tickRunnable);
    }

    private void stopTicking() {
        ticking = false;
        removeCallbacks(tickRunnable);
    }

    private void update(float dt) {
        if (dt <= 0f) {
            return;
        }
        if (state == STATE_OVER) {
            return;
        }
        int width = getWidth();
        if (width <= 0) {
            return;
        }
        runTime += dt;
        speedDp = BASE_SPEED_DP + Math.min(100f, score * 0.16f);
        float speedPx = speedDp * density;
        distanceDp += speedDp * dt;
        score = (int) (distanceDp / 7f);
        groundPhase += speedPx * dt;

        if (jumping) {
            dinoVy -= GRAVITY_DP * density * dt;
            dinoY += dinoVy * dt;
            if (dinoY <= 0f) {
                dinoY = 0f;
                dinoVy = 0f;
                jumping = false;
            }
        }

        nextGapPx -= speedPx * dt;
        if (nextGapPx <= 0f) {
            spawnObstacle(width);
            nextGapPx = dp(110f + speedDp * 0.32f + random.nextFloat() * 60f);
        }

        for (int i = obstacles.size() - 1; i >= 0; i--) {
            Obstacle o = obstacles.get(i);
            o.x -= speedPx * dt;
            if (o.x + o.w < -dp(4)) {
                obstacles.remove(i);
            }
        }

        // 碰撞检测（略收窄判定框，手感更宽松）
        float dinoBottom = groundY - dinoY;
        float dLeft = dinoX + dp(4);
        float dRight = dinoX + dp(30);
        float dTop = dinoBottom - dp(31);
        float dBottom = dinoBottom - dp(1);
        for (int i = 0; i < obstacles.size(); i++) {
            Obstacle o = obstacles.get(i);
            float oLeft = o.x + dp(1);
            float oRight = o.x + o.w - dp(1);
            float oTop = groundY - o.h + dp(1);
            if (dLeft < oRight && dRight > oLeft && dTop < groundY && dBottom > oTop) {
                state = STATE_OVER;
                dinoY = 0f;
                dinoVy = 0f;
                jumping = false;
                break;
            }
        }
    }

    private void spawnObstacle(int width) {
        boolean big = random.nextFloat() < 0.36f;
        float w = (big ? 21f : 12f) * density;
        float h = ((big ? 18f : 15.5f) + random.nextFloat() * 3f) * density;
        obstacles.add(new Obstacle(width + dp(2), w, h, big));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) {
            return;
        }
        // code-20261225-39：去掉圆角底框与描边，直接画在卡片白底上（无边框）
        // 虚线地面
        float period = dp(9);
        float dash = dp(3.5f);
        float start = -(groundPhase % period);
        for (float x = start; x < w; x += period) {
            float left = Math.max(0f, x);
            float right = Math.min(w, x + dash);
            if (right > left) {
                canvas.drawRect(left, groundY, right, groundY + dp(1.3f), groundPaint);
            }
        }

        drawDino(canvas);
        for (int i = 0; i < obstacles.size(); i++) {
            drawObstacle(canvas, obstacles.get(i));
        }

        // code-20261225-38：右上角「自定义」胶囊改由 RetroGamePager 统一绘制，这里只负责分数
        String scoreText = String.format(Locale.US, "%05d", score);
        canvas.drawText(scoreText, w - dp(68), dp(22), scorePaint);

        float centerX = w * 0.48f;
        if (state == STATE_OVER) {
            canvas.drawText(gameOverText, centerX, dp(26), overPaint);
            canvas.drawText(restartHint, centerX, dp(44), hintPaint);
        } else if (!hasJumped) {
            canvas.drawText(jumpHint, centerX, dp(25), hintPaint);
        }
        drawPageDots(canvas);
    }

    /** code-20261225-67：四页小游戏指示点（当前 Dino 页第 1 点高亮）。 */
    private void drawPageDots(Canvas canvas) {
        float cx = getWidth() / 2f;
        float y = dp(10);
        float gap = dp(9);
        for (int i = 0; i < 4; i++) {
            drawDot(canvas, cx + (i - 1.5f) * gap, y, i == 0);
        }
    }

    private void drawDot(Canvas canvas, float x, float y, boolean active) {
        dotRingPaint.setAlpha(active ? 220 : 150);
        canvas.drawCircle(x, y, dp(active ? 2.0f : 1.7f), dotRingPaint);
        dotFillPaint.setColor(active ? 0xFF1F9E8C : 0xAA4A5565);
        canvas.drawCircle(x, y, dp(active ? 1.5f : 1.25f), dotFillPaint);
    }

    private void drawDino(Canvas canvas) {
        float top = groundY - dinoY - 24f * pixelUnit;
        float left = dinoX;
        for (int r = 0; r < DINO_BODY.length; r++) {
            String row = DINO_BODY[r];
            int c = 0;
            int len = row.length();
            while (c < len) {
                if (row.charAt(c) == '#') {
                    int s = c;
                    while (c < len && row.charAt(c) == '#') {
                        c++;
                    }
                    canvas.drawRect(left + s * pixelUnit, top + r * pixelUnit,
                            left + c * pixelUnit, top + (r + 1) * pixelUnit, pixelPaint);
                } else {
                    c++;
                }
            }
        }

        boolean air = jumping || dinoY > 0.5f;
        if (state == STATE_OVER) {
            drawLeg(canvas, left, top, 5, true);
            drawLeg(canvas, left, top, 13, true);
        } else if (air) {
            drawLeg(canvas, left, top, 5, false);
            drawLeg(canvas, left, top, 13, false);
        } else {
            boolean frame = ((int) (runTime / 0.09f)) % 2 == 0;
            drawLeg(canvas, left, top, 5, frame);
            drawLeg(canvas, left, top, 13, !frame);
        }
    }

    private void drawLeg(Canvas canvas, float left, float top, int col, boolean full) {
        int trunkEndRow = full ? 24 : 22; // 独占上界
        canvas.drawRect(left + col * pixelUnit, top + 19 * pixelUnit,
                left + (col + 3) * pixelUnit, top + trunkEndRow * pixelUnit, pixelPaint);
        canvas.drawRect(left + col * pixelUnit, top + (trunkEndRow - 1) * pixelUnit,
                left + (col + 5) * pixelUnit, top + trunkEndRow * pixelUnit, pixelPaint);
    }

    private void drawObstacle(Canvas canvas, Obstacle o) {
        if (o.big) {
            float cw = dp(10);
            drawCactus(canvas, o.x, cw, o.h * 0.86f);
            drawCactus(canvas, o.x + dp(11), cw, o.h);
        } else {
            drawCactus(canvas, o.x, o.w, o.h);
        }
    }

    private void drawCactus(Canvas canvas, float x, float w, float h) {
        float unit = w * 0.36f;
        float topY = groundY - h;
        float cx = x + w / 2f;
        // 主干
        canvas.drawRect(cx - unit / 2f, topY, cx + unit / 2f, groundY, pixelPaint);
        // 左臂
        float armY = topY + h * 0.42f;
        canvas.drawRect(x, armY, cx, armY + unit, pixelPaint);
        canvas.drawRect(x, armY - h * 0.22f, x + unit, armY + unit, pixelPaint);
        // 右臂
        float arm2Y = topY + h * 0.60f;
        canvas.drawRect(cx, arm2Y, x + w, arm2Y + unit, pixelPaint);
        canvas.drawRect(x + w - unit, arm2Y - h * 0.18f, x + w, arm2Y + unit, pixelPaint);
    }
}