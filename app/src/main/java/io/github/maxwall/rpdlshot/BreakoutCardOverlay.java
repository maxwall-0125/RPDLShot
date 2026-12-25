package io.github.maxwall.rpdlshot;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.drawable.Drawable;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * code-20261225-63：打方块整卡覆盖层。
 * 球飞出底部 84dp 游戏区后，由本层在整张左卡上绘制球与被吃掉的 UI；
 * 左卡 UI 是可穿过的软目标，吃到即加分并隐藏显示，不改变真实设置值；
 * 单击左卡结束本局（重置回开局并恢复全部 UI），横向滑动切换小游戏。
 *
 * code-20261225-64：被吃的 UI 不再一碰整项消失，而是先离屏绘制出左卡 UI 的真实像素，
 * 再按 3dp 小方格切成许多可吃小砖块（只保留有内容的格子）；球每次只吃掉经过的格子，
 * 像打砖块一样一点一点啃掉文字、图标、开关和分隔线，分数按吃掉的小格累计。
 *
 * code-20261225-65：UI 小格同时具备砖块碰撞属性——球碰到未吃掉的 UI 小格时吃掉它并像撞砖块一样反弹，
 * 不再直接穿过；被吃空的地方才会放行，需要逐格打穿才能继续往上飞。
 *
 * code-20261225-66：修复三个模式图标（RadioButton 无文字）的 compound 图标没被采样的问题，
 * 单独补画 TextView/RadioButton 的 compound drawable，使模式图标也参与逐格啃食与反弹。
 */
public class BreakoutCardOverlay extends View {

    private static final int COLOR_INK = 0xFF1F252E;
    private static final int COLOR_PAPER = 0xFFFFFFFF;
    private static final int COLOR_CARD_BG = 0xFFFFFFFF;
    /** 球在左卡顶部保留的安全边距（dp），避免贴到圆角外。 */
    private static final float TOP_INSET_DP = 4f;
    /** 可吃小格的边长（dp，与砖块高度一致）。 */
    private static final float CELL_DP = 3f;
    /** 像素 alpha 超过该值才视为 UI 内容。 */
    private static final int CELL_ALPHA_THRESHOLD = 28;
    /** 每个可吃小格的分数。 */
    private static final int CELL_POINTS = 1;

    /** 一帧碰到 UI 小格的结果：得分与反弹方向（与砖块碰撞规则一致）。 */
    static final class Hit {
        int score;
        boolean hit;
        boolean flipX;
        boolean flipY;
    }

    private final Hit hitResult = new Hit();

    private final float density;
    private final int touchSlop;
    private final Paint inkPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint paperPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint maskPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final List<View> targetViews = new ArrayList<>();

    private RetroGamePager pager;
    private BreakoutGameView game;

    private float gameOffsetPxX = 0f;
    private float gameOffsetPxY = 0f;

    private float downX = 0f;
    private float downY = 0f;

    private boolean sessionActive = false;

    // 可吃小格网格（覆盖层坐标）
    private float cellPx = 1f;
    private int gridCols = 0;
    private int gridRows = 0;
    private boolean[] cellExists;
    private boolean[] cellEaten;
    private Bitmap maskBitmap;
    private Canvas maskCanvas;
    private int maskW = 0;
    private int maskH = 0;

    public BreakoutCardOverlay(Context context) {
        super(context);
        density = getResources().getDisplayMetrics().density;
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();

        inkPaint.setAntiAlias(false);
        inkPaint.setStyle(Paint.Style.FILL);
        inkPaint.setColor(COLOR_INK);

        paperPaint.setAntiAlias(false);
        paperPaint.setStyle(Paint.Style.FILL);
        paperPaint.setColor(COLOR_PAPER);

        maskPaint.setAntiAlias(false);
        maskPaint.setStyle(Paint.Style.FILL);
        maskPaint.setColor(COLOR_CARD_BG);

        setClickable(true);
        setFocusable(false);
        // 用 INVISIBLE 而非 GONE：保持已测量布局，开球时立即可用坐标；且不拦截待机状态下的点击
        setVisibility(INVISIBLE);
    }

    void setTargetViews(List<View> views) {
        targetViews.clear();
        if (views != null) {
            targetViews.addAll(views);
        }
    }

