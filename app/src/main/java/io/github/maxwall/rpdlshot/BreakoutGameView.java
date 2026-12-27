package io.github.maxwall.rpdlshot;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.View;

import java.util.Locale;
import java.util.Random;

/**
 * code-20261225-60：第 3 页小游戏「打方块」（Breakout），黑白像素风、无边框，
 * 与 Dino Runner、FC 像素闯关一起左右滑动切换。
 * 手柄 ←→ / 左摇杆左右移动挡板，A / ↑ 发球与重新开始；点击游戏区仍由 RetroGamePager 打开自定义功能菜单。
 * code-20261225-61：砖块改窄改细（8 列 → 10 列，砖高 5.4 → 4.0dp）。
 * code-20261225-62：砖块进一步细化（25 列，砖高 3.0dp，间距 1.2dp，内部像素纹理同步收细）。
 * code-20261225-63：取消游戏区顶部边界，球可飞入整张左卡吃掉 UI 加分；单击左卡结束本局并重置开局、恢复全部 UI。
 * code-20261225-64：UI 改为 3dp 小格逐格吃。
 * code-20261225-65：UI 小格像砖块一样会反弹，必须逐格打穿才能继续往上。
 */
public class BreakoutGameView extends View {

    private static final int STATE_RUNNING = 0;
    private static final int STATE_OVER = 1;
    private static final int STATE_CLEAR = 2;

    // code-20261225-60：与 FC 像素闯关同款黑白像素色板（墨黑 / 纸白 / 灰阶）
    private static final int COLOR_INK = 0xFF1F252E;
    private static final int COLOR_MID = 0xFF566272;
    private static final int COLOR_SOFT = 0xFFD3D9E3;
    private static final int COLOR_HINT = 0xFF7C8897;
    private static final int COLOR_PAPER = 0xFFFFFFFF;
    // code-20261226-09：最高分 HI（样式与小恐龙一致：等宽粗体 11dp、比当前分更淡）
    private static final int COLOR_HI = 0xFFB4BCC8;
    private static final String PREF_KEY_HI = "breakout_hi_score";

    private static final float VIEW_H_DP = 84f;
    private static final int ROWS = 3;
    private static final int COLS = 25;
    private static final float BRICK_TOP = 27.5f;
    private static final float BRICK_H = 3f;
    private static final float BRICK_GAP = 1.2f;
    private static final float SIDE_MARGIN = 16f;
    private static final float PADDLE_W = 34f;
    private static final float PADDLE_H = 4.2f;
    private static final float PADDLE_BOTTOM = 8.5f;
    private static final float PADDLE_SPEED = 235f;
    static final float BALL_R = 1.9f;
    private static final float BASE_SPEED = 92f;
    private static final float MAX_SPEED = 168f;
    private static final float CLEAR_DELAY = 1.15f;

    private static final String[] HEART = {
            "##.##",
            "#####",
            "#####",
            ".###.",
            "..#.."
    };

    private final float density;
    private final Context appContext;
    private final String moveHint;
    private final String launchHint;
    private final String gameOverText;
    private final String clearText;
    private final String restartHint;

    private final Paint inkPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint paperPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint softPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint scorePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hiPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hudPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint overPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint clearPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotRingPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final boolean[][] bricks = new boolean[ROWS][COLS];
    private final Random random = new Random();

    private boolean active = false;
    private boolean ticking = false;
    private long lastTickMs = 0;
    private boolean attachedToWindow = false;

    private float viewWdp = 0f;
    private float viewHdp = VIEW_H_DP;
    private float minCenterY = BALL_R;
    private float brickW = 40f;
    private BreakoutCardOverlay cardOverlay;
    private float paddleX = 0f;
    private float paddleY = 75f;
    private float ballX = 0f;
    private float ballY = 0f;
    private float ballVx = 0f;
    private float ballVy = 0f;
    private float ballSpeed = BASE_SPEED;
    private boolean ballAttached = true;
    private boolean hasActed = false;

    private boolean keyLeft = false;
    private boolean keyRight = false;
    private int stickDir = 0;

