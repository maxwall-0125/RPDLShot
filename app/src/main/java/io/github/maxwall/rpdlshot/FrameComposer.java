package io.github.maxwall.rpdlshot;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.util.Log;

import java.io.InputStream;

/**
 * 带壳合成：把主屏 / 副屏截图贴入 RP Duo Lite 外壳底图，导出“真机带壳”合成图。
 *
 * v1.5.5 起支持多外壳配色：assets 下 frame_&lt;color&gt;.webp 为同一几何（1384×1704、同一屏幕框）
 * 的不同配色底图（灰彩 / 黑色 / 紫色 / 紫透 / 蓝透；前三种由离线换色脚本基于 v1.5.3 已标定、已修平凸起的底图生成，
 * 紫透、蓝透为半透明水晶底图），屏幕框坐标与贴入逻辑完全不变。
 *
 * 贴入规则（与离线原型 compare_modes.py 的 fill 方案一致，v1.3.1 起）：
 *  - 屏幕框内先填纯黑兜底（截图随后完全覆盖），不向外扩，避免在屏幕外沿留下额外黑圈；
 *  - 截图用 ScaleToFit.FILL 直接铺满整个标定屏幕框，消除 contain 居中留下的上下黑边；
 *    AI 底图黑框比例（上屏约 1.706、下屏约 1.272）与真机屏幕（16:9、4:3）略有差异，
 *    铺满会带来约 4% 的轻微纵向拉伸，真机 UI / 游戏画面上基本不可察觉，且不裁掉任何边缘内容；
 *  - 最后在整个屏幕区叠一层柔和的对角玻璃反光。
 *
 * 仅在“上下双屏”且两屏都成功、用户开启开关时由 CaptureController 调用。
 */
public final class FrameComposer {

    private static final String TAG = "RPDLShot";

    /** 颜色 index -> assets 文件名；顺序必须与 CaptureController.KEY_COLOR 及 strings 的 colors 数组一致。 */
    private static final String[] COLOR_ASSETS = {
            "frame_16bit.webp",
            "frame_black.webp",
            "frame_gc.webp",
            "frame_clearpurple.webp",
            "frame_clearblue.webp",
    };
    private static final int COLOR_DEFAULT = 0;

    /** 各配色原始底图只读缓存：webp 只解压解码一次，每次合成时拷贝一份可变副本，省去重复解压。 */
    private static final Bitmap[] FRAME_CACHE = new Bitmap[COLOR_ASSETS.length];

    /** 标定基准尺寸（离线底图的像素尺寸）。 */
    private static final float BASE_W = 1384f;
    private static final float BASE_H = 1704f;

    /** 基准像素屏幕框 [left, top, right, bottom]：主屏 (207,185)-(1176,753)，副屏 (360,977)-(1025,1499)。 */
    private static final float[] MAIN_BOX = {207f, 185f, 1176f, 753f};
    private static final float[] SUB_BOX = {360f, 977f, 1025f, 1499f};

    private FrameComposer() {
    }

    /** 兼容旧调用：默认灰彩。 */
    public static Bitmap compose(Context ctx, Bitmap main, Bitmap sub) {
        return compose(ctx, main, sub, COLOR_DEFAULT);
    }

