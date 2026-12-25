package io.github.maxwall.rpdlshot;

import android.content.Context;
import android.view.View;

/**
 * code-20261225-67：第 4 页小游戏「贪吃蛇」的页视图。
 *
 * 贪吃蛇要覆盖整张左卡并把左卡现有 UI 当作障碍，所以真正的逻辑、绘制与触摸都在
 * {@link SnakeCardOverlay} 里；本视图只作为 RetroGamePager 的第 4 页占位，
 * 负责把 pager 激活状态、手柄方向键 / A 键转发给覆盖层。
 */
public class SnakeGameView extends View {

    private SnakeCardOverlay overlay;
    private boolean active = false;

    public SnakeGameView(Context context) {
        super(context);
        setClickable(false);
        setFocusable(false);
        setContentDescription("Snake");
    }

    void bindOverlay(SnakeCardOverlay o) {
        overlay = o;
        if (o != null) {
            o.bindGameView(this);
        }
    }

    void unbindOverlay() {
        if (overlay != null) {
            overlay.endSession();
            overlay.bindGameView(null);
        }
        overlay = null;
    }

    public void setActive(boolean active) {
        if (this.active == active) {
            return;
        }
        this.active = active;
        if (overlay != null) {
            if (active) {
                overlay.beginSession();
            } else {
                overlay.endSession();
            }
        }
    }

    public void clearInput() {
        // 贪吃蛇没有持续按住的方向状态，方向在按键按下瞬间入队，无需清理
    }

    /** 手柄方向键或左摇杆：dx / dy 只能有一个非 0。 */
    public void setDirection(int dx, int dy) {
        if (overlay != null) {
            overlay.setDirection(dx, dy);
        }
    }

    /** 手柄 A / ↑ / 空格：开始或重新开始。 */
    public void onActionInput() {
        if (overlay != null) {
            overlay.onActionInput();
        }
    }

    /** 单击左卡：结束本局并重置回开局。 */
    public void endRunByTap() {
        if (overlay != null) {
            overlay.endRunByTap();
        }
    }
}