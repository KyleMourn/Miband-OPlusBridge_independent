// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.oplus;

import android.content.SharedPreferences;
import android.database.ContentObserver;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.materialswitch.MaterialSwitch;
import io.github.miam1ku.mibandoplusbridge.data.BandStateRepository;
import io.github.miam1ku.mibandoplusbridge.data.HealthRecord;
import io.github.miam1ku.mibandoplusbridge.data.HealthRecordStore;
import io.github.miam1ku.mibandoplusbridge.data.LocalPrefs;
import io.github.miam1ku.mibandoplusbridge.hook.OHealthSleepPlan;
import io.github.miam1ku.mibandoplusbridge.integration.DeviceCardProvider;
import io.github.miam1ku.mibandoplusbridge.protocol.BandMonitorReadback;
import io.github.miam1ku.mibandoplusbridge.protocol.BandHealthConfigCommand;
import io.github.miam1ku.mibandoplusbridge.service.BandLiveService;
import io.github.miam1ku.mibandoplusbridge.ui.BridgeScreen;
import io.github.miam1ku.mibandoplusbridge.ui.BandConnectionStatus;
import io.github.miam1ku.mibandoplusbridge.ui.BridgeScreen.Tone;
import java.text.DateFormat;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Health overview comparing the band's own measurements for the last week. */
public final class OplusHealthActivity extends AppCompatActivity {

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService reader = Executors.newSingleThreadExecutor();

    private BridgeScreen screen;
    private TextView summary;
    private TextView summaryHint;
    private TextView syncStatus;
    private HealthSnapshot observed;
    private boolean refreshQueued;
    private volatile int loadGeneration;
    private boolean observing;
    private final Runnable observedRefresh = () -> {
        refreshQueued = false;
        if (observing) refreshSync(false);
    };
    private final LocalDayChanges localDayChanges = new LocalDayChanges(() -> refreshSync(true));
    private final ContentObserver syncObserver = new ContentObserver(main) {
        @Override public void onChange(boolean selfChange) {
            if (observing && !refreshQueued) refreshQueued = main.postDelayed(observedRefresh, 400);
        }
    };
    private TextView heartNow;
    private TextView oxygenNow;
    private TextView sleepNow;
    private TextView stressNow;
    private OplusBarChart heartChart;
    private OplusBarChart sleepChart;
    private OplusBarChart stepChart;
    private SharedPreferences monitors;
    private TextView monitorStatus;
    private MaterialButton spo2ModeRow;
    private MaterialSwitch stressSwitch;
    private MaterialSwitch standingSwitch;
    private MaterialButton spo2AlarmRow;
    private MaterialButton standingWindowRow;
    private boolean suppressMonitor;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        screen = BridgeScreen.attach(this, "健康总览", true);

        screen.heading("今日");
        LinearLayout todayCard = screen.card();
        summary = screen.bodyText(todayCard, "正在读取…");
        summaryHint = screen.caption(todayCard, "");
        summaryHint.setVisibility(View.GONE);
        syncStatus = screen.caption(todayCard, "");
        syncStatus.setVisibility(View.GONE);
        screen.filled(todayCard, "立即同步", () -> {
            String accepted = BandLiveService.requestManualSync(this);
            boolean queued = "ACCEPTED".equals(accepted);
            syncStatus.setText(switch (accepted) {
                case "ACCEPTED" -> "同步请求已提交，等待手环同步。";
                case "NATIVE_OWNERSHIP_REQUIRED" -> "请先在「连接管理」中接管手环，再试一次。";
                case "DEVICE_NOT_REGISTERED" -> "请先在「概览 → 添加手环」登记手环。";
                default -> "请先打开「连接管理」，检查连接后再试。";
            });
            screen.setTone(syncStatus, queued ? Tone.ACTIVE : Tone.ATTENTION);
            syncStatus.setVisibility(View.VISIBLE);
        });

        monitors = getSharedPreferences("monitor-settings", MODE_PRIVATE);

        screen.heading("每日活动");
        LinearLayout stepCard = screen.card();
        stepChart = new OplusBarChart(this);
        stepCard.addView(stepChart, wrap());

        screen.heading("心率");
        LinearLayout heartCard = screen.card();
        heartNow = screen.title(heartCard, "—");
        heartChart = new OplusBarChart(this);
        heartCard.addView(heartChart, wrap());
        screen.navRow(heartCard, "心率详情",
                () -> startActivity(new android.content.Intent(this, OplusMetricActivity.class)
                        .putExtra(OplusMetricActivity.EXTRA_KIND, "heart_rate")));

