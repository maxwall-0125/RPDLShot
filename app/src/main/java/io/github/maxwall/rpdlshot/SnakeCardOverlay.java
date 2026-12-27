package io.github.maxwall.rpdlshot;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * code-20261225-67：第 4 页「贪吃蛇」整卡覆盖层。
 *
 * 不重新画地形：把左卡现有静态 UI（Mode 标题、三个模式图标、分隔线、两行开关）
 * 按实际像素采样到 6dp 网格里，凡是有 UI 内容的格子都算障碍；UI 保持原样显示，
 * 本层只在上面叠加绘制黑白像素蛇、食物、分数和提示，不改动任何真实设置。
 *
 * 规则：蛇从底部空白区出发，A 键开始；食物只生成在蛇头可达的空闲格；吃到后加 10 分、
 * 身体变长 1 格，每吃 3 个小幅提速；撞到左卡边缘、UI 障碍或自己的身体即 GAME OVER。
 * 单击左卡结束本局并重置回开局；横向滑动切页；切走页面时自动隐藏本层恢复普通界面。
 */
public class SnakeCardOverlay extends View {

    private static final int COLOR_INK = 0xFF1F252E;
    private static final int COLOR_MID = 0xFF566272;
    private static final int COLOR_HINT = 0xFF7C8897;
    private static final int COLOR_PAPER = 0xFFFFFFFF;
    // code-20261226-09：最高分 HI（样式与小恐龙一致：等宽粗体 11dp、比当前分更淡）
    private static final int COLOR_HI = 0xFFB4BCC8;
    private static final String PREF_KEY_HI = "snake_hi_score";

    /** 贪吃蛇网格边长（dp）：比打方块的 3dp 可吃格大一倍，蛇身方块更清楚。 */
    private static final float CELL_DP = 6f;
    /** 像素 alpha 超过该值才视为 UI 内容。 */
    private static final int CELL_ALPHA_THRESHOLD = 28;

    private static final int STATE_READY = 0;
    private static final int STATE_RUNNING = 1;
    private static final int STATE_OVER = 2;

    private static final float BASE_STEP = 0.165f;
    private static final float MIN_STEP = 0.085f;
    private static final float STEP_DECREASE = 0.012f;
    private static final int FOODS_PER_SPEEDUP = 3;
    private static final int FOOD_POINTS = 10;
    /** code-20261225-71：食物生成禁入外圈格数（4 格约 24dp），确保远离左卡边缘和四角。 */
    private static final int FOOD_EDGE_MARGIN_CELLS = 4;

    private final float density;
    private final Context appContext;
    private final int touchSlop;
    private final Paint inkPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint paperPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hudPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint scorePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hiPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint overPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotRingPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final List<View> targetViews = new ArrayList<>();
    /** code-20261225-72：需要「膨胀封边 + 内部填实」的图标视图（三个截图模式图标）。 */
    private final List<View> solidIconViews = new ArrayList<>();
    private final Random random = new Random();
    private final String moveHint;
    private final String startHint;
    private final String gameOverText;
    private final String restartHint;

    private RetroGamePager pager;
    private SnakeGameView gameView;

    private boolean sessionActive = false;
    private boolean attachedToWindow = false;
    private boolean ticking = false;

    // 覆盖层坐标下的 HUD 区域（即原 RetroGamePager 所在的 84dp 底部区域）
    private float viewOffsetPxX = 0f;
    private float viewOffsetPxY = 0f;
    private int hudWidthPx = 0;
    private int hudHeightPx = 0;

    // 6dp 障碍网格
    private float cellPx = 1f;
    private int gridCols = 0;
    private int gridRows = 0;
    private boolean[] blocked;
    private int[] snakeR;
    private int[] snakeC;
    private int[] bfsQueue;
    private boolean[] bfsVisited;

