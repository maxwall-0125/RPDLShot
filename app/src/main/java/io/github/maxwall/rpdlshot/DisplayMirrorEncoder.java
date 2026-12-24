package io.github.maxwall.rpdlshot;

import android.hardware.display.VirtualDisplay;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.os.SystemClock;
import android.util.Log;
import android.view.Surface;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Method;

/**
 * code-20261223-38：副屏镜像硬件编码器。
 *
 * 通过 Android 15 的 DisplayManager.createVirtualDisplay(name,w,h,displayIdToMirror,surface)
 * 把副屏镜像到 MediaCodec 的输入 Surface，由硬件 H.264 编码器直接写成 30fps 的 MP4。
 * 相比 screencap 逐帧抓屏（受 SurfaceFlinger 截屏吞吐限制约 6-12fps），镜像走显示合成管线，
 * 帧率与上屏 screenrecord 一致，录屏期间不再做逐帧 JPEG 压缩，显著降低 CPU 占用；
 * 停止后也无需再花时间编码 sub.mp4，直接进入带壳合成。
 */
final class DisplayMirrorEncoder {

    private static final String TAG = "RPDLShot";

    private final int width;
    private final int height;
    private final int fps;
    private final int bitrate;
    private final File outFile;
    private final int mirrorDisplayId;
    private final String displayName;
    private final int profile;

    private MediaCodec codec;
    private Surface inputSurface;
    private MediaMuxer muxer;
    private VirtualDisplay virtualDisplay;
    private Thread drainThread;

    private volatile boolean running = false;
    private volatile boolean muxerStarted = false;
    private volatile int trackIndex = -1;
    private volatile long firstFrameWallMs = 0L;
    private volatile Throwable drainError = null;
    private int frameCount = 0;

    DisplayMirrorEncoder(int width, int height, int fps, int bitrate,
                         File outFile, int mirrorDisplayId, String displayName) {
        this(width, height, fps, bitrate, outFile, mirrorDisplayId, displayName,
                MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline);
    }

    /** code-20261224-08：验证版可指定编码 profile（0 表示交给编码器默认）。 */
    DisplayMirrorEncoder(int width, int height, int fps, int bitrate,
                         File outFile, int mirrorDisplayId, String displayName, int profile) {
        this.width = width;
        this.height = height;
        this.fps = fps;
        this.bitrate = bitrate;
        this.outFile = outFile;
        this.mirrorDisplayId = mirrorDisplayId;
        this.displayName = displayName;
        this.profile = profile;
    }

    /** 启动编码器并创建镜像虚拟屏；失败抛异常。 */
    void start() throws Exception {
        if (outFile.exists()) outFile.delete();
        MediaFormat format = MediaFormat.createVideoFormat(
                MediaFormat.MIMETYPE_VIDEO_AVC, width, height);
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        format.setInteger(MediaFormat.KEY_BIT_RATE, bitrate);
        format.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
        if (profile != 0) {
            try {
                format.setInteger(MediaFormat.KEY_PROFILE, profile);
            } catch (Throwable ignored) {
            }
        }

        codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        inputSurface = codec.createInputSurface();
        codec.start();
        muxer = new MediaMuxer(outFile.getAbsolutePath(),
                MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);

        running = true;
        drainThread = new Thread(this::drainLoop, "rpdl-sub-mirror-drain");
        drainThread.start();

        try {
            virtualDisplay = createMirrorVirtualDisplay(
                    displayName, width, height, mirrorDisplayId, inputSurface);
        } catch (Throwable t) {
            Log.e(TAG, "create mirror virtual display failed displayId=" + mirrorDisplayId, t);
            throw (t instanceof Exception) ? (Exception) t : new IOException(t);
        }
        if (virtualDisplay == null) {
            throw new IOException("mirror virtual display returned null");
        }
        Log.i(TAG, "sub mirror started displayId=" + mirrorDisplayId
                + " size=" + width + "x" + height + " fps=" + fps);
    }

