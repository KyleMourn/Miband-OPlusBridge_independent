// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.oplus;

import android.os.Bundle;
import android.widget.TextView;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import io.github.miam1ku.mibandoplusbridge.data.LocalPrefs;
import io.github.miam1ku.mibandoplusbridge.protocol.BandMiscSettings;
import io.github.miam1ku.mibandoplusbridge.protocol.BandSystemSettingsCommand;
import io.github.miam1ku.mibandoplusbridge.service.BandLiveService;
import io.github.miam1ku.mibandoplusbridge.ui.BridgeScreen;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto;

public final class OplusDisplayActivity extends AppCompatActivity {
    private static final String[] WEAR_LABELS = {"手环（常规佩戴）", "露扣佩戴", "吊坠 / 项链"};

    private TextView wearValue;
    private TextView status;
    private TextView probeStatus;
    private TextView wakeProbeStatus;
    private MaterialButton wakeProbe;
    private MaterialButton wearAction;
    private MaterialButton readAction;
    private XiaomiProto.MiscSettingSet baseline;
    private long session;
    private boolean busy;

    @Override protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        var screen = BridgeScreen.attach(this, "屏幕与佩戴", true);
        var display = screen.section("屏幕");
        screen.bodyText(display, "请在手环上调整亮度、抬腕亮屏和息屏时间。");
        wakeProbeStatus = screen.caption(display, "抬腕亮屏：等待读取");
        wakeProbe = screen.outlined(display, "读取抬腕亮屏", this::probeWake);

        var wearing = screen.section("佩戴");
        wearValue = screen.bodyText(wearing, "等待读取手环设置");
        wearAction = screen.outlined(wearing, "更改佩戴方式", this::pickWearing);
        screen.caption(wearing, "可在常规佩戴和露扣佩戴之间切换。吊坠模式仅供查看。");
        status = screen.caption(wearing, "读取后显示手环佩戴方式。");
        readAction = screen.textButton(wearing, "重新读取佩戴方式", this::readFromBand);

