// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.oplus;

import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import com.google.android.material.button.MaterialButton;
import io.github.miam1ku.mibandoplusbridge.service.BridgePhoneAlarm;
import io.github.miam1ku.mibandoplusbridge.ui.BridgePickers;
import io.github.miam1ku.mibandoplusbridge.ui.BridgeScreen;
import io.github.miam1ku.mibandoplusbridge.ui.BridgeScreen.Tone;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.time.temporal.ChronoUnit;

/** Manages the single one-shot phone alarm owned by the bridge. */
public final class BridgeAlarmActivity extends AppCompatActivity {
    private static final String STATE_SELECTED = "selected";
    private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM);
    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm");
    private static final int STOP = 1;
    private static final int SNOOZE = 2;

    private final BroadcastReceiver alarmUpdates = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            refreshPermission();
            refreshAlarm();
        }
    };

    private BridgeScreen screen;
    private LocalDateTime selected;
    private TextView status;
    private MaterialButton dateButton, timeButton, schedule, cancel, stop, snooze;
    private MaterialButton exactSettings;
    private boolean scheduleAllowed;
    private long displayedTime = Long.MIN_VALUE;
    private boolean displayedRinging, displayedStarting;
    private boolean displayedAllowed, displayedMissed;
    private ZoneId displayedZone;

    @Override
    protected void onCreate(@Nullable Bundle state) {
        super.onCreate(state);
        BridgePickers.dismissRestoredPicker(this);
        String saved = state == null ? null : state.getString(STATE_SELECTED);
        selected = saved == null ? initialSelection() : LocalDateTime.parse(saved);
        screen = BridgeScreen.attach(this, "桥接手机闹钟", true);

        var alarmCard = screen.section("当前闹钟");
        status = screen.bodyText(alarmCard, "");
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        stop = screen.filled(alarmCard, "停止响铃", () -> control(STOP));
        snooze = screen.outlined(alarmCard, "5 分钟后再响", () -> control(SNOOZE));
        cancel = screen.dangerOutlined(alarmCard, "取消已设闹钟", this::cancelAlarm);

        var editCard = screen.section("设置一次性闹钟");
        dateButton = screen.outlined(editCard, "", this::pickDate);
        timeButton = screen.outlined(editCard, "", this::pickTime);
        schedule = screen.filled(editCard, "设置闹钟", this::scheduleAlarm);
        screen.caption(editCard, "使用手机当前时区，只保留一个闹钟。与系统时钟及手环本机闹钟分开。");
        renderSelection();

        var permissionsCard = screen.section("响铃所需设置");
        exactSettings = screen.outlined(permissionsCard, "允许设置精确闹钟", this::openExactSettings);
        screen.outlined(permissionsCard, "打开桥接通知设置", this::openNotificationSettings);
        screen.caption(permissionsCard, "请在系统的「闹钟和提醒」中允许桥接设置闹钟，并允许桥接通知，以便在通知栏停止闹钟或稍后再响。");
    }

    @Override
    protected void onStart() {
        super.onStart();
        var updates = new IntentFilter(BridgePhoneAlarm.STATE_CHANGED);
        updates.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        registerReceiver(alarmUpdates, updates, Context.RECEIVER_NOT_EXPORTED);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshPermission();
        refreshAlarm();
    }

    @Override
    protected void onStop() {
        unregisterReceiver(alarmUpdates);
        super.onStop();
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString(STATE_SELECTED, selected.toString());
    }

    private LocalDateTime initialSelection() {
        ZoneId zone = ZoneId.systemDefault();
        Instant now = Instant.now();
        long scheduled = BridgePhoneAlarm.scheduledAt(this);
        if (scheduled > now.toEpochMilli()) {
            var value = LocalDateTime.ofInstant(Instant.ofEpochMilli(scheduled), zone).truncatedTo(ChronoUnit.MINUTES);
            var offsets = zone.getRules().getValidOffsets(value);
            if (offsets.size() == 1 && value.toInstant(offsets.get(0)).isAfter(now)) return value;
        }
        var value = LocalDateTime.ofInstant(now.plus(5, ChronoUnit.MINUTES), zone).truncatedTo(ChronoUnit.MINUTES);
        var transition = zone.getRules().getTransition(value);
        return transition == null ? value : transition.getDateTimeBefore();
    }

    private void pickDate() {
        LocalDate today = LocalDate.now();
        BridgePickers.date(this, selected.toLocalDate(), today, date -> {
            selected = LocalDateTime.of(date, selected.toLocalTime());
            renderSelection();
        });
    }

    private void pickTime() {
        BridgePickers.time(this, "选择时间", selected.getHour(), selected.getMinute(), (hour, minute) -> {
            selected = selected.withHour(hour).withMinute(minute).truncatedTo(ChronoUnit.MINUTES);
            renderSelection();
        });
    }

    private void renderSelection() {
        dateButton.setText("日期：" + selected.format(DATE_FORMAT));
        timeButton.setText("时间：" + selected.format(TIME_FORMAT));
    }

    private void refreshAlarm() {
        long when = BridgePhoneAlarm.scheduledAt(this);
        boolean ringing = BridgePhoneAlarm.ringing(this);
        boolean starting = BridgePhoneAlarm.starting(this);
        boolean missed = BridgePhoneAlarm.missed(this);
        ZoneId zone = ZoneId.systemDefault();
        if (when != displayedTime || ringing != displayedRinging || starting != displayedStarting || !zone.equals(displayedZone)
                || scheduleAllowed != displayedAllowed || missed != displayedMissed) {
            displayedTime = when;
            displayedRinging = ringing;
            displayedStarting = starting;
            displayedZone = zone;
            displayedAllowed = scheduleAllowed;
            displayedMissed = missed;
            if (ringing) {
                status.setText("正在响铃");
                screen.setTone(status, Tone.ACTIVE);
            } else if (starting) {
                status.setText("正在启动闹钟");
                screen.setTone(status, Tone.ACTIVE);
            } else if (when > 0) {
                var current = LocalDateTime.ofInstant(Instant.ofEpochMilli(when), zone);
                status.setText((scheduleAllowed ? "已设置：" : "授权后恢复：")
                        + current.format(DATE_FORMAT) + " " + current.format(TIME_FORMAT));
                screen.setTone(status, scheduleAllowed ? Tone.POSITIVE : Tone.ATTENTION);
            } else if (missed) {
                status.setText("上一次闹钟已错过，请重新设置。");
                screen.setTone(status, Tone.ATTENTION);
            } else {
                status.setText("当前桥接闹钟：空");
                screen.setTone(status, Tone.NEUTRAL);
            }
            stop.setVisibility(ringing || starting ? View.VISIBLE : View.GONE);
            snooze.setVisibility(ringing ? View.VISIBLE : View.GONE);
            cancel.setVisibility(!ringing && !starting && when > 0 ? View.VISIBLE : View.GONE);
            schedule.setText(when > 0 ? "替换已设闹钟" : "设置闹钟");
            dateButton.setEnabled(!ringing && !starting);
            timeButton.setEnabled(!ringing && !starting);
        }
        schedule.setEnabled(!ringing && !starting && scheduleAllowed);
    }

    private void refreshPermission() {
        scheduleAllowed = BridgePhoneAlarm.canSchedule(this);
        exactSettings.setVisibility(scheduleAllowed ? View.GONE : View.VISIBLE);
    }

    private void scheduleAlarm() {
        refreshPermission();
        if (BridgePhoneAlarm.ringing(this) || !scheduleAllowed) {
            refreshAlarm();
            return;
        }
        var offsets = ZoneId.systemDefault().getRules().getValidOffsets(selected);
        if (offsets.size() != 1) {
            message("所选时间处于时区切换区间，请选择其他时间。");
            return;
        }
        long when = selected.toInstant(offsets.get(0)).toEpochMilli();
        if (when <= System.currentTimeMillis()) {
            message("请选择晚于现在的日期和时间。");
            return;
        }
        boolean success = BridgePhoneAlarm.schedule(this, when);
        if (!success) refreshPermission();
        refreshAlarm();
        if (!success) message("请检查所选时间和精确闹钟权限，再设置闹钟。");
    }

    private void cancelAlarm() {
        boolean success = BridgePhoneAlarm.cancel(this);
        refreshAlarm();
        if (!success) message("请确认闹钟仍在等待响铃，再尝试取消。");
    }

    private void control(int operation) {
        boolean success = BridgePhoneAlarm.control(this, operation);
        if (!success) refreshPermission();
        refreshAlarm();
        if (!success) message(operation == SNOOZE
                ? "请检查精确闹钟权限后重试，或选择停止响铃。"
                : "请确认闹钟仍在响铃，再尝试停止。");
    }

    private void openExactSettings() {
        openSettings(new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:" + getPackageName())));
    }

    private void openNotificationSettings() {
        openSettings(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()));
    }

    private void openSettings(Intent intent) {
        try {
            startActivity(intent);
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            message("请前往系统设置，找到桥接并检查对应权限。");
        }
    }

    private void message(String text) {
        Toast.makeText(this, text, Toast.LENGTH_LONG).show();
    }
}
