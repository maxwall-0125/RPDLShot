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
 * 带壳合成：把主屏 / 副屏截图贴入 RP Duo Lite 灰彩外壳底图，导出“真机带壳”合成图。
 *
 * 底图 assets/frame.png 为透明底外壳（标定基准 1384×1704，由 frame.webp 离线抠除外壳外白底得到），
 * 屏幕框坐标由离线 OpenCV 检测标定，并已用真机截图验证贴入位置。运行时按底图实际尺寸等比换算，
 * 更换同比例底图也能自适应。
 *
 * 贴入规则（与离线原型 compare_modes.py 的 fill 方案一致，v1.3.1 起）：
 *  - 屏幕框内先填纯黑兜底（截图随后完全覆盖），不向外扩，避免在屏幕外沿留下额外黑圈；
 *  - 截图用 ScaleToFit.FILL 直接铺满整个标定屏幕框，消除 contain 居中留下的上下黑边；
 *    AI 底图黑框比例（上屏约 1.706、下屏约 1.272）与真机屏幕（16:9、4:3）略有差异，
 *    铺满会带来约 4% 的轻微纵向拉伸，真机 UI / 游戏画面上基本不可察觉，且不裁掉任何边缘内容；
 *  - 最后在整个屏幕区叠一层柔和的对角玻璃反光。
 *
 * v1.5.4 起：外壳外为透明背景，合成贴屏后按 alpha 包围盒紧贴裁剪（留少量透明 padding），
 * 只保留外壳与上下屏画面，导出无白边的透明 PNG（MediaStore 以 image/png 保存，保留 alpha）。
 *
 * 仅在“上下双屏”且两屏都成功、用户开启开关时由 CaptureController 调用。
 */
public final class FrameComposer {

    private static final String TAG = "RPDLShot";
    private static final String ASSET_FRAME = "frame.png";

    /** 标定基准尺寸（离线底图 cand1.png 的像素尺寸）。 */
    private static final float BASE_W = 1384f;
    private static final float BASE_H = 1704f;

    /** 基准像素屏幕框 [left, top, right, bottom]：主屏 (207,185)-(1176,753)，副屏 (360,977)-(1025,1499)。 */
    private static final float[] MAIN_BOX = {207f, 185f, 1176f, 753f};
    private static final float[] SUB_BOX = {360f, 977f, 1025f, 1499f};

    private FrameComposer() {
    }

    /** 合成带壳图；任一截图为空或底图解码失败时返回 null（调用方降级为只保存原图）。 */
    public static Bitmap compose(Context ctx, Bitmap main, Bitmap sub) {
        if (main == null || sub == null) {
            return null;
        }
        Bitmap frame = decodeFrame(ctx);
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

            // 裁掉外壳四周的透明背景，只保留外壳 + 上下屏（紧凑透明 PNG）。
            return trimToContent(frame);
        } catch (Throwable t) {
            Log.e(TAG, "frame compose failed", t);
            try {
                frame.recycle();
            } catch (Exception ignored) {
            }
            return null;
        }
    }

    private static Bitmap decodeFrame(Context ctx) {
        try (InputStream is = ctx.getAssets().open(ASSET_FRAME)) {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inMutable = true;
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            Bitmap bmp = BitmapFactory.decodeStream(is, null, opts);
            if (bmp == null) {
                Log.e(TAG, "frame asset decode returned null");
            }
            return bmp;
        } catch (Throwable t) {
            Log.e(TAG, "decode frame asset failed", t);
            return null;
        }
    }

    /**
     * 按 alpha 通道裁掉外壳四周的透明背景，只保留外壳 + 上下屏；四周留少量透明 padding，
     * 避免边缘抗锯齿像素贴边。输入须为 ARGB_8888；若无可识别内容或无需裁剪则原样返回。
     */
    private static Bitmap trimToContent(Bitmap src) {
        int w = src.getWidth();
        int h = src.getHeight();
        int[] px = new int[w * h];
        src.getPixels(px, 0, w, 0, 0, w, h);

        int minX = w, minY = h, maxX = -1, maxY = -1;
        for (int y = 0; y < h; y++) {
            int row = y * w;
            for (int x = 0; x < w; x++) {
                if ((px[row + x] >>> 24) > 10) {
                    if (x < minX) minX = x;
                    if (x > maxX) maxX = x;
                    if (y < minY) minY = y;
                    if (y > maxY) maxY = y;
                }
            }
        }
        if (maxX < 0) {
            return src; // 全透明异常，交给调用方按原 bitmap 保存
        }

        int pad = Math.max(6, Math.round(Math.min(w, h) * 0.008f));
        int x0 = Math.max(0, minX - pad);
        int y0 = Math.max(0, minY - pad);
        int x1 = Math.min(w, maxX + 1 + pad);
        int y1 = Math.min(h, maxY + 1 + pad);
        if (x0 == 0 && y0 == 0 && x1 == w && y1 == h) {
            return src; // 已贴边，无需裁剪
        }

        Bitmap cropped = Bitmap.createBitmap(src, x0, y0, x1 - x0, y1 - y0);
        if (cropped != src) {
            src.recycle();
        }
        return cropped;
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
