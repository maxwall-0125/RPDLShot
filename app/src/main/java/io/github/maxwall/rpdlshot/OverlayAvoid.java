package io.github.maxwall.rpdlshot;

/**
 * code-20261224-01：截图悬浮球与录屏胶囊两个悬浮窗的互斥布局工具。
 * 二者都使用 Gravity.TOP|START 的 WindowManager.LayoutParams 像素坐标，
 * 重叠判定时在另一个窗口四周外扩 GAP_DP 的安全间距，避免贴在一起误触。
 */
final class OverlayAvoid {

    /** 两个悬浮窗之间至少保留的安全间距（dp）。 */
    static final int GAP_DP = 10;

    private OverlayAvoid() {
    }

    static boolean overlaps(int ax, int ay, int aw, int ah,
                            int bx, int by, int bw, int bh, int gap) {
        return !(ax + aw + gap <= bx
                || bx + bw + gap <= ax
                || ay + ah + gap <= by
                || by + bh + gap <= ay);
    }

    /**
     * 若 (x,y,w,h) 与障碍物 (ox,oy,ow,oh) 在安全间距内重叠，则返回距离当前位置最近的、
     * 不重叠且不超出屏幕的位置 {x,y}；否则原样返回 {x,y}。
     */
    static int[] resolve(int x, int y, int w, int h,
                         int ox, int oy, int ow, int oh,
                         int gap, int maxX, int maxY) {
        if (!overlaps(x, y, w, h, ox, oy, ow, oh, gap)) {
            return new int[]{x, y};
        }
        int[] best = null;
        long bestDist = Long.MAX_VALUE;

        // 放到障碍物左侧
        int cx = ox - gap - w;
        if (cx >= 0) {
            int cy = clamp(y, 0, maxY);
            long d = dist2(cx - x, cy - y);
            if (d < bestDist) {
                bestDist = d;
                best = new int[]{cx, cy};
            }
        }
        // 放到障碍物右侧
        cx = ox + ow + gap;
        if (cx <= maxX) {
            int cy = clamp(y, 0, maxY);
            long d = dist2(cx - x, cy - y);
            if (d < bestDist) {
                bestDist = d;
                best = new int[]{cx, cy};
            }
        }
        // 放到障碍物上方
        int cy = oy - gap - h;
        if (cy >= 0) {
            cx = clamp(x, 0, maxX);
            long d = dist2(cx - x, cy - y);
            if (d < bestDist) {
                bestDist = d;
                best = new int[]{cx, cy};
            }
        }
        // 放到障碍物下方
        cy = oy + oh + gap;
        if (cy <= maxY) {
            cx = clamp(x, 0, maxX);
            long d = dist2(cx - x, cy - y);
            if (d < bestDist) {
                bestDist = d;
                best = new int[]{cx, cy};
            }
        }
        if (best != null) {
            return best;
        }
        // 极端兜底：障碍物几乎占满屏幕时，尽量推到屏幕右下角
        return new int[]{maxX, maxY};
    }

    private static int clamp(int v, int min, int max) {
        if (v < min) return min;
        if (v > max) return max;
        return v;
    }

    private static long dist2(int dx, int dy) {
        return (long) dx * dx + (long) dy * dy;
    }
}