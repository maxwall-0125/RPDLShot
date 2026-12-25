package io.github.maxwall.rpdlshot;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.RectF;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLExt;
import android.opengl.EGLSurface;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.opengl.GLUtils;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.util.Log;
import android.view.Surface;

import java.io.FileDescriptor;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

/**
 * 带壳双屏录屏“停止后合成”器（code-20261223-29）。
 *
 * 输入：停止录屏后留下的主屏/副屏原始 screenrecord MP4（1920×1080、1280×960，30fps）。
 * 输出：1384×1704（code-35 低清流畅规格）、H.264、30fps、6Mbps 的带壳合成 MP4（写入 RecordingService 预先创建的 MediaStore PFD）。
 *
 * 管线（全部在后台线程）：
 *   主/副屏 MediaExtractor + MediaCodec 硬件解码 → 各自 SurfaceTexture(OES 纹理)
 *   → 与预生成的外壳模板（base + 黑框 + 玻璃反光层）在 EGL 里逐帧合成
 *   → MediaCodec H.264 编码（输入 Surface）→ MediaMuxer 直接写目标文件。
 *
 * 录屏期间只跑系统 screenrecord，不做任何逐帧抓屏/合成/编码，尽量不影响游戏帧率。
 */
final class DualScreenCompositor {

    private static final String TAG = "RPDLShot";

    static final int OUT_W = ShellRecorder.OUT_W;
    static final int OUT_H = ShellRecorder.OUT_H;
    static final int OUT_FPS = 30;
    static final int OUT_BITRATE = ShellRecorder.OUT_BITRATE;
    /** code-20261224-09：方案 A 单路 1920×2040 中，上方主屏 1920×1080，下方副屏 1280×960 居中。 */
    private static final float DUAL_MAIN_H = 1080f;
    private static final float DUAL_SUB_W = 1280f;
    private static final int EGL_RECORDABLE_ANDROID = 0x3142;
    private static final long NO_FRAME = Long.MIN_VALUE;
    /** code-20261224-12：本机硬件编码器（AVC/HEVC）短边上限 2160；高分辨率成片超限时旋转 90° 编码并写旋转信息。 */
    private static final int ENCODER_MAX_SHORT_SIDE = 2160;

    interface ProgressListener {
        void onProgress(int percent);
    }

    private static final class VideoStream {
        MediaExtractor extractor;
        MediaCodec decoder;
        SurfaceTextureHolder holder;
        Surface surface;
        long durationUs;
        boolean inputDone;
        boolean outputDone;
        boolean hasFrame;
        long lastPtsUs = -1;
        /** 该路帧间隔：主屏 30fps≈33.3ms，副屏（code-32 截帧编码）10fps=100ms。 */
        long frameIntervalUs = 33_333L;
        long trimUs = 0L;
        /** code-20261224-07：解码从裁剪点之前的关键帧开始，basePts 为关键帧 PTS，ptsShift 对齐到裁剪时间轴。 */
        boolean feedInit;
        long basePtsUs;
        long ptsShiftUs;
        final float[] texMatrix = new float[16];
        final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        int texId;
        int width;
        int height;
        final Object frameLock = new Object();
        boolean frameAvailable;
    }

    /** 简单包装，避免和 android.graphics.SurfaceTexture 的 import 混淆。 */
    private static final class SurfaceTextureHolder {
        android.graphics.SurfaceTexture st;

        SurfaceTextureHolder(int texId) {
            st = new android.graphics.SurfaceTexture(texId);
        }
    }

    private final Context ctx;
    private final int color;
    private final ParcelFileDescriptor mainPfd;
    private final ParcelFileDescriptor subPfd;
    private final ParcelFileDescriptor dualPfd;
    /** code-20261225-01：系统内录 PCM 文件（可选）；合成时编码为 AAC 音轨一并写入。 */
    private final ParcelFileDescriptor audioPfd;
    private final long audioTrimUs;
    private final boolean singleDual;
    private final FileDescriptor outFd;
    private final long subTrimUs;
    private final ProgressListener progressListener;
    /** code-20261224-11：成片输出规格（默认 1384×1704/6Mbps，可选高分辨率 2160×2660/16Mbps）。 */
    private final int outW;
    private final int outH;
    private final int outBitrate;
    /** code-20261224-12：编码器实际输入尺寸；竖屏高分辨率时旋转为横向编码。 */
    private final boolean rotateOutput;
    private final int encW;
    private final int encH;

    private FrameComposer.VideoTemplate template;
    private VideoStream main;
    private VideoStream sub;
    private VideoStream dual;

    private MediaCodec codec;
    private Surface inputSurface;
    private MediaMuxer muxer;
    private Handler mainHandler;
    private HandlerThread textureThread;
    private int trackIndex = -1;
    private int audioTrackIndex = -1;
    private AacTrackEncoder.Result encodedAudio;
    private boolean muxerStarted = false;
    private final MediaCodec.BufferInfo encInfo = new MediaCodec.BufferInfo();

    private EGLDisplay eglDisplay = EGL14.EGL_NO_DISPLAY;
    private EGLContext eglContext = EGL14.EGL_NO_CONTEXT;
    private EGLSurface eglSurface = EGL14.EGL_NO_SURFACE;
    private EGLSurface eglPbuffer = EGL14.EGL_NO_SURFACE;
    private EGLConfig eglConfig;

