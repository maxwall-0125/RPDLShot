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

    /**
     * 预渲染的玻璃反光贴图缓存（主屏 969×568、副屏 665×522 @1384×1704 底图）。
     * 反光只取决于屏幕框尺寸、与外壳配色无关，只需画一次；合成时按框贴上去即可，
     * 免去每次新建两层 LinearGradient 并实时渲染约 20~27ms。
     */
    private static Bitmap glareMain;
    private static Bitmap glareSub;

    /** 标定基准尺寸（离线底图的像素尺寸；v1.6.7 起底图放大到 2x，带壳图更清晰）。 */
    private static final float BASE_W = 2768f;
    private static final float BASE_H = 3408f;

    /** 基准像素屏幕框 [left, top, right, bottom]（对应 2768x3408 底图）：主屏 (414,370)-(2352,1506)，副屏 (720,1954)-(2050,2998)。 */
    private static final float[] MAIN_BOX = {414f, 370f, 2352f, 1506f};
    private static final float[] SUB_BOX = {720f, 1954f, 2050f, 2998f};

    private FrameComposer() {
    }

    /** 兼容旧调用：默认灰彩。 */
    public static Bitmap compose(Context ctx, Bitmap main, Bitmap sub) {
        return compose(ctx, main, sub, COLOR_DEFAULT);
    }

    /** 兼容旧调用。 */
    public static Bitmap compose(Context ctx, Bitmap main, Bitmap sub, int color) {
        return compose(ctx, main, sub, color, null);
    }

    /**
     * 合成带壳图；任一截图为空或底图解码失败时返回 null（调用方降级为只保存原图）。
     *
     * 直接绘制在按配色缓存的底图上（屏幕框区域每次都会被截图完整覆盖，框外像素保持不变），
     * 省去每次合成前 2768×3408 整张底图 copy（约 38MB 内存拷贝），也避免与 screencap 抢 CPU/内存带宽。
     * 同一时刻只会有一次截图流程（CaptureController.BUSY 串行化），保存也是同步先拷走像素，不存在并发改写。
     *
     * @param preparedFrame 保留参数以兼容旧调用；传入非 null 时仍优先使用（调用方负责其生命周期）
     */
    public static Bitmap compose(Context ctx, Bitmap main, Bitmap sub, int color, Bitmap preparedFrame) {
        if (main == null || sub == null) {
            return null;
        }
        int c = normalizeColor(color);
        Bitmap frame = preparedFrame;
        if (frame == null) {
            Bitmap base = getBaseFrame(ctx, c);
            if (base == null && c != COLOR_DEFAULT) {
                // 指定配色资产缺失/解码失败时回退到默认灰彩，保证仍能出图
                base = getBaseFrame(ctx, COLOR_DEFAULT);
            }
            frame = base;
        }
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

            // 贴预渲染好的玻璃反光贴图（首次会现画并缓存）；「真实光源」关闭时跳过，屏幕区保持纯画面无高光。
            if (CaptureController.isRealLight(ctx)) {
                Bitmap gMain = getGlare(mainBox, true);
                Bitmap gSub = getGlare(subBox, false);
                if (gMain != null) {
                    canvas.drawBitmap(gMain, null, mainBox, new Paint(Paint.FILTER_BITMAP_FLAG));
                } else {
                    drawGlare(canvas, mainBox);
                }
                if (gSub != null) {
                    canvas.drawBitmap(gSub, null, subBox, new Paint(Paint.FILTER_BITMAP_FLAG));
                } else {
                    drawGlare(canvas, subBox);
                }
            }

            return frame;
        } catch (Throwable t) {
            Log.e(TAG, "frame compose failed", t);
            return null;
        }
    }

    /**
     * 录屏用帧渲染器（code-20261223-28）：把带壳底图、玻璃反光按目标视频分辨率预先缩放缓存，
     * 每帧只需把主/副屏截图铺进屏幕框，避免每帧重解 2768×3408 底图或重建渐变。
     * 与截图用的 FRAME_CACHE / glare 全局缓存完全隔离，不会互相改写。
     */
    public static final class VideoRenderer {
        private final Bitmap base;
        private final RectF mainBox;
        private final RectF subBox;
        private final Bitmap glareMain;
        private final Bitmap glareSub;
        private final Paint screenPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        private final Paint blackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glarePaint = new Paint(Paint.FILTER_BITMAP_FLAG);

        VideoRenderer(Bitmap base, RectF mainBox, RectF subBox, Bitmap glareMain, Bitmap glareSub) {
            this.base = base;
            this.mainBox = mainBox;
            this.subBox = subBox;
            this.glareMain = glareMain;
            this.glareSub = glareSub;
            blackPaint.setColor(0xFF000000);
        }

        /** 把主/副屏画面按带壳模板合成到 out（out 尺寸 = 创建渲染器时指定的视频尺寸）。 */
        public void render(Bitmap out, Bitmap main, Bitmap sub) {
            Canvas canvas = new Canvas(out);
            canvas.drawBitmap(base, 0f, 0f, null);
            // 框内填黑兜底后再铺满截图，与截图带壳图保持完全一致的贴法
            canvas.drawRect(mainBox, blackPaint);
            canvas.drawRect(subBox, blackPaint);
            if (main != null) canvas.drawBitmap(main, null, mainBox, screenPaint);
            if (sub != null) canvas.drawBitmap(sub, null, subBox, screenPaint);
            if (glareMain != null) canvas.drawBitmap(glareMain, null, mainBox, glarePaint);
            if (glareSub != null) canvas.drawBitmap(glareSub, null, subBox, glarePaint);
        }

        public void recycle() {
            if (base != null && !base.isRecycled()) base.recycle();
            if (glareMain != null && !glareMain.isRecycled()) glareMain.recycle();
            if (glareSub != null && !glareSub.isRecycled()) glareSub.recycle();
        }
    }

    /**
     * 创建录屏帧渲染器：按当前外壳配色解码底图并缩放到视频尺寸，预缩放主/副屏反光贴图。
     * 返回 null 表示底图解码失败。
     */
    public static VideoRenderer createVideoRenderer(Context ctx, int color, int outW, int outH) {
        int c = normalizeColor(color);
        Bitmap decoded = decodeFrame(ctx, c);
        if (decoded == null && c != COLOR_DEFAULT) {
            decoded = decodeFrame(ctx, COLOR_DEFAULT);
        }
        if (decoded == null) {
            return null;
        }
        Bitmap base = null;
        try {
            base = Bitmap.createScaledBitmap(decoded, outW, outH, true);
            if (base != decoded) {
                decoded.recycle();
            }
            decoded = null;
            float sx = outW / BASE_W;
            float sy = outH / BASE_H;
            RectF mainBox = scaleBox(MAIN_BOX, sx, sy);
            RectF subBox = scaleBox(SUB_BOX, sx, sy);
            boolean realLight = CaptureController.isRealLight(ctx);
            Bitmap gMain = realLight ? buildScaledGlare(mainBox) : null;
            Bitmap gSub = realLight ? buildScaledGlare(subBox) : null;
            return new VideoRenderer(base, mainBox, subBox, gMain, gSub);
        } catch (Throwable t) {
            Log.e(TAG, "create video renderer failed", t);
            if (base != null && !base.isRecycled()) base.recycle();
            if (decoded != null && !decoded.isRecycled()) decoded.recycle();
            return null;
        }
    }

    /**
     * 录屏停止后合成用的模板（code-20261223-29）：一次性生成两张全画幅位图，
     * base = 外壳底图 + 主/副屏框填黑；glare = 透明底、仅屏幕框内的玻璃反光。
     * GL 侧先画 base，再把解码后的主/副屏视频贴进屏幕框，最后叠加 glare。
     */
    public static final class VideoTemplate {
        public final Bitmap base;
        public final Bitmap glare;
        public final RectF mainBox;
        public final RectF subBox;
        public final int width;
        public final int height;

        VideoTemplate(Bitmap base, Bitmap glare, RectF mainBox, RectF subBox, int width, int height) {
            this.base = base;
            this.glare = glare;
            this.mainBox = new RectF(mainBox);
            this.subBox = new RectF(subBox);
            this.width = width;
            this.height = height;
        }

        public void recycle() {
            if (base != null && !base.isRecycled()) base.recycle();
            if (glare != null && !glare.isRecycled()) glare.recycle();
        }
    }

    /** 创建录屏合成模板；返回 null 表示底图解码失败。与截图/实时录屏缓存完全隔离。 */
    public static VideoTemplate createVideoTemplate(Context ctx, int color, int outW, int outH) {
        int c = normalizeColor(color);
        Bitmap decoded = decodeFrame(ctx, c);
        if (decoded == null && c != COLOR_DEFAULT) {
            decoded = decodeFrame(ctx, COLOR_DEFAULT);
        }
        if (decoded == null) return null;
        Bitmap base = null;
        Bitmap glare = null;
        try {
            base = Bitmap.createScaledBitmap(decoded, outW, outH, true);
            if (base != decoded) {
                decoded.recycle();
            }
            decoded = null;
            if (!base.isMutable()) {
                Bitmap mutable = base.copy(Bitmap.Config.ARGB_8888, true);
                base.recycle();
                base = mutable;
            }
            float sx = outW / BASE_W;
            float sy = outH / BASE_H;
            RectF mainBox = scaleBox(MAIN_BOX, sx, sy);
            RectF subBox = scaleBox(SUB_BOX, sx, sy);

            Canvas bc = new Canvas(base);
            Paint black = new Paint(Paint.ANTI_ALIAS_FLAG);
            black.setColor(0xFF000000);
            bc.drawRect(mainBox, black);
            bc.drawRect(subBox, black);

            if (CaptureController.isRealLight(ctx)) {
                glare = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888);
                Canvas gc = new Canvas(glare);
                Paint gp = new Paint(Paint.FILTER_BITMAP_FLAG);
                Bitmap gMain = buildScaledGlare(mainBox);
                Bitmap gSub = buildScaledGlare(subBox);
                if (gMain != null) {
                    gc.drawBitmap(gMain, null, mainBox, gp);
                    gMain.recycle();
                }
                if (gSub != null) {
                    gc.drawBitmap(gSub, null, subBox, gp);
                    gSub.recycle();
                }
            }
            return new VideoTemplate(base, glare, mainBox, subBox, outW, outH);
        } catch (Throwable t) {
            Log.e(TAG, "create video template failed", t);
            if (base != null && !base.isRecycled()) base.recycle();
            if (glare != null && !glare.isRecycled()) glare.recycle();
            if (decoded != null && !decoded.isRecycled()) decoded.recycle();
            return null;
        }
    }
    private static Bitmap buildScaledGlare(RectF box) {
        int bw = Math.max(1, Math.round(box.width()));
        int bh = Math.max(1, Math.round(box.height()));
        try {
            Bitmap bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
            Canvas gc = new Canvas(bmp);
            drawGlareRects(gc, new RectF(0f, 0f, bw, bh));
            return bmp;
        } catch (Throwable t) {
            Log.w(TAG, "video glare build failed", t);
            return null;
        }
    }

    /**
     * 预热：在后台提前解码当前配色底图并生成主/副屏反光贴图缓存，
     * 把首次合成的底图解码（~40ms）与反光渲染（~25ms）移出截图关键路径。
     */
    public static void preload(Context ctx, int color) {
        int c = normalizeColor(color);
        Bitmap base = getBaseFrame(ctx, c);
        if (base == null && c != COLOR_DEFAULT) {
            base = getBaseFrame(ctx, COLOR_DEFAULT);
        }
        if (base == null) {
            return;
        }
        float sx = base.getWidth() / BASE_W;
        float sy = base.getHeight() / BASE_H;
        getGlare(scaleBox(MAIN_BOX, sx, sy), true);
        getGlare(scaleBox(SUB_BOX, sx, sy), false);
    }

    private static int normalizeColor(int color) {
        if (color < 0 || color >= COLOR_ASSETS.length) {
            return COLOR_DEFAULT;
        }
        return color;
    }

    /** 取配色底图（命中缓存直接返回，否则解码并缓存）。返回的底图仅供只读，勿直接在其上绘制。 */
    private static synchronized Bitmap getBaseFrame(Context ctx, int color) {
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

    /**
     * 取屏幕框对应的反光贴图（按像素尺寸缓存，首次生成，之后 0 渲染开销）。
     * 贴图为预乘透明度 ARGB_8888，内容与原先直接绘制在屏幕框上的两层渐变完全一致。
     */
    private static synchronized Bitmap getGlare(RectF box, boolean main) {
        Bitmap cached = main ? glareMain : glareSub;
        int bw = Math.max(1, Math.round(box.width()));
        int bh = Math.max(1, Math.round(box.height()));
        if (cached != null && !cached.isRecycled()
                && cached.getWidth() == bw && cached.getHeight() == bh) {
            return cached;
        }
        try {
            Bitmap bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
            Canvas gc = new Canvas(bmp);
            RectF local = new RectF(0f, 0f, bw, bh);
            drawGlareRects(gc, local);
            if (main) {
                glareMain = bmp;
            } else {
                glareSub = bmp;
            }
            return bmp;
        } catch (Throwable t) {
            Log.w(TAG, "glare cache build failed", t);
            return null;
        }
    }

    /** 屏幕玻璃反光（直接绘制路径 / 生成缓存贴图时使用）：左上对角柔光 + 顶部淡高光，裁剪在屏幕框内。 */
    private static void drawGlare(Canvas c, RectF r) {
        c.save();
        c.clipRect(r);
        drawGlareRects(c, r);
        c.restore();
    }

    private static void drawGlareRects(Canvas c, RectF r) {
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
    }
}

