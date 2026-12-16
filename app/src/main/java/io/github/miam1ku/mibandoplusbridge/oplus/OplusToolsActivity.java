// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.oplus;

import android.Manifest;
import android.content.pm.PackageManager;
import android.widget.Button;
import com.google.android.material.materialswitch.MaterialSwitch;
import android.app.AlarmManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.os.Bundle;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.View;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;
import io.github.miam1ku.mibandoplusbridge.R;
import io.github.miam1ku.mibandoplusbridge.WeatherActivity;
import io.github.miam1ku.mibandoplusbridge.data.HealthRecord;
import io.github.miam1ku.mibandoplusbridge.data.HealthRecordStore;
import io.github.miam1ku.mibandoplusbridge.notify.BandNotificationListener;
import io.github.miam1ku.mibandoplusbridge.notify.FindPhone;
import io.github.miam1ku.mibandoplusbridge.notify.PhoneAlarmNotice;
import io.github.miam1ku.mibandoplusbridge.notify.PhoneMusic;
import io.github.miam1ku.mibandoplusbridge.protocol.BandAlarmCommand;
import io.github.miam1ku.mibandoplusbridge.protocol.BandWorldClockCities;
import io.github.miam1ku.mibandoplusbridge.protocol.BandWorldClockCommand;
import io.github.miam1ku.mibandoplusbridge.protocol.BandReminderCommand;
import io.github.miam1ku.mibandoplusbridge.protocol.SportReportParser;
import io.github.miam1ku.mibandoplusbridge.data.LocalPrefs;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto;
import io.github.miam1ku.mibandoplusbridge.service.BandLiveService;
import io.github.miam1ku.mibandoplusbridge.ui.BridgePickers;
import io.github.miam1ku.mibandoplusbridge.ui.BridgeScreen;
import io.github.miam1ku.mibandoplusbridge.ui.BandAlarmSummary;
import io.github.miam1ku.mibandoplusbridge.ui.BridgeScreen.Tone;
import java.text.DateFormat;
import java.time.ZoneId;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** Band tools overview and dedicated entry points for its sections. */
public final class OplusToolsActivity extends AppCompatActivity {
    private static final String EXTRA_ALARMS_ONLY = "alarmsOnly";
    private static final String EXTRA_TOOL = "tool";
    private static final int TOOL_OVERVIEW = 0;
    private static final int TOOL_SCHEDULE = 1;
    private static final int TOOL_MUSIC = 2;
    private static final int TOOL_FIND = 3;
    private static final int TOOL_SPORTS = 4;

    public static Intent alarmIntent(Context context) {
        return new Intent(context, OplusToolsActivity.class).putExtra(EXTRA_ALARMS_ONLY, true);
    }

    public static Intent scheduleIntent(Context context) {
        return toolIntent(context, TOOL_SCHEDULE);
    }

    public static Intent musicIntent(Context context) {
        return toolIntent(context, TOOL_MUSIC);
    }

    public static Intent findIntent(Context context) {
        return toolIntent(context, TOOL_FIND);
    }

    public static Intent sportsIntent(Context context) {
        return toolIntent(context, TOOL_SPORTS);
    }

    public static Intent weatherIntent(Context context) {
        return new Intent(context, WeatherActivity.class);
    }

    private static Intent toolIntent(Context context, int tool) {
        return new Intent(context, OplusToolsActivity.class).putExtra(EXTRA_TOOL, tool);
    }