    private int texProgram;
    private int texPosLoc;
    private int texTexLoc;
    private int texUniformLoc;
    private int oesProgram;
    private int oesPosLoc;
    private int oesTexLoc;
    private int oesUniformLoc;
    private int oesMatrixLoc;
    private int baseTexId;
    private int glareTexId;
    /** code-20261224-13：「真实光源」关闭时模板不生成反光，上传/绘制阶段一并跳过。 */
    private boolean hasGlare;
    /** code-20261224-12：高分辨率旋转编码用的离屏画布（按 outW×outH 竖屏合成，再旋转输出到编码器）。 */
    private int fboId;
    private int fboTexId;
    private FloatBuffer fullQuad2d;
    private FloatBuffer fullQuadStandard;
    private FloatBuffer fullQuadRotated;

    DualScreenCompositor(Context ctx, int color, ParcelFileDescriptor mainPfd,
                         ParcelFileDescriptor subPfd, FileDescriptor outFd, long subTrimUs,
                         ProgressListener progressListener) {
        this(ctx, color, mainPfd, subPfd, outFd, subTrimUs, progressListener,
                OUT_W, OUT_H, OUT_BITRATE);
    }

    DualScreenCompositor(Context ctx, int color, ParcelFileDescriptor mainPfd,
                         ParcelFileDescriptor subPfd, FileDescriptor outFd, long subTrimUs,
                         ProgressListener progressListener,
                         int outW, int outH, int outBitrate) {
        this.ctx = ctx.getApplicationContext();
        this.color = color;
        this.mainPfd = mainPfd;
        this.subPfd = subPfd;
        this.dualPfd = null;
        this.audioPfd = null;
        this.audioTrimUs = 0L;
        this.singleDual = false;
        this.outFd = outFd;
        this.subTrimUs = Math.max(0L, subTrimUs);
        this.progressListener = progressListener;
        this.outW = outW;
        this.outH = outH;
        this.outBitrate = outBitrate;
        this.rotateOutput = outH > ENCODER_MAX_SHORT_SIDE;
        this.encW = rotateOutput ? outH : outW;
        this.encH = rotateOutput ? outW : outH;
    }

    /** code-20261224-09：方案 A 单路输入构造（1920×2040 双屏拼接流，内部裁出上下屏）。 */
    DualScreenCompositor(Context ctx, int color, ParcelFileDescriptor dualPfd,
                         FileDescriptor outFd, ProgressListener progressListener) {
        this(ctx, color, dualPfd, outFd, progressListener, OUT_W, OUT_H, OUT_BITRATE);
    }

    /** code-20261224-11：方案 A 单路输入 + 可配置成片规格。 */
    DualScreenCompositor(Context ctx, int color, ParcelFileDescriptor dualPfd,
                         FileDescriptor outFd, ProgressListener progressListener,
                         int outW, int outH, int outBitrate) {
        this(ctx, color, dualPfd, null, 0L, outFd, progressListener, outW, outH, outBitrate);
    }

    /** code-20261225-01：方案 A 单路输入 + 可选系统内录 PCM 音轨（audioTrimUs 为音频开头裁剪量）。 */
    DualScreenCompositor(Context ctx, int color, ParcelFileDescriptor dualPfd,
                         ParcelFileDescriptor audioPfd, long audioTrimUs,
                         FileDescriptor outFd, ProgressListener progressListener,
                         int outW, int outH, int outBitrate) {
        this.ctx = ctx.getApplicationContext();
        this.color = color;
        this.mainPfd = null;
        this.subPfd = null;
        this.dualPfd = dualPfd;
        this.audioPfd = audioPfd;
        this.audioTrimUs = Math.max(0L, audioTrimUs);
        this.singleDual = true;
        this.outFd = outFd;
        this.subTrimUs = 0L;
        this.progressListener = progressListener;
        this.outW = outW;
        this.outH = outH;
        this.outBitrate = outBitrate;
        this.rotateOutput = outH > ENCODER_MAX_SHORT_SIDE;
        this.encW = rotateOutput ? outH : outW;
        this.encH = rotateOutput ? outW : outH;
    }

