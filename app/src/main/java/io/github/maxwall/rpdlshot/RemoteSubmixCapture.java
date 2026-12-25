package io.github.maxwall.rpdlshot;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.os.Looper;
import android.os.SystemClock;
import android.system.Os;

import java.io.FileOutputStream;

/**
 * code-20261225-02 / -05：系统内录 helper 子进程入口。
 * 由 CaptureService（Shizuku root 进程）通过 app_process 拉起，先降权到 shell(uid 2000) 再创建
 * REMOTE_SUBMIX AudioRecord：root 直接创建会被 AudioPolicyService 拒绝，而 shell 持有
 * CAPTURE_AUDIO_OUTPUT 权限。采集 48kHz 立体声 16-bit PCM 写到 argv[0] 指定文件。
 * code-20261225-05 / -06：REMOTE_SUBMIX 会把媒体输出从扬声器改道到内录，导致录制期间掌机无声；
 * 采集到 PCM 后同步写一份到显式指定「内置扬声器」的 AudioTrack 做回放，恢复外放。
 * 内录 PCM 已按 remote_submix 输出音量衰减过一次，回放若再经媒体音量会被二次衰减；
 * 因此按 AudioManager.getStreamVolumeDb() 取实际 dB 线性增益，在 PCM 域做 1/该增益 补偿
 * （限幅防止削波），使扬声器听到的响度与录屏前一致。
 */
public final class RemoteSubmixCapture {

    private static final int SAMPLE_RATE = 48000;
    private static final int BYTES_PER_FRAME = 4; // 16-bit stereo

    private RemoteSubmixCapture() {
    }

    private static final class Monitor {
        final AudioTrack track;
        final float gain;

        Monitor(AudioTrack track, float gain) {
            this.track = track;
            this.gain = gain;
        }
    }

