package io.github.maxwall.rpdlshot;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.shapes.OvalShape;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.ShapeDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.AbsoluteSizeSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.SuperscriptSpan;
import android.view.Gravity;
import android.view.TouchDelegate;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.FrameLayout;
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
 * 主界面：Shizuku 授权状态、截图模式、带壳合成开关、提示音、磁贴引导。
 * 布局：浅色卡片分组；悬浮球由前台服务独立保活，本界面只负责首次引导与重新开启入口。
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
    private TextView titleView;
    private int titleRColor = TEXT_TITLE;
    private boolean ballGuideShowing = false;
    private Runnable activeHintHide;
    private boolean pendingRecordBall = false;
    /** 主界面是否可见：录屏结束若界面不可见则走通知，避免通知与 Toast 重复打扰。 */
    private static volatile boolean uiVisible = false;

    static boolean isUiVisible() {
        return uiVisible;
    }
    private LinearLayout statusRow;
    private TextView shizukuBtn;
    private Switch ballSwitch;
    private Switch soundSwitch;
    private Switch frameSwitch;
    private Switch frameOnlySwitch;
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
    /** 20261223-13：五种外壳的实机带壳缩略图（同一带壳截图内容，对应各配色底图）。 */
    private static final int[] COLOR_THUMBS = {
            R.drawable.color_thumb_16bit,
            R.drawable.color_thumb_black,
            R.drawable.color_thumb_gc,
            R.drawable.color_thumb_clearpurple,
            R.drawable.color_thumb_clearblue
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
        uiVisible = true;
        if (pendingRecordBall && Settings.canDrawOverlays(this)) {
            pendingRecordBall = false;
            startRecordBall();
        }
        syncRecordTitle();
        // 录屏悬浮球点击“开始”时，若本界面还在前台则先把任务退到后台，避免把 App 自身录进去
        RecordBallService.moveBackAction = () -> {
            if (resumed) {
                try {
                    moveTaskToBack(true);
                } catch (Throwable ignored) {
                }
            }
        };
        refreshStatus();
        syncFrameSwitch();
        syncModeGroup();
        syncFrameOnlySwitch();
        // 悬浮球菜单等外部途径改过模式时，实时同步本界面单选框
        FloatingBallService.modeChangedListener = this::syncModeGroup;
        FloatingBallService.ballStateListener = this::syncBallFooter;
        ensureBallService();
        syncBallFooter();
        maybeShowBallGuide();
        consumePendingCapture();
        maybeAutoCheckUpdate();
    }

    @Override
    protected void onPause() {
        super.onPause();
        resumed = false;
        uiVisible = false;
        RecordBallService.moveBackAction = null;
        // 界面不可见时不接收模式变化回调，避免持有 Activity
        FloatingBallService.modeChangedListener = null;
        FloatingBallService.ballStateListener = null;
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
        uiVisible = false;
        handler.removeCallbacksAndMessages(null);
        dismissDownloadDialog();
        super.onDestroy();
    }

    // ==================== 录屏悬浮球入口（code-20261223-31） ====================

    private void onRecordEntryClick() {
        if (RecordBallService.isShowing()) {
            RecordBallService.stop(this);
            syncRecordTitle();
            return;
        }
        if (!Settings.canDrawOverlays(this)) {
            pendingRecordBall = true;
            Toast.makeText(this, R.string.overlay_need, Toast.LENGTH_LONG).show();
            try {
                Intent i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName()));
                startActivity(i);
            } catch (Throwable t) {
                Toast.makeText(this, R.string.overlay_need, Toast.LENGTH_LONG).show();
            }
            return;
        }
        startRecordBall();
    }

    private void startRecordBall() {
        if (!Settings.canDrawOverlays(this)) {
            pendingRecordBall = true;
            Toast.makeText(this, R.string.overlay_need, Toast.LENGTH_LONG).show();
            return;
        }
        boolean ok = RecordBallService.start(this);
        if (!ok) {
            Toast.makeText(this, R.string.overlay_need, Toast.LENGTH_LONG).show();
        }
        syncRecordTitle();
    }

    /** 标题右上角的 “+” 仅表示录屏悬浮球当前处于显示状态。 */
    private void syncRecordTitle() {
        if (titleView == null) {
            return;
        }
        String appName = getString(R.string.app_name);
        SpannableStringBuilder sb = new SpannableStringBuilder(appName);
        // code-20261225-17：用标题首字母「R」的颜色表示 Shizuku 状态
        if (!appName.isEmpty()) {
            sb.setSpan(new ForegroundColorSpan(titleRColor), 0, 1,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        if (RecordBallService.isShowing()) {
            int s = sb.length();
            sb.append("+");
            sb.setSpan(new ForegroundColorSpan(ACCENT), s, s + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            sb.setSpan(new RelativeSizeSpan(0.95f), s, s + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            sb.setSpan(new SuperscriptSpan(), s, s + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        titleView.setText(sb);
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
        // code-20261223-31：录屏入口隐藏到左上角 rpdlshot 标题上（点击切换录屏悬浮球，开启时右上角显示 +）
        titleView = title;
        syncRecordTitle();
        title.setOnClickListener(v -> onRecordEntryClick());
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

        // ---------- 双栏主体：2 张主卡（左：截图模式 + 输出选项；右：外壳颜色 + 悬浮与提示） ----------
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.HORIZONTAL);
        body.setPadding(pad, dp(4), pad, dp(6));

        LinearLayout leftCol = new LinearLayout(this);
        leftCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
        colLp.rightMargin = dp(6);
        leftCol.setLayoutParams(colLp);

        LinearLayout rightCol = new LinearLayout(this);
        rightCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams rightColLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
        rightColLp.leftMargin = dp(6);
        rightCol.setLayoutParams(rightColLp);

        root.addView(body, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        // ---------- 左主卡：截图模式 + 输出选项 ----------
        LinearLayout leftCard = newCard();
        leftCard.setPadding(dp(18), dp(12), dp(18), dp(12));
        leftCard.addView(cardLabel(R.string.mode_label));
        modeRow = new RadioGroup(this);
        modeRow.setOrientation(RadioGroup.HORIZONTAL);
        modeRow.setGravity(Gravity.CENTER);
        // 20261223-16：图标与外壳颜色缩略图大小相当（60×74dp），两者中心点对齐
        int iconSize = dp(62);
        Drawable[] modeIcons = {
                new ModeIconDrawable(CaptureController.MODE_BOTH, iconSize),
                new ModeIconDrawable(CaptureController.MODE_MAIN, iconSize),
                new ModeIconDrawable(CaptureController.MODE_SUB, iconSize)
        };
        String[] modes = getResources().getStringArray(R.array.modes);
        for (int i = 0; i < modes.length; i++) {
            RadioButton rb = new RadioButton(this);
            rb.setId(i);
            rb.setText(null);
            rb.setContentDescription(modes[i]);
            rb.setGravity(Gravity.CENTER);
            rb.setSingleLine(true);
            rb.setButtonDrawable(null);
            rb.setCompoundDrawablesWithIntrinsicBounds(null, modeIcons[i], null, null);
            rb.setCompoundDrawablePadding(0);
            // 20261223-16：空文本行会把 compound 图标上推约半行，这里用顶部 padding 把图标压回与外壳缩略图中心对齐
            rb.setPadding(dp(4), dp(15), dp(4), 0);
            RadioGroup.LayoutParams mp = new RadioGroup.LayoutParams(0, dp(88), 1f);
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
        leftCard.addView(modeRow, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        // 卡内细分隔线：截图模式 / 输出选项
        leftCard.addView(divider());

        frameSwitch = newSwitch(R.string.frame_switch_main, R.string.frame_switch_sub);
        frameSwitch.setChecked(getSharedPreferences(CaptureController.PREFS, 0)
                .getBoolean(CaptureController.KEY_FRAME, true));
        frameSwitch.setOnCheckedChangeListener((b, on) -> {
            getSharedPreferences(CaptureController.PREFS, 0)
                    .edit().putBoolean(CaptureController.KEY_FRAME, on).apply();
            tintSwitch(frameSwitch, on);
            syncFrameOnlySwitch();
            // 「上下双屏」图标外框随带壳开关实线/虚线切换
            updateModeCards();
        });
        leftCard.addView(iconOptionRow(R.drawable.ic_opt_frame, frameSwitch));

        frameOnlySwitch = newSwitch(R.string.frame_only_switch_main, R.string.frame_only_switch_sub);
        frameOnlySwitch.setChecked(getSharedPreferences(CaptureController.PREFS, 0)
                .getBoolean(CaptureController.KEY_FRAME_ONLY, false));
        frameOnlySwitch.setOnCheckedChangeListener((b, on) -> {
            getSharedPreferences(CaptureController.PREFS, 0)
                    .edit().putBoolean(CaptureController.KEY_FRAME_ONLY, on).apply();
            tintSwitch(frameOnlySwitch, on);
        });
        leftCard.addView(iconOptionRow(R.drawable.ic_opt_only_image, frameOnlySwitch));
        leftCol.addView(leftCard, colCardLp());

        // ---------- 右主卡：外壳颜色 + 悬浮与提示 ----------
        LinearLayout rightCard = newCard();
        rightCard.setPadding(dp(18), dp(12), dp(18), dp(12));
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
        rightCard.addView(colorLabelRow);
        colorGroup = new RadioGroup(this);
        colorGroup.setOrientation(RadioGroup.HORIZONTAL);
        colorGroup.setGravity(Gravity.CENTER);
        String[] colorNames = getResources().getStringArray(R.array.colors);
        int currentColor = CaptureController.getColor(this);
        activeColor = currentColor;
        for (int i = 0; i < colorNames.length; i++) {
            RadioButton rb = new RadioButton(this);
            rb.setId(i);
            // 20261223-14：去掉缩略图下方的颜色名称，仅保留实机图；名称留作无障碍描述
            rb.setText("");
            rb.setContentDescription(colorNames[i]);
            rb.setTextSize(12);
            rb.setTextColor(TEXT_SUB);
            rb.setGravity(Gravity.CENTER);
            rb.setSingleLine(true);
            rb.setButtonDrawable(null);
            rb.setMinWidth(0);
            // 20261223-13：色块改为实机带壳缩略图（图在上、名称在下）
            if (i < COLOR_THUMBS.length) {
                android.graphics.Bitmap thumb = BitmapFactory.decodeResource(
                        getResources(), COLOR_THUMBS[i]);
                if (thumb != null) {
                    rb.setCompoundDrawablesWithIntrinsicBounds(null,
                            new ThumbDrawable(thumb, dp(66), dp(80), dp(60), dp(74),
                                    getResources().getDisplayMetrics().density, ACCENT, UNCHECK_STROKE), null, null);
                    rb.setCompoundDrawablePadding(0);
                }
            }
            rb.setPadding(dp(2), dp(4), dp(2), dp(4));
            RadioGroup.LayoutParams clp = new RadioGroup.LayoutParams(0, dp(88), 1f);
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
        rightCard.addView(colorGroup, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        // 卡内细分隔线：外壳颜色 / 悬浮与提示
        rightCard.addView(divider());

        // code-20261225-13：恢复「游戏内悬浮球」开关，右卡底部与左卡一样为两行，分隔线自然对齐
        ballSwitch = newSwitch(R.string.ball_switch_main, R.string.ball_switch_sub);
        ballSwitch.setChecked(getSharedPreferences(CaptureController.PREFS, 0)
                .getBoolean(CaptureController.KEY_BALL, true));
        ballSwitch.setOnCheckedChangeListener((b, on) -> onBallSwitchChanged(on));
        rightCard.addView(iconOptionRow(R.drawable.ic_opt_ball, ballSwitch));

        soundSwitch = newSwitch(R.string.sound_switch_main, R.string.sound_switch_sub);
        soundSwitch.setChecked(getSharedPreferences(CaptureController.PREFS, 0)
                .getBoolean(CaptureController.KEY_SOUND, true));
        soundSwitch.setOnCheckedChangeListener((b, on) -> {
            getSharedPreferences(CaptureController.PREFS, 0)
                    .edit().putBoolean(CaptureController.KEY_SOUND, on).apply();
            tintSwitch(soundSwitch, on);
        });
        rightCard.addView(iconOptionRow(R.drawable.ic_opt_sound, soundSwitch));
        rightCol.addView(rightCard, colCardLp());

        // ---------- 透明页脚：两个说明图标并排 + 版本（说明文字默认隐藏，点图标短暂出现） ----------
        LinearLayout footerBar = new LinearLayout(this);
        footerBar.setOrientation(LinearLayout.HORIZONTAL);
        footerBar.setGravity(Gravity.CENTER_VERTICAL);
        // code-20261225-16：收窄底部页脚高度，减少空白
        footerBar.setMinimumHeight(dp(32));
        footerBar.setPadding(dp(18), 0, dp(18), dp(2));

        LinearLayout footerInfo = new LinearLayout(this);
        footerInfo.setOrientation(LinearLayout.HORIZONTAL);
        footerInfo.setGravity(Gravity.CENTER_VERTICAL);

        ImageView tileIcon = new ImageView(this);
        tileIcon.setImageResource(R.drawable.ic_hint_tile);
        styleClickableHintIcon(tileIcon);
        tileIcon.setContentDescription(getString(R.string.hint_tile_short));
        footerInfo.addView(tileIcon, new LinearLayout.LayoutParams(dp(19), dp(19)));

        ImageView pathIcon = new ImageView(this);
        pathIcon.setImageResource(R.drawable.ic_hint_path);
        styleClickableHintIcon(pathIcon);
        pathIcon.setContentDescription(getString(R.string.hint_save_to));
        LinearLayout.LayoutParams pathIconLp = new LinearLayout.LayoutParams(dp(19), dp(19));
        pathIconLp.leftMargin = dp(14);
        footerInfo.addView(pathIcon, pathIconLp);

        FrameLayout hintSlot = new FrameLayout(this);

        TextView tileText = new TextView(this);
        tileText.setText(R.string.hint_tile_short);
        tileText.setTextSize(13);
        tileText.setTextColor(TEXT_BODY);
        tileText.setSingleLine(true);
        tileText.setGravity(Gravity.CENTER_VERTICAL);
        tileText.setVisibility(View.GONE);
        hintSlot.addView(tileText, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.START | Gravity.CENTER_VERTICAL));

        LinearLayout pathGroup = new LinearLayout(this);
        pathGroup.setOrientation(LinearLayout.HORIZONTAL);
        pathGroup.setGravity(Gravity.CENTER_VERTICAL);
        pathGroup.setVisibility(View.GONE);
        TextView saveLabel = new TextView(this);
        saveLabel.setText(R.string.hint_save_to);
        saveLabel.setTextSize(13);
        saveLabel.setTextColor(TEXT_SUB);
        pathGroup.addView(saveLabel, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        TextView pathChip = new TextView(this);
        pathChip.setText("Pictures/RPDLShot");
        pathChip.setTextSize(12);
        pathChip.setTextColor(ACCENT_DARK);
        pathChip.setTypeface(Typeface.DEFAULT_BOLD);
        pathChip.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable chipBg = new GradientDrawable();
        chipBg.setColor(0xFFE6F4F2);
        chipBg.setCornerRadius(dp(14));
        pathChip.setBackground(chipBg);
        pathChip.setPadding(dp(8), dp(3), dp(8), dp(3));
        pathChip.setCompoundDrawablesWithIntrinsicBounds(null, null,
                getDrawable(R.drawable.ic_hint_copy), null);
        pathChip.setCompoundDrawablePadding(dp(4));
        pathChip.setClickable(true);
        pathChip.setOnClickListener(v -> copySavePath());
        LinearLayout.LayoutParams pathLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        pathLp.leftMargin = dp(8);
        pathGroup.addView(pathChip, pathLp);
        hintSlot.addView(pathGroup, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.START | Gravity.CENTER_VERTICAL));

        final Runnable hideFooterHint = () -> {
            tileText.setVisibility(View.GONE);
            pathGroup.setVisibility(View.GONE);
        };
        tileIcon.setOnClickListener(v -> showTransientHint(
                () -> {
                    pathGroup.setVisibility(View.GONE);
                    tileText.setVisibility(View.VISIBLE);
                }, hideFooterHint, 3000));
        pathIcon.setOnClickListener(v -> showTransientHint(
                () -> {
                    tileText.setVisibility(View.GONE);
                    pathGroup.setVisibility(View.VISIBLE);
                }, hideFooterHint, 3000));

        LinearLayout.LayoutParams hintLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        hintLp.leftMargin = dp(12);
        footerInfo.addView(hintSlot, hintLp);
        footerBar.addView(footerInfo, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        // 版本入口：单击检查更新，长按切换自动检查更新
        LinearLayout updRow = new LinearLayout(this);
        updRow.setOrientation(LinearLayout.HORIZONTAL);
        updRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView versionView = new TextView(this);
        versionView.setTextSize(14);
        versionView.setTextColor(TEXT_SUB);
        versionView.setSingleLine(true);
        String versionLabel = getString(R.string.update_version_label,
                BuildConfig.VERSION_NAME);
        String versionText = BuildConfig.VERSION_NAME;
        int versionStart = versionLabel.indexOf(versionText);
        if (versionStart >= 0) {
            SpannableStringBuilder versionSpan = new SpannableStringBuilder(versionLabel);
            versionSpan.setSpan(new ForegroundColorSpan(TEXT_SUB), 0, versionStart,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            versionSpan.setSpan(new ForegroundColorSpan(ACCENT), versionStart, versionLabel.length(),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            versionView.setText(versionSpan);
        } else {
            versionView.setText(versionLabel);
        }
        versionView.setGravity(Gravity.CENTER_VERTICAL);
        versionView.setMinHeight(dp(32));
        versionView.setClickable(true);
        versionView.setOnClickListener(v -> checkForUpdate(true));
        versionView.setOnLongClickListener(v -> {
            boolean auto = !getSharedPreferences(CaptureController.PREFS, 0)
                    .getBoolean(CaptureController.KEY_AUTO_UPDATE, true);
            getSharedPreferences(CaptureController.PREFS, 0)
                    .edit().putBoolean(CaptureController.KEY_AUTO_UPDATE, auto).apply();
            Toast.makeText(MainActivity.this,
                    auto ? R.string.update_auto_on : R.string.update_auto_off,
                    Toast.LENGTH_SHORT).show();
            return true;
        });
        versionView.setContentDescription(getString(R.string.update_version_a11y,
                BuildConfig.VERSION_NAME));
        LinearLayout.LayoutParams verLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        updRow.addView(versionView, verLp);
        LinearLayout.LayoutParams updLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        updLp.leftMargin = dp(12);
        footerBar.addView(updRow, updLp);

        body.addView(leftCol);
        body.addView(rightCol);
        root.addView(footerBar, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        // 初始染色
        tintSwitch(frameSwitch, frameSwitch.isChecked());
        tintSwitch(frameOnlySwitch, frameOnlySwitch.isChecked());
        tintSwitch(ballSwitch, ballSwitch.isChecked());
        tintSwitch(soundSwitch, soundSwitch.isChecked());
        updateModeCards();
        updateColorCards();
        syncBallFooter();

        applyBodyTypeface(root);
        // code-20261223-32：让根布局延伸到屏幕底部、忽略底部导航栏 inset，恢复 v1.7.1 的“立即截图”位置；
        // 导航栏/状态栏改为透明并关闭对比遮罩，避免系统用不透明底色盖住按钮下沿；
        // 顶部状态栏与刘海仍用 inset 作为 padding，避免标题/状态栏重叠。
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        getWindow().setStatusBarContrastEnforced(false);
        getWindow().setNavigationBarContrastEnforced(false);
        getWindow().setDecorFitsSystemWindows(false);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            Insets bars = insets.getInsets(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            v.setPadding(bars.left, bars.top, bars.right, 0);
            return insets;
        });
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
        // 20261223-07：去掉卡片描边边界，仅保留白色圆角底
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

    /** 统一开关：固定 42dp 行高、垂直居中、零内边距，避免主题默认高度把卡片撑高。 */
    private Switch newSwitch(int textRes) {
        return newSwitch(textRes, 0);
    }

    /**
     * 20261223-19：开关文案支持主+副两行形式。
     * 主文案 15sp 正文色；副文案 13sp、副文字色（更浅），换行显示在主文案下方。
     * 20261223-20：副文案再缩小到 12sp，颜色改用更浅的提示灰 TEXT_HINT。
     */
    private Switch newSwitch(int mainRes, int subRes) {
        Switch sw = new Switch(this);
        sw.setTextSize(15);
        sw.setTextColor(TEXT_BODY);
        CharSequence main = getString(mainRes);
        CharSequence sub = subRes != 0 ? getString(subRes) : null;
        // code-20261225-15：副文案默认隐藏，点左侧小图标时短暂显示；主/副文案挂在 tag 上供恢复
        sw.setTag(new CharSequence[]{main, sub});
        applySwitchText(sw, main, sub, false);
        sw.setPadding(0, 0, 0, 0);
        sw.setMinimumHeight(0);
        sw.setMinHeight(0);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(42));
        sw.setLayoutParams(lp);
        return sw;
    }

    /** code-20261225-15：按需显示/隐藏开关副文案（主文案 15sp，副文案 12sp 提示灰）。 */
    private void applySwitchText(Switch sw, CharSequence main, CharSequence sub, boolean showSub) {
        if (sw == null || main == null) {
            return;
        }
        if (!showSub || sub == null || sub.length() == 0) {
            sw.setText(main);
            return;
        }
        SpannableStringBuilder sb = new SpannableStringBuilder(main);
        // code-20261225-16：副文案显示在主文案后面（同一行）
        sb.append("  ");
        int start = sb.length();
        sb.append(sub);
        int end = sb.length();
        sb.setSpan(new AbsoluteSizeSpan(12, true), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        sb.setSpan(new ForegroundColorSpan(TEXT_HINT), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        sw.setText(sb);
    }

    /** code-20261225-17：可点击小图标：默认灰色，按下瞬间变青绿并伴随淡淡圆形 ripple。 */
    private void styleClickableHintIcon(ImageView icon) {
        icon.setImageTintList(new ColorStateList(
                new int[][]{{android.R.attr.state_pressed}, {}},
                new int[]{ACCENT, TEXT_HINT}));
        ShapeDrawable mask = new ShapeDrawable(new OvalShape());
        mask.getPaint().setColor(Color.WHITE);
        icon.setBackground(new RippleDrawable(
                ColorStateList.valueOf(0x331F9E8C), null, mask));
        icon.setClickable(true);
        icon.setFocusable(true);
    }

    /** code-20261225-15：同一时间只保留一个短暂提示；再次点击其它图标会先收起上一个。 */
    private void showTransientHint(Runnable show, Runnable hide, long durationMs) {
        Runnable prev = activeHintHide;
        activeHintHide = null;
        if (prev != null) {
            handler.removeCallbacks(prev);
            prev.run();
        }
        show.run();
        final Runnable[] holder = new Runnable[1];
        holder[0] = () -> {
            hide.run();
            if (activeHintHide == holder[0]) {
                activeHintHide = null;
            }
        };
        activeHintHide = holder[0];
        handler.postDelayed(holder[0], durationMs);
    }

    /**
     * 20261224-15：选项行 = 左侧简约小图标 + 原 Switch（保留主/副文案与开关样式）。
     * 不改变原有卡片分组、间距与顺序，仅在每个选项前增加功能对应的小图标。
     */
    private LinearLayout iconOptionRow(int iconRes, View option) {
        return iconOptionRow(iconRes, option, 19, true);
    }

    private LinearLayout iconOptionRow(int iconRes, View option, int iconDp) {
        return iconOptionRow(iconRes, option, iconDp, true);
    }

    private LinearLayout iconOptionRow(int iconRes, View option, int iconDp, boolean matchWidth) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setLayoutParams(new LinearLayout.LayoutParams(
                matchWidth ? LinearLayout.LayoutParams.MATCH_PARENT
                        : LinearLayout.LayoutParams.WRAP_CONTENT, dp(42)));
        ImageView icon = new ImageView(this);
        icon.setImageResource(iconRes);
        // 20261224-16：选项小图标统一为灰色，与开关副文案（TEXT_HINT）颜色一致
        icon.setColorFilter(TEXT_HINT);
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        row.addView(icon, new LinearLayout.LayoutParams(dp(iconDp), dp(iconDp)));
        // code-20261225-15：点小图标短暂显示对应选项副文案（3 秒后自动收起）
        Object optionTag = option.getTag();
        if (option instanceof Switch && optionTag instanceof CharSequence[]) {
            final Switch sw = (Switch) option;
            final CharSequence[] texts = (CharSequence[]) optionTag;
            // code-20261225-17：可点击小图标改为按压变色 + 圆形 ripple 反馈
            icon.clearColorFilter();
            styleClickableHintIcon(icon);
            icon.setOnClickListener(v -> showTransientHint(
                    () -> applySwitchText(sw, texts[0], texts[1], true),
                    () -> applySwitchText(sw, texts[0], texts[1], false),
                    3000));
            // 扩大点击热区但保持图标视觉位置不变（不挤压文字左对齐）
            row.post(() -> {
                Rect r = new Rect();
                icon.getHitRect(r);
                int growV = Math.max(0, (row.getHeight() - r.height()) / 2);
                r.left -= dp(6);
                r.right += dp(6);
                r.top -= growV;
                r.bottom += growV;
                row.setTouchDelegate(new TouchDelegate(r, icon));
            });
        }
        LinearLayout.LayoutParams optLp = matchWidth
                ? new LinearLayout.LayoutParams(0, dp(42), 1f)
                : new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, dp(42));
        optLp.leftMargin = dp(10);
        row.addView(option, optLp);
        return row;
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

    /** 复制保存路径到剪贴板。 */
    private void copySavePath() {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null) {
            return;
        }
        cm.setPrimaryClip(ClipData.newPlainText("RPDLShot save path", "Pictures/RPDLShot"));
        Toast.makeText(this, R.string.path_copied, Toast.LENGTH_SHORT).show();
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

    /** 开关着色：开启青绿（与“立即截图”按钮同色）、关闭灰轨、白色滑块。 */
    private void tintSwitch(Switch sw, boolean on) {
        if (sw == null) return;
        sw.setPadding(0, 0, 0, 0);
        sw.setThumbTintList(ColorStateList.valueOf(0xFFFFFFFF));
        // 系统默认 track 带半透明底，tint 后仍偏淡；替换为不透明圆角轨道，保证强调色够深
        Drawable oldTrack = sw.getTrackDrawable();
        int trackW = oldTrack != null ? oldTrack.getIntrinsicWidth() : dp(40);
        int trackH = oldTrack != null ? oldTrack.getIntrinsicHeight() : dp(20);
        GradientDrawable track = new GradientDrawable();
        track.setShape(GradientDrawable.RECTANGLE);
        // 用足够大的圆角让两端完全圆弧化，Canvas 会自动夹到半高/半宽，形成胶囊形
        track.setCornerRadius(Math.max(trackW, trackH));
        track.setColor(on ? ACCENT_DARK : 0xFFC9D1DB);
        track.setSize(trackW, trackH);
        sw.setTrackTintList(null);
        sw.setTrackDrawable(track);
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
            // code-20261225-17：状态由标题「R」字母颜色表示；未就绪时仍保留状态文字与操作入口
            titleRColor = STATE_OFF;
            statusView.setVisibility(View.VISIBLE);
            statusView.setText(R.string.status_off);
            statusView.setTextColor(STATE_OFF);
            shizukuBtn.setText(R.string.shizuku_start);
            shizukuBtn.setVisibility(View.VISIBLE);
        } else if (!granted) {
            titleRColor = STATE_NO_PERM;
            statusView.setVisibility(View.VISIBLE);
            statusView.setText(R.string.status_no_perm);
            statusView.setTextColor(STATE_NO_PERM);
            shizukuBtn.setText(R.string.shizuku_grant);
            shizukuBtn.setVisibility(View.VISIBLE);
        } else {
            // 就绪：R 变青绿色，右上角不再显示状态文字和按钮
            titleRColor = ACCENT;
            statusView.setVisibility(View.GONE);
            shizukuBtn.setVisibility(View.GONE);
            // 授权就绪即后台预热截图服务，避免首次按下截图时才冷启动进程
            CaptureController.warmUp(this);
        }
        syncRecordTitle();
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

    /** code-20261225-08：只有悬浮球被关闭或缺少悬浮窗权限时，页脚才显示小型「开启悬浮球」入口。 */
    private void syncBallFooter() {
        boolean overlay = Settings.canDrawOverlays(this);
        boolean enabled = getSharedPreferences(CaptureController.PREFS, 0)
                .getBoolean(CaptureController.KEY_BALL, true);
        syncBallSwitch(enabled);
    }

    /** code-20261225-13：悬浮球开关与 KEY_BALL 双向同步（长按菜单关闭 / 页脚重新开启时同步 UI）。 */
    private void syncBallSwitch(boolean enabled) {
        if (ballSwitch == null || ballSwitch.isChecked() == enabled) {
            return;
        }
        ballSwitch.setOnCheckedChangeListener(null);
        ballSwitch.setChecked(enabled);
        tintSwitch(ballSwitch, enabled);
        ballSwitch.setOnCheckedChangeListener((b, on) -> onBallSwitchChanged(on));
    }

    /** code-20261225-13：恢复「游戏内悬浮球」开关：开则拉起前台服务，关则先停看门狗再停服务。 */
    private void onBallSwitchChanged(boolean on) {
        getSharedPreferences(CaptureController.PREFS, 0)
                .edit().putBoolean(CaptureController.KEY_BALL, on).apply();
        tintSwitch(ballSwitch, on);
        if (on) {
            if (!Settings.canDrawOverlays(this)) {
                openOverlaySettings();
            } else {
                ensureBallService();
            }
        } else {
            new Thread(() -> CaptureController.setBallWatchdog(
                    getApplicationContext(), false), "ball-watchdog-off").start();
            stopService(new Intent(MainActivity.this, FloatingBallService.class));
        }
        syncBallFooter();
    }

    /** 首次进入且未授权悬浮窗时引导一次；选「稍后」也记录，不再重复打扰。 */
    private void maybeShowBallGuide() {
        if (ballGuideShowing || Settings.canDrawOverlays(this)) {
            return;
        }
        SharedPreferences sp = getSharedPreferences(CaptureController.PREFS, 0);
        if (sp.getBoolean(CaptureController.KEY_BALL_GUIDE_DONE, false)
                || !sp.getBoolean(CaptureController.KEY_BALL, true)) {
            return;
        }
        ballGuideShowing = true;
        new AlertDialog.Builder(this)
                .setTitle(R.string.ball_guide_title)
                .setMessage(R.string.ball_guide_msg)
                .setPositiveButton(R.string.ball_guide_open, (d, w) -> {
                    sp.edit().putBoolean(CaptureController.KEY_BALL_GUIDE_DONE, true)
                            .putBoolean(CaptureController.KEY_BALL, true).apply();
                    openOverlaySettings();
                })
                .setNegativeButton(R.string.ball_guide_later, (d, w) ->
                        sp.edit().putBoolean(CaptureController.KEY_BALL_GUIDE_DONE, true).apply())
                .setOnDismissListener(d -> {
                    ballGuideShowing = false;
                    syncBallFooter();
                })
                .show();
    }

    private void openOverlaySettings() {
        try {
            startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
        } catch (Exception e) {
            Toast.makeText(this, R.string.overlay_manual, Toast.LENGTH_LONG).show();
        }
    }

    /** 同步“带壳合成”开关（当前仅主界面可改，保留同步以覆盖进程重建等场景）。 */
    private void syncFrameSwitch() {
        if (frameSwitch != null) {
            frameSwitch.setChecked(getSharedPreferences(CaptureController.PREFS, 0)
                    .getBoolean(CaptureController.KEY_FRAME, true));
            tintSwitch(frameSwitch, frameSwitch.isChecked());
            updateModeCards();
        }
    }

    /**
     * 20261223-21：带壳合成开关仅在「上下双屏」（第一个模式图标）下可用；
     * 其余模式时禁用、灰化且轨道置灰，不可点击（prefs 保留用户原选择，切回双屏后恢复）。
     */
    private void syncFrameSwitchEnabled() {
        if (frameSwitch == null) {
            return;
        }
        boolean available = CaptureController.getMode(this) == CaptureController.MODE_BOTH;
        frameSwitch.setEnabled(available);
        frameSwitch.setAlpha(available ? 1f : 0.45f);
        boolean checked = getSharedPreferences(CaptureController.PREFS, 0)
                .getBoolean(CaptureController.KEY_FRAME, true);
        tintSwitch(frameSwitch, checked && available);
    }

    /**
     * 同步“仅保留带壳图”开关：仅在「上下双屏 + 带壳合成开启」时可操作；
     * 条件不满足时禁用并灰化（prefs 保留用户选择，条件恢复后自动生效；CaptureController 也会二次兜底）。
     */
    private void syncFrameOnlySwitch() {
        if (frameOnlySwitch == null) {
            return;
        }
        syncFrameSwitchEnabled();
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

    /** 刷新截图模式卡片的描边 / 文字 / 图标（选中态、带壳实虚线与禁用态）。 */
    private void updateModeCards() {
        if (modeRow == null) return;
        int checked = CaptureController.getMode(this);
        // 20261223-21：非双屏模式下带壳合成不可用，「上下双屏」图标外框一律显示虚线
        boolean frameOn = getSharedPreferences(CaptureController.PREFS, 0)
                .getBoolean(CaptureController.KEY_FRAME, true) && checked == CaptureController.MODE_BOTH;
        for (int i = 0; i < modeRow.getChildCount(); i++) {
            RadioButton rb = (RadioButton) modeRow.getChildAt(i);
            boolean selected = (i == checked);
            // 20261223-15：中性细描边 + 选中右上角青绿对勾，不再使用青绿描边
            rb.setBackground(new ModeTileDrawable(selected, getResources().getDisplayMetrics().density,
                    ACCENT, UNCHECK_STROKE));
            Drawable icon = rb.getCompoundDrawables()[1];
            if (icon instanceof ModeIconDrawable) {
                // 仅「上下双屏」外框在带壳开关开启时为实线，其余始终虚线
                ((ModeIconDrawable) icon).setVisualState(selected, frameOn);
            } else if (icon != null) {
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
        float density = getResources().getDisplayMetrics().density;
        for (int i = 0; i < colorGroup.getChildCount(); i++) {
            RadioButton rb = (RadioButton) colorGroup.getChildAt(i);
            boolean comingSoon = i < COLOR_COMING_SOON.length && COLOR_COMING_SOON[i];
            boolean selected = (i == checked) && !comingSoon;
            // 20261223-13：缩略图卡片底：白底圆角 + 描边 + 选中右上角对勾徽标
            rb.setBackground(new ColorTileDrawable(density));
            Drawable top = rb.getCompoundDrawables()[1];
            if (top instanceof ThumbDrawable) {
                ((ThumbDrawable) top).setSelected(selected);
            }
            rb.setTextColor(selected ? ACCENT : TEXT_SUB);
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
        // 20261223-21：悬浮球等外部途径改模式时，联动带壳合成开关可用状态
        syncFrameOnlySwitch();
        updateModeCards();
    }

    /**
     * 自愈：若用户此前开启过悬浮球且仍有悬浮窗权限，确保服务在运行。
     * 覆盖安装、系统回收服务或重启后首次打开 App 时球会自动恢复，
     * 避免“开关显示开、悬浮球却不在”。服务已在运行时 startService 仅回调
     * onStartCommand（幂等，不会重复 addView）。
     */
    private void ensureBallService() {
        // code-20261225-08：默认开启；仅当用户在长按菜单主动关闭悬浮球（KEY_BALL=false）时不自动拉起。
        boolean enabled = getSharedPreferences(CaptureController.PREFS, 0)
                .getBoolean(CaptureController.KEY_BALL, true);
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
            // 个别 ROM 限制后台启动前台服务；页脚仍保留「开启悬浮球」可手动重试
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
                }), 150);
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