    /** 执行完整合成；成功返回 true。异常由调用方捕获并提示失败。 */
    boolean compose() throws Exception {
        boolean ok = false;
        try {
            template = FrameComposer.createVideoTemplate(ctx, color, outW, outH);
            if (template == null) {
                throw new IOException("frame template unavailable");
            }
            // 先解码器再编码器：原画尺寸下硬件编码器占资源较多，先让两路解码器占用会话更稳
            setupEgl();
            setupGl();
            uploadTemplate();
            textureThread = new HandlerThread("rpdl-tex");
            textureThread.start();
            mainHandler = new Handler(textureThread.getLooper());
            if (singleDual) {
                dual = openStream(dualPfd.getFileDescriptor(), "dual");
            } else {
                main = openStream(mainPfd.getFileDescriptor(), "main");
                sub = openStream(subPfd.getFileDescriptor(), "sub");
                sub.trimUs = subTrimUs;
                // code-20261223-31：按分辨率校正上下屏角色。若系统/文件层面把两路原始流装反，
                // 以物理屏规格判定（主屏 16:9 1920×1080，副屏 4:3 1280×960），避免下屏画面被画进上屏框。
                if (isSubResolution(main) && isMainResolution(sub)) {
                    Log.w(TAG, "main/sub raw streams swapped, correcting by resolution");
                    VideoStream tmp = main;
                    main = sub;
                    sub = tmp;
                }
            }
            startEncoder();
            attachEncoderSurface();

            long durationUs = singleDual ? dual.durationUs
                    : (main.durationUs > 0 ? main.durationUs : Math.max(main.durationUs, sub.durationUs));
            if (durationUs <= 0) {
                // 个别封装未写 duration：退化为按视频轨时间戳推算的保守值
                durationUs = singleDual ? dual.durationUs : Math.max(main.durationUs, sub.durationUs);
                if (durationUs <= 0) throw new IOException("bad raw duration");
            }
            // code-20261225-01：先把内录 PCM 编成 AAC 采样列表（失败不影响纯视频成片）。
            if (audioPfd != null) {
                long audioT0 = SystemClock.elapsedRealtime();
                encodedAudio = AacTrackEncoder.encode(audioPfd, audioTrimUs, durationUs);
                Log.i(TAG, "audio track " + (encodedAudio == null ? "unavailable"
                        : ("ready samples=" + encodedAudio.samples.size()
                        + " pcmMs=" + (encodedAudio.pcmDurationUs / 1000)))
                        + " trimMs=" + (audioTrimUs / 1000)
                        + " costMs=" + (SystemClock.elapsedRealtime() - audioT0));
            }
            long totalFramesL = (durationUs + 1_000_000L / OUT_FPS - 1) / (1_000_000L / OUT_FPS);
            int totalFrames = (int) Math.max(1, Math.min(totalFramesL, 20_000));
            long frameIntervalUs = 1_000_000L / OUT_FPS;
            if (singleDual) {
                Log.i(TAG, "compositing plan-A single " + dual.width + "x" + dual.height
                        + " -> display " + outW + "x" + outH
                        + ", encode " + encW + "x" + encH + (rotateOutput ? " rot=90" : " rot=0")
                        + ", frames=" + totalFrames
                        + ", raw dur=" + (durationUs / 1000) + "ms");
            } else {
                Log.i(TAG, "compositing " + totalFrames + " frames, raw dur="
                        + (durationUs / 1000) + "ms, main=" + (main.durationUs / 1000)
                        + "ms sub=" + (sub.durationUs / 1000) + "ms");
            }

            long startMs = SystemClock.elapsedRealtime();
            int lastReported = -1;
            for (int i = 0; i < totalFrames; i++) {
                long targetUs = (long) i * frameIntervalUs;
                if (singleDual) {
                    advanceTo(dual, targetUs);
                    drawFrameDualMirror(targetUs * 1000L);
                } else {
                    advanceTo(main, targetUs);
                    advanceTo(sub, targetUs);
                    drawFrame(targetUs * 1000L);
                }
                int pct = (int) ((i + 1) * 100L / totalFrames);
                if (pct != lastReported) {
                    lastReported = pct;
                    if (progressListener != null) progressListener.onProgress(pct);
                }
            }
            boolean finished = finishEncoder();
            Log.i(TAG, "composite done ok=" + finished + " frames=" + totalFrames
                    + " cost=" + (SystemClock.elapsedRealtime() - startMs) + "ms");
            ok = finished;
        } finally {
            releaseAll();
        }
        return ok;
    }

    // ---------------- 编码器 / EGL / GL ----------------

