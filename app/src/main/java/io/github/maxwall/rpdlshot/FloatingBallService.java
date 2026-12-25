package io.github.maxwall.rpdlshot;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 可拖动悬浮球：
 *  - 单击：按当前模式截图（截图期间隐藏球，避免被 screencap 截入）
 *  - 长按：弹出菜单，可直接选 双屏/主屏/副屏 截图，或打开设置、关闭悬浮球
 *  - 位置记忆；以前台服务保活。
 *  - code-20261224-01：与录屏胶囊互斥，绝不重合（保留 10dp 间距）。
 */
public class FloatingBallService extends Service {

    private static final String CHANNEL = "floating_ball";
    private static final int NOTIF_ID = 2001;
    private static final int MENU_NOTIF_ID = 2002;

    /** 贴边停靠时的整体不透明度（很淡，不遮挡页面）。 */
    private static final float ALPHA_DOCKED = 0.10f;
    /** 中部停留 / 按下拖动时的整体不透明度（中等淡化，不回实色）。 */
    private static final float ALPHA_NORMAL = 0.50f;
    /** 判定已贴边的距离阈值（dp）。 */
    private static final int DOCK_EDGE_DP = 16;
    /** 松手时距边缘小于该距离才吸附到侧边（dp）；超出则留在中部。 */
    private static final int SNAP_EDGE_DP = 48;

    private WindowManager wm;
    private ImageView ball;
    private WindowManager.LayoutParams ballParams;
    private View menu;
    private WindowManager.LayoutParams menuParams;
    /** 菜单显示时的全屏透明遮罩：捕获菜单外触摸以关闭菜单，并阻止触摸穿透到下层 App。 */
    private View menuScrim;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private SharedPreferences prefs;

    private float downRawX, downRawY;
    private int startX, startY;
    private boolean moved;
    private boolean longPressFired;
    private boolean capturing;
    private Runnable longPressRunnable;

    /** 当前运行的服务实例，供 MainActivity 等外部组件控制悬浮球显隐。 */
    private static FloatingBallService instance;
    /** 截图期间为 true：已存在的球隐藏，之后新建的球也初始隐藏，避免被截入。 */
    private static volatile boolean suppressBall = false;
    /** 悬浮球菜单切换模式后通知前台界面刷新单选框（由 MainActivity 注册，onPause 置空）。 */
    public static volatile Runnable modeChangedListener;
    /** code-20261225-08：悬浮球启停状态变化后通知前台刷新页脚「开启悬浮球」入口。 */
    public static volatile Runnable ballStateListener;

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        prefs = getSharedPreferences(CaptureController.PREFS, 0);
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        // 后台预热截图服务，让悬浮球首次点击也能直接走热连接
        CaptureController.warmUp(this);
        // code-20261225-11：由常驻 shell 侧进程看门狗兜底，应用被划掉/回收后自动把悬浮球拉回来
        new Thread(() -> CaptureController.setBallWatchdog(
                getApplicationContext(), true), "ball-watchdog-on").start();
        startForegroundCompat();
        addBall();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (!Settings.canDrawOverlays(this)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        return START_STICKY;
    }

    /**
     * code-20261225-08：主界面任务被划掉后，悬浮球不随之退出。
     * 正常情况前台服务会继续存活（manifest stopWithTask=false）；这里再排一次短延时重启兜底。
     */
    @Override
    public void onTaskRemoved(Intent rootIntent) {
        if (prefs != null && prefs.getBoolean(CaptureController.KEY_BALL, true)
                && Settings.canDrawOverlays(this)) {
            try {
                Intent restart = new Intent(this, FloatingBallService.class);
                int flags = PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT;
                PendingIntent pi = Build.VERSION.SDK_INT >= 26
                        ? PendingIntent.getForegroundService(this, 0, restart, flags)
                        : PendingIntent.getService(this, 0, restart, flags);
                AlarmManager am = (AlarmManager) getSystemService(Context.ALARM_SERVICE);
                if (am != null) {
                    am.set(AlarmManager.RTC, System.currentTimeMillis() + 600, pi);
                }
            } catch (Throwable ignored) {
            }
        }
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        removeMenu();
        if (ball != null) {
            try {
                wm.removeView(ball);
            } catch (Exception ignored) {
            }
            ball = null;
        }
        instance = null;
        notifyBallStateChanged();
        super.onDestroy();
    }

