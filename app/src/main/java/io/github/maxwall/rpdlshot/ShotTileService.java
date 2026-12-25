package io.github.maxwall.rpdlshot;

import android.app.PendingIntent;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;
import android.widget.Toast;

/**
 * 下拉快捷设置里的「双屏截图」磁贴。
 * 点击后系统会收起 QS 面板，延迟一小段时间再截图，避免把系统面板截进去。
 * 磁贴按设置里的当前模式截图（默认双屏）；截图期间同样隐藏悬浮球。
 */
public class ShotTileService extends TileService {

    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean working;

    @Override
    public void onStartListening() {
        super.onStartListening();
        // 面板展开可见磁贴时后台预热，点磁贴时尽量走热连接
        CaptureController.warmUp(this);
    }

    @Override
    public void onClick() {
        super.onClick();
        if (working) return;

        if (!CaptureController.isReady(this)) {
            Toast.makeText(this, R.string.need_authorize, Toast.LENGTH_LONG).show();
            CaptureController.notifyResult(this, getString(R.string.app_name),
                    getString(R.string.need_authorize));
            // 打开主界面完成 Shizuku 授权
            Intent i = new Intent(this, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            if (Build.VERSION.SDK_INT >= 34) {
                startActivityAndCollapse(i);
            } else {
                PendingIntent pi = PendingIntent.getActivity(this, 0, i,
                        PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
                startActivityAndCollapse(pi);
            }
            return;
        }

        working = true;
        setTileState(Tile.STATE_ACTIVE);
        // 悬浮球是全局 overlay，截图前隐藏，避免被截入主屏
        FloatingBallService.setBallHidden(true);

        // code-20261225-30：若自定义槽位启用了「截图延时」，等待 N 秒后再响快门并截图
        int delaySec = CaptureController.getCaptureDelaySeconds(this);
        if (delaySec > 0) {
            Toast.makeText(this, getString(R.string.capture_delay_start, delaySec),
                    Toast.LENGTH_SHORT).show();
        }
        long waitMs = delaySec * 1000L + 150L;
        // capture 内部会先经 shell 收起 QS 面板再留收起间隔；外层只留一小段缓冲让磁贴状态落定。
        handler.postDelayed(() -> {
            CaptureController.playShutter(getApplicationContext());
            CaptureController.capture(getApplicationContext(),
                    CaptureController.getMode(this), true,
                    new CaptureController.Callback() {
                        @Override
                        public void onDone(int savedCount, String message, android.net.Uri shareUri) {
                            working = false;
                            FloatingBallService.setBallHidden(false);
                            setTileState(Tile.STATE_INACTIVE);
                            if (!getString(R.string.capture_success).equals(message)) {
                                Toast.makeText(ShotTileService.this, message, Toast.LENGTH_SHORT).show();
                            }
                            CaptureController.notifyResult(ShotTileService.this,
                                    getString(R.string.app_name), message);
                            // code-20261225-57：截图后的 ShareBubble 彻底取消，不再弹分享气泡
                        }

                        @Override
                        public void onError(String message) {
                            working = false;
                            FloatingBallService.setBallHidden(false);
                            setTileState(Tile.STATE_UNAVAILABLE);
                            Toast.makeText(ShotTileService.this, message, Toast.LENGTH_LONG).show();
                            CaptureController.notifyResult(ShotTileService.this,
                                    getString(R.string.app_name), message);
                        }
                    });
        }, waitMs);
    }

    private void setTileState(int state) {
        try {
            Tile tile = getQsTile();
            if (tile == null) return;
            tile.setState(state);
            tile.updateTile();
        } catch (Throwable ignored) {
        }
    }
}