    private BridgeScreen screen;
    private TextView alarmStatus;
    private TextView findStatus;
    private TextView musicStatus;
    private TextView workoutCatalogStatus;
    private com.google.android.material.button.MaterialButton workoutCatalogRead;
    private TextView workoutHistoryStatus;
    private com.google.android.material.button.MaterialButton workoutHistoryRead;
    private final ExecutorService workoutReader = Executors.newSingleThreadExecutor();
    private int workoutReadGeneration;
    private AlertDialog workoutDialog;
    private com.google.android.material.button.MaterialButton findStart;
    private com.google.android.material.button.MaterialButton findStop;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        BridgePickers.dismissRestoredPicker(this);
        if (getIntent().getBooleanExtra(EXTRA_ALARMS_ONLY, false)) {
            screen = BridgeScreen.attach(this, "闹钟", true);
            buildAlarm();
            buildBandAlarms();
            return;
        }
        switch (getIntent().getIntExtra(EXTRA_TOOL, TOOL_OVERVIEW)) {
            case TOOL_SCHEDULE -> {
                screen = BridgeScreen.attach(this, "日程提醒与世界时钟", true);
                buildBandReminders();
                buildWorldClocks();
            }
            case TOOL_MUSIC -> {
                screen = BridgeScreen.attach(this, "音乐控制", true);
                buildMusic();
            }
            case TOOL_FIND -> {
                screen = BridgeScreen.attach(this, "查找设备", true);
                buildFind();
            }
            case TOOL_SPORTS -> {
                screen = BridgeScreen.attach(this, "手环运动项目", true);
                buildWorkoutCatalog();
                buildWorkoutGps();
                buildWorkoutHistory();
            }
            default -> {
                screen = BridgeScreen.attach(this, "手环工具", true);
                buildWorkoutCatalog();
                buildBandReminders();
                buildWorldClocks();
                buildBandAlarms();
                buildWeather();
                buildFind();
                buildAlarm();
                buildMusic();
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshWorkoutGpsUi();
        refresh();
        if (bandAlarmRows != null) {
            watchingBandAlarmSnapshot = true;
            refreshBandAlarmSession();
            watchBandAlarmSnapshot();
        }
    }

    @Override
    protected void onPause() {
        workoutReadGeneration++;
        if (workoutHistoryRead != null && !workoutHistoryRead.isEnabled()) {
            workoutHistoryRead.setEnabled(true);
            workoutHistoryStatus.setText("可重新查看近期运动记录。");
        }
        if (workoutDialog != null) {
            workoutDialog.dismiss();
            workoutDialog = null;
        }
        watchingBandAlarmSnapshot = false;
        if (bandAlarmRows != null) bandAlarmRows.removeCallbacks(bandAlarmSessionCheck);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        workoutReader.shutdownNow();
        super.onDestroy();
    }

    private static final int FINE_LOCATION_PERMISSION = 3;
    private static final int BACKGROUND_LOCATION_PERMISSION = 4;
    private boolean workoutGpsWriting;
    private MaterialSwitch workoutGpsSwitch;
    private TextView workoutGpsHint;
    private TextView workoutGpsFeedback;
    private Button workoutGpsAction;

    private void buildWorkoutGps() {
        var card = screen.section("手机辅助定位");
        workoutGpsSwitch = screen.switchRow(card, "手机辅助定位",
                "户外运动时用手机 GPS 为手环记录轨迹，需要始终允许定位。");
        workoutGpsSwitch.setOnCheckedChangeListener((button, checked) -> {
            if (!workoutGpsWriting) applyWorkoutGps(button, checked);
        });
        workoutGpsHint = screen.caption(card, "");
        workoutGpsFeedback = screen.caption(card, "");
        workoutGpsFeedback.setVisibility(View.GONE);
        workoutGpsAction = screen.outlined(card, "去授权始终定位", this::requestNextWorkoutGpsPermission);
        refreshWorkoutGpsUi();
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (workoutGpsSwitch == null) return;
        if (requestCode == FINE_LOCATION_PERMISSION) {
            if (hasFineLocationPermission()) {
                if (BandLiveService.setWorkoutGpsEnabled(this, true)) {
                    BandLiveService.workoutGpsChanged(this);
                    refreshWorkoutGpsUi();
                    if (!hasBackgroundLocationPermission()) {
                        promptBackgroundLocationPermission();
                    }
                } else {
                    showWorkoutGpsFeedback("开关状态保存中断，再拨一次即可。");
                    refreshWorkoutGpsUi();
                }
            } else {
                refreshWorkoutGpsUi();
                showWorkoutGpsFeedback("授予精确定位权限后，即可开启手机辅助定位。");
            }
            return;
        }
        if (requestCode == BACKGROUND_LOCATION_PERMISSION) {
            BandLiveService.workoutGpsChanged(this);
            refreshWorkoutGpsUi();
            return;
        }
    }

    private void showWorkoutGpsFeedback(String text) {
        workoutGpsFeedback.setText(text);
        workoutGpsFeedback.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void applyWorkoutGps(android.widget.CompoundButton toggle, boolean enabled) {
        showWorkoutGpsFeedback("");
        if (!enabled) {
            if (BandLiveService.setWorkoutGpsEnabled(this, false)) {
                setWorkoutGpsChecked(toggle, false);
                BandLiveService.workoutGpsChanged(this);
                refreshWorkoutGpsUi();
                return;
            }
            setWorkoutGpsChecked(toggle, true);
            showWorkoutGpsFeedback("开关状态保存中断，再拨一次即可。");
            return;
        }
        if (!hasFineLocationPermission()) {
            setWorkoutGpsChecked(toggle, false);
            requestPermissions(new String[]{
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
            }, FINE_LOCATION_PERMISSION);
            return;
        }
        if (!BandLiveService.setWorkoutGpsEnabled(this, true)) {
            setWorkoutGpsChecked(toggle, false);
            showWorkoutGpsFeedback("开关状态保存中断，再拨一次即可。");
            return;
        }
        setWorkoutGpsChecked(toggle, true);
        BandLiveService.workoutGpsChanged(this);
        refreshWorkoutGpsUi();
        if (!hasBackgroundLocationPermission()) {
            promptBackgroundLocationPermission();
        }
    }

    private void setWorkoutGpsChecked(android.widget.CompoundButton toggle, boolean checked) {
        workoutGpsWriting = true;
        toggle.setChecked(checked);
        workoutGpsWriting = false;
    }

    private void requestNextWorkoutGpsPermission() {
        if (!hasFineLocationPermission()) {
            requestPermissions(new String[]{
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
            }, FINE_LOCATION_PERMISSION);
            return;
        }
        if (!hasBackgroundLocationPermission()) {
            promptBackgroundLocationPermission();
        }
    }

    private void promptBackgroundLocationPermission() {
        new MaterialAlertDialogBuilder(this)
                .setTitle("需要始终允许定位")
                .setMessage("锁屏或切到后台进行户外运动时，系统需要「始终允许」定位权限，才能持续把手环需要的 GPS 轨迹发给手环。")
                .setNegativeButton("稍后", null)
                .setPositiveButton("去设置", (dialog, which) -> requestPermissions(
                        new String[]{Manifest.permission.ACCESS_BACKGROUND_LOCATION},
                        BACKGROUND_LOCATION_PERMISSION))
                .show();
    }

    private void refreshWorkoutGpsUi() {
        if (workoutGpsSwitch == null || workoutGpsHint == null || workoutGpsAction == null) return;
        boolean enabled = BandLiveService.workoutGpsEnabled(this);
        setWorkoutGpsChecked(workoutGpsSwitch, enabled);
        if (!enabled) {
            workoutGpsHint.setVisibility(View.GONE);
            workoutGpsAction.setVisibility(View.GONE);
            return;
        }
        workoutGpsHint.setVisibility(View.VISIBLE);
        if (!hasFineLocationPermission()) {
            workoutGpsHint.setText("授予精确定位并设为「始终允许」后，户外运动即可使用手机轨迹。");
            workoutGpsAction.setText("去授予精确定位");
            workoutGpsAction.setVisibility(View.VISIBLE);
        } else if (!hasBackgroundLocationPermission()) {
            workoutGpsHint.setText("还需把定位权限设为「始终允许」，锁屏运动时才能持续记录。");
            workoutGpsAction.setText("去授权始终定位");
            workoutGpsAction.setVisibility(View.VISIBLE);
        } else {
            workoutGpsHint.setText("已获始终定位权限，户外运动开启后自动提供轨迹。");
            workoutGpsAction.setVisibility(View.GONE);
        }
    }

    private boolean hasFineLocationPermission() {
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean hasBackgroundLocationPermission() {
        return checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private void buildWorkoutCatalog() {
        screen.heading("手环运动项目");
        var card = screen.card();
        workoutCatalogStatus = screen.bodyText(card, "读取本机支持的运动项目，仅显示手环返回的编号。");
        workoutCatalogRead = screen.outlined(card, "读取运动项目", this::readWorkoutCatalog);
        screen.caption(card, "这里仅查看手环支持的运动项目编号。");
    }

    private void readWorkoutCatalog() {
        long session = BandLiveService.notificationSessionId();
        if (session == 0) { workoutCatalogStatus.setText("请连接手环后再读取运动项目。"); return; }
        workoutCatalogRead.setEnabled(false);
        workoutCatalogStatus.setText("正在读取手环支持的运动项目…");
        BandLiveService.readWorkoutCatalog(session).whenComplete((codes, error) -> runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            workoutCatalogRead.setEnabled(true);
            if (error != null || session != BandLiveService.notificationSessionId()) {
                workoutCatalogStatus.setText("等待读取运动项目，请检查连接后重试。");
                return;
            }
            workoutCatalogStatus.setText("手环返回 " + codes.size() + " 个运动项目编号。");
            if (!codes.isEmpty() && hasWindowFocus()) new MaterialAlertDialogBuilder(this)
                    .setTitle("运动项目编号").setItems(codes.toArray(new String[0]), null)
                    .setPositiveButton("关闭", null).show();
        }));
    }

    private void buildWeather() {
        screen.heading("天气推送");
        LinearLayout card = screen.card();
        screen.bodyText(card, "预览手机内置天气，核对城市后发送到手环。");
        screen.filled(card, "打开天气推送", () -> startActivity(weatherIntent(this)));
    }

    private void buildWorkoutHistory() {
        screen.heading("运动记录");
        LinearLayout card = screen.card();
        workoutHistoryStatus = screen.bodyText(card, "仅显示已同步到桥接的手环运动。近 "
                + WorkoutHistory.DAYS + " 天，最多 " + WorkoutHistory.LIMIT + " 条。");
        workoutHistoryRead = screen.outlined(card, "查看运动记录", this::readWorkoutHistory);
    }

    private String workoutDevice() {
        return LocalPrefs.open(this, "band-state").getString("deviceId", "");
    }

    private void readWorkoutHistory() {
        String device = workoutDevice();
        if (device.isBlank()) {
            workoutHistoryStatus.setText("请先在桥接设置导入已绑定的手环。");
            return;
        }
        int generation = ++workoutReadGeneration;
        workoutHistoryRead.setEnabled(false);
        workoutHistoryStatus.setText("正在读取本地运动记录…");
        long now = System.currentTimeMillis();
        long start = Math.max(0L, now - TimeUnit.DAYS.toMillis(WorkoutHistory.DAYS));
        workoutReader.execute(() -> {
            try (HealthRecordStore store = new HealthRecordStore(getApplicationContext())) {
                String account = store.confirmedAccountHash();
                if (account == null) {
                    finishWorkoutRead(generation, device, "请先在桥接设置确认健康数据账户。", null);
                    return;
                }
                List<HealthRecord> rows = WorkoutHistory.recent(
                        store.storedAccountRecords(account, device, "sport_session", start, now), start, now);
                if (rows.isEmpty()) {
                    finishWorkoutRead(generation, device, "近 90 天已同步运动：0 条。", null);
                    return;
                }
                String[] labels = rows.stream().map(row -> SportReportParser.name(row.value.intValue())
                        + " · " + workoutDate(row)).toArray(String[]::new);
                finishWorkoutRead(generation, device, "已读取 " + rows.size() + " 条近期运动记录。",
                        () -> workoutDialog = new MaterialAlertDialogBuilder(this).setTitle("运动记录")
                                .setItems(labels, (dialog, which) -> readWorkoutDetail(account, rows.get(which)))
                                .setNegativeButton("关闭", null).show());
            } catch (Exception unavailable) {
                finishWorkoutRead(generation, device, "请重试读取本地运动记录。", null);
            }
        });
    }

    private void readWorkoutDetail(String account, HealthRecord row) {
        int generation = ++workoutReadGeneration;
        workoutHistoryRead.setEnabled(false);
        workoutHistoryStatus.setText("正在读取运动详情…");
        workoutReader.execute(() -> {
            try (HealthRecordStore store = new HealthRecordStore(getApplicationContext())) {
                List<WorkoutHistory.Point> route;
                try {
                    route = WorkoutHistory.route(row, store.storedAccountRecords(account, row.deviceId,
                            "sport_track", row.startMs, row.endMs));
                } catch (Exception unavailable) {
                    route = null;
                }
                if (!account.equals(store.confirmedAccountHash())) {
                    finishWorkoutRead(generation, row.deviceId, "健康数据账户已变更，请重新读取。", null);
                    return;
                }
                List<WorkoutHistory.Point> result = route;
                finishWorkoutRead(generation, row.deviceId, "可重新查看近期运动记录。",
                        () -> showWorkoutDetail(row, result));
            } catch (Exception unavailable) {
                finishWorkoutRead(generation, row.deviceId, "请重试读取本地运动详情。", null);
            }
        });
    }

    private void finishWorkoutRead(int generation, String device, String status, @Nullable Runnable show) {
        runOnUiThread(() -> {
            if (generation != workoutReadGeneration || isFinishing() || isDestroyed()) return;
            workoutHistoryRead.setEnabled(true);
            if (!device.equals(workoutDevice())) {
                workoutHistoryStatus.setText("手环绑定已变更，请重新读取。");
                return;
            }
            workoutHistoryStatus.setText(status);
            if (show != null) show.run();
        });
    }

    private void showWorkoutDetail(HealthRecord row, @Nullable List<WorkoutHistory.Point> route) {
        ScrollView scroll = new ScrollView(this);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int inset = BridgeScreen.dp(this, 24);
        content.setPadding(inset, 0, inset, 0);
        scroll.addView(content);
        screen.caption(content, workoutDate(row));
        if (row.duration != null) {
            screen.bodyText(content, "运动时长：" + workoutDuration(row.duration));
        } else {
            screen.bodyText(content, "起止间隔：" + workoutDuration((row.endMs - row.startMs) / 1000));
        }
        if (row.distance != null) {
            screen.bodyText(content, "距离：" + String.format(Locale.getDefault(), "%.3f 公里", row.distance / 1000d));
        }
        Integer pace = WorkoutHistory.averagePace(row);
        if (pace != null) screen.bodyText(content, "平均配速：" + workoutPace(pace));
        if (row.bestPace != null) screen.bodyText(content, "最快配速：" + workoutPace(row.bestPace));
        if (row.heart != null) screen.bodyText(content, "平均心率：" + row.heart + " 次/分");
        if (row.calories != null) screen.bodyText(content, "消耗：" + row.calories + " 千卡");
        if (row.reps != null && row.reps >= 0) {
            screen.bodyText(content, (row.value.intValue() == 908 ? "跳绳次数：" : "步数：") + row.reps);
        }
        screen.heading(content, "路线");
        if (route == null) {
            screen.caption(content, "请重新打开详情以读取定位记录。");
        } else if (route.isEmpty()) {
            screen.caption(content, "本次运动的可用定位轨迹：0 条。");
        } else {
            screen.caption(content, "路线轮廓 · 仅绘制已同步的定位点");
            content.addView(new WorkoutRouteView(route), new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, BridgeScreen.dp(this, 160)));
        }
        screen.caption(content, "以上为本地运动汇总。");
        workoutDialog = new MaterialAlertDialogBuilder(this)
                .setTitle(SportReportParser.name(row.value.intValue())).setView(scroll)
                .setPositiveButton("关闭", null).show();
    }

    private static String workoutDate(HealthRecord row) {
        DateFormat format = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT);
        if (row.timezone != null) format.setTimeZone(TimeZone.getTimeZone(ZoneId.of(row.timezone)));
        return format.format(new Date(row.startMs));
    }