    void bind(RetroGamePager p) {
        endSession();
        pager = p;
        game = p != null ? p.getBreakoutView() : null;
        if (game != null) {
            game.setCardOverlay(this);
        }
    }

    void release() {
        endSession();
        if (game != null) {
            game.setCardOverlay(null);
        }
        pager = null;
        game = null;
        recycleMask();
        cellExists = null;
        cellEaten = null;
        gridCols = 0;
        gridRows = 0;
    }

    public boolean isSessionActive() {
        return sessionActive;
    }

    /** 开球时进入整卡游玩状态：重新采样左卡 UI 并切出可吃小格。同一局掉命后再次发球不会重置已吃格子。 */
    void beginSession() {
        if (pager == null || game == null) {
            return;
        }
        if (sessionActive) {
            invalidate();
            return;
        }
        rebuildGeometry();
        if (cellEaten != null) {
            Arrays.fill(cellEaten, false);
        }
        if (maskBitmap != null) {
            maskBitmap.eraseColor(Color.TRANSPARENT);
        }
        // 球心允许到达的最小 Y（游戏视图 dp 坐标，可为负）
        float minCenterY = TOP_INSET_DP + BreakoutGameView.BALL_R - gameOffsetPxY / density;
        game.setUpperTopLimit(minCenterY);
        sessionActive = true;
        setVisibility(VISIBLE);
        invalidate();
    }

    /** 结束本局或切走页面：隐藏覆盖层，所有 UI 立即恢复。 */
    void endSession() {
        sessionActive = false;
        if (cellEaten != null) {
            Arrays.fill(cellEaten, false);
        }
        if (maskBitmap != null) {
            maskBitmap.eraseColor(Color.TRANSPARENT);
        }
        if (getVisibility() != INVISIBLE) {
            setVisibility(INVISIBLE);
        }
        invalidate();
    }

    void invalidateFrame() {
        if (sessionActive) {
            invalidate();
        }
    }

    private void recycleMask() {
        if (maskBitmap != null && !maskBitmap.isRecycled()) {
            maskBitmap.recycle();
        }
        maskBitmap = null;
        maskCanvas = null;
        maskW = 0;
        maskH = 0;
    }

    private void rebuildGeometry() {
        cellExists = null;
        cellEaten = null;
        gridCols = 0;
        gridRows = 0;
        if (game == null || getWidth() <= 0 || getHeight() <= 0 || game.getWidth() <= 0) {
            return;
        }
        int w = getWidth();
        int h = getHeight();
        int[] overlayLoc = new int[2];
        int[] gameLoc = new int[2];
        getLocationInWindow(overlayLoc);
        game.getLocationInWindow(gameLoc);
        gameOffsetPxX = gameLoc[0] - overlayLoc[0];
        gameOffsetPxY = gameLoc[1] - overlayLoc[1];

        // 把左卡所有目标 UI 按实际位置原样画进一张透明位图，作为“可吃像素”来源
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
            // code-20261225-66：无文字的 RadioButton（模式图标）不会在 v.draw 里画出 compound 图标，手动补画
            if (v instanceof TextView) {
                Drawable[] compounds = ((TextView) v).getCompoundDrawables();
                for (Drawable d : compounds) {
                    if (d != null) {
                        d.draw(uiCanvas);
                    }
                }
            }
            uiCanvas.restore();
        }

