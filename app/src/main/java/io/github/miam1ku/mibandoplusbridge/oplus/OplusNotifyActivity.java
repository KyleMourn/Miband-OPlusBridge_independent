// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.oplus;

import android.Manifest;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.provider.Settings;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;
import io.github.miam1ku.mibandoplusbridge.notify.BandNotificationListener;
import io.github.miam1ku.mibandoplusbridge.notify.HealthListenerState;
import io.github.miam1ku.mibandoplusbridge.notify.PhoneDnd;
import io.github.miam1ku.mibandoplusbridge.protocol.BandMiscSettings;
import io.github.miam1ku.mibandoplusbridge.service.BandLiveService;
import io.github.miam1ku.mibandoplusbridge.ui.BridgeScreen;
import io.github.miam1ku.mibandoplusbridge.ui.BridgeScreen.Tone;

/** Notification, call and do-not-disturb settings, self-drawn and wired to the bridge prefs. */
public final class OplusNotifyActivity extends AppCompatActivity {

    private BridgeScreen screen;
    private static final int CALL_PERMISSIONS = 2;
    private SharedPreferences settings;
    private TextView hostRecovery;
    private android.view.View hostRecoveryAction;
    private TextView accessStatus;
    private TextView dndStatus;
    private TextView bandDndStatus;
    private MaterialSwitch notifySwitch;
    private MaterialSwitch bodySwitch;
    private MaterialButton screenOnRow;
    private MaterialButton readBandDndButton;
    private MaterialSwitch callSwitch;
    private TextView callStatus;
    private MaterialSwitch dndSwitch;
    private boolean rendering;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        settings = getSharedPreferences(BandNotificationListener.SETTINGS, MODE_PRIVATE);
        screen = BridgeScreen.attach(this, "消息与提醒", true);
        buildNotify();
        buildCalls();
        buildDnd();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    private void buildNotify() {
        screen.heading("消息通知");
        LinearLayout card = screen.card();
        notifySwitch = screen.switchRow(card, "转发通知到手环", "开启后将手机通知转发到手环。");
        notifySwitch.setOnCheckedChangeListener((view, checked) -> {
            if (rendering) return;
            save("enabled", checked);
            refreshNotificationStatus();
        });
        bodySwitch = screen.switchRow(card, "显示消息内容", "关闭后只提示应用名与「新消息」。");
        bodySwitch.setOnCheckedChangeListener((view, checked) -> save("showBody", checked));
        screenOnRow = screen.outlined(card, "亮屏通知", this::chooseScreenOnPush);
        screen.caption(card, "只影响桥接自己的应用通知；应用名单和勿扰仍然有效。");
        screen.navRow(card, "应用通知名单", () -> startActivity(new Intent(this, OplusAppsActivity.class)));
        accessStatus = screen.caption(card, "正在检查通知使用权…");
        screen.textButton(card, "打开通知使用权", this::openListenerSettings);
        screen.textButton(card, "刷新通知状态", this::refreshNotificationStatus);
        screen.textButton(card, "打开系统通知设置", this::openAppNotificationSettings);
        hostRecovery = screen.caption(card, "重新授权 OPPO 健康的通知使用权后，宿主可转发手机通知。");
        hostRecoveryAction = screen.outlined(card, "打开 OPPO 健康通知使用权", this::openHealthListenerSettings);
    }

