package io.github.maxwall.rpdlshot;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Build;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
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
    // code-20261226-04：冷启动/重开前的待机态，等待首次 A 输入再开始奔跑，避免自动跑动自动死亡
    private static final int STATE_READY = 2;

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

    // code-20261226-08：原版手感三件套（可变跳高 / 空中速降 / 下蹲）
    /** 最小跳高（dp）：松键前至少升到这个高度，之后松开才砍掉上升速度 → 轻点＝矮跳。 */
    private static final float MIN_JUMP_DP = 21f;
    /** 空中按 ↓ 速降时的重力倍率（原版 SPEED_DROP_COEFFICIENT = 3）。 */
    private static final float DROP_GRAVITY_MULT = 3f;
    /** 下蹲帧切换间隔（秒），对齐原版 125ms。 */
    private static final float DUCK_FRAME_SEC = 0.125f;

    /** code-20261226-08：下蹲姿态像素图，32 列 × 13 行（按原版素材同一 4px/格采样复刻）。 */
    private static final int DUCK_COLS = 32;
    private static final int DUCK_ROWS = 13;

    // code-20261226-06：最高分本地存储键（与截图设置共用 prefs 文件）
    private static final String PREF_KEY_HI = "dino_hi_score";
    /** 死亡轻震动时长（ms）。 */
    private static final long DEATH_VIBRATE_MS = 28L;

    /**
     * code-20261226-07：小恐龙身体像素图，改为按用户提供的原版参考图 1:1 复刻。
     * 26 列 × 20 行（占画布第 0..19 行），'#' 为实心像素，'.' 为透明；眼洞在第 4 行第 16 列。
     */
    private static final String[] DINO_BODY = {
            "..........................",
            "..........................",
            "..........................",
            "...............########...",
            "..............##.#######..",
            "..............##########..",
            "..............##########..",
            "..............##########..",
            "..............#####.......",
            "..............########....",
            "....#........#####........",
            "....#......#######........",
            "....##....##########......",
            "....###..#########.#......",
            "....##############........",
            "....##############........",
            ".....#############........",
            "......###########.........",
            ".......#########..........",
            "........#######..........."
    };

    /** 腿像素图（26 列 × 4 行，占画布第 20..23 行）：站姿 / 死亡定格。 */
    private static final String[] LEG_A = {
            ".........###.##...........",
            ".........##...#...........",
            ".........#....#...........",
            ".........##...##.........."
    };

    /** 腿像素图：跑步另一帧（右腿抬起）。 */
    private static final String[] LEG_B = {
            ".........###.##...........",
            ".........##...#...........",
            ".........#....##..........",
            ".........##..............."
    };

    /** 腿像素图：跳跃收腿。 */
    private static final String[] LEG_AIR = {
            ".........###.##...........",
            ".........##...#...........",
            ".........##...##..........",
            ".........................."
    };

    /** code-20261226-08：下蹲帧 A（32 列 × 13 行，墨迹占列 4..31，底边贴地）。 */
    private static final String[] DUCK_A = {
            "....#.................#########.",
            "....###....#########.###########",
            "....############################",
            ".....###########################",
            "......##########################",
            ".......#########################",
            "........###################.....",
            ".........############.########..",
            "..........###########...........",
            ".........##.####..###...........",
            ".........######...###...........",
            "............##..................",
            "............###................."
    };

    /** code-20261226-08：下蹲帧 B（另一条腿在前）。 */
    private static final String[] DUCK_B = {
            "....#.................#########.",
            "....###....#########.###########",
            "....############################",
            ".....###########################",
            "......##########################",
            ".......#########################",
            "........###################.....",
            ".........############.########..",
            "..........###########...........",
            ".........####.###.###...........",
            ".........###......###...........",
            ".........##.....................",
            ".........###...................."
    };

    /**
     * code-20261226-08：分块判定盒（单位＝像素格，值为 {左列, 上行, 右列(不含), 下行(不含)}）。
     * 站立/奔跑/跳跃用 3 块（头 / 躯干 / 腿），下蹲用 1 块扁盒；坐标相对精灵左上角。
     */
    private static final int[][] HIT_BOXES_STAND = {
            {14, 3, 24, 10},   // 头
            {4, 9, 20, 20},    // 躯干
            {9, 20, 16, 24}    // 腿
    };
    private static final int[] HIT_BOX_DUCK = {4, 1, 32, 13};

    private final float density;
    private final Context appContext;
    private final String chipText;
    private final String jumpHint;
    private final String gameOverText;
    private final String restartHint;

    private final Paint pixelPaint = new Paint();
    private final Paint eyePaint = new Paint();
    private final Paint groundPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint scorePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hiPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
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
    private int state = STATE_READY;

    private float dinoY = 0f;      // 离地高度（px，向上为正）
    private float dinoVy = 0f;     // 垂直速度（px/s，向上为正）
    private boolean jumping = false;
    private boolean hasJumped = false;

    // code-20261226-08：原版手感三件套状态
    private boolean jumpHeld = false;
    private boolean duckHeld = false;
    private boolean ducking = false;
    private boolean speedDrop = false;
    private boolean reachedMinHeight = false;

    private float runTime = 0f;
    private float groundPhase = 0f;
    private float distanceDp = 0f;
    private float speedDp = BASE_SPEED_DP;
    private int score = 0;
    private int hiScore = 0;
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
            // code-20261226-06：READY/OVER 静止态不再空转重绘，直接停表；下次输入时再启动
            if (state == STATE_RUNNING) {
                postOnAnimation(this);
            } else {
                ticking = false;
                removeCallbacks(this);
            }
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
        appContext = context.getApplicationContext();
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

        // code-20261226-06：死亡"惊讶眼"用卡片白底色在头部挖出更大的眼洞
        eyePaint.setAntiAlias(false);
        eyePaint.setStyle(Paint.Style.FILL);
        eyePaint.setColor(Color.WHITE);

        groundPaint.setStyle(Paint.Style.FILL);
        groundPaint.setColor(COLOR_GROUND);

        Typeface monoBold = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD);
        scorePaint.setTypeface(monoBold);
        scorePaint.setTextSize(dp(11));
        scorePaint.setTextAlign(Paint.Align.RIGHT);
        scorePaint.setColor(COLOR_HINT);

        // code-20261226-06：HI 最高分（比当前分更淡，避免抢注意力）
        hiPaint.setTypeface(monoBold);
        hiPaint.setTextSize(dp(11));
        hiPaint.setTextAlign(Paint.Align.RIGHT);
        hiPaint.setColor(0xFFB4BCC8);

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

        // code-20261226-06：读取本地最高分
        try {
            hiScore = appContext.getSharedPreferences(CaptureController.PREFS, 0).getInt(PREF_KEY_HI, 0);
        } catch (Throwable ignored) {
            hiScore = 0;
        }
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
        state = STATE_READY;
        obstacles.clear();
        dinoY = 0f;
        dinoVy = 0f;
        jumping = false;
        hasJumped = false;
        // code-20261226-08：重置三件套状态（按住中的键保持 held，避免重开后卡在下蹲）
        ducking = false;
        speedDrop = false;
        reachedMinHeight = false;
        runTime = 0f;
        groundPhase = 0f;
        distanceDp = 0f;
        speedDp = BASE_SPEED_DP;
        score = 0;
        nextGapPx = dp(75);
    }

    /** 手柄 A / 上方向键 / 屏幕点击 / 摇杆向上统一入口（按下）。 */
    public void onJumpInput() {
        jumpHeld = true;
        // code-20261226-04：OVER 先重置回 READY；READY 由本次输入开始奔跑（并顺势起跳）；RUNNING 才跳跃
        if (state == STATE_OVER) {
            resetGame();
        }
        if (state == STATE_READY) {
            state = STATE_RUNNING;
            runTime = 0f;
        }
        if (state == STATE_RUNNING && !jumping && dinoY <= 0.5f) {
            // code-20261226-08：下蹲中按跳 → 先起身再起跳
            ducking = false;
            jumping = true;
            dinoVy = JUMP_V_DP * density;
            hasJumped = true;
            reachedMinHeight = false;
            speedDrop = false;
        }
        // code-20261226-06：进入 RUNNING 后启动帧循环（待机时已停表）
        startTicking();
        invalidate();
    }

    /**
     * code-20261226-08：跳跃键松开。可变跳高——已越过最小跳高就把上升速度砍掉（轻点＝矮跳）。
     */
    public void onJumpRelease() {
        jumpHeld = false;
        if (state == STATE_RUNNING && jumping && reachedMinHeight && dinoVy > 0f) {
            dinoVy = 0f;
        }
    }

    /** code-20261226-08：↓ 按下——空中＝速降（重力×3 并立刻停止上升），地面＝下蹲。 */
    public void onDuckInput() {
        duckHeld = true;
        if (state != STATE_RUNNING) {
            return;
        }
        if (jumping || dinoY > 0.5f) {
            speedDrop = true;
            if (dinoVy > 0f) {
                dinoVy = 0f;
            }
        } else {
            ducking = true;
        }
        startTicking();
        invalidate();
    }

    /** code-20261226-08：↓ 松开——起身并取消速降。 */
    public void onDuckRelease() {
        duckHeld = false;
        ducking = false;
        speedDrop = false;
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        // code-20261226-06：像素网格统一取整（1 像素块 = 整数 px），恐龙与仙人掌共用同一网格
        groundY = Math.round(h - dp(11));
        dinoX = Math.round(dp(18));
        pixelUnit = Math.max(1f, Math.round(dp(34) / 24f));
        dinoH = 24f * pixelUnit;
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
        // code-20261226-06：READY/OVER 静止态不启动帧循环（省电），由输入触发
        if (ticking || !attached || !active || getWindowVisibility() != VISIBLE
                || state != STATE_RUNNING) {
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
        // code-20261226-04：仅 RUNNING 推进；READY/OVER 静止（等待输入）
        if (state != STATE_RUNNING) {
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
            // code-20261226-08：速降时重力 ×3；越过最小跳高后松键即砍掉上升速度（可变跳高）
            float g = GRAVITY_DP * density * (speedDrop ? DROP_GRAVITY_MULT : 1f);
            dinoVy -= g * dt;
            dinoY += dinoVy * dt;
            if (!reachedMinHeight && dinoY >= MIN_JUMP_DP * density) {
                reachedMinHeight = true;
                if (!jumpHeld && dinoVy > 0f) {
                    dinoVy = 0f;
                }
            }
            if (dinoY <= 0f) {
                dinoY = 0f;
                dinoVy = 0f;
                jumping = false;
                speedDrop = false;
                reachedMinHeight = false;
                // code-20261226-08：落地时仍按着 ↓ → 直接进入下蹲
                if (duckHeld) {
                    ducking = true;
                }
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

        // code-20261226-08：分块判定——站立/奔跑/跳跃用头/躯干/腿 3 块，下蹲用 1 块扁盒
        float spriteTop = groundY - dinoY - (ducking ? DUCK_ROWS : 24f) * pixelUnit;
        float dinoSpanLeft = dinoX;
        float dinoSpanRight = dinoX + DUCK_COLS * pixelUnit;
        for (int i = 0; i < obstacles.size(); i++) {
            Obstacle o = obstacles.get(i);
            float oLeft = o.x + dp(1);
            float oRight = o.x + o.w - dp(1);
            float oTop = groundY - o.h + dp(1);
            if (oRight <= dinoSpanLeft || oLeft >= dinoSpanRight) {
                continue;
            }
            boolean hit;
            if (ducking) {
                hit = boxHit(HIT_BOX_DUCK, spriteTop, oLeft, oRight, oTop);
            } else {
                hit = false;
                for (int b = 0; b < HIT_BOXES_STAND.length && !hit; b++) {
                    hit = boxHit(HIT_BOXES_STAND[b], spriteTop, oLeft, oRight, oTop);
                }
            }
            if (hit) {
                // code-20261226-06：死亡定格在当前高度（不再瞬移落地），更新 HI 并轻震
                state = STATE_OVER;
                if (score > hiScore) {
                    hiScore = score;
                    saveHiScore();
                }
                vibrateDeath();
                break;
            }
        }
    }

    /** code-20261226-08：单个判定块（像素格坐标）与障碍外框（已内缩 1dp）是否相交。 */
    private boolean boxHit(int[] box, float spriteTop, float oLeft, float oRight, float oTop) {
        float bLeft = dinoX + box[0] * pixelUnit;
        float bRight = dinoX + box[2] * pixelUnit;
        float bTop = spriteTop + box[1] * pixelUnit;
        float bBottom = spriteTop + box[3] * pixelUnit;
        return bLeft < oRight && bRight > oLeft && bTop < groundY && bBottom > oTop;
    }

    private void spawnObstacle(int width) {
        boolean big = random.nextFloat() < 0.36f;
        float w = (big ? 21f : 12f) * density;
        // code-20261226-06：大仙人掌高度上限 21dp→19dp（17~19dp），消除开局"卡帧才能过"的零容错窗口；
        // 小仙人掌保持 15.5~18.5dp 不变
        float h = big
                ? (17f + random.nextFloat() * 2f) * density
                : (15.5f + random.nextFloat() * 3f) * density;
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
        float scoreRight = w - dp(68);
        canvas.drawText(scoreText, scoreRight, dp(22), scorePaint);

        // code-20261226-06：有历史最高分时在当前分左侧显示 HI 00000
        float hiLeft = Float.MAX_VALUE;
        if (hiScore > 0) {
            String hiText = "HI " + String.format(Locale.US, "%05d", hiScore);
            float hiRight = scoreRight - scorePaint.measureText(scoreText) - dp(8);
            canvas.drawText(hiText, hiRight, dp(22), hiPaint);
            hiLeft = hiRight - hiPaint.measureText(hiText);
        }

        // code-20261226-06：提示 / GAME OVER 文字按实测宽度避让右上角 HI（至少留 12dp），
        // 同时保证不越出左边界；无 HI 时保持原来的 0.48w 居中
        float centerX = w * 0.48f;
        if (hiScore > 0) {
            float maxTextW = Math.max(overPaint.measureText(gameOverText),
                    Math.max(hintPaint.measureText(jumpHint), hintPaint.measureText(restartHint)));
            float limit = hiLeft - dp(12) - maxTextW / 2f;
            float minCenter = dp(9) + maxTextW / 2f;
            centerX = Math.max(minCenter, Math.min(centerX, limit));
        }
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
        float gap = dp(11);
        for (int i = 0; i < 4; i++) {
            drawDot(canvas, cx + (i - 1.5f) * gap, y, i == 0);
        }
    }

    private void drawDot(Canvas canvas, float x, float y, boolean active) {
        if (active) {
            // code-20261226-04：当前页指示点改为宽胶囊（青绿实心）
            float hw = dp(4.2f);
            float hh = dp(1.9f);
            dotFillPaint.setColor(0xFF1F9E8C);
            canvas.drawRoundRect(x - hw, y - hh, x + hw, y + hh, hh, hh, dotFillPaint);
        } else {
            dotRingPaint.setAlpha(150);
            canvas.drawCircle(x, y, dp(1.7f), dotRingPaint);
            dotFillPaint.setColor(0xAA4A5565);
            canvas.drawCircle(x, y, dp(1.25f), dotFillPaint);
        }
    }

    private void drawDino(Canvas canvas) {
        float left = dinoX;
        // code-20261226-08：下蹲姿态（2 帧，125ms 切换），底边贴地
        if (ducking) {
            float duckTop = Math.round(groundY - dinoY - DUCK_ROWS * pixelUnit);
            boolean duckFrame = ((int) (runTime / DUCK_FRAME_SEC)) % 2 == 0;
            drawPixelRows(canvas, duckFrame ? DUCK_A : DUCK_B, left, duckTop, 0);
            return;
        }

        // code-20261226-06：纵向按整数像素对齐，跳跃过程保持像素块整齐
        float top = Math.round(groundY - dinoY - 24f * pixelUnit);
        drawPixelRows(canvas, DINO_BODY, left, top, 0);

        // code-20261226-07：腿改为原版像素图（站姿/跑步另一帧/跳跃收腿），紧接身体下方 4 行
        boolean air = jumping || dinoY > 0.5f;
        String[] legs;
        if (state == STATE_OVER) {
            legs = LEG_A;
        } else if (air) {
            legs = LEG_AIR;
        } else {
            boolean frame = ((int) (runTime / 0.09f)) % 2 == 0;
            legs = frame ? LEG_A : LEG_B;
        }
        drawPixelRows(canvas, legs, left, top, DINO_BODY.length);

        // code-20261226-06：死亡"惊讶眼"——把原 1×1 的眼洞扩成 3×3（用卡片白底色挖空）
        // code-20261226-07：眼洞位置随原版造型移到第 4 行第 16 列，挖空范围取 cols15-17 × rows4-6
        if (state == STATE_OVER) {
            canvas.drawRect(left + 15 * pixelUnit, top + 4 * pixelUnit,
                    left + 18 * pixelUnit, top + 7 * pixelUnit, eyePaint);
        }
    }

    /** 按像素图逐行绘制（同一行连续 '#' 合并成一个矩形）。rowOffset 为该图在画布中的起始行。 */
    private void drawPixelRows(Canvas canvas, String[] rows, float left, float top, int rowOffset) {
        for (int r = 0; r < rows.length; r++) {
            String row = rows[r];
            int c = 0;
            int len = row.length();
            while (c < len) {
                if (row.charAt(c) == '#') {
                    int s = c;
                    while (c < len && row.charAt(c) == '#') {
                        c++;
                    }
                    canvas.drawRect(left + s * pixelUnit, top + (rowOffset + r) * pixelUnit,
                            left + c * pixelUnit, top + (rowOffset + r + 1) * pixelUnit, pixelPaint);
                } else {
                    c++;
                }
            }
        }
    }

    private void drawObstacle(Canvas canvas, Obstacle o) {
        // code-20261226-06：仙人掌改为与恐龙同一像素网格（unit=pixelUnit，整数行列），不再用 w*0.36 的碎矩形
        // 注意 o.w / o.h 均为 px，直接除以像素单位换算格数
        int rows = Math.max(6, Math.round(o.h / pixelUnit));
        if (o.big) {
            int cols = Math.max(5, Math.round((o.w / 2f) / pixelUnit));
            int shortRows = Math.max(5, rows - 2);
            drawCactusGrid(canvas, o.x, cols, shortRows);
            drawCactusGrid(canvas, o.x + cols * pixelUnit, cols, rows);
        } else {
            int cols = Math.max(5, Math.round(o.w / pixelUnit));
            drawCactusGrid(canvas, o.x, cols, rows);
        }
    }

    /**
     * 在统一像素网格上画一株仙人掌：主干 2 格宽居中，左臂偏矮、右臂偏高，手臂粗 1 格。
     * x 为左边界（px），cols/rows 为占用的格数，底边贴地面线。
     */
    private void drawCactusGrid(Canvas canvas, float x, int cols, int rows) {
        float u = pixelUnit;
        float left = Math.round(x);
        float top = groundY - rows * u;
        int t0 = (cols - 2) / 2;
        int t1 = t0 + 1;
        // 主干
        canvas.drawRect(left + t0 * u, top, left + (t1 + 1) * u, groundY, pixelPaint);
        // 左臂（偏矮）
        int lCol = Math.max(0, t0 - 2);
        int lRow = Math.min(rows - 2, Math.max(2, Math.round(rows * 0.42f)));
        int lTop = Math.max(1, lRow - Math.max(2, Math.round(rows * 0.22f)));
        canvas.drawRect(left + lCol * u, top + lTop * u,
                left + (lCol + 1) * u, top + (lRow + 1) * u, pixelPaint);
        canvas.drawRect(left + lCol * u, top + lRow * u,
                left + t0 * u, top + (lRow + 1) * u, pixelPaint);
        // 右臂（偏高）
        int rCol = Math.min(cols - 1, t1 + 2);
        int rRow = Math.min(rows - 2, Math.max(3, Math.round(rows * 0.58f)));
        int rTop = Math.max(2, rRow - Math.max(2, Math.round(rows * 0.18f)));
        canvas.drawRect(left + rCol * u, top + rTop * u,
                left + (rCol + 1) * u, top + (rRow + 1) * u, pixelPaint);
        canvas.drawRect(left + (t1 + 1) * u, top + rRow * u,
                left + (rCol + 1) * u, top + (rRow + 1) * u, pixelPaint);
    }

    /** code-20261226-06：最高分写入本地 prefs。 */
    private void saveHiScore() {
        try {
            appContext.getSharedPreferences(CaptureController.PREFS, 0)
                    .edit().putInt(PREF_KEY_HI, hiScore).apply();
        } catch (Throwable ignored) {
        }
    }

    /** code-20261226-06：死亡时一次短震动（28ms）；无马达或异常时静默跳过。 */
    private void vibrateDeath() {
        try {
            Vibrator vibrator;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                VibratorManager vm = (VibratorManager) appContext
                        .getSystemService(Context.VIBRATOR_MANAGER_SERVICE);
                vibrator = vm != null ? vm.getDefaultVibrator() : null;
            } else {
                vibrator = (Vibrator) appContext.getSystemService(Context.VIBRATOR_SERVICE);
            }
            if (vibrator == null || !vibrator.hasVibrator()) {
                return;
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createOneShot(DEATH_VIBRATE_MS,
                        VibrationEffect.DEFAULT_AMPLITUDE));
            } else {
                vibrator.vibrate(DEATH_VIBRATE_MS);
            }
        } catch (Throwable ignored) {
        }
    }
}