    private static Monitor createMonitor() {
        AudioDeviceInfo speaker = null;
        AudioManager am = null;
        try {
            Looper.prepareMainLooper();
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object thread = at.getMethod("systemMain").invoke(null);
            Context ctx = (Context) at.getMethod("getSystemContext").invoke(thread);
            am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
                if (d.getType() == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) {
                    speaker = d;
                    break;
                }
            }
        } catch (Throwable t) {
            System.out.println("MONITOR speaker lookup failed " + t);
            Throwable c = t.getCause() != null ? t.getCause() : t;
            c.printStackTrace(System.out);
        }
        if (speaker == null) {
            System.out.println("MONITOR skipped: no builtin speaker");
            return null;
        }
        AudioTrack track = null;
        try {
            AudioAttributes attrs = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build();
            AudioFormat fmt = new AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .build();
            int minOut = AudioTrack.getMinBufferSize(SAMPLE_RATE,
                    AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT);
            int bufBytes = Math.max(minOut * 2, SAMPLE_RATE * BYTES_PER_FRAME / 10);
            track = new AudioTrack.Builder()
                    .setAudioAttributes(attrs)
                    .setAudioFormat(fmt)
                    .setBufferSizeInBytes(bufBytes)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build();
            boolean preferred = track.setPreferredDevice(speaker);
            int state = track.getState();
            int cur = 0;
            int max = 0;
            float gain = 1.0f;
            String dbInfo = "n/a";
            if (am != null) {
                cur = am.getStreamVolume(AudioManager.STREAM_MUSIC);
                max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                float dbRs = readVolumeDb(am, cur, AudioDeviceInfo.TYPE_REMOTE_SUBMIX);
                float dbSpk = readVolumeDb(am, cur, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER);
                float dbDef = readVolumeDb(am, cur, AudioDeviceInfo.TYPE_UNKNOWN);
                dbInfo = "dbRs=" + dbRs + " dbSpk=" + dbSpk + " dbDef=" + dbDef;
                float db = dbRs;
                if (Float.isNaN(db) || db <= -60f || db > 0f) {
                    db = !Float.isNaN(dbSpk) && dbSpk > -60f && dbSpk <= 0f ? dbSpk : 0f;
                }
                float capGain = (float) Math.pow(10.0, db / 20.0);
                if (capGain < 0.01f) capGain = 0.01f;
                gain = Math.min(16.0f, 1.0f / capGain);
            }
            System.out.println("MONITOR init speakerId=" + speaker.getId() + " preferred=" + preferred
                    + " state=" + state + " buf=" + bufBytes + " mediaVol=" + cur + "/" + max
                    + " " + dbInfo + " gain=" + gain);
            if (state == AudioTrack.STATE_INITIALIZED && preferred) {
                track.play();
                return new Monitor(track, gain);
            }
        } catch (Throwable t) {
            System.out.println("MONITOR create failed " + t);
        }
        if (track != null) {
            try {
                track.release();
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static float readVolumeDb(AudioManager am, int index, int deviceType) {
        try {
            return am.getStreamVolumeDb(AudioManager.STREAM_MUSIC, index, deviceType);
        } catch (Throwable t) {
            return Float.NaN;
        }
    }

    private static void writeMonitor(Monitor m, byte[] src, byte[] dst, int n) {
        byte[] out = src;
        if (m.gain > 1.0001f) {
            int i = 0;
            for (; i + 1 < n; i += 2) {
                int v = (src[i] & 0xff) | (src[i + 1] << 8);
                int s = Math.round(v * m.gain);
                if (s > 32767) s = 32767;
                else if (s < -32768) s = -32768;
                dst[i] = (byte) (s & 0xff);
                dst[i + 1] = (byte) ((s >> 8) & 0xff);
            }
            if (i < n) dst[i] = src[i];
            out = dst;
        }
        int off = 0;
        while (off < n) {
            int w = m.track.write(out, off, n - off, AudioTrack.WRITE_BLOCKING);
            if (w <= 0) break;
            off += w;
        }
    }

    public static void main(String[] args) {
        String path = args.length > 0 ? args[0] : "/data/local/tmp/rpdl_rec_dual_audio.pcm";
        AudioRecord rec = null;
        Monitor monitor = null;
        FileOutputStream fos = null;
        try {
            // 降权到 com.android.shell 的 uid/gid；SELinux 域保持 pservice（该域为 permissive）。
            Os.setgid(2000);
            Os.setuid(2000);

            int minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT);
            int bufSize = Math.max(minBuf * 2, SAMPLE_RATE * BYTES_PER_FRAME / 5);
            rec = new AudioRecord(MediaRecorder.AudioSource.REMOTE_SUBMIX,
                    SAMPLE_RATE, AudioFormat.CHANNEL_IN_STEREO,
                    AudioFormat.ENCODING_PCM_16BIT, bufSize);
            int state = rec.getState();
            if (state != AudioRecord.STATE_INITIALIZED) {
                System.out.println("AUDIO_FAIL state=" + state + " uid=" + Os.getuid()
                        + " minBuf=" + minBuf + " bufSize=" + bufSize);
                System.out.flush();
                return;
            }
            rec.startRecording();
            if (rec.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                System.out.println("AUDIO_FAIL recState=" + rec.getRecordingState() + " uid=" + Os.getuid());
                System.out.flush();
                return;
            }
            fos = new FileOutputStream(path, false);
            monitor = createMonitor();
            System.out.println("AUDIO_READY " + SystemClock.elapsedRealtime()
                    + " uid=" + Os.getuid() + " minBuf=" + minBuf + " bufSize=" + bufSize
                    + " monitor=" + (monitor != null));
            System.out.flush();
            byte[] buf = new byte[8192];
            byte[] monBuf = new byte[8192];
            while (true) {
                int n = rec.read(buf, 0, buf.length);
                if (n > 0) {
                    fos.write(buf, 0, n);
                    Monitor m = monitor;
                    if (m != null) {
                        writeMonitor(m, buf, monBuf, n);
                    }
                } else if (n < 0) {
                    System.out.println("AUDIO_FAIL read=" + n);
                    System.out.flush();
                    break;
                }
            }
        } catch (Throwable t) {
            System.out.println("AUDIO_FAIL " + t);
            System.out.flush();
        } finally {
            if (fos != null) {
                try {
                    fos.flush();
                    fos.close();
                } catch (Throwable ignored) {
                }
            }
            if (monitor != null) {
                try {
                    monitor.track.stop();
                    monitor.track.release();
                } catch (Throwable ignored) {
                }
            }
            if (rec != null) {
                try {
                    rec.stop();
                } catch (Throwable ignored) {
                }
                try {
                    rec.release();
                } catch (Throwable ignored) {
                }
            }
        }
    }
}
