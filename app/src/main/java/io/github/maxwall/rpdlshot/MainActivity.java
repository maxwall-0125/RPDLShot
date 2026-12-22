package io.github.maxwall.rpdlshot;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.content.res.ResourcesCompat;

import java.io.File;

import rikka.shizuku.Shizuku;

/**
 * 主界面：Shizuku 授权状态、截图模式、带壳合成开关、悬浮球开关、提示音、一键截图、磁贴引导。
 * 布局：浅色卡片分组，上方可滚动设置区 + 底部固定的“立即截图”按钮，保证主操作始终可见。
 * 桌面长按图标快捷方式 rpdl://capture 可直接触发截图（含应用已在前台的 onNewIntent 情况）。
 */
public class MainActivity extends Activity {

    private static final int REQ_SHIZUKU = 1001;
    private static final int REQ_NOTIF = 1002;

    // ---------- 浅色主题配色 ----------
    private static final int BG_ROOT        = 0xFFF1F3F7; // 页面背景
    private static final int CARD_BG        = 0xFFFFFFFF; // 卡片白
    private static final int CARD_STROKE    = 0xFFE3E7EE; // 卡片描边
    private static final int ROW_DIVIDER    = 0xFFECEFF3; // 行分隔线
    private static final int TEXT_TITLE     = 0xFF1A2230; // 标题 / 主文字
    private static final int TEXT_BODY      = 0xFF333D4D; // 正文
    private static final int TEXT_SUB       = 0xFF5C6675; // 副文字
    private static final int TEXT_HINT      = 0xFF8A93A3; // 弱标签 / 提示
    private static final int ACCENT         = 0xFF1F9E8C; // 强调青绿
    private static final int ACCENT_DARK    = 0xFF1F8F82;
    private static final int ACCENT_LIGHT   = 0xFF2BB3A3;
    private static final int UNCHECK_STROKE = 0xFFDDE3EA;
    private static final int STATE_OFF      = 0xFFE0564B;
    private static final int STATE_NO_PERM  = 0xFFE0A82E;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private TextView statusView;
    private LinearLayout statusRow;
    private TextView shizukuBtn;
    private Switch ballSwitch;
    private Switch soundSwitch;
    private Switch frameSwitch;
    private Switch frameOnlySwitch;
    private Switch autoUpdateSwitch;
    private Button checkUpdateBtn;
    private RadioGroup modeRow;
    private RadioGroup colorGroup;
    private TextView colorSoonView;
    /** 当前生效的外壳颜色（五种颜色均可选）。 */
    private int activeColor = 0;
    /** “待上线”提示自动隐藏。 */
    private final Runnable hideColorSoon = () -> {
        if (colorSoonView != null) colorSoonView.setVisibility(View.GONE);
    };

    // 应用内更新状态
    private AlertDialog downloadDialog;
    private ProgressBar downloadProgress;
    private TextView downloadText;
    private UpdateInfo pendingUpdate;
    private ApkDownloader.Task downloadTask;
    private boolean downloadInBackground = false;
    private static final int UPDATE_NOTIF_ID = 2003;
    private static final String UPDATE_CHANNEL = "update_download";
    private boolean checkingUpdate = false;
    private boolean autoCheckDone = false;