    private int snakeLen = 0;
    private int dirX = 0;
    private int dirY = -1;
    private int nextDirX = 0;
    private int nextDirY = 0;
    private int foodC = -1;
    private int foodR = -1;
    private boolean hasFood = false;
    private int score = 0;
    private int hiScore = 0;
    private int foodsEaten = 0;
    private float stepInterval = BASE_STEP;
    private float stepAccum = 0f;
    private long lastTickMs = 0L;
    private int state = STATE_READY;

    private float downX = 0f;
    private float downY = 0f;

    private final Runnable tickRunnable = new Runnable() {
        @Override
        public void run() {
            if (!ticking || !sessionActive) {
                return;
            }
            long now = SystemClock.uptimeMillis();
            float dt = Math.min(0.05f, Math.max(0f, (now - lastTickMs) / 1000f));
            lastTickMs = now;
            if (state == STATE_RUNNING) {
                stepAccum += dt;
                int guard = 0;
                while (stepAccum >= stepInterval && state == STATE_RUNNING && guard < 4) {
                    stepAccum -= stepInterval;
                    guard++;
                    performStep();
                }
                if (stepAccum > stepInterval * 4f) {
                    stepAccum = stepInterval;
                }
            }
            invalidate();
            if (ticking && state == STATE_RUNNING) {
                postOnAnimation(this);
            }
        }
    };

    public SnakeCardOverlay(Context context) {
        super(context);
        density = getResources().getDisplayMetrics().density;
        appContext = context.getApplicationContext();
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        moveHint = context.getString(R.string.snake_hint_move);
        startHint = context.getString(R.string.snake_hint_start);
        gameOverText = context.getString(R.string.dino_game_over);
        restartHint = context.getString(R.string.dino_hint_restart);

        inkPaint.setAntiAlias(false);
        inkPaint.setStyle(Paint.Style.FILL);
        inkPaint.setColor(COLOR_INK);

        paperPaint.setAntiAlias(false);
        paperPaint.setStyle(Paint.Style.FILL);
        paperPaint.setColor(COLOR_PAPER);

        Typeface monoBold = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD);
        hudPaint.setTypeface(monoBold);
        hudPaint.setTextSize(8.5f * density);
        hudPaint.setTextAlign(Paint.Align.LEFT);
        hudPaint.setColor(COLOR_MID);

        scorePaint.setTypeface(monoBold);
        scorePaint.setTextSize(11f * density);
        scorePaint.setTextAlign(Paint.Align.RIGHT);
        scorePaint.setColor(COLOR_HINT);

        // code-20261226-09：HI 最高分画笔，与小恐龙页保持同款（等宽粗体 11dp、右对齐、更淡的灰色）
        hiPaint.setTypeface(monoBold);
        hiPaint.setTextSize(11f * density);
        hiPaint.setTextAlign(Paint.Align.RIGHT);
        hiPaint.setColor(COLOR_HI);

        hintPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        hintPaint.setTextSize(9.5f * density);
        hintPaint.setTextAlign(Paint.Align.CENTER);
        hintPaint.setColor(COLOR_MID);

        overPaint.setTypeface(monoBold);
        overPaint.setTextSize(12.5f * density);
        overPaint.setTextAlign(Paint.Align.CENTER);
        overPaint.setColor(COLOR_INK);

        dotRingPaint.setColor(0xFFE3E7EE);
        dotRingPaint.setStyle(Paint.Style.STROKE);
        dotRingPaint.setStrokeWidth(1f * density);
        dotFillPaint.setStyle(Paint.Style.FILL);

        setClickable(true);
        setFocusable(false);
        // 用 INVISIBLE 而非 GONE：保持布局与坐标；未进入贪吃蛇页时不拦截任何点击
        setVisibility(INVISIBLE);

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

    void setTargetViews(List<View> views) {
        targetViews.clear();
        if (views != null) {
            targetViews.addAll(views);
        }
    }

    /** code-20261225-72：指定按“外轮廓封死、内部填实”采样为障碍的图标视图。 */
    void setSolidIconViews(List<View> views) {
        solidIconViews.clear();
        if (views != null) {
            solidIconViews.addAll(views);
        }
    }