    /** 合成带壳图；任一截图为空或底图解码失败时返回 null（调用方降级为只保存原图）。 */
    public static Bitmap compose(Context ctx, Bitmap main, Bitmap sub, int color) {
        if (main == null || sub == null) {
            return null;
        }
        int c = normalizeColor(color);
        Bitmap base = getBaseFrame(ctx, c);
        if (base == null && c != COLOR_DEFAULT) {
            // 指定配色资产缺失/解码失败时回退到默认灰彩，保证仍能出图
            base = getBaseFrame(ctx, COLOR_DEFAULT);
        }
        if (base == null) {
            return null;
        }
        // 拷贝一份可变副本在其上绘制；缓存的原始底图保持只读，不被污染。
        Bitmap frame = base.copy(Bitmap.Config.ARGB_8888, true);
        if (frame == null) {
            return null;
        }
        try {
            float sx = frame.getWidth() / BASE_W;
            float sy = frame.getHeight() / BASE_H;

            Canvas canvas = new Canvas(frame);
            Paint black = new Paint(Paint.ANTI_ALIAS_FLAG);
            black.setColor(0xFF000000);

            RectF mainBox = scaleBox(MAIN_BOX, sx, sy);
            RectF subBox = scaleBox(SUB_BOX, sx, sy);

            // 框内填纯黑兜底（截图随后完全覆盖）；不向外扩，避免在屏幕外沿留下额外黑圈。
            canvas.drawRect(mainBox, black);
            canvas.drawRect(subBox, black);

            // 直接铺满整个标定屏幕框（FILL），消除 contain 留下的上下黑边。
            drawScreen(canvas, main, mainBox);
            drawScreen(canvas, sub, subBox);

            drawGlare(canvas, mainBox);
            drawGlare(canvas, subBox);

            return frame;
        } catch (Throwable t) {
            Log.e(TAG, "frame compose failed", t);
            try {
                frame.recycle();
            } catch (Exception ignored) {
            }
            return null;
        }
    }

    private static int normalizeColor(int color) {
        if (color < 0 || color >= COLOR_ASSETS.length) {
            return COLOR_DEFAULT;
        }
        return color;
    }

    /** 取配色底图（命中缓存直接返回，否则解码并缓存）。返回的底图仅供只读，勿直接在其上绘制。 */
    private static Bitmap getBaseFrame(Context ctx, int color) {
        int c = normalizeColor(color);
        Bitmap cached = FRAME_CACHE[c];
        if (cached != null && !cached.isRecycled()) {
            return cached;
        }
        Bitmap bmp = decodeFrame(ctx, c);
        FRAME_CACHE[c] = bmp;
        return bmp;
    }

    private static Bitmap decodeFrame(Context ctx, int color) {
        String asset = COLOR_ASSETS[normalizeColor(color)];
        try (InputStream is = ctx.getAssets().open(asset)) {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inMutable = true;
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            Bitmap bmp = BitmapFactory.decodeStream(is, null, opts);
            if (bmp == null) {
                Log.e(TAG, "frame asset decode returned null: " + asset);
            }
            return bmp;
        } catch (Throwable t) {
            Log.e(TAG, "decode frame asset failed: " + asset, t);
            return null;
        }
    }

    private static RectF scaleBox(float[] b, float sx, float sy) {
        return new RectF(b[0] * sx, b[1] * sy, b[2] * sx, b[3] * sy);
    }

    private static void drawScreen(Canvas c, Bitmap shot, RectF dst) {
        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        Matrix m = new Matrix();
        RectF src = new RectF(0, 0, shot.getWidth(), shot.getHeight());
        // FILL：把截图拉伸铺满整个屏幕框。底图黑框与真机比例有约 4% 差异，故轻微拉伸；无黑边、不裁切。
        m.setRectToRect(src, dst, Matrix.ScaleToFit.FILL);
        c.drawBitmap(shot, m, p);
    }

    /** 屏幕玻璃反光：左上对角柔光 + 顶部淡高光，裁剪在屏幕框内。 */
    private static void drawGlare(Canvas c, RectF r) {
        c.save();
        c.clipRect(r);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        LinearGradient diag = new LinearGradient(
                r.left, r.top, r.right, r.bottom,
                new int[]{0x2EFFFFFF, 0x14FFFFFF, 0x00FFFFFF},
                new float[]{0f, 0.38f, 1f},
                Shader.TileMode.CLAMP);
        p.setShader(diag);
        c.drawRect(r, p);

        LinearGradient top = new LinearGradient(
                r.left, r.top, r.left, r.top + r.height() * 0.12f,
                0x1AFFFFFF, 0x00FFFFFF,
                Shader.TileMode.CLAMP);
        p.setShader(top);
        c.drawRect(r, p);

        c.restore();
    }
}
