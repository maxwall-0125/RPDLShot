package io.github.maxwall.rpdlshot;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.View;

import java.util.Locale;

/**
 * code-20261225-38：FC 像素平台闯关小游戏（与 Dino Runner 左右滑动切换）。
 * 红帽像素小人、问号砖块、水管、蘑菇怪、金币、坑与终点旗杆；
 * 手柄 ←→ 移动、A / ↑ 跳跃（也支持键盘方向键/空格与点击跳跃）。
 */
public class MarioGameView extends View {

    private static final int STATE_PLAYING = 0;
    private static final int STATE_DEAD = 1;
    private static final int STATE_CLEAR = 2;
    // code-20261226-04：冷启动待机态，等待首次 A 输入再开始，避免自动跑动自动死亡
    private static final int STATE_READY = 3;

    // code-20261225-39：FC 像素闯关改为黑白像素风格（墨黑 / 纸白 / 灰阶，单色）
    private static final int COLOR_INK = 0xFF1F252E;
    private static final int COLOR_MID = 0xFF566272;
    private static final int COLOR_SOFT = 0xFFD3D9E3;
    private static final int COLOR_GROUND_FILL = 0xFFE7EBF1;
    private static final int COLOR_PAPER = 0xFFFFFFFF;
    // code-20261226-09：最高分 HI（样式与小恐龙一致：等宽粗体、比当前分更淡的灰色，带白描边保证压在云上也能看清）
    private static final int COLOR_HI = 0xFFB4BCC8;
    private static final String PREF_KEY_HI = "mario_hi_score";

    private static final int COLOR_CLOUD = COLOR_PAPER;
    private static final int COLOR_HILL = COLOR_SOFT;
    private static final int COLOR_GROUND = COLOR_GROUND_FILL;
    private static final int COLOR_GROUND_LINE = COLOR_INK;
    private static final int COLOR_PIT = COLOR_INK;
    private static final int COLOR_PIPE_DARK = COLOR_INK;
    private static final int COLOR_PIPE_LIGHT = COLOR_PAPER;
    private static final int COLOR_BLOCK_DARK = COLOR_INK;
    private static final int COLOR_BRICK = COLOR_PAPER;
    private static final int COLOR_BRICK_LINE = COLOR_INK;
    private static final int COLOR_QUESTION = COLOR_INK;
    private static final int COLOR_QUESTION_TEXT = COLOR_PAPER;
    private static final int COLOR_COIN_DARK = COLOR_INK;
    private static final int COLOR_COIN = COLOR_PAPER;
    private static final int COLOR_COIN_HI = COLOR_INK;
    private static final int COLOR_POLE = COLOR_INK;

    private static final float VIEW_H_DP = 84f;
    private static final float GROUND_H = 10f;
    private static final float WORLD_W = 640f;
    private static final float FLAG_X = 606f;
    private static final float PIT_X = 268f;
    private static final float PIT_W = 14f;

    private static final float PLAYER_W = 10f;
    private static final float PLAYER_H = 20f;
    private static final float MOVE_SPEED = 72f;
    private static final float JUMP_V = 220f;
    private static final float GRAVITY = 900f;
    private static final float BLOCK_BOTTOM = 30f;
    private static final float BLOCK_SIZE = 12f;
    private static final float BLOCK_TOP = BLOCK_BOTTOM + BLOCK_SIZE;
    private static final float SPRITE_PIX = 1.32f;
    private static final float GOOMBA_W = 11f;
    private static final float GOOMBA_H = 8.8f;

    /** 12×16 小像素人：红帽、肤色脸、棕发胡须、蓝背带裤、棕鞋。 */
    private static final String[] PLAYER_SPRITE = {
            "....RRRRR...",
            "...RRRRRRRR.",
            "...BBBSSSS..",
            "..BSBSSSSS..",
            "..BSBBSSSS..",
            "..BBSSSSSS..",
            "....SSSSS...",
            "...RURUR....",
            "..RRURRUR...",
            ".RRRUURRRR..",
            ".SSRUUUSSS..",
            ".SSSUUUSSS..",
            "..UUUUUUU...",
            "..UUU.UUU...",
            "..BBB.BBB...",
            ".BBBB.BBBB.."
    };

