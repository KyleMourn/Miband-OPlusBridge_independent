// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.oplus;

import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import androidx.annotation.Nullable;
import androidx.annotation.NonNull;
import androidx.activity.OnBackPressedCallback;
import androidx.appcompat.app.AppCompatActivity;
import io.github.miam1ku.mibandoplusbridge.MainActivity;
import io.github.miam1ku.mibandoplusbridge.R;
import io.github.miam1ku.mibandoplusbridge.integration.BandDetailsActivity;
import io.github.miam1ku.mibandoplusbridge.data.BandCatalog;
import io.github.miam1ku.mibandoplusbridge.data.BandStateRepository;
import io.github.miam1ku.mibandoplusbridge.data.HealthRecord;
import io.github.miam1ku.mibandoplusbridge.data.HealthRecordStore;
import io.github.miam1ku.mibandoplusbridge.data.LocalPrefs;
import io.github.miam1ku.mibandoplusbridge.hook.OHealthSleepPlan;
import io.github.miam1ku.mibandoplusbridge.integration.DeviceCardProvider;
import io.github.miam1ku.mibandoplusbridge.service.BandLiveService;
import io.github.miam1ku.mibandoplusbridge.ui.BridgeMotion;
import io.github.miam1ku.mibandoplusbridge.ui.BridgeScreen;
import io.github.miam1ku.mibandoplusbridge.ui.BandConnectionStatus;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import io.github.miam1ku.mibandoplusbridge.ui.BridgeScreen.Tone;

/** The four top-level destinations of the bridge. */
public final class OplusHomeActivity extends AppCompatActivity {

    private enum Tab {
        OVERVIEW("概览", R.drawable.ic_bridge_home), DEVICE("设备", R.drawable.ic_bridge_band),
        HEALTH("健康", R.drawable.ic_bridge_health), TOOLS("工具", R.drawable.ic_bridge_grid);
        final String label;
        final int icon;
        Tab(String label, int icon) { this.label = label; this.icon = icon; }
        int itemId() { return ordinal() + 1; }
    }

    private BridgeScreen screen;
    private final LinearLayout[] pages = new LinearLayout[Tab.values().length];
    private final int[] scrollPositions = new int[Tab.values().length];
    private Tab selectedTab = Tab.OVERVIEW;
    private Tab activeTab;
    private int scrollGeneration;
    private Button primary;
    private BandConnectionStatus connection;
    private TextView healthSummary;
    private TextView deviceTitle;
    private TextView deviceStatus;
    private TextView deviceMeta;
    private TextView sleepLine;
    private LinearLayout conflictCard;
    private TextView conflictHint;
    private ExecutorService io;
    private final Handler main = new Handler(Looper.getMainLooper());
    private boolean observing;
    private boolean refreshQueued;
    private SleepKey sleepKey;
    private volatile int sleepGeneration;
    private final LocalDayChanges localDayChanges = new LocalDayChanges(this::refresh);
    private final Runnable refreshObserved = () -> {
        refreshQueued = false;
        if (observing) refresh(false);
    };
    private final ContentObserver stateObserver = new ContentObserver(main) {
        @Override public void onChange(boolean selfChange) {
            if (observing && !refreshQueued) refreshQueued = main.postDelayed(refreshObserved, 400);
        }
    };

