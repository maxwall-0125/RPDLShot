package io.github.maxwall.rpdlshot;

import android.graphics.Bitmap;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLExt;
import android.opengl.EGLSurface;
import android.opengl.GLES20;
import android.opengl.GLUtils;
import android.os.SystemClock;
import android.util.Log;
import android.view.Surface;

import java.io.FileDescriptor;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

/**
 * 带壳录屏视频编码器（code-20261223-28 第一版）。
 *
 * 将 App 层逐帧合成好的 RGB Bitmap 上传为 GL 纹理，绘制到 MediaCodec 的输入 Surface，
 * 由硬件 H.264 编码后通过 MediaMuxer 直接写入 MediaStore 提供的文件描述符（MP4，无音轨）。
 * 使用 EGL + Surface 输入，避免 CPU 侧 YUV 转换，在掌机上帧率更稳。
 */
final class VideoEncoder {

    private static final String TAG = "RPDLShot";
    private static final int EGL_RECORDABLE_ANDROID = 0x3142;

    private final int width;
    private final int height;
    private final int fps;
    private final int bitrate;
    private final FileDescriptor outputFd;

    private MediaCodec codec;
    private Surface inputSurface;
    private MediaMuxer muxer;
    private int trackIndex = -1;
    private boolean muxerStarted = false;
    private boolean texAllocated = false;
    private boolean released = false;

    private EGLDisplay eglDisplay = EGL14.EGL_NO_DISPLAY;
    private EGLContext eglContext = EGL14.EGL_NO_CONTEXT;
    private EGLSurface eglSurface = EGL14.EGL_NO_SURFACE;
    private int program;
    private int aPosLoc;
    private int aTexLoc;
    private int uTexLoc;
    private int texId;
    private FloatBuffer vertexBuf;

    private final MediaCodec.BufferInfo bufferInfo = new MediaCodec.BufferInfo();

    VideoEncoder(int width, int height, int fps, int bitrate, FileDescriptor outputFd) {
        this.width = width;
        this.height = height;
        this.fps = fps;
        this.bitrate = bitrate;
        this.outputFd = outputFd;
    }