    /** 10×8 蘑菇怪。 */
    private static final String[] GOOMBA_SPRITE = {
            "..BBBBBB..",
            ".BBBBBBBB.",
            "BBWWBBWWBB",
            "BBWKBBWKBB",
            "BBBBBBBBBB",
            ".BBBBBBBB.",
            "..BB..BB..",
            ".BBB..BBB."
    };

    private static final class Block {
        final float x;
        final boolean question;
        boolean used;
        float bump;

        Block(float x, boolean question) {
            this.x = x;
            this.question = question;
        }
    }

    private static final class Pipe {
        final float x;
        final float w;
        final float h;

        Pipe(float x, float w, float h) {
            this.x = x;
            this.w = w;
            this.h = h;
        }
    }

    private static final class Goomba {
        final float anchor;
        final float range;
        final float speed;
        float x;
        float dir = -1f;
        boolean alive = true;
        float squashT;

        Goomba(float anchor, float range, float speed) {
            this.anchor = anchor;
            this.range = range;
            this.speed = speed;
            this.x = anchor;
        }
    }

    private static final class Coin {
        final float x;
        final float y;
        boolean got;

        Coin(float x, float y) {
            this.x = x;
            this.y = y;
        }
    }

    private final Block[] blocks = {
            new Block(86f, false),
            new Block(98f, true),
            new Block(110f, false),
            new Block(122f, true),
            new Block(418f, false),
            new Block(430f, true),
            new Block(442f, false),
            new Block(454f, true)
    };

    private final Pipe[] pipes = {
            new Pipe(172f, 14f, 15f),
            new Pipe(218f, 14f, 19f)
    };

    private final Goomba[] goombas = {
            new Goomba(148f, 22f, 18f),
            new Goomba(332f, 28f, 18f),
            new Goomba(468f, 24f, 22f)
    };

    private final Coin[] coins = {
            new Coin(52f, 11f), new Coin(58f, 15f), new Coin(64f, 11f),
            new Coin(150f, 22f),
            new Coin(202f, 24f),
            new Coin(296f, 12f), new Coin(304f, 16f), new Coin(312f, 12f),
            new Coin(376f, 11f), new Coin(382f, 15f), new Coin(388f, 11f),
            new Coin(548f, 12f), new Coin(556f, 16f), new Coin(564f, 12f)
    };

    private final float density;
    private final Context appContext;
    private float viewWdp = 360f;
    private float viewHdp = VIEW_H_DP;
    private float groundTop = VIEW_H_DP - GROUND_H;

    private final Paint cloudPaint = new Paint();
    private final Paint hillPaint = new Paint();
    private final Paint groundPaint = new Paint();
    private final Paint groundLinePaint = new Paint();
    private final Paint pitPaint = new Paint();
    private final Paint pipeDarkPaint = new Paint();
    private final Paint pipeLightPaint = new Paint();
    private final Paint blockDarkPaint = new Paint();
    private final Paint brickPaint = new Paint();
    private final Paint brickLinePaint = new Paint();
    private final Paint questionPaint = new Paint();
    private final Paint questionTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint coinDarkPaint = new Paint();
    private final Paint coinPaint = new Paint();
    private final Paint coinHiPaint = new Paint();
    private final Paint polePaint = new Paint();
    private final Paint flagPaint = new Paint();
    private final Paint spritePaint = new Paint();
    private final Paint hudPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hudSmallPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint overPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotRingPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final String clearText;
    private final String gameOverText;
    private final String restartHint;
    private final String moveHint;

    private boolean active = true;
    private boolean ticking = false;
    private long lastTickMs = 0;
    private boolean attached = false;

    private int state = STATE_PLAYING;
    private float playerX;
    private float playerY;
    private float playerVy;
    private float playerPrevY;
    private boolean onGround = true;
    private int facing = 1;
    private float cameraX = 0f;
    private float runTime = 0f;
    private int score = 0;
    private int hiScore = 0;
    private int coinCount = 0;
    private boolean hasActed = false;

    private boolean keyLeft = false;
    private boolean keyRight = false;
    private int stickDir = 0;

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

    public MarioGameView(Context context) {
        super(context);
        density = getResources().getDisplayMetrics().density;
        appContext = context.getApplicationContext();
        clearText = context.getString(R.string.mario_clear);
        gameOverText = context.getString(R.string.dino_game_over);
        restartHint = context.getString(R.string.dino_hint_restart);
        moveHint = context.getString(R.string.mario_hint_move);

        setClickable(false);
        setFocusable(false);
        setContentDescription("FC pixel platformer");

        Typeface monoBold = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD);