    /** 停止镜像、写完 MP4；返回 true 表示文件完整可用。 */
    boolean stop() {
        boolean ok = false;
        try {
            running = false;
            if (virtualDisplay != null) {
                try {
                    virtualDisplay.release();
                } catch (Throwable t) {
                    Log.w(TAG, "release virtual display failed", t);
                }
                virtualDisplay = null;
            }
            if (codec != null) {
                try {
                    codec.signalEndOfInputStream();
                } catch (Throwable t) {
                    Log.w(TAG, "mirror signalEndOfInputStream failed", t);
                }
            }
            Thread t = drainThread;
            if (t != null) {
                try {
                    t.join(8000);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
            }
            if (muxer != null) {
                if (muxerStarted) {
                    try {
                        muxer.stop();
                        ok = outFile.length() > 1000;
                    } catch (Throwable t2) {
                        Log.e(TAG, "mirror muxer.stop failed", t2);
                    }
                }
                try {
                    muxer.release();
                } catch (Throwable ignored) {
                }
                muxer = null;
            }
        } catch (Throwable t) {
            Log.e(TAG, "mirror stop failed", t);
        } finally {
            if (codec != null) {
                try {
                    codec.stop();
                } catch (Throwable ignored) {
                }
                try {
                    codec.release();
                } catch (Throwable ignored) {
                }
                codec = null;
            }
            if (inputSurface != null) {
                try {
                    inputSurface.release();
                } catch (Throwable ignored) {
                }
                inputSurface = null;
            }
        }
        Log.i(TAG, "sub mirror stopped ok=" + ok + " frames=" + frameCount
                + " bytes=" + (outFile.exists() ? outFile.length() : 0)
                + " firstFrameWallMs=" + firstFrameWallMs
                + " drainErr=" + (drainError == null ? "none" : drainError));
        return ok;
    }

    long getFirstFrameWallMs() {
        return firstFrameWallMs;
    }

    private void drainLoop() {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        long baseUs = Long.MIN_VALUE;
        try {
            while (true) {
                int outIdx = codec.dequeueOutputBuffer(info, 10000);
                if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (!running) {
                        // 继续等 EOS，由 signalEndOfInputStream 触发退出
                        continue;
                    }
                    continue;
                }
                if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    if (!muxerStarted) {
                        MediaFormat outFmt = codec.getOutputFormat();
                        trackIndex = muxer.addTrack(outFmt);
                        muxer.start();
                        muxerStarted = true;
                        Log.i(TAG, "mirror output format " + outFmt);
                    }
                    continue;
                }
                if (outIdx >= 0) {
                    boolean eos = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                    boolean config = (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0;
                    if (info.size > 0 && !config) {
                        if (baseUs == Long.MIN_VALUE) {
                            baseUs = info.presentationTimeUs;
                            firstFrameWallMs = SystemClock.elapsedRealtime();
                        }
                        long normPts = Math.max(0L, info.presentationTimeUs - baseUs);
                        if (muxerStarted) {
                            MediaCodec.BufferInfo out = new MediaCodec.BufferInfo();
                            out.set(info.offset, info.size, normPts, info.flags & ~MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            muxer.writeSampleData(trackIndex, codec.getOutputBuffer(outIdx), out);
                            frameCount++;
                        }
                    }
                    codec.releaseOutputBuffer(outIdx, false);
                    if (eos) break;
                }
            }
        } catch (Throwable t) {
            drainError = t;
            Log.e(TAG, "mirror drain failed", t);
        }
    }

    private static VirtualDisplay createMirrorVirtualDisplay(String name, int width, int height,
                                                             int displayIdToMirror, Surface surface)
            throws Exception {
        Class<?> dm = Class.forName("android.hardware.display.DisplayManager");
        Method m = dm.getDeclaredMethod("createVirtualDisplay",
                String.class, int.class, int.class, int.class, Surface.class);
        m.setAccessible(true);
        return (VirtualDisplay) m.invoke(null, name, width, height, displayIdToMirror, surface);
    }
}