    /** 初始化编码器、MediaMuxer 与 EGL/GL 环境；失败时抛出异常由调用方清理。 */
    void start() throws Exception {
        MediaFormat format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height);
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        format.setInteger(MediaFormat.KEY_BIT_RATE, bitrate);
        format.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);

        codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        inputSurface = codec.createInputSurface();
        codec.start();

        muxer = new MediaMuxer(outputFd, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
        setupEgl();
        setupGl();
    }

    /** 写入一帧：presentationTimeNs 为从录制起点开始的实际时间戳（纳秒，单调递增）。 */
    void encodeFrame(Bitmap frame, long presentationTimeNs) throws Exception {
        if (codec == null || frame == null) return;
        if (frame.getWidth() != width || frame.getHeight() != height) {
            throw new IllegalArgumentException("frame size mismatch: "
                    + frame.getWidth() + "x" + frame.getHeight());
        }
        GLES20.glViewport(0, 0, width, height);
        GLES20.glClearColor(0f, 0f, 0f, 1f);
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
        GLES20.glUseProgram(program);

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId);
        if (!texAllocated) {
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, frame, 0);
            texAllocated = true;
        } else {
            GLUtils.texSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, frame);
        }
        GLES20.glUniform1i(uTexLoc, 0);

        vertexBuf.position(0);
        GLES20.glEnableVertexAttribArray(aPosLoc);
        GLES20.glVertexAttribPointer(aPosLoc, 2, GLES20.GL_FLOAT, false, 16, vertexBuf);
        vertexBuf.position(2);
        GLES20.glEnableVertexAttribArray(aTexLoc);
        GLES20.glVertexAttribPointer(aTexLoc, 2, GLES20.GL_FLOAT, false, 16, vertexBuf);
        vertexBuf.position(0);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        GLES20.glDisableVertexAttribArray(aPosLoc);
        GLES20.glDisableVertexAttribArray(aTexLoc);

        EGLExt.eglPresentationTimeANDROID(eglDisplay, eglSurface, presentationTimeNs);
        if (!EGL14.eglSwapBuffers(eglDisplay, eglSurface)) {
            throw new RuntimeException("eglSwapBuffers failed: 0x"
                    + Integer.toHexString(EGL14.eglGetError()));
        }
        drainEncoder(false);
    }

    /**
     * 结束编码并保存 MP4。返回 true 表示 Muxer 成功收尾、文件完整可用。
     * 调用后不再使用本对象。
     */
    boolean finish() {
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
            Log.e(TAG, "encoder finish failed", t);
        } finally {
            releaseAll();
        }
        return ok;
    }

    /** 异常中止时释放资源；不保证 MP4 可用（调用方应删除未完成文件）。 */
    void release() {
        releaseAll();
    }

    private void drainEncoder(boolean endOfStream) {
        long deadline = SystemClock.uptimeMillis() + (endOfStream ? 8000 : 0);
        while (true) {
            int outIdx = codec.dequeueOutputBuffer(bufferInfo, endOfStream ? 10000 : 0);
            if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!endOfStream) {
                    return;
                }
                if (SystemClock.uptimeMillis() > deadline) {
                    Log.w(TAG, "encoder drain timeout");
                    return;
                }
                continue;
            }
            if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                if (muxerStarted) {
                    throw new IllegalStateException("output format changed twice");
                }
                MediaFormat newFormat = codec.getOutputFormat();
                trackIndex = muxer.addTrack(newFormat);
                muxer.start();
                muxerStarted = true;
                continue;
            }
            if (outIdx >= 0) {
                ByteBuffer encoded = codec.getOutputBuffer(outIdx);
                if (encoded != null && bufferInfo.size > 0 && muxerStarted) {
                    encoded.position(bufferInfo.offset);
                    encoded.limit(bufferInfo.offset + bufferInfo.size);
                    muxer.writeSampleData(trackIndex, encoded, bufferInfo);
                }
                codec.releaseOutputBuffer(outIdx, false);
                if ((bufferInfo.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                    return;
                }
            }
        }
    }

    private void setupEgl() throws Exception {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        if (eglDisplay == EGL14.EGL_NO_DISPLAY) {
            throw new IOException("eglGetDisplay failed");
        }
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
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                EGL_RECORDABLE_ANDROID, 1,
                EGL14.EGL_NONE
        };
        EGLConfig[] configs = new EGLConfig[1];
        int[] numConfigs = new int[1];
        if (!EGL14.eglChooseConfig(eglDisplay, attribs, 0, configs, 0, 1, numConfigs, 0)
                || numConfigs[0] <= 0) {
            throw new IOException("eglChooseConfig failed");
        }
        int[] ctxAttribs = {EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE};
        eglContext = EGL14.eglCreateContext(eglDisplay, configs[0], EGL14.EGL_NO_CONTEXT,
                ctxAttribs, 0);
        if (eglContext == EGL14.EGL_NO_CONTEXT) {
            throw new IOException("eglCreateContext failed");
        }
        int[] surfaceAttribs = {EGL14.EGL_NONE};
        eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, configs[0], inputSurface,
                surfaceAttribs, 0);
        if (eglSurface == EGL14.EGL_NO_SURFACE) {
            throw new IOException("eglCreateWindowSurface failed");
        }
        if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) {
            throw new IOException("eglMakeCurrent failed");
        }
    }

    private void setupGl() throws IOException {
        String vs = "attribute vec4 aPos;\n"
                + "attribute vec2 aTex;\n"
                + "varying vec2 vTex;\n"
                + "void main() {\n"
                + "  gl_Position = aPos;\n"
                + "  vTex = aTex;\n"
                + "}\n";
        String fs = "precision mediump float;\n"
                + "varying vec2 vTex;\n"
                + "uniform sampler2D sTex;\n"
                + "void main() {\n"
                + "  gl_FragColor = texture2D(sTex, vTex);\n"
                + "}\n";
        int vsh = compileShader(GLES20.GL_VERTEX_SHADER, vs);
        int fsh = compileShader(GLES20.GL_FRAGMENT_SHADER, fs);
        program = GLES20.glCreateProgram();
        GLES20.glAttachShader(program, vsh);
        GLES20.glAttachShader(program, fsh);
        GLES20.glLinkProgram(program);
        int[] linkStatus = new int[1];
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linkStatus, 0);
        GLES20.glDeleteShader(vsh);
        GLES20.glDeleteShader(fsh);
        if (linkStatus[0] == 0) {
            String log = GLES20.glGetProgramInfoLog(program);
            GLES20.glDeleteProgram(program);
            program = 0;
            throw new IOException("program link failed: " + log);
        }
        aPosLoc = GLES20.glGetAttribLocation(program, "aPos");
        aTexLoc = GLES20.glGetAttribLocation(program, "aTex");
        uTexLoc = GLES20.glGetUniformLocation(program, "sTex");

        int[] textures = new int[1];
        GLES20.glGenTextures(1, textures, 0);
        texId = textures[0];
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);

        // 顶点顺序与纹理坐标：Bitmap 第 0 行对应纹理 v=0，这里把屏幕上方映射到 v=0，避免画面上下颠倒。
        float[] quad = {
                -1f, -1f, 0f, 1f,
                1f, -1f, 1f, 1f,
                -1f, 1f, 0f, 0f,
                1f, 1f, 1f, 0f
        };
        vertexBuf = ByteBuffer.allocateDirect(quad.length * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer();
        vertexBuf.put(quad);
        vertexBuf.position(0);
    }

    private int compileShader(int type, String src) throws IOException {
        int shader = GLES20.glCreateShader(type);
        if (shader == 0) {
            throw new IOException("glCreateShader failed, type=" + type);
        }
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

    private void releaseAll() {
        if (released) return;
        released = true;
        try {
            if (muxer != null) {
                // 未成功 start/stop 时只释放，不 stop 以免抛异常覆盖原始错误
                try {
                    muxer.release();
                } catch (Throwable ignored) {
                }
                muxer = null;
            }
        } catch (Throwable ignored) {
        }
        try {
            if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE,
                        EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
                if (eglSurface != EGL14.EGL_NO_SURFACE) {
                    EGL14.eglDestroySurface(eglDisplay, eglSurface);
                }
                if (eglContext != EGL14.EGL_NO_CONTEXT) {
                    EGL14.eglDestroyContext(eglDisplay, eglContext);
                }
                EGL14.eglTerminate(eglDisplay);
            }
        } catch (Throwable ignored) {
        }
        eglSurface = EGL14.EGL_NO_SURFACE;
        eglContext = EGL14.EGL_NO_CONTEXT;
        eglDisplay = EGL14.EGL_NO_DISPLAY;
        try {
            if (program != 0) {
                GLES20.glDeleteProgram(program);
                program = 0;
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
    }
}