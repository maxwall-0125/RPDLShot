package io.github.maxwall.rpdlshot;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;

import rikka.shizuku.Shizuku;

/**
 * 主界面：Shizuku 授权状态、截图模式、带壳合成开关、悬浮球开关、提示音、一键截图、磁贴引导。
 * 布局：上方可滚动设置区 + 底部固定的“立即截图”按钮，保证主操作始终可见。
 * 桌面长按图标快捷方式 rpdl://capture 可直接触发截图（含应用已在前台的 onNewIntent 情况）。
 */
public class MainActivity extends Activity {

    private static final int REQ_SHIZUKU = 1001;
    private static final int REQ_NOTIF = 1002;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private TextView statusView;
    private Button shizukuBtn;
    private Switch ballSwitch;
    private Switch soundSwitch;
    private Switch frameSwitch;
    private Switch frameOnlySwitch;
    private Switch autoUpdateSwitch;
    private Button checkUpdateBtn;
    private RadioGroup modeGroup;
    private RadioGroup colorGroup;

    // 应用内更新状态
    private AlertDialog downloadDialog;
    private ProgressBar downloadProgress;
    private TextView downloadText;
    private UpdateInfo pendingUpdate;
    private boolean checkingUpdate = false;
    private boolean autoCheckDone = false;

    /** 外壳颜色卡片底色（与 strings 的 colors 数组、FrameComposer 资产顺序一致）。 */
    private static final int[] COLOR_CARD_BG = {
            0xFFD6D1CC, // 0 灰彩（原 16Bit）浅暖灰
            0xFF2B2C31, // 1 黑色 深炭灰
            0xFF5E62A8, // 2 紫色（原 GC）靛蓝紫（按官方渲染图校准后的外壳主色加深版）
            0xFF6E4E86, // 3 紫透 烟熏紫（半透明紫水晶壳）
            0xFF3E7A74  // 4 蓝透 冰青绿（半透明冰蓝水晶壳）
    };
    /** 卡片文字色：浅底用深字、深底用白字，保证对比度。 */
    private static final int[] COLOR_CARD_TEXT = {
            0xFF2A2A2E,
            0xFFFFFFFF,
            0xFFFFFFFF,
            0xFFFFFFFF,
            0xFFFFFFFF
    };

    private boolean pendingCapture = false;
    private boolean resumed = false;
    private boolean permissionRequesting = false;

    private final Shizuku.OnRequestPermissionResultListener permListener =
            (requestCode, grantResult) -> {
                permissionRequesting = false;
                if (grantResult == PackageManager.PERMISSION_GRANTED) {
                    refreshStatus();
                    if (pendingCapture) {
                        pendingCapture = false;
                        handler.postDelayed(this::doCapture, 200);
                    }
                } else {
                    Toast.makeText(this, R.string.permission, Toast.LENGTH_LONG).show();
                }
            };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Shizuku.addRequestPermissionResultListener(permListener);

        // 桌面快捷方式：rpdl://capture
        handleCaptureIntent(getIntent());

