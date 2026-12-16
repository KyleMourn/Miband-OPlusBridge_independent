// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.oplus;

import android.content.Context;
import android.content.Intent;
import android.database.ContentObserver;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import io.github.miam1ku.mibandoplusbridge.data.HealthRecord;
import io.github.miam1ku.mibandoplusbridge.data.HealthRecordStore;
import io.github.miam1ku.mibandoplusbridge.data.LocalPrefs;
import io.github.miam1ku.mibandoplusbridge.integration.DeviceCardProvider;
import io.github.miam1ku.mibandoplusbridge.protocol.BandHealthConfigCommand;
import io.github.miam1ku.mibandoplusbridge.protocol.BandHealthConfigCommand.HeartRateAlert;
import io.github.miam1ku.mibandoplusbridge.service.BandLiveService;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto;
import io.github.miam1ku.mibandoplusbridge.ui.BridgeScreen;
import io.github.miam1ku.mibandoplusbridge.ui.BridgeScreen.Tone;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** One metric's day curve, today's numbers, and the last seven days. */
public final class OplusMetricActivity extends AppCompatActivity {

    public static final String EXTRA_KIND = "kind";

    /** Intent for one metric page; kind is heart_rate, spo2 or stress. */
    public static Intent intent(Context context, String kind) {
        return new Intent(context, OplusMetricActivity.class).putExtra(EXTRA_KIND, kind);
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService reader = Executors.newSingleThreadExecutor();
    private volatile int loadGeneration;
    private boolean observing;
    private RecordsKey observed;
    private final LocalDayChanges localDayChanges = new LocalDayChanges(() -> refreshRecords(true));
    private final ContentObserver recordsObserver = new ContentObserver(main) {
        @Override public void onChange(boolean selfChange) {
            if (observing) refreshRecords(false);
        }
    };

    private BridgeScreen screen;
    private TextView summary;
    private TextView detail;
    private TextView readNotice;
    private OplusLineChart chart;
    private OplusBarChart weekChart;
    private TextView weekEmpty;
    private String kind;
    private String title;
    private String unit;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        kind = getIntent().getStringExtra(EXTRA_KIND);
        if (kind == null) kind = "heart_rate";
        switch (kind) {
            case "spo2" -> {
                title = "血氧";
                unit = "%";
            }
            case "stress" -> {
                title = "压力";
                unit = "分";
            }
            default -> {
                kind = "heart_rate";
                title = "心率";
                unit = "次/分";
            }
        }
        screen = BridgeScreen.attach(this, title, true);

        screen.heading("今日");
        LinearLayout card = screen.card();
        summary = screen.title(card, "正在读取…");
        detail = screen.bodyText(card, "");
        readNotice = screen.caption(card, "");
        readNotice.setVisibility(View.GONE);
        chart = new OplusLineChart(this);
        chart.setAccent(Color.parseColor(accent()));
        chart.setEmptyText("等待今日" + title + "记录同步");
        card.addView(chart, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, BridgeScreen.dp(this, 152)));

        screen.heading("近 7 日均值");
        LinearLayout weekCard = screen.card();
        weekChart = new OplusBarChart(this);
        weekCard.addView(weekChart, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        weekEmpty = screen.caption(weekCard, "等待近 7 日" + title + "记录同步。");
        weekEmpty.setVisibility(View.GONE);

        if ("heart_rate".equals(kind)) {
            screen.heading("监测设置");
            var settings = screen.card();
            var config = screen.bodyText(settings, "读取手环当前的监测频率与告警设置。");
            screen.outlined(settings, "读取手环设置", () -> readHeartRate(config));
            editInterval = screen.outlined(settings, "切换监测频率", () -> chooseInterval(config));
            editHighAlert = screen.outlined(settings, "设置高心率告警", () -> chooseAlert(config, HeartRateAlert.HIGH));
            editLowAlert = screen.outlined(settings, "设置低心率告警", () -> chooseAlert(config, HeartRateAlert.LOW));
            disableHeartRateEdits();
            screen.caption(settings, "小米手环 10 陶瓷版支持切换监测频率，并分别设置告警开关和阈值。");
        }

    }