    void bind(RetroGamePager p) {
        endSession();
        if (gameView != null) {
            SnakeGameView old = gameView;
            gameView = null;
            old.unbindOverlay();
        }
        pager = p;
        if (p != null) {
            gameView = p.getSnakeView();
            if (gameView != null) {
                gameView.bindOverlay(this);
            }
        }
    }

    void bindGameView(SnakeGameView v) {
        gameView = v;
    }

    void release() {
        endSession();
        if (gameView != null) {
            SnakeGameView old = gameView;
            gameView = null;
            old.unbindOverlay();
        }
        pager = null;
        blocked = null;
        snakeR = null;
        snakeC = null;
        bfsQueue = null;
        bfsVisited = null;
        gridCols = 0;
        gridRows = 0;
        snakeLen = 0;
        hasFood = false;
    }

    public boolean isSessionActive() {
        return sessionActive;
    }

    /** 进入贪吃蛇页：采样左卡 UI 为障碍、摆好初始蛇与食物并显示覆盖层。 */
    void beginSession() {
        if (pager == null || gameView == null || sessionActive) {
            return;
        }
        rebuildGeometry();
        if (blocked == null || gridCols <= 0 || gridRows <= 0) {
            return;
        }
        sessionActive = true;
        setVisibility(VISIBLE);
        resetGame();
    }

    /** 切走页面或释放：停止计时并隐藏覆盖层，左卡恢复普通界面。 */
    void endSession() {
        // code-20261226-09：切走页面结束本局时，先把本局成绩计入最高分
        commitHiScore();
        stopTicking();
        sessionActive = false;
        state = STATE_READY;
        if (getVisibility() != INVISIBLE) {
            setVisibility(INVISIBLE);
        }
        invalidate();
    }

    private void rebuildGeometry() {
        if (gameView == null || getWidth() <= 0 || getHeight() <= 0) {
            return;
        }
        int w = getWidth();
        int h = getHeight();
        int[] overlayLoc = new int[2];
        int[] viewLoc = new int[2];
        getLocationInWindow(overlayLoc);
        gameView.getLocationInWindow(viewLoc);
        viewOffsetPxX = viewLoc[0] - overlayLoc[0];
        viewOffsetPxY = viewLoc[1] - overlayLoc[1];
        hudWidthPx = gameView.getWidth();
        hudHeightPx = gameView.getHeight();

        // 把左卡所有静态 UI 按实际位置画进透明位图，作为障碍像素来源
        Bitmap uiBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas uiCanvas = new Canvas(uiBmp);
        int[] loc = new int[2];
        for (View v : targetViews) {
            if (v == null || v.getWidth() <= 0 || v.getHeight() <= 0) {
                continue;
            }
            v.getLocationInWindow(loc);
            float l = loc[0] - overlayLoc[0];
            float t = loc[1] - overlayLoc[1];
            int vw = v.getWidth();
            int vh = v.getHeight();
            uiCanvas.save();
            uiCanvas.clipRect(l, t, l + vw, t + vh);
            uiCanvas.translate(l, t);
            v.draw(uiCanvas);
            // 与打方块覆盖层一致：无文字的 RadioButton（模式图标）手动补画 compound 图标；
            // code-20261225-72：三个模式图标额外膨胀封边并填实内部，蛇无法钻入图标外沿或内部
            if (v instanceof TextView) {
                if (solidIconViews.contains(v)) {
                    drawSolidifiedIcon(uiCanvas, (TextView) v, vw, vh);
                } else {
                    Drawable[] compounds = ((TextView) v).getCompoundDrawables();
                    for (Drawable d : compounds) {
                        if (d != null) {
                            d.draw(uiCanvas);
                        }
                    }
                }
            }
            uiCanvas.restore();
        }

        cellPx = CELL_DP * density;
        gridCols = Math.max(1, (int) Math.ceil(w / cellPx));
        gridRows = Math.max(1, (int) Math.ceil(h / cellPx));
        int total = gridCols * gridRows;
        blocked = new boolean[total];
        snakeR = new int[total];
        snakeC = new int[total];
        bfsQueue = new int[total];
        bfsVisited = new boolean[total];

        int[] pixels = new int[w * h];
        uiBmp.getPixels(pixels, 0, w, 0, 0, w, h);
        uiBmp.recycle();

        int cpx = (int) Math.ceil(cellPx);
        int needPixels = Math.max(2, (int) (cpx * cpx * 0.03f));
        for (int r = 0; r < gridRows; r++) {
            int y0 = (int) Math.floor(r * cellPx);
            int y1 = Math.min(h, (int) Math.floor((r + 1) * cellPx));
            if (y0 >= y1) {
                continue;
            }
            for (int c = 0; c < gridCols; c++) {
                int x0 = (int) Math.floor(c * cellPx);
                int x1 = Math.min(w, (int) Math.floor((c + 1) * cellPx));
                if (x0 >= x1) {
                    continue;
                }
                int count = 0;
                for (int y = y0; y < y1 && count < needPixels; y++) {
                    int rowBase = y * w;
                    for (int x = x0; x < x1; x++) {
                        int alpha = (pixels[rowBase + x] >>> 24) & 0xFF;
                        if (alpha > CELL_ALPHA_THRESHOLD) {
                            count++;
                            if (count >= needPixels) {
                                break;
                            }
                        }
                    }
                }
                if (count >= needPixels) {
                    blocked[r * gridCols + c] = true;
                }
            }
        }
    }