    /** 外壳颜色卡片底色（与 strings 的 colors 数组、FrameComposer 资产顺序一致）。 */
    private static final int[] COLOR_CARD_BG = {
            0xFFD6D1CC, // 0 灰彩（原 16Bit）浅暖灰
            0xFF2B2C31, // 1 黑色 深炭灰
            0xFF5E62A8, // 2 紫色（原 GC）靛蓝紫（按官方渲染图校准后的外壳主色加深版）
            0xFF7E6F8C, // 3 紫透 中深烟熏紫（半透明紫水晶壳主体）
            0xFFB4CDD2  // 4 蓝透 浅青灰（半透明冰蓝水晶壳主体）
    };
    /** 卡片文字色：浅底用深字、深底用白字，保证对比度。 */
    private static final int[] COLOR_CARD_TEXT = {
            0xFF2A2A2E,
            0xFFFFFFFF,
            0xFFFFFFFF,
            0xFFFFFFFF,
            0xFF2A2A2E
    };
    /** 透色外壳水晶渐变（TL→BR 高光→主体→暗部），仅紫透/蓝透使用。 */
    private static final int[][] COLOR_CARD_GRADIENT = {
            null, null, null,
            {0xFFA99BB7, 0xFF7E6F8C, 0xFF675977}, // 3 紫透
            {0xFFDCEEF0, 0xFFB4CDD2, 0xFF9DBFC6}  // 4 蓝透
    };
    /** 暂未上线的颜色（置 true 则置灰不可选，点击只在“外壳颜色”后提示“待上线”）；当前五种颜色均已上线。 */
    private static final boolean[] COLOR_COMING_SOON = {false, false, false, false, false};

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
        android.util.Log.i("RPDLShot", "internal=" + BuildStamp.CODE + " / " + BuildStamp.NOTE);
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

    // ==================== 界面构建 ====================

    private void buildUi() {
        int pad = dp(16);

        // 根布局：纵向 —— 通栏头部 + 双栏主体(weight=1) + 通栏主按钮，单屏不滚动
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG_ROOT);

