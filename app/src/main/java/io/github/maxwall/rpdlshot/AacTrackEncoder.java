package io.github.maxwall.rpdlshot;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.util.Log;

import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * code-20261225-01：系统内录验证版——把 shell 侧采集的 PCM（48kHz 立体声 16-bit LE）
 * 在停止合成阶段编码为 AAC-LC 采样列表，交由 DualScreenCompositor 与视频轨一起写入 MP4。
 * 编码全程手动给 PTS，不依赖编码器墙钟；开头按音频/视频首帧墙钟差裁剪，尾部按视频时长截断。
 */
final class AacTrackEncoder {

    private static final String TAG = "RPDLShot";
    static final int SAMPLE_RATE = 48000;
    static final int CHANNELS = 2;
    static final int BYTES_PER_FRAME = CHANNELS * 2;
    private static final int BIT_RATE = 128_000;
    private static final int MAX_INPUT_SIZE = 16384;

    static final class Sample {
        final byte[] data;
        final long ptsUs;

        Sample(byte[] data, long ptsUs) {
            this.data = data;
            this.ptsUs = ptsUs;
        }
    }

    static final class Result {
        final MediaFormat format;
        final List<Sample> samples;
        final long pcmBytes;
        final long pcmDurationUs;
        final int pcmPeak;
        final double pcmRms;

        Result(MediaFormat format, List<Sample> samples, long pcmBytes,
               long pcmDurationUs, int pcmPeak, double pcmRms) {
            this.format = format;
            this.samples = samples;
            this.pcmBytes = pcmBytes;
            this.pcmDurationUs = pcmDurationUs;
            this.pcmPeak = pcmPeak;
            this.pcmRms = pcmRms;
        }

        boolean isEmpty() {
            return format == null || samples.isEmpty();
        }
    }

    private AacTrackEncoder() {
    }