    @Override protected void onStart() {
        super.onStart();
        localDayChanges.register(this);
        observing = true;
        getContentResolver().registerContentObserver(DeviceCardProvider.URI, false, recordsObserver);
        refreshRecords(true);
    }

    @Override protected void onStop() {
        observing = false;
        loadGeneration++;
        getContentResolver().unregisterContentObserver(recordsObserver);
        unregisterReceiver(localDayChanges);
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        reader.shutdownNow();
        super.onDestroy();
    }


    private boolean readingHeartRate;
    private com.google.android.material.button.MaterialButton editInterval;
    private com.google.android.material.button.MaterialButton editHighAlert;
    private com.google.android.material.button.MaterialButton editLowAlert;
    private XiaomiProto.HeartRate heartBaseline;
    private long heartSession;

    private void readHeartRate(TextView config) {
        if (readingHeartRate) return;
        long session = io.github.miam1ku.mibandoplusbridge.service.BandLiveService.notificationSessionId();
        if (session == 0) { config.setText("请连接手环后重新读取。"); return; }
        readingHeartRate = true;
        disableHeartRateEdits();
        heartBaseline = null;
        config.setText("正在读取心率监测设置…");
        io.github.miam1ku.mibandoplusbridge.service.BandLiveService.readHeartRateConfig(session)
                .whenComplete((hr, error) -> runOnUiThread(() -> {
                    readingHeartRate = false;
                    if (isFinishing() || isDestroyed()) return;
                    if (error != null || session != io.github.miam1ku.mibandoplusbridge.service.BandLiveService.notificationSessionId()) {
                        config.setText("请检查连接后重新读取，或在手环上查看设置。");
                        return;
                    }
                    showHeartRate(config, session, hr, "");
                }));
    }

    private void showHeartRate(TextView config, long session, XiaomiProto.HeartRate hr, String result) {
        heartBaseline = hr;
        heartSession = session;
        boolean supported = "miwear.watch.o66tc".equals(LocalPrefs.open(this, "band-state").getString("modelId", ""));
        editInterval.setEnabled(supported && BandHealthConfigCommand.canChangeHeartRateInterval(hr));
        editHighAlert.setEnabled(supported && BandHealthConfigCommand.canToggleHeartRateAlert(hr, HeartRateAlert.HIGH));
        editLowAlert.setEnabled(supported && BandHealthConfigCommand.canToggleHeartRateAlert(hr, HeartRateAlert.LOW));
        String frequency = !hr.hasDisabled() ? "开关待确认" : hr.getDisabled() ? "已关闭"
                : !hr.hasInterval() ? "待确认" : hr.getInterval() == 0 ? "智能"
                : Integer.toUnsignedString(hr.getInterval()) + " 分钟";
        var low = hr.getHeartRateAlarmLow();
        config.setText("监测频率：" + frequency
                + "\n高心率告警：" + alarm(hr.hasAlarmHighEnabled(), hr.getAlarmHighEnabled(),
                        hr.hasAlarmHighThreshold(), hr.getAlarmHighThreshold())
                + "\n低心率告警：" + alarm(low.hasAlarmLowEnabled(), low.getAlarmLowEnabled(),
                        low.hasAlarmLowThreshold(), low.getAlarmLowThreshold()));
        if (!result.isEmpty()) config.append("\n" + result);
    }

    private void chooseInterval(TextView config) {
        var baseline = heartBaseline;
        long session = heartSession;
        if (!canSubmit(baseline, session)) return;
        int wanted = baseline.getInterval() == 0 ? 10 : 0;
        new MaterialAlertDialogBuilder(this).setTitle("监测频率")
                .setMessage(wanted == 0 ? "切换为智能监测？" : "切换为每 10 分钟监测？")
                .setNegativeButton("取消", null).setPositiveButton("切换", (dialog, which) ->
                        saveHeartRate(config, baseline, session, baseline.toBuilder().setInterval(wanted).build(),
                                () -> BandLiveService.changeHeartRateInterval(session, baseline, wanted))).show();
    }