    /**
     * code-20261225-73：截图模式图标由虚线外框 + 镂空屏幕组成，泛洪填洞仍会顺着虚线缺口漏气。
     * 这里直接把图标实际像素的最小外接矩形整块填实为障碍，保证虚线外沿与内部全部不可触碰。
     */
    private void drawSolidifiedIcon(Canvas canvas, TextView tv, int vw, int vh) {
        Drawable[] compounds = tv.getCompoundDrawables();
        boolean hasCompound = false;
        for (Drawable d : compounds) {
            if (d != null) {
                hasCompound = true;
                break;
            }
        }
        if (!hasCompound) {
            return;
        }
        int total = vw * vh;
        int[] iconPixels = new int[total];
        int dw = 0;
        int dh = 0;
        int dl = 0;
        int dt = 0;
        for (Drawable d : compounds) {
            if (d != null) {
                android.graphics.Rect b = d.getBounds();
                dw = b.width() > 0 ? b.width() : d.getIntrinsicWidth();
                dh = b.height() > 0 ? b.height() : d.getIntrinsicHeight();
                dl = b.left;
                dt = b.top;
                break;
            }
        }
        Bitmap iconBmp = Bitmap.createBitmap(vw, vh, Bitmap.Config.ARGB_8888);
        Canvas iconCanvas = new Canvas(iconBmp);
        // code-20261225-76：compound drawable 的 bounds 相对自身原点 (0,0)，直接画会偏到视图左上角；
        // 按 RadioButton gravity=CENTER 的实际显示位置平移到视图中央再取样，确保实体障碍与画面图标重合
        iconCanvas.translate((vw - dw) / 2f - dl, (vh - dh) / 2f - dt);
        for (Drawable d : compounds) {
            if (d != null) {
                d.draw(iconCanvas);
            }
        }
        iconBmp.getPixels(iconPixels, 0, vw, 0, 0, vw, vh);
        iconBmp.recycle();

        int minX = vw;
        int minY = vh;
        int maxX = -1;
        int maxY = -1;
        for (int y = 0; y < vh; y++) {
            int row = y * vw;
            for (int x = 0; x < vw; x++) {
                if (((iconPixels[row + x] >>> 24) & 0xFF) > CELL_ALPHA_THRESHOLD) {
                    if (x < minX) {
                        minX = x;
                    }
                    if (x > maxX) {
                        maxX = x;
                    }
                    if (y < minY) {
                        minY = y;
                    }
                    if (y > maxY) {
                        maxY = y;
                    }
                }
            }
        }
        if (maxX < minX || maxY < minY) {
            return;
        }

        int[] outPixels = new int[total];
        for (int y = minY; y <= maxY; y++) {
            int row = y * vw;
            for (int x = minX; x <= maxX; x++) {
                outPixels[row + x] = 0xFF000000;
            }
        }
        Bitmap solidBmp = Bitmap.createBitmap(vw, vh, Bitmap.Config.ARGB_8888);
        solidBmp.setPixels(outPixels, 0, vw, 0, 0, vw, vh);
        canvas.drawBitmap(solidBmp, 0f, 0f, null);
        solidBmp.recycle();
    }