    /**
     * @param pcmPfd  shell 侧写出的 PCM 文件（调用方保留所有权，本方法内部 dup 后读取）
     * @param trimUs  音频开头相对视频首帧多出的时长（正数表示裁掉）
     * @param durationUs 视频成片时长（音频尾部超过此值截断；<=0 表示不截断）
     * @return 编码结果；无有效音频/编码失败返回 null
     */
    static Result encode(ParcelFileDescriptor pcmPfd, long trimUs, long durationUs) {
        if (pcmPfd == null) return null;
        ParcelFileDescriptor dup = null;
        MediaCodec enc = null;
        try {
            dup = ParcelFileDescriptor.dup(pcmPfd.getFileDescriptor());
            long fileSize = dup.getStatSize();
            long skipFrames = Math.max(0L, trimUs) * SAMPLE_RATE / 1_000_000L;
            long skipBytes = (skipFrames * BYTES_PER_FRAME);
            skipBytes -= skipBytes % BYTES_PER_FRAME;
            try (InputStream in = new ParcelFileDescriptor.AutoCloseInputStream(dup)) {
                dup = null; // AutoCloseInputStream takes ownership
                long skipped = 0L;
                while (skipped < skipBytes) {
                    long n = in.skip(skipBytes - skipped);
                    if (n <= 0) {
                        if (in.read() < 0) break;
                        n = 1;
                    }
                    skipped += n;
                }
                long remaining;
                if (fileSize > skipBytes) {
                    remaining = fileSize - skipBytes;
                } else {
                    remaining = 0L;
                }
                if (durationUs > 0) {
                    long targetFrames = durationUs * SAMPLE_RATE / 1_000_000L;
                    remaining = Math.min(remaining, targetFrames * BYTES_PER_FRAME);
                }
                remaining -= remaining % BYTES_PER_FRAME;
                Log.i(TAG, "aac prep file=" + fileSize + " skipMs=" + (skipBytes * 1000L
                        / (BYTES_PER_FRAME * SAMPLE_RATE)) + " remainMs="
                        + (remaining * 1000L / (BYTES_PER_FRAME * SAMPLE_RATE)));
                if (remaining <= 0L) return null;

                MediaFormat fmt = MediaFormat.createAudioFormat(
                        MediaFormat.MIMETYPE_AUDIO_AAC, SAMPLE_RATE, CHANNELS);
                fmt.setInteger(MediaFormat.KEY_AAC_PROFILE,
                        MediaCodecInfo.CodecProfileLevel.AACObjectLC);
                fmt.setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE);
                fmt.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, MAX_INPUT_SIZE);
                enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
                enc.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
                enc.start();

                byte[] chunk = new byte[8192];
                MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
                List<Sample> samples = new ArrayList<>();
                MediaFormat outFormat = null;
                long framesFed = 0L;
                long bytesFed = 0L;
                long sumSq = 0L;
                long sampleCount = 0L;
                int peak = 0;
                boolean eof = false;
                boolean inputDone = false;
                boolean outputDone = false;
                long deadline = SystemClock.uptimeMillis() + 120_000L;

                while (!outputDone) {
                    if (!inputDone) {
                        int inIdx = enc.dequeueInputBuffer(10_000);
                        if (inIdx >= 0) {
                            long ptsUs = framesFed * 1_000_000L / SAMPLE_RATE;
                            if (eof || remaining <= 0L) {
                                enc.queueInputBuffer(inIdx, 0, 0, ptsUs,
                                        MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                                inputDone = true;
                            } else {
                                ByteBuffer ib = enc.getInputBuffer(inIdx);
                                int want = (int) Math.min(remaining,
                                        Math.min(chunk.length, ib == null ? chunk.length : ib.remaining()));
                                int n = readFully(in, chunk, want);
                                if (n <= 0) {
                                    eof = true;
                                    enc.queueInputBuffer(inIdx, 0, 0, ptsUs,
                                            MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                                    inputDone = true;
                                } else {
                                    if (ib != null) {
                                        ib.clear();
                                        ib.put(chunk, 0, n);
                                    }
                                    enc.queueInputBuffer(inIdx, 0, n, ptsUs, 0);
                                    framesFed += n / BYTES_PER_FRAME;
                                    bytesFed += n;
                                    remaining -= n;
                                    if (n < want) eof = true;
                                    for (int i = 0; i + 1 < n; i += 2) {
                                        short v = (short) ((chunk[i] & 0xff)
                                                | ((chunk[i + 1] & 0xff) << 8));
                                        int a = Math.abs(v);
                                        if (a > peak) peak = a;
                                        sumSq += (long) v * v;
                                        sampleCount++;
                                    }
                                }
                            }
                        }
                    }

                    int outIdx = enc.dequeueOutputBuffer(info, 10_000);
                    if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                        if (inputDone && SystemClock.uptimeMillis() > deadline) {
                            Log.w(TAG, "aac encode timeout inputDone=" + inputDone);
                            break;
                        }
                        continue;
                    }
                    if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        outFormat = enc.getOutputFormat();
                        Log.i(TAG, "aac output format " + outFormat);
                        continue;
                    }
                    if (outIdx == MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED) continue;
                    if (outIdx >= 0) {
                        boolean config = (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0;
                        boolean eosOut = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                        if (info.size > 0 && !config) {
                            ByteBuffer ob = enc.getOutputBuffer(outIdx);
                            if (ob != null) {
                                ob.position(info.offset);
                                ob.limit(info.offset + info.size);
                                byte[] data = new byte[info.size];
                                ob.get(data);
                                long pts = info.presentationTimeUs;
                                if (durationUs <= 0L || pts < durationUs) {
                                    samples.add(new Sample(data, Math.max(0L, pts)));
                                }
                            }
                        }
                        enc.releaseOutputBuffer(outIdx, false);
                        if (eosOut) outputDone = true;
                    }
                    if (SystemClock.uptimeMillis() > deadline) {
                        Log.w(TAG, "aac encode deadline hit outputDone=" + outputDone);
                        break;
                    }
                }

                long pcmDurUs = bytesFed * 1_000_000L / (BYTES_PER_FRAME * SAMPLE_RATE);
                double rms = sampleCount > 0 ? Math.sqrt(sumSq / (double) sampleCount) : 0.0;
                Log.i(TAG, "aac encoded pcmBytes=" + bytesFed + " pcmDurMs=" + (pcmDurUs / 1000)
                        + " peak=" + peak + " rms=" + String.format(java.util.Locale.US, "%.1f", rms)
                        + " samples=" + samples.size() + " format=" + (outFormat != null)
                        + " inputDone=" + inputDone + " outputDone=" + outputDone);
                if (outFormat == null || samples.isEmpty()) return null;
                long lastPts = samples.get(samples.size() - 1).ptsUs;
                Log.i(TAG, "aac pts first=" + samples.get(0).ptsUs + " last=" + lastPts
                        + " videoDur=" + durationUs);
                return new Result(outFormat, samples, bytesFed, pcmDurUs, peak, rms);
            }
        } catch (Throwable t) {
            Log.e(TAG, "aac encode failed", t);
            return null;
        } finally {
            if (enc != null) {
                try {
                    enc.stop();
                } catch (Throwable ignored) {
                }
                try {
                    enc.release();
                } catch (Throwable ignored) {
                }
            }
            if (dup != null) {
                try {
                    dup.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static int readFully(InputStream in, byte[] buf, int want) throws java.io.IOException {
        if (want <= 0) return 0;
        int total = 0;
        while (total < want) {
            int n = in.read(buf, total, want - total);
            if (n < 0) break;
            if (n == 0) continue;
            total += n;
        }
        return total;
    }
}