    private void chooseAlert(TextView config, HeartRateAlert alert) {
        var baseline = heartBaseline;
        long session = heartSession;
        if (!canSubmit(baseline, session) || !BandHealthConfigCommand.canToggleHeartRateAlert(baseline, alert)) return;
        boolean high = alert == HeartRateAlert.HIGH;
        boolean wanted = !(high ? baseline.getAlarmHighEnabled() : baseline.getHeartRateAlarmLow().getAlarmLowEnabled());
        String label = high ? "高心率告警" : "低心率告警";
        var dialogBuilder = new MaterialAlertDialogBuilder(this).setTitle(label)
                .setMessage(wanted ? "开启后可调整阈值；本次开启沿用当前阈值。"
                        : "关闭告警会保留当前阈值。");
        if (!wanted) dialogBuilder.setNeutralButton("改阈值",
                (dialog, which) -> chooseThreshold(config, baseline, session, alert, label));
        dialogBuilder
                .setNegativeButton("取消", null).setPositiveButton(wanted ? "开启" : "关闭", (dialog, which) ->
                        saveHeartRate(config, baseline, session, BandHealthConfigCommand.withHeartRateAlert(baseline, alert, wanted),
                                () -> BandLiveService.changeHeartRateAlert(session, baseline, alert, wanted))).show();
    }

    private void chooseThreshold(TextView config, XiaomiProto.HeartRate baseline, long session,
            HeartRateAlert alert, String label) {
        if (!canSubmit(baseline, session)) return;
        int current = alert == HeartRateAlert.HIGH ? baseline.getAlarmHighThreshold()
                : baseline.getHeartRateAlarmLow().getAlarmLowThreshold();
        int[] options = BandHealthConfigCommand.heartRateThresholdOptions(alert);
        String[] labels = new String[options.length];
        int checked = -1;
        for (int i = 0; i < options.length; i++) {
            labels[i] = options[i] + " 次/分";
            if (options[i] == current) checked = i;
        }
        var selection = new int[]{checked};
        new MaterialAlertDialogBuilder(this).setTitle(label + "阈值")
                .setSingleChoiceItems(labels, checked, (dialog, index) -> selection[0] = index)
                .setNegativeButton("取消", null).setPositiveButton("保存", (dialog, which) -> {
                    if (selection[0] < 0 || options[selection[0]] == current) return;
                    int wanted = options[selection[0]];
                    saveHeartRate(config, baseline, session, BandHealthConfigCommand.withHeartRateThreshold(baseline, alert, wanted),
                            () -> BandLiveService.changeHeartRateThreshold(session, baseline, alert, wanted));
                }).show();
    }

    private boolean canSubmit(XiaomiProto.HeartRate baseline, long session) {
        return !readingHeartRate && baseline != null && baseline == heartBaseline
                && session != 0 && session == BandLiveService.notificationSessionId();
    }

    private void disableHeartRateEdits() {
        editInterval.setEnabled(false);
        editHighAlert.setEnabled(false);
        editLowAlert.setEnabled(false);
    }

    private void saveHeartRate(TextView config, XiaomiProto.HeartRate baseline, long session, XiaomiProto.HeartRate expected,
            java.util.function.Supplier<java.util.concurrent.CompletionStage<XiaomiProto.HeartRate>> save) {
        if (!canSubmit(baseline, session)) return;
        readingHeartRate = true;
        heartBaseline = null;
        disableHeartRateEdits();
        config.setText("正在保存并复核心率设置…");
        save.get().whenComplete((actual, error) -> runOnUiThread(() -> {
            readingHeartRate = false;
            if (isFinishing() || isDestroyed()) return;
            if (error != null || session != BandLiveService.notificationSessionId()) {
                config.setText("请重新读取手环当前设置。");
                return;
            }
            showHeartRate(config, session, actual, expected.equals(actual) ? "已保存，手环回读一致。"
                    : "当前显示手环回读的实际设置，请核对。");
        }));
    }

