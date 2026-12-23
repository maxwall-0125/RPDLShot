package io.github.maxwall.rpdlshot;

import android.graphics.Bitmap;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.zip.Adler32;
import java.util.zip.CRC32;
import java.util.zip.Deflater;

/**
 * 轻量 PNG 编码器（无第三方依赖）：
 * 截图是 RGBA_8888 原始像素，直接取像素字节 → 行滤波（可选）→ java.util.zip.Deflater 压缩 → 写 PNG 块。
 * 相比 Bitmap.compress(PNG, 100)（Skia 固定较慢的压缩策略，单张 1080p 约 250-420ms），
 * 这里可以选更快的 zlib 等级与更轻的行滤波，把 PNG 编码耗时压下来；输出仍是标准无损 PNG。
 *
 * 提速要点（code-20261222-03）：
 *  - 全不透明的图（原始截图、五种带壳底图均为 RGB 无透明）写 PNG 颜色类型 2（RGB，每像素 3 字节），
 *    待压缩数据少 25%，输出像素与 RGBA 完全一致；
 *  - 像素与原始行缓冲按线程复用，避免每次截图分配 40~75MB 大数组触发 GC；
 *  - 2K 带壳大图（约 940 万像素）的 RGBA→RGB 打包按行切分多线程并行，压缩前准备耗时约减半。
 */
final class FastPng {

    /** 行滤波策略。 */
    static final int FILTER_NONE = 0;
    static final int FILTER_SUB = 1;
    static final int FILTER_UP = 2;
    static final int FILTER_ADAPTIVE = 3;

    private static final byte[] SIG = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n'};
    private static final byte[] IDAT = {'I', 'D', 'A', 'T'};
    private static final byte[] IEND = {'I', 'E', 'N', 'D'};
    private static final byte[] IHDR = {'I', 'H', 'D', 'R'};

    /** 按线程复用的大缓冲区：各编码线程（带壳 / 原图主屏 / 原图副屏）互不干扰。 */
    private static final ThreadLocal<byte[]> PIXELS = new ThreadLocal<>();
    private static final ThreadLocal<byte[]> RAW = new ThreadLocal<>();

    /** 2K 大图 RGB 打包线程池（守护线程，仅用于超大图，按行写互不重叠）。 */
    private static final int PACK_THREADS = Math.max(1, Math.min(4,
            Runtime.getRuntime().availableProcessors() - 1));
    private static final ExecutorService PACKERS = PACK_THREADS > 1
            ? Executors.newFixedThreadPool(PACK_THREADS, r -> {
                Thread t = new Thread(r, "rpdl-png-pack");
                t.setDaemon(true);
                return t;
            })
            : null;
    /** 超过该像素数才启用并行打包（主屏 1920×1080、副屏 1280×960 单线程更快）。 */
    private static final long PARALLEL_PACK_MIN_PIXELS = 6_000_000L;

    private FastPng() {
    }

    /**
     * 将位图编码为 PNG 写入 out。
     *
     * @param level  zlib 压缩等级 0-9（1 最快，6 体积接近 Skia）
     * @param filter {@link #FILTER_NONE} / {@link #FILTER_SUB} / {@link #FILTER_UP} / {@link #FILTER_ADAPTIVE}
     */
    static void write(Bitmap bmp, OutputStream out, int level, int filter) throws IOException {
        write(bmp, out, level, filter, false);
    }