    private static final String LEGACY_PACKAGE = "io.github.miam1ku.mibandoplusbridge";

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        screen = BridgeScreen.attach(this, "手环桥接", false);
        if (savedInstanceState != null) {
            selectedTab = Tab.valueOf(savedInstanceState.getString("home.tab", Tab.OVERVIEW.name()));
            int[] saved = savedInstanceState.getIntArray("home.scroll");
            if (saved != null && saved.length == scrollPositions.length) {
                System.arraycopy(saved, 0, scrollPositions, 0, saved.length);
            }
        }
        LinearLayout overview = newPage(Tab.OVERVIEW);
        buildHeader(overview);
        buildConflictCard(overview);
        LinearLayout quick = group(overview, "快捷操作");
        destination(quick, R.drawable.ic_bridge_alarm, "闹钟", "手机与手环闹钟", OplusToolsActivity.alarmIntent(this));
        destination(quick, R.drawable.ic_bridge_locate, "查找设备", "让手机或手环发出提示", OplusToolsActivity.findIntent(this));
        buildDevicePage(newPage(Tab.DEVICE));
        buildHealthPage(newPage(Tab.HEALTH));
        buildToolsPage(newPage(Tab.TOOLS));
        buildNavigation();
    }

    @Override
    protected void onStart() {
        super.onStart();
        localDayChanges.register(this);
        observing = true;
        getContentResolver().registerContentObserver(DeviceCardProvider.URI, false, stateObserver);
    }

    @Override
    protected void onStop() {
        observing = false;
        refreshQueued = false;
        sleepGeneration++;
        main.removeCallbacks(refreshObserved);
        getContentResolver().unregisterContentObserver(stateObserver);
        unregisterReceiver(localDayChanges);
        super.onStop();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // Uses the same registration and ownership checks as every other service wake path.
        BandLiveService.ensureProcess(this);
        refresh();
    }

    private void buildHeader(LinearLayout page) {
        LinearLayout card = screen.highlight(page);
        screen.overline(card, "我的手环");
        LinearLayout headline = new LinearLayout(this);
        headline.setGravity(android.view.Gravity.CENTER_VERTICAL);
        card.addView(headline, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout labels = new LinearLayout(this);
        labels.setOrientation(LinearLayout.VERTICAL);
        headline.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
        deviceTitle = screen.displayTitle(labels, "小米手环");
        deviceStatus = screen.chip(labels, "正在读取", Tone.NEUTRAL);
        deviceMeta = screen.caption(labels, "");
        int onContainer = com.google.android.material.color.MaterialColors.getColor(deviceTitle,
                com.google.android.material.R.attr.colorOnPrimaryContainer);
        deviceTitle.setTextColor(onContainer);
        deviceMeta.setTextColor(onContainer);
        ImageView band = new ImageView(this);
        band.setImageResource(R.drawable.bridge_band_hero);
        band.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        headline.addView(band, new LinearLayout.LayoutParams(BridgeScreen.dp(this, 88), BridgeScreen.dp(this, 116)));
        primary = screen.filled(card, "正在读取", this::runPrimary);
        primary.setEnabled(false);
    }

    private void runPrimary() {
        if (connection == BandConnectionStatus.CONNECTED) requestHomeSync();
        else if (connection == BandConnectionStatus.SETUP) startActivity(MainActivity.addIntent(this));
        else startActivity(MainActivity.connectionIntent(this));
    }

    private void requestHomeSync() {
        String message = switch (BandLiveService.requestManualSync(this)) {
            case "ACCEPTED" -> "同步请求已提交，等待手环同步。";
            case "NATIVE_OWNERSHIP_REQUIRED" -> "请在「连接管理」中确认接管。";
            case "DEVICE_NOT_REGISTERED" -> "请在「概览 → 添加手环」登记手环。";
            default -> "请到「连接管理」检查连接。";
        };
        // Only the state observer updates the timestamp after a completed archive.
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    /** The legacy package still talks to the same band over RFCOMM; whoever grabs channel 5 wins. */
    private void buildConflictCard(LinearLayout page) {
        conflictCard = screen.card(page);
        screen.overline(conflictCard, "蓝牙通道冲突");
        screen.bodyText(conflictCard, "旧版桥接仍然启用，两版共享同一手环蓝牙通道。请先停用旧版，再连接手环。");
        conflictHint = screen.caption(conflictCard, "停用只关掉它的后台连接，已导入的绑定和数据都会保留。");
        screen.outlined(conflictCard, "停用旧版桥接", this::disableLegacy);
        ((View) conflictCard.getParent()).setVisibility(View.GONE);
    }

    private void refreshConflict() {
        if (conflictCard == null) return;
        ((View) conflictCard.getParent()).setVisibility(legacyEnabled() ? View.VISIBLE : View.GONE);
    }

    private boolean legacyEnabled() {
        try {
            ApplicationInfo info = getPackageManager().getApplicationInfo(LEGACY_PACKAGE, 0);
            return info.enabled;
        } catch (PackageManager.NameNotFoundException missing) {
            return false;
        }
    }

    private void disableLegacy() {
        if (io == null) io = Executors.newSingleThreadExecutor();
        conflictHint.setText("正在停用旧版桥接…");
        io.execute(() -> {
            String message;
            try {
                ProcessBuilder builder = new ProcessBuilder("su", "-c",
                        "pm disable-user --user 0 " + LEGACY_PACKAGE);
                builder.redirectErrorStream(true);
                Process process = builder.start();
                String output = readText(process.getInputStream());
                int code = process.waitFor();
                boolean done = code == 0 && !legacyEnabled();
                if (done) {
                    message = "旧版桥接已停用，蓝牙通道空出来了，正在重新连接手环。";
                } else {
                    message = "请手动停用旧版桥接" + (output.isEmpty() ? "" : "：" + output)
                            + "。可以在系统设置里手动停用它。";
                }
            } catch (Exception failure) {
                message = "请手动停用旧版桥接（" + failure.getClass().getSimpleName()
                        + "），请在系统设置里手动停用旧版桥接。";
            }
            String result = message;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (conflictHint != null) conflictHint.setText(result);
                Toast.makeText(this, result, Toast.LENGTH_LONG).show();
                refreshConflict();
            });
        });
    }

    private static String readText(java.io.InputStream stream) throws java.io.IOException {
        StringBuilder text = new StringBuilder();
        try (java.io.BufferedReader reader = new java.io.BufferedReader(
                new java.io.InputStreamReader(stream, java.nio.charset.StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) text.append(line).append('\n');
        }
        return text.toString().trim();
    }

    private void buildNavigation() {
        var navigation = screen.addBottomNavigation();
        for (Tab tab : Tab.values()) {
            navigation.getMenu().add(0, tab.itemId(), tab.ordinal(), tab.label).setIcon(tab.icon);
        }
        navigation.setOnItemSelectedListener(item -> {
            for (Tab tab : Tab.values()) {
                if (item.getItemId() == tab.itemId()) {
                    showTab(tab);
                    return true;
                }
            }
            return false;
        });
        navigation.setOnItemReselectedListener(item -> {
            if (BridgeMotion.enabled()) screen.scroll().smoothScrollTo(0, 0);
            else screen.scroll().scrollTo(0, 0);
        });
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override public void handleOnBackPressed() {
                if (selectedTab != Tab.OVERVIEW) navigation.setSelectedItemId(Tab.OVERVIEW.itemId());
                else {
                    setEnabled(false);
                    getOnBackPressedDispatcher().onBackPressed();
                    setEnabled(true);
                }
            }
        });
        navigation.setSelectedItemId(selectedTab.itemId());
        showTab(selectedTab);
    }

    private LinearLayout newPage(Tab tab) {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        screen.body.addView(page, new LinearLayout.LayoutParams(-1, -2));
        pages[tab.ordinal()] = page;
        return page;
    }

    private void showTab(Tab tab) {
        if (activeTab == tab) return;
        boolean switching = activeTab != null;
        if (switching) {
            scrollPositions[activeTab.ordinal()] = screen.scroll().getScrollY();
        }
        activeTab = selectedTab = tab;
        for (Tab item : Tab.values()) {
            BridgeMotion.reset(pages[item.ordinal()]);
            pages[item.ordinal()].setVisibility(item == tab ? View.VISIBLE : View.GONE);
        }
        screen.setTitle(tab == Tab.OVERVIEW ? "手环桥接" : tab.label);
        final int generation = ++scrollGeneration;
        // Restore after the new page has been measured so a short tab cannot clamp a long tab’s position.
        androidx.core.view.OneShotPreDrawListener.add(screen.scroll(), () -> {
            if (generation != scrollGeneration) return;
            screen.scroll().scrollTo(0, scrollPositions[tab.ordinal()]);
            if (switching) BridgeMotion.revealTab(pages[tab.ordinal()]);
        });
    }

    @Override protected void onSaveInstanceState(@NonNull Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("home.tab", selectedTab.name());
        scrollPositions[selectedTab.ordinal()] = screen.scroll().getScrollY();
        state.putIntArray("home.scroll", scrollPositions);
    }

    private void buildDevicePage(LinearLayout page) {
        intro(page, "设备管理", "管理桥接连接、手环配置和系统联动。");
        LinearLayout connection = group(page, "连接与管理");
        destination(connection, R.drawable.ic_bridge_link, "连接管理", "检查连接、重新接管或恢复官方管理", MainActivity.connectionIntent(this));
        destination(connection, R.drawable.ic_bridge_battery, "电量与固件", "电量、充电状态、固件版本", OplusDeviceActivity.class);
        destination(connection, R.drawable.ic_bridge_device_card, "系统设备卡", "OPPO 设备入口与已保存的历史", BandDetailsActivity.class);

        LinearLayout device = group(page, "手环设置");
        destination(device, R.drawable.ic_bridge_bell, "消息与提醒", "应用通知名单、来电和勿扰", OplusNotifyActivity.class);
        destination(device, R.drawable.ic_bridge_display, "屏幕与佩戴", "屏幕状态与佩戴方式", OplusDisplayActivity.class);
        destination(device, R.drawable.ic_bridge_band_menu, "手环菜单", "管理手环显示的功能", OplusMenuActivity.class);
        destination(device, R.drawable.ic_bridge_widgets, "小组件", "查看布局与目录、调整顺序", OplusWidgetActivity.class);
        destination(device, R.drawable.ic_bridge_vibration, "振动配置", "查看和调整可用振动预设", OplusVibrationActivity.class);

        LinearLayout support = group(page, "支持");
        destination(support, R.drawable.ic_bridge_settings, "集成与诊断", "OPPO 健康、LSPosed、后台连接和设备日志", OplusAdvancedActivity.class);
    }

    private void buildHealthPage(LinearLayout page) {
        intro(page, "健康记录", "查看手环已同步到本机的数据。");
        LinearLayout today = screen.card(page);
        screen.overline(today, "最近数据");
        healthSummary = screen.bodyText(today, "等待手环同步");
        sleepLine = screen.caption(today, "");
        sleepLine.setVisibility(View.GONE);
        destination(today, R.drawable.ic_bridge_insights, "健康总览", "趋势、活动目标与监测设置", OplusHealthActivity.class);

        LinearLayout records = group(page, "项目详情");
        destination(records, R.drawable.ic_bridge_activity, "心率", "静息心率、记录和监测设置", OplusMetricActivity.intent(this, "heart_rate"));
        destination(records, R.drawable.ic_bridge_blood_oxygen, "血氧", "血氧记录与全天监测", OplusMetricActivity.intent(this, "spo2"));
        destination(records, R.drawable.ic_bridge_sleep, "睡眠", "睡眠记录、分期与手环睡眠模式", OplusSleepActivity.class);
        destination(records, R.drawable.ic_bridge_stress, "压力", "压力趋势与监测设置", OplusMetricActivity.intent(this, "stress"));
    }

    private void buildToolsPage(LinearLayout page) {
        intro(page, "手环工具", "按用途找到要用的功能。");
        LinearLayout time = group(page, "时间与日程");
        destination(time, R.drawable.ic_bridge_alarm, "闹钟", "手机闹钟联动与手环本机闹钟", OplusToolsActivity.alarmIntent(this));
        destination(time, R.drawable.ic_bridge_calendar, "日程提醒与世界时钟", "管理手环上的日程和时区", OplusToolsActivity.scheduleIntent(this));
        LinearLayout daily = group(page, "日常工具");
        destination(daily, R.drawable.ic_bridge_weather, "天气推送", "预览手机天气并发送到手环", OplusToolsActivity.weatherIntent(this));
        destination(daily, R.drawable.ic_bridge_music, "音乐控制", "用手环控制手机播放", OplusToolsActivity.musicIntent(this));
        destination(daily, R.drawable.ic_bridge_locate, "查找设备", "手机与手环互相查找", OplusToolsActivity.findIntent(this));
        destination(daily, R.drawable.ic_bridge_fitness, "运动记录与项目", "查看已同步运动和手环支持的项目", OplusToolsActivity.sportsIntent(this));
    }

    private void intro(LinearLayout page, String title, String detail) {
        screen.displayTitle(page, title);
        screen.caption(page, detail);
    }

    private LinearLayout group(LinearLayout page, String label) {
        screen.heading(page, label);
        return screen.card(page);
    }

    private void destination(LinearLayout group, int icon, String title, String detail, Class<?> target) {
        destination(group, icon, title, detail, new Intent(this, target));
    }

    private void destination(LinearLayout group, int icon, String title, String detail, Intent target) {
        screen.destination(group, icon, title, detail, () -> startActivity(target));
    }


    private void refresh() {
        refresh(true);
    }

    private void refresh(boolean forceSleep) {
        if (deviceTitle == null) return;
        refreshConflict();
        if (!isUnlocked()) {
            deviceTitle.setText("小米手环");
            screen.setChip(deviceStatus, "等待解锁", Tone.NEUTRAL);
            deviceMeta.setText("解锁手机后读取手环状态。");
            healthSummary.setText("解锁手机后读取健康数据。");
            primary.setText("请先解锁手机");
            primary.setEnabled(false);
            sleepKey = null;
            sleepGeneration++;
            sleepLine.setVisibility(TextView.GONE);
            return;
        }
        LocalPrefs state = LocalPrefs.open(this, "band-state");
        boolean registered = new BandStateRepository(this).isRegistered();
        deviceTitle.setText(registered
                ? BandCatalog.displayName(state.getString("modelId", ""), state.getString("name", ""))
                : "等待添加手环");
        connection = BandConnectionStatus.read(this, registered, state.getBoolean("connected", false));
        screen.setChip(deviceStatus, connection.label,
                connection == BandConnectionStatus.CONNECTED ? Tone.ACTIVE : Tone.NEUTRAL);
        primary.setText(switch (connection) {
            case SETUP -> "添加手环";
            case TAKEOVER -> "设置接管";
            case WAITING -> "检查连接";
            case CONNECTED -> "立即同步";
        });
        primary.setEnabled(true);
        int battery = state.getInt("battery", -1);
        long lastSync = state.getLong("lastSyncAtMs", 0);
        long now = System.currentTimeMillis();
        ZoneId zone = ZoneId.systemDefault();
        StringBuilder meta = new StringBuilder();
        if (battery >= 0 && battery <= 100) meta.append("电量 ").append(battery).append('%');
        if (lastSync > 0) {
            if (meta.length() > 0) meta.append("\n");
            meta.append("同步于 ").append(new java.text.SimpleDateFormat("MM-dd HH:mm",
                    java.util.Locale.getDefault()).format(new java.util.Date(lastSync)));
        }
        deviceMeta.setText(meta.length() > 0 ? meta.toString() : "等待首次同步。");
        long todaySteps = BandStateRepository.stepsForLocalDay(state.getLong("stepsToday", -1),
                state.getLong("stepsAtMs", 0), now, zone);
        String heart = recentHeartLabel(state.getInt("heartRate", 0), state.getLong("heartRateAtMs", 0), now, zone);
        String steps = todaySteps >= 0 ? "今日 " + todaySteps + " 步" : "今日暂无步数";
        healthSummary.setText(registered ? steps + (heart.isEmpty() ? "" : "\n" + heart) : "添加手环后即可同步健康数据。");
        var key = new SleepKey(registered ? state.getString("deviceId", "") : "", lastSync);
        if (forceSleep || !key.equals(sleepKey)) {
            if (sleepKey == null || !key.device().equals(sleepKey.device())) sleepLine.setVisibility(TextView.GONE);
            sleepKey = key;
            loadSleep(key.device(), ++sleepGeneration);
        }
    }

    record SleepKey(String device, long lastSync) {}

    static String recentHeartLabel(int value, long atMs, long nowMs, ZoneId zone) {
        if (value <= 0 || atMs <= 0 || atMs > nowMs) return "";
        var sample = java.time.Instant.ofEpochMilli(atMs).atZone(zone);
        var today = java.time.Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate();
        var format = java.time.format.DateTimeFormatter.ofPattern(
                sample.toLocalDate().equals(today) ? "HH:mm" : "MM-dd HH:mm");
        return "最近心率 " + value + " 次/分（" + sample.format(format) + "）";
    }

    private void loadSleep(String device, int generation) {
        if (sleepLine == null) return;
        if (device.isEmpty()) {
            sleepLine.setVisibility(TextView.GONE);
            return;
        }
        if (io == null) io = Executors.newSingleThreadExecutor();
        io.execute(() -> {
            if (generation != sleepGeneration) return;
            String text = "";
            try (HealthRecordStore store = new HealthRecordStore(this)) {
                ZoneId zone = ZoneId.systemDefault();
                long end = System.currentTimeMillis();
                LocalDate first = SleepOverview.firstDay(end, zone);
                long start = first.minusDays(2).atStartOfDay(zone).toInstant().toEpochMilli();
                List<HealthRecord> records = new ArrayList<>();
                records.addAll(store.storedRecords(device, "sleep_interval", start, end));
                records.addAll(store.storedRecords(device, "sleep_stage", start, end));
                var week = SleepOverview.week(OHealthSleepPlan.nights(records, zone), first);
                if (!week.isEmpty()) {
                    var day = week.get(week.size() - 1);
                    var night = SleepOverview.preferred(day);
                    text = (day.mainSession() == null ? "最近一段 " : "最近一夜 ")
                            + duration(night.sleepMinutes()) + (SleepOverview.hasStages(night)
                            ? " · 深睡 " + duration(night.deepMinutes())
                                    + (SleepOverview.includesUnstaged(night) ? " · 部分时段缺少分期" : "")
                            : " · 暂无分期数据");
                }
            } catch (Exception ignored) {
            }
            String value = text;
            runOnUiThread(() -> {
                if (generation != sleepGeneration || isFinishing() || isDestroyed() || sleepLine == null) return;
                sleepLine.setText(value);
                sleepLine.setVisibility(value.isEmpty() ? TextView.GONE : TextView.VISIBLE);
            });
        });
    }

    private static String duration(long minutes) {
        if (minutes <= 0) return "0 分";
        long hours = minutes / 60;
        long rest = minutes % 60;
        if (hours == 0) return rest + " 分";
        return rest == 0 ? hours + " 小时" : hours + " 小时 " + rest + " 分";
    }

    @Override
    protected void onDestroy() {
        if (io != null) io.shutdownNow();
        super.onDestroy();
    }

    private boolean isUnlocked() {
        android.os.UserManager users = getSystemService(android.os.UserManager.class);
        return users == null || users.isUserUnlocked();
    }
}