    private void buildCalls() {
        screen.heading("来电");
        LinearLayout card = screen.card();
        callSwitch = screen.switchRow(card, "来电提醒", "允许桥接监听手机通话状态。来电名称取决于系统拨号器提供的信息。");
        callSwitch.setOnCheckedChangeListener((view, checked) -> {
            if (rendering) return;
            save("callsEnabled", checked);
            refreshCallStatus();
        });
        callStatus = screen.bodyText(card, "");
        screen.outlined(card, "授予来电权限", this::ensureCallPermissions);
        screen.outlined(card, "打开应用权限设置", () -> startActivity(new Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:" + getPackageName()))));
        screen.outlined(card, "刷新来电状态", this::refreshCallStatus);
        screen.caption(card, "手环端支持来电提醒；授予通话控制权限后可尝试从手环挂断。接听与短信回复请用手机。");
    }

    private void ensureCallPermissions() {
        boolean phone = checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED;
        boolean hangup = checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED;
        if (phone && hangup) { refreshCallStatus(); return; }
        if (!phone && !hangup) {
            requestPermissions(new String[]{Manifest.permission.READ_PHONE_STATE, Manifest.permission.ANSWER_PHONE_CALLS},
                    CALL_PERMISSIONS);
        } else if (!phone) {
            requestPermissions(new String[]{Manifest.permission.READ_PHONE_STATE}, CALL_PERMISSIONS);
        } else {
            requestPermissions(new String[]{Manifest.permission.ANSWER_PHONE_CALLS}, CALL_PERMISSIONS);
        }
    }

    private void openHealthListenerSettings() {
        Intent detail = new Intent("android.settings.NOTIFICATION_LISTENER_DETAIL_SETTINGS");
        detail.putExtra("android.provider.extra.NOTIFICATION_LISTENER_COMPONENT_NAME",
                "com.heytap.health/com.heytap.health.watch.commonnotification.HeytapNotificationListenerService");
        try {
            startActivity(detail);
        } catch (RuntimeException failure) {
            try {
                startActivity(new Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"));
            } catch (RuntimeException ignored) {
                hostRecovery.setText("在系统设置 → 通知 → 通知使用权中找到 OPPO 健康。");
            }
        }
    }

    private void refreshHostRecovery() {
        boolean show = io.github.miam1ku.mibandoplusbridge.service.OppoHealthIntegration.enabled(this)
                && settings.getBoolean("healthSecure", false)
                && !settings.getBoolean("healthApproved", true)
                && settings.getBoolean("healthGrantFailed", false);
        int visibility = show ? android.view.View.VISIBLE : android.view.View.GONE;
        hostRecovery.setVisibility(visibility);
        hostRecoveryAction.setVisibility(visibility);
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == CALL_PERMISSIONS) {
            BandLiveService.refreshNotificationSettings(this);
            refreshCallStatus();
        }
    }

    private void refreshCallStatus() {
        boolean enabled = settings.getBoolean("callsEnabled", false);
        boolean phone = checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED;
        boolean hangup = checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED;
        boolean connected = BandLiveService.notificationSessionReady(this);
        boolean ready = connected && BandLiveService.callMonitorReady(this);
        callStatus.setText(!enabled ? "来电提醒已关闭。" : !phone ? "请在应用权限设置中允许读取通话状态。"
                : !connected ? "等手环连接后才能转发来电。" : !ready ? "正在等待通话监听，请检查手机的电话与 SIM 状态。"
                : hangup ? "通话监听已就绪，已授予挂断所需权限。" : "通话监听已就绪。如需从手环挂断，请授予通话控制权限。");
        screen.setTone(callStatus, ready && enabled ? Tone.POSITIVE : enabled ? Tone.ATTENTION : Tone.NEUTRAL);
    }

    private void buildDnd() {
        screen.heading("勿扰");
        LinearLayout card = screen.card();
        dndStatus = screen.bodyText(card, "");
        dndSwitch = screen.switchRow(card, "手机勿扰", "这个开关只改变手机的勿扰模式。");
        dndSwitch.setOnCheckedChangeListener((view, checked) -> applyDnd(checked));
        screen.textButton(card, "打开勿扰权限设置", () -> {
            try {
                startActivity(new Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS));
            } catch (Exception ignored) {
                startActivity(new Intent(Settings.ACTION_SETTINGS));
            }
        });
        bandDndStatus = screen.bodyText(card, "手环勿扰同步：等待读取");
        screen.caption(card, "请在手环上设置「同步手机勿扰」。桥接确认开启后，手环才会跟随手机勿扰。");
        readBandDndButton = screen.outlined(card, "读取手环勿扰同步状态", this::readBandDnd);
    }

    private void readBandDnd() {
        long session = BandLiveService.notificationSessionId();
        if (session == 0) {
            bandDndStatus.setText("请连接手环后再读取勿扰同步状态。");
            return;
        }
        readBandDndButton.setEnabled(false);
        bandDndStatus.setText("正在读取手环勿扰同步状态…");
        BandLiveService.readBandMisc(session).whenComplete((value, error) -> runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            readBandDndButton.setEnabled(true);
            int enabled = error == null && session == BandLiveService.notificationSessionId()
                    ? BandMiscSettings.DND_SYNC.value(value).orElse(-1) : -1;
            bandDndStatus.setText("手环勿扰同步：" + switch (enabled) {
                case 0 -> "关闭";
                case 1 -> "开启";
                default -> "待确认，请重新读取或在手环上查看";
            });
        }));
    }

    private void save(String key, boolean value) {
        if (rendering) return;
        settings.edit().putBoolean(key, value).apply();
    }

    private int screenOnChoice() {
        String key = BandNotificationListener.LOCAL_SCREEN_ON_PUSH;
        return settings.contains(key) ? (settings.getBoolean(key, true) ? 1 : 2) : 0;
    }

    private void refreshScreenOnRow() {
        screenOnRow.setText("亮屏通知 · " + switch (screenOnChoice()) {
            case 1 -> "允许";
            case 2 -> "锁屏或熄屏时转发";
            default -> defaultScreenOnLabel();
        });
    }

    private void chooseScreenOnPush() {
        new MaterialAlertDialogBuilder(this).setTitle("亮屏通知")
                .setSingleChoiceItems(new String[]{defaultScreenOnLabel(), "允许", "锁屏或熄屏时转发"},
                        screenOnChoice(), (dialog, choice) -> {
                            var edit = settings.edit();
                            String key = BandNotificationListener.LOCAL_SCREEN_ON_PUSH;
                            if (choice == 0) edit.remove(key); else edit.putBoolean(key, choice == 1);
                            edit.apply();
                            refreshScreenOnRow();
                            dialog.dismiss();
                        }).setNegativeButton("取消", null).show();
    }

    private String defaultScreenOnLabel() {
        return io.github.miam1ku.mibandoplusbridge.service.OppoHealthIntegration.enabled(this)
                ? "沿用宿主规则" : "桥接默认允许";
    }

    private void openListenerSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                    .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                            new ComponentName(this, BandNotificationListener.class).flattenToString()));
        } catch (Exception ignored) {
            startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
        }
    }

    private void openAppNotificationSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()));
        } catch (Exception ignored) {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.parse("package:" + getPackageName())));
        }
    }

    private void applyDnd(boolean on) {
        if (rendering) return;
        PhoneDnd.Attempt attempt = PhoneDnd.apply(this, on);
        refreshDnd();
        if (!attempt.applied()) {
            dndStatus.setText(!attempt.policy()
                    ? "请在权限设置中打开桥接的勿扰访问。"
                    : "请在手机快捷面板手动切换勿扰。");
            screen.setTone(dndStatus, Tone.ATTENTION);
        }
    }

    private void refresh() {
        if (notifySwitch == null) return;
        rendering = true;
        try {
            notifySwitch.setChecked(settings.getBoolean("enabled", true));
            bodySwitch.setChecked(settings.getBoolean("showBody", true));
            callSwitch.setChecked(settings.getBoolean("callsEnabled", false));
        } finally { rendering = false; }
        refreshScreenOnRow();
        refreshNotificationStatus();
        refreshHostRecovery();
        refreshCallStatus();
        refreshDnd();
    }

    enum NotificationStatus { OFF, HOST_ACTIVE, NEED_ACCESS, WAIT_LISTENER, WAIT_BAND, READY }

    static NotificationStatus notificationStatus(boolean enabled, boolean hostActive,
            boolean granted, boolean listening, boolean linked) {
        if (!enabled) return NotificationStatus.OFF;
        if (hostActive) return NotificationStatus.HOST_ACTIVE;
        if (!granted) return NotificationStatus.NEED_ACCESS;
        if (!listening) return NotificationStatus.WAIT_LISTENER;
        return linked ? NotificationStatus.READY : NotificationStatus.WAIT_BAND;
    }

    private void refreshNotificationStatus() {
        NotificationStatus status = notificationStatus(settings.getBoolean("enabled", true),
                HealthListenerState.active(this), BandNotificationListener.accessGranted(this),
                BandNotificationListener.listenerConnected(), BandLiveService.notificationSessionReady(this));
        accessStatus.setText(switch (status) {
            case OFF -> "消息转发已关闭，可在上方开启。";
            case HOST_ACTIVE -> "OPPO 健康通知通道正在使用，本地通知监听让位。";
            case NEED_ACCESS -> "请打开本应用的通知使用权，启用本地通知监听。";
            case WAIT_LISTENER -> "已授予通知使用权，正在等待系统启动监听服务。";
            case WAIT_BAND -> "本地通知监听已就绪，等待手环连接。";
            case READY -> "本地通知监听已就绪，手环已连接。实际显示以手环为准。";
        });
        screen.setTone(accessStatus, switch (status) {
            case READY -> Tone.POSITIVE;
            case OFF, HOST_ACTIVE -> Tone.NEUTRAL;
            default -> Tone.ATTENTION;
        });
    }

    private void refreshDnd() {
        int filter = PhoneDnd.currentFilter(this);
        boolean dnd = PhoneDnd.blocksNotifications(filter);
        rendering = true;
        try {
            dndSwitch.setChecked(dnd);
            dndSwitch.setEnabled(filter != PhoneDnd.UNKNOWN && PhoneDnd.policyGranted(this));
        } finally { rendering = false; }
        dndStatus.setText(filter == PhoneDnd.UNKNOWN ? "请在手机快捷面板查看当前勿扰状态。"
                : dnd ? "手机当前处于勿扰。" : "手机勿扰当前关闭。");
        screen.setTone(dndStatus, dnd ? Tone.ACTIVE : Tone.NEUTRAL);
    }
}
