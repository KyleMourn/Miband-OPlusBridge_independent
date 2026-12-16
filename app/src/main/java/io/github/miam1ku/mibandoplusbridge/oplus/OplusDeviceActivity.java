// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.oplus;

import android.database.ContentObserver;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import io.github.miam1ku.mibandoplusbridge.DeviceLogActivity;
import io.github.miam1ku.mibandoplusbridge.MainActivity;
import io.github.miam1ku.mibandoplusbridge.data.BandCatalog;
import io.github.miam1ku.mibandoplusbridge.data.BandStateRepository;
import io.github.miam1ku.mibandoplusbridge.data.LocalPrefs;
import io.github.miam1ku.mibandoplusbridge.integration.DeviceCardProvider;
import io.github.miam1ku.mibandoplusbridge.service.BandLiveService;
import io.github.miam1ku.mibandoplusbridge.ui.BridgeScreen;
import io.github.miam1ku.mibandoplusbridge.ui.BandConnectionStatus;
import io.github.miam1ku.mibandoplusbridge.ui.BridgeScreen.Tone;

/** Battery, firmware and identity facts the band reported during its last handshake. */
public final class OplusDeviceActivity extends AppCompatActivity {

    private BridgeScreen screen;
    private TextView statusLine;
    private TextView batteryLine;
    private TextView syncLine;
    private TextView syncRequest;
    private TextView infoLine;
    private SyncStamp pending;
    private boolean observing;
    private final LocalDayChanges dayChanges = new LocalDayChanges(this::render);
    private final ContentObserver observer = new ContentObserver(new Handler(Looper.getMainLooper())) {
        @Override public void onChange(boolean selfChange) {
            if (observing) render();
        }
    };

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        screen = BridgeScreen.attach(this, "电量与固件", true);

        screen.heading("当前状态");
        LinearLayout card = screen.card();
        statusLine = screen.title(card, "—");
        batteryLine = screen.bodyText(card, "");
        syncLine = screen.caption(card, "");
        syncRequest = screen.caption(card, "");
        syncRequest.setVisibility(View.GONE);
        screen.filled(card, "立即同步", () -> {
            SyncStamp before = syncStamp(LocalPrefs.open(this, "band-state"));
            String accepted = BandLiveService.requestManualSync(this);
            boolean queued = "ACCEPTED".equals(accepted);
            pending = queued ? before : null;
            syncRequest.setText(switch (accepted) {
                case "ACCEPTED" -> "同步请求已提交，等待手环同步。";
                case "NATIVE_OWNERSHIP_REQUIRED" -> "请在连接管理中确认接管。";
                case "DEVICE_NOT_REGISTERED" -> "请在连接管理中添加手环。";
                default -> "请到连接管理检查连接。";
            });
            screen.setTone(syncRequest, queued ? Tone.ACTIVE : Tone.ATTENTION);
            syncRequest.setVisibility(View.VISIBLE);
            if (queued) render();
        });
        screen.outlined(card, "连接管理", () -> startActivity(MainActivity.connectionIntent(this)));
        screen.outlined(card, "设备日志", () -> startActivity(new android.content.Intent(this, DeviceLogActivity.class)));

        screen.heading("设备信息");
        LinearLayout infoCard = screen.card();
        infoLine = screen.bodyText(infoCard, "正在读取…");

        screen.heading("说明");
        LinearLayout note = screen.card();
        screen.bodyText(note, "连接握手时，手环上报电量、固件和硬件版本。");
        screen.caption(note, "本页仅查看固件版本。升级由小米运动健康管理。");
    }

    @Override
    protected void onStart() {
        super.onStart();
        dayChanges.register(this);
        observing = true;
        getContentResolver().registerContentObserver(DeviceCardProvider.URI, false, observer);
        render();
    }

    @Override protected void onStop() {
        observing = false;
        getContentResolver().unregisterContentObserver(observer);
        unregisterReceiver(dayChanges);
        super.onStop();
    }

    record SyncStamp(String device, long atMs) {
        boolean supersededBy(SyncStamp current) {
            return !device.equals(current.device) || current.atMs > atMs;
        }
    }

    private static SyncStamp syncStamp(LocalPrefs state) {
        return new SyncStamp(state.getString("deviceId", ""), state.getLong("lastSyncAtMs", 0));
    }

    private void render() {
        LocalPrefs state = LocalPrefs.open(this, "band-state");
        SyncStamp current = syncStamp(state);
        if (pending != null && pending.supersededBy(current)) {
            pending = null;
            syncRequest.setVisibility(View.GONE);
        }
        boolean registered = new BandStateRepository(this).isRegistered();
        String name = registered
                ? BandCatalog.displayName(state.getString("modelId", ""), state.getString("name", ""))
                : "等待添加手环";
        var connection = BandConnectionStatus.read(this, registered, state.getBoolean("connected", false));
        boolean connected = connection == BandConnectionStatus.CONNECTED;
        int battery = state.getInt("battery", -1);
        boolean charging = state.getBoolean("charging", false);

        statusLine.setText(name);
        screen.setTone(statusLine, connected ? Tone.POSITIVE : Tone.NEUTRAL);
        if (!registered) {
            batteryLine.setText("请在「连接管理」导入已绑定的手环。");
            syncLine.setText("");
            infoLine.setText("—");
            return;
        }
        StringBuilder batteryText = new StringBuilder();
        if (battery >= 0 && battery <= 100) {
            batteryText.append("电量 ").append(battery).append('%');
        } else {
            batteryText.append("等待手环上报电量");
        }
        batteryText.append(" · ").append(connection.label);
        batteryText.append(connected && charging ? " · 充电中" : "");
        batteryLine.setText(batteryText.toString());

        long lastSync = current.atMs();
        syncLine.setText(lastSync > 0
                ? "最后一次同步 " + new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm",
                        java.util.Locale.getDefault()).format(new java.util.Date(lastSync))
                : "等待首次同步。");

        String mac = state.getString("mac", "");
        String firmware = state.getString("verifiedFirmware", "");
        String hardware = state.getString("verifiedHardware", "");
        String sku = state.getString("sku", "");
        String modelId = state.getString("modelId", "");
        String deviceId = state.getString("deviceId", "");
        StringBuilder info = new StringBuilder();
        info.append("型号：").append(BandCatalog.displayName(modelId, "待确认")).append('\n');
        if (!modelId.isEmpty()) info.append("型号标识：").append(modelId).append('\n');
        if (!mac.isEmpty()) info.append("蓝牙地址：").append(mac).append('\n');
        info.append("固件版本：").append(firmware.isEmpty() ? "等待读取" : firmware).append('\n');
        info.append("硬件版本：").append(hardware.isEmpty() ? "等待读取" : hardware).append('\n');
        if (!sku.isEmpty()) info.append("SKU：").append(sku).append('\n');
        if (!deviceId.isEmpty()) {
            info.append("设备 ID：").append(deviceId.length() > 16
                    ? deviceId.substring(0, 16) + "…" : deviceId);
        }
        infoLine.setText(info.toString().trim());
    }
}