    private int state = STATE_RUNNING;
    private int score = 0;
    private int hiScore = 0;
    private int lives = 3;
    private int level = 1;
    private int bricksLeft = ROWS * COLS;
    private float clearTimer = 0f;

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
            if (cardOverlay != null) {
                cardOverlay.invalidateFrame();
            }
            postOnAnimation(this);
        }
    };

    public BreakoutGameView(Context context) {
        super(context);
        density = getResources().getDisplayMetrics().density;
        appContext = context.getApplicationContext();
        moveHint = context.getString(R.string.breakout_hint_move);
        launchHint = context.getString(R.string.breakout_hint_launch);
        gameOverText = context.getString(R.string.dino_game_over);
        clearText = context.getString(R.string.breakout_clear);
        restartHint = context.getString(R.string.dino_hint_restart);

        setClickable(false);
        setFocusable(false);
        setContentDescription("Breakout");

        inkPaint.setAntiAlias(false);
        inkPaint.setStyle(Paint.Style.FILL);
        inkPaint.setColor(COLOR_INK);

        paperPaint.setAntiAlias(false);
        paperPaint.setStyle(Paint.Style.FILL);
        paperPaint.setColor(COLOR_PAPER);

        softPaint.setAntiAlias(false);
        softPaint.setStyle(Paint.Style.FILL);
        softPaint.setColor(COLOR_SOFT);

        Typeface monoBold = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD);
        // onDraw 已按 density 缩放画布，这里的文字尺寸直接使用 dp 数值（不可再乘 density）
        scorePaint.setTypeface(monoBold);
        scorePaint.setTextSize(11f);
        scorePaint.setTextAlign(Paint.Align.RIGHT);
        scorePaint.setColor(COLOR_HINT);

        // code-20261226-09：HI 最高分画笔，与小恐龙页保持同款（等宽粗体 11dp、右对齐、更淡的灰色）
        hiPaint.setTypeface(monoBold);
        hiPaint.setTextSize(11f);
        hiPaint.setTextAlign(Paint.Align.RIGHT);
        hiPaint.setColor(COLOR_HI);

        hudPaint.setTypeface(monoBold);
        hudPaint.setTextSize(8.5f);
        hudPaint.setTextAlign(Paint.Align.LEFT);
        hudPaint.setColor(COLOR_MID);

        hintPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        hintPaint.setTextSize(9.5f);
        hintPaint.setTextAlign(Paint.Align.CENTER);
        hintPaint.setColor(COLOR_MID);

        overPaint.setTypeface(monoBold);
        overPaint.setTextSize(12.5f);
        overPaint.setTextAlign(Paint.Align.CENTER);
        overPaint.setColor(COLOR_INK);

        clearPaint.setTypeface(monoBold);
        clearPaint.setTextSize(12f);
        clearPaint.setTextAlign(Paint.Align.CENTER);
        clearPaint.setColor(COLOR_INK);

        dotRingPaint.setColor(0xFFE3E7EE);
        dotRingPaint.setStyle(Paint.Style.STROKE);
        dotRingPaint.setStrokeWidth(1f);
        dotFillPaint.setStyle(Paint.Style.FILL);

        resetGame();

        // code-20261226-09：读取本地最高分
        try {
            hiScore = appContext.getSharedPreferences(CaptureController.PREFS, 0).getInt(PREF_KEY_HI, 0);
        } catch (Throwable ignored) {
            hiScore = 0;
        }
    }

    /** code-20261226-09：本局结束时刷新最高分并写入本地 prefs（只有超过历史纪录才写）。 */
    private void commitHiScore() {
        if (score > hiScore) {
            hiScore = score;
            try {
                appContext.getSharedPreferences(CaptureController.PREFS, 0)
                        .edit().putInt(PREF_KEY_HI, hiScore).apply();
            } catch (Throwable ignored) {
            }
        }
    }

    public void setActive(boolean active) {
        if (this.active == active) {
            return;
        }
        this.active = active;
        if (active) {
            startTicking();
        } else {
            stopTicking();
            clearInput();
            // code-20261225-63：切走打方块页时结束本局并恢复被吃掉的 UI
            resetGame();
        }
    }

    void setCardOverlay(BreakoutCardOverlay overlay) {
        cardOverlay = overlay;
    }

    void setUpperTopLimit(float minCenterY) {
        this.minCenterY = minCenterY;
    }

    public float getBallX() {
        return ballX;
    }

    public float getBallY() {
        return ballY;
    }

    public boolean isBallVisible() {
        return state == STATE_RUNNING || ballAttached;
    }

    /** 单击左卡结束本局：重置回开局（砖块/分数/生命/关卡全部重置）并恢复所有 UI。 */
    public void endRunByTap() {
        resetGame();
        invalidate();
    }

    public void setLeft(boolean down) {
        keyLeft = down;
    }

    public void setRight(boolean down) {
        keyRight = down;
    }

    public void setStickDirection(int dir) {
        stickDir = dir;
    }

    public void clearInput() {
        keyLeft = false;
        keyRight = false;
        stickDir = 0;
    }

    /** 手柄 A / ↑ / 空格：发球、重开、或通关后立即进入下一关。 */
    public void onActionInput() {
        if (state == STATE_OVER) {
            resetGame();
            invalidate();
            return;
        }
        if (state == STATE_CLEAR) {
            level++;
            resetLevel();
            invalidate();
            return;
        }
        if (ballAttached) {
            launchBall();
            invalidate();
        }
    }

    private float dp(float value) {
        return value * density;
    }

    private void resetGame() {
        // code-20261226-09：单击结束 / 切页结束本局前，先把本局成绩计入最高分
        commitHiScore();
        score = 0;
        lives = 3;
        level = 1;
        hasActed = false;
        resetLevel();
    }

    private void resetLevel() {
        for (int r = 0; r < ROWS; r++) {
            for (int c = 0; c < COLS; c++) {
                bricks[r][c] = true;
            }
        }
        bricksLeft = ROWS * COLS;
        ballSpeed = Math.min(MAX_SPEED, BASE_SPEED + (level - 1) * 11f);
        state = STATE_RUNNING;
        clearTimer = 0f;
        ballAttached = true;
        ballVx = 0f;
        ballVy = 0f;
        minCenterY = BALL_R;
        if (cardOverlay != null) {
            cardOverlay.endSession();
        }
        if (viewWdp > 0f) {
            paddleX = (viewWdp - PADDLE_W) / 2f;
            ballX = paddleX + PADDLE_W / 2f;
            ballY = paddleY - BALL_R - 0.7f;
        }
    }

    private void launchBall() {
        if (!ballAttached) {
            return;
        }
        ballAttached = false;
        hasActed = true;
        if (cardOverlay != null && !cardOverlay.isSessionActive()) {
            cardOverlay.beginSession();
        }
        float vx = (random.nextBoolean() ? 1f : -1f) * ballSpeed * 0.48f;
        float vy = (float) -Math.sqrt(Math.max(1f, ballSpeed * ballSpeed - vx * vx));
        ballVx = vx;
        ballVy = vy;
    }

    private void normalizeSpeed() {
        float len = (float) Math.hypot(ballVx, ballVy);
        if (len > 0.001f) {
            ballVx = ballVx / len * ballSpeed;
            ballVy = ballVy / len * ballSpeed;
        }
    }

    private void loseBall() {
        lives--;
        if (lives <= 0) {
            lives = 0;
            state = STATE_OVER;
            // code-20261226-09：三条命用尽即本局结束，刷新最高分
            commitHiScore();
            ballAttached = false;
            ballVx = 0f;
            ballVy = 0f;
            return;
        }
        ballAttached = true;
        ballVx = 0f;
        ballVy = 0f;
        ballX = paddleX + PADDLE_W / 2f;
        ballY = paddleY - BALL_R - 0.7f;
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w <= 0 || h <= 0) {
            return;
        }
        viewWdp = w / density;
        viewHdp = h / density;
        paddleY = viewHdp - PADDLE_BOTTOM - PADDLE_H;
        brickW = (viewWdp - SIDE_MARGIN * 2f - BRICK_GAP * (COLS - 1)) / COLS;
        if (paddleX <= 0f || oldw == 0) {
            paddleX = (viewWdp - PADDLE_W) / 2f;
        }
        clampPaddle();
        if (ballAttached) {
            ballX = paddleX + PADDLE_W / 2f;
            ballY = paddleY - BALL_R - 0.7f;
        }
    }

    private void clampPaddle() {
        float maxX = Math.max(0f, viewWdp - PADDLE_W);
        if (paddleX < 0f) paddleX = 0f;
        if (paddleX > maxX) paddleX = maxX;
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        attachedToWindow = true;
        startTicking();
    }

    @Override
    protected void onDetachedFromWindow() {
        attachedToWindow = false;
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
        if (ticking || !attachedToWindow || !active || getWindowVisibility() != VISIBLE) {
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
        if (state == STATE_CLEAR) {
            clearTimer += dt;
            if (clearTimer >= CLEAR_DELAY) {
                level++;
                resetLevel();
            }
            return;
        }
        if (state != STATE_RUNNING) {
            return;
        }
        int width = getWidth();
        if (width <= 0 || viewWdp <= 0f) {
            return;
        }

        float dir = 0f;
        if (keyLeft) dir -= 1f;
        if (keyRight) dir += 1f;
        if (stickDir != 0) dir = stickDir;
        if (dir != 0f) {
            paddleX += dir * PADDLE_SPEED * dt;
            clampPaddle();
            if (ballAttached) {
                ballX = paddleX + PADDLE_W / 2f;
                ballY = paddleY - BALL_R - 0.7f;
            }
        }
        if (ballAttached) {
            return;
        }

        // 小步进避免高速穿透砖块或挡板
        int steps = Math.max(1, (int) Math.ceil(dt / 0.006f));
        float sdt = dt / steps;
        for (int s = 0; s < steps; s++) {
            float prevX = ballX;
            float prevY = ballY;
            ballX += ballVx * sdt;
            ballY += ballVy * sdt;

            if (ballX - BALL_R < 0f) {
                ballX = BALL_R;
                ballVx = Math.abs(ballVx);
            } else if (ballX + BALL_R > viewWdp) {
                ballX = viewWdp - BALL_R;
                ballVx = -Math.abs(ballVx);
            }
            // code-20261225-63：顶部边界由整卡覆盖层设定（负值），球可继续飞到左卡上方
            if (ballY < minCenterY) {
                ballY = minCenterY;
                ballVy = Math.abs(ballVy);
            }
            // code-20261225-65：碰到左卡 UI 文字/图标/开关的小格时，吃掉并像撞砖块一样反弹
            if (cardOverlay != null && cardOverlay.isSessionActive()) {
                BreakoutCardOverlay.Hit hit = cardOverlay.tryEat(prevX, prevY, ballX, ballY, BALL_R);
                if (hit.score > 0) {
                    score += hit.score;
                }
                if (hit.hit) {
                    if (hit.flipX) ballVx = -ballVx;
                    if (hit.flipY) ballVy = -ballVy;
                    ballX = prevX;
                    ballY = prevY;
                    normalizeSpeed();
                }
            }

            if (ballVy > 0f
                    && ballX + BALL_R > paddleX
                    && ballX - BALL_R < paddleX + PADDLE_W
                    && ballY + BALL_R >= paddleY
                    && ballY - BALL_R <= paddleY + PADDLE_H) {
                float center = paddleX + PADDLE_W / 2f;
                float rel = (ballX - center) / (PADDLE_W / 2f);
                if (rel < -1f) rel = -1f;
                if (rel > 1f) rel = 1f;
                float angle = rel * 1.02f;
                ballVx = (float) (Math.sin(angle) * ballSpeed);
                ballVy = (float) (-Math.cos(angle) * ballSpeed);
                ballY = paddleY - BALL_R - 0.05f;
            }

            boolean hitBrick = false;
            for (int r = 0; r < ROWS && !hitBrick; r++) {
                float top = BRICK_TOP + r * (BRICK_H + BRICK_GAP);
                float bottom = top + BRICK_H;
                if (ballY + BALL_R <= top || ballY - BALL_R >= bottom) {
                    continue;
                }
                for (int c = 0; c < COLS; c++) {
                    if (!bricks[r][c]) {
                        continue;
                    }
                    float left = SIDE_MARGIN + c * (brickW + BRICK_GAP);
                    float right = left + brickW;
                    if (ballX + BALL_R <= left || ballX - BALL_R >= right) {
                        continue;
                    }
                    bricks[r][c] = false;
                    bricksLeft--;
                    score += (ROWS - r) * 10;
                    ballSpeed = Math.min(MAX_SPEED, ballSpeed + 1.6f);
                    boolean fromSide = (prevX + BALL_R <= left) || (prevX - BALL_R >= right);
                    boolean fromVert = (prevY + BALL_R <= top) || (prevY - BALL_R >= bottom);
                    if (fromSide && !fromVert) {
                        ballVx = -ballVx;
                    } else if (fromVert && !fromSide) {
                        ballVy = -ballVy;
                    } else {
                        ballVx = -ballVx;
                        ballVy = -ballVy;
                    }
                    ballX = prevX;
                    ballY = prevY;
                    normalizeSpeed();
                    hitBrick = true;
                    if (bricksLeft <= 0) {
                        state = STATE_CLEAR;
                        clearTimer = 0f;
                        ballVx = 0f;
                        ballVy = 0f;
                        return;
                    }
                    break;
                }
            }

            if (ballY - BALL_R > viewHdp) {
                loseBall();
                return;
            }
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) {
            return;
        }
        canvas.save();
        // 无边框：不画圆角底框与描边，直接画在卡片白底上
        canvas.scale(density, density);
        float vw = viewWdp;
        float vh = viewHdp;

        // 像素砖块
        for (int r = 0; r < ROWS; r++) {
            float top = BRICK_TOP + r * (BRICK_H + BRICK_GAP);
            for (int c = 0; c < COLS; c++) {
                if (!bricks[r][c]) {
                    continue;
                }
                float left = SIDE_MARGIN + c * (brickW + BRICK_GAP);
                drawBrick(canvas, left, top, brickW, BRICK_H, r);
            }
        }

        // 像素挡板（阶梯两端 + 白色高光条）
        float py = paddleY;
        inkPaint.setColor(COLOR_INK);
        canvas.drawRect(paddleX, py + 0.9f, paddleX + PADDLE_W, py + PADDLE_H, inkPaint);
        canvas.drawRect(paddleX + 2.4f, py, paddleX + PADDLE_W - 2.4f, py + 0.9f, inkPaint);
        canvas.drawRect(paddleX + 5f, py + 1.6f, paddleX + PADDLE_W - 5f, py + 2.35f, paperPaint);

        // 像素球
        if (state == STATE_RUNNING || ballAttached) {
            canvas.drawRect(ballX - BALL_R, ballY - BALL_R, ballX + BALL_R, ballY + BALL_R, inkPaint);
            canvas.drawRect(ballX - BALL_R + 0.7f, ballY - BALL_R + 0.7f,
                    ballX - BALL_R + 1.7f, ballY - BALL_R + 1.7f, paperPaint);
        }

        // HUD：左侧生命与关卡、右侧分数
        drawHearts(canvas, 10f, 7f);
        canvas.drawText(String.format(Locale.US, "LV.%02d", level), 10f, 23f, hudPaint);
        String scoreText = String.format(Locale.US, "%05d", score);
        canvas.drawText(scoreText, vw - 68f, 22f, scorePaint);

        // code-20261226-09：有历史最高分时在当前分左侧显示 HI 00000（位置、间距、样式同小恐龙页）
        if (hiScore > 0) {
            String hiText = "HI " + String.format(Locale.US, "%05d", hiScore);
            float hiRight = vw - 68f - scorePaint.measureText(scoreText) - 8f;
            canvas.drawText(hiText, hiRight, 22f, hiPaint);
        }

        if (state == STATE_OVER) {
            canvas.drawText(gameOverText, vw * 0.5f, 38f, overPaint);
            canvas.drawText(restartHint, vw * 0.5f, 54f, hintPaint);
        } else if (state == STATE_CLEAR) {
            canvas.drawText(clearText, vw * 0.5f, 38f, clearPaint);
            canvas.drawText(String.format(Locale.US, "LV.%02d", level + 1), vw * 0.5f, 54f, hintPaint);
        } else if (ballAttached) {
            canvas.drawText(hasActed ? launchHint : moveHint, vw * 0.5f, 62f, hintPaint);
        }

        drawPageDots(canvas, vw, vh);
        canvas.restore();
    }

    private void drawBrick(Canvas canvas, float x, float y, float w, float h, int row) {
        if (row == 0) {
            inkPaint.setColor(COLOR_INK);
            canvas.drawRect(x, y, x + w, y + h, inkPaint);
            paperPaint.setColor(COLOR_PAPER);
            canvas.drawRect(x + 1.8f, y + 0.8f, x + 3.0f, y + 2.2f, paperPaint);
            canvas.drawRect(x + w - 3.0f, y + 0.8f, x + w - 1.8f, y + 2.2f, paperPaint);
        } else if (row == 1) {
            paperPaint.setColor(COLOR_PAPER);
            canvas.drawRect(x, y, x + w, y + h, paperPaint);
            inkPaint.setColor(COLOR_INK);
            canvas.drawRect(x, y, x + w, y + 0.8f, inkPaint);
            canvas.drawRect(x, y + h - 0.8f, x + w, y + h, inkPaint);
            canvas.drawRect(x, y, x + 0.8f, y + h, inkPaint);
            canvas.drawRect(x + w - 0.8f, y, x + w, y + h, inkPaint);
            float cx = x + w * 0.5f;
            float cy = y + h * 0.5f;
            canvas.drawRect(cx - 1.2f, cy - 0.45f, cx + 1.2f, cy + 0.45f, inkPaint);
        } else {
            paperPaint.setColor(COLOR_PAPER);
            canvas.drawRect(x, y, x + w, y + h, paperPaint);
            inkPaint.setColor(COLOR_INK);
            canvas.drawRect(x, y, x + w, y + 0.8f, inkPaint);
            canvas.drawRect(x, y + h - 0.8f, x + w, y + h, inkPaint);
            canvas.drawRect(x + 1.0f, y + 0.8f, x + 1.8f, y + h - 0.8f, inkPaint);
            canvas.drawRect(x + w - 1.8f, y + 0.8f, x + w - 1.0f, y + h - 0.8f, inkPaint);
            canvas.drawRect(x + 3.4f, y + h * 0.5f - 0.35f, x + w - 3.4f, y + h * 0.5f + 0.35f, inkPaint);
        }
    }

    private void drawHearts(Canvas canvas, float left, float top) {
        float px = 1.15f;
        for (int i = 0; i < 3; i++) {
            int color = i < lives ? COLOR_INK : COLOR_SOFT;
            if (i < lives) {
                inkPaint.setColor(color);
            } else {
                softPaint.setColor(color);
            }
            float ox = left + i * 8.2f;
            for (int r = 0; r < HEART.length; r++) {
                String row = HEART[r];
                for (int c = 0; c < row.length(); c++) {
                    if (row.charAt(c) == '#') {
                        canvas.drawRect(ox + c * px, top + r * px, ox + (c + 1) * px, top + (r + 1) * px,
                                i < lives ? inkPaint : softPaint);
                    }
                }
            }
        }
    }

    /** code-20261225-67：四页小游戏指示点（当前打方块页第 3 点高亮）。 */
    private void drawPageDots(Canvas canvas, float vw, float vh) {
        float cx = vw / 2f;
        float y = 10f;
        float gap = 11f;
        for (int i = 0; i < 4; i++) {
            drawDot(canvas, cx + (i - 1.5f) * gap, y, i == 2);
        }
    }

    private void drawDot(Canvas canvas, float x, float y, boolean active) {
        if (active) {
            // code-20261226-04：当前页指示点改为宽胶囊（青绿实心）；画布已按 density 缩放，用 dp 数值
            dotFillPaint.setColor(0xFF1F9E8C);
            canvas.drawRoundRect(x - 4.2f, y - 1.9f, x + 4.2f, y + 1.9f, 1.9f, 1.9f, dotFillPaint);
        } else {
            dotRingPaint.setAlpha(150);
            canvas.drawCircle(x, y, 1.7f, dotRingPaint);
            dotFillPaint.setColor(0xAA4A5565);
            canvas.drawCircle(x, y, 1.25f, dotFillPaint);
        }
    }
}