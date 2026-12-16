// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.oplus;

import io.github.miam1ku.mibandoplusbridge.notify.SleepMusic;
import android.database.ContentObserver;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import io.github.miam1ku.mibandoplusbridge.data.HealthRecord;
import io.github.miam1ku.mibandoplusbridge.data.HealthRecordStore;
import io.github.miam1ku.mibandoplusbridge.data.LocalPrefs;
import io.github.miam1ku.mibandoplusbridge.hook.OHealthSleepPlan;
import io.github.miam1ku.mibandoplusbridge.integration.DeviceCardProvider;
import io.github.miam1ku.mibandoplusbridge.protocol.BandSleepModeCommand;
import io.github.miam1ku.mibandoplusbridge.service.BandLiveService;
import io.github.miam1ku.mibandoplusbridge.ui.BridgeScreen;
import io.github.miam1ku.mibandoplusbridge.ui.BridgeScreen.Tone;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Nightly sleep detail: stage bar, totals, and a week of nightly hours. */
public final class OplusSleepActivity extends AppCompatActivity {

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService reader = Executors.newSingleThreadExecutor();
    private volatile int loadGeneration;
    private boolean observing;
    private String observedDevice;
    private long observedSyncAt;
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
    private TextView legend;
    private OplusSleepTimeline timeline;
    private OplusBarChart chart;
    private TextView weekEmpty;
    private LinearLayout chartCard;
    private LinearLayout weekCard;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        screen = BridgeScreen.attach(this, "睡眠", true);