    private void startEncoder() throws Exception {
        MediaFormat format = MediaFormat.createVideoFormat(
                MediaFormat.MIMETYPE_VIDEO_AVC, encW, encH);
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        format.setInteger(MediaFormat.KEY_BIT_RATE, outBitrate);
        format.setInteger(MediaFormat.KEY_FRAME_RATE, OUT_FPS);
        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
        codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        inputSurface = codec.createInputSurface();
        codec.start();
        muxer = new MediaMuxer(outFd, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
        // code-20261224-12：编码器短边上限 2160，高分辨率 2160×2660 旋转为 2660×2160 编码，
        // 写入 90° 旋转信息，播放时自动还原为竖屏 2160×2660。
        if (rotateOutput) {
            muxer.setOrientationHint(90);
        }
    }

    /** 先建立离屏 pbuffer GL 上下文（供解码器纹理与模板上传），编码器就绪后再切到其输入 Surface。 */
    private void setupEgl() throws Exception {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        if (eglDisplay == EGL14.EGL_NO_DISPLAY) throw new IOException("eglGetDisplay failed");
        int[] version = new int[2];
        if (!EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) {
            eglDisplay = EGL14.EGL_NO_DISPLAY;
            throw new IOException("eglInitialize failed");
        }
        int[] attribs = {
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT | EGL14.EGL_PBUFFER_BIT,
                EGL_RECORDABLE_ANDROID, 1,
                EGL14.EGL_NONE
        };
        EGLConfig[] configs = new EGLConfig[1];
        int[] numConfigs = new int[1];
        if (!EGL14.eglChooseConfig(eglDisplay, attribs, 0, configs, 0, 1, numConfigs, 0)
                || numConfigs[0] <= 0) {
            throw new IOException("eglChooseConfig failed");
        }
        eglConfig = configs[0];
        int[] ctxAttribs = {EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE};
        eglContext = EGL14.eglCreateContext(eglDisplay, eglConfig, EGL14.EGL_NO_CONTEXT,
                ctxAttribs, 0);
        if (eglContext == EGL14.EGL_NO_CONTEXT) throw new IOException("eglCreateContext failed");
        int[] pbAttribs = {
                EGL14.EGL_WIDTH, 1,
                EGL14.EGL_HEIGHT, 1,
                EGL14.EGL_NONE
        };
        eglPbuffer = EGL14.eglCreatePbufferSurface(eglDisplay, eglConfig, pbAttribs, 0);
        if (eglPbuffer == EGL14.EGL_NO_SURFACE) throw new IOException("eglCreatePbufferSurface failed");
        if (!EGL14.eglMakeCurrent(eglDisplay, eglPbuffer, eglPbuffer, eglContext)) {
            throw new IOException("eglMakeCurrent(pbuffer) failed");
        }
    }

    private void attachEncoderSurface() throws IOException {
        if (eglDisplay == EGL14.EGL_NO_DISPLAY || eglContext == EGL14.EGL_NO_CONTEXT) {
            throw new IOException("egl not initialized");
        }
        if (inputSurface == null) throw new IOException("encoder surface missing");
        int[] surfaceAttribs = {EGL14.EGL_NONE};
        eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, eglConfig, inputSurface,
                surfaceAttribs, 0);
        if (eglSurface == EGL14.EGL_NO_SURFACE) throw new IOException("eglCreateWindowSurface failed");
        if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) {
            throw new IOException("eglMakeCurrent(encoder) failed");
        }
        if (eglPbuffer != EGL14.EGL_NO_SURFACE) {
            EGL14.eglDestroySurface(eglDisplay, eglPbuffer);
            eglPbuffer = EGL14.EGL_NO_SURFACE;
        }
    }

    private void setupGl() throws IOException {
        // 普通 2D 纹理（Bitmap 上传）：Bitmap 第 0 行在 v=0，屏幕上方映射到 v=0
        String vs2d = "attribute vec4 aPos;\n"
                + "attribute vec2 aTex;\n"
                + "varying vec2 vTex;\n"
                + "void main() {\n"
                + "  gl_Position = aPos;\n"
                + "  vTex = aTex;\n"
                + "}\n";
        String fs2d = "precision mediump float;\n"
                + "varying vec2 vTex;\n"
                + "uniform sampler2D sTex;\n"
                + "void main() {\n"
                + "  gl_FragColor = texture2D(sTex, vTex);\n"
                + "}\n";
        texProgram = linkProgram(vs2d, fs2d);
        texPosLoc = GLES20.glGetAttribLocation(texProgram, "aPos");
        texTexLoc = GLES20.glGetAttribLocation(texProgram, "aTex");
        texUniformLoc = GLES20.glGetUniformLocation(texProgram, "sTex");

        // 解码视频帧：SurfaceTexture 外部纹理，经 uTexMatrix 完成裁剪/翻转
        String vsOes = "attribute vec4 aPos;\n"
                + "attribute vec2 aTex;\n"
                + "uniform mat4 uTexMatrix;\n"
                + "varying vec2 vTex;\n"
                + "void main() {\n"
                + "  gl_Position = aPos;\n"
                + "  vTex = (uTexMatrix * vec4(aTex, 0.0, 1.0)).xy;\n"
                + "}\n";
        String fsOes = "#extension GL_OES_EGL_image_external : require\n"
                + "precision mediump float;\n"
                + "varying vec2 vTex;\n"
                + "uniform samplerExternalOES sTex;\n"
                + "void main() {\n"
                + "  gl_FragColor = texture2D(sTex, vTex);\n"
                + "}\n";
        oesProgram = linkProgram(vsOes, fsOes);
        oesPosLoc = GLES20.glGetAttribLocation(oesProgram, "aPos");
        oesTexLoc = GLES20.glGetAttribLocation(oesProgram, "aTex");
        oesUniformLoc = GLES20.glGetUniformLocation(oesProgram, "sTex");
        oesMatrixLoc = GLES20.glGetUniformLocation(oesProgram, "uTexMatrix");

        fullQuad2d = makeFloatBuffer(new float[]{
                -1f, -1f, 0f, 1f,
                1f, -1f, 1f, 1f,
                -1f, 1f, 0f, 0f,
                1f, 1f, 1f, 0f
        });
        // SurfaceTexture 标准坐标：左下 (0,0) → 右上 (1,1)，由 uTexMatrix 处理方向
        fullQuadStandard = makeFloatBuffer(new float[]{
                -1f, -1f, 0f, 0f,
                1f, -1f, 1f, 0f,
                -1f, 1f, 0f, 1f,
                1f, 1f, 1f, 1f
        });

        int[] textures = new int[2];
        GLES20.glGenTextures(2, textures, 0);
        baseTexId = textures[0];
        glareTexId = textures[1];

        if (rotateOutput) {
            // 编码器只能接收 2660×2160 横向画面；先在离屏 FBO 按 2160×2660 竖屏合成，
            // 再整幅逆时针旋转 90° 输出到编码器，配合 muxer 的 90° 旋转信息还原为竖屏。
            fullQuadRotated = makeFloatBuffer(new float[]{
                    -1f, -1f, 0f, 1f,
                    1f, -1f, 0f, 0f,
                    -1f, 1f, 1f, 1f,
                    1f, 1f, 1f, 0f
            });
            int[] fboTex = new int[1];
            GLES20.glGenTextures(1, fboTex, 0);
            fboTexId = fboTex[0];
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, fboTexId);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA,
                    outW, outH, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null);
            int[] fbo = new int[1];
            GLES20.glGenFramebuffers(1, fbo, 0);
            fboId = fbo[0];
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboId);
            GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER,
                    GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, fboTexId, 0);
            int status = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER);
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
            if (status != GLES20.GL_FRAMEBUFFER_COMPLETE) {
                throw new IOException("fbo incomplete: 0x" + Integer.toHexString(status));
            }
        }
    }

    private void uploadTemplate() {
        uploadBitmapTexture(baseTexId, template.base);
        hasGlare = template.glare != null;
        if (hasGlare) {
            uploadBitmapTexture(glareTexId, template.glare);
        }
        // 位图已上传到 GL 纹理，可立即回收释放内存
        template.recycle();
    }

    private void uploadBitmapTexture(int texId, Bitmap bitmap) {
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0);
    }

    private static boolean isMainResolution(VideoStream s) {
        int longSide = Math.max(s.width, s.height);
        int shortSide = Math.min(s.width, s.height);
        return longSide >= 1600 && longSide > shortSide;
    }

    private static boolean isSubResolution(VideoStream s) {
        int longSide = Math.max(s.width, s.height);
        int shortSide = Math.min(s.width, s.height);
        return longSide < 1600 && longSide > shortSide;
    }

    private VideoStream openStream(FileDescriptor fd, String name) throws IOException {
        VideoStream s = new VideoStream();
        s.extractor = new MediaExtractor();
        s.extractor.setDataSource(fd);
        int track = -1;
        MediaFormat format = null;
        for (int i = 0; i < s.extractor.getTrackCount(); i++) {
            MediaFormat f = s.extractor.getTrackFormat(i);
            String mime = f.getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith("video/")) {
                track = i;
                format = f;
                break;
            }
        }
        if (track < 0 || format == null) {
            throw new IOException("no video track in " + name);
        }
        s.extractor.selectTrack(track);
        if (format.containsKey(MediaFormat.KEY_DURATION)) {
            s.durationUs = format.getLong(MediaFormat.KEY_DURATION);
        }
        int w = format.getInteger(MediaFormat.KEY_WIDTH);
        int h = format.getInteger(MediaFormat.KEY_HEIGHT);
        s.width = w;
        s.height = h;
        // code-20261223-36：副屏截帧序列提高帧率后，sub.mp4 与主屏同为 30fps 时间轴，
        // 两路都按 33.3ms 容差推进，避免沿用旧的 100ms 副屏容差造成下屏跳帧。
        s.frameIntervalUs = 33_333L;

        int[] tex = new int[1];
        GLES20.glGenTextures(1, tex, 0);
        s.texId = tex[0];
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, s.texId);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);

        s.holder = new SurfaceTextureHolder(s.texId);
        s.holder.st.setDefaultBufferSize(w, h);
        s.holder.st.setOnFrameAvailableListener(st -> {
            synchronized (s.frameLock) {
                s.frameAvailable = true;
                s.frameLock.notifyAll();
            }
        }, mainHandler);
        s.surface = new Surface(s.holder.st);

        s.decoder = startDecoder(format, s.surface, name);
        Log.i(TAG, "decoder " + name + " " + w + "x" + h + " dur=" + (s.durationUs / 1000) + "ms");
        return s;
    }

    /**
     * code-20261223-34：主屏 1920×1080 的 screenrecord 流直接拿 extractor 的完整 MediaFormat
     * 去 configure 时，本机 QC2/V4L2 硬解会报 "Failed to set updated param coded.size"（err -22）
     * 并在 start 失败；改用只包含 mime/宽高/csd 的精简 MediaFormat 再尝试硬解，最后才回退软件解码。
     */
    private MediaFormat buildMinimalDecoderFormat(MediaFormat src) {
        MediaFormat f = new MediaFormat();
        f.setString(MediaFormat.KEY_MIME, src.getString(MediaFormat.KEY_MIME));
        f.setInteger(MediaFormat.KEY_WIDTH, src.getInteger(MediaFormat.KEY_WIDTH));
        f.setInteger(MediaFormat.KEY_HEIGHT, src.getInteger(MediaFormat.KEY_HEIGHT));
        ByteBuffer csd0 = src.getByteBuffer("csd-0");
        if (csd0 != null) f.setByteBuffer("csd-0", csd0.duplicate());
        ByteBuffer csd1 = src.getByteBuffer("csd-1");
        if (csd1 != null) f.setByteBuffer("csd-1", csd1.duplicate());
        return f;
    }

    private MediaCodec tryStartDecoder(String codecName, MediaFormat fmt, Surface surface) {
        MediaCodec dec = null;
        try {
            dec = codecName == null ? MediaCodec.createDecoderByType(
                    fmt.getString(MediaFormat.KEY_MIME)) : MediaCodec.createByCodecName(codecName);
            dec.configure(fmt, surface, null, 0);
            dec.start();
            return dec;
        } catch (Exception e) {
            Log.e(TAG, "decoder " + (codecName == null ? "default" : codecName)
                    + " failed: " + e.getClass().getSimpleName() + ": " + e.getMessage());
            if (dec != null) {
                try { dec.release(); } catch (Throwable ignored) {}
            }
            return null;
        }
    }

    private MediaCodec startDecoder(MediaFormat format, Surface surface, String name) throws IOException {
        String mime = format.getString(MediaFormat.KEY_MIME);

        // 尝试 1：精简 MediaFormat（去掉 frame-rate/frame-count/duration/color-* 等元数据）硬解
        MediaFormat minimal = buildMinimalDecoderFormat(format);
        MediaCodec hw = tryStartDecoder(null, minimal, surface);
        if (hw != null) {
            Log.i(TAG, "硬解就绪(" + name + "), minimal fmt");
            return hw;
        }
        // 尝试 2：精简 MediaFormat 显式指定 color-format = Surface 再试一次
        MediaFormat minimalSurface = new MediaFormat(minimal);
        minimalSurface.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        hw = tryStartDecoder(null, minimalSurface, surface);
        if (hw != null) {
            Log.i(TAG, "硬解就绪(" + name + "), minimal+surface fmt");
            return hw;
        }
        // 尝试 3：原始完整 MediaFormat（保留兼容性）
        MediaFormat original = new MediaFormat(format);
        original.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        hw = tryStartDecoder(null, original, surface);
        if (hw != null) {
            Log.i(TAG, "硬解就绪(" + name + "), original fmt");
            return hw;
        }

        // 尝试 4：软件解码器兜底（保证能合成）
        String[] sw = {"c2.android.avc.decoder", "OMX.google.h264.decoder"};
        for (String codecName : sw) {
            MediaFormat f3 = new MediaFormat(format);
            f3.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            MediaCodec dec = tryStartDecoder(codecName, f3, surface);
            if (dec != null) {
                Log.e(TAG, "软件解码就绪(" + name + "): " + codecName);
                return dec;
            }
        }
        throw new IOException("decoder start failed for " + name + " (" + mime + ")");
    }

    /** 取下一帧并更新 OES 纹理；返回该帧 PTS(us)，无帧/结束返回 NO_FRAME。 */
    private long decodeNext(VideoStream s) throws IOException {
        if (s.outputDone) return NO_FRAME;
        long deadline = SystemClock.uptimeMillis() + 120;
        while (SystemClock.uptimeMillis() <= deadline) {
            feedInput(s);
            int out = s.decoder.dequeueOutputBuffer(s.info, 4000);
            if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                continue;
            }
            if (out == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (s.outputDone) return NO_FRAME;
                continue;
            }
            if (out < 0) continue;
            boolean eos = (s.info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
            boolean render = s.info.size > 0;
            long ptsUs = s.info.presentationTimeUs;
            long timelinePtsUs = ptsUs + s.ptsShiftUs;
            if (render) {
                synchronized (s.frameLock) {
                    s.frameAvailable = false;
                }
            }
            s.decoder.releaseOutputBuffer(out, render);
            if (eos) s.outputDone = true;
            if (render) {
                // code-20261223-31：等 SurfaceTexture 真正收到该解码帧后再 latch，避免读到旧帧/错帧。
                synchronized (s.frameLock) {
                    long waitUntil = SystemClock.uptimeMillis() + 80;
                    while (!s.frameAvailable) {
                        long remain = waitUntil - SystemClock.uptimeMillis();
                        if (remain <= 0) break;
                        try {
                            s.frameLock.wait(remain);
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            break;
                        }
                    }
                }
                try {
                    s.holder.st.updateTexImage();
                    s.holder.st.getTransformMatrix(s.texMatrix);
                } catch (Throwable t) {
                    Log.w(TAG, "updateTexImage failed, pts=" + ptsUs, t);
                    return NO_FRAME;
                }
                s.lastPtsUs = timelinePtsUs;
                s.hasFrame = true;
                return timelinePtsUs;
            }
            if (eos) return NO_FRAME;
        }
        return NO_FRAME;
    }

    private void feedInput(VideoStream s) {
        if (s.inputDone) return;
        try {
            int idx = s.decoder.dequeueInputBuffer(0);
            if (idx < 0) return;
            ByteBuffer buf = s.decoder.getInputBuffer(idx);
            if (buf == null) return;
            if (!s.feedInit) {
                s.feedInit = true;
                if (s.trimUs > 0) {
                    // code-20261224-07：不能直接丢掉裁剪点之前的帧，否则关键帧被跳过，解码器要等到下一个
                    // 关键帧（约 1s）才出帧，成片开头下屏就是黑的。改为定位到裁剪点之前最近的关键帧，
                    // 把该关键帧及后续帧都送入解码器，再用负的 ptsShift 把展示时间对齐到 trimUs。
                    s.extractor.seekTo(s.trimUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                    long keyPtsUs = s.extractor.getSampleTime();
                    if (keyPtsUs >= 0) {
                        s.basePtsUs = keyPtsUs;
                        s.ptsShiftUs = keyPtsUs - s.trimUs;
                    }
                }
            }
            while (true) {
                int size = s.extractor.readSampleData(buf, 0);
                if (size < 0) {
                    s.decoder.queueInputBuffer(idx, 0, 0, 0,
                            MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                    s.inputDone = true;
                    return;
                }
                long pts = s.extractor.getSampleTime();
                s.extractor.advance();
                // 送入解码器的 PTS 以关键帧为 0 起算（非负），展示时间轴由 decodeNext 加 ptsShiftUs 还原
                // 为 pts - trimUs；裁剪点之前的预卷帧会得到负时间轴，由 advanceTo 在目标 0 前丢弃。
                long relPts = Math.max(0L, pts - s.basePtsUs);
                s.decoder.queueInputBuffer(idx, 0, size, relPts, 0);
                return;
            }
        } catch (Throwable t) {
            Log.w(TAG, "feedInput failed", t);
            s.inputDone = true;
        }
    }

    /** 把该流推进到 targetUs 附近（code-36 起主屏与副屏均为 30fps 时间轴，按 33.3ms 帧间隔切换）。 */
    private void advanceTo(VideoStream s, long targetUs) throws IOException {
        if (!s.hasFrame && !s.outputDone) {
            long p = decodeNext(s);
            if (p == NO_FRAME && s.outputDone) return;
        }
        int guard = 0;
        long tolUs = s.frameIntervalUs * 9 / 10;
        while (!s.outputDone && s.hasFrame
                && s.lastPtsUs + tolUs < targetUs
                && guard++ < 300) {
            long p = decodeNext(s);
            if (p == NO_FRAME) {
                if (s.outputDone) break;
                if (guard < 3) continue;
                break;
            }
        }
    }

    private void drawFrame(long ptsNs) throws IOException {
        drawFrameCommon(ptsNs, false);
    }

    private void drawFrameDualMirror(long ptsNs) throws IOException {
        drawFrameCommon(ptsNs, true);
    }

    private void drawFrameCommon(long ptsNs, boolean dualMirror) throws IOException {
        if (rotateOutput) {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboId);
            GLES20.glViewport(0, 0, outW, outH);
            GLES20.glClearColor(0f, 0f, 0f, 1f);
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
            drawScene(dualMirror);

            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
            GLES20.glViewport(0, 0, encW, encH);
            GLES20.glClearColor(0f, 0f, 0f, 1f);
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
            GLES20.glDisable(GLES20.GL_BLEND);
            draw2d(fboTexId, fullQuadRotated);
        } else {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
            GLES20.glViewport(0, 0, outW, outH);
            GLES20.glClearColor(0f, 0f, 0f, 1f);
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
            drawScene(dualMirror);
        }

        EGLExt.eglPresentationTimeANDROID(eglDisplay, eglSurface, ptsNs);
        if (!EGL14.eglSwapBuffers(eglDisplay, eglSurface)) {
            throw new RuntimeException("eglSwapBuffers failed: 0x"
                    + Integer.toHexString(EGL14.eglGetError()));
        }
        drainEncoder(false);
    }

    private void drawScene(boolean dualMirror) {
        GLES20.glDisable(GLES20.GL_BLEND);
        draw2d(baseTexId, fullQuad2d);
        if (dualMirror) {
            if (dual != null && dual.hasFrame) {
                float vh = dual.height;
                float vw = dual.width;
                // 1920×2040 拼接：顶部 1920×1080 为主屏；底部 1280×960 居中（左右各 320 黑边）。
                float midV = 1f - (DUAL_MAIN_H / vh);
                float subLeftU = (vw - DUAL_SUB_W) * 0.5f / vw;
                drawOesCropped(dual, template.mainBox, 0f, midV, 1f, 1f);
                drawOesCropped(dual, template.subBox, subLeftU, 0f, 1f - subLeftU, midV);
            }
        } else {
            if (main != null && main.hasFrame) {
                drawOes(main, template.mainBox);
            }
            if (sub != null && sub.hasFrame) {
                drawOes(sub, template.subBox);
            }
        }

        if (hasGlare) {
            GLES20.glEnable(GLES20.GL_BLEND);
            GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA);
            draw2d(glareTexId, fullQuad2d);
            GLES20.glDisable(GLES20.GL_BLEND);
        }
    }

    private void draw2d(int texId, FloatBuffer quad) {
        GLES20.glUseProgram(texProgram);
        GLES20.glUniform1i(texUniformLoc, 0);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId);
        quad.position(0);
        GLES20.glEnableVertexAttribArray(texPosLoc);
        GLES20.glVertexAttribPointer(texPosLoc, 2, GLES20.GL_FLOAT, false, 16, quad);
        quad.position(2);
        GLES20.glEnableVertexAttribArray(texTexLoc);
        GLES20.glVertexAttribPointer(texTexLoc, 2, GLES20.GL_FLOAT, false, 16, quad);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        GLES20.glDisableVertexAttribArray(texPosLoc);
        GLES20.glDisableVertexAttribArray(texTexLoc);
        quad.position(0);
    }

    private void drawOes(VideoStream s, RectF box) {
        drawOesCropped(s, box, 0f, 0f, 1f, 1f);
    }

    /** 按逻辑纹理坐标子区域（u0,v0 左下 → u1,v1 右上）把 OES 帧绘制到模板屏框。 */
    private void drawOesCropped(VideoStream s, RectF box,
                                float u0, float v0, float u1, float v1) {
        float x0 = box.left / outW * 2f - 1f;
        float x1 = box.right / outW * 2f - 1f;
        float yTop = 1f - box.top / outH * 2f;
        float yBottom = 1f - box.bottom / outH * 2f;
        FloatBuffer quad = makeFloatBuffer(new float[]{
                x0, yBottom, u0, v0,
                x1, yBottom, u1, v0,
                x0, yTop, u0, v1,
                x1, yTop, u1, v1
        });
        GLES20.glUseProgram(oesProgram);
        GLES20.glUniform1i(oesUniformLoc, 0);
        GLES20.glUniformMatrix4fv(oesMatrixLoc, 1, false, s.texMatrix, 0);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, s.texId);
        quad.position(0);
        GLES20.glEnableVertexAttribArray(oesPosLoc);
        GLES20.glVertexAttribPointer(oesPosLoc, 2, GLES20.GL_FLOAT, false, 16, quad);
        quad.position(2);
        GLES20.glEnableVertexAttribArray(oesTexLoc);
        GLES20.glVertexAttribPointer(oesTexLoc, 2, GLES20.GL_FLOAT, false, 16, quad);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        GLES20.glDisableVertexAttribArray(oesPosLoc);
        GLES20.glDisableVertexAttribArray(oesTexLoc);
        quad.position(0);
    }

    private int linkProgram(String vs, String fs) throws IOException {
        int vsh = compileShader(GLES20.GL_VERTEX_SHADER, vs);
        int fsh = compileShader(GLES20.GL_FRAGMENT_SHADER, fs);
        int program = GLES20.glCreateProgram();
        GLES20.glAttachShader(program, vsh);
        GLES20.glAttachShader(program, fsh);
        GLES20.glLinkProgram(program);
        int[] status = new int[1];
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, status, 0);
        GLES20.glDeleteShader(vsh);
        GLES20.glDeleteShader(fsh);
        if (status[0] == 0) {
            String log = GLES20.glGetProgramInfoLog(program);
            GLES20.glDeleteProgram(program);
            throw new IOException("program link failed: " + log);
        }
        return program;
    }

    private int compileShader(int type, String src) throws IOException {
        int shader = GLES20.glCreateShader(type);
        if (shader == 0) throw new IOException("glCreateShader failed, type=" + type);
        GLES20.glShaderSource(shader, src);
        GLES20.glCompileShader(shader);
        int[] compiled = new int[1];
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, compiled, 0);
        if (compiled[0] == 0) {
            String log = GLES20.glGetShaderInfoLog(shader);
            GLES20.glDeleteShader(shader);
            throw new IOException("shader compile failed: " + log);
        }
        return shader;
    }

    private static FloatBuffer makeFloatBuffer(float[] data) {
        FloatBuffer fb = ByteBuffer.allocateDirect(data.length * 4)
                .order(ByteOrder.nativeOrder()).asFloatBuffer();
        fb.put(data);
        fb.position(0);
        return fb;
    }

    private void drainEncoder(boolean endOfStream) {
        long deadline = SystemClock.uptimeMillis() + (endOfStream ? 8000 : 0);
        while (true) {
            int outIdx = codec.dequeueOutputBuffer(encInfo, endOfStream ? 10000 : 0);
            if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!endOfStream) return;
                if (SystemClock.uptimeMillis() > deadline) {
                    Log.w(TAG, "encoder drain timeout");
                    return;
                }
                continue;
            }
            if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                if (muxerStarted) throw new IllegalStateException("output format changed twice");
                MediaFormat newFormat = codec.getOutputFormat();
                trackIndex = muxer.addTrack(newFormat);
                int aIdx = -1;
                if (encodedAudio != null && !encodedAudio.isEmpty()) {
                    try {
                        aIdx = muxer.addTrack(encodedAudio.format);
                    } catch (Throwable t) {
                        Log.e(TAG, "add audio track failed, fallback video-only", t);
                        aIdx = -1;
                    }
                }
                muxer.start();
                muxerStarted = true;
                if (aIdx >= 0) {
                    audioTrackIndex = aIdx;
                    MediaCodec.BufferInfo ai = new MediaCodec.BufferInfo();
                    for (AacTrackEncoder.Sample sample : encodedAudio.samples) {
                        ai.set(0, sample.data.length, sample.ptsUs, 0);
                        muxer.writeSampleData(aIdx, ByteBuffer.wrap(sample.data), ai);
                    }
                    Log.i(TAG, "audio muxed samples=" + encodedAudio.samples.size()
                            + " track=" + aIdx);
                }
                continue;
            }
            if (outIdx >= 0) {
                ByteBuffer encoded = codec.getOutputBuffer(outIdx);
                if (encoded != null && encInfo.size > 0 && muxerStarted) {
                    encoded.position(encInfo.offset);
                    encoded.limit(encInfo.offset + encInfo.size);
                    muxer.writeSampleData(trackIndex, encoded, encInfo);
                }
                codec.releaseOutputBuffer(outIdx, false);
                if ((encInfo.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                    return;
                }
            }
        }
    }

    private boolean finishEncoder() {
        boolean ok = false;
        try {
            if (codec != null) {
                try {
                    codec.signalEndOfInputStream();
                } catch (Throwable t) {
                    Log.w(TAG, "signalEndOfInputStream failed", t);
                }
                drainEncoder(true);
            }
            if (muxer != null && muxerStarted) {
                muxer.stop();
                ok = true;
            }
        } catch (Throwable t) {
            Log.e(TAG, "finishEncoder failed", t);
        }
        return ok;
    }

    private void releaseAll() {
        try {
            if (main != null) releaseStream(main);
            if (sub != null) releaseStream(sub);
            if (dual != null) releaseStream(dual);
        } catch (Throwable ignored) {
        }
        try {
            if (textureThread != null) {
                textureThread.quitSafely();
                textureThread = null;
            }
            mainHandler = null;
        } catch (Throwable ignored) {
        }
        try {
            if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                try {
                    if (fboId != 0) GLES20.glDeleteFramebuffers(1, new int[]{fboId}, 0);
                    if (fboTexId != 0) GLES20.glDeleteTextures(1, new int[]{fboTexId}, 0);
                } catch (Throwable ignored) {
                }
                EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE,
                        EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
                if (eglSurface != EGL14.EGL_NO_SURFACE) {
                    EGL14.eglDestroySurface(eglDisplay, eglSurface);
                }
                if (eglPbuffer != EGL14.EGL_NO_SURFACE) {
                    EGL14.eglDestroySurface(eglDisplay, eglPbuffer);
                }
                if (eglContext != EGL14.EGL_NO_CONTEXT) {
                    EGL14.eglDestroyContext(eglDisplay, eglContext);
                }
                EGL14.eglTerminate(eglDisplay);
            }
        } catch (Throwable ignored) {
        }
        eglSurface = EGL14.EGL_NO_SURFACE;
        eglPbuffer = EGL14.EGL_NO_SURFACE;
        eglConfig = null;
        eglContext = EGL14.EGL_NO_CONTEXT;
        eglDisplay = EGL14.EGL_NO_DISPLAY;
        fboId = 0;
        fboTexId = 0;
        fullQuadRotated = null;
        try {
            if (texProgram != 0) GLES20.glDeleteProgram(texProgram);
            if (oesProgram != 0) GLES20.glDeleteProgram(oesProgram);
        } catch (Throwable ignored) {
        }
        texProgram = 0;
        oesProgram = 0;
        try {
            encodedAudio = null;
            audioTrackIndex = -1;
            if (muxer != null) {
                try {
                    muxer.release();
                } catch (Throwable ignored) {
                }
                muxer = null;
            }
        } catch (Throwable ignored) {
        }
        try {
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
        } catch (Throwable ignored) {
        }
        try {
            if (inputSurface != null) {
                inputSurface.release();
                inputSurface = null;
            }
        } catch (Throwable ignored) {
        }
        try {
            if (template != null) template.recycle();
        } catch (Throwable ignored) {
        }
        template = null;
    }

    private void releaseStream(VideoStream s) {
        try {
            if (s.decoder != null) {
                try {
                    s.decoder.stop();
                } catch (Throwable ignored) {
                }
                s.decoder.release();
            }
        } catch (Throwable ignored) {
        }
        try {
            if (s.surface != null) s.surface.release();
        } catch (Throwable ignored) {
        }
        try {
            if (s.holder != null) s.holder.st.release();
        } catch (Throwable ignored) {
        }
        try {
            if (s.extractor != null) s.extractor.release();
        } catch (Throwable ignored) {
        }
    }
}
