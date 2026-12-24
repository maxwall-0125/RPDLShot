package io.github.maxwall.rpdlshot;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.util.Log;

import androidx.core.content.ContextCompat;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 带壳上下屏录屏前台服务（code-20261223-29：双屏硬录 + 停止后合成）。
 *
 * code-20261224-03：合成成功后弹出与截图完成相同位置/尺寸的分享气泡（缩略图 + 分享视频）。
 *
 * 负责：常驻通知（录制中含“停止录屏”动作与计时，停止后显示合成进度）、创建 MediaStore 目标 MP4、启动 ShellRecorder、
 * 收尾保存并通知结果。录屏期间悬浮球隐藏、普通截图入口被 CaptureController 拦截，避免争用抓屏服务。
 */
public class RecordingService extends Service {

    private static final String TAG = "RPDLShot";

    static final String ACTION_START = "io.github.maxwall.rpdlshot.action.START_RECORD";
    static final String ACTION_STOP = "io.github.maxwall.rpdlshot.action.STOP_RECORD";
    static final String ACTION_STATE_CHANGED = "io.github.maxwall.rpdlshot.action.RECORD_STATE_CHANGED";
    static final String EXTRA_OK = "ok";
    static final String EXTRA_MESSAGE = "message";
    static final String EXTRA_URI = "uri";

    private static final String CHANNEL = "record_service";
    private static final int NOTIF_ID = 4202;

    private static volatile RecordingService instance;
    /** 从点击“开始”到保存/失败收尾的整个生命周期内为 true（用于 UI 状态与禁止并发的普通截图）。 */
    private static volatile boolean active = false;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private ShellRecorder recorder;
    private Uri pendingUri;
    private String pendingFileName;
    private boolean stopping = false;
    private boolean beginPosted = false;