    private boolean isBlocked(int r, int c) {
        if (r < 0 || r >= gridRows || c < 0 || c >= gridCols) {
            return true;
        }
        return blocked != null && blocked[r * gridCols + c];
    }

    private boolean isSnakeCell(int r, int c) {
        for (int i = 0; i < snakeLen; i++) {
            if (snakeR[i] == r && snakeC[i] == c) {
                return true;
            }
        }
        return false;
    }

    private void resetGame() {
        stopTicking();
        // code-20261226-09：单击结束本局 / 重新开始前，先把本局成绩计入最高分
        commitHiScore();
        state = STATE_READY;
        score = 0;
        foodsEaten = 0;
        stepInterval = BASE_STEP;
        stepAccum = 0f;
        hasFood = false;
        nextDirX = 0;
        nextDirY = 0;
        dirX = 0;
        dirY = -1;
        snakeLen = 0;
        if (blocked != null && gridCols > 0 && gridRows > 0) {
            placeInitialSnake();
            spawnFood();
        }
        invalidate();
    }

    /** 在左卡底部空白区（原 84dp 游戏区）找一段竖向 3 格空位放初始蛇。 */
    private void placeInitialSnake() {
        int centerC = gridCols / 2;
        int lowestHeadRow = Math.max(2, gridRows - 4);
        for (int r = lowestHeadRow; r >= 2; r--) {
            for (int off = 0; off < gridCols; off++) {
                int c = centerC + ((off & 1) == 0 ? off / 2 : -(off + 1) / 2);
                if (c < 0 || c >= gridCols) {
                    continue;
                }
                if (!isBlocked(r, c) && !isBlocked(r + 1, c) && !isBlocked(r + 2, c)) {
                    snakeLen = 3;
                    snakeR[0] = r;
                    snakeC[0] = c;
                    snakeR[1] = r + 1;
                    snakeC[1] = c;
                    snakeR[2] = r + 2;
                    snakeC[2] = c;
                    return;
                }
            }
        }
        // 兜底：全卡扫描任意竖向 3 格空位
        for (int r = gridRows - 3; r >= 0; r--) {
            for (int c = 0; c < gridCols; c++) {
                if (!isBlocked(r, c) && !isBlocked(r + 1, c) && !isBlocked(r + 2, c)) {
                    snakeLen = 3;
                    snakeR[0] = r;
                    snakeC[0] = c;
                    snakeR[1] = r + 1;
                    snakeC[1] = c;
                    snakeR[2] = r + 2;
                    snakeC[2] = c;
                    return;
                }
            }
        }
    }