    // ---------------- 悬浮球 ----------------

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics()));
    }

    private void cancelLongPress() {
        if (longPressRunnable != null) {
            handler.removeCallbacks(longPressRunnable);
        }
    }

    private void addBall() {
        int size = dp(52);
        ball = new ImageView(this);
        ball.setImageResource(R.drawable.ic_ball);
        ball.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        int pad = dp(12);
        ball.setPadding(pad, pad, pad, pad);

        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(0xCC132234);
        bg.setStroke(dp(1), 0x666BE4CA);
        ball.setBackground(bg);

        ballParams = new WindowManager.LayoutParams(
                size, size,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        ballParams.gravity = Gravity.TOP | Gravity.START;

        int savedX = prefs.getInt(CaptureController.KEY_BALL_X, -1);
        int savedY = prefs.getInt(CaptureController.KEY_BALL_Y, -1);
        if (savedX >= 0 && savedY >= 0) {
            ballParams.x = savedX;
            ballParams.y = savedY;
        } else {
            // 默认贴右侧、垂直约 40% 处
            ballParams.x = getResources().getDisplayMetrics().widthPixels - size - dp(8);
            ballParams.y = getResources().getDisplayMetrics().heightPixels / 3;
        }

        ball.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        downRawX = e.getRawX();
                        downRawY = e.getRawY();
                        startX = ballParams.x;
                        startY = ballParams.y;
                        moved = false;
                        longPressFired = false;
                        ball.setAlpha(ALPHA_NORMAL);
                        cancelLongPress();
                        longPressRunnable = () -> {
                            if (!moved) {
                                longPressFired = true;
                                showMenu();
                            }
                        };
                        handler.postDelayed(longPressRunnable, 480);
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
                            nudgeAwayFromRecordCapsule();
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
                        boolean up = e.getAction() == MotionEvent.ACTION_UP;
                        if (moved) {
                            dockToEdge();
                            savePosition();
                        } else {
                            applyDockAlpha();
                        }
                        if (up && !moved && !longPressFired) {
                            // 单击：按当前模式截图；长按已弹菜单时松手不再误触发
                            triggerCapture(CaptureController.getMode(FloatingBallService.this));
                        }
                        return true;
                }
                return false;
            }
        });

        try {
            wm.addView(ball, ballParams);
            // 若截图流程已先置位抑制标志（如快捷方式触发时服务刚被自愈拉起），球初始即隐藏
            if (suppressBall) {
                ball.setVisibility(View.INVISIBLE);
            }
            applyDockAlpha();
            if (nudgeAwayFromRecordCapsule()) {
                try {
                    wm.updateViewLayout(ball, ballParams);
                } catch (Exception ignored) {
                }
                applyDockAlpha();
                savePosition();
            }
        } catch (Exception e) {
            Toast.makeText(this, R.string.overlay_need, Toast.LENGTH_LONG).show();
            stopSelf();
        }
    }

    /**
     * 供 MainActivity 等非悬浮球触发路径在截图期间隐藏/恢复悬浮球，避免球被截入主屏。
     * 服务尚未启动时也会记录 suppressBall 标志，使随后 addView 的球初始即为隐藏；
     * 截图结束（成功或失败）务必调用 setBallHidden(false) 恢复。
     */
    public static void setBallHidden(boolean hidden) {
        suppressBall = hidden;
        final FloatingBallService s = instance;
        if (s == null || s.ball == null) {
            return;
        }
        s.handler.post(() -> {
            if (s.ball != null) {
                if (hidden) {
                    s.ball.setVisibility(View.INVISIBLE);
                } else {
                    s.showBallAndAvoid();
                }
            }
        });
    }

    /** code-20261224-01：恢复截图球显示，并避开可见的录屏胶囊后刷新透明度。 */
    private void showBallAndAvoid() {
        if (ball == null) {
            return;
        }
        ball.setVisibility(View.VISIBLE);
        if (nudgeAwayFromRecordCapsule()) {
            try {
                wm.updateViewLayout(ball, ballParams);
            } catch (Exception ignored) {
            }
            savePosition();
        }
        applyDockAlpha();
    }

    /** code-20261224-01：返回当前可见的截图悬浮球屏幕矩形；隐藏或未创建时返回 null。 */
    static Rect getVisibleRect() {
        FloatingBallService s = instance;
        if (s == null || s.ball == null || s.ballParams == null
                || s.ball.getVisibility() != View.VISIBLE) {
            return null;
        }
        return new Rect(s.ballParams.x, s.ballParams.y,
                s.ballParams.x + s.ballParams.width,
                s.ballParams.y + s.ballParams.height);
    }

    /**
     * code-20261224-01：截图悬浮球与录屏胶囊互斥。
     * 若与当前可见的录屏胶囊在安全间距内重叠，则将截图球挪到最近的不重叠位置。
     *
     * @return true 表示坐标已改变，调用方需要 updateViewLayout
     */
    private boolean nudgeAwayFromRecordCapsule() {
        if (ball == null || ballParams == null || ball.getVisibility() != View.VISIBLE) {
            return false;
        }
        Rect other = RecordBallService.getVisibleRect();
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

    /** 菜单切换截图模式后，通知前台 MainActivity 同步单选框（回调在主线程）。 */
    private static void notifyBallStateChanged() {
        Runnable r = ballStateListener;
        if (r != null) {
            try {
                r.run();
            } catch (Exception ignored) {
            }
        }
    }

    private static void notifyModeChanged() {
        Runnable r = modeChangedListener;
        if (r != null) {
            try {
                r.run();
            } catch (Exception ignored) {
            }
        }
    }

    private void clampPosition() {
        int size = ballParams.width;
        int maxX = getResources().getDisplayMetrics().widthPixels - size;
        int maxY = getResources().getDisplayMetrics().heightPixels - size;
        if (ballParams.x < 0) ballParams.x = 0;
        if (ballParams.y < 0) ballParams.y = 0;
        if (ballParams.x > maxX) ballParams.x = maxX;
        if (ballParams.y > maxY) ballParams.y = maxY;
    }

    /** 松手后：距边缘很近才吸附到对应侧边，中部区域保留当前位置；并按贴边状态切换透明度。 */
    private void dockToEdge() {
        int size = ballParams.width;
        int maxX = getResources().getDisplayMetrics().widthPixels - size;
        int snap = dp(SNAP_EDGE_DP);
        if (ballParams.x <= snap) {
            ballParams.x = 0;
        } else if (ballParams.x >= maxX - snap) {
            ballParams.x = maxX;
        }
        clampPosition();
        nudgeAwayFromRecordCapsule();
        try {
            wm.updateViewLayout(ball, ballParams);
        } catch (Exception ignored) {
        }
        applyDockAlpha();
    }

    /** 根据当前是否贴边切换透明度：贴边 30%，中部停留 50%。 */
    private void applyDockAlpha() {
        if (ball == null) return;
        int size = ballParams.width;
        int maxX = getResources().getDisplayMetrics().widthPixels - size;
        int edge = dp(DOCK_EDGE_DP);
        boolean docked = ballParams.x <= edge || ballParams.x >= maxX - edge;
        ball.setAlpha(docked ? ALPHA_DOCKED : ALPHA_NORMAL);
    }

    private void savePosition() {
        prefs.edit()
                .putInt(CaptureController.KEY_BALL_X, ballParams.x)
                .putInt(CaptureController.KEY_BALL_Y, ballParams.y)
                .apply();
    }

    // ---------------- 截图 ----------------

    private void triggerCapture(int mode) {
        if (capturing) return;
        if (!CaptureController.isReady(this)) {
            Toast.makeText(this, R.string.need_authorize, Toast.LENGTH_LONG).show();
            CaptureController.notifyResult(this, getString(R.string.app_name),
                    getString(R.string.need_authorize));
            openMain();
            return;
        }
        CaptureController.playShutter(this);
        capturing = true;
        removeMenu();
        // 先隐藏悬浮球，等画面合成刷新后再截，避免把球截进图里
        ball.setVisibility(View.INVISIBLE);
        handler.postDelayed(() -> CaptureController.capture(getApplicationContext(), mode,
                new CaptureController.Callback() {
                    @Override
                    public void onDone(int savedCount, String message, android.net.Uri shareUri) {
                        capturing = false;
                        showBallAndAvoid();
                        if (!getString(R.string.capture_success).equals(message)) {
                            Toast.makeText(FloatingBallService.this, message, Toast.LENGTH_SHORT).show();
                        }
                        CaptureController.notifyResult(FloatingBallService.this,
                                getString(R.string.app_name), message);
                        ShareBubble.show(FloatingBallService.this, shareUri);
                    }

                    @Override
                    public void onError(String message) {
                        capturing = false;
                        showBallAndAvoid();
                        Toast.makeText(FloatingBallService.this, message, Toast.LENGTH_LONG).show();
                        CaptureController.notifyResult(FloatingBallService.this,
                                getString(R.string.app_name), message);
                    }
                }), 200);
    }

    private void openMain() {
        Intent i = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        startActivity(i);
    }

    // ---------------- 长按菜单 ----------------

    private void showMenu() {
        if (menu != null) {
            removeMenu();
            return;
        }
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xF2132234);
        bg.setCornerRadius(dp(14));
        bg.setStroke(dp(1), 0x556BE4CA);
        box.setBackground(bg);
        int pad = dp(6);
        box.setPadding(pad, pad, pad, pad);

        addMenuItem(box, R.string.menu_both, v -> {
            prefs.edit().putInt(CaptureController.KEY_MODE, CaptureController.MODE_BOTH).apply();
            notifyModeChanged();
            removeMenu();
            triggerCapture(CaptureController.MODE_BOTH);
        });
        addMenuItem(box, R.string.menu_main, v -> {
            prefs.edit().putInt(CaptureController.KEY_MODE, CaptureController.MODE_MAIN).apply();
            notifyModeChanged();
            removeMenu();
            triggerCapture(CaptureController.MODE_MAIN);
        });
        addMenuItem(box, R.string.menu_sub, v -> {
            prefs.edit().putInt(CaptureController.KEY_MODE, CaptureController.MODE_SUB).apply();
            notifyModeChanged();
            removeMenu();
            triggerCapture(CaptureController.MODE_SUB);
        });
        addDivider(box);
        boolean realLight = CaptureController.isRealLight(this);
        addToggleMenuItem(box, R.string.menu_real_light, realLight, v -> {
            boolean enabled = !CaptureController.isRealLight(FloatingBallService.this);
            CaptureController.setRealLight(FloatingBallService.this, enabled);
            removeMenu();
            Toast.makeText(FloatingBallService.this,
                    enabled ? R.string.real_light_on : R.string.real_light_off,
                    Toast.LENGTH_SHORT).show();
        });
        addMenuItem(box, R.string.menu_settings, v -> {
            removeMenu();
            openMain();
        });
        addMenuItem(box, R.string.menu_close_ball, v -> {
            prefs.edit().putBoolean(CaptureController.KEY_BALL, false).apply();
            removeMenu();
            notifyBallStateChanged();
            // 先同步关掉看门狗再停服务，避免关闭后又被兜底拉起
            new Thread(() -> {
                CaptureController.setBallWatchdog(getApplicationContext(), false);
                handler.post(this::stopSelf);
            }, "ball-watchdog-off").start();
        });

        int menuW = dp(168);
        menuParams = new WindowManager.LayoutParams(
                menuW,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        menuParams.gravity = Gravity.TOP | Gravity.START;
        // 菜单出现在球的上方偏左，避免超出屏幕
        menuParams.x = Math.max(dp(8), Math.min(ballParams.x,
                getResources().getDisplayMetrics().widthPixels - menuW - dp(8)));
        menuParams.y = Math.max(dp(8), ballParams.y - dp(260));

        // 先加全屏透明遮罩（z-order 在悬浮球之上、菜单之下）：
        // 菜单窗口带 FLAG_NOT_TOUCH_MODAL，边界外的触摸会穿透；由遮罩接收这些触摸，
        // 点菜单外任意位置即关闭菜单并消费事件，避免穿透到下层 App / 游戏。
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
            // 菜单打开期间遮罩消费全部触摸；在按下瞬间关闭菜单（点外部关闭）
            if (ev.getAction() == MotionEvent.ACTION_DOWN) {
                removeMenu();
            }
            return true;
        });
        try {
            wm.addView(menuScrim, scrimParams);
        } catch (Exception e) {
            menuScrim = null;
        }

        menu = box;
        try {
            wm.addView(menu, menuParams);
        } catch (Exception e) {
            menu = null;
            Toast.makeText(this, R.string.overlay_need, Toast.LENGTH_LONG).show();
        }
    }

    private void addMenuItem(LinearLayout box, int textRes, View.OnClickListener l) {
        TextView tv = new TextView(this);
        tv.setText(textRes);
        tv.setTextColor(0xFFE8EEF5);
        tv.setTextSize(15);
        tv.setPadding(dp(16), dp(12), dp(16), dp(12));
        tv.setOnClickListener(l);
        tv.setBackgroundColor(0x00000000);
        box.addView(tv, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
    }

    /** code-20261224-13：带右侧 ✓ 的开关行（「真实光源」）；点击切换后关闭菜单。 */
    private void addToggleMenuItem(LinearLayout box, int textRes, boolean checked, View.OnClickListener l) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(16), dp(12), dp(16), dp(12));
        row.setClickable(true);
        row.setFocusable(true);
        row.setOnClickListener(l);

        TextView title = new TextView(this);
        title.setText(textRes);
        title.setTextColor(0xFFE8EEF5);
        title.setTextSize(15);
        row.addView(title, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        if (checked) {
            TextView check = new TextView(this);
            check.setText("✓");
            check.setTextColor(0xFF6BE4CA);
            check.setTextSize(16);
            row.addView(check, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT));
        }
        box.addView(row, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
    }

    private void addDivider(LinearLayout box) {
        View line = new View(this);
        line.setBackgroundColor(0x33FFFFFF);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(1));
        lp.leftMargin = dp(10);
        lp.rightMargin = dp(10);
        box.addView(line, lp);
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

    // ---------------- 前台服务通知 ----------------

    private void startForegroundCompat() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(CHANNEL,
                    getString(R.string.ball_channel), NotificationManager.IMPORTANCE_LOW);
            ch.setDescription(getString(R.string.ball_channel_desc));
            nm.createNotificationChannel(ch);
        }

        Intent open = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        Notification n = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_ball)
                .setContentTitle(getString(R.string.ball_notif_title))
                .setContentText(getString(R.string.ball_notif_text))
                .setOngoing(true)
                .setContentIntent(pi)
                .build();

        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, n,
                    android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIF_ID, n);
        }
    }
}
