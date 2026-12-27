package io.github.maxwall.rpdlshot;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Build;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;

/**
 * code-20261225-40：小游戏容器（第 1 页 Dino Runner，第 2 页 FC 像素平台闯关），
 * 支持左右滑动切换；点击游戏界面直接打开自定义功能菜单（不再单独画「自定义」胶囊）。
 * code-20261225-60：新增第 3 页黑白像素「打方块」（Breakout）。
 * code-20261225-63：打方块整卡覆盖层联动——切走该页立即结束本局并恢复左卡 UI，覆盖层横向滑动可直接切页。
 * code-20261225-67：新增第 4 页黑白像素「贪吃蛇」（Snake），整卡覆盖层把左卡 UI 当障碍，切走自动恢复。
 * code-20261225-77：四页改为循环列表，第 4 页继续向左滑无缝回到第 1 页，第 1 页向右滑回到第 4 页。
 */
public class RetroGamePager extends ViewGroup {

    private static final int PAGE_DINO = 0;
    private static final int PAGE_MARIO = 1;
    private static final int PAGE_BREAKOUT = 2;
    private static final int PAGE_SNAKE = 3;
    private static final int PAGE_COUNT = 4;

    private final float density;
    private final int touchSlop;
    private final DinoRunnerView dino;
    private final MarioGameView mario;
    private final BreakoutGameView breakout;
    private final SnakeGameView snake;

    private int currentPage = PAGE_DINO;
    private int startPage = PAGE_DINO;
    private float downX;
    private float downY;
    private float scrollStart;
    private boolean dragging = false;
    // code-20261225-77：循环翻页时临时把目标页摆到当前页相邻位置（+1 = 第1页挪到第4页右侧，-1 = 第4页挪到第1页左侧）
    private int wrapShift = 0;
    private boolean stickJumpLatched = false;
    // code-20261226-08：摇杆向下（下蹲/速降）锁存
    private boolean stickDuckLatched = false;
    private ValueAnimator animator;
    private Runnable onCustomClickListener;

    // code-20261226-04：首次进入游戏区淡入「左右滑动切换游戏」提示，随后自动淡出（每个 pager 实例仅一次）
    private final Paint hintBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hintTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final String swipeHint;
    private float hintAlpha = 0f;
    private boolean hintShown = false;
    private ValueAnimator hintAnimator;

    public RetroGamePager(Context context) {
        super(context);
        density = getResources().getDisplayMetrics().density;
        touchSlop = (int) (8f * density);
        setWillNotDraw(false);
        setClipChildren(true);
        setClipToPadding(false);
        // 接管手柄/键盘焦点，避免方向键或 A 键触发系统把焦点框落到标题等控件上
        setFocusable(true);
        setFocusableInTouchMode(true);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            setDefaultFocusHighlightEnabled(false);
        }

        dino = new DinoRunnerView(context);
        mario = new MarioGameView(context);
        breakout = new BreakoutGameView(context);
        snake = new SnakeGameView(context);
        addView(dino);
        addView(mario);
        addView(breakout);
        addView(snake);
        mario.setActive(false);
        breakout.setActive(false);
        snake.setActive(false);