    /** 食物只在蛇头可达、未被障碍和蛇身占用的空格里随机生成。 */
    private void spawnFood() {
        hasFood = false;
        if (snakeLen <= 0 || blocked == null) {
            return;
        }
        Arrays.fill(bfsVisited, false);
        int head = snakeR[0] * gridCols + snakeC[0];
        int qHead = 0;
        int qTail = 0;
        bfsQueue[qTail++] = head;
        bfsVisited[head] = true;
        int[] dr = {1, -1, 0, 0};
        int[] dc = {0, 0, 1, -1};
        while (qHead < qTail) {
            int idx = bfsQueue[qHead++];
            int r = idx / gridCols;
            int c = idx % gridCols;
            for (int k = 0; k < 4; k++) {
                int nr = r + dr[k];
                int nc = c + dc[k];
                if (nr < 0 || nr >= gridRows || nc < 0 || nc >= gridCols) {
                    continue;
                }
                int nidx = nr * gridCols + nc;
                if (bfsVisited[nidx] || blocked[nidx] || isSnakeCell(nr, nc)) {
                    continue;
                }
                bfsVisited[nidx] = true;
                bfsQueue[qTail++] = nidx;
            }
        }
        if (qTail <= 1) {
            return;
        }
        // code-20261225-70：优先从距边缘至少 FOOD_EDGE_MARGIN_CELLS 格的可达空格中随机挑选，避免边角刷新
        int innerCount = 0;
        for (int i = 1; i < qTail; i++) {
            int idx = bfsQueue[i];
            int r = idx / gridCols;
            int c = idx % gridCols;
            if (isInnerFoodCell(r, c)) {
                innerCount++;
            }
        }
        int chosen = -1;
        if (innerCount > 0) {
            int pick = random.nextInt(innerCount);
            for (int i = 1; i < qTail; i++) {
                int idx = bfsQueue[i];
                int r = idx / gridCols;
                int c = idx % gridCols;
                if (isInnerFoodCell(r, c)) {
                    if (pick == 0) {
                        chosen = idx;
                        break;
                    }
                    pick--;
                }
            }
        }
        if (chosen < 0) {
            // 极端情况下内圈没有可达空格，退回任意可达空格，避免食物缺失
            int pick = 1 + random.nextInt(qTail - 1);
            chosen = bfsQueue[pick];
        }
        foodR = chosen / gridCols;
        foodC = chosen % gridCols;
        hasFood = true;
    }

    /** 食物允许生成区域：排除最外圈 FOOD_EDGE_MARGIN_CELLS 格，避免贴在卡片边缘或四角。 */
    private boolean isInnerFoodCell(int r, int c) {
        int margin = FOOD_EDGE_MARGIN_CELLS;
        return r >= margin && r < gridRows - margin
                && c >= margin && c < gridCols - margin;
    }

    private void startRunning() {
        if (!sessionActive || snakeLen <= 0) {
            return;
        }
        state = STATE_RUNNING;
        stepAccum = 0f;
        lastTickMs = SystemClock.uptimeMillis();
        startTicking();
        invalidate();
    }

    private void gameOver() {
        state = STATE_OVER;
        // code-20261226-09：撞墙/撞自己/撞 UI 即本局结束，刷新最高分
        commitHiScore();
        stopTicking();
        invalidate();
    }

    public void setDirection(int dx, int dy) {
        if (!sessionActive || state != STATE_RUNNING) {
            return;
        }
        if (dx == 0 && dy == 0) {
            return;
        }
        if (dx != 0) {
            dy = 0;
        } else {
            dx = 0;
        }
        if ((dx == dirX && dy == dirY) || (dx == -dirX && dy == -dirY)) {
            return;
        }
        nextDirX = dx;
        nextDirY = dy;
    }

    public void onActionInput() {
        if (!sessionActive) {
            return;
        }
        if (state == STATE_READY) {
            startRunning();
        } else if (state == STATE_OVER) {
            resetGame();
            startRunning();
        }
    }

    /** 单击左卡：结束本局，重置回开局待机状态（UI 始终保留显示）。 */
    public void endRunByTap() {
        if (!sessionActive) {
            return;
        }
        resetGame();
    }

