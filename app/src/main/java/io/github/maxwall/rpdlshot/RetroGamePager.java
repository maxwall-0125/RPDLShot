package io.github.maxwall.rpdlshot;

import android.animation.ValueAnimator;
import android.content.Context;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;

/**
 * code-20261225-40：两页小游戏容器（第 1 页 Dino Runner，第 2 页 FC 像素平台闯关），
 * 支持左右滑动切换；点击游戏界面直接打开自定义功能菜单（不再单独画「自定义」胶囊）。
 */
public class RetroGamePager extends ViewGroup {

    private static final int PAGE_DINO = 0;
    private static final int PAGE_MARIO = 1;

    private final float density;
    private final int touchSlop;
    private final DinoRunnerView dino;
    private final MarioGameView mario;

    private int currentPage = PAGE_DINO;
    private float downX;
    private float downY;
    private float scrollStart;
    private boolean dragging = false;
    private boolean stickJumpLatched = false;
    private ValueAnimator animator;
    private Runnable onCustomClickListener;

    public RetroGamePager(Context context) {
        super(context);
        density = getResources().getDisplayMetrics().density;
        touchSlop = (int) (8f * density);
        setWillNotDraw(false);
        setClipChildren(true);
        setClipToPadding(false);

        dino = new DinoRunnerView(context);
        mario = new MarioGameView(context);
        addView(dino);
        addView(mario);
        mario.setActive(false);
    }

    private float dp(float v) {
        return v * density;
    }

    public void setCustomAreaClickListener(Runnable listener) {
        onCustomClickListener = listener;
    }

    public int getCurrentPage() {
        return currentPage;
    }

    public void clearInput() {
        mario.clearInput();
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
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        int w = r - l;
        int h = b - t;
        dino.layout(0, 0, w, h);
        mario.layout(w, 0, w * 2, h);
        if (!dragging && (animator == null || !animator.isRunning())) {
            scrollTo(currentPage * w, 0);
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
    }

    private void animateToPage(final int page) {
        cancelAnim();
        final int w = getWidth();
        if (w <= 0) {
            return;
        }
        currentPage = page;
        int targetX = page * w;
        int startX = getScrollX();
        if (startX == targetX) {
            settleActive(page);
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
                    scrollTo(targetX, 0);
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
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent ev) {
        int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            cancelAnim();
            downX = ev.getX();
            downY = ev.getY();
            scrollStart = getScrollX();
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
                if (target < 0f) target = 0f;
                if (target > w) target = w;
                scrollTo(Math.round(target), 0);
                invalidate();
            }
            return true;
        }
        if (action == MotionEvent.ACTION_UP) {
            if (dragging) {
                dragging = false;
                int w = Math.max(1, getWidth());
                float x = getScrollX();
                int basePage = Math.round(scrollStart / w);
                int targetPage;
                if (basePage == PAGE_DINO) {
                    targetPage = x > w * 0.18f ? PAGE_MARIO : PAGE_DINO;
                } else {
                    targetPage = x < w * 0.82f ? PAGE_DINO : PAGE_MARIO;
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
                int targetPage = getScrollX() >= w / 2 ? PAGE_MARIO : PAGE_DINO;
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

    /** 手柄/键盘输入：Dino 页任意跳跃键跳跃；Mario 页 ←→ 移动、A/↑ 跳跃。 */
    public boolean handleKeyEvent(KeyEvent event) {
        int kc = event.getKeyCode();
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        boolean up = event.getAction() == KeyEvent.ACTION_UP;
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
        if (isJumpKey(kc)) {
            if (down && event.getRepeatCount() == 0) {
                dino.onJumpInput();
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
        if (currentPage == PAGE_MARIO) {
            float hatX = event.getAxisValue(MotionEvent.AXIS_HAT_X);
            float stickX = event.getAxisValue(MotionEvent.AXIS_X);
            int dir = 0;
            if (hatX < -0.5f || stickX < -0.4f) {
                dir = -1;
            } else if (hatX > 0.5f || stickX > 0.4f) {
                dir = 1;
            }
            mario.setStickDirection(dir);
            if (up && !stickJumpLatched) {
                stickJumpLatched = true;
                mario.onJumpInput();
            } else if (!up) {
                stickJumpLatched = false;
            }
            return true;
        }
        if (up && !stickJumpLatched) {
            stickJumpLatched = true;
            dino.onJumpInput();
        } else if (!up) {
            stickJumpLatched = false;
        }
        return true;
    }

    @Override
    protected void onDetachedFromWindow() {
        cancelAnim();
        super.onDetachedFromWindow();
    }
}