        // code-20261226-04：首滑提示画笔（半透明白胶囊 + 灰字）
        swipeHint = context.getString(R.string.game_swipe_hint);
        hintBgPaint.setStyle(Paint.Style.FILL);
        hintBgPaint.setColor(0xE6FFFFFF);
        hintTextPaint.setColor(0xFF566272);
        hintTextPaint.setTextSize(dp(11));
        hintTextPaint.setTextAlign(Paint.Align.CENTER);
        hintTextPaint.setFakeBoldText(true);
    }

    private float dp(float v) {
        return v * density;
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        requestFocus();
        // code-20261226-04：首次进入游戏区展示一次滑动提示
        postDelayed(this::showSwipeHintOnce, 450);
    }

    /** code-20261226-04：淡入 → 停留 → 淡出「左右滑动切换游戏」，每个 pager 实例只播放一次。 */
    private void showSwipeHintOnce() {
        if (hintShown || getWidth() <= 0) {
            return;
        }
        hintShown = true;
        if (hintAnimator != null) {
            hintAnimator.cancel();
        }
        // 0→1（淡入 280ms）→ 保持到 1600ms → 1→0（淡出 600ms），总时长 2200ms
        hintAnimator = ValueAnimator.ofFloat(0f, 1f);
        hintAnimator.setDuration(2200);
        hintAnimator.setInterpolator(new android.view.animation.LinearInterpolator());
        hintAnimator.addUpdateListener(a -> {
            float t = (float) a.getAnimatedValue();
            float alpha;
            if (t < 0.127f) {            // 前 280ms 淡入
                alpha = t / 0.127f;
            } else if (t < 0.727f) {       // 中间保持
                alpha = 1f;
            } else {                       // 后 600ms 淡出
                alpha = 1f - (t - 0.727f) / 0.273f;
            }
            hintAlpha = Math.max(0f, Math.min(1f, alpha));
            invalidate();
        });
        hintAnimator.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(android.animation.Animator animation) {
                hintAlpha = 0f;
                invalidate();
            }
        });
        hintAnimator.start();
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
        super.dispatchDraw(canvas);
        if (hintAlpha <= 0.01f) {
            return;
        }
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) {
            return;
        }
        // 提示仅在首次进入（第 1 页、scrollX=0）播放，这里按内容坐标居中绘制即可
        float cx = w / 2f;
        float cy = h * 0.5f;
        float textW = hintTextPaint.measureText(swipeHint);
        float padH = dp(12);
        float padV = dp(7);
        float left = cx - textW / 2f - padH;
        float right = cx + textW / 2f + padH;
        float top = cy - dp(9) - padV;
        float bottom = cy + dp(9) + padV;
        float rr = (bottom - top) / 2f;
        hintBgPaint.setAlpha((int) (0xE6 * hintAlpha));
        canvas.drawRoundRect(left, top, right, bottom, rr, rr, hintBgPaint);
        hintTextPaint.setAlpha((int) (255 * hintAlpha));
        canvas.drawText(swipeHint, cx, cy + dp(4), hintTextPaint);
    }

    public void setCustomAreaClickListener(Runnable listener) {
        onCustomClickListener = listener;
    }

    public int getCurrentPage() {
        return currentPage;
    }

    public BreakoutGameView getBreakoutView() {
        return breakout;
    }

    public SnakeGameView getSnakeView() {
        return snake;
    }

    /** code-20261225-63：打方块整卡覆盖层横向滑动时切页（切走时由 animateToPage 立即结束本局并恢复 UI）。 */
    public void stepPageFromOverlay(int direction) {
        // code-20261225-77：循环列表，首尾互相衔接
        int target = (currentPage + direction + PAGE_COUNT) % PAGE_COUNT;
        if (target != currentPage) {
            animateToPage(target);
        }
    }

    public void clearInput() {
        mario.clearInput();
        breakout.clearInput();
        snake.clearInput();
        stickJumpLatched = false;
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int w = MeasureSpec.getSize(widthMeasureSpec);
        int h = MeasureSpec.getSize(heightMeasureSpec);
        int cw = MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY);
        int ch = MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY);
        dino.measure(cw, ch);
        mario.measure(cw, ch);
        breakout.measure(cw, ch);
        snake.measure(cw, ch);
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        int w = r - l;
        int h = b - t;
        positionChildren(w, h);
        if (!dragging && (animator == null || !animator.isRunning()) && wrapShift == 0) {
            scrollTo(currentPage * w, 0);
        }
    }

    /** 按当前 wrapShift 摆放四个游戏页；循环翻页时把相邻页临时放到最前/最后。 */
    private void positionChildren(int w, int h) {
        dino.layout(0, 0, w, h);
        mario.layout(w, 0, w * 2, h);
        breakout.layout(w * 2, 0, w * 3, h);
        snake.layout(w * 3, 0, w * 4, h);
        if (wrapShift > 0) {
            dino.layout(w * PAGE_COUNT, 0, w * (PAGE_COUNT + 1), h);
        } else if (wrapShift < 0) {
            snake.layout(-w, 0, 0, h);
        }
    }

    private void positionChildren() {
        int w = getWidth();
        int h = getHeight();
        if (w > 0 && h > 0) {
            positionChildren(w, h);
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (!dragging && (animator == null || !animator.isRunning()) && w > 0) {
            scrollTo(currentPage * w, 0);
        }
    }

    private void cancelAnim() {
        if (animator != null) {
            animator.cancel();
            animator = null;
        }
        // 循环翻页动画被触摸打断时，把临时挪动的页面恢复原位并停回当前页
        if (wrapShift != 0) {
            wrapShift = 0;
            positionChildren();
            int w = getWidth();
            if (w > 0) {
                scrollTo(currentPage * w, 0);
            }
        }
    }

    private void animateToPage(final int page) {
        cancelAnim();
        final int w = getWidth();
        if (w <= 0) {
            return;
        }
        int prevPage = currentPage;
        currentPage = page;
        // code-20261225-63：从打方块页切走时立即重开并恢复被吃 UI，不等翻页动画结束
        if (prevPage == PAGE_BREAKOUT && page != PAGE_BREAKOUT) {
            breakout.setActive(false);
        }
        // code-20261225-67：从贪吃蛇页切走时立即隐藏覆盖层，左卡恢复普通界面
        if (prevPage == PAGE_SNAKE && page != PAGE_SNAKE) {
            snake.setActive(false);
        }
        // code-20261225-77：首尾相接的两条边做无缝循环动画，其余边保持普通翻页
        final int targetX;
        if (prevPage == PAGE_COUNT - 1 && page == 0) {
            wrapShift = 1;
            positionChildren();
            targetX = w * PAGE_COUNT;
        } else if (prevPage == 0 && page == PAGE_COUNT - 1) {
            wrapShift = -1;
            positionChildren();
            targetX = -w;
        } else {
            wrapShift = 0;
            positionChildren();
            targetX = page * w;
        }
        int startX = getScrollX();
        if (startX == targetX) {
            if (wrapShift != 0) {
                wrapShift = 0;
                positionChildren();
                scrollTo(page * w, 0);
            } else {
                settleActive(page);
            }
            return;
        }
        animator = ValueAnimator.ofInt(startX, targetX);
        animator.setDuration(180);
        animator.setInterpolator(new DecelerateInterpolator());
        animator.addUpdateListener(a -> scrollTo((Integer) a.getAnimatedValue(), 0));
        animator.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(android.animation.Animator animation) {
                if (animator == animation) {
                    animator = null;
                    if (wrapShift != 0) {
                        wrapShift = 0;
                        positionChildren();
                        scrollTo(page * w, 0);
                    } else {
                        scrollTo(targetX, 0);
                    }
                    settleActive(page);
                }
            }

            @Override
            public void onAnimationCancel(android.animation.Animator animation) {
                if (animator == animation) {
                    animator = null;
                }
            }
        });
        animator.start();
    }

    private void settleActive(int page) {
        dino.setActive(page == PAGE_DINO);
        mario.setActive(page == PAGE_MARIO);
        breakout.setActive(page == PAGE_BREAKOUT);
        snake.setActive(page == PAGE_SNAKE);
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent ev) {
        int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            cancelAnim();
            downX = ev.getX();
            downY = ev.getY();
            scrollStart = getScrollX();
            int w = Math.max(1, getWidth());
            startPage = Math.max(0, Math.min(PAGE_COUNT - 1, Math.round(scrollStart / w)));
            dragging = false;
            // code-20261225-40：整个游戏区域由 Pager 接管，子游戏不再接收点击
            return true;
        }
        if (action == MotionEvent.ACTION_MOVE) {
            float dx = ev.getX() - downX;
            float dy = ev.getY() - downY;
            if (!dragging && Math.abs(dx) > touchSlop && Math.abs(dx) > Math.abs(dy)) {
                dragging = true;
                return true;
            }
        }
        return dragging;
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            cancelAnim();
            downX = ev.getX();
            downY = ev.getY();
            scrollStart = getScrollX();
            int w = Math.max(1, getWidth());
            startPage = Math.max(0, Math.min(PAGE_COUNT - 1, Math.round(scrollStart / w)));
            dragging = false;
            return true;
        }
        if (action == MotionEvent.ACTION_MOVE) {
            float dx = ev.getX() - downX;
            float dy = ev.getY() - downY;
            if (!dragging && Math.abs(dx) > touchSlop && Math.abs(dx) > Math.abs(dy)) {
                dragging = true;
            }
            if (dragging) {
                int w = getWidth();
                float target = scrollStart - dx;
                float max = (float) w * (PAGE_COUNT - 1);
                // code-20261225-77：拖到首尾时把另一端的页面临时接到相邻位置，支持循环手势
                if (target < 0f) {
                    if (wrapShift != -1) {
                        wrapShift = -1;
                        positionChildren();
                    }
                    if (target < -w) target = -w;
                } else if (target > max) {
                    if (wrapShift != 1) {
                        wrapShift = 1;
                        positionChildren();
                    }
                    if (target > max + w) target = max + w;
                } else if (wrapShift != 0) {
                    wrapShift = 0;
                    positionChildren();
                }
                scrollTo(Math.round(target), 0);
                invalidate();
            }
            return true;
        }
        if (action == MotionEvent.ACTION_UP) {
            if (dragging) {
                dragging = false;
                int w = Math.max(1, getWidth());
                float dx = ev.getX() - downX;
                int targetPage = startPage;
                if (Math.abs(dx) > w * 0.18f) {
                    // code-20261225-77：循环列表，直接取模回绕
                    targetPage = (startPage + (dx < 0f ? 1 : -1) + PAGE_COUNT) % PAGE_COUNT;
                }
                animateToPage(targetPage);
            } else {
                // code-20261225-40：点击游戏界面直接打开自定义功能菜单
                float dx = ev.getX() - downX;
                float dy = ev.getY() - downY;
                if (Math.abs(dx) <= touchSlop && Math.abs(dy) <= touchSlop && onCustomClickListener != null) {
                    onCustomClickListener.run();
                }
            }
            return true;
        }
        if (action == MotionEvent.ACTION_CANCEL) {
            if (dragging) {
                dragging = false;
                int w = Math.max(1, getWidth());
                int targetPage = Math.round(getScrollX() / (float) w);
                targetPage = Math.max(0, Math.min(PAGE_COUNT - 1, targetPage));
                animateToPage(targetPage);
            }
            return true;
        }
        return true;
    }

    private static boolean isJumpKey(int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_BUTTON_A:
            case KeyEvent.KEYCODE_BUTTON_B:
            case KeyEvent.KEYCODE_BUTTON_1:
            case KeyEvent.KEYCODE_BUTTON_2:
            case KeyEvent.KEYCODE_SPACE:
            case KeyEvent.KEYCODE_ENTER:
                return true;
            default:
                return false;
        }
    }

    /** 手柄/键盘输入：Dino 跳跃；Mario ←→ 移动/A 跳；打方块 ←→ 移动/A 发球；贪吃蛇 方向键转向/A 开始或重开。 */
    public boolean handleKeyEvent(KeyEvent event) {
        int kc = event.getKeyCode();
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        boolean up = event.getAction() == KeyEvent.ACTION_UP;
        if (currentPage == PAGE_SNAKE) {
            if (kc == KeyEvent.KEYCODE_DPAD_LEFT) {
                if (down) {
                    snake.setDirection(-1, 0);
                }
                return true;
            }
            if (kc == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (down) {
                    snake.setDirection(1, 0);
                }
                return true;
            }
            if (kc == KeyEvent.KEYCODE_DPAD_UP) {
                if (down) {
                    snake.setDirection(0, -1);
                }
                return true;
            }
            if (kc == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (down) {
                    snake.setDirection(0, 1);
                }
                return true;
            }
            if (isJumpKey(kc)) {
                if (down && event.getRepeatCount() == 0) {
                    snake.onActionInput();
                }
                return true;
            }
            return false;
        }
        if (currentPage == PAGE_BREAKOUT) {
            if (kc == KeyEvent.KEYCODE_DPAD_LEFT) {
                if (down) {
                    breakout.setLeft(true);
                } else if (up) {
                    breakout.setLeft(false);
                }
                return true;
            }
            if (kc == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (down) {
                    breakout.setRight(true);
                } else if (up) {
                    breakout.setRight(false);
                }
                return true;
            }
            if (isJumpKey(kc)) {
                if (down && event.getRepeatCount() == 0) {
                    breakout.onActionInput();
                }
                return true;
            }
            return false;
        }
        if (currentPage == PAGE_MARIO) {
            if (kc == KeyEvent.KEYCODE_DPAD_LEFT) {
                if (down) {
                    mario.setLeft(true);
                } else if (up) {
                    mario.setLeft(false);
                }
                return true;
            }
            if (kc == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (down) {
                    mario.setRight(true);
                } else if (up) {
                    mario.setRight(false);
                }
                return true;
            }
            if (isJumpKey(kc)) {
                if (down && event.getRepeatCount() == 0) {
                    mario.onJumpInput();
                }
                return true;
            }
            return false;
        }
        // code-20261226-08：Dino 页 ↓ 键 = 下蹲 / 空中速降
        if (kc == KeyEvent.KEYCODE_DPAD_DOWN) {
            if (down) {
                dino.onDuckInput();
            } else if (up) {
                dino.onDuckRelease();
            }
            return true;
        }
        if (isJumpKey(kc)) {
            if (down && event.getRepeatCount() == 0) {
                dino.onJumpInput();
            } else if (up) {
                dino.onJumpRelease();
            }
            return true;
        }
        return false;
    }

    /** 手柄左摇杆/十字键轴向输入：水平控制移动，向上跳跃（带回差锁存）。 */
    public boolean handleGenericMotionEvent(MotionEvent event) {
        if (event.getAction() != MotionEvent.ACTION_MOVE) {
            return false;
        }
        if ((event.getSource() & (InputDevice.SOURCE_GAMEPAD | InputDevice.SOURCE_JOYSTICK)) == 0) {
            return false;
        }
        float hatY = event.getAxisValue(MotionEvent.AXIS_HAT_Y);
        float stickY = event.getAxisValue(MotionEvent.AXIS_Y);
        boolean up = hatY < -0.5f || stickY < -0.6f;
        float hatX = event.getAxisValue(MotionEvent.AXIS_HAT_X);
        float stickX = event.getAxisValue(MotionEvent.AXIS_X);
        int dir = 0;
        if (hatX < -0.5f || stickX < -0.4f) {
            dir = -1;
        } else if (hatX > 0.5f || stickX > 0.4f) {
            dir = 1;
        }
        if (currentPage == PAGE_SNAKE) {
            // 贪吃蛇：左摇杆 / 十字键按主轴方向转向
            int dx = dir;
            int dy = 0;
            if (hatY < -0.5f || stickY < -0.6f) {
                dy = -1;
            } else if (hatY > 0.5f || stickY > 0.6f) {
                dy = 1;
            }
            if (Math.abs(dx) >= Math.abs(dy) && dx != 0) {
                snake.setDirection(dx, 0);
            } else if (dy != 0) {
                snake.setDirection(0, dy);
            }
            return true;
        }
        if (currentPage == PAGE_BREAKOUT) {
            breakout.setStickDirection(dir);
            if (up && !stickJumpLatched) {
                stickJumpLatched = true;
                breakout.onActionInput();
            } else if (!up) {
                stickJumpLatched = false;
            }
            return true;
        }
        if (currentPage == PAGE_MARIO) {
            mario.setStickDirection(dir);
            if (up && !stickJumpLatched) {
                stickJumpLatched = true;
                mario.onJumpInput();
            } else if (!up) {
                stickJumpLatched = false;
            }
            return true;
        }
        // code-20261226-08：摇杆向下 = 下蹲/速降（独立锁存）；向上松开时解除跳跃（可变跳高）
        boolean stickDown = hatY > 0.5f || stickY > 0.6f;
        if (up && !stickJumpLatched) {
            stickJumpLatched = true;
            dino.onJumpInput();
        } else if (!up) {
            stickJumpLatched = false;
            dino.onJumpRelease();
        }
        if (stickDown && !stickDuckLatched) {
            stickDuckLatched = true;
            dino.onDuckInput();
        } else if (!stickDown) {
            stickDuckLatched = false;
            dino.onDuckRelease();
        }
        return true;
    }

    @Override
    protected void onDetachedFromWindow() {
        cancelAnim();
        if (hintAnimator != null) {
            hintAnimator.cancel();
            hintAnimator = null;
        }
        hintAlpha = 0f;
        super.onDetachedFromWindow();
    }
}