        buildUi();
        requestNotificationPermissionIfNeeded();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        // singleTop 下应用已在前台时，快捷方式 intent 走这里
        handleCaptureIntent(intent);
        // 已在前台时系统不会再回调 onResume，这里直接消费；
        // 若当前在后台（resumed=false），则交给随后的 onResume 处理，避免重复。
        if (resumed) {
            consumePendingCapture();
        }
    }

    private void handleCaptureIntent(Intent intent) {
        if (intent != null && "rpdl".equals(intent.getScheme())
                && "capture".equals(intent.getData() == null ? null : intent.getData().getHost())) {
            pendingCapture = true;
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        refreshStatus();
        syncBallSwitch();
        syncFrameSwitch();
        syncModeGroup();
        syncFrameOnlySwitch();
        // 悬浮球菜单等外部途径改过模式时，实时同步本界面单选框
        FloatingBallService.modeChangedListener = this::syncModeGroup;
        ensureBallService();
        consumePendingCapture();
        maybeAutoCheckUpdate();
    }

    @Override
    protected void onPause() {
        super.onPause();
        resumed = false;
        // 界面不可见时不接收模式变化回调，避免持有 Activity
        FloatingBallService.modeChangedListener = null;
    }

    /**
     * 消费一次“待截图”请求（桌面快捷方式 / 外部 VIEW intent）。
     * 已授权则延迟截图；服务在但未授权则发起授权（回调里继续）；Shizuku 未运行则提示并保留请求。
     * pendingCapture 是单一闸门，保证 onNewIntent 与 onResume 不会重复触发。
     */
    private void consumePendingCapture() {
        if (!pendingCapture) {
            return;
        }
        if (Shizuku.pingBinder()
                && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
            pendingCapture = false;
            // 等界面就绪后直接截图
            handler.postDelayed(this::doCapture, 300);
        } else if (Shizuku.pingBinder()) {
            // 服务在运行但未授权：发起授权，授权回调里继续截图
            if (!permissionRequesting) {
                permissionRequesting = true;
                Shizuku.requestPermission(REQ_SHIZUKU);
            }
        } else {
            // Shizuku 未运行：提示用户先启动，保留 pendingCapture 待返回后继续
            Toast.makeText(this, R.string.start, Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onDestroy() {
        Shizuku.removeRequestPermissionResultListener(permListener);
        handler.removeCallbacksAndMessages(null);
        dismissDownloadDialog();
        super.onDestroy();
    }

    private void buildUi() {
        int pad = dp(20);

        // 根布局：纵向，上方滚动区 weight=1，底部固定按钮
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF132234);

        // ---------- 可滚动设置区 ----------
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(pad, dp(16), pad, pad);

        TextView title = new TextView(this);
        title.setText(R.string.title);
        title.setTextColor(0xFF6BE4CA);
        title.setTextSize(23);
        panel.addView(title);

        statusView = new TextView(this);
        statusView.setTextSize(15);
        statusView.setPadding(0, dp(8), 0, dp(4));
        panel.addView(statusView);

        shizukuBtn = new Button(this);
        shizukuBtn.setText(R.string.shizuku_action);
        shizukuBtn.setOnClickListener(v -> onShizukuButton());
        panel.addView(shizukuBtn, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(46)));

        // 模式
        TextView modeLabel = sectionLabel(R.string.mode_label);
        panel.addView(modeLabel);
        modeGroup = new RadioGroup(this);
        modeGroup.setOrientation(RadioGroup.VERTICAL);
        String[] modes = getResources().getStringArray(R.array.modes);
        int currentMode = CaptureController.getMode(this);
        for (int i = 0; i < modes.length; i++) {
            RadioButton rb = new RadioButton(this);
            rb.setId(i);
            rb.setText(modes[i]);
            rb.setTextSize(17);
            rb.setTextColor(0xFFE8EEF5);
            rb.setChecked(i == currentMode);
            modeGroup.addView(rb);
        }
        modeGroup.setOnCheckedChangeListener((g, id) -> {
            getSharedPreferences(CaptureController.PREFS, 0)
                    .edit().putInt(CaptureController.KEY_MODE, id).apply();
            syncFrameOnlySwitch();
        });
        panel.addView(modeGroup);

        // 带壳合成（仅“上下双屏”模式生效）
        frameSwitch = new Switch(this);
        frameSwitch.setText(R.string.frame_switch);
        frameSwitch.setTextSize(17);
        frameSwitch.setTextColor(0xFFE8EEF5);
        frameSwitch.setPadding(0, dp(8), 0, 0);
        frameSwitch.setChecked(getSharedPreferences(CaptureController.PREFS, 0)
                .getBoolean(CaptureController.KEY_FRAME, true));
        frameSwitch.setOnCheckedChangeListener((b, on) -> {
            getSharedPreferences(CaptureController.PREFS, 0)
                    .edit().putBoolean(CaptureController.KEY_FRAME, on).apply();
            syncFrameOnlySwitch();
        });
        panel.addView(frameSwitch);

        TextView frameHint = new TextView(this);
        frameHint.setText(R.string.frame_hint);
        frameHint.setTextSize(13);
        frameHint.setTextColor(0xFF9FB3C8);
        frameHint.setPadding(0, dp(2), 0, 0);
        frameHint.setLineSpacing(dp(2), 1f);
        panel.addView(frameHint);

        // 外壳颜色（仅“上下双屏 + 带壳合成”开启时可操作）：色块卡片单选
        TextView colorLabel = sectionLabel(R.string.color_label);
        panel.addView(colorLabel);

        colorGroup = new RadioGroup(this);
        colorGroup.setOrientation(RadioGroup.HORIZONTAL);
        String[] colorNames = getResources().getStringArray(R.array.colors);
        int currentColor = CaptureController.getColor(this);
        for (int i = 0; i < colorNames.length; i++) {
            RadioButton rb = new RadioButton(this);
            rb.setId(i);
            rb.setText(colorNames[i]);
            rb.setTextSize(12);
            rb.setGravity(Gravity.CENTER);
            rb.setSingleLine(true);
            rb.setButtonDrawable(null);
            rb.setMinWidth(0);
            rb.setPadding(0, dp(7), 0, dp(7));
            RadioGroup.LayoutParams clp = new RadioGroup.LayoutParams(0, dp(48), 1f);
            clp.setMargins(dp(3), 0, dp(3), 0);
            colorGroup.addView(rb, clp);
            rb.setChecked(i == currentColor);
        }
        colorGroup.setOnCheckedChangeListener((g, id) -> {
            getSharedPreferences(CaptureController.PREFS, 0)
                    .edit().putInt(CaptureController.KEY_COLOR, id).apply();
            updateColorCards();
        });
        panel.addView(colorGroup);

        TextView colorHint = new TextView(this);
        colorHint.setText(R.string.color_hint);
        colorHint.setTextSize(12);
        colorHint.setTextColor(0xFF9FB3C8);
        colorHint.setPadding(0, dp(4), 0, 0);
        colorHint.setLineSpacing(dp(2), 1f);
        panel.addView(colorHint);
        updateColorCards();

        // 仅保留带壳合成图（仅“上下双屏 + 带壳合成”开启时可操作）
        frameOnlySwitch = new Switch(this);
        frameOnlySwitch.setText(R.string.frame_only_switch);
        frameOnlySwitch.setTextSize(17);
        frameOnlySwitch.setTextColor(0xFFE8EEF5);
        frameOnlySwitch.setPadding(0, dp(8), 0, 0);
        frameOnlySwitch.setChecked(getSharedPreferences(CaptureController.PREFS, 0)
                .getBoolean(CaptureController.KEY_FRAME_ONLY, false));
        frameOnlySwitch.setOnCheckedChangeListener((b, on) ->
                getSharedPreferences(CaptureController.PREFS, 0)
                        .edit().putBoolean(CaptureController.KEY_FRAME_ONLY, on).apply());
        panel.addView(frameOnlySwitch);

        TextView frameOnlyHint = new TextView(this);
        frameOnlyHint.setText(R.string.frame_only_hint);
        frameOnlyHint.setTextSize(13);
        frameOnlyHint.setTextColor(0xFF9FB3C8);
        frameOnlyHint.setPadding(0, dp(2), 0, 0);
        frameOnlyHint.setLineSpacing(dp(2), 1f);
        panel.addView(frameOnlyHint);

        // 悬浮球
        ballSwitch = new Switch(this);
        ballSwitch.setText(R.string.ball_switch);
        ballSwitch.setTextSize(17);
        ballSwitch.setTextColor(0xFFE8EEF5);
        ballSwitch.setPadding(0, dp(12), 0, 0);
        // 先按当前状态初始化再挂监听：避免 onResume 的 syncBallSwitch 程序化 setChecked
        // 触发 onBallToggle，导致冷启动（桌面快捷方式/深链截图）时误弹“悬浮球已开启”Toast 被截入。
        boolean ballEnabledInit = getSharedPreferences(CaptureController.PREFS, 0)
                .getBoolean(CaptureController.KEY_BALL, false);
        ballSwitch.setChecked(ballEnabledInit && Settings.canDrawOverlays(this));
        ballSwitch.setOnCheckedChangeListener(this::onBallToggle);
        panel.addView(ballSwitch);

        TextView overlayHint = new TextView(this);
        overlayHint.setText(R.string.overlay_hint);
        overlayHint.setTextSize(13);
        overlayHint.setTextColor(0xFF9FB3C8);
        overlayHint.setPadding(0, dp(2), 0, 0);
        panel.addView(overlayHint);

        // 提示音
        soundSwitch = new Switch(this);
        soundSwitch.setText(R.string.sound_switch);
        soundSwitch.setTextSize(17);
        soundSwitch.setTextColor(0xFFE8EEF5);
        soundSwitch.setPadding(0, dp(12), 0, 0);
        soundSwitch.setChecked(getSharedPreferences(CaptureController.PREFS, 0)
                .getBoolean(CaptureController.KEY_SOUND, true));
        soundSwitch.setOnCheckedChangeListener((b, on) ->
                getSharedPreferences(CaptureController.PREFS, 0)
                        .edit().putBoolean(CaptureController.KEY_SOUND, on).apply());
        panel.addView(soundSwitch);

        // 磁贴引导
        TextView tileLabel = sectionLabel(R.string.tile_section);
        panel.addView(tileLabel);
        TextView tileHint = new TextView(this);
        tileHint.setText(R.string.tile_hint);
        tileHint.setTextSize(14);
        tileHint.setTextColor(0xFFC9D6E2);
        tileHint.setLineSpacing(dp(3), 1f);
        panel.addView(tileHint);

        // 保存位置
        TextView dirHint = new TextView(this);
        dirHint.setText(R.string.save_dir_hint);
        dirHint.setTextSize(13);
        dirHint.setTextColor(0xFF8FA6BC);
        dirHint.setPadding(0, dp(14), 0, 0);
        panel.addView(dirHint);

        // ---------- 应用内更新 ----------
        TextView updateLabel = sectionLabel(R.string.update_section);
        panel.addView(updateLabel);

        TextView versionView = new TextView(this);
        versionView.setTextSize(13);
        versionView.setTextColor(0xFF9FB3C8);
        versionView.setText(getString(R.string.update_version_label,
                BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE));
        panel.addView(versionView);

        autoUpdateSwitch = new Switch(this);
        autoUpdateSwitch.setText(R.string.update_auto_switch);
        autoUpdateSwitch.setTextSize(17);
        autoUpdateSwitch.setTextColor(0xFFE8EEF5);
        autoUpdateSwitch.setPadding(0, dp(8), 0, 0);
        autoUpdateSwitch.setChecked(getSharedPreferences(CaptureController.PREFS, 0)
                .getBoolean(CaptureController.KEY_AUTO_UPDATE, true));
        autoUpdateSwitch.setOnCheckedChangeListener((b, on) ->
                getSharedPreferences(CaptureController.PREFS, 0)
                        .edit().putBoolean(CaptureController.KEY_AUTO_UPDATE, on).apply());
        panel.addView(autoUpdateSwitch);

        checkUpdateBtn = new Button(this);
        checkUpdateBtn.setText(R.string.update_check_button);
        checkUpdateBtn.setOnClickListener(v -> checkForUpdate(true));
        panel.addView(checkUpdateBtn, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(46)));

        ScrollView scroll = new ScrollView(this);
        scroll.addView(panel);
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        root.addView(scroll, scrollLp);

        // ---------- 底部固定：立即截图 ----------
        Button captureBtn = new Button(this);
        captureBtn.setText(R.string.capture_now);
        captureBtn.setTextSize(19);
        captureBtn.setTextColor(Color.WHITE);
        GradientDrawable btnBg = new GradientDrawable();
        btnBg.setCornerRadius(dp(12));
        btnBg.setColor(0xFF1F8A7A);
        captureBtn.setBackground(btnBg);
        captureBtn.setOnClickListener(v -> doCapture());

        LinearLayout bottomBar = new LinearLayout(this);
        bottomBar.setOrientation(LinearLayout.VERTICAL);
        bottomBar.setPadding(pad, dp(10), pad, dp(14));
        bottomBar.setBackgroundColor(0xFF132234);
        bottomBar.addView(captureBtn, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(54)));
        root.addView(bottomBar, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        setContentView(root);
    }

    private TextView sectionLabel(int textRes) {
        TextView tv = new TextView(this);
        tv.setText(textRes);
        tv.setTextSize(16);
        tv.setTextColor(0xFF6BE4CA);
        tv.setPadding(0, dp(12), 0, dp(6));
        return tv;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private void requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF);
        }
    }

    private void refreshStatus() {
        boolean running = Shizuku.pingBinder();
        boolean granted = running && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
        if (!running) {
            statusView.setText(R.string.status_off);
            statusView.setTextColor(0xFFFF8A80);
            shizukuBtn.setText(R.string.shizuku_start);
            shizukuBtn.setVisibility(View.VISIBLE);
        } else if (!granted) {
            statusView.setText(R.string.status_no_perm);
            statusView.setTextColor(0xFFFFD166);
            shizukuBtn.setText(R.string.shizuku_grant);
            shizukuBtn.setVisibility(View.VISIBLE);
        } else {
            statusView.setText(R.string.status_ready);
            statusView.setTextColor(0xFF7EE0A8);
            shizukuBtn.setVisibility(View.GONE);
        }
    }

    private void onShizukuButton() {
        if (!Shizuku.pingBinder()) {
            // 尝试打开 Shizuku 应用；若未安装则提示
            Intent intent = getPackageManager().getLaunchIntentForPackage("moe.shizuku.privileged.api");
            if (intent != null) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(intent);
                Toast.makeText(this, R.string.start_shizuku_tip, Toast.LENGTH_LONG).show();
            } else {
                Toast.makeText(this, R.string.shizuku_not_installed, Toast.LENGTH_LONG).show();
            }
        } else if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
            Shizuku.requestPermission(REQ_SHIZUKU);
        }
    }

    private void syncBallSwitch() {
        boolean overlay = Settings.canDrawOverlays(this);
        boolean enabled = getSharedPreferences(CaptureController.PREFS, 0)
                .getBoolean(CaptureController.KEY_BALL, false);
        if (ballSwitch != null) {
            ballSwitch.setChecked(enabled && overlay);
        }
    }

    /** 同步“带壳合成”开关（当前仅主界面可改，保留同步以覆盖进程重建等场景）。 */
    private void syncFrameSwitch() {
        if (frameSwitch != null) {
            frameSwitch.setChecked(getSharedPreferences(CaptureController.PREFS, 0)
                    .getBoolean(CaptureController.KEY_FRAME, true));
        }
    }

    /**
     * 同步“仅保留带壳图”开关：仅在「上下双屏 + 带壳合成开启」时可操作；
     * 条件不满足时禁用并灰化（prefs 保留用户选择，条件恢复后自动生效；CaptureController 也会二次兜底）。
     */
    private void syncFrameOnlySwitch() {
        if (frameOnlySwitch == null) {
            return;
        }
        boolean frameOn = getSharedPreferences(CaptureController.PREFS, 0)
                .getBoolean(CaptureController.KEY_FRAME, true);
        int mode = CaptureController.getMode(this);
        boolean available = frameOn && mode == CaptureController.MODE_BOTH;
        frameOnlySwitch.setEnabled(available);
        frameOnlySwitch.setAlpha(available ? 1f : 0.45f);
        frameOnlySwitch.setChecked(getSharedPreferences(CaptureController.PREFS, 0)
                .getBoolean(CaptureController.KEY_FRAME_ONLY, false));
        // 颜色选择器的可用条件与“仅保留带壳图”完全一致，一并联动
        syncColorGroup();
    }

    /** 刷新外壳颜色卡片的底色 / 描边 / 文字色（选中态与禁用态）。 */
    private void updateColorCards() {
        if (colorGroup == null) {
            return;
        }
        int checked = colorGroup.getCheckedRadioButtonId();
        boolean enabled = colorGroup.isEnabled();
        for (int i = 0; i < colorGroup.getChildCount(); i++) {
            RadioButton rb = (RadioButton) colorGroup.getChildAt(i);
            boolean selected = (i == checked);
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(10));
            bg.setColor(COLOR_CARD_BG[i]);
            if (selected) {
                bg.setStroke(dp(2), 0xFF6BE4CA);
            } else {
                bg.setStroke(dp(1), 0x66FFFFFF);
            }
            rb.setBackground(bg);
            rb.setTextColor(COLOR_CARD_TEXT[i]);
            rb.setAlpha(enabled ? 1f : 0.4f);
        }
    }

    /**
     * 同步外壳颜色选择器的可用状态：仅「上下双屏 + 带壳合成开启」时可改；
     * 条件不满足时禁用并灰化（prefs 保留选择，条件恢复后自动生效；CaptureController 合成时也会兜底）。
     */
    private void syncColorGroup() {
        if (colorGroup == null) {
            return;
        }
        boolean frameOn = getSharedPreferences(CaptureController.PREFS, 0)
                .getBoolean(CaptureController.KEY_FRAME, true);
        boolean available = frameOn && CaptureController.getMode(this) == CaptureController.MODE_BOTH;
        colorGroup.setEnabled(available);
        for (int i = 0; i < colorGroup.getChildCount(); i++) {
            colorGroup.getChildAt(i).setEnabled(available);
        }
        updateColorCards();
    }

    /** 让模式单选框与 prefs 中的真实模式保持一致（悬浮球菜单等外部途径可能改过模式）。 */
    private void syncModeGroup() {
        if (modeGroup == null) {
            return;
        }
        int mode = CaptureController.getMode(this);
        if (mode == CaptureController.MODE_BOTH
                || mode == CaptureController.MODE_MAIN
                || mode == CaptureController.MODE_SUB) {
            modeGroup.check(mode);
        }
    }

    /**
     * 自愈：若用户此前开启过悬浮球且仍有悬浮窗权限，确保服务在运行。
     * 覆盖安装、系统回收服务或重启后首次打开 App 时球会自动恢复，
     * 避免“开关显示开、悬浮球却不在”。服务已在运行时 startService 仅回调
     * onStartCommand（幂等，不会重复 addView）。
     */
    private void ensureBallService() {
        boolean enabled = getSharedPreferences(CaptureController.PREFS, 0)
                .getBoolean(CaptureController.KEY_BALL, false);
        if (!enabled || !Settings.canDrawOverlays(this)) {
            return;
        }
        Intent svc = new Intent(this, FloatingBallService.class);
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                startForegroundService(svc);
            } else {
                startService(svc);
            }
        } catch (Exception ignored) {
            // 个别 ROM 限制后台启动前台服务；用户可在主界面手动拨一次开关
        }
    }

    private void onBallToggle(CompoundButton button, boolean on) {
        if (on) {
            if (!Settings.canDrawOverlays(this)) {
                // 先去授予悬浮窗权限，回来后 onResume 再同步
                Intent intent = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName()));
                try {
                    startActivity(intent);
                } catch (Exception e) {
                    Toast.makeText(this, R.string.overlay_manual, Toast.LENGTH_LONG).show();
                }
                button.setChecked(false);
                return;
            }
            getSharedPreferences(CaptureController.PREFS, 0)
                    .edit().putBoolean(CaptureController.KEY_BALL, true).apply();
            Intent svc = new Intent(this, FloatingBallService.class);
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(svc);
            else startService(svc);
            Toast.makeText(this, R.string.ball_on_tip, Toast.LENGTH_SHORT).show();
        } else {
            getSharedPreferences(CaptureController.PREFS, 0)
                    .edit().putBoolean(CaptureController.KEY_BALL, false).apply();
            stopService(new Intent(this, FloatingBallService.class));
        }
    }

    /** 点“立即截图”：先退到后台，避免把本界面截进去，延迟后截图。 */
    private void doCapture() {
        if (!Shizuku.pingBinder()) {
            Toast.makeText(this, R.string.start, Toast.LENGTH_LONG).show();
            refreshStatus();
            return;
        }
        if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
            pendingCapture = true;
            Shizuku.requestPermission(REQ_SHIZUKU);
            return;
        }
        moveTaskToBack(true);
        // 悬浮球是全局 overlay，不会随 Activity 退后台而消失，截图前先隐藏，避免被截入主屏
        FloatingBallService.setBallHidden(true);
        handler.postDelayed(() -> CaptureController.capture(getApplicationContext(),
                new CaptureController.Callback() {
                    @Override
                    public void onDone(int savedCount, String message) {
                        FloatingBallService.setBallHidden(false);
                        Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show();
                    }

                    @Override
                    public void onError(String message) {
                        FloatingBallService.setBallHidden(false);
                        Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show();
                    }
                }), 550);
    }

    // ==================== 应用内更新 ====================

    /** 启动时按开关静默检查一次；有更新才弹窗，无更新 / 失败不打扰。 */
    private void maybeAutoCheckUpdate() {
        if (autoCheckDone) return;
        boolean auto = getSharedPreferences(CaptureController.PREFS, 0)
                .getBoolean(CaptureController.KEY_AUTO_UPDATE, true);
        if (!auto) return;
        autoCheckDone = true;
        handler.postDelayed(() -> checkForUpdate(false), 800);
    }

    private void checkForUpdate(boolean manual) {
        if (checkingUpdate) return;
        checkingUpdate = true;
        UpdateChecker.check(this, new UpdateChecker.Callback() {
            @Override
            public void onUpdateAvailable(UpdateInfo info) {
                checkingUpdate = false;
                pendingUpdate = info;
                showUpdateAvailable(info);
            }

            @Override
            public void onUpToDate() {
                checkingUpdate = false;
                if (manual) {
                    Toast.makeText(MainActivity.this, R.string.update_latest, Toast.LENGTH_SHORT).show();
                }
            }

            @Override
            public void onError(String message) {
                checkingUpdate = false;
                if (manual) {
                    Toast.makeText(MainActivity.this, R.string.update_check_failed, Toast.LENGTH_LONG).show();
                }
            }
        });
    }

    private void showUpdateAvailable(UpdateInfo info) {
        String title = getString(R.string.update_new_title, info.versionName);
        String msg = info.notes == null || info.notes.isEmpty() ? "" : info.notes;
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(msg)
                .setCancelable(true)
                .setPositiveButton(R.string.update_now, (d, w) -> startDownload(info))
                .setNegativeButton(R.string.update_later, null)
                .show();
    }

    private void startDownload(UpdateInfo info) {
        showDownloadDialog();
        ApkDownloader.download(this, info, new ApkDownloader.Callback() {
            @Override
            public void onProgress(long downloaded, long total) {
                if (downloadProgress != null) {
                    long totalSafe = total > 0 ? total : 100;
                    downloadProgress.setMax((int) totalSafe);
                    downloadProgress.setProgress((int) Math.min(downloaded, totalSafe));
                    int kbD = (int) (downloaded / 1024);
                    int kbT = (int) (total / 1024);
                    downloadText.setText(getString(R.string.update_download_progress, kbD, kbT));
                }
            }

            @Override
            public void onSuccess(File apk) {
                dismissDownloadDialog();
                installUpdate(apk);
            }

            @Override
            public void onError(String message) {
                dismissDownloadDialog();
                Toast.makeText(MainActivity.this, R.string.update_download_failed, Toast.LENGTH_LONG).show();
            }
        });
    }

    private void installUpdate(File apk) {
        UpdateInstaller.install(this, apk, new UpdateInstaller.Callback() {
            @Override
            public void onSilentSuccess() {
                Toast.makeText(MainActivity.this, R.string.update_silent_success, Toast.LENGTH_LONG).show();
            }

            @Override
            public void onFallbackToSystem(File apkFile) {
                UpdateInstaller.launchSystemInstaller(MainActivity.this, apkFile);
            }

            @Override
            public void onError(String message) {
                Toast.makeText(MainActivity.this, R.string.update_install_failed, Toast.LENGTH_LONG).show();
            }
        });
    }

    private void showDownloadDialog() {
        dismissDownloadDialog();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(16), dp(20), dp(8));
        downloadProgress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        downloadProgress.setMax(100);
        downloadText = new TextView(this);
        downloadText.setPadding(0, dp(10), 0, 0);
        downloadText.setText(R.string.update_downloading);
        box.addView(downloadProgress);
        box.addView(downloadText);
        downloadDialog = new AlertDialog.Builder(this)
                .setTitle(R.string.update_downloading)
                .setView(box)
                .setCancelable(false)
                .show();
    }

    private void dismissDownloadDialog() {
        if (downloadDialog != null && downloadDialog.isShowing()) {
            downloadDialog.dismiss();
        }
        downloadDialog = null;
        downloadProgress = null;
        downloadText = null;
    }
}