    private void performStep() {
        if (snakeLen <= 0) {
            return;
        }
        if (nextDirX != 0 || nextDirY != 0) {
            if (!(nextDirX == -dirX && nextDirY == -dirY)) {
                dirX = nextDirX;
                dirY = nextDirY;
            }
            nextDirX = 0;
            nextDirY = 0;
        }
        int headR = snakeR[0] + dirY;
        int headC = snakeC[0] + dirX;
        if (isBlocked(headR, headC)) {
            gameOver();
            return;
        }
        boolean eat = hasFood && headR == foodR && headC == foodC;
        int tailIdx = snakeLen - 1;
        for (int i = 0; i < snakeLen; i++) {
            if (!eat && i == tailIdx) {
                continue;
            }
            if (snakeR[i] == headR && snakeC[i] == headC) {
                gameOver();
                return;
            }
        }
        if (eat) {
            if (snakeLen >= snakeR.length) {
                gameOver();
                return;
            }
            for (int i = snakeLen; i > 0; i--) {
                snakeR[i] = snakeR[i - 1];
                snakeC[i] = snakeC[i - 1];
            }
            snakeR[0] = headR;
            snakeC[0] = headC;
            snakeLen++;
            score += FOOD_POINTS;
            foodsEaten++;
            if (foodsEaten % FOODS_PER_SPEEDUP == 0) {
                stepInterval = Math.max(MIN_STEP, stepInterval - STEP_DECREASE);
            }
            spawnFood();
        } else {
            for (int i = snakeLen - 1; i > 0; i--) {
                snakeR[i] = snakeR[i - 1];
                snakeC[i] = snakeC[i - 1];
            }
            snakeR[0] = headR;
            snakeC[0] = headC;
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        attachedToWindow = true;
        if (sessionActive && state == STATE_RUNNING) {
            startTicking();
        }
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
            if (sessionActive && state == STATE_RUNNING) {
                startTicking();
            }
        } else {
            stopTicking();
        }
    }

