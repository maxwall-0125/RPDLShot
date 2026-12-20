package io.github.maxwall.rpdlshot;

import android.graphics.Bitmap;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.util.zip.CRC32;
import java.util.zip.Deflater;

/**
 * 轻量 PNG 编码器（无第三方依赖）：
 * 截图是 RGBA_8888 原始像素，直接取像素字节 → 行滤波（可选）→ java.util.zip.Deflater 压缩 → 写 PNG 块。
 * 相比 Bitmap.compress(PNG, 100)（Skia 固定较慢的压缩策略，单张 1080p 约 250-420ms），
 * 这里可以选更快的 zlib 等级与更轻的行滤波，把 PNG 编码耗时压下来；输出仍是标准无损 PNG。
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
     * @param opaque true 表示位图所有像素 alpha 均为 255（原始截图），跳过预乘还原；
     *               false 时检查并用非预乘值写 PNG（如带透明圆角的带壳合成图），保证 PNG 语义正确。
     */
    static void write(Bitmap bmp, OutputStream out, int level, int filter, boolean opaque)
            throws IOException {
        final int w = bmp.getWidth();
        final int h = bmp.getHeight();
        if (w <= 0 || h <= 0) throw new IOException("bad bitmap " + w + "x" + h);
        final int rowBytes = w * 4;
        final int stride = rowBytes + 1;

        // 取原始像素：ARGB_8888 在本机内存布局为 RGBA（预乘 alpha），与 PNG 颜色类型 6（RGBA）一致
        final byte[] pixels = new byte[rowBytes * h];
        bmp.copyPixelsToBuffer(ByteBuffer.wrap(pixels));
        if (!opaque) {
            unpremultiply(pixels);
        }

        final byte[] raw = new byte[stride * h];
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

        out.write(SIG);
        writeIhdr(out, w, h);

        final Deflater def = new Deflater(level);
        try {
            def.setInput(raw);
            def.finish();
            final byte[] zbuf = new byte[64 * 1024];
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

    /** 把预乘 alpha 的像素还原为非预乘（PNG 存储要求）；全不透明的像素不受影响。 */
    private static void unpremultiply(byte[] px) {
        final int n = px.length;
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

    private static void writeIhdr(OutputStream out, int w, int h) throws IOException {
        final byte[] b = new byte[13];
        putInt(b, 0, w);
        putInt(b, 4, h);
        b[8] = 8;  // bit depth
        b[9] = 6;  // color type: RGBA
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