    /**
     * @param opaque true 表示位图所有像素 alpha 均为 255（原始截图 / 无透明底图的带壳图），跳过 alpha 检查与
     *               预乘还原直接按 RGB 写；false 时自动检查：全不透明同样走 RGB 快路径，否则按非预乘 RGBA 写。
     */
    static void write(Bitmap bmp, OutputStream out, int level, int filter, boolean opaque)
            throws IOException {
        final int w = bmp.getWidth();
        final int h = bmp.getHeight();
        if (w <= 0 || h <= 0) throw new IOException("bad bitmap " + w + "x" + h);
        final int rgbaRow = w * 4;
        final int rgbaSize = rgbaRow * h;

        // 取原始像素：ARGB_8888 在本机内存布局为 RGBA（预乘 alpha），与 PNG 颜色类型 6（RGBA）一致
        final byte[] pixels = buffer(PIXELS, rgbaSize);
        bmp.copyPixelsToBuffer(ByteBuffer.wrap(pixels, 0, rgbaSize));

        boolean allOpaque = opaque;
        if (!allOpaque && filter == FILTER_NONE) {
            allOpaque = true;
            for (int p = 3; p < rgbaSize; p += 4) {
                if (pixels[p] != (byte) 255) {
                    allOpaque = false;
                    break;
                }
            }
        }
        if (allOpaque && filter == FILTER_NONE) {
            writeRgb(pixels, out, w, h, level);
            return;
        }

        if (!opaque) {
            unpremultiply(pixels, rgbaSize);
        }

        final int rowBytes = rgbaRow;
        final int stride = rowBytes + 1;
        final byte[] raw = buffer(RAW, stride * h);
        switch (filter) {
            case FILTER_SUB:
                filterSub(pixels, raw, h, rowBytes);
                break;
            case FILTER_UP:
                filterUp(pixels, raw, h, rowBytes);
                break;
            case FILTER_ADAPTIVE:
                filterAdaptive(pixels, raw, h, rowBytes);
                break;
            default:
                filterNone(pixels, raw, h, rowBytes);
                break;
        }
        writePng(raw, out, w, h, level, 6);
    }

    /** RGBA 字节流 → RGB 行（每行前置 filter=0）→ PNG 颜色类型 2。大图并行打包 + 分段并行压缩。 */
    private static void writeRgb(byte[] pixels, OutputStream out, int w, int h, int level)
            throws IOException {
        if (PACKERS != null && (long) w * h >= PARALLEL_PACK_MIN_PIXELS) {
            writeRgbParallel(pixels, out, w, h, level);
            return;
        }
        final int rgbRow = w * 3;
        final int stride = rgbRow + 1;
        final byte[] raw = buffer(RAW, stride * h);
        packRows(pixels, raw, w, 0, h);
        writePng(raw, out, w, h, level, 2);
    }

    /** 一段连续行的压缩结果 + 该段原始字节的 Adler-32 分量。 */
    private static final class Strip {
        byte[] data;
        int adlerS1;
        int adlerS2;
        int rawLen;
    }