        screen.heading("最近睡眠");
        LinearLayout card = screen.card();
        summary = screen.title(card, "正在读取…");
        detail = screen.bodyText(card, "");
        readNotice = screen.caption(card, "");
        readNotice.setVisibility(View.GONE);
        timeline = new OplusSleepTimeline(this);
        card.addView(timeline, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, BridgeScreen.dp(this, 58)));
        legend = screen.caption(card, "");

        screen.heading("近 7 个睡眠日 · 时:分");
        chartCard = screen.card();
        chart = new OplusBarChart(this);
        chartCard.addView(chart, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        weekCard = screen.card();
        weekEmpty = screen.bodyText(weekCard, "等待近 7 夜的睡眠记录同步。");
        weekCard.setVisibility(View.GONE);

        screen.heading("手环睡眠模式");
        var modeCard = screen.card();
        sleepModeResult = screen.bodyText(modeCard, "查看手环的睡眠模式开关与时段。");
        sleepModeRead = screen.outlined(modeCard, "读取睡眠模式", this::readSleepMode);
        screen.caption(modeCard, "睡眠模式是手环设置，与上方的睡眠记录分开。");

        var music = screen.section("手机音乐联动");
        if (BandLiveService.sleepStateUnsupportedForCurrentDevice(this)) {
            screen.bodyText(music, "当前手环会在下次同步时更新睡眠状态。");
        } else {
            var pause = screen.switchRow(music, "入睡后暂停音乐",
                    "手环报告入睡时暂停正在播放的音乐，醒来后保持暂停。");
            pause.setChecked(SleepMusic.enabled(this));
            pause.setOnCheckedChangeListener((button, checked) -> {
                if (checked == SleepMusic.enabled(this)) return;
                if (SleepMusic.setEnabled(this, checked)) BandLiveService.sleepPauseChanged(this);
                else {
                    button.setChecked(SleepMusic.enabled(this));
                    android.widget.Toast.makeText(this, "保存中断，请重试。", android.widget.Toast.LENGTH_SHORT).show();
                }
            });
        }

        LinearLayout note = screen.noticeCard(Tone.NEUTRAL);
        screen.bodyText(note, "睡眠由手环自己统计，深睡、浅睡、REM 与清醒按手环上报的分段还原。数据只在本机保存。");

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

    private TextView sleepModeResult;
    private com.google.android.material.button.MaterialButton sleepModeRead;

    private void readSleepMode() {
        long session = BandLiveService.notificationSessionId();
        if (session == 0) {
            sleepModeResult.setText("请连接手环后重新读取。");
            return;
        }
        sleepModeRead.setEnabled(false);
        sleepModeResult.setText("正在读取手环睡眠模式…");
        BandLiveService.readBandSleepMode(session).whenComplete((mode, error) -> runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            sleepModeRead.setEnabled(true);
            sleepModeResult.setText(error == null && session == BandLiveService.notificationSessionId()
                    ? BandSleepModeCommand.describe(mode) : "请检查连接后重试，或在手环上查看睡眠模式。");
        }));
    }

    private void refreshRecords(boolean force) {
        var state = LocalPrefs.open(this, "band-state");
        String device = state.getString("deviceId", "");
        long syncedAt = state.getLong("lastSyncAtMs", 0);
        if (!force && device.equals(observedDevice) && syncedAt == observedSyncAt) return;
        observedDevice = device;
        observedSyncAt = syncedAt;
        load(device, ++loadGeneration);
    }

    private void load(String device, int generation) {
        if (device == null || device.isBlank()) {
            summary.setText("请先在桥接设置导入已绑定的手环。");
            screen.setTone(summary, Tone.NEUTRAL);
            detail.setText("");
            readNotice.setVisibility(View.GONE);
            timeline.setNight(null);
            timeline.setVisibility(View.GONE);
            legend.setText("");
            chartCard.setVisibility(View.GONE);
            weekCard.setVisibility(View.VISIBLE);
            return;
        }
        reader.execute(() -> {
            if (generation != loadGeneration) return;
            ZoneId zone = ZoneId.systemDefault();
            long end = System.currentTimeMillis();
            LocalDate first = SleepOverview.firstDay(end, zone);
            long start = first.minusDays(2).atStartOfDay(zone).toInstant().toEpochMilli();
            List<HealthRecord> records = new ArrayList<>();
            boolean readProblem = false;
            try (HealthRecordStore store = new HealthRecordStore(this)) {
                records.addAll(store.storedRecords(device, "sleep_interval", start, end));
                if (generation != loadGeneration) return;
                records.addAll(store.storedRecords(device, "sleep_stage", start, end));
            } catch (Exception error) {
                readProblem = true;
            }
            List<OHealthSleepPlan.Night> nights = List.of();
            if (!records.isEmpty()) {
                try {
                    nights = OHealthSleepPlan.nights(records, zone);
                } catch (RuntimeException unavailable) {
                    readProblem = true;
                }
            }
            List<OHealthSleepPlan.Night> data = nights;
            boolean incomplete = readProblem;
            main.post(() -> {
                if (generation == loadGeneration && !isDestroyed() && !isFinishing()) render(data, incomplete, first, zone);
            });
        });
    }

    private void render(List<OHealthSleepPlan.Night> nights, boolean incomplete, LocalDate first, ZoneId zone) {
        readNotice.setText("本地睡眠记录读取遇到问题，页面仅显示本次读到的数据。可重开此页再试。");
        readNotice.setVisibility(incomplete ? View.VISIBLE : View.GONE);
        screen.setTone(readNotice, Tone.ATTENTION);
        var week = SleepOverview.week(nights, first);
        if (week.isEmpty()) {
            summary.setText(incomplete ? "睡眠记录待确认" : "等待睡眠记录同步");
            screen.setTone(summary, Tone.NEUTRAL);
            detail.setText(incomplete ? "" : "戴上入睡后，手环会在第二天把整夜记录同步过来。");
            timeline.setNight(null);
            timeline.setVisibility(View.GONE);
            legend.setText("");
            chartCard.setVisibility(View.GONE);
            weekCard.setVisibility(incomplete ? View.GONE : View.VISIBLE);
            return;
        }
        var latestDay = week.get(week.size() - 1);
        var mainSession = latestDay.mainSession();
        var last = SleepOverview.preferred(latestDay);
        summary.setText(hours(last.sleepMinutes()) + " · " + clock(last.fallAsleepMs(), zone)
                + "–" + clock(last.wakeMs(), zone));
        screen.setTone(summary, Tone.POSITIVE);
        detail.setText(SleepOverview.hasStages(last) ? "深睡 " + hours(last.deepMinutes())
                + " · 浅睡 " + hours(last.lightMinutes())
                + " · REM " + hours(last.remMinutes())
                + " · 清醒 " + hours(last.wakeMinutes())
                + (SleepOverview.includesUnstaged(last) ? " · 部分时段缺少分期" : "")
                : "暂无分期数据，仅显示睡眠时长。");
        timeline.setVisibility(View.VISIBLE);
        timeline.setNight(last);
        legend.setText(dateLabel(last.date()) + (mainSession == null ? " · 最近一段" : " · 主要睡眠")
                + (latestDay.nights().size() > 1 ? " · 当日合计 " + hours(latestDay.sleepMinutes()) : ""));

        var trend = SleepOverview.trend(week, first);
        chart.setVisibility(View.VISIBLE);
        chartCard.setVisibility(View.VISIBLE);
        weekCard.setVisibility(View.GONE);
        chart.setData(trend.values(), trend.dates(), "等待睡眠记录同步", trend.durations());
    }

    private static String hours(long minutes) {
        if (minutes <= 0L) return "0 分钟";
        return (minutes / 60) + " 小时 " + (minutes % 60) + " 分";
    }

    private static String clock(long ms, ZoneId zone) {
        LocalTime time = Instant.ofEpochMilli(ms).atZone(zone).toLocalTime();
        return String.format(Locale.US, "%02d:%02d", time.getHour(), time.getMinute());
    }

    private static String dateLabel(int date) {
        int month = (date / 100) % 100;
        int day = date % 100;
        return month + "/" + day;
    }
}
