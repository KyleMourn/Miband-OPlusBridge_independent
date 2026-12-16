// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.oplus;

import android.os.Bundle;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.appcompat.app.AppCompatActivity;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.button.MaterialButton;
import io.github.miam1ku.mibandoplusbridge.data.LocalPrefs;
import io.github.miam1ku.mibandoplusbridge.protocol.BandCustomVibrationSnapshot;
import io.github.miam1ku.mibandoplusbridge.protocol.BandSystemSettingsCommand;
import io.github.miam1ku.mibandoplusbridge.service.BandLiveService;
import io.github.miam1ku.mibandoplusbridge.ui.BridgeScreen;
import java.util.HashMap;
import java.util.StringJoiner;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto;

/** Shows the live assignment and stored-pattern tables independently. */
public final class OplusVibrationActivity extends AppCompatActivity {
    private BridgeScreen screen;
    private LinearLayout rows;
    private LinearLayout storedRows;
    private TextView status;
    private MaterialButton refresh;
    private int generation;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        screen = BridgeScreen.attach(this, "振动配置", true);
        screen.heading("当前分配");
        var card = screen.card();
        status = screen.bodyText(card, "正在读取手环…");
        refresh = screen.outlined(card, "重新读取", this::load);
        rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        card.addView(rows);
        screen.caption(card, "小米手环 10 陶瓷版的来电和应用通知可切换默认或跳跃振动。其余分配供查看。");
        screen.heading("自定义振动");
        var storedCard = screen.card();
        screen.caption(storedCard, "此处仅显示模式和分配。请在小米运动健康中管理自定义节奏。");
        storedRows = new LinearLayout(this);
        storedRows.setOrientation(LinearLayout.VERTICAL);
        storedCard.addView(storedRows);
    }

    @Override protected void onStart() { super.onStart(); load(); }
    @Override protected void onStop() { generation++; super.onStop(); }

    private void load() {
        int token = ++generation;
        long session = BandLiveService.notificationSessionId();
        clearSnapshot();
        if (session == 0) { refresh.setEnabled(true); status.setText("请连接手环后重新读取。"); return; }
        refresh.setEnabled(false);
        status.setText("正在读取手环振动配置…");
        BandLiveService.readVibrationPatterns(session).whenComplete((patterns, error) -> runOnUiThread(() -> {
            if (token != generation) return;
            refresh.setEnabled(true);
            if (error != null || session != BandLiveService.notificationSessionId()) {
                status.setText("等待读取当前手环设置，请重新读取。");
                return;
            }
            render(token, session, patterns);
            status.setText("已读取手环振动配置。");
        }));
    }

    private void clearSnapshot() {
        rows.removeAllViews();
        storedRows.removeAllViews();
    }

    private void render(int token, long session, XiaomiProto.VibrationPatterns patterns) {
        clearSnapshot();
        boolean band10 = "miwear.watch.o66tc".equals(LocalPrefs.open(this, "band-state").getString("modelId", ""));
        boolean completeBand10Assignments = band10 && BandCustomVibrationSnapshot.hasCompleteBand10Assignments(patterns);
        var names = new HashMap<Integer, String>();
        for (var pattern : patterns.getCustomVibrationPatternList()) {
            if (pattern.hasId() && !pattern.getName().isBlank()
                    && BandCustomVibrationSnapshot.hasUniqueId(patterns, pattern.getId())) {
                names.put(pattern.getId(), pattern.getName());
            }
        }
        for (var assignment : patterns.getNotificationTypeList()) {
            if (!assignment.hasNotificationType()) {
                screen.bodyText(rows, "类别与分配待确认");
                continue;
            }
            int id = assignment.getNotificationType();
            int preset = assignment.getPreset();
            String value = !assignment.hasPreset() ? "待确认" : preset == 0 ? "默认"
                    : band10 && preset == 254 ? "跳跃" : names.getOrDefault(preset, "预设编号 " + Integer.toUnsignedString(preset));
            String label = category(id) + " · " + value;
            int current = BandSystemSettingsCommand.vibrationPreset(patterns, id).orElse(-1);
            if (completeBand10Assignments && BandSystemSettingsCommand.editableVibrationCategory(id)
                    && (current == 0 || current == 254)) {
                screen.navRow(rows, label, () -> choose(token, session, patterns, id, current));
            } else {
                screen.bodyText(rows, label);
            }
        }
        if (band10 && !completeBand10Assignments) screen.caption(rows, "请重新读取完整分配表后切换预设。");
        renderStored(patterns, band10, completeBand10Assignments);
    }

    private void renderStored(XiaomiProto.VibrationPatterns patterns, boolean band10, boolean completeAssignments) {
        boolean hasCustom = false;
        for (var pattern : patterns.getCustomVibrationPatternList()) {
            if (pattern.hasId() && band10 && BandCustomVibrationSnapshot.isBand10Protected(pattern.getId())) continue;
            hasCustom = true;
            boolean knownId = pattern.hasId();
            int id = pattern.getId();
            String title = pattern.getName().isBlank() ? "自定义模式" : pattern.getName();
            screen.bodyText(storedRows, title + (knownId ? " · 编号 " + Integer.toUnsignedString(id) : " · 编号待确认"));
            String type = pattern.hasType() && pattern.getType() != 0 ? category(pattern.getType()) : "类别待确认";
            String usage = "分配状态待确认";
            if (knownId && id != 0 && BandCustomVibrationSnapshot.hasUniqueId(patterns, id)) {
                var assignments = BandCustomVibrationSnapshot.reportedAssignments(patterns, id);
                if (!assignments.isEmpty()) {
                    var labels = new StringJoiner("、");
                    for (int assignment : assignments) labels.add(category(assignment));
                    usage = "已分配给：" + labels;
                } else if (completeAssignments) {
                    usage = "正在使用此模式的类别：0 个";
                }
            }
            screen.caption(storedRows, type + " · " + usage);
        }
        if (!hasCustom) screen.bodyText(storedRows, "本次读取的自定义模式：0 项。");
    }

    private void choose(int token, long session, XiaomiProto.VibrationPatterns baseline, int id, int current) {
        int wanted = current == 0 ? 254 : 0;
        new MaterialAlertDialogBuilder(this).setTitle(category(id) + "振动")
                .setMessage(wanted == 0 ? "切换为默认振动？" : "切换为跳跃振动？")
                .setNegativeButton("取消", null).setPositiveButton("切换", (dialog, which) -> {
                    if (token != generation || session != BandLiveService.notificationSessionId()) return;
                    int pending = ++generation;
                    refresh.setEnabled(false);
                    clearSnapshot();
                    status.setText("正在保存并复核振动配置…");
                    BandLiveService.changeBandVibration(session, baseline, id, wanted)
                            .whenComplete((result, error) -> runOnUiThread(() -> {
                                if (pending != generation) return;
                                refresh.setEnabled(true);
                                if (error != null || session != BandLiveService.notificationSessionId()) {
                                    status.setText("请重新读取振动设置以确认。");
                                    return;
                                }
                                render(pending, session, result.patterns());
                                status.setText(result.matched() ? "已保存，手环回读一致。"
                                        : "请以手环回读为准，下方已显示当前振动配置。");
                            }));
                }).show();
    }

    private static String category(int id) {
        return switch (id) {
            case 1 -> "来电";
            case 2 -> "任务提醒";
            case 3 -> "闹钟";
            case 4 -> "应用通知";
            case 5 -> "久坐提醒";
            case 6 -> "短信";
            case 7 -> "目标达成";
            case 8 -> "日程提醒";
            default -> "类别 " + Integer.toUnsignedString(id);
        };
    }
}