    /**
     * 大图并行编码：按行切成 PACK_THREADS 段，每段在独立线程里完成「RGBA→RGB 打包 → 计算 Adler-32 → raw deflate」。
     * 各段用独立 Deflater 以 Z_SYNC_FLUSH 结尾（非末段不含 BFINAL、按字节对齐），拼接后仍是合法单条 zlib 流
     * （每段只引用本段内的历史数据，解码器无需跨段窗口），再按 Adler-32 合并公式算出整图校验值。
     * 2K 带壳图（940 万像素）的压缩耗时从单线程约 300ms 降到多线程约 90~120ms，输出与单线程完全等价（无损）。
     */
    private static void writeRgbParallel(byte[] pixels, OutputStream out, int w, int h, int level)
            throws IOException {
        final int parts = PACK_THREADS;
        List<Future<Strip>> futures = new ArrayList<>(parts);
        for (int i = 0; i < parts; i++) {
            final int y0 = (int) ((long) h * i / parts);
            final int y1 = (int) ((long) h * (i + 1) / parts);
            final boolean last = i == parts - 1;
            futures.add(PACKERS.submit(() -> compressStrip(pixels, w, y0, y1, level, last)));
        }
        Strip[] strips = new Strip[parts];
        long payload = 2L + 4L; // zlib 头 2 字节 + Adler-32 尾 4 字节
        int s1 = 1;
        int s2 = 0;
        for (int i = 0; i < parts; i++) {
            Strip s;
            try {
                s = futures.get(i).get();
            } catch (Exception e) {
                if (e instanceof InterruptedException) Thread.currentThread().interrupt();
                throw new IOException("parallel png compress failed", e);
            }
            strips[i] = s;
            payload += s.data.length;
            // Adler-32 拼接：s1 = s1 + A_i - 1；s2 = s2 + len_i*(s1_prev - 1) + B_i
            s2 = (int) (((long) s2 + (long) s.rawLen * (s1 - 1) + s.adlerS2) % ADLER_BASE);
            s1 = (s1 + s.adlerS1 - 1) % ADLER_BASE;
        }

        out.write(SIG);
        writeIhdr(out, w, h, 2);
        // 单一 IDAT：zlib 头（78 01，deflate/32K 窗口/FLEVEL=0）+ 各段 deflate 数据 + 整图 Adler-32
        writeInt(out, (int) payload);
        out.write(IDAT);
        CRC32 crc = new CRC32();
        crc.update(IDAT);
        final byte[] zh = {0x78, 0x01};
        out.write(zh);
        crc.update(zh);
        for (Strip s : strips) {
            out.write(s.data);
            crc.update(s.data);
        }
        final int adler = ((s2 & 0xffff) << 16) | (s1 & 0xffff);
        final byte[] ab = {
                (byte) (adler >>> 24), (byte) (adler >>> 16), (byte) (adler >>> 8), (byte) adler
        };
        out.write(ab);
        crc.update(ab);
        writeInt(out, (int) crc.getValue());
        writeChunk(out, IEND, null, 0, null);
    }

    private static final int ADLER_BASE = 65521;
    private static final ThreadLocal<byte[]> STRIP_RAW = new ThreadLocal<>();

    /** 压缩一段连续行：打包 RGB（每行 filter=0）→ Adler-32 → raw deflate；非末段用 SYNC_FLUSH 保持流可拼接。 */
    private static Strip compressStrip(byte[] pixels, int w, int y0, int y1, int level, boolean last)
            throws IOException {
        final int rows = y1 - y0;
        final int stride = w * 3 + 1;
        final int rawLen = rows * stride;
        final byte[] raw = buffer(STRIP_RAW, rawLen);
        packRows(pixels, raw, w, y0, y1, 0);

        final Adler32 adler = new Adler32();
        adler.update(raw, 0, rawLen);
        final long av = adler.getValue();

        final Deflater def = new Deflater(level, true);
        final ByteArrayOutputStream bos = new ByteArrayOutputStream(Math.max(4096, rawLen / 8 + 1024));
        final byte[] zbuf = new byte[64 * 1024];
        try {
            def.setInput(raw, 0, rawLen);
            if (last) {
                def.finish();
                while (!def.finished()) {
                    final int n = def.deflate(zbuf, 0, zbuf.length);
                    if (n > 0) bos.write(zbuf, 0, n);
                    else if (def.needsInput()) break;
                }
            } else {
                // Z_SYNC_FLUSH：把本段全部输入压完并输出一个空存储块（BFINAL=0、字节对齐），
                // 拼到下一段前面时解码器可无缝继续；某次调用返回 n < 缓冲区剩余即表示 flush 完成。
                while (true) {
                    final int n = def.deflate(zbuf, 0, zbuf.length, Deflater.SYNC_FLUSH);
                    if (n > 0) bos.write(zbuf, 0, n);
                    if (n < zbuf.length) break;
                }
            }
        } finally {
            def.end();
        }
        Strip s = new Strip();
        s.data = bos.toByteArray();
        s.adlerS1 = (int) (av & 0xffff);
        s.adlerS2 = (int) ((av >>> 16) & 0xffff);
        s.rawLen = rawLen;
        return s;
    }