        // ---------- 头部通栏：标题 + 状态徽章 ----------
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(pad, dp(6), pad, dp(2));

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);

        TextView title = new TextView(this);
        title.setText(R.string.app_name);
        title.setTextSize(19);
        title.setTextColor(TEXT_TITLE);
        title.setTypeface(loadPixelTypeface(), Typeface.BOLD);
        title.setTag("skip_body_font");
        left.addView(title);

        header.addView(left, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        // 头部右侧：状态文字 + 操作文字链，纯文字无背景、自然宽度不截断
        statusRow = new LinearLayout(this);
        statusRow.setOrientation(LinearLayout.HORIZONTAL);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);

        statusView = new TextView(this);
        statusView.setTextSize(14);
        statusView.setGravity(Gravity.CENTER_VERTICAL);
        statusRow.addView(statusView);

        shizukuBtn = new TextView(this);
        shizukuBtn.setText(R.string.shizuku_action);
        shizukuBtn.setTextColor(ACCENT);
        shizukuBtn.setTextSize(13);
        shizukuBtn.setGravity(Gravity.CENTER_VERTICAL);
        shizukuBtn.setOnClickListener(v -> onShizukuButton());
        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        btnLp.leftMargin = dp(8);
        statusRow.addView(shizukuBtn, btnLp);

        header.addView(statusRow);
        root.addView(header);

        // ---------- 双栏主体 ----------
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.HORIZONTAL);
        body.setPadding(pad, dp(2), pad, dp(2));

        LinearLayout leftCol = new LinearLayout(this);
        leftCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
        colLp.rightMargin = dp(5);
        leftCol.setLayoutParams(colLp);

        LinearLayout rightCol = new LinearLayout(this);
        rightCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams rightColLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
        rightColLp.leftMargin = dp(5);
        rightCol.setLayoutParams(rightColLp);

        root.addView(body, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        // ---------- 卡片：截图模式（横向三列） ----------
        LinearLayout modeCard = newCard();
        modeCard.addView(cardLabel(R.string.mode_label));
        modeRow = new RadioGroup(this);
        modeRow.setOrientation(RadioGroup.HORIZONTAL);
        modeRow.setGravity(Gravity.CENTER_VERTICAL);
        int[] modeIcons = {R.drawable.ic_mode_both, R.drawable.ic_mode_main, R.drawable.ic_mode_sub};
        String[] modes = getResources().getStringArray(R.array.modes);
        for (int i = 0; i < modes.length; i++) {
            RadioButton rb = new RadioButton(this);
            rb.setId(i);
            rb.setText(modes[i]);
            rb.setTextSize(13);
            rb.setTextColor(TEXT_SUB);
            rb.setGravity(Gravity.CENTER);
            rb.setSingleLine(true);
            rb.setButtonDrawable(null);
            rb.setCompoundDrawablesWithIntrinsicBounds(0, modeIcons[i], 0, 0);
            rb.setCompoundDrawablePadding(dp(5));
            rb.setPadding(0, dp(5), 0, dp(5));
            RadioGroup.LayoutParams mp = new RadioGroup.LayoutParams(0, dp(62), 1f);
            mp.setMargins(dp(4), 0, dp(4), 0);
            modeRow.addView(rb, mp);
            rb.setChecked(i == CaptureController.getMode(this));
        }
        modeRow.setOnCheckedChangeListener((g, id) -> {
            getSharedPreferences(CaptureController.PREFS, 0)
                    .edit().putInt(CaptureController.KEY_MODE, id).apply();
            syncFrameOnlySwitch();
            updateModeCards();
        });
        modeCard.addView(modeRow, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        LinearLayout.LayoutParams modeLp = colCardLp();
        modeLp.weight = 1.15f;
        leftCol.addView(modeCard, modeLp);

        // ---------- 卡片：带壳合成 ----------
        LinearLayout frameCard = newCard();
        frameSwitch = newSwitch(R.string.frame_switch);
        frameSwitch.setChecked(getSharedPreferences(CaptureController.PREFS, 0)
                .getBoolean(CaptureController.KEY_FRAME, true));
        frameSwitch.setOnCheckedChangeListener((b, on) -> {
            getSharedPreferences(CaptureController.PREFS, 0)
                    .edit().putBoolean(CaptureController.KEY_FRAME, on).apply();
            tintSwitch(frameSwitch, on);
            syncFrameOnlySwitch();
        });
        frameCard.addView(frameSwitch);

        frameCard.addView(divider());

        frameOnlySwitch = newSwitch(R.string.frame_only_switch);
        frameOnlySwitch.setChecked(getSharedPreferences(CaptureController.PREFS, 0)
                .getBoolean(CaptureController.KEY_FRAME_ONLY, false));
        frameOnlySwitch.setOnCheckedChangeListener((b, on) -> {
            getSharedPreferences(CaptureController.PREFS, 0)
                    .edit().putBoolean(CaptureController.KEY_FRAME_ONLY, on).apply();
            tintSwitch(frameOnlySwitch, on);
        });
        frameCard.addView(frameOnlySwitch);
        leftCol.addView(frameCard, colCardLp());

        // ---------- 卡片：外壳颜色 ----------
        LinearLayout colorCard = newCard();
        // 标题行：“外壳颜色” + 点击未上线颜色时在其后出现的“待上线”
        LinearLayout colorLabelRow = new LinearLayout(this);
        colorLabelRow.setOrientation(LinearLayout.HORIZONTAL);
        colorLabelRow.setGravity(Gravity.CENTER_VERTICAL);
        colorLabelRow.addView(cardLabel(R.string.color_label));
        colorSoonView = new TextView(this);
        colorSoonView.setText(R.string.color_soon);
        colorSoonView.setTextSize(12);
        colorSoonView.setTextColor(STATE_NO_PERM);
        colorSoonView.setPadding(dp(4), 0, 0, dp(5));
        colorSoonView.setVisibility(View.GONE);
        colorLabelRow.addView(colorSoonView);
        colorCard.addView(colorLabelRow);
        colorGroup = new RadioGroup(this);
        colorGroup.setOrientation(RadioGroup.HORIZONTAL);
        colorGroup.setGravity(Gravity.CENTER_VERTICAL);
        String[] colorNames = getResources().getStringArray(R.array.colors);
        int currentColor = CaptureController.getColor(this);
        activeColor = currentColor;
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
            RadioGroup.LayoutParams clp = new RadioGroup.LayoutParams(0, dp(44), 1f);
            clp.setMargins(dp(3), 0, dp(3), 0);
            colorGroup.addView(rb, clp);
            rb.setChecked(i == currentColor);
        }
        colorGroup.setOnCheckedChangeListener((g, id) -> {
            if (id < 0 || id >= COLOR_COMING_SOON.length) {
                return;
            }
            if (COLOR_COMING_SOON[id]) {
                // 未上线颜色：不保存、不选中，恢复原选中项并在标题后提示“待上线”
                showColorSoon();
                final int keep = activeColor;
                colorGroup.post(() -> {
                    if (colorGroup.getCheckedRadioButtonId() != keep) {
                        colorGroup.check(keep);
                    }
                    updateColorCards();
                });
                return;
            }
            activeColor = id;
            getSharedPreferences(CaptureController.PREFS, 0)
                    .edit().putInt(CaptureController.KEY_COLOR, id).apply();
            updateColorCards();
        });
        colorCard.addView(colorGroup, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        LinearLayout.LayoutParams colorLp = colCardLp();
        colorLp.weight = 1.15f;
        rightCol.addView(colorCard, colorLp);

        // ---------- 卡片：偏好 ----------
        LinearLayout prefCard = newCard();
        ballSwitch = newSwitch(R.string.ball_switch);
        // 先按当前状态初始化再挂监听：避免 onResume 的 syncBallSwitch 程序化 setChecked
        // 触发 onBallToggle，导致冷启动（桌面快捷方式/深链截图）时误弹“悬浮球已开启”Toast 被截入。
        boolean ballEnabledInit = getSharedPreferences(CaptureController.PREFS, 0)
                .getBoolean(CaptureController.KEY_BALL, false);
        ballSwitch.setChecked(ballEnabledInit && Settings.canDrawOverlays(this));
        ballSwitch.setOnCheckedChangeListener(this::onBallToggle);
        prefCard.addView(ballSwitch);

        prefCard.addView(divider());

        soundSwitch = newSwitch(R.string.sound_switch);
        soundSwitch.setChecked(getSharedPreferences(CaptureController.PREFS, 0)
                .getBoolean(CaptureController.KEY_SOUND, true));
        soundSwitch.setOnCheckedChangeListener((b, on) -> {
            getSharedPreferences(CaptureController.PREFS, 0)
                    .edit().putBoolean(CaptureController.KEY_SOUND, on).apply();
            tintSwitch(soundSwitch, on);
        });
        prefCard.addView(soundSwitch);
        rightCol.addView(prefCard, colCardLp());

        // ---------- 底部通栏：更新 + 说明 并排 ----------
        LinearLayout strip = new LinearLayout(this);
        strip.setOrientation(LinearLayout.HORIZONTAL);
        strip.setPadding(pad, dp(2), pad, dp(2));

        // 更新卡：第一行版本号 + 检查按钮，第二行自动更新开关
        LinearLayout updCard = newCard();
        LinearLayout updRow = new LinearLayout(this);
        updRow.setOrientation(LinearLayout.HORIZONTAL);
        updRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView versionView = new TextView(this);
        versionView.setTextSize(14);
        versionView.setTextColor(TEXT_SUB);
        // 版本号后附带内部改动代码（见 BuildStamp），便于确认装机包对应哪次改动、出问题回退
        versionView.setText(getString(R.string.update_version_label,
                BuildConfig.VERSION_NAME) + " · " + BuildStamp.CODE);
        updRow.addView(versionView, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        checkUpdateBtn = new Button(this);
        checkUpdateBtn.setText(R.string.update_check_button);
        checkUpdateBtn.setTextSize(14);
        checkUpdateBtn.setTextColor(ACCENT);
        checkUpdateBtn.setBackground(cardStrokeBg(ACCENT));
        checkUpdateBtn.setAllCaps(false);
        checkUpdateBtn.setElevation(0);
        checkUpdateBtn.setStateListAnimator(null);
        checkUpdateBtn.setMinWidth(0);
        checkUpdateBtn.setPadding(dp(16), 0, dp(16), 0);
        checkUpdateBtn.setOnClickListener(v -> checkForUpdate(true));
        updRow.addView(checkUpdateBtn, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(38)));
        updCard.addView(updRow);

        autoUpdateSwitch = newSwitch(R.string.update_auto_switch);
        autoUpdateSwitch.setChecked(getSharedPreferences(CaptureController.PREFS, 0)
                .getBoolean(CaptureController.KEY_AUTO_UPDATE, true));
        autoUpdateSwitch.setOnCheckedChangeListener((b, on) -> {
            getSharedPreferences(CaptureController.PREFS, 0)
                    .edit().putBoolean(CaptureController.KEY_AUTO_UPDATE, on).apply();
            tintSwitch(autoUpdateSwitch, on);
        });
        updCard.addView(autoUpdateSwitch);

        // 说明卡：磁贴引导 + 保存位置（左，与右侧更新卡等高、文字垂直居中）
        LinearLayout infoCard = newCard();
        infoCard.setGravity(Gravity.CENTER_VERTICAL);
        infoCard.addView(hintText(R.string.tile_hint));
        infoCard.addView(hintText(R.string.save_dir_hint));
        strip.addView(infoCard, new LinearLayout.LayoutParams(
                0, dp(92), 1f));

        // 更新卡（右）：版本号 + 检查更新按钮 + 自动更新开关
        LinearLayout.LayoutParams updLp = new LinearLayout.LayoutParams(
                0, dp(92), 1f);
        updLp.leftMargin = dp(10);
        strip.addView(updCard, updLp);

        body.addView(leftCol);
        body.addView(rightCol);
        root.addView(strip, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        // ---------- 底部固定：立即截图 ----------
        Button captureBtn = new Button(this);
        captureBtn.setText(R.string.capture_now);
        captureBtn.setTextSize(20);
        captureBtn.setTypeface(Typeface.DEFAULT_BOLD);
        captureBtn.setTag("skip_body_font");
        captureBtn.setTextColor(Color.WHITE);
        GradientDrawable btnBg = new GradientDrawable();
        btnBg.setColor(ACCENT_DARK);
        btnBg.setCornerRadius(dp(16));
        captureBtn.setBackground(btnBg);
        captureBtn.setOnClickListener(v -> doCapture());

        LinearLayout bottomBar = new LinearLayout(this);
        bottomBar.setOrientation(LinearLayout.VERTICAL);
        bottomBar.setPadding(pad, dp(6), pad, dp(12));
        bottomBar.setBackgroundColor(BG_ROOT);
        bottomBar.addView(captureBtn, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(52)));
        root.addView(bottomBar, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        // 初始染色
        tintSwitch(frameSwitch, frameSwitch.isChecked());
        tintSwitch(frameOnlySwitch, frameOnlySwitch.isChecked());
        tintSwitch(ballSwitch, ballSwitch.isChecked());
        tintSwitch(soundSwitch, soundSwitch.isChecked());
        tintSwitch(autoUpdateSwitch, autoUpdateSwitch.isChecked());
        updateModeCards();
        updateColorCards();

        applyBodyTypeface(root);
        setContentView(root);
    }

    /** 正文字体（系统 sans-serif / Noto 可变字重 SemiBold 600），按需懒加载缓存。 */
    private static Typeface bodyTypeface;

    private static Typeface getBodyTypeface() {
        if (bodyTypeface == null) {
            try {
                bodyTypeface = Typeface.create(
                        Typeface.create("sans-serif", Typeface.NORMAL), 600, false);
            } catch (Throwable t) {
                bodyTypeface = Typeface.DEFAULT;
            }
        }
        return bodyTypeface;
    }

    /** 递归统一正文文字字重；标题（像素字体）与"立即截图"主按钮（跳过标记）保持原样。 */
    private void applyBodyTypeface(View v) {
        if (v instanceof TextView) {
            TextView tv = (TextView) v;
            if (!"skip_body_font".equals(tv.getTag())) {
                tv.setTypeface(getBodyTypeface());
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                applyBodyTypeface(g.getChildAt(i));
            }
        }
    }

    // ---------- 界面辅助 ----------

    /** 白色圆角卡片容器。 */
    private LinearLayout newCard() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(CARD_BG);
        bg.setCornerRadius(dp(16));
        bg.setStroke(dp(1), CARD_STROKE);
        c.setBackground(bg);
        c.setPadding(dp(16), dp(8), dp(16), dp(8));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(6);
        c.setLayoutParams(lp);
        return c;
    }

    /** 双栏内卡片：weight=1 平分栏高，保证左右两卡上下对齐、等高。 */
    private LinearLayout.LayoutParams colCardLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        lp.bottomMargin = dp(6);
        return lp;
    }

    /** 统一开关：固定 38dp 行高、垂直居中、零内边距，避免主题默认高度把卡片撑高。 */
    private Switch newSwitch(int textRes) {
        Switch sw = new Switch(this);
        sw.setText(textRes);
        sw.setTextSize(15);
        sw.setTextColor(TEXT_BODY);
        sw.setPadding(0, 0, 0, 0);
        sw.setMinimumHeight(0);
        sw.setMinHeight(0);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(42));
        sw.setLayoutParams(lp);
        return sw;
    }

    /** 卡片内区块小标题。 */
    private TextView cardLabel(int textRes) {
        TextView tv = new TextView(this);
        tv.setText(textRes);
        tv.setTextSize(14);
        tv.setTextColor(TEXT_HINT);
        tv.setPadding(dp(2), 0, dp(2), dp(5));
        return tv;
    }

    /** 浅灰说明文字。 */
    private TextView hintText(int textRes) {
        TextView tv = new TextView(this);
        tv.setText(textRes);
        tv.setTextSize(13);
        tv.setTextColor(TEXT_SUB);
        tv.setLineSpacing(dp(1), 1f);
        tv.setPadding(dp(2), dp(4), dp(2), 0);
        return tv;
    }

    /** 行内细分隔线。 */
    private View divider() {
        View v = new View(this);
        v.setBackgroundColor(ROW_DIVIDER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(1));
        lp.topMargin = dp(3);
        lp.bottomMargin = dp(3);
        v.setLayoutParams(lp);
        return v;
    }

    /** 描边圆角按钮背景。 */
    private GradientDrawable cardStrokeBg(int strokeColor) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(CARD_BG);
        bg.setCornerRadius(dp(12));
        bg.setStroke(dp(1), CARD_STROKE);
        return bg;
    }

    /** 开关着色：开启青绿、关闭灰轨、白色滑块。 */
    private void tintSwitch(Switch sw, boolean on) {
        if (sw == null) return;
        sw.setPadding(0, 0, 0, 0);
        sw.setThumbTintList(ColorStateList.valueOf(0xFFFFFFFF));
        sw.setTrackTintList(ColorStateList.valueOf(on ? ACCENT_DARK : 0xFFC9D1DB));
    }

    /** 加载像素字体（拉丁标题）；缺失时回退粗体默认字体。 */
    private Typeface loadPixelTypeface() {
        try {
            Typeface f = ResourcesCompat.getFont(this, R.font.pixelify_sans);
            if (f != null) return f;
        } catch (Exception ignored) {
        }
        return Typeface.DEFAULT_BOLD;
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
            statusView.setTextColor(STATE_OFF);
            shizukuBtn.setText(R.string.shizuku_start);
            shizukuBtn.setVisibility(View.VISIBLE);
        } else if (!granted) {
            statusView.setText(R.string.status_no_perm);
            statusView.setTextColor(STATE_NO_PERM);
            shizukuBtn.setText(R.string.shizuku_grant);
            shizukuBtn.setVisibility(View.VISIBLE);
        } else {
            statusView.setText(R.string.status_ready);
            statusView.setTextColor(ACCENT);
            shizukuBtn.setVisibility(View.GONE);
            // 授权就绪即后台预热截图服务，避免首次按下截图时才冷启动进程
            CaptureController.warmUp(this);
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
            tintSwitch(ballSwitch, ballSwitch.isChecked());
        }
    }

    /** 同步“带壳合成”开关（当前仅主界面可改，保留同步以覆盖进程重建等场景）。 */
    private void syncFrameSwitch() {
        if (frameSwitch != null) {
            frameSwitch.setChecked(getSharedPreferences(CaptureController.PREFS, 0)
                    .getBoolean(CaptureController.KEY_FRAME, true));
            tintSwitch(frameSwitch, frameSwitch.isChecked());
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
        tintSwitch(frameOnlySwitch, frameOnlySwitch.isChecked());
        // 颜色选择器的可用条件与“仅保留带壳图”完全一致，一并联动
        syncColorGroup();
    }

    /** 刷新截图模式卡片的描边 / 文字 / 图标着色（选中态与禁用态）。 */
    private void updateModeCards() {
        if (modeRow == null) return;
        int checked = CaptureController.getMode(this);
        for (int i = 0; i < modeRow.getChildCount(); i++) {
            RadioButton rb = (RadioButton) modeRow.getChildAt(i);
            boolean selected = (i == checked);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(CARD_BG);
            bg.setCornerRadius(dp(14));
            bg.setStroke(dp(selected ? 2 : 1), selected ? ACCENT : UNCHECK_STROKE);
            rb.setBackground(bg);
            rb.setTextColor(selected ? ACCENT : TEXT_SUB);
            android.graphics.drawable.Drawable icon = rb.getCompoundDrawables()[0];
            if (icon != null) {
                icon.setColorFilter(selected ? ACCENT : TEXT_SUB, android.graphics.PorterDuff.Mode.SRC_IN);
            }
        }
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
            boolean comingSoon = i < COLOR_COMING_SOON.length && COLOR_COMING_SOON[i];
            boolean selected = (i == checked) && !comingSoon;
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(12));
            if (COLOR_CARD_GRADIENT[i] != null) {
                bg.setOrientation(GradientDrawable.Orientation.TL_BR);
                bg.setColors(COLOR_CARD_GRADIENT[i]);
            } else {
                bg.setColor(COLOR_CARD_BG[i]);
            }
            if (selected) {
                bg.setStroke(dp(2), ACCENT);
            } else {
                bg.setStroke(dp(1), UNCHECK_STROKE);
            }
            rb.setBackground(bg);
            rb.setTextColor(COLOR_CARD_TEXT[i]);
            // 未上线颜色常驻置灰（半透明）；整体不可用时再统一下调
            rb.setAlpha(!enabled ? 0.4f : (comingSoon ? 0.35f : 1f));
        }
    }

    /** 在“外壳颜色”后临时显示“待上线”，2.5 秒后自动隐藏。 */
    private void showColorSoon() {
        if (colorSoonView == null) {
            return;
        }
        colorSoonView.setVisibility(View.VISIBLE);
        handler.removeCallbacks(hideColorSoon);
        handler.postDelayed(hideColorSoon, 2500);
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

    /** 让模式卡片与 prefs 中的真实模式保持一致（悬浮球菜单等外部途径可能改过模式）。 */
    private void syncModeGroup() {
        if (modeRow == null) {
            return;
        }
        updateModeCards();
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
        tintSwitch(ballSwitch, on);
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
        CaptureController.playShutter(this);
        moveTaskToBack(true);
        // 悬浮球是全局 overlay，不会随 Activity 退后台而消失，截图前先隐藏，避免被截入主屏
        FloatingBallService.setBallHidden(true);
        handler.postDelayed(() -> CaptureController.capture(getApplicationContext(),
                new CaptureController.Callback() {
                    @Override
                    public void onDone(int savedCount, String message, android.net.Uri shareUri) {
                        FloatingBallService.setBallHidden(false);
                        if (!getString(R.string.capture_success).equals(message)) {
                            Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show();
                        }
                        ShareBubble.show(MainActivity.this, shareUri);
                    }

                    @Override
                    public void onError(String message) {
                        FloatingBallService.setBallHidden(false);
                        Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show();
                    }
                }), 300);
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
        downloadInBackground = false;
        cancelUpdateNotification();
        showDownloadDialog();
        downloadTask = ApkDownloader.download(this, info, new ApkDownloader.Callback() {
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
                if (downloadInBackground) notifyUpdateProgress(downloaded, total);
            }

            @Override
            public void onSuccess(File apk) {
                downloadTask = null;
                dismissDownloadDialog();
                if (downloadInBackground) notifyUpdateDone();
                downloadInBackground = false;
                installUpdate(apk);
            }

            @Override
            public void onError(String message) {
                downloadTask = null;
                downloadInBackground = false;
                cancelUpdateNotification();
                dismissDownloadDialog();
                Toast.makeText(MainActivity.this, R.string.update_download_failed, Toast.LENGTH_LONG).show();
            }

            @Override
            public void onCanceled() {
                downloadTask = null;
                downloadInBackground = false;
                cancelUpdateNotification();
                dismissDownloadDialog();
            }
        });
    }

    /** 取消更新：中止下载并清理临时文件，弹窗关闭，不进入安装。 */
    private void cancelDownload() {
        downloadInBackground = false;
        if (downloadTask != null) {
            downloadTask.cancel();
            downloadTask = null;
        }
        cancelUpdateNotification();
        dismissDownloadDialog();
    }

    /** 转入后台：关闭弹窗，下载继续，由通知反馈进度与结果。 */
    private void keepDownloadingInBackground() {
        downloadInBackground = true;
        dismissDownloadDialog();
    }

    /** 确保更新下载通知渠道存在（Android O+）。 */
    private void ensureUpdateChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            NotificationChannel ch = new NotificationChannel(UPDATE_CHANNEL,
                    getString(R.string.update_notif_channel), NotificationManager.IMPORTANCE_LOW);
            ch.setDescription(getString(R.string.update_notif_channel_desc));
            nm.createNotificationChannel(ch);
        }
    }

    private PendingIntent openMainActivityPendingIntent() {
        Intent open = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        return PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    /** 后台下载进度通知（常驻、可点回主界面）。 */
    private void notifyUpdateProgress(long downloaded, long total) {
        ensureUpdateChannel();
        long totalSafe = total > 0 ? total : 100;
        int kbD = (int) (downloaded / 1024);
        int kbT = (int) (totalSafe / 1024);
        Notification n = new Notification.Builder(this, UPDATE_CHANNEL)
                .setSmallIcon(R.drawable.ic_tile)
                .setContentTitle(getString(R.string.update_downloading))
                .setContentText(getString(R.string.update_download_progress, kbD, kbT))
                .setProgress((int) totalSafe, (int) Math.min(downloaded, totalSafe), false)
                .setOngoing(true)
                .setContentIntent(openMainActivityPendingIntent())
                .build();
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        nm.notify(UPDATE_NOTIF_ID, n);
    }

    /** 下载完成通知（随后进入安装）。 */
    private void notifyUpdateDone() {
        ensureUpdateChannel();
        Notification n = new Notification.Builder(this, UPDATE_CHANNEL)
                .setSmallIcon(R.drawable.ic_tile)
                .setContentTitle(getString(R.string.update_notif_done))
                .setAutoCancel(true)
                .setContentIntent(openMainActivityPendingIntent())
                .build();
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        nm.notify(UPDATE_NOTIF_ID, n);
    }

    private void cancelUpdateNotification() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.cancel(UPDATE_NOTIF_ID);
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
                .setNegativeButton(R.string.update_cancel, (d, w) -> cancelDownload())
                .setPositiveButton(R.string.update_background, (d, w) -> keepDownloadingInBackground())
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