        var diagnostics = screen.card(screen.expander("高级诊断"));
        screen.outlined(diagnostics, "检查手环系统设置", this::probeSystem);
        screen.outlined(diagnostics, "检查全部系统读取项", this::sweepSystem);
        probeStatus = screen.caption(diagnostics, "仅查询当前配置，结果见设备日志。");
        var cameraStatus = screen.caption(diagnostics, "遥控拍照：等待读取蓝牙快门状态");
        screen.outlined(diagnostics, "读取蓝牙快门状态", () -> probeCamera(cameraStatus));
        updateControls();
    }

    @Override protected void onResume() {
        super.onResume();
        if (!busy) readFromBand();
    }

    private void readFromBand() {
        if (busy) return;
        long requested = BandLiveService.notificationSessionId();
        if (requested == 0) {
            finish(null, 0, "请连接手环后再读取设置。");
            return;
        }
        begin("正在向手环读取设置…");
        BandLiveService.readBandMisc(requested).whenComplete((settings, error) -> runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            if (error != null || requested != BandLiveService.notificationSessionId()) {
                finish(null, 0, "等待读取当前手环设置，请重新读取。");
                return;
            }
            finish(settings, requested, "已读取手环当前设置。");
        }));
    }

    private void pickWearing() {
        var current = baseline;
        long snapshotSession = session;
        if (busy || current == null || !BandMiscSettings.WEARING.canEdit(current)) return;
        int mode = BandMiscSettings.WEARING.value(current).orElseThrow();
        String[] choices = {WEAR_LABELS[0], WEAR_LABELS[1]};
        choices[mode] += "（当前）";
        new MaterialAlertDialogBuilder(this).setTitle("佩戴方式").setItems(choices, (dialog, selected) -> {
            if (snapshotSession == session && current == baseline && selected != mode) write(BandMiscSettings.WEARING, selected);
        }).setNegativeButton("取消", null).show();
    }

    private void write(BandMiscSettings setting, int wanted) {
        if (busy || baseline == null || !setting.canEdit(baseline)) return;
        long requested = session;
        if (requested != BandLiveService.notificationSessionId()) {
            finish(null, 0, "连接已变化，请重新读取后再修改。");
            return;
        }
        begin("正在保存并复核手环设置…");
        BandLiveService.changeBandMisc(requested, baseline, setting, wanted)
                .whenComplete((result, error) -> runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    if (error != null || requested != BandLiveService.notificationSessionId()) {
                        finish(null, 0, "请重新读取手环设置以确认写入结果。");
                        return;
                    }
                    finish(result.settings(), requested, result.matched() ? "已保存，手环回读一致。"
                            : "请以手环回读为准，页面已显示当前设置。");
                }));
    }

    private void begin(String text) {
        busy = true;
        status.setText(text);
        updateControls();
    }

    private void finish(XiaomiProto.MiscSettingSet value, long confirmedSession, String text) {
        busy = false;
        baseline = value;
        session = confirmedSession;
        status.setText(text);
        updateControls();
    }

    private void updateControls() {
        int mode = baseline == null ? -1 : BandMiscSettings.WEARING.value(baseline).orElse(-1);
        wearValue.setText("当前佩戴：" + (mode >= 0 && mode < WEAR_LABELS.length ? WEAR_LABELS[mode] : "待确认"));
        boolean editable = !busy && baseline != null && "miwear.watch.o66tc".equals(
                LocalPrefs.open(this, "band-state").getString("modelId", ""));
        wearAction.setEnabled(editable && BandMiscSettings.WEARING.canEdit(baseline));
        readAction.setEnabled(!busy);
    }

    private void probeWake() {
        long session = BandLiveService.notificationSessionId();
        if (session == 0) { wakeProbeStatus.setText("请连接手环后再读取。"); return; }
        wakeProbe.setEnabled(false);
        wakeProbeStatus.setText("正在读取抬腕亮屏…");
        BandLiveService.probeRaiseToWake(session).whenComplete((setting, error) -> runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            wakeProbe.setEnabled(true);
            if (error != null || session != BandLiveService.notificationSessionId()) {
                wakeProbeStatus.setText("此连接的抬腕设置待确认，请以手环页面为准。");
            } else {
                wakeProbeStatus.setText("抬腕亮屏：" + switch (setting.getMode()) {
                    case 0 -> "全天";
                    case 1 -> String.format(java.util.Locale.ROOT, "%02d:%02d–%02d:%02d",
                            setting.getStart().getHour(), setting.getStart().getMinute(),
                            setting.getEnd().getHour(), setting.getEnd().getMinute());
                    default -> "关闭";
                });
            }
        }));
    }

    private void probeSystem() {
        probeStatus.setText("正在探测手环系统设置…");
        for (var probe : BandSystemSettingsCommand.systemProbes()) {
            BandLiveService.sendSessionCommand(probe);
        }
        probeStatus.setText("探测请求已发出，收到的应答会写进设备日志。");
    }

    private void probeCamera(TextView result) {
        long current = BandLiveService.notificationSessionId();
        if (current == 0) { result.setText("请连接手环后再读取蓝牙快门状态。"); return; }
        result.setText("正在读取蓝牙快门状态…");
        BandLiveService.probeCameraHid(current).whenComplete((enabled, error) -> runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            if (error != null || BandLiveService.notificationSessionId() != current) {
                result.setText("快门状态待确认，请在手环上查看。");
            } else {
                result.setText(enabled ? "手环蓝牙快门：开启" : "手环蓝牙快门：关闭");
            }
        }));
    }

    /** Reads every remaining system getter with a small gap, then reports what answered. */
    private void sweepSystem() {
        var commands = BandSystemSettingsCommand.systemSweep();
        probeStatus.setText("正在全量探测 " + commands.length + " 个读取项…");
        for (int i = 0; i < commands.length; i++) {
            final var command = commands[i];
            new android.os.Handler(android.os.Looper.getMainLooper())
                    .postDelayed(() -> BandLiveService.sendSessionCommand(command), 350L * i);
        }
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                () -> probeStatus.setText("检查请求已发送，请在设备日志中查看手环回应。"),
                350L * commands.length + 600L);
    }

}