    /** 把 [y0, y1) 行的 RGBA 打包为 RGB（每行开头补 filter=0 字节）；各行写入位置互不重叠。 */
    private static void packRows(byte[] pixels, byte[] raw, int w, int y0, int y1) {
        packRows(pixels, raw, w, y0, y1, y0);
    }

    /**
     * @param dstRow 目标缓冲区起始行号：整图打包传 y0；按段独立缓冲区打包传 0。
     */
    private static void packRows(byte[] pixels, byte[] raw, int w, int y0, int y1, int dstRow) {
        final int rgbaRow = w * 4;
        final int stride = w * 3 + 1;
        for (int y = y0, src = y0 * rgbaRow, dst = dstRow * stride; y < y1; y++, src += rgbaRow, dst += stride) {
            raw[dst] = FILTER_NONE;
            int p = src;
            int q = dst + 1;
            final int end = src + rgbaRow;
            while (p < end) {
                raw[q] = pixels[p];
                raw[q + 1] = pixels[p + 1];
                raw[q + 2] = pixels[p + 2];
                p += 4;
                q += 3;
            }
        }
    }

    private static void writePng(byte[] raw, OutputStream out, int w, int h, int level, int colorType)
            throws IOException {
        out.write(SIG);
        writeIhdr(out, w, h, colorType);

        final Deflater def = new Deflater(level);
        try {
            def.setInput(raw);
            def.finish();
            final byte[] zbuf = new byte[128 * 1024];
            final CRC32 crc = new CRC32();
            for (;;) {
                final int n = def.deflate(zbuf, 0, zbuf.length, Deflater.NO_FLUSH);
                if (n > 0) writeChunk(out, IDAT, zbuf, n, crc);
                if (n == 0) break;
            }
        } finally {
            def.end();
        }
        writeChunk(out, IEND, null, 0, null);
    }

    private static byte[] buffer(ThreadLocal<byte[]> tl, int size) {
        byte[] b = tl.get();
        if (b == null || b.length < size) {
            b = new byte[size];
            tl.set(b);
        }
        return b;
    }

    /** 把预乘 alpha 的像素还原为非预乘（PNG 存储要求）；全不透明的像素不受影响。 */
    private static void unpremultiply(byte[] px, int n) {
        for (int p = 0; p < n; p += 4) {
            final int a = px[p + 3] & 0xff;
            if (a == 255) continue;
            if (a == 0) {
                px[p] = 0;
                px[p + 1] = 0;
                px[p + 2] = 0;
                continue;
            }
            final int r = ((px[p] & 0xff) * 255 + (a >> 1)) / a;
            final int g = ((px[p + 1] & 0xff) * 255 + (a >> 1)) / a;
            final int b = ((px[p + 2] & 0xff) * 255 + (a >> 1)) / a;
            px[p] = (byte) (r > 255 ? 255 : r);
            px[p + 1] = (byte) (g > 255 ? 255 : g);
            px[p + 2] = (byte) (b > 255 ? 255 : b);
        }
    }

    private static void filterNone(byte[] px, byte[] raw, int h, int rowBytes) {
        for (int y = 0, src = 0, dst = 0; y < h; y++, src += rowBytes, dst += rowBytes + 1) {
            raw[dst] = FILTER_NONE;
            System.arraycopy(px, src, raw, dst + 1, rowBytes);
        }
    }

    private static void filterSub(byte[] px, byte[] raw, int h, int rowBytes) {
        for (int y = 0, src = 0, dst = 0; y < h; y++, src += rowBytes, dst += rowBytes + 1) {
            raw[dst] = FILTER_SUB;
            final int d = dst + 1;
            raw[d] = px[src];
            raw[d + 1] = px[src + 1];
            raw[d + 2] = px[src + 2];
            raw[d + 3] = px[src + 3];
            for (int i = 4; i < rowBytes; i++) {
                raw[d + i] = (byte) (px[src + i] - px[src + i - 4]);
            }
        }
    }

