package io.github.maxwall.rpdlshot;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.SurfaceControl;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.lang.reflect.Method;

import androidx.core.content.ContextCompat;

import org.lsposed.hiddenapibypass.HiddenApiBypass;

/**
 * code-20261224-11：长按录屏胶囊弹出与截图悬浮球一致的菜单，可切换「高分辨率」成片（2768×3408 / 30fps，仅在停止后合成时生效，合成时长会增加）。
 *
 * code-20261224-01：录屏胶囊与截图悬浮球互斥，重叠时自动挪开并保留 10dp 间距，避免误触。
 *
 * code-20261223-39：录屏胶囊保留在屏幕实时显示计时，但通过 SKIP_SCREENSHOT 排除在屏幕录制/截图之外，成品视频不再出现胶囊。
 *
 * code-20261223-35：独立录屏悬浮胶囊（30dp 高 × 76dp 宽，紧凑包住红点与录屏时间）。
 *
 * 由主界面左上角 rpdlshot 标题点击显示/隐藏，高度/吸附规则与原截图悬浮球一致；
 * 去掉青绿色外描边，提高可读性：贴边 85% / 中部 95% 不透明度，深色底 + 白字。
 * 空闲：红点 + REC；录制中：红点 + mm:ss 计时；停止合成中：环形进度 + 合成百分比。
 * 单击开始/停止带壳录屏；拖动后松手贴边吸附并持久化位置。
 * 悬浮窗不加 FLAG_SECURE（本机实测会被 screenrecord 录成黑色矩形），改用 SurfaceControl.SKIP_SCREENSHOT：
 * 胶囊仅出现在物理屏幕，不进入 screenrecord、截图和虚拟屏镜像，避免成品视频出现胶囊或黑块。
 */
public class RecordBallService extends Service {

    private static final String CHANNEL = "record_ball";
    private static final int NOTIF_ID = 4203;

    private static final String KEY_X = "rec_ball_x";
    private static final String KEY_Y = "rec_ball_y";

    private static final int HEIGHT_DP = 30;
    private static final int WIDTH_DP = 76;
    private static final float ALPHA_DOCKED = 0.85f;
    private static final float ALPHA_NORMAL = 0.95f;
    private static final int DOCK_EDGE_DP = 16;
    private static final int SNAP_EDGE_DP = 48;

    private static volatile boolean showing = false;
    static volatile Runnable moveBackAction;

    private Handler handler;
    private WindowManager wm;
    private SharedPreferences prefs;
    private RecordBallView ball;
    private WindowManager.LayoutParams ballParams;
    private static volatile boolean hiddenApiReady;
    private static RecordBallService instance;