        cloudPaint.setColor(COLOR_CLOUD);
        hillPaint.setColor(COLOR_HILL);
        groundPaint.setColor(COLOR_GROUND);
        groundLinePaint.setColor(COLOR_GROUND_LINE);
        groundLinePaint.setStrokeWidth(0.55f);
        pitPaint.setColor(COLOR_PIT);
        pipeDarkPaint.setColor(COLOR_PIPE_DARK);
        pipeLightPaint.setColor(COLOR_PIPE_LIGHT);
        blockDarkPaint.setColor(COLOR_BLOCK_DARK);
        brickPaint.setColor(COLOR_BRICK);
        brickLinePaint.setColor(COLOR_BRICK_LINE);
        questionPaint.setColor(COLOR_QUESTION);
        questionTextPaint.setTypeface(monoBold);
        questionTextPaint.setTextSize(8.5f);
        questionTextPaint.setTextAlign(Paint.Align.CENTER);
        questionTextPaint.setColor(COLOR_QUESTION_TEXT);
        coinDarkPaint.setColor(COLOR_COIN_DARK);
        coinPaint.setColor(COLOR_COIN);
        coinHiPaint.setColor(COLOR_COIN_HI);
        polePaint.setColor(COLOR_POLE);
        flagPaint.setColor(COLOR_INK);
        spritePaint.setAntiAlias(false);

        hudPaint.setTypeface(monoBold);
        hudPaint.setTextSize(8.5f);
        hudPaint.setTextAlign(Paint.Align.LEFT);
        hudPaint.setColor(COLOR_INK);
        hudSmallPaint.setTypeface(monoBold);
        hudSmallPaint.setTextSize(7.5f);
        hudSmallPaint.setColor(COLOR_INK);
        hintPaint.setTypeface(monoBold);
        hintPaint.setTextSize(9f);
        hintPaint.setTextAlign(Paint.Align.CENTER);
        hintPaint.setColor(COLOR_MID);
        overPaint.setTypeface(monoBold);
        overPaint.setTextSize(13f);
        overPaint.setTextAlign(Paint.Align.CENTER);
        overPaint.setColor(COLOR_INK);
        shadowPaint.setTypeface(monoBold);
        shadowPaint.setTextAlign(Paint.Align.CENTER);
        shadowPaint.setColor(COLOR_PAPER);
        dotRingPaint.setColor(0xFFE3E7EE);
        dotFillPaint.setStyle(Paint.Style.FILL);

        resetGame();
        // code-20261226-04：冷启动进入待机态，等待玩家首次 A 输入再开始（会话内切页由 setActive 保留状态）
        state = STATE_READY;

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

    private float dp(float v) {
        return v * density;
    }