    private static String alarm(boolean hasEnabled, boolean enabled, boolean hasThreshold, int threshold) {
        String state = hasEnabled ? (enabled ? "已开启" : "已关闭") : "开关待确认";
        return hasThreshold && threshold != 0 ? state + " · " + Integer.toUnsignedString(threshold) + " 次/分" : state;
    }

    private String accent() {
        return switch (kind) {
            case "spo2" -> "#2563eb";
            case "stress" -> "#7c3aed";
            default -> "#e11d48";
        };
    }

    record RecordsKey(String device, long syncedAt) {}

    private void refreshRecords(boolean force) {
        var state = LocalPrefs.open(this, "band-state");
        var key = new RecordsKey(state.getString("deviceId", ""), state.getLong("lastSyncAtMs", 0));
        if (!force && key.equals(observed)) return;
        observed = key;
        load(key.device(), ++loadGeneration);
    }

    private void load(String device, int generation) {
        if (device == null || device.isBlank()) {
            summary.setText("请先在桥接设置导入已绑定的手环。");
            screen.setTone(summary, Tone.NEUTRAL);
            detail.setText("");
            readNotice.setVisibility(View.GONE);
            chart.setData(List.of());
            weekChart.setVisibility(View.GONE);
            weekEmpty.setVisibility(View.VISIBLE);
            return;
        }
        reader.execute(() -> {
            if (generation != loadGeneration) return;
            ZoneId zone = ZoneId.systemDefault();
            long now = System.currentTimeMillis();
            LocalDate today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate();
            var window = new HealthOverviewWeek(now, zone);
            MetricDays loaded;
            try (HealthRecordStore store = new HealthRecordStore(this)) {
                loaded = readMetricDays(window, now, () -> generation == loadGeneration,
                        (start, end) -> store.storedRecords(device, kind, start, end));
            } catch (Exception unavailable) {
                loaded = new MetricDays(List.of(), List.of(), true);
            }
            if (loaded == null) return;
            final MetricDays result = loaded;
            main.post(() -> {
                if (generation == loadGeneration && !isFinishing() && !isDestroyed()) {
                    render(result.today(), result.week(), result.incomplete(), today, zone);
                }
            });
        });
    }