    private float downRawX, downRawY;
    private int startX, startY;
    private boolean moved;
    /** code-20261224-11：长按菜单状态，交互阈值与截图悬浮球一致（480ms / 8dp）。 */
    private View menu;
    private WindowManager.LayoutParams menuParams;
    private View menuScrim;
    private boolean longPressFired;
    private Runnable longPressRunnable;

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            refreshBallState();
            handler.postDelayed(this, 250);
        }
    };

    static boolean isShowing() {
        return showing;
    }

    /** code-20261224-01：返回当前可见的录屏胶囊屏幕矩形；未显示或未创建时返回 null。 */
    static Rect getVisibleRect() {
        RecordBallService s = instance;
        if (s == null || !showing || s.ball == null || s.ballParams == null
                || s.ball.getVisibility() != View.VISIBLE) {
            return null;
        }
        return new Rect(s.ballParams.x, s.ballParams.y,
                s.ballParams.x + s.ballParams.width,
                s.ballParams.y + s.ballParams.height);
    }

    /**
     * code-20261224-01：录屏胶囊与截图悬浮球互斥。
     * 若与当前可见的截图球在安全间距内重叠，则将胶囊挪到最近的不重叠位置。
     *
     * @return true 表示坐标已改变，调用方需要 updateViewLayout
     */
    private boolean nudgeAwayFromScreenshotBall() {
        if (ball == null || ballParams == null || ball.getVisibility() != View.VISIBLE) {
            return false;
        }
        Rect other = FloatingBallService.getVisibleRect();
        if (other == null) {
            return false;
        }
        int maxX = Math.max(0, getResources().getDisplayMetrics().widthPixels - ballParams.width);
        int maxY = Math.max(0, getResources().getDisplayMetrics().heightPixels - ballParams.height);
        int[] pos = OverlayAvoid.resolve(ballParams.x, ballParams.y,
                ballParams.width, ballParams.height,
                other.left, other.top, other.width(), other.height(),
                dp(OverlayAvoid.GAP_DP), maxX, maxY);
        if (pos[0] == ballParams.x && pos[1] == ballParams.y) {
            return false;
        }
        ballParams.x = pos[0];
        ballParams.y = pos[1];
        return true;
    }

    /** @return true 表示已成功请求启动 */
    static boolean start(Context ctx) {
        if (showing) {
            return true;
        }
        if (!Settings.canDrawOverlays(ctx)) {
            return false;
        }
        try {
            Intent i = new Intent(ctx, RecordBallService.class).setAction("show");
            ContextCompat.startForegroundService(ctx, i);
            showing = true;
            return true;
        } catch (Throwable t) {
            showing = false;
            return false;
        }
    }

    static void stop(Context ctx) {
        showing = false;
        try {
            Intent i = new Intent(ctx, RecordBallService.class).setAction("hide");
            ctx.startService(i);
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        handler = new Handler(Looper.getMainLooper());
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        prefs = getSharedPreferences(CaptureController.PREFS, MODE_PRIVATE);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? "show" : intent.getAction();
        if ("hide".equals(action)) {
            showing = false;
            removeMenu();
            removeBall();
            handler.removeCallbacksAndMessages(null);
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        showing = true;
        startForegroundCompat();
        if (ball == null) {
            addBall();
        }
        handler.removeCallbacks(ticker);
        refreshBallState();
        handler.postDelayed(ticker, 250);
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        showing = false;
        handler.removeCallbacksAndMessages(null);
        removeMenu();
        removeBall();
        if (instance == this) {
            instance = null;
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    // ---------------- 悬浮球 ----------------

    private void addBall() {
        int prevX = ballParams != null ? ballParams.x : -1;
        int prevY = ballParams != null ? ballParams.y : -1;
        int w = dp(WIDTH_DP);
        int h = dp(HEIGHT_DP);
        ball = new RecordBallView(this);
        ballParams = new WindowManager.LayoutParams(
                w, h,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        ballParams.gravity = Gravity.TOP | Gravity.START;

        // code-20261223-34：录屏胶囊收紧为 76×30dp（约 175×69px），只包住红点与录屏时间；
        // 首次从旧版尺寸升级时重置保存坐标到默认贴左 40% 位置，避免沿用旧胶囊的右/下边界。
        if (!prefs.getBoolean("rec_ball_capsule_v2", false)) {
            prefs.edit().remove(KEY_X).remove(KEY_Y).putBoolean("rec_ball_capsule_v2", true).apply();
        }
        if (prevX >= 0 && prevY >= 0) {
            ballParams.x = prevX;
            ballParams.y = prevY;
            ballParams.alpha = 1f;
        } else {
            int savedX = prefs.getInt(KEY_X, -1);
            int savedY = prefs.getInt(KEY_Y, -1);
            if (savedX >= 0 && savedY >= 0) {
                ballParams.x = savedX;
                ballParams.y = savedY;
            } else {
                // 默认贴左侧、垂直约 40% 处，与左上角标题入口方向呼应
                ballParams.x = 0;
                ballParams.y = getResources().getDisplayMetrics().heightPixels * 2 / 5;
            }
            ballParams.alpha = ALPHA_NORMAL;
        }
        clampPosition(); // 兜底：避免旧保存坐标超出当前屏幕

        ball.setOnTouchListener((v, e) -> {
            switch (e.getAction()) {
                case MotionEvent.ACTION_DOWN:
                    downRawX = e.getRawX();
                    downRawY = e.getRawY();
                    startX = ballParams.x;
                    startY = ballParams.y;
                    moved = false;
                    longPressFired = false;
                    cancelLongPress();
                    longPressRunnable = () -> {
                        if (!moved) {
                            longPressFired = true;
                            showMenu();
                        }
                    };
                    handler.postDelayed(longPressRunnable, 480);
                    ballParams.alpha = ALPHA_NORMAL;
                    try {
                        wm.updateViewLayout(ball, ballParams);
                    } catch (Exception ignored) {
                    }
                    return true;

                case MotionEvent.ACTION_MOVE: {
                    float dx = e.getRawX() - downRawX;
                    float dy = e.getRawY() - downRawY;
                    if (!moved && Math.hypot(dx, dy) > dp(8)) {
                        moved = true;
                        cancelLongPress();
                        removeMenu();
                    }
                    if (moved) {
                        ballParams.x = startX + (int) dx;
                        ballParams.y = startY + (int) dy;
                        clampPosition();
                        nudgeAwayFromScreenshotBall();
                        try {
                            wm.updateViewLayout(ball, ballParams);
                        } catch (Exception ignored) {
                        }
                    }
                    return true;
                }

                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    cancelLongPress();
                    if (moved) {
                        dockToEdge();
                        savePosition();
                    } else {
                        applyDockAlpha();
                        if (e.getAction() == MotionEvent.ACTION_UP && !longPressFired) {
                            onBallClick();
                        }
                    }
                    return true;
            }
            return false;
        });

        try {
            wm.addView(ball, ballParams);
            applyDockAlpha();
            if (nudgeAwayFromScreenshotBall()) {
                try {
                    wm.updateViewLayout(ball, ballParams);
                } catch (Exception ignored) {
                }
                applyDockAlpha();
                savePosition();
            }
            applySkipScreenshot(ball, 0);
        } catch (Exception e) {
            showing = false;
            Toast.makeText(this, R.string.overlay_need, Toast.LENGTH_LONG).show();
            stopSelf();
        }
    }

    /** code-20261223-39：绕过 hidden API 限制，允许访问 SurfaceControl.SKIP_SCREENSHOT 相关接口。 */
    private static void ensureHiddenApiExempt() {
        if (hiddenApiReady) {
            return;
        }
        try {
            HiddenApiBypass.addHiddenApiExemptions("Landroid/view/");
            hiddenApiReady = true;
            Log.i("RPDLShot", "RecordBall hiddenApi exemptions added");
        } catch (Throwable t) {
            Log.e("RPDLShot", "RecordBall hiddenApi exemption failed", t);
        }
    }

    /** code-20261223-39：给胶囊窗口的 SurfaceControl 加 SKIP_SCREENSHOT，界面可见但不进录屏/截图。 */
    private void applySkipScreenshot(View target, int attempt) {
        ensureHiddenApiExempt();
        if (target == null) {
            return;
        }
        target.post(() -> {
            if (target.getWindowToken() == null) {
                return;
            }
            try {
                Object root = target.getRootSurfaceControl();
                if (root == null) {
                    throw new IllegalStateException("root surface control is null");
                }
                Method getSc = root.getClass().getMethod("getSurfaceControl");
                SurfaceControl sc = (SurfaceControl) getSc.invoke(root);
                if (sc == null || !sc.isValid()) {
                    throw new IllegalStateException("window surface control invalid");
                }
                SurfaceControl.Transaction tx = new SurfaceControl.Transaction();
                Method setSkip = SurfaceControl.Transaction.class.getMethod(
                        "setSkipScreenshot", SurfaceControl.class, boolean.class);
                setSkip.invoke(tx, sc, true);
                tx.apply();
                Log.i("RPDLShot", "RecordBall skipScreenshot=1 sc=" + sc);
            } catch (Throwable t) {
                Log.e("RPDLShot", "RecordBall skipScreenshot attempt=" + attempt + " failed", t);
                if (attempt < 5) {
                    handler.postDelayed(() -> applySkipScreenshot(target, attempt + 1), 120);
                }
            }
        });
    }

    private void cancelLongPress() {
        if (longPressRunnable != null) {
            handler.removeCallbacks(longPressRunnable);
        }
    }

    // ---------------- 长按菜单（code-20261224-11） ----------------

    /** 长按胶囊弹出菜单：样式与截图悬浮球长按菜单一致，提供「高分辨率」成片开关。 */
    private void showMenu() {
        if (menu != null) {
            removeMenu();
            return;
        }
        boolean enabled = CaptureController.isRecordHighRes(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xF2132234);
        bg.setCornerRadius(dp(14));
        bg.setStroke(dp(1), 0x556BE4CA);
        box.setBackground(bg);
        int pad = dp(6);
        box.setPadding(pad, pad, pad, pad);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(16), dp(10), dp(14), dp(10));
        row.setBackgroundColor(0x00000000);
        row.setOnClickListener(v -> {
            boolean now = !CaptureController.isRecordHighRes(this);
            CaptureController.setRecordHighRes(this, now);
            removeMenu();
            Toast.makeText(this, now ? R.string.record_high_res_on
                    : R.string.record_high_res_off, Toast.LENGTH_SHORT).show();
        });

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView title = new TextView(this);
        title.setText(R.string.record_menu_high_res);
        title.setTextColor(0xFFE8EEF5);
        title.setTextSize(15);
        texts.addView(title, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        TextView desc = new TextView(this);
        desc.setText(R.string.record_menu_high_res_desc);
        desc.setTextColor(0xA8C3D2E0);
        desc.setTextSize(12);
        desc.setPadding(0, dp(2), 0, 0);
        texts.addView(desc, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        row.addView(texts, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView check = new TextView(this);
        check.setText(enabled ? "✓" : "");
        check.setTextColor(0xFF6BE4CA);
        check.setTextSize(16);
        check.setPadding(dp(8), 0, 0, 0);
        row.addView(check, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        box.addView(row, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        menuParams = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        menuParams.gravity = Gravity.TOP | Gravity.START;
        int menuW = dp(168);
        int menuH = dp(82);
        int screenW = getResources().getDisplayMetrics().widthPixels;
        int screenH = getResources().getDisplayMetrics().heightPixels;
        menuParams.x = Math.max(dp(8), Math.min(ballParams.x, screenW - menuW - dp(8)));
        int above = ballParams.y - menuH - dp(8);
        int below = ballParams.y + ballParams.height + dp(8);
        menuParams.y = above >= dp(8) ? above : Math.min(below, screenH - menuH - dp(8));
        menuParams.y = Math.max(dp(8), menuParams.y);

        menuScrim = new View(this);
        menuScrim.setBackgroundColor(Color.TRANSPARENT);
        WindowManager.LayoutParams scrimParams = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        scrimParams.gravity = Gravity.TOP | Gravity.START;
        menuScrim.setOnTouchListener((v, ev) -> {
            if (ev.getAction() == MotionEvent.ACTION_DOWN) {
                removeMenu();
            }
            return true;
        });
        try {
            wm.addView(menuScrim, scrimParams);
            applySkipScreenshot(menuScrim, 0);
        } catch (Exception e) {
            menuScrim = null;
        }

        menu = box;
        try {
            wm.addView(menu, menuParams);
            applySkipScreenshot(menu, 0);
        } catch (Exception e) {
            menu = null;
            Toast.makeText(this, R.string.overlay_need, Toast.LENGTH_LONG).show();
        }
    }

    private void removeMenu() {
        if (menu != null) {
            try {
                wm.removeView(menu);
            } catch (Exception ignored) {
            }
            menu = null;
        }
        if (menuScrim != null) {
            try {
                wm.removeView(menuScrim);
            } catch (Exception ignored) {
            }
            menuScrim = null;
        }
    }

    private void removeBall() {
        removeMenu();
        if (ball != null) {
            try {
                wm.removeView(ball);
            } catch (Exception ignored) {
            }
            ball = null;
        }
    }

    private void clampPosition() {
        if (ballParams == null) {
            return;
        }
        int w = ballParams.width;
        int h = ballParams.height;
        int maxX = Math.max(0, getResources().getDisplayMetrics().widthPixels - w);
        int maxY = Math.max(0, getResources().getDisplayMetrics().heightPixels - h);
        if (ballParams.x < 0) ballParams.x = 0;
        if (ballParams.y < 0) ballParams.y = 0;
        if (ballParams.x > maxX) ballParams.x = maxX;
        if (ballParams.y > maxY) ballParams.y = maxY;
    }

    private void dockToEdge() {
        int w = ballParams.width;
        int maxX = Math.max(0, getResources().getDisplayMetrics().widthPixels - w);
        int snap = dp(SNAP_EDGE_DP);
        if (ballParams.x <= snap) {
            ballParams.x = 0;
        } else if (ballParams.x >= maxX - snap) {
            ballParams.x = maxX;
        }
        clampPosition();
        nudgeAwayFromScreenshotBall();
        try {
            wm.updateViewLayout(ball, ballParams);
        } catch (Exception ignored) {
        }
        applyDockAlpha();
    }

    /** 与原截图悬浮球一致的贴边吸附规则；贴边 85% / 中部 95% 不透明度，保证录屏时间清晰可读。 */
    private void applyDockAlpha() {
        if (ball == null) {
            return;
        }
        int w = ballParams.width;
        int maxX = Math.max(0, getResources().getDisplayMetrics().widthPixels - w);
        int edge = dp(DOCK_EDGE_DP);
        boolean docked = ballParams.x <= edge || ballParams.x >= maxX - edge;
        ballParams.alpha = docked ? ALPHA_DOCKED : ALPHA_NORMAL;
        try {
            wm.updateViewLayout(ball, ballParams);
        } catch (Exception ignored) {
        }
    }

    private void savePosition() {
        prefs.edit()
                .putInt(KEY_X, ballParams.x)
                .putInt(KEY_Y, ballParams.y)
                .apply();
    }

    // ---------------- 与录屏服务联动 ----------------

    private void onBallClick() {
        if (RecordingService.isActive()) {
            if (RecordingService.isSaving()) {
                return;
            }
            RecordingService.stop(this);
            return;
        }
        if (!CaptureController.isReady(this)) {
            Toast.makeText(this, R.string.recording_need_shizuku, Toast.LENGTH_LONG).show();
            openMain();
            return;
        }
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, R.string.overlay_need, Toast.LENGTH_LONG).show();
            return;
        }
        // 若主界面还在前台，先退回桌面，避免把 App 自身录进画面
        Runnable back = moveBackAction;
        if (back != null) {
            try {
                back.run();
            } catch (Exception ignored) {
            }
        }
        // 隐藏原截图悬浮球，避免进入录制画面
        FloatingBallService.setBallHidden(true);
        RecordingService.start(this);
        refreshBallState();
    }

    private void refreshBallState() {
        if (ball == null) {
            return;
        }
        if (!RecordingService.isActive()) {
            ball.setState(RecordBallView.STATE_IDLE, 0, 0);
            return;
        }
        if (RecordingService.isSaving()) {
            ball.setState(RecordBallView.STATE_SAVING, 0, RecordingService.getSavingProgress());
        } else if (RecordingService.isRecordingStarted()) {
            long ms = (RecordingService.getElapsedMs() / 1000L) * 1000L;
            ball.setState(RecordBallView.STATE_RECORDING, ms, 0);
        } else {
            ball.setState(RecordBallView.STATE_PREPARING, 0, 0);
        }
    }

    private void openMain() {
        try {
            Intent i = new Intent(this, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            startActivity(i);
        } catch (Exception ignored) {
        }
    }

    // ---------------- 前台服务通知 ----------------

    private void startForegroundCompat() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(CHANNEL,
                    getString(R.string.record_ball_channel), NotificationManager.IMPORTANCE_LOW);
            ch.setDescription(getString(R.string.record_ball_channel_desc));
            nm.createNotificationChannel(ch);
        }
        Intent open = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification n = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_ball)
                .setContentTitle(getString(R.string.record_ball_notif_title))
                .setContentText(getString(R.string.record_ball_notif_text))
                .setOngoing(true)
                .setContentIntent(pi)
                .build();
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIF_ID, n);
        }
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    // ---------------- 球体绘制 ----------------

    private static class RecordBallView extends View {
        static final int STATE_IDLE = 0;
        static final int STATE_RECORDING = 1;
        static final int STATE_SAVING = 2;
        static final int STATE_PREPARING = 3;

        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float d;

        private int state = STATE_IDLE;
        private long elapsedMs;
        private int progress;

        RecordBallView(Context ctx) {
            super(ctx);
            setWillNotDraw(false);
            d = ctx.getResources().getDisplayMetrics().density;
            fill.setColor(0xFF132234);
            fill.setStyle(Paint.Style.FILL);
            dot.setColor(0xFFE0564B);
            dot.setStyle(Paint.Style.FILL);
            ring.setColor(0xFFF2F7FA);
            ring.setStyle(Paint.Style.STROKE);
            ring.setStrokeWidth(dp(1.5f));
            ring.setStrokeCap(Paint.Cap.ROUND);
            text.setColor(0xFFF2F7FA);
            text.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
            text.setTextAlign(Paint.Align.LEFT);
        }

        void setState(int s, long ms, int p) {
            if (state == s && elapsedMs == ms && progress == p) {
                return;
            }
            state = s;
            elapsedMs = ms;
            progress = p;
            invalidate();
        }

        private float dp(float v) {
            return v * d;
        }

        @Override
        protected void onDraw(Canvas c) {
            // 透明悬浮窗不会自动清屏；先清空上一帧，避免 REC/计时文字切换时留下残影（如 REC+20）
            c.drawColor(0x00000000, android.graphics.PorterDuff.Mode.CLEAR);
            float w = getWidth();
            float h = getHeight();
            float cy = h / 2f;
            float r = h / 2f - dp(0.5f);
            android.graphics.RectF box = new android.graphics.RectF(
                    dp(0.5f), dp(0.5f), w - dp(0.5f), h - dp(0.5f));
            c.drawRoundRect(box, r, r, fill);

            if (state == STATE_SAVING) {
                float ringCx = dp(11.5f);
                float rr = dp(5.6f);
                ring.setAlpha(55);
                c.drawCircle(ringCx, cy, rr, ring);
                ring.setAlpha(255);
                float sweep = Math.max(8f, 360f * Math.max(0, Math.min(100, progress)) / 100f);
                android.graphics.RectF oval = new android.graphics.RectF(
                        ringCx - rr, cy - rr, ringCx + rr, cy + rr);
                c.drawArc(oval, -90f, sweep, false, ring);
                text.setTextSize(dp(10.5f));
                text.setColor(0xFFF2F7FA);
                text.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
                String s = "合成 " + progress + "%";
                Paint.FontMetrics fm = text.getFontMetrics();
                c.drawText(s, dp(21f), cy - (fm.ascent + fm.descent) / 2f, text);
                return;
            }

            float dotX = dp(11.5f);
            if (state == STATE_PREPARING) {
                dot.setAlpha((int) (120 + 135 * (0.5f + 0.5f * Math.sin(System.currentTimeMillis() / 180.0))));
            } else {
                dot.setAlpha(255);
            }
            c.drawCircle(dotX, cy, dp(2.5f), dot);

            String label;
            if (state == STATE_RECORDING) {
                label = format(elapsedMs);
                text.setTextSize(dp(14.5f));
                text.setColor(0xFFFFFFFF);
                text.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
            } else if (state == STATE_PREPARING) {
                label = "准备中";
                text.setTextSize(dp(11f));
                text.setColor(0xFFDCEBF2);
                text.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
            } else {
                label = "REC";
                text.setTextSize(dp(11.5f));
                text.setColor(0xFFDCEBF2);
                text.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
            }
            Paint.FontMetrics fm = text.getFontMetrics();
            c.drawText(label, dp(21f), cy - (fm.ascent + fm.descent) / 2f, text);
        }

        private static String format(long ms) {
            long sec = Math.max(0, ms / 1000);
            long m = sec / 60;
            long s = sec % 60;
            return String.format(java.util.Locale.US, "%02d:%02d", m, s);
        }
    }
}