    private static String workoutDuration(long seconds) {
        return String.format(Locale.getDefault(), "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60);
    }

    private static String workoutPace(int seconds) {
        return String.format(Locale.getDefault(), "%d:%02d /公里", seconds / 60, seconds % 60);
    }

    private final class WorkoutRouteView extends View {
        private final List<WorkoutHistory.Point> points;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        WorkoutRouteView(List<WorkoutHistory.Point> points) {
            super(OplusToolsActivity.this);
            this.points = points;
            setContentDescription("由 " + points.size() + " 个已同步定位点绘制的路线轮廓");
            paint.setColor(com.google.android.material.color.MaterialColors.getColor(this,
                    androidx.appcompat.R.attr.colorPrimary));
            paint.setStrokeWidth(BridgeScreen.dp(getContext(), 3));
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStyle(Paint.Style.STROKE);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            double minX = 0, maxX = 0, minY = 0, maxY = 0;
            for (var point : points) {
                minX = Math.min(minX, point.east());
                maxX = Math.max(maxX, point.east());
                minY = Math.min(minY, point.north());
                maxY = Math.max(maxY, point.north());
            }
            int inset = BridgeScreen.dp(getContext(), 12);
            if (getWidth() <= inset * 2 || getHeight() <= inset * 2) return;
            double scale = Math.min((getWidth() - 2d * inset) / (maxX - minX),
                    (getHeight() - 2d * inset) / (maxY - minY));
            double centerX = (maxX + minX) / 2;
            double centerY = (maxY + minY) / 2;
            path.rewind();
            for (int i = 0; i < points.size(); i++) {
                var point = points.get(i);
                float x = (float) (getWidth() / 2d + (point.east() - centerX) * scale);
                float y = (float) (getHeight() / 2d - (point.north() - centerY) * scale);
                if (i == 0) path.moveTo(x, y);
                else path.lineTo(x, y);
            }
            canvas.drawPath(path, paint);
        }
    }

    private void buildFind() {
        screen.heading("查找");
        LinearLayout card = screen.card();
        findStatus = screen.bodyText(card, "");
        findStart = screen.filled(card, "让手环响铃", () -> findBand(true));
        findStop = screen.outlined(card, "停止手环响铃", () -> findBand(false));
        var phoneStatus = screen.caption(card, "手机响铃走系统铃声，遵循手机的静音和勿扰设置。");
        screen.outlined(card, "测试手机响铃", () -> FindPhone.start(this).thenAccept(requested -> runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            phoneStatus.setText(requested ? "已请求播放手机铃声，最长 20 秒。" : "请检查系统铃声设置后重试。");
        })));
        screen.textButton(card, "停止手机响铃", () -> {
            FindPhone.stop();
            phoneStatus.setText("已停止手机查找铃声。");
        });
    }

    private void findBand(boolean start) {
        long session = BandLiveService.notificationSessionId();
        if (session == 0) {
            findStatus.setText("请连接手环后重试。");
            return;
        }
        findStart.setEnabled(false);
        findStop.setEnabled(false);
        findStatus.setText("正在等待手环应答…");
        BandLiveService.findBand(session, start).whenComplete((ignored, error) -> runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            findStart.setEnabled(true);
            findStop.setEnabled(true);
            if (error != null || session != BandLiveService.notificationSessionId()) {
                findStatus.setText("请检查手环连接后重试，并在手环上确认。");
            } else {
                findStatus.setText(start ? "手环已应答查找指令。" : "手环已应答停止指令。");
            }
        }));
    }

    private com.google.android.material.button.MaterialButton reminderRead;
    private TextView reminderResult;
    private com.google.android.material.button.MaterialButton reminderAdd, reminderEdit, reminderUndo;
    private XiaomiProto.Reminders reminderSnapshot;
    private XiaomiProto.Reminder ownReminder;
    private long reminderSession;

    private void buildBandReminders() {
        screen.heading("手环日程提醒");
        var card = screen.card();
        reminderResult = screen.bodyText(card, "查看手环本机保存的日程提醒。");
        reminderRead = screen.outlined(card, "读取日程提醒", this::readBandReminders);
        reminderAdd = screen.outlined(card, "添加一次性提醒", this::addReminder);
        reminderEdit = screen.outlined(card, "编辑一次性提醒", this::editReminder);
        reminderUndo = screen.outlined(card, "撤销最近添加", this::undoReminder);
        lockReminderWrites();
        screen.caption(card, "时间按手机当前时区输入。重复提醒仅供查看；手环日程与手机日历分开。");
    }

    private void lockReminderWrites() {
        reminderSnapshot = null;
        reminderAdd.setEnabled(false);
        reminderEdit.setEnabled(false);
        reminderUndo.setEnabled(false);
    }

    private void readBandReminders() {
        lockReminderWrites();
        long session = BandLiveService.notificationSessionId();
        if (session == 0) {
            reminderResult.setText("请连接手环后重新读取。");
            return;
        }
        reminderRead.setEnabled(false);
        reminderResult.setText("正在读取日程提醒…");
        BandLiveService.readBandReminders(session).whenComplete((reminders, error) -> runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            reminderRead.setEnabled(true);
            if (error != null || session != BandLiveService.notificationSessionId()) {
                reminderResult.setText("请检查连接后重试，或在手环上查看提醒。");
                return;
            }
            showReminders(session, reminders);
        }));
    }

    private void showReminders(long session, XiaomiProto.Reminders reminders) {
        if (reminderSession != session) ownReminder = null;
        reminderSession = session;
        var text = new StringBuilder("手环日程提醒：").append(reminders.getReminderCount()).append(" 项");
        if (reminders.hasMaxReminders()) text.append(" · 容量 ").append(Integer.toUnsignedString(reminders.getMaxReminders()));
        for (var item : reminders.getReminderList()) text.append(System.lineSeparator())
                .append(BandReminderCommand.describe(item, java.time.ZoneId.systemDefault()));
        try {
            BandReminderCommand.indexed(reminders);
            reminderSnapshot = reminders;
            reminderAdd.setEnabled(reminders.hasMaxReminders()
                    && Integer.toUnsignedLong(reminders.getMaxReminders()) > reminders.getReminderCount());
            reminderEdit.setEnabled(reminders.getReminderList().stream()
                    .anyMatch(item -> BandReminderCommand.editableOnceTime(item).isPresent()));
            reminderUndo.setEnabled(ownReminder != null && reminders.getReminderList().contains(ownReminder));
        } catch (IllegalArgumentException invalid) {
            lockReminderWrites();
            text.append(System.lineSeparator()).append("请重新读取列表以核对标识。");
        }
        reminderResult.setText(text);
    }

    private void addReminder() {
        var baseline = reminderSnapshot;
        if (baseline != null) showReminderForm(baseline, null);
    }

    private void editReminder() {
        var baseline = reminderSnapshot;
        if (baseline == null) return;
        var entries = new java.util.ArrayList<XiaomiProto.Reminder>();
        var labels = new java.util.ArrayList<String>();
        var zone = java.time.ZoneId.systemDefault();
        var reminders = baseline.getReminderList();
        for (int i = 0; i < reminders.size(); i++) {
            var item = reminders.get(i);
            if (BandReminderCommand.editableOnceTime(item).isEmpty()) continue;
            entries.add(item);
            labels.add((i + 1) + ". " + BandReminderCommand.describe(item, zone));
        }
        if (entries.isEmpty()) return;
        new MaterialAlertDialogBuilder(this).setTitle("选择要编辑的提醒")
                .setItems(labels.toArray(new String[0]), (dialog, which) -> {
                    if (reminderSnapshot == baseline) showReminderForm(baseline, entries.get(which));
                }).setNegativeButton("取消", null).show();
    }

    private void showReminderForm(XiaomiProto.Reminders baseline, XiaomiProto.Reminder existing) {
        var original = existing == null ? null : BandReminderCommand.editableOnceTime(existing).orElseThrow();
        var dialogBuilder = new MaterialAlertDialogBuilder(this).setTitle(existing == null ? "添加一次性提醒" : "编辑一次性提醒");
        var form = android.view.LayoutInflater.from(dialogBuilder.getContext())
                .inflate(R.layout.dialog_band_reminder, null, false);
        TextInputEditText title = form.findViewById(R.id.reminder_title);
        TextView date = form.findViewById(R.id.reminder_date);
        TextView time = form.findViewById(R.id.reminder_time);
        var zone = java.time.ZoneId.systemDefault();
        var initial = original == null ? java.time.LocalDateTime.now(zone).plusDays(1).withSecond(0).withNano(0)
                : java.time.LocalDateTime.ofInstant(original, zone);
        if (existing != null) title.setText(existing.getReminderDetails().getTitle());
        var selected = new java.time.LocalDateTime[]{initial};
        Runnable render = () -> {
            date.setText("日期：" + selected[0].toLocalDate());
            time.setText("时间：" + selected[0].toLocalTime().format(java.time.format.DateTimeFormatter.ofPattern("HH:mm")));
        };
        date.setOnClickListener(view -> {
            var value = selected[0];
            BridgePickers.date(this, value.toLocalDate(), null, day -> {
                selected[0] = java.time.LocalDateTime.of(day, selected[0].toLocalTime());
                render.run();
            });
        });
        time.setOnClickListener(view -> {
            var value = selected[0];
            BridgePickers.time(this, "选择时间", value.getHour(), value.getMinute(), (hour, minute) -> {
                selected[0] = selected[0].withHour(hour).withMinute(minute);
                render.run();
            });
        });
        render.run();
        dialogBuilder.setView(form)
                .setNegativeButton("取消", null).setPositiveButton("保存", (dialog, which) -> {
                    if (reminderSnapshot != baseline) return;
                    try {
                        var local = selected[0];
                        var instant = original;
                        if (original == null || !local.equals(initial)) {
                            var offsets = zone.getRules().getValidOffsets(local);
                            if (offsets.size() != 1) throw new IllegalArgumentException();
                            instant = local.toInstant(offsets.get(0));
                        }
                        if (!instant.isAfter(java.time.Instant.now()) || local.getSecond() != 0 || local.getNano() != 0)
                            throw new IllegalArgumentException();
                        var details = BandReminderCommand.once(title.getText().toString(), instant);
                        saveReminder(baseline, details, null, existing == null ? null : existing.getId());
                    } catch (RuntimeException invalid) {
                        reminderResult.setText("请输入简短标题和晚于现在的时间，精确到分钟。");
                    }
                }).show();
    }

    private void undoReminder() {
        var baseline = reminderSnapshot;
        var own = ownReminder;
        if (baseline == null || own == null || !baseline.getReminderList().contains(own)) return;
        new MaterialAlertDialogBuilder(this).setTitle("撤销最近添加的提醒？")
                .setNegativeButton("取消", null).setPositiveButton("撤销", (dialog, which) -> {
                    if (reminderSnapshot == baseline) saveReminder(baseline, null, own.getId(), null);
                }).show();
    }

    private void saveReminder(XiaomiProto.Reminders baseline, XiaomiProto.ReminderDetails details, Integer remove, Integer edit) {
        long session = reminderSession;
        lockReminderWrites();
        reminderRead.setEnabled(false);
        reminderResult.setText("正在写入并核对手环日程…");
        var result = edit == null ? BandLiveService.updateBandReminder(session, baseline, details, remove)
                : BandLiveService.editBandReminder(session, baseline, edit, details);
        result.whenComplete((actual, error) -> runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            reminderRead.setEnabled(true);
            if (error != null || session != BandLiveService.notificationSessionId()) {
                reminderResult.setText("请重新读取手环日程以确认写入结果。");
                return;
            }
            if (remove != null) {
                ownReminder = null;
            } else if (edit == null) {
                ownReminder = actual.getReminderList().stream()
                        .filter(item -> !baseline.getReminderList().contains(item)).findFirst().orElse(null);
            } else if (ownReminder != null && ownReminder.getId() == edit && baseline.getReminderList().contains(ownReminder)) {
                ownReminder = BandReminderCommand.indexed(actual).get(edit);
            }
            showReminders(session, actual);
        }));
    }

    private com.google.android.material.button.MaterialButton worldClockRead;
    private TextView worldClockResult;
    private com.google.android.material.button.MaterialButton worldClockEdit;
    private XiaomiProto.WorldClocks worldClockSnapshot;
    private long worldClockSession;

    private void buildWorldClocks() {
        screen.heading("手环世界时钟");
        var card = screen.card();
        worldClockResult = screen.bodyText(card, "读取手环保存的城市列表。");
        worldClockRead = screen.outlined(card, "读取世界时钟", this::readWorldClocks);
        worldClockEdit = screen.outlined(card, "管理世界时钟", this::editWorldClocks);
        worldClockEdit.setEnabled(false);
        screen.caption(card, "可按名称或编号查找要添加的城市；保存后重新读取手环确认。");
    }

    private void readWorldClocks() {
        worldClockSnapshot = null;
        worldClockEdit.setEnabled(false);
        long session = BandLiveService.notificationSessionId();
        if (session == 0) {
            worldClockResult.setText("请连接手环后重新读取。");
            return;
        }
        worldClockRead.setEnabled(false);
        worldClockResult.setText("正在读取世界时钟…");
        BandLiveService.readWorldClocks(session).whenComplete((clocks, error) -> runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            worldClockRead.setEnabled(true);
            if (error != null || session != BandLiveService.notificationSessionId()) {
                worldClockResult.setText("请检查连接后重试，或在手环上查看世界时钟。");
                return;
            }
            showWorldClocks(session, clocks, "");
        }));
    }

    private void showWorldClocks(long session, XiaomiProto.WorldClocks clocks, String hint) {
        worldClockSnapshot = clocks;
        worldClockSession = session;
        boolean compatible = BandLiveService.canManageWorldClocks(this);
        worldClockEdit.setEnabled(compatible);
        var text = new StringBuilder("手环世界时钟：").append(clocks.getWorldClockCount()).append(" 项");
        for (String code : clocks.getWorldClockList()) text.append(System.lineSeparator()).append(BandWorldClockCommand.displayCode(code));
        worldClockResult.setText(hint + text + (compatible ? "" : System.lineSeparator() + "当前型号仅供查看。"));
    }

    private void editWorldClocks() {
        var snapshot = worldClockSnapshot;
        long session = worldClockSession;
        if (snapshot == null || session != BandLiveService.notificationSessionId()) { readWorldClocks(); return; }
        if (!BandLiveService.canManageWorldClocks(this)) return;
        var before = snapshot.getWorldClockList();
        var labels = new java.util.ArrayList<String>();
        var removable = new java.util.ArrayList<String>();
        boolean canAdd = BandWorldClockCommand.canAdd(before);
        if (canAdd) labels.add("添加城市…");
        for (String code : before) {
            // Keep opaque entries: their IDs have not been confirmed writable for restoration.
            if (!BandWorldClockCommand.knownCode(code)) continue;
            removable.add(code);
            labels.add("移除「" + BandWorldClockCommand.displayCode(code) + "」");
        }
        if (labels.isEmpty()) {
            new MaterialAlertDialogBuilder(this).setTitle("管理世界时钟")
                    .setMessage("当前列表仅供查看。").setPositiveButton("确定", null).show();
            return;
        }
        new MaterialAlertDialogBuilder(this).setTitle("管理世界时钟")
                .setItems(labels.toArray(String[]::new), (dialog, index) -> {
                    if (!isCurrentWorldClockSnapshot(session, snapshot)) return;
                    if (canAdd && index == 0) {
                        chooseWorldClockCity(session, snapshot);
                    } else {
                        var wanted = new java.util.ArrayList<>(before);
                        wanted.remove(removable.get(index - (canAdd ? 1 : 0)));
                        confirmWorldClockChange(session, snapshot, labels.get(index), wanted);
                    }
                }).setNegativeButton("取消", null).show();
    }

    private void chooseWorldClockCity(long session, XiaomiProto.WorldClocks snapshot) {
        var content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int padding = BridgeScreen.dp(this, 24);
        content.setPadding(padding, 0, padding, 0);
        // Open on the list; the user can tap the search field to show the keyboard.
        content.setFocusableInTouchMode(true);
        var search = new TextInputEditText(this);
        search.setHint("查找城市或编号");
        search.setSingleLine(true);
        search.setInputType(InputType.TYPE_CLASS_TEXT);
        content.addView(search, -1, -2);
        var results = new FrameLayout(this);
        content.addView(results, -1, BridgeScreen.dp(this, Math.min(340, getResources().getConfiguration().screenHeightDp / 2)));
        var list = new ListView(this);
        results.addView(list, -1, -1);
        var empty = new TextView(this);
        empty.setText("匹配城市：0 项，请试试其他关键词。");
        empty.setGravity(android.view.Gravity.CENTER);
        results.addView(empty, -1, -1);
        list.setEmptyView(empty);
        var labels = new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1);
        list.setAdapter(labels);
        var matches = new java.util.ArrayList<BandWorldClockCities.City>();
        java.util.function.Consumer<CharSequence> filter = query -> {
            matches.clear();
            matches.addAll(BandWorldClockCities.search(query.toString(), snapshot.getWorldClockList()));
            labels.setNotifyOnChange(false);
            labels.clear();
            for (var city : matches) labels.add(city.displayLabel());
            labels.notifyDataSetChanged();
            if (!matches.isEmpty()) list.setSelection(0);
        };
        filter.accept("");
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { filter.accept(s); }
            @Override public void afterTextChanged(Editable s) {}
        });
        var picker = new MaterialAlertDialogBuilder(this).setTitle("添加城市")
                .setView(content).setNegativeButton("取消", null).create();
        list.setOnItemClickListener((parent, view, position, id) -> {
            var city = matches.get(position);
            picker.dismiss();
            if (!isCurrentWorldClockSnapshot(session, snapshot)) return;
            var wanted = new java.util.ArrayList<>(snapshot.getWorldClockList());
            wanted.add(city.code());
            confirmWorldClockChange(session, snapshot, "添加「" + city.displayLabel() + "」", wanted);
        });
        picker.show();
        if (picker.getWindow() != null) picker.getWindow().setSoftInputMode(
                WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        content.requestFocus();
    }

    private boolean isCurrentWorldClockSnapshot(long session, XiaomiProto.WorldClocks snapshot) {
        return worldClockSnapshot == snapshot && worldClockSession == session
                && BandLiveService.notificationSessionId() == session && BandLiveService.canManageWorldClocks(this);
    }

    private void confirmWorldClockChange(long session, XiaomiProto.WorldClocks snapshot, String label, List<String> wanted) {
        new MaterialAlertDialogBuilder(this).setTitle(label + "？")
                .setNegativeButton("取消", null).setPositiveButton("保存", (confirm, ignored) -> {
                    if (isCurrentWorldClockSnapshot(session, snapshot)) {
                        saveWorldClocks(session, snapshot.getWorldClockList(), wanted);
                    } else {
                        readWorldClocks();
                    }
                }).show();
    }

    private void saveWorldClocks(long session, java.util.List<String> before, java.util.List<String> wanted) {
        worldClockSnapshot = null;
        worldClockRead.setEnabled(false);
        worldClockEdit.setEnabled(false);
        worldClockResult.setText("正在保存并核对世界时钟…");
        BandLiveService.writeWorldClocks(session, before, wanted).whenComplete((actual, error) -> runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            worldClockRead.setEnabled(true);
            if (error != null || session != BandLiveService.notificationSessionId()) {
                worldClockResult.setText("请重新读取手环列表以确认保存结果。");
            } else showWorldClocks(session, actual, "保存已读回确认。" + System.lineSeparator());
        }));
    }

    private TextView bandAlarmsStatus;
    private com.google.android.material.button.MaterialButton bandAlarmsRead;
    private LinearLayout bandAlarmRows;
    private XiaomiProto.Alarms bandAlarmSnapshot;
    private long bandAlarmSnapshotSession;
    private long bandAlarmOperation;
    private boolean watchingBandAlarmSnapshot;
    private final Runnable bandAlarmSessionCheck = () -> {
        refreshBandAlarmSession();
        watchBandAlarmSnapshot();
    };

    private void watchBandAlarmSnapshot() {
        bandAlarmRows.removeCallbacks(bandAlarmSessionCheck);
        if (watchingBandAlarmSnapshot && bandAlarmSnapshot != null) {
            bandAlarmRows.postDelayed(bandAlarmSessionCheck, 500);
        }
    }

    private void clearBandAlarmSnapshot() {
        bandAlarmSnapshot = null;
        bandAlarmSnapshotSession = 0;
        bandAlarmRows.removeCallbacks(bandAlarmSessionCheck);
        bandAlarmRows.removeAllViews();
    }

    private void refreshBandAlarmSession() {
        if (bandAlarmSnapshot != null && !bandAlarmSessionUsable(bandAlarmSnapshotSession)) {
            long session = bandAlarmSnapshotSession;
            clearBandAlarmSnapshot();
            bandAlarmsStatus.setText("闹钟列表已失效。" + bandAlarmNextStep(session));
        }
    }

    private static boolean bandAlarmSessionUsable(long session) {
        return session != 0 && session == BandLiveService.bandAlarmSessionId()
                && !BandLiveService.bandAlarmReconnectRequired(session);
    }

    private static String bandAlarmNextStep(long session) {
        if (BandLiveService.bandAlarmReconnectRequired(session)) return "本次连接的闹钟读回超时，请断开并重新连接手环后读取。";
        return BandLiveService.bandAlarmSessionId() == 0 ? "请连接手环后重新读取。" : "请重新读取手环闹钟。";
    }

    private boolean currentBandAlarmSnapshot(long session, XiaomiProto.Alarms baseline) {
        if (bandAlarmSnapshot == baseline && bandAlarmSessionUsable(session)) return true;
        refreshBandAlarmSession();
        android.widget.Toast.makeText(this, "闹钟列表已失效。" + bandAlarmNextStep(session),
                android.widget.Toast.LENGTH_SHORT).show();
        return false;
    }

    private void buildBandAlarms() {
        screen.heading("手环闹钟");
        var card = screen.card();
        bandAlarmsStatus = screen.bodyText(card, "读取手环本机保存的闹钟。");
        bandAlarmsRead = screen.outlined(card, "读取手环闹钟", this::readBandAlarms);
        bandAlarmRows = new LinearLayout(this);
        bandAlarmRows.setOrientation(LinearLayout.VERTICAL);
        card.addView(bandAlarmRows);
        screen.caption(card, "小米手环 10 陶瓷版的新闹钟默认关闭。已关闭的闹钟可编辑或删除，手机闹钟单独管理。");
    }

    private void readBandAlarms() {
        if (!bandAlarmsRead.isEnabled()) return;
        long session = BandLiveService.bandAlarmSessionId();
        clearBandAlarmSnapshot();
        if (!bandAlarmSessionUsable(session)) {
            bandAlarmsStatus.setText(bandAlarmNextStep(session));
            return;
        }
        long operation = ++bandAlarmOperation;
        bandAlarmsRead.setEnabled(false);
        bandAlarmsStatus.setText("正在读取手环闹钟…");
        BandLiveService.readBandAlarms(session).whenComplete((alarms, error) -> runOnUiThread(() -> {
            if (!currentBandAlarmOperation(operation)) return;
            if (error != null || alarms == null || !bandAlarmSessionUsable(session)) {
                finishBandAlarmFailure("请重新读取手环闹钟。" + bandAlarmNextStep(session));
            } else renderAlarms(session, alarms, "");
        }));
    }

    private boolean currentBandAlarmOperation(long operation) {
        return !isDestroyed() && !isFinishing() && operation == bandAlarmOperation;
    }

    private void finishBandAlarmFailure(String message) {
        clearBandAlarmSnapshot();
        bandAlarmsRead.setEnabled(true);
        bandAlarmsStatus.setText(message);
    }

    private void renderAlarms(long session, XiaomiProto.Alarms alarms, String result) {
        bandAlarmsRead.setEnabled(true);
        clearBandAlarmSnapshot();
        bandAlarmSnapshot = alarms;
        bandAlarmSnapshotSession = session;
        bandAlarmsStatus.setText("手环闹钟：" + alarms.getAlarmCount() + " 项"
                + (alarms.hasMaxAlarms() ? " · 容量 " + alarms.getMaxAlarms() : "") + result);
        boolean supported = "miwear.watch.o66tc".equals(LocalPrefs.open(this, "band-state").getString("modelId", ""));
        if (supported && BandAlarmCommand.canCreateAlarm(alarms)) {
            screen.outlined(bandAlarmRows, "新增手环闹钟", () -> chooseNewAlarmTime(session, alarms));
        }
        for (var item : BandAlarmCommand.orderedAlarms(alarms).getAlarmList()) {
            String row = (item.hasId() ? Integer.toUnsignedString(item.getId()) + ". " : "") + BandAlarmSummary.describe(item);
            if (supported && (BandAlarmCommand.editableDisabledAlarm(alarms, item) || BandAlarmCommand.canToggleAlarm(alarms, item))) {
                screen.navRow(bandAlarmRows, row, () -> chooseAlarmAction(session, alarms, item));
            } else screen.bodyText(bandAlarmRows, row);
        }
        watchBandAlarmSnapshot();
    }

    private void chooseAlarmAction(long session, XiaomiProto.Alarms baseline, XiaomiProto.Alarm item) {
        if (!currentBandAlarmSnapshot(session, baseline)) return;
        var labels = new java.util.ArrayList<String>();
        var actions = new java.util.ArrayList<Runnable>();
        if (BandAlarmCommand.editableDisabledAlarm(baseline, item)) {
            labels.add("调整时间");
            actions.add(() -> chooseAlarmTime(session, baseline, item));
        }
        if (BandAlarmCommand.canChangeAlarmRepeat(baseline, item)) {
            labels.add("调整重复方式");
            actions.add(() -> chooseAlarmRepeat(session, baseline, item));
        }
        if (BandAlarmCommand.canToggleAlarm(baseline, item)) {
            String action = item.getAlarmDetails().getEnabled() ? "关闭闹钟" : "开启闹钟";
            labels.add(action);
            actions.add(() -> new MaterialAlertDialogBuilder(this).setTitle(action)
                    .setMessage(BandAlarmSummary.describe(item)).setNegativeButton("取消", null)
                    .setPositiveButton(action, (dialog, which) -> {
                        if (!currentBandAlarmSnapshot(session, baseline)) return;
                        var expected = BandAlarmCommand.toggleAlarm(baseline, item).getSchedule().getEditAlarm();
                        submitAlarmEdit(session, baseline, item, expected,
                                () -> BandLiveService.toggleBandAlarm(session, baseline, item));
                    }).show());
        }
        if (BandAlarmCommand.canDeleteAlarm(baseline, item)) {
            labels.add("删除闹钟");
            actions.add(() -> new MaterialAlertDialogBuilder(this).setTitle("删除这条手环闹钟？")
                    .setMessage(BandAlarmSummary.describe(item)).setNegativeButton("取消", null)
                    .setPositiveButton("删除", (dialog, which) -> submitAlarmChange(session, baseline,
                            () -> BandLiveService.deleteBandAlarm(session, baseline, item),
                            actual -> BandAlarmCommand.deletedAlarm(baseline, item, actual))).show());
        }
        new MaterialAlertDialogBuilder(this).setTitle(BandAlarmSummary.describe(item))
                .setItems(labels.toArray(new String[0]), (dialog, which) -> {
                    if (currentBandAlarmSnapshot(session, baseline)) actions.get(which).run();
                })
                .setNegativeButton("取消", null).show();
    }

    private void chooseAlarmRepeat(long session, XiaomiProto.Alarms baseline, XiaomiProto.Alarm item) {
        if (!currentBandAlarmSnapshot(session, baseline)) return;
        new MaterialAlertDialogBuilder(this).setTitle("调整重复方式")
                .setItems(new String[]{"一次", "每天", "按星期"}, (dialog, choice) -> {
                    if (choice == 2) chooseWeekdays(session, baseline, item);
                    else saveAlarmRepeat(session, baseline, item, choice, 0);
                }).setNegativeButton("取消", null).show();
    }

    private void chooseWeekdays(long session, XiaomiProto.Alarms baseline, XiaomiProto.Alarm item) {
        if (!currentBandAlarmSnapshot(session, baseline)) return;
        var detail = item.getAlarmDetails();
        boolean[] selected = new boolean[7];
        if (detail.getRepeatMode() == 5) {
            for (int i = 0; i < selected.length; i++) selected[i] = (detail.getRepeatFlags() & (1 << i)) != 0;
        }
        var dialog = new MaterialAlertDialogBuilder(this).setTitle("选择重复日期")
                .setMultiChoiceItems(new String[]{"周一", "周二", "周三", "周四", "周五", "周六", "周日"},
                        selected, (whichDialog, day, checked) -> {
                            selected[day] = checked;
                            ((androidx.appcompat.app.AlertDialog) whichDialog).getButton(-1).setEnabled(weekdayMask(selected) != 0);
                        })
                .setNegativeButton("取消", null)
                .setPositiveButton("保存", (whichDialog, button) -> saveAlarmRepeat(session, baseline, item, 5, weekdayMask(selected)))
                .show();
        dialog.getButton(-1).setEnabled(weekdayMask(selected) != 0);
    }

    private static int weekdayMask(boolean[] selected) {
        int mask = 0;
        for (int i = 0; i < selected.length; i++) if (selected[i]) mask |= 1 << i;
        return mask;
    }

    private void saveAlarmRepeat(long session, XiaomiProto.Alarms baseline, XiaomiProto.Alarm item, int mode, int days) {
        if (!currentBandAlarmSnapshot(session, baseline)) return;
        var expected = BandAlarmCommand.editAlarmRepeat(baseline, item, mode, days).getSchedule().getEditAlarm();
        if (item.equals(expected)) return;
        submitAlarmEdit(session, baseline, item, expected,
                () -> BandLiveService.changeBandAlarmRepeat(session, baseline, item, mode, days), true);
    }

    private void chooseAlarmTime(long session, XiaomiProto.Alarms baseline, XiaomiProto.Alarm item) {
        if (!currentBandAlarmSnapshot(session, baseline)) return;
        var time = item.getAlarmDetails().getTime();
        BridgePickers.time(this, "调整闹钟时间", time.getHour(), time.getMinute(), (hour, minute) -> {
            if (!currentBandAlarmSnapshot(session, baseline)
                    || (hour == time.getHour() && minute == time.getMinute())) return;
            var expected = BandAlarmCommand.editDisabledAlarmTime(baseline, item, hour, minute)
                    .getSchedule().getEditAlarm();
            submitAlarmEdit(session, baseline, item, expected,
                    () -> BandLiveService.changeDisabledBandAlarmTime(session, baseline, item, hour, minute));
        });
    }

    private void chooseNewAlarmTime(long session, XiaomiProto.Alarms baseline) {
        if (!currentBandAlarmSnapshot(session, baseline)) return;
        BridgePickers.time(this, "新增手环闹钟（默认关闭）", 7, 0, (hour, minute) -> {
            if (!currentBandAlarmSnapshot(session, baseline)) return;
            var details = BandAlarmCommand.createDisabledAlarm(baseline, hour, minute).getSchedule().getCreateAlarm();
            submitAlarmChange(session, baseline, () -> BandLiveService.createBandAlarm(session, baseline, hour, minute),
                    actual -> BandAlarmCommand.createdAlarm(baseline, actual, details) != null);
        });
    }

    private void submitAlarmEdit(long session, XiaomiProto.Alarms baseline, XiaomiProto.Alarm item,
            XiaomiProto.Alarm expected, java.util.function.Supplier<java.util.concurrent.CompletionStage<XiaomiProto.Alarms>> edit) {
        submitAlarmEdit(session, baseline, item, expected, edit, false);
    }

    private void submitAlarmEdit(long session, XiaomiProto.Alarms baseline, XiaomiProto.Alarm item,
             XiaomiProto.Alarm expected, java.util.function.Supplier<java.util.concurrent.CompletionStage<XiaomiProto.Alarms>> edit,
             boolean repeatEdit) {
        var wanted = baseline.toBuilder().setAlarm(baseline.getAlarmList().indexOf(item), expected).build();
        submitAlarmChange(session, baseline, edit, actual -> repeatEdit
                ? BandAlarmCommand.sameAlarmRepeatReadback(actual, wanted, item.getId())
                : BandAlarmCommand.sameAlarms(actual, wanted));
    }

    private void submitAlarmChange(long session, XiaomiProto.Alarms baseline,
            java.util.function.Supplier<java.util.concurrent.CompletionStage<XiaomiProto.Alarms>> edit,
            java.util.function.Predicate<XiaomiProto.Alarms> verify) {
        if (!currentBandAlarmSnapshot(session, baseline)) return;
        long operation = ++bandAlarmOperation;
        bandAlarmsRead.setEnabled(false);
        clearBandAlarmSnapshot();
        bandAlarmsStatus.setText("正在保存并复核手环闹钟…");
        edit.get().whenComplete((actual, error) -> runOnUiThread(() -> {
            if (!currentBandAlarmOperation(operation)) return;
            if (error != null || actual == null || !bandAlarmSessionUsable(session)) {
                Throwable cause = BandLiveService.bandAlarmCause(error);
                boolean notWritten = cause instanceof BandLiveService.BandAlarmEditFailure failure
                        && !failure.mayHaveWritten;
                finishBandAlarmFailure((notWritten ? "闹钟修改已取消。"
                        : "修改结果待确认，请先读取当前列表。") + bandAlarmNextStep(session));
            } else {
                renderAlarms(session, actual, verify.test(actual)
                        ? "\n已保存，手环回读一致。" : "\n请以手环回读的实际闹钟为准。");
            }
        }));
    }

    private void buildAlarm() {
        screen.heading("手机闹钟");
        LinearLayout card = screen.card();
        alarmStatus = screen.bodyText(card, "");
        var followClock = screen.switchRow(card, "跟随系统时钟响铃", "只转发连接期间新发生的响铃。");
        followClock.setChecked(PhoneAlarmNotice.followSystemClock(this));
        followClock.setOnCheckedChangeListener((view, checked) -> {
            if (!PhoneAlarmNotice.setFollowSystemClock(this, checked)) {
                android.widget.Toast.makeText(this, "请重试保存设置。", android.widget.Toast.LENGTH_SHORT).show();
                recreate();
            }
        });
        screen.filled(card, "管理桥接手机闹钟", () -> startActivity(new Intent(this, BridgeAlarmActivity.class)));
        screen.outlined(card, "打开系统闹钟", () -> {
            try {
                startActivity(new Intent("android.intent.action.SHOW_ALARMS"));
            } catch (Exception ignored) {
                try {
                    startActivity(new Intent(Settings.ACTION_SETTINGS));
                } catch (Exception alsoIgnored) {
                    // Nothing else to open.
                }
            }
        });
        screen.caption(card, "桥接闹钟和系统时钟分别管理，均与手环本机闹钟分开。");
        screen.caption(card, "此开关只控制响铃转发。手环上的停止和稍后需时钟集成可用；只有通知转发时，请在手机上操作。");
    }

    private void buildMusic() {
        screen.heading("音乐控制");
        LinearLayout card = screen.card();
        musicStatus = screen.bodyText(card, "正在检查媒体控制…");
        screen.caption(card, "直连控制需要桥接的通知使用权，以及支持 Android 媒体控制的播放器。");
        screen.outlined(card, "打开通知使用权", () -> startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)));
    }

    private void refresh() {
        if (alarmStatus != null) refreshNextAlarm();
        if (musicStatus != null) {
            boolean granted = BandNotificationListener.accessGranted(this);
            boolean mediaReady = granted && PhoneMusic.attached();
            boolean bandReady = BandLiveService.notificationSessionReady(this);
            musicStatus.setText(!granted ? "请先授予桥接通知使用权。"
                    : !mediaReady ? "通知使用权已授予，正在等待媒体监听。"
                    : !bandReady ? "媒体监听已就绪，等待手环连接。"
                    : "媒体监听和手环连接已就绪。用手机播放音乐后，可在手环上控制。");
            screen.setTone(musicStatus, mediaReady && bandReady ? Tone.POSITIVE : Tone.NEUTRAL);
        }
        if (findStatus != null) {
            findStatus.setText("需要时再让手环或手机响铃。");
            screen.setTone(findStatus, Tone.NEUTRAL);
        }
    }

    private void refreshNextAlarm() {
        AlarmManager manager = getSystemService(AlarmManager.class);
        AlarmManager.AlarmClockInfo next = manager == null ? null : manager.getNextAlarmClock();
        if (next == null) {
            alarmStatus.setText("可在手机时钟设置下一次闹钟。");
            screen.setTone(alarmStatus, Tone.NEUTRAL);
        } else {
            String when = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                    .format(new Date(next.getTriggerTime()));
            alarmStatus.setText("下一次闹钟：" + when);
            screen.setTone(alarmStatus, Tone.POSITIVE);
        }
    }
}