    private static void filterUp(byte[] px, byte[] raw, int h, int rowBytes) {
        final int stride = rowBytes + 1;
        // 第一行上方视为 0：等价于原样
        raw[0] = FILTER_UP;
        System.arraycopy(px, 0, raw, 1, rowBytes);
        for (int y = 1, src = rowBytes, dst = stride; y < h; y++, src += rowBytes, dst += stride) {
            raw[dst] = FILTER_UP;
            final int d = dst + 1;
            for (int i = 0; i < rowBytes; i++) {
                raw[d + i] = (byte) (px[src + i] - px[src - rowBytes + i]);
            }
        }
    }

    /** 逐行在 None / Sub / Up 中选绝对值和最小者（标准最小和启发式）。 */
    private static void filterAdaptive(byte[] px, byte[] raw, int h, int rowBytes) {
        final int stride = rowBytes + 1;
        for (int y = 0, src = 0, dst = 0; y < h; y++, src += rowBytes, dst += stride) {
            final int d = dst + 1;
            // None
            int sumN = 0;
            for (int i = 0; i < rowBytes; i++) {
                final int v = px[src + i];
                sumN += v < 0 ? -v : v;
            }
            // Sub
            int sumS = 0;
            for (int i = 0; i < rowBytes; i++) {
                final int v = (byte) (px[src + i] - (i >= 4 ? px[src + i - 4] : 0));
                sumS += v < 0 ? -v : v;
            }
            // Up
            int sumU = 0;
            if (y > 0) {
                for (int i = 0; i < rowBytes; i++) {
                    final int v = (byte) (px[src + i] - px[src - rowBytes + i]);
                    sumU += v < 0 ? -v : v;
                }
            } else {
                sumU = Integer.MAX_VALUE;
            }
            if (sumN <= sumS && sumN <= sumU) {
                raw[dst] = FILTER_NONE;
                System.arraycopy(px, src, raw, d, rowBytes);
            } else if (sumS <= sumU) {
                raw[dst] = FILTER_SUB;
                raw[d] = px[src];
                raw[d + 1] = px[src + 1];
                raw[d + 2] = px[src + 2];
                raw[d + 3] = px[src + 3];
                for (int i = 4; i < rowBytes; i++) {
                    raw[d + i] = (byte) (px[src + i] - px[src + i - 4]);
                }
            } else {
                raw[dst] = FILTER_UP;
                for (int i = 0; i < rowBytes; i++) {
                    raw[d + i] = (byte) (px[src + i] - px[src - rowBytes + i]);
                }
            }
        }
    }

    private static void writeIhdr(OutputStream out, int w, int h, int colorType) throws IOException {
        final byte[] b = new byte[13];
        putInt(b, 0, w);
        putInt(b, 4, h);
        b[8] = 8;           // bit depth
        b[9] = (byte) colorType; // 2 = RGB, 6 = RGBA
        b[10] = 0; // compression
        b[11] = 0; // filter method
        b[12] = 0; // interlace
        writeChunk(out, IHDR, b, 13, new CRC32());
    }

    private static void writeChunk(OutputStream out, byte[] type, byte[] data, int len, CRC32 crc)
            throws IOException {
        writeInt(out, len);
        out.write(type);
        if (len > 0) out.write(data, 0, len);
        if (crc == null) crc = new CRC32();
        crc.reset();
        crc.update(type);
        if (len > 0) crc.update(data, 0, len);
        writeInt(out, (int) crc.getValue());
    }

    private static void writeInt(OutputStream out, int v) throws IOException {
        out.write((v >>> 24) & 0xff);
        out.write((v >>> 16) & 0xff);
        out.write((v >>> 8) & 0xff);
        out.write(v & 0xff);
    }

    private static void putInt(byte[] b, int off, int v) {
        b[off] = (byte) (v >>> 24);
        b[off + 1] = (byte) (v >>> 16);
        b[off + 2] = (byte) (v >>> 8);
        b[off + 3] = (byte) v;
    }
}