    private final Runnable beginRunnable = this::beginRecording;
    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            if (!active) return;
            updateNotification();
            mainHandler.postDelayed(this, 500);
        }
    };

    /** 主界面 / 通知入口调用：进入前台服务并在后台启动录屏。 */
    static void start(Context ctx) {
        if (active) return;
        active = true;
        try {
            Intent i = new Intent(ctx.getApplicationContext(), RecordingService.class)
                    .setAction(ACTION_START);
            ContextCompat.startForegroundService(ctx.getApplicationContext(), i);
        } catch (Throwable t) {
            active = false;
            Log.e(TAG, "start RecordingService failed", t);
        }
    }

    /** 请求停止（主界面按钮 / 通知动作）；实际收尾由后台线程完成。 */
    static void stop(Context ctx) {
        if (!active) return;
        try {
            Intent i = new Intent(ctx.getApplicationContext(), RecordingService.class)
                    .setAction(ACTION_STOP);
            ctx.getApplicationContext().startService(i);
        } catch (Throwable t) {
            Log.e(TAG, "stop RecordingService failed", t);
        }
    }

    static boolean isActive() {
        return active;
    }

    /** 是否已真正开始出帧（用于区分“准备中”和计时显示）。 */
    static boolean isRecordingStarted() {
        RecordingService s = instance;
        return s != null && s.recorder != null && s.recorder.getElapsedMs() > 0L;
    }

    static long getElapsedMs() {
        RecordingService s = instance;
        if (s == null || s.recorder == null) return 0L;
        return s.recorder.getElapsedMs();
    }

    /** 已停止录制、正在停止后合成带壳视频。 */
    static boolean isSaving() {
        RecordingService s = instance;
        return s != null && s.recorder != null && s.recorder.isSaving();
    }

    /** 停止后合成进度 0..100。 */
    static int getSavingProgress() {
        RecordingService s = instance;
        if (s == null || s.recorder == null) return 0;
        return s.recorder.getProgress();
    }

    /** 录屏准备/进行/保存期间禁止同时发起普通截图。 */
    static boolean isBusy() {
        return active;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        ensureChannel();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACTION_START : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            requestStop();
            return START_NOT_STICKY;
        }
        if (ACTION_START.equals(action)) {
            active = true;
            startForegroundCompat(buildNotification(getString(R.string.record_preparing), true));
            if (recorder == null && !stopping && !beginPosted) {
                beginPosted = true;
                mainHandler.postDelayed(beginRunnable, 120);
                mainHandler.post(ticker);
            }
        }
        return START_NOT_STICKY;
    }

    private void beginRecording() {
        beginPosted = false;
        if (!active || stopping) return;
        if (!CaptureController.isReady(this)) {
            handleFinished(false, getString(R.string.recording_need_shizuku), null, null);
            return;
        }
        String stamp = new SimpleDateFormat("yyMMdd_HHmmss", Locale.getDefault()).format(new Date());
        String baseName = "V_" + stamp + "_frame";
        String fileName = baseName + ".mp4";
        ContentValues values = new ContentValues();
        values.put(MediaStore.Video.Media.DISPLAY_NAME, fileName);
        values.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
        values.put(MediaStore.Video.Media.RELATIVE_PATH, CaptureController.SAVE_DIR);
        values.put(MediaStore.Video.Media.IS_PENDING, 1);
        Uri uri;
        try {
            ContentResolver resolver = getContentResolver();
            uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values);
            if (uri == null) {
                handleFinished(false, getString(R.string.recording_failed), null, null);
                return;
            }
            ParcelFileDescriptor pfd = resolver.openFileDescriptor(uri, "rw");
            if (pfd == null) {
                resolver.delete(uri, null, null);
                handleFinished(false, getString(R.string.recording_failed), null, null);
                return;
            }
            pendingUri = uri;
            pendingFileName = fileName;
            int color = CaptureController.getColor(this);
            recorder = new ShellRecorder(getApplicationContext(), color, uri, pfd, fileName,
                    new ShellRecorder.Listener() {
                        @Override
                        public void onStarted() {
                            mainHandler.post(() -> {
                                if (active) updateNotification();
                            });
                        }

                        @Override
                        public void onFinished(boolean ok, String message, Uri outUri, String name) {
                            mainHandler.post(() -> handleFinished(ok, message, outUri, name));
                        }
                    });
            recorder.start();
            updateNotification();
        } catch (Throwable t) {
            Log.e(TAG, "beginRecording failed", t);
            handleFinished(false, getString(R.string.recording_failed), null, null);
        }
    }

    private void requestStop() {
        if (!active) {
            stopSelf();
            return;
        }
        if (stopping) return;
        if (recorder != null && recorder.isSaving()) return; // 已在合成，不可再取消
        stopping = true;
        if (recorder == null) {
            // 还在准备阶段：取消尚未执行的启动
            beginPosted = false;
            mainHandler.removeCallbacks(beginRunnable);
            handleFinished(false, getString(R.string.recording_cancelled), null, null);
            return;
        }
        updateNotificationWithText(getString(R.string.record_saving));
        recorder.requestStop();
    }

    private void handleFinished(boolean ok, String message, Uri uri, String fileName) {
        mainHandler.removeCallbacks(ticker);
        mainHandler.removeCallbacks(beginRunnable);
        beginPosted = false;
        stopping = false;
        recorder = null;
        pendingUri = null;
        pendingFileName = null;
        active = false;

        // 录屏期间隐藏的悬浮球恢复
        try {
            FloatingBallService.setBallHidden(false);
        } catch (Throwable ignored) {
        }
        // code-20261224-03：录屏合成成功后弹出与截图一致的角落分享气泡（此时仍是前台服务）
        if (ok && uri != null) {
            try {
                ShareBubble.show(this, uri);
            } catch (Throwable t) {
                Log.w(TAG, "show recording share bubble failed", t);
            }
        }
        try {
            stopForeground(STOP_FOREGROUND_REMOVE);
        } catch (Throwable ignored) {
        }
        if (!ok) {
            boolean cancelled = message != null && message.equals(getString(R.string.recording_cancelled));
            if (!cancelled && !MainActivity.isUiVisible()) {
                try {
                    CaptureController.notifyResult(this, getString(R.string.record_result_fail_title), message);
                } catch (Throwable ignored) {
                }
            }
        } else if (!MainActivity.isUiVisible()) {
            try {
                CaptureController.notifyResult(this, getString(R.string.record_result_title), message);
            } catch (Throwable ignored) {
            }
        }
        try {
            Intent b = new Intent(ACTION_STATE_CHANGED).setPackage(getPackageName());
            b.putExtra(EXTRA_OK, ok);
            b.putExtra(EXTRA_MESSAGE, message);
            if (uri != null) b.putExtra(EXTRA_URI, uri.toString());
            sendBroadcast(b);
        } catch (Throwable t) {
            Log.w(TAG, "broadcast record result failed", t);
        }
        stopSelf();
    }

    @Override
    public void onDestroy() {
        mainHandler.removeCallbacks(ticker);
        mainHandler.removeCallbacks(beginRunnable);
        if (recorder != null) {
            recorder.requestStop();
        }
        if (instance == this) {
            instance = null;
        }
        // 若服务被系统提前销毁，也要释放录屏占位与悬浮球状态
        if (active) {
            active = false;
            try {
                FloatingBallService.setBallHidden(false);
            } catch (Throwable ignored) {
            }
        }
        super.onDestroy();
    }

    // ---------------- 通知 ----------------

    private void ensureChannel() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel ch = new NotificationChannel(CHANNEL,
                getString(R.string.record_channel), NotificationManager.IMPORTANCE_LOW);
        ch.setDescription(getString(R.string.record_channel_desc));
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
    }

    private void startForegroundCompat(Notification n) {
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, n,
                    android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIF_ID, n);
        }
    }

    private void updateNotification() {
        String text;
        if (recorder != null && recorder.isSaving()) {
            text = getString(R.string.record_compositing, recorder.getProgress());
        } else {
            long elapsed = getElapsedMs();
            if (elapsed <= 0L) {
                text = getString(R.string.record_preparing);
            } else {
                text = getString(R.string.recording_notif_text, formatDuration(elapsed));
            }
        }
        updateNotificationWithText(text);
    }

    private void updateNotificationWithText(String text) {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) {
                boolean showStop = !stopping && (recorder == null || !recorder.isSaving());
                nm.notify(NOTIF_ID, buildNotification(text, showStop));
            }
        } catch (Throwable ignored) {
        }
    }

    private Notification buildNotification(String text, boolean showStop) {
        Intent open = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder b = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_tile)
                .setContentTitle(getString(R.string.recording_notif_title))
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setContentIntent(pi);
        if (showStop) {
            Intent stop = new Intent(this, RecordingService.class).setAction(ACTION_STOP);
            PendingIntent spi = PendingIntent.getService(this, 2, stop,
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            b.addAction(new Notification.Action.Builder(
                    Icon.createWithResource(this, R.drawable.ic_stop),
                    getString(R.string.record_stop), spi).build());
        }
        return b.build();
    }

    private static String formatDuration(long ms) {
        long sec = Math.max(0L, ms / 1000L);
        return String.format(Locale.getDefault(), "%02d:%02d", sec / 60, sec % 60);
    }
}