    private void startTicking() {
        if (ticking || !attachedToWindow || !sessionActive || state != STATE_RUNNING) {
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

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (!sessionActive || gridCols <= 0 || blocked == null) {
            return;
        }
        float d = density;
        float hudCx = viewOffsetPxX + hudWidthPx / 2f;
        float hudTop = viewOffsetPxY;

        // 页面指示点（4 页，当前第 4 点高亮）
        drawPageDots(canvas, hudCx, hudTop + 10f * d);

        // HUD：左侧长度、右侧分数，与原小游戏 HUD 对齐
        canvas.drawText(String.format(Locale.US, "LEN %02d", snakeLen),
                viewOffsetPxX + 10f * d, hudTop + 22f * d, hudPaint);
        String scoreText = String.format(Locale.US, "%05d", score);
        float scoreRight = viewOffsetPxX + hudWidthPx - 10f * d;
        canvas.drawText(scoreText, scoreRight, hudTop + 22f * d, scorePaint);

        // code-20261226-09：有历史最高分时在当前分左侧显示 HI 00000（位置、间距、样式同小恐龙页）
        if (hiScore > 0) {
            String hiText = "HI " + String.format(Locale.US, "%05d", hiScore);
            float hiRight = scoreRight - scorePaint.measureText(scoreText) - 8f * d;
            canvas.drawText(hiText, hiRight, hudTop + 22f * d, hiPaint);
        }

        if (state == STATE_READY) {
            canvas.drawText(moveHint, hudCx, hudTop + 48f * d, hintPaint);
            canvas.drawText(startHint, hudCx, hudTop + 63f * d, hintPaint);
        } else if (state == STATE_OVER) {
            canvas.drawText(gameOverText, hudCx, hudTop + 42f * d, overPaint);
            canvas.drawText(restartHint, hudCx, hudTop + 58f * d, hintPaint);
        }

        drawFood(canvas);
        drawSnake(canvas);
    }

    private void drawFood(Canvas canvas) {
        if (!hasFood || foodC < 0 || foodR < 0) {
            return;
        }
        float x = foodC * cellPx;
        float y = foodR * cellPx;
        float size = cellPx * 0.72f;
        float left = x + (cellPx - size) / 2f;
        float top = y + (cellPx - size) / 2f;
        inkPaint.setColor(COLOR_INK);
        canvas.drawRect(left, top, left + size, top + size, inkPaint);
        // 闪烁的像素高光，让食物在灰色 UI 附近也醒目
        boolean blink = ((SystemClock.uptimeMillis() / 320L) & 1L) == 0L;
        if (blink) {
            float hi = size * 0.34f;
            paperPaint.setColor(COLOR_PAPER);
            canvas.drawRect(left + (size - hi) / 2f, top + (size - hi) / 2f,
                    left + (size + hi) / 2f, top + (size + hi) / 2f, paperPaint);
        }
    }

    private void drawSnake(Canvas canvas) {
        inkPaint.setColor(COLOR_INK);
        for (int i = snakeLen - 1; i >= 0; i--) {
            int r = snakeR[i];
            int c = snakeC[i];
            if (r < 0 || r >= gridRows || c < 0 || c >= gridCols) {
                continue;
            }
            float x = c * cellPx;
            float y = r * cellPx;
            float gap = (i == 0) ? cellPx * 0.03f : cellPx * 0.10f;
            canvas.drawRect(x + gap, y + gap, x + cellPx - gap, y + cellPx - gap, inkPaint);
            if (i == 0) {
                drawSnakeEyes(canvas, x + cellPx / 2f, y + cellPx / 2f);
            }
        }
    }

    private void drawSnakeEyes(Canvas canvas, float cx, float cy) {
        float forward = cellPx * 0.14f;
        float side = cellPx * 0.19f;
        float fx = dirX * forward;
        float fy = dirY * forward;
        float px = -dirY * side;
        float py = dirX * side;
        float eye = cellPx * 0.21f;
        paperPaint.setColor(COLOR_PAPER);
        float e1x = cx + fx + px;
        float e1y = cy + fy + py;
        float e2x = cx + fx - px;
        float e2y = cy + fy - py;
        canvas.drawRect(e1x - eye / 2f, e1y - eye / 2f, e1x + eye / 2f, e1y + eye / 2f, paperPaint);
        canvas.drawRect(e2x - eye / 2f, e2y - eye / 2f, e2x + eye / 2f, e2y + eye / 2f, paperPaint);
    }

    /** 四页小游戏指示点（当前贪吃蛇页第 4 点高亮）。 */
    private void drawPageDots(Canvas canvas, float cx, float y) {
        float gap = 11f * density;
        for (int i = 0; i < 4; i++) {
            float x = cx + (i - 1.5f) * gap;
            drawDot(canvas, x, y, i == 3);
        }
    }

    private void drawDot(Canvas canvas, float x, float y, boolean active) {
        if (active) {
            // code-20261226-04：当前页指示点改为宽胶囊（青绿实心）
            float hw = 4.2f * density;
            float hh = 1.9f * density;
            dotFillPaint.setColor(0xFF1F9E8C);
            canvas.drawRoundRect(x - hw, y - hh, x + hw, y + hh, hh, hh, dotFillPaint);
        } else {
            dotRingPaint.setAlpha(150);
            canvas.drawCircle(x, y, 1.7f * density, dotRingPaint);
            dotFillPaint.setColor(0xAA4A5565);
            canvas.drawCircle(x, y, 1.25f * density, dotFillPaint);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        if (!sessionActive) {
            return false;
        }
        int action = ev.getActionMasked();
        switch (action) {
            case MotionEvent.ACTION_DOWN:
                downX = ev.getX();
                downY = ev.getY();
                return true;
            case MotionEvent.ACTION_MOVE:
                return true;
            case MotionEvent.ACTION_UP: {
                float dx = ev.getX() - downX;
                float dy = ev.getY() - downY;
                boolean horizontal = Math.abs(dx) > touchSlop && Math.abs(dx) > Math.abs(dy);
                if (horizontal && Math.abs(dx) > getWidth() * 0.18f) {
                    if (pager != null) {
                        pager.stepPageFromOverlay(dx < 0f ? 1 : -1);
                    }
                } else if (Math.abs(dx) <= touchSlop && Math.abs(dy) <= touchSlop) {
                    // 单击左卡任意位置：结束本局并重置回开局待机状态
                    endRunByTap();
                }
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                return true;
            default:
                return true;
        }
    }
}