    private void render(List<HealthRecord> today, List<HealthRecord> week, boolean incomplete,
            LocalDate day, ZoneId zone) {
        readNotice.setText("部分本地记录读取遇到问题，图表仅显示本次读到的数据。可重开此页再试。");
        readNotice.setVisibility(incomplete ? View.VISIBLE : View.GONE);
        screen.setTone(readNotice, Tone.ATTENTION);
        List<float[]> points = new ArrayList<>();
        float min = Float.MAX_VALUE;
        float max = -Float.MAX_VALUE;
        float sum = 0f;
        long latestAt = 0L;
        float latestValue = 0f;
        var ordered = new ArrayList<>(today);
        ordered.sort(java.util.Comparator.comparingLong(record -> record.startMs));
        for (HealthRecord record : ordered) {
            var time = Instant.ofEpochMilli(record.startMs).atZone(zone);
            if (!time.toLocalDate().equals(day)) continue;
            if (!isChartSample(record)) continue;
            float value = record.value.floatValue();
            float minutes = time.toLocalTime().toSecondOfDay() / 60f;
            points.add(new float[] { minutes, value });
            min = Math.min(min, value);
            max = Math.max(max, value);
            sum += value;
            if (record.startMs >= latestAt) {
                latestAt = record.startMs;
                latestValue = value;
            }
        }
        chart.setData(points);
        if (points.isEmpty()) {
            summary.setText(incomplete ? "今日" + title + "记录待确认" : "等待今日" + title + "记录同步");
            screen.setTone(summary, Tone.NEUTRAL);
            detail.setText(incomplete ? "" : "手环会在下一次同步时把今天的记录带过来。");
        } else {
            summary.setText("最新 " + number(latestValue) + " " + unit + " · " + clock(latestAt, zone));
            screen.setTone(summary, Tone.POSITIVE);
            detail.setText("平均 " + number(sum / points.size()) + " · 最低 " + number(min)
                    + " · 最高 " + number(max) + " · 共 " + points.size() + " 条");
        }

        Map<LocalDate, float[]> byDay = new LinkedHashMap<>();
        for (int i = 6; i >= 0; i--) {
            byDay.put(day.minusDays(i), new float[] { 0f, 0f });
        }
        for (HealthRecord record : week) {
            if (!isChartSample(record)) continue;
            LocalDate date = Instant.ofEpochMilli(record.startMs).atZone(zone).toLocalDate();
            float[] bucket = byDay.get(date);
            if (bucket == null) continue;
            bucket[0] += record.value.floatValue();
            bucket[1] += 1f;
        }
        List<Float> values = new ArrayList<>();
        List<String> captions = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        for (Map.Entry<LocalDate, float[]> entry : byDay.entrySet()) {
            float[] bucket = entry.getValue();
            float mean = bucket[1] > 0f ? bucket[0] / bucket[1] : 0f;
            values.add(mean);
            labels.add(bucket[1] > 0f ? String.valueOf(Math.round(mean)) : "—");
            captions.add(entry.getKey().getMonthValue() + "/" + entry.getKey().getDayOfMonth());
        }
        boolean any = byDay.values().stream().anyMatch(bucket -> bucket[1] > 0f);
        weekChart.setVisibility(any ? View.VISIBLE : View.GONE);
        weekEmpty.setVisibility(any ? View.GONE : View.VISIBLE);
        if (any) weekChart.setData(values, captions, "等待记录同步", labels);
    }

    private static String number(float value) {
        if (Math.abs(value - Math.round(value)) < 0.05f) {
            return String.valueOf(Math.round(value));
        }
        return String.format(Locale.US, "%.1f", value);
    }

    static boolean belongsToMetricDay(HealthOverviewWeek window, int day, long startMs, long nowMs) {
        return startMs <= nowMs && window.index(startMs) == day;
    }

    static boolean isChartSample(HealthRecord record) {
        if (record.value == null) return false;
        float value = record.value.floatValue();
        return value > 0f || (value == 0f && "stress".equals(record.kind)
                && "manual".equals(record.measurementMode));
    }

    interface MetricSource { List<HealthRecord> read(long start, long end) throws Exception; }
    record MetricDays(List<HealthRecord> today, List<HealthRecord> week, boolean incomplete) {}

    static MetricDays readMetricDays(HealthOverviewWeek window, long now,
            java.util.function.BooleanSupplier current, MetricSource source) {
        var today = new ArrayList<HealthRecord>();
        var week = new ArrayList<HealthRecord>();
        boolean incomplete = false;
        for (int day = 6; day >= 0; day--) {
            if (!current.getAsBoolean()) return null;
            List<HealthRecord> daily;
            try {
                daily = source.read(window.boundary(day), Math.min(window.boundary(day + 1), now + 1));
            } catch (Exception unavailable) {
                incomplete = true;
                continue;
            }
            for (HealthRecord record : daily) {
                if (!belongsToMetricDay(window, day, record.startMs, now)) continue;
                week.add(record);
                if (day == 6) today.add(record);
            }
        }
        return new MetricDays(today, week, incomplete);
    }

    private static String clock(long ms, ZoneId zone) {
        LocalTime time = Instant.ofEpochMilli(ms).atZone(zone).toLocalTime();
        return String.format(Locale.US, "%02d:%02d", time.getHour(), time.getMinute());
    }
}