        cellPx = CELL_DP * density;
        gridCols = Math.max(1, (int) Math.ceil(w / cellPx));
        gridRows = Math.max(1, (int) Math.ceil(h / cellPx));
        int total = gridCols * gridRows;
        cellExists = new boolean[total];
        cellEaten = new boolean[total];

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
                    cellExists[r * gridCols + c] = true;
                }
            }
        }

        // 白色遮挡位图：被吃掉的格子画成白色，与卡片底色一致，底层真实 View 不变
        if (maskBitmap == null || maskW != w || maskH != h) {
            recycleMask();
            maskBitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            maskCanvas = new Canvas(maskBitmap);
            maskW = w;
            maskH = h;
        }
        maskBitmap.eraseColor(Color.TRANSPARENT);
    }

    /**
     * 供打方块物理循环调用：球碰到尚未吃掉的 UI 小格时，吃掉这些格子并标记反弹（规则同砖块）。
     * 根据球碰撞前的位置（prevX/prevY，单位 dp）判断是从侧面还是上下撞上；没有碰到有内容的格子则不碰撞。
     */
    Hit tryEat(float prevX, float prevY, float curX, float curY, float radius) {
        hitResult.score = 0;
        hitResult.hit = false;
        hitResult.flipX = false;
        hitResult.flipY = false;
        if (!sessionActive || cellExists == null || cellEaten == null || maskCanvas == null) {
            return hitResult;
        }
        float lpx = gameOffsetPxX + (curX - radius) * density;
        float tpx = gameOffsetPxY + (curY - radius) * density;
        float rpx = gameOffsetPxX + (curX + radius) * density;
        float bpx = gameOffsetPxY + (curY + radius) * density;
        int c0 = Math.max(0, (int) Math.floor(lpx / cellPx));
        int c1 = Math.min(gridCols - 1, (int) Math.floor(rpx / cellPx));
        int r0 = Math.max(0, (int) Math.floor(tpx / cellPx));
        int r1 = Math.min(gridRows - 1, (int) Math.floor(bpx / cellPx));
        if (c0 > c1 || r0 > r1) {
            return hitResult;
        }
        int gained = 0;
        int minC = gridCols, maxC = -1, minR = gridRows, maxR = -1;
        for (int r = r0; r <= r1; r++) {
            for (int c = c0; c <= c1; c++) {
                int idx = r * gridCols + c;
                if (!cellExists[idx] || cellEaten[idx]) {
                    continue;
                }
                cellEaten[idx] = true;
                gained += CELL_POINTS;
                if (c < minC) minC = c;
                if (c > maxC) maxC = c;
                if (r < minR) minR = r;
                if (r > maxR) maxR = r;
                float x0 = c * cellPx;
                float y0 = r * cellPx;
                maskCanvas.drawRect(x0, y0, x0 + cellPx, y0 + cellPx, maskPaint);
            }
        }
        if (gained > 0) {
            hitResult.score = gained;
            hitResult.hit = true;
            // 本次吃掉的小格合并区域（换算回游戏视图 dp 坐标）
            float hitLeftDp = (minC * cellPx - gameOffsetPxX) / density;
            float hitTopDp = (minR * cellPx - gameOffsetPxY) / density;
            float hitRightDp = ((maxC + 1) * cellPx - gameOffsetPxX) / density;
            float hitBottomDp = ((maxR + 1) * cellPx - gameOffsetPxY) / density;
            boolean fromSide = (prevX + radius <= hitLeftDp) || (prevX - radius >= hitRightDp);
            boolean fromVert = (prevY + radius <= hitTopDp) || (prevY - radius >= hitBottomDp);
            if (fromSide && !fromVert) {
                hitResult.flipX = true;
            } else if (fromVert && !fromSide) {
                hitResult.flipY = true;
            } else {
                hitResult.flipX = true;
                hitResult.flipY = true;
            }
            invalidate();
        }
        return hitResult;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (!sessionActive || game == null) {
            return;
        }
        // 先盖住被吃掉的小格（白色与卡片底色一致）
        if (maskBitmap != null && !maskBitmap.isRecycled()) {
            canvas.drawBitmap(maskBitmap, 0f, 0f, null);
        }
        // 球进入游戏区上方后由本层接管绘制（底部游戏区会被父容器裁剪）
        if (game.isBallVisible()) {
            float ballY = game.getBallY();
            if (ballY - BreakoutGameView.BALL_R < 0f) {
                float bx = gameOffsetPxX + game.getBallX() * density;
                float by = gameOffsetPxY + ballY * density;
                float half = BreakoutGameView.BALL_R * density;
                canvas.drawRect(bx - half, by - half, bx + half, by + half, inkPaint);
                float hi = 0.7f * density;
                float hi2 = 1.7f * density;
                canvas.drawRect(bx - half + hi, by - half + hi,
                        bx - half + hi2, by - half + hi2, paperPaint);
            }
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
                    // 单击左卡任意位置：结束本局，重置回开局并恢复所有 UI
                    if (game != null) {
                        game.endRunByTap();
                    }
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