        screen.heading("血氧");
        LinearLayout oxygenCard = screen.card();
        oxygenNow = screen.title(oxygenCard, "—");
        screen.navRow(oxygenCard, "血氧详情",
                () -> startActivity(new android.content.Intent(this, OplusMetricActivity.class)
                        .putExtra(OplusMetricActivity.EXTRA_KIND, "spo2")));

        screen.heading("睡眠");
        LinearLayout sleepCard = screen.card();
        sleepNow = screen.bodyText(sleepCard, "正在读取…");
        sleepChart = new OplusBarChart(this);
        sleepCard.addView(sleepChart, wrap());
        screen.navRow(sleepCard, "查看睡眠详情",
                () -> startActivity(new android.content.Intent(this, OplusSleepActivity.class)));

        screen.heading("压力");
        LinearLayout stressCard = screen.card();
        stressNow = screen.bodyText(stressCard, "正在读取…");
        screen.navRow(stressCard, "压力详情",
                () -> startActivity(new android.content.Intent(this, OplusMetricActivity.class)
                        .putExtra(OplusMetricActivity.EXTRA_KIND, "stress")));

        buildActivityGoals();
        buildMonitor();
    }

    private MaterialButton goalRead, goalChange;
    private TextView goalResult;
    private TextView goalReminderResult;
    private MaterialButton goalReminderChange;
    private Boolean goalReminder;
    private long reminderSession;
    private int reminderGeneration;
    private nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.GoalsConfig goalSnapshot;
    private long goalSession;
    private boolean goalsBusy;

    private void buildActivityGoals() {
        screen.heading("活动目标");
        var card = screen.card();
        goalResult = screen.bodyText(card, "读取手环选用和支持的目标类型。");
        goalRead = screen.outlined(card, "读取活动目标", this::readActivityGoals);
        goalChange = screen.outlined(card, "切换时长目标", this::chooseActivityGoal);
        goalChange.setEnabled(false);
        goalReminderResult = screen.caption(card, "达标提醒：等待读取");
        goalReminderChange = screen.outlined(card, "切换达标提醒", this::chooseGoalReminder);
        goalReminderChange.setEnabled(false);
        screen.caption(card, "切换活动或站立时长类型。目标数值可在手环上查看。");
    }

    private void readActivityGoals() {
        if (goalsBusy) return;
        long session = BandLiveService.notificationSessionId();
        goalSnapshot = null;
        goalChange.setEnabled(false);
        int token = ++reminderGeneration;
        goalReminder = null;
        goalReminderChange.setEnabled(false);
        goalReminderResult.setText("达标提醒：等待读取");
        if (session == 0) { goalResult.setText("请连接手环后重新读取。"); return; }
        beginGoalOperation("正在读取活动目标…");
        BandLiveService.readActivityGoals(session).whenComplete((goals, error) -> runOnUiThread(() ->
                showActivityGoals(session, error == null ? goals : null, "")));
        BandLiveService.readGoalReminder(session).whenComplete((enabled, error) -> runOnUiThread(() -> {
            if (token != reminderGeneration) return;
            showGoalReminder(session, error == null ? enabled : null, "");
        }));
    }

    private void showGoalReminder(long session, Boolean value, String note) {
        if (isFinishing() || isDestroyed()) return;
        goalReminder = session == BandLiveService.notificationSessionId() ? value : null;
        reminderSession = session;
        goalReminderResult.setText(goalReminder == null ? "达标提醒：请重新读取"
                : (goalReminder ? "达标提醒：已开启" : "达标提醒：已关闭") + note);
        updateGoalReminderButton();
    }

    private void updateGoalReminderButton() {
        goalReminderChange.setEnabled(!goalsBusy && goalReminder != null
                && "miwear.watch.o66tc".equals(LocalPrefs.open(this, "band-state").getString("modelId", "")));
    }

    private void chooseGoalReminder() {
        var baseline = goalReminder;
        long session = reminderSession;
        int token = reminderGeneration;
        if (baseline == null || goalsBusy || session != BandLiveService.notificationSessionId()) return;
        new MaterialAlertDialogBuilder(this).setTitle("切换达标提醒")
                .setMessage(baseline ? "关闭手环达标提醒？" : "开启手环达标提醒？")
                .setNegativeButton("取消", null).setPositiveButton("切换", (dialog, which) -> {
                    if (goalsBusy || token != reminderGeneration || session != BandLiveService.notificationSessionId()) return;
                    goalsBusy = true;
                    boolean durationEditable = goalChange.isEnabled();
                    goalRead.setEnabled(false);
                    goalChange.setEnabled(false);
                    goalReminderChange.setEnabled(false);
                    goalReminderResult.setText("正在保存并复核达标提醒…");
                    BandLiveService.changeGoalReminder(session, baseline).whenComplete((actual, error) -> runOnUiThread(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        goalsBusy = false;
                        goalRead.setEnabled(true);
                        goalChange.setEnabled(durationEditable && session == BandLiveService.notificationSessionId());
                        showGoalReminder(session, error == null ? actual : null,
                                actual != null && !actual.equals(baseline) ? " · 手环回读一致" : " · 请核对回读状态");
                    }));
                }).show();
    }

    private void beginGoalOperation(String message) {
        goalsBusy = true;
        goalRead.setEnabled(false);
        goalChange.setEnabled(false);
        goalReminderChange.setEnabled(false);
        goalResult.setText(message);
    }

    private void showActivityGoals(long session, nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.GoalsConfig goals, String note) {
        if (isFinishing() || isDestroyed()) return;
        goalsBusy = false;
        goalRead.setEnabled(true);
        updateGoalReminderButton();
        if (goals == null || session != BandLiveService.notificationSessionId()) {
            goalSnapshot = null;
            goalResult.setText("请重新读取手环当前的活动目标。");
            return;
        }
        goalSession = session;
        goalSnapshot = goals;
        goalChange.setEnabled("miwear.watch.o66tc".equals(LocalPrefs.open(this, "band-state").getString("modelId", ""))
                && BandHealthConfigCommand.alternateDurationGoal(goals).isPresent());
        goalResult.setText("当前类型：" + describeGoals(goals.getCurrentGoalsList())
                + "\n支持类型：" + describeGoals(goals.getSupportedGoalsList()) + note);
    }

    private void chooseActivityGoal() {
        var baseline = goalSnapshot;
        long session = goalSession;
        if (goalsBusy || baseline == null || session != BandLiveService.notificationSessionId()) return;
        var alternate = BandHealthConfigCommand.alternateDurationGoal(baseline);
        if (alternate.isEmpty()) return;
        int wanted = alternate.getAsInt();
        var expected = BandHealthConfigCommand.activityDurationGoal(baseline, wanted).getHealth().getGoalsConfig();
        new MaterialAlertDialogBuilder(this).setTitle("切换时长目标")
                .setMessage(wanted == 4 ? "切换为站立时长？" : "切换为活动时长？")
                .setNegativeButton("取消", null).setPositiveButton("切换", (dialog, which) -> {
                    if (goalsBusy || baseline != goalSnapshot || session != BandLiveService.notificationSessionId()) return;
                    beginGoalOperation("正在保存并复核活动目标…");
                    BandLiveService.changeActivityDurationGoal(session, baseline, wanted)
                            .whenComplete((actual, error) -> runOnUiThread(() -> showActivityGoals(session,
                                    error == null ? actual : null, expected.equals(actual)
                                            ? "\n已保存，手环回读一致。" : "\n请核对手环回读的实际目标。")));
                }).show();
    }

    private static String describeGoals(List<nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.Goal> goals) {
        var types = new java.util.LinkedHashSet<String>();
        for (var goal : goals) {
            if (!goal.hasId()) continue;
            types.add(switch (goal.getId()) {
                case 3 -> "活动时长";
                case 4 -> "站立时长";
                default -> "类型 " + Integer.toUnsignedString(goal.getId());
            });
        }
        return types.isEmpty() ? "—" : String.join("、", types);
    }

    private LinearLayout.LayoutParams wrap() {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        int margin = BridgeScreen.dp(this, 8);
        params.topMargin = margin;
        return params;
    }

    private void buildMonitor() {
        screen.heading("监测开关");
        LinearLayout card = screen.card();
        spo2ModeRow = screen.navRow(card, "血氧监测模式", this::pickSpo2Mode);
        stressSwitch = screen.switchRow(card, "全天压力", "打开后手环会在全天定时测量压力。");
        stressSwitch.setChecked(monitors.getBoolean("stressAllDay", false));
        stressSwitch.setOnCheckedChangeListener((view, checked) -> {
            if (!suppressMonitor) applyStress(checked);
        });
        standingSwitch = screen.switchRow(card, "久坐提醒", "打开后手环在所选时段内提醒起身。");
        standingSwitch.setChecked(monitors.getBoolean("standingReminder", false));
        standingSwitch.setOnCheckedChangeListener((view, checked) -> {
            if (!suppressMonitor) applyStanding(checked);
        });
        spo2AlarmRow = screen.navRow(card, "低血氧告警", this::pickSpo2Alarm);
        standingWindowRow = screen.navRow(card, standingWindowLabel(), this::pickStandingWindow);
        monitorStatus = screen.caption(card, "血氧模式来自手环。其余开关显示本地记录，改动经手环回读确认。");
        monitorRead = screen.outlined(card, "读取手环监测状态", this::readMonitorStates);
        monitorReadback = screen.caption(card, "点「读取手环监测状态」查看当前配置。");
    }

    private MaterialButton monitorRead;
    private TextView monitorReadback;

    private void readMonitorStates() {
        long session = BandLiveService.notificationSessionId();
        if (session == 0) {
            monitorReadback.setText("请连接手环后重新读取。");
            return;
        }
        setMonitorControlsEnabled(false);
        monitorReadback.setText("正在读取手环监测状态…");
        var queries = java.util.Arrays.stream(BandMonitorReadback.values()).map(monitor ->
                BandLiveService.readBandMonitor(session, monitor)
                        .handle((value, error) -> monitor.label + "：" + (error == null ? value : "待确认"))
                        .toCompletableFuture()).toList();
        java.util.concurrent.CompletableFuture.allOf(queries.toArray(new java.util.concurrent.CompletableFuture<?>[0]))
                .whenComplete((ignored, error) -> runOnUiThread(() -> {
                    if (isDestroyed() || isFinishing()) return;
                    setMonitorControlsEnabled(true);
                    monitorReadback.setText(session == BandLiveService.notificationSessionId()
                            ? String.join(" · ", queries.stream().map(java.util.concurrent.CompletableFuture::join).toList())
                            : "连接已变化，请重新读取。");
                }));
    }

    private void pickSpo2Mode() {
        long session = BandLiveService.notificationSessionId();
        if (session == 0) { status("请连接手环后再选择血氧监测模式。"); return; }
        setMonitorControlsEnabled(false);
        status("正在读取血氧监测模式…");
        BandLiveService.readSpo2Settings(session).whenComplete((config, error) -> main.post(() -> {
            if (isDestroyed() || isFinishing()) return;
            setMonitorControlsEnabled(true);
            if (error != null || session != BandLiveService.notificationSessionId()) {
                spo2ModeRow.setText("血氧监测模式");
                status("请检查手环连接后重新读取血氧监测模式。");
                return;
            }
            var current = config.getMode();
            showSpo2Mode(current);
            showSpo2Alarm(config.getAlarmLow());
            status("已读取手环血氧监测模式。");
            var modes = BandMonitorReadback.spo2Choices(config);
            var labels = modes.stream().map(BandMonitorReadback::spo2ModeLabel).toArray(String[]::new);
            int[] selection = {modes.indexOf(current)};
            new MaterialAlertDialogBuilder(this).setTitle("血氧监测模式")
                    .setSingleChoiceItems(labels, selection[0], (dialog, which) -> selection[0] = which)
                    .setNegativeButton("取消", null)
                    .setPositiveButton("保存", (dialog, which) -> {
                        if (session != BandLiveService.notificationSessionId()) {
                            spo2ModeRow.setText("血氧监测模式");
                            status("连接已变化，请重新读取血氧监测模式。");
                            return;
                        }
                        if (selection[0] < 0) return;
                        var wanted = modes.get(selection[0]);
                        if (wanted == current) return;
                        changeMonitor(BandMonitorReadback.SPO2, before -> {
                            if (before.getSpo2().getMode() != current
                                    || !BandMonitorReadback.spo2Choices(before.getSpo2()).contains(wanted)) {
                                throw new IllegalStateException("SPO2_MODE_BASELINE_CHANGED");
                            }
                            return BandMonitorReadback.withSpo2Mode(before, wanted);
                        }, () -> showSpo2Mode(wanted), () -> spo2ModeRow.setText("血氧监测模式"));
                    }).show();
        }));
    }

    private void showSpo2Mode(nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.Spo2Mode mode) {
        spo2ModeRow.setText("血氧监测模式 · " + BandMonitorReadback.spo2ModeLabel(mode));
    }

    private void showSpo2Alarm(nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.Spo2AlarmLow alarm) {
        spo2AlarmRow.setText(!alarm.hasAlarmLowEnabled() ? "低血氧告警 · 等待手环报告"
                : !alarm.getAlarmLowEnabled() ? "低血氧告警 · 关闭"
                : alarm.hasAlarmLowThreshold() ? "低血氧告警 · 低于 " + alarm.getAlarmLowThreshold() + "% 提醒"
                : "低血氧告警 · 开启");
    }

    private String standingWindowLabel() {
        return "久坐提醒时段 · " + clock(monitors.getInt("standingStartHour", 9),
                monitors.getInt("standingStartMinute", 0))
                + "–" + clock(monitors.getInt("standingEndHour", 21),
                monitors.getInt("standingEndMinute", 0));
    }

    private static String clock(int hour, int minute) {
        return String.format(java.util.Locale.US, "%02d:%02d", hour, minute);
    }

    /** The band ships 90/85/80; 95 is added because the band's own UI lets you pick it on newer builds. */
    private void pickSpo2Alarm() {
        long session = BandLiveService.notificationSessionId();
        if (session == 0) { status("请连接手环后再设置低血氧告警。"); return; }
        setMonitorControlsEnabled(false);
        status("正在读取低血氧告警…");
        BandLiveService.readSpo2Settings(session).whenComplete((config, error) -> main.post(() -> {
            if (isDestroyed() || isFinishing()) return;
            setMonitorControlsEnabled(true);
            if (error != null || session != BandLiveService.notificationSessionId()) {
                spo2AlarmRow.setText("低血氧告警");
                status("请检查手环连接后重新读取低血氧告警。");
                return;
            }
            var alarm = config.getAlarmLow();
            showSpo2Mode(config.getMode());
            showSpo2Alarm(alarm);
            if (!alarm.hasAlarmLowEnabled()) { status("请在手环上查看低血氧告警设置。"); return; }
            status("已读取手环低血氧告警。");
            int current = alarm.getAlarmLowEnabled() ? alarm.getAlarmLowThreshold() : 0;
            int[] options = {0, 95, 90, 85, 80};
            int[] selection = {-1};
            String[] labels = new String[options.length];
            for (int i = 0; i < options.length; i++) {
                labels[i] = options[i] == 0 ? "关闭" : "低于 " + options[i] + "% 提醒";
                if (options[i] == current && (current != 0 || !alarm.getAlarmLowEnabled())) selection[0] = i;
            }
            new MaterialAlertDialogBuilder(this).setTitle("低血氧告警")
                    .setSingleChoiceItems(labels, selection[0], (dialog, which) -> selection[0] = which)
                    .setNegativeButton("取消", null)
                    .setPositiveButton("保存", (dialog, which) -> {
                        if (selection[0] < 0 || session != BandLiveService.notificationSessionId()) return;
                        int wanted = options[selection[0]];
                        if (wanted == current && (current != 0 || !alarm.getAlarmLowEnabled())) return;
                        var expected = BandMonitorReadback.withSpo2Alarm(
                                nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.Health.newBuilder().setSpo2(config).build(), wanted);
                        changeMonitor(BandMonitorReadback.SPO2, before -> {
                            if (!before.getSpo2().getAlarmLow().equals(alarm)) {
                                throw new IllegalStateException("SPO2_ALARM_BASELINE_CHANGED");
                            }
                            return BandMonitorReadback.withSpo2Alarm(before, wanted);
                        }, () -> showSpo2Alarm(expected.getSpo2().getAlarmLow()), () -> spo2AlarmRow.setText("低血氧告警"));
                    }).show();
        }));
    }

    /** Presets instead of a time wheel: the band only needs hour granularity, and a list keeps
     *  the dialog consistent with the blood-oxygen threshold picker. */
    private void pickStandingWindow() {
        int[][] presets = {{9, 0, 21, 0}, {8, 0, 20, 0}, {10, 0, 22, 0}, {7, 0, 19, 0}};
        String[] labels = new String[presets.length];
        int currentStartHour = monitors.getInt("standingStartHour", 9);
        int currentStartMinute = monitors.getInt("standingStartMinute", 0);
        int currentEndHour = monitors.getInt("standingEndHour", 21);
        int currentEndMinute = monitors.getInt("standingEndMinute", 0);
        for (int i = 0; i < presets.length; i++) {
            labels[i] = clock(presets[i][0], presets[i][1]) + "–" + clock(presets[i][2], presets[i][3]);
            if (presets[i][0] == currentStartHour && presets[i][1] == currentStartMinute
                    && presets[i][2] == currentEndHour && presets[i][3] == currentEndMinute) {
                labels[i] = labels[i] + "（当前）";
            }
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle("久坐提醒时段")
                .setItems(labels, (dialog, which) -> {
                    int[] picked = presets[which];
                    changeMonitor(BandMonitorReadback.STANDING,
                            before -> BandMonitorReadback.withStandingWindow(before, picked[0], picked[1], picked[2], picked[3]),
                            () -> {
                                monitors.edit()
                                        .putInt("standingStartHour", picked[0]).putInt("standingStartMinute", picked[1])
                                        .putInt("standingEndHour", picked[2]).putInt("standingEndMinute", picked[3]).apply();
                                standingWindowRow.setText(standingWindowLabel());
                            }, () -> {});
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void applyStress(boolean on) {
        changeToggle(BandMonitorReadback.STRESS, stressSwitch, on, "stressAllDay");
    }

    private void applyStanding(boolean on) {
        changeToggle(BandMonitorReadback.STANDING, standingSwitch, on, "standingReminder");
    }

    private void changeToggle(BandMonitorReadback monitor, MaterialSwitch toggle, boolean on, String key) {
        changeMonitor(monitor, before -> monitor.withEnabled(before, on),
                () -> monitors.edit().putBoolean(key, on).apply(), () -> {
                    suppressMonitor = true;
                    toggle.setChecked(!on);
                    suppressMonitor = false;
                });
    }

    private void changeMonitor(BandMonitorReadback monitor,
            java.util.function.UnaryOperator<nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.Health> edit,
            Runnable saved, Runnable unconfirmed) {
        long session = BandLiveService.notificationSessionId();
        setMonitorControlsEnabled(false);
        monitorReadback.setText("请重新读取手环状态。");
        status("正在保存并核对「" + monitor.label + "」…");
        BandLiveService.changeBandMonitor(session, monitor, edit).whenComplete((ignored, error) -> main.post(() -> {
            if (isDestroyed() || isFinishing()) return;
            setMonitorControlsEnabled(true);
            if (error != null || session != BandLiveService.notificationSessionId()) {
                unconfirmed.run();
                status("请重新读取「" + monitor.label + "」的手环设置以确认结果。");
                return;
            }
            saved.run();
            status("已保存「" + monitor.label + "」，手环回读一致。");
        }));
    }

    private void setMonitorControlsEnabled(boolean enabled) {
        monitorRead.setEnabled(enabled);
        spo2ModeRow.setEnabled(enabled);
        stressSwitch.setEnabled(enabled);
        standingSwitch.setEnabled(enabled);
        spo2AlarmRow.setEnabled(enabled);
        standingWindowRow.setEnabled(enabled);
    }

    private void status(String text) {
        if (monitorStatus == null) return;
        monitorStatus.setText(text);
        screen.setTone(monitorStatus, Tone.ACTIVE);
    }

    @Override protected void onStart() {
        super.onStart();
        observing = true;
        localDayChanges.register(this);
        getContentResolver().registerContentObserver(DeviceCardProvider.URI, false, syncObserver);
        refreshSync(true);
    }

    @Override protected void onStop() {
        observing = false;
        main.removeCallbacks(observedRefresh);
        refreshQueued = false;
        loadGeneration++;
        unregisterReceiver(localDayChanges);
        getContentResolver().unregisterContentObserver(syncObserver);
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        reader.shutdownNow();
        super.onDestroy();
    }

    private void refreshSync(boolean force) {
        LocalPrefs state = LocalPrefs.open(this, "band-state");
        var current = new HealthSnapshot(state.getString("deviceId", ""), state.getLong("lastSyncAtMs", 0),
                state.getLong("stepsToday", -1), state.getLong("stepsAtMs", 0),
                state.getInt("heartRate", 0), state.getLong("heartRateAtMs", 0));
        if (!force && current.equals(observed)) {
            updateSyncAgeHint(current.lastSync());
            return;
        }
        if (current.syncChangedSince(observed)) syncStatus.setVisibility(View.GONE);
        observed = current;
        load(current, ++loadGeneration);
    }

    record HealthSnapshot(String device, long lastSync, long steps, long stepsAt, int heart, long heartAt) {
        boolean syncChangedSince(HealthSnapshot previous) {
            return previous == null || !device.equals(previous.device) || lastSync != previous.lastSync;
        }
    }

    private void load(HealthSnapshot snapshot, int generation) {
        String device = snapshot.device();
        if (device == null || device.isBlank()) {
            summary.setText("请先在桥接设置导入已绑定的手环。");
            summaryHint.setVisibility(View.GONE);
            screen.setTone(summary, Tone.NEUTRAL);
            heartNow.setText("—");
            oxygenNow.setText("—");
            sleepNow.setText("等待手环数据。");
            stressNow.setText("等待手环数据。");
            return;
        }
        reader.execute(() -> {
            if (generation != loadGeneration) return;
            ZoneId zone = ZoneId.systemDefault();
            long now = System.currentTimeMillis();
            HealthOverviewWeek week = new HealthOverviewWeek(now, zone);
            var firstSleepDay = SleepOverview.firstDay(now, zone);
            long sleepStart = firstSleepDay.minusDays(2).atStartOfDay(zone).toInstant().toEpochMilli();
            long start = week.boundary(0);
            long end = week.boundary(7);
            List<HealthRecord> heart = List.of();
            List<HealthRecord> oxygen = List.of();
            List<HealthRecord> stress = List.of();
            List<HealthRecord> sleep = new ArrayList<>();
            List<HealthRecord> steps = List.of();
            List<HealthRecord> minutes = new ArrayList<>();
            String failure = "";
            boolean guest = false;
            try (HealthRecordStore store = new HealthRecordStore(this)) {
                String accountState = store.accountState();
                guest = !"ACCOUNT_CONFIRMED".equals(accountState);
                heart = store.storedRecords(device, "heart_rate", start, end);
                oxygen = store.storedRecords(device, "spo2", start, end);
                stress = store.storedRecords(device, "stress", start, end);
                sleep.addAll(store.storedRecords(device, "sleep_interval", sleepStart, now));
                sleep.addAll(store.storedRecords(device, "sleep_stage", sleepStart, now));
                steps = store.storedRecords(device, "steps_day", start, end);
                // The store limits each query; one minute stream per day fits within that limit.
                for (int day = 0; day < 7; day++) {
                    if (generation != loadGeneration) return;
                    for (HealthRecord item : store.storedRecords(device, "steps_interval",
                            week.boundary(day), week.boundary(day + 1))) {
                        if (week.index(item.startMs) == day) minutes.add(item);
                    }
                }
            } catch (Exception unavailable) {
                String code = unavailable.getMessage();
                failure = "ACCOUNT_CONFIRMATION_REQUIRED".equals(code) || guest
                        ? "本地健康存储正在等待初始化。请重开桥接后再同步。"
                        : "读取本地健康记录遇到问题：" + (code == null ? unavailable.getClass().getSimpleName() : code);
            }
            List<OHealthSleepPlan.Day> nights = List.of();
            if (!sleep.isEmpty()) {
                try {
                    nights = SleepOverview.week(OHealthSleepPlan.nights(sleep, zone), firstSleepDay);
                } catch (RuntimeException ignored) {
                    // Night reconstruction is best effort.
                }
            }
            long stepsToday = BandStateRepository.stepsForLocalDay(snapshot.steps(), snapshot.stepsAt(), now, zone);
            String notice = failure;
            List<HealthRecord> heartData = heart;
            List<HealthRecord> oxygenData = oxygen;
            List<HealthRecord> stressData = stress;
            List<HealthRecord> stepData = steps;
            List<HealthRecord> minuteData = minutes;
            List<OHealthSleepPlan.Day> nightData = nights;
            main.post(() -> {
                if (generation == loadGeneration) {
                    render(heartData, oxygenData, stressData, stepData, minuteData, nightData,
                            stepsToday, snapshot.lastSync(), notice, week, snapshot.heart(), snapshot.heartAt(), now, firstSleepDay);
                }
            });
        });
    }

    private void render(List<HealthRecord> heart, List<HealthRecord> oxygen, List<HealthRecord> stress,
            List<HealthRecord> steps, List<HealthRecord> minutes, List<OHealthSleepPlan.Day> nights,
            long stepsToday, long lastSync, String notice, HealthOverviewWeek week,
            int liveHeart, long liveHeartAt, long now, java.time.LocalDate firstSleepDay) {
        if (isFinishing() || isDestroyed()) return;
        String synced = lastSync > 0
                ? "同步于 " + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(new Date(lastSync))
                : "等待首次同步";
        var stepsTrend = week.steps(minutes, steps, stepsToday);
        String todaySteps = stepsTrend.valueLabels().get(6);
        int calories = 0;
        for (HealthRecord record : steps) {
            if (week.index(record.startMs) == 6
                    && record.calories != null && record.calories > calories) {
                calories = record.calories;
            }
        }
        summary.setText(("—".equals(todaySteps) ? "等待今日步数" : "今日 " + todaySteps + " 步")
                + (calories > 0 ? " · 消耗 " + calories + " 千卡" : "") + " · " + synced
                + (notice.isEmpty() ? "" : "\n" + notice));
        screen.setTone(summary, notice.isEmpty() ? Tone.NEUTRAL : Tone.ATTENTION);
        updateSyncAgeHint(lastSync);

        HealthRecord latestHeart = latest(heart);
        if (preferLiveHeart(liveHeart, liveHeartAt, now, latestHeart)) {
            heartNow.setText(liveHeart + " 次/分 · " + time(liveHeartAt) + "（本机实时）");
        } else {
            heartNow.setText(latestHeart == null ? "手环还没上报心率。戴上后它会按自己的节奏测量。"
                    : Math.round(latestHeart.value.floatValue()) + " 次/分 · " + time(latestHeart.startMs));
        }
        var heartTrend = week.peaks(heart);
        heartChart.setVisibility(heartTrend.hasData() ? View.VISIBLE : View.GONE);
        heartChart.setData(heartTrend.values(), week.labels(), "等待心率记录同步", heartTrend.valueLabels());

        HealthRecord latestOxygen = latest(oxygen);
        oxygenNow.setText(latestOxygen == null ? "等待血氧记录同步"
                : Math.round(latestOxygen.value.floatValue()) + "% · " + time(latestOxygen.startMs));

        HealthRecord latestStress = latest(stress);
        boolean stressOn = getSharedPreferences("monitor-settings", MODE_PRIVATE)
                .getBoolean("stressAllDay", false);
        if (latestStress != null) {
            stressNow.setText("压力值 " + Math.round(latestStress.value.floatValue())
                    + " · " + time(latestStress.startMs));
        } else if (stressOn) {
            stressNow.setText("已打开全天压力。手环隔一段时间才测一次，第一条数据通常要等半小时以上。");
        } else {
            stressNow.setText("还没打开全天压力。打开上面的开关，手环才会在后台测压力。");
        }

        var latestDay = nights.isEmpty() ? null : nights.get(nights.size() - 1);
        var night = latestDay == null ? null : SleepOverview.preferred(latestDay);
        if (night == null) {
            sleepNow.setText("戴着手环睡一晚，次日同步睡眠记录。");
        } else {
            sleepNow.setText((latestDay.mainSession() == null ? "最近一段 " : "最近一夜 ")
                    + hours(night.sleepMinutes()) + (SleepOverview.hasStages(night)
                    ? " · 深睡 " + hours(night.deepMinutes()) + " · 浅睡 " + hours(night.lightMinutes())
                            + (SleepOverview.includesUnstaged(night) ? " · 部分时段缺少分期" : "")
                    : " · 暂无分期数据"));
        }
        var sleepTrend = SleepOverview.trend(nights, firstSleepDay);
        sleepChart.setVisibility(nights.isEmpty() ? View.GONE : View.VISIBLE);
        sleepChart.setData(sleepTrend.values(), sleepTrend.dates(), "等待睡眠记录同步", sleepTrend.durations());

        stepChart.setVisibility(stepsTrend.hasData() ? View.VISIBLE : View.GONE);
        stepChart.setData(stepsTrend.values(), week.labels(), "等待每日步数同步", stepsTrend.valueLabels());
    }

    static boolean preferLiveHeart(int value, long atMs, long nowMs, HealthRecord latestStored) {
        return value > 0 && atMs > 0 && atMs <= nowMs
                && (latestStored == null || atMs > latestStored.startMs);
    }

    private void updateSyncAgeHint(long lastSync) {
        if (!olderSync(lastSync, System.currentTimeMillis())) {
            summaryHint.setVisibility(View.GONE);
            return;
        }
        var state = LocalPrefs.open(this, "band-state");
        var connection = BandConnectionStatus.read(this, state.getBoolean("registered", false),
                state.getBoolean("connected", false));
        summaryHint.setText(syncAgeHint(connection));
        summaryHint.setVisibility(View.VISIBLE);
        screen.setTone(summaryHint, connection == BandConnectionStatus.CONNECTED ? Tone.NEUTRAL : Tone.ATTENTION);
    }

    static boolean olderSync(long lastSync, long now) {
        return lastSync > 0 && now > lastSync && now - lastSync > 30L * 60_000L;
    }

    static String syncAgeHint(BandConnectionStatus connection) {
        return switch (connection) {
            case CONNECTED -> "当前已连接，页面显示上次同步的记录。需要更新时可点「立即同步」。";
            case TAKEOVER -> "当前显示上次同步的记录。可在「桥接设置」接管手环后同步。";
            case WAITING -> "当前显示上次同步的记录。可在「桥接设置」查看连接状态。";
            case SETUP -> "当前显示上次同步的记录。请先在「桥接设置」添加手环。";
        };
    }

    private static HealthRecord latest(List<HealthRecord> records) {
        HealthRecord best = null;
        for (HealthRecord record : records) {
            if (best == null || record.startMs > best.startMs) best = record;
        }
        return best;
    }

    private static String time(long at) {
        return DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(new Date(at));
    }

    private static String hours(long minutes) {
        return (minutes / 60) + " 小时 " + (minutes % 60) + " 分";
    }
}