    /** code-20261225-38：滑动切到 Dino 页时暂停本页动画。 */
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
        }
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

    public void onJumpInput() {
        if (state == STATE_DEAD || state == STATE_CLEAR) {
            resetGame();
            invalidate();
            return;
        }
        // code-20261226-04：READY 由本次输入开始奔跑（并顺势起跳），冷启动不自动跑动
        if (state == STATE_READY) {
            state = STATE_PLAYING;
        }
        if (onGround) {
            playerVy = JUMP_V;
            onGround = false;
            hasActed = true;
        }
        invalidate();
    }

    private void resetGame() {
        state = STATE_PLAYING;
        // code-20261226-09：重开/结束本局前，先把本局成绩计入最高分
        commitHiScore();
        playerX = 14f;
        playerY = 0f;
        playerVy = 0f;
        playerPrevY = 0f;
        onGround = true;
        facing = 1;
        cameraX = 0f;
        runTime = 0f;
        score = 0;
        coinCount = 0;
        hasActed = false;
        clearInput();
        for (Block b : blocks) {
            b.used = false;
            b.bump = 0f;
        }
        for (Goomba g : goombas) {
            g.x = g.anchor;
            g.dir = -1f;
            g.alive = true;
            g.squashT = 0f;
        }
        for (Coin c : coins) {
            c.got = false;
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        viewWdp = w / density;
        viewHdp = h / density;
        groundTop = viewHdp - GROUND_H;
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

    private void setDead() {
        state = STATE_DEAD;
        // code-20261226-09：掉坑 / 被蘑菇怪撞到即本局结束，刷新最高分
        commitHiScore();
        clearInput();
        onGround = true;
        playerVy = 0f;
    }

    private float supportAt(float px, float prevY) {
        float centerX = px + PLAYER_W / 2f;
        float support = (centerX > PIT_X && centerX < PIT_X + PIT_W) ? -999f : 0f;
        float left = px + 1f;
        float right = px + PLAYER_W - 1f;
        for (Pipe p : pipes) {
            if (right > p.x && left < p.x + p.w && prevY >= p.h - 0.05f) {
                if (p.h > support) {
                    support = p.h;
                }
            }
        }
        return support;
    }

    private void update(float dt) {
        if (state != STATE_PLAYING || dt <= 0f || getWidth() <= 0) {
            return;
        }
        runTime += dt;
        int dir = 0;
        if (keyLeft) dir--;
        if (keyRight) dir++;
        if (dir == 0) dir = stickDir;
        if (dir != 0) {
            hasActed = true;
            facing = dir > 0 ? 1 : -1;
        }

        // 水平移动 & 水管侧面阻挡
        float prevX = playerX;
        playerX += dir * MOVE_SPEED * dt;
        if (playerX < 0f) playerX = 0f;
        if (playerX > WORLD_W - PLAYER_W) playerX = WORLD_W - PLAYER_W;
        for (Pipe p : pipes) {
            if (playerY < p.h - 0.2f && playerX + PLAYER_W > p.x && playerX < p.x + p.w) {
                if (prevX + PLAYER_W <= p.x + 0.01f) {
                    playerX = p.x - PLAYER_W;
                } else if (prevX >= p.x + p.w - 0.01f) {
                    playerX = p.x + p.w;
                } else {
                    playerX = prevX < p.x ? p.x - PLAYER_W : p.x + p.w;
                }
            }
        }

        // 跳跃时从侧面撞到砖块/问号块：挡住，避免像素小人穿进砖块里
        for (Block b : blocks) {
            if (playerY + PLAYER_H > BLOCK_BOTTOM + 0.5f && playerY < BLOCK_TOP) {
                if (playerX + PLAYER_W > b.x && playerX < b.x + BLOCK_SIZE) {
                    if (prevX + PLAYER_W <= b.x + 0.01f) {
                        playerX = b.x - PLAYER_W;
                    } else if (prevX >= b.x + BLOCK_SIZE - 0.01f) {
                        playerX = b.x + BLOCK_SIZE;
                    } else {
                        playerX = prevX < b.x ? b.x - PLAYER_W : b.x + BLOCK_SIZE;
                    }
                }
            }
        }

        // 砖块回弹计时
        for (Block b : blocks) {
            if (b.bump > 0f) {
                b.bump = Math.max(0f, b.bump - dt);
            }
        }

        // 竖向物理
        playerPrevY = playerY;
        playerVy -= GRAVITY * dt;
        playerY += playerVy * dt;

        // 从下方顶砖块 / 问号块
        float prevHead = playerPrevY + PLAYER_H;
        float newHead = playerY + PLAYER_H;
        if (playerVy > 0f) {
            for (Block b : blocks) {
                if (playerX + PLAYER_W - 1f > b.x && playerX + 1f < b.x + BLOCK_SIZE) {
                    if (prevHead <= BLOCK_BOTTOM + 0.5f && newHead >= BLOCK_BOTTOM) {
                        playerY = BLOCK_BOTTOM - PLAYER_H;
                        playerVy = -70f;
                        b.bump = 0.16f;
                        if (b.question && !b.used) {
                            b.used = true;
                            score += 200;
                            coinCount++;
                        } else {
                            score += 20;
                        }
                        break;
                    }
                }
            }
        }

        // 地面 / 水管顶部支撑
        float support = supportAt(playerX, playerPrevY);
        if (playerY <= support && playerVy <= 0f) {
            playerY = support;
            playerVy = 0f;
            onGround = true;
        } else {
            onGround = false;
        }
        if (playerY < -6f) {
            setDead();
            return;
        }

        // 蘑菇怪
        for (Goomba g : goombas) {
            if (g.squashT > 0f) {
                g.squashT = Math.max(0f, g.squashT - dt);
                if (g.squashT <= 0f) {
                    g.alive = false;
                }
            }
            if (!g.alive) {
                continue;
            }
            g.x += g.dir * g.speed * dt;
            if (g.x < g.anchor - g.range) {
                g.x = g.anchor - g.range;
                g.dir = 1f;
            } else if (g.x > g.anchor + g.range) {
                g.x = g.anchor + g.range;
                g.dir = -1f;
            }
            boolean overlapX = playerX + PLAYER_W - 1f > g.x && playerX + 1f < g.x + GOOMBA_W;
            if (overlapX && playerY < GOOMBA_H && playerY + PLAYER_H > 0f) {
                if (playerVy < -20f && playerY > 3f && playerY < 14f) {
                    g.alive = false;
                    g.squashT = 0.42f;
                    playerVy = 170f;
                    onGround = false;
                    score += 200;
                } else {
                    setDead();
                    return;
                }
            }
        }

        // 金币
        float pcx = playerX + PLAYER_W / 2f;
        float pcy = playerY + PLAYER_H / 2f;
        for (Coin c : coins) {
            if (c.got) {
                continue;
            }
            if (Math.abs(pcx - c.x) < 9f && Math.abs(pcy - c.y) < 14f) {
                c.got = true;
                coinCount++;
                score += 100;
            }
        }

        // 终点旗杆
        if (playerX + PLAYER_W >= FLAG_X) {
            state = STATE_CLEAR;
            score += 1000;
            // code-20261226-09：通关即本局结束，刷新最高分
            commitHiScore();
            clearInput();
            return;
        }

        // 镜头跟随
        float maxCam = Math.max(0f, WORLD_W - viewWdp);
        float target = playerX - viewWdp * 0.32f;
        if (target < 0f) target = 0f;
        if (target > maxCam) target = maxCam;
        cameraX += (target - cameraX) * Math.min(1f, dt * 12f);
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
        // code-20261225-39：不再裁圆角、不再画底色/描边，直接画在卡片白底上（无边框）
        canvas.scale(density, density);

        float vw = viewWdp;
        float vh = viewHdp;

        // 远景白云（视差）：白底黑边像素云
        float[] cloudX = {135f, 235f, 380f, 520f};
        float[] cloudY = {4f, 10f, 3f, 8f};
        for (int i = 0; i < cloudX.length; i++) {
            float sx = cloudX[i] - cameraX * 0.35f;
            if (sx > -30f && sx < vw + 30f) {
                drawCloud(canvas, sx, cloudY[i]);
            }
        }
        // 远景绿色小山
        float[] hillX = {20f, 170f, 330f, 500f};
        for (float hx : hillX) {
            float sx = hx - cameraX * 0.55f;
            if (sx > -50f && sx < vw + 50f) {
                drawHill(canvas, sx);
            }
        }

        // 地面
        canvas.drawRect(0, groundTop, vw, vh, groundPaint);
        canvas.drawRect(0, groundTop, vw, groundTop + 0.9f, groundLinePaint);
        drawGroundBricks(canvas, vw, vh);
        float pitSx = PIT_X - cameraX;
        if (pitSx < vw && pitSx + PIT_W > 0f) {
            canvas.drawRect(pitSx, groundTop, pitSx + PIT_W, vh, pitPaint);
        }

        // 水管
        for (Pipe p : pipes) {
            float sx = p.x - cameraX;
            if (sx > -25f && sx < vw + 10f) {
                drawPipe(canvas, sx, p);
            }
        }

        // 砖块 / 问号块
        for (Block b : blocks) {
            float sx = b.x - cameraX;
            if (sx > -20f && sx < vw + 10f) {
                drawBlock(canvas, sx, b);
            }
        }

        // 金币
        for (Coin c : coins) {
            if (c.got) {
                continue;
            }
            float sx = c.x - cameraX;
            if (sx > -10f && sx < vw + 10f) {
                drawCoin(canvas, sx, c);
            }
        }

        // 终点旗杆
        float flagSx = FLAG_X - cameraX;
        if (flagSx > -15f && flagSx < vw + 15f) {
            drawFlag(canvas, flagSx);
        }

        // 蘑菇怪
        for (Goomba g : goombas) {
            float sx = g.x - cameraX;
            if (sx > -15f && sx < vw + 15f) {
                drawGoomba(canvas, sx, g);
            }
        }

        // 玩家
        drawPlayer(canvas);

        // HUD
        String scoreText = String.format(Locale.US, "MARIO %06d", score);
        drawShadowText(canvas, scoreText, 9f, 19f, Paint.Align.LEFT, 8.5f, COLOR_INK);
        // code-20261226-09：有历史最高分时紧跟当前分显示 HI 000000（同款等宽粗体、更淡的灰色、带白描边压在云上也清晰）
        if (hiScore > 0) {
            hudPaint.setTextSize(8.5f);
            float hiX = 9f + hudPaint.measureText(scoreText) + 8f;
            String hiText = "HI " + String.format(Locale.US, "%06d", hiScore);
            drawShadowText(canvas, hiText, hiX, 19f, Paint.Align.LEFT, 8.5f, COLOR_HI);
        }
        String coinText = String.format(Locale.US, "COINS x%02d", coinCount);
        drawShadowText(canvas, coinText, 9f, 29f, Paint.Align.LEFT, 7.5f, COLOR_INK);

        if (state == STATE_DEAD) {
            drawShadowText(canvas, gameOverText, vw * 0.52f, 34f, Paint.Align.CENTER, 13f, COLOR_INK);
            drawShadowText(canvas, restartHint, vw * 0.52f, 52f, Paint.Align.CENTER, 9f, COLOR_MID);
        } else if (state == STATE_CLEAR) {
            drawShadowText(canvas, clearText, vw * 0.52f, 34f, Paint.Align.CENTER, 12f, COLOR_INK);
            drawShadowText(canvas, restartHint, vw * 0.52f, 52f, Paint.Align.CENTER, 9f, COLOR_MID);
        } else if (!hasActed) {
            drawShadowText(canvas, moveHint, vw * 0.52f, 30.5f, Paint.Align.CENTER, 9f, COLOR_MID);
        }

        drawPageDots(canvas, vw);
        canvas.restore();
    }

    /** code-20261225-67：四页小游戏指示点（当前 Mario 页第 2 点高亮）。 */
    private void drawPageDots(Canvas canvas, float vw) {
        float cx = vw / 2f;
        float y = 10f;
        float gap = 11f;
        for (int i = 0; i < 4; i++) {
            drawDot(canvas, cx + (i - 1.5f) * gap, y, i == 1);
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

    private void drawGroundBricks(Canvas canvas, float vw, float vh) {
        // 三层土砖纹理
        for (int row = 0; row < 3; row++) {
            float y0 = groundTop + row * (GROUND_H / 3f);
            float y1 = y0 + (GROUND_H / 3f);
            canvas.drawRect(0, y1 - 0.55f, vw, y1, groundLinePaint);
            float worldStart = (float) Math.floor(cameraX / 16f) * 16f;
            float offset = (row % 2 == 0) ? 0f : 8f;
            for (float wx = worldStart - 8f; wx < cameraX + vw + 16f; wx += 16f) {
                float sx = wx + offset - cameraX;
                if (sx >= 0f && sx <= vw) {
                    canvas.drawRect(sx, y0, sx + 0.55f, y1 - 0.55f, groundLinePaint);
                }
            }
        }
    }

    private void drawCloud(Canvas canvas, float x, float y) {
        // code-20261225-39：白底黑边像素云（先墨色外扩轮廓，再白色内芯）
        canvas.drawRect(x + 3f, y - 1f, x + 19f, y + 5f, blockDarkPaint);
        canvas.drawRect(x - 1f, y + 3f, x + 25f, y + 9f, blockDarkPaint);
        canvas.drawRect(x + 2f, y + 7f, x + 21f, y + 12f, blockDarkPaint);
        canvas.drawRect(x + 4f, y, x + 18f, y + 4f, cloudPaint);
        canvas.drawRect(x, y + 4f, x + 24f, y + 8f, cloudPaint);
        canvas.drawRect(x + 3f, y + 8f, x + 20f, y + 11f, cloudPaint);
    }

    private void drawHill(Canvas canvas, float x) {
        // code-20261225-39：灰阶像素小山 + 墨色阶梯描边
        float baseW = 46f;
        float rowH = 4f;
        for (int r = 0; r < 4; r++) {
            float ww = baseW - r * 10f;
            float rx = x + (baseW - ww) / 2f;
            float ry = groundTop - (r + 1) * rowH;
            canvas.drawRect(rx - 0.9f, ry - 0.9f, rx + ww + 0.9f, ry + rowH + 0.6f, blockDarkPaint);
        }
        for (int r = 0; r < 4; r++) {
            float ww = baseW - r * 10f;
            float rx = x + (baseW - ww) / 2f;
            float ry = groundTop - (r + 1) * rowH;
            canvas.drawRect(rx, ry, rx + ww, ry + rowH, hillPaint);
        }
    }

    private void drawPipe(Canvas canvas, float sx, Pipe p) {
        // code-20261225-39：黑白水管（墨黑管身 + 白色高光条）
        float top = groundTop - p.h;
        float w = p.w;
        canvas.drawRect(sx + 2f, top + 5f, sx + w - 2f, groundTop, pipeDarkPaint);
        canvas.drawRect(sx, top, sx + w, top + 5f, pipeDarkPaint);
        canvas.drawRect(sx + 3f, top + 5f, sx + w - 3f, top + 5.7f, pipeLightPaint);
        canvas.drawRect(sx + 3.8f, top + 6.6f, sx + 5.4f, groundTop - 1.2f, pipeLightPaint);
        canvas.drawRect(sx + 1.8f, top + 1.6f, sx + 4.0f, top + 4.0f, pipeLightPaint);
    }

    private void drawBlock(Canvas canvas, float sx, Block b) {
        float bumpOffset = 0f;
        if (b.bump > 0f) {
            bumpOffset = (float) Math.sin((1f - b.bump / 0.16f) * Math.PI) * 4f;
        }
        float y = groundTop - BLOCK_TOP - bumpOffset;
        canvas.drawRect(sx, y, sx + BLOCK_SIZE, y + BLOCK_SIZE, blockDarkPaint);
        canvas.drawRect(sx + 0.9f, y + 0.9f, sx + BLOCK_SIZE - 0.9f, y + BLOCK_SIZE - 0.9f,
                b.question && !b.used ? questionPaint : brickPaint);
        if (b.question && !b.used) {
            // 四角白色小铆钉
            canvas.drawRect(sx + 1.6f, y + 1.6f, sx + 3f, y + 3f, pipeLightPaint);
            canvas.drawRect(sx + BLOCK_SIZE - 3f, y + 1.6f, sx + BLOCK_SIZE - 1.6f, y + 3f, pipeLightPaint);
            canvas.drawRect(sx + 1.6f, y + BLOCK_SIZE - 3f, sx + 3f, y + BLOCK_SIZE - 1.6f, pipeLightPaint);
            canvas.drawRect(sx + BLOCK_SIZE - 3f, y + BLOCK_SIZE - 3f, sx + BLOCK_SIZE - 1.6f,
                    y + BLOCK_SIZE - 1.6f, pipeLightPaint);
            canvas.drawText("?", sx + BLOCK_SIZE / 2f, y + 8.5f, questionTextPaint);
        } else {
            // 砖缝
            canvas.drawRect(sx + 0.9f, y + 4.2f, sx + BLOCK_SIZE - 0.9f, y + 4.9f, brickLinePaint);
            canvas.drawRect(sx + 0.9f, y + 8.2f, sx + BLOCK_SIZE - 0.9f, y + 8.9f, brickLinePaint);
            canvas.drawRect(sx + 4.2f, y + 1.2f, sx + 4.9f, y + 4.2f, brickLinePaint);
            canvas.drawRect(sx + 7.6f, y + 4.9f, sx + 8.3f, y + 8.2f, brickLinePaint);
            canvas.drawRect(sx + 2.6f, y + 8.9f, sx + 3.3f, y + BLOCK_SIZE - 1.2f, brickLinePaint);
        }
    }

    private void drawCoin(Canvas canvas, float sx, Coin c) {
        float bob = (float) Math.sin(runTime * 5f + c.x) * 1.1f;
        float sy = groundTop - c.y + bob;
        float halfW = 1.6f + 0.9f * Math.abs((float) Math.sin(runTime * 6f + c.x));
        canvas.drawRect(sx - halfW - 0.7f, sy - 4f, sx + halfW + 0.7f, sy + 4f, coinDarkPaint);
        canvas.drawRect(sx - halfW, sy - 3.3f, sx + halfW, sy + 3.3f, coinPaint);
        if (halfW > 1.3f) {
            canvas.drawRect(sx - 0.6f, sy - 2.2f, sx + 0.2f, sy + 2.2f, coinHiPaint);
        }
    }

    private void drawFlag(Canvas canvas, float sx) {
        float top = groundTop - 34f;
        canvas.drawRect(sx - 0.9f, top, sx + 0.9f, groundTop, polePaint);
        canvas.drawRect(sx - 1.8f, top - 1.8f, sx + 1.8f, top, coinHiPaint);
        // 红色三角旗（像素阶梯）
        canvas.drawRect(sx - 11f, top + 1.5f, sx - 0.9f, top + 4.5f, flagPaint);
        canvas.drawRect(sx - 8f, top + 4.5f, sx - 0.9f, top + 7.5f, flagPaint);
        canvas.drawRect(sx - 5f, top + 7.5f, sx - 0.9f, top + 10.5f, flagPaint);
        canvas.drawRect(sx - 8f, top + 10.5f, sx - 0.9f, top + 13.5f, flagPaint);
        canvas.drawRect(sx - 11f, top + 13.5f, sx - 0.9f, top + 16.5f, flagPaint);
    }

    private void drawGoomba(Canvas canvas, float sx, Goomba g) {
        if (g.squashT > 0f) {
            spritePaint.setColor(COLOR_INK);
            canvas.drawRect(sx + 0.5f, groundTop - 3.2f, sx + GOOMBA_W - 0.5f, groundTop, spritePaint);
            canvas.drawRect(sx + 2f, groundTop - 2.4f, sx + 3.4f, groundTop - 1.4f, cloudPaint);
            canvas.drawRect(sx + GOOMBA_W - 3.4f, groundTop - 2.4f, sx + GOOMBA_W - 2f, groundTop - 1.4f, cloudPaint);
            return;
        }
        if (!g.alive) {
            return;
        }
        float top = groundTop - 8f * 1.1f;
        drawSprite(canvas, GOOMBA_SPRITE, sx, top, 1.1f, 0);
    }

    private void drawPlayer(Canvas canvas) {
        float cx = playerX + PLAYER_W / 2f - cameraX;
        float spriteW = 12f * SPRITE_PIX;
        float spriteH = 16f * SPRITE_PIX;
        float topY = groundTop - playerY - spriteH;
        float leftX = cx - spriteW / 2f;
        canvas.save();
        if (facing < 0) {
            canvas.translate(cx, 0f);
            canvas.scale(-1f, 1f);
            canvas.translate(-cx, 0f);
        }
        drawSprite(canvas, PLAYER_SPRITE, leftX, topY, SPRITE_PIX, 1);
        canvas.restore();
    }

    /** kind: 0=蘑菇怪，1=像素小人。 */
    private void drawSprite(Canvas canvas, String[] rows, float x, float y, float px, int kind) {
        for (int r = 0; r < rows.length; r++) {
            String row = rows[r];
            int c = 0;
            int len = row.length();
            while (c < len) {
                char ch = row.charAt(c);
                if (ch == '.') {
                    c++;
                    continue;
                }
                int start = c;
                while (c < len && row.charAt(c) == ch) {
                    c++;
                }
                int color = kind == 0 ? goombaColor(ch) : playerColor(ch);
                spritePaint.setColor(color);
                canvas.drawRect(x + start * px, y + r * px, x + c * px, y + (r + 1) * px, spritePaint);
            }
        }
    }

    private static int goombaColor(char ch) {
        switch (ch) {
            case 'B':
                return COLOR_INK;
            case 'W':
                return COLOR_PAPER;
            case 'K':
                return COLOR_INK;
            default:
                return 0x00000000;
        }
    }

    private static int playerColor(char ch) {
        switch (ch) {
            case 'R':
                return COLOR_INK;
            case 'S':
                return COLOR_PAPER;
            case 'B':
                return COLOR_INK;
            case 'U':
                return COLOR_MID;
            case 'Y':
                return COLOR_PAPER;
            default:
                return 0x00000000;
        }
    }

    private void drawShadowText(Canvas canvas, String text, float x, float y,
                                Paint.Align align, float sizeDp, int color) {
        Paint p = (align == Paint.Align.CENTER) ? overPaint : hudPaint;
        p.setTextAlign(align);
        p.setTextSize(sizeDp);
        shadowPaint.setTextSize(sizeDp);
        shadowPaint.setTextAlign(align);
        canvas.drawText(text, x + 0.7f, y + 0.8f, shadowPaint);
        p.setColor(color);
        canvas.drawText(text, x, y, p);
        // 还原默认设置，避免后续 HUD 调用继承错误对齐/字号
        if (align == Paint.Align.LEFT) {
            hudPaint.setTextAlign(Paint.Align.LEFT);
        } else {
            overPaint.setTextAlign(Paint.Align.CENTER);
        }
    }
}