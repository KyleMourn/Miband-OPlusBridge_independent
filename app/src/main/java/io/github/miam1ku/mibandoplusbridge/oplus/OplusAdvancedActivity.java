// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.oplus;

import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import io.github.miam1ku.mibandoplusbridge.R;
import io.github.miam1ku.mibandoplusbridge.MainActivity;
import io.github.miam1ku.mibandoplusbridge.assistant.BandVoiceBridge;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import io.github.miam1ku.mibandoplusbridge.BuildConfig;
import io.github.miam1ku.mibandoplusbridge.DeviceLogActivity;
import io.github.miam1ku.mibandoplusbridge.LabActivity;
import io.github.miam1ku.mibandoplusbridge.data.LocalPrefs;
import io.github.miam1ku.mibandoplusbridge.integration.PhoneWeatherSource;
import io.github.miam1ku.mibandoplusbridge.notify.HealthListenerState;
import io.github.miam1ku.mibandoplusbridge.DiagnosticActivity;
import io.github.miam1ku.mibandoplusbridge.service.BandLiveService;
import io.github.miam1ku.mibandoplusbridge.service.OppoHealthIntegration;
import io.github.miam1ku.mibandoplusbridge.ui.BridgeScreen;
import io.github.miam1ku.mibandoplusbridge.ui.BridgeScreen.Tone;

/** LSPosed integration state plus the diagnostic entry points. */
public final class OplusAdvancedActivity extends AppCompatActivity {

    private static final String[] SCOPES = {
        "com.mi.health", "com.heytap.health", "com.heytap.mydevices", "com.coloros.alarmclock", "com.oneplus.deskclock",
        "一加天气（" + PhoneWeatherSource.PACKAGE + "）"
    };

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        BridgeScreen screen = BridgeScreen.attach(this, "集成与诊断", true);

        screen.heading("宿主兼容");
        LinearLayout hostCard = screen.card();
        var host = screen.switchRow(hostCard, "OPPO 健康后台联动", "按需启用宿主通知、设备卡和健康导出。桥接连接走本地通道。");
        host.setChecked(OppoHealthIntegration.enabled(this));
        host.setEnabled(OppoHealthIntegration.available(this));
        host.setOnCheckedChangeListener((button, checked) -> {
            if (checked == OppoHealthIntegration.enabled(this)) return;
            if (OppoHealthIntegration.setEnabled(this, checked)) {
                BandLiveService.reloadOppoHealthIntegration();
                refreshHostStatus(screen);
                refreshHealthStatus();
            }
            else {
                button.setChecked(OppoHealthIntegration.enabled(this));
                android.widget.Toast.makeText(this, "保存中断，请重试。", android.widget.Toast.LENGTH_SHORT).show();
            }
        });

        var voice = screen.switchRow(screen.section("语音助手"), "语音助手桥接",
                "在手环唤醒小爱同学时，唤起手机小布助手或系统语音助手。");
        voice.setChecked(BandVoiceBridge.enabled(this));
        voice.setOnCheckedChangeListener((button, checked) -> {
            if (checked == BandVoiceBridge.enabled(this)) return;
            if (!BandVoiceBridge.setEnabled(this, checked)) {
                button.setChecked(BandVoiceBridge.enabled(this));
                android.widget.Toast.makeText(this, "保存中断，请重试。", android.widget.Toast.LENGTH_SHORT).show();
            }
        });

        screen.heading("LSPosed 集成");
        LinearLayout moduleCard = screen.card();
        screen.overline(moduleCard, "模块");
        screen.title(moduleCard, BuildConfig.APPLICATION_ID);
        hostStatus = screen.bodyText(moduleCard, "");
        refreshHostStatus(screen);
        healthStatus = screen.caption(hostCard, "");
        refreshHealthStatus();
        screen.outlined(moduleCard, "打开 LSPosed 管理器", this::openLsposed);
        LinearLayout scopeCard = screen.card();
        screen.overline(scopeCard, "建议作用域");
        StringBuilder scopes = new StringBuilder();
        for (String scope : SCOPES) scopes.append(scopes.length() == 0 ? "" : "\n").append(scope);
        screen.bodyText(scopeCard, scopes.toString());
        screen.caption(scopeCard, "使用一加系统天气时，勾选一加天气作用域即可；独立天气直接在天气页操作。OPPO 健康后台联动可保持关闭。");

        screen.heading("后台连接");
        var powerCard = screen.card();
        backgroundStatus = screen.bodyText(powerCard, "正在检查后台连接…");
        screen.outlined(powerCard, "打开系统应用设置", this::openAppSettings);
        screen.caption(powerCard, "省电状态来自系统。厂商自启动和熄屏重连需要单独验证。");

        screen.heading("诊断");
        LinearLayout toolsCard = screen.card();
        screen.navRow(toolsCard, "设备日志", () -> startActivity(new Intent(this, DeviceLogActivity.class)));
        screen.navRow(toolsCard, "发送调试日志", this::shareDebugLog);
        if (BuildConfig.DEBUG) screen.navRow(toolsCard, "连接参数与协议采集",
                () -> startActivity(MainActivity.captureIntent(this)));
        screen.navRow(toolsCard, "独立连接诊断", () -> startActivity(new Intent(this, DiagnosticActivity.class)));
        screen.navRow(toolsCard, "协议测试", () -> startActivity(new Intent(this, LabActivity.class)));
        screen.caption(toolsCard, "日常使用无需运行这些排障工具。");

        screen.heading("关于");
        LinearLayout aboutCard = screen.card();
        screen.bodyText(aboutCard, getString(io.github.miam1ku.mibandoplusbridge.R.string.app_name)
                + " " + BuildConfig.VERSION_NAME);
        screen.caption(aboutCard, "桥接直接连接小米手环。OPPO 健康联动可按需开启。\n可在手机控制中心添加「手环」磁贴，快速查看连接。");
        screen.navRow(aboutCard, "使用说明", () -> new MaterialAlertDialogBuilder(this)
                .setTitle("使用说明").setMessage(io.github.miam1ku.mibandoplusbridge.ui.Copy.GUIDE)
                .setPositiveButton("好的", null).show());
    }

    private final Handler main = new Handler(Looper.getMainLooper());

    /** Longest wait for the band log inside the debug export; the device-log screen has no cap. */
    private static final long DEBUG_DEVICE_LOG_WAIT_MINUTES = 5;
    private boolean debugExporting;

    /** Pulls the band's own log once, then zips it with the session trace and shares the bundle. */
    private void shareDebugLog() {
        if (debugExporting) return;
        debugExporting = true;
        var dialogBuilder = new MaterialAlertDialogBuilder(this).setTitle("正在准备调试日志");
        View content = android.view.LayoutInflater.from(dialogBuilder.getContext())
                .inflate(R.layout.dialog_device_log_progress, null, false);
        TextView progressText = content.findViewById(R.id.device_log_progress_status);
        com.google.android.material.progressindicator.LinearProgressIndicator progressBar =
                content.findViewById(R.id.device_log_progress);
        progressText.setText("正在请手环打包并回传日志（可能需要 10–60 秒），稍后一并放进调试包…");
        java.util.concurrent.CompletableFuture<DebugDeviceLog> pulled =
                new java.util.concurrent.CompletableFuture<>();
        androidx.appcompat.app.AlertDialog dialog = dialogBuilder
                .setView(content)
                .setCancelable(false)
                .setNegativeButton("跳过手环日志", (ignored, which) -> {
                    BandLiveService.cancelDeviceLogExport("USER_SKIPPED");
                    pulled.complete(new DebugDeviceLog(null, "USER_SKIPPED"));
                })
                .create();
        dialog.setCanceledOnTouchOutside(false);
        dialog.show();
        io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this, "DEBUG_EXPORT device-log pull");
        BandLiveService.requestDeviceLogExport(this, progress -> main.post(() -> {
            if (isDestroyed() || pulled.isDone() || progress.totalParts() <= 0) return;
            int percent = Math.min(100, progress.currentPart() * 100 / progress.totalParts());
            if (progressBar != null) {
                if (progressBar.isIndeterminate()) {
                    progressBar.setIndeterminate(false);
                    progressBar.setMax(100);
                }
                progressBar.setProgressCompat(percent, io.github.miam1ku.mibandoplusbridge.ui.BridgeMotion.enabled());
            }
            progressText.setText("正在接收手环日志 " + progress.currentPart() + "/"
                    + progress.totalParts() + " 片 · " + percent + "%");
        })).whenComplete((received, failure) -> {
            boolean used = pulled.complete(failure == null
                    ? new DebugDeviceLog(received.file(), "OK")
                    : new DebugDeviceLog(null, debugPullCode(failure)));
            // Skipped or past the wait: the bundle already left, so drop the late copy.
            if (!used && received != null) deleteDeviceLogCopy(received.file());
        });
        pulled.completeOnTimeout(new DebugDeviceLog(null, "WAIT_LIMIT"),
                DEBUG_DEVICE_LOG_WAIT_MINUTES, java.util.concurrent.TimeUnit.MINUTES);
        pulled.thenAcceptAsync(part -> {
            if ("USER_SKIPPED".equals(part.code()) || "WAIT_LIMIT".equals(part.code())) {
                BandLiveService.cancelDeviceLogExport(part.code());
            }
            main.post(() -> {
                if (!isDestroyed() && dialog.isShowing()) progressText.setText("正在打包调试日志…");
            });
            io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this,
                    "DEBUG_EXPORT device-log " + part.code());
            exportDebugBundle(part, dialog);
        });
    }

    private record DebugDeviceLog(java.io.File file, String code) {}

    /** The service fails with a short code such as DEVICE_LOG_DEVICE_BUSY or LIVE_SESSION_REQUIRED. */
    private static String debugPullCode(Throwable failure) {
        Throwable cause = failure;
        while ((cause instanceof java.util.concurrent.CompletionException
                || cause instanceof java.util.concurrent.ExecutionException) && cause.getCause() != null) {
            cause = cause.getCause();
        }
        String message = cause.getMessage();
        if (message != null && message.matches("[A-Z0-9_]{3,64}")) return message;
        return cause.getClass().getSimpleName();
    }

    private static String debugDeviceLogHint(String code) {
        return switch (code) {
            case "OK", "USER_SKIPPED" -> null;
            case "LIVE_SESSION_REQUIRED" -> "调试包已生成。手环连上后再导出，可附带手环日志。";
            case "DEVICE_LOG_RECEIVE_ACTIVE" -> "调试包已生成。设备日志页正在拉取，完成后再导出即可附带。";
            case "WAIT_LIMIT" -> "调试包已生成。手环日志较大，可在「拉取设备日志」页单独拉取。";
            default -> "调试包已生成，手环日志这次留空（" + code + "）。";
        };
    }

    private void exportDebugBundle(DebugDeviceLog part, android.app.Dialog dialog) {
        try {
            java.io.File file = io.github.miam1ku.mibandoplusbridge.data.SessionLog.export(
                    this, part.file(), part.code());
            deleteDeviceLogCopy(part.file());
            Uri uri = androidx.core.content.FileProvider.getUriForFile(this,
                    io.github.miam1ku.mibandoplusbridge.BuildConfig.APPLICATION_ID + ".debuglog", file);
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("application/zip");
            send.putExtra(Intent.EXTRA_STREAM, uri);
            send.putExtra(Intent.EXTRA_SUBJECT, "小米手环桥接调试日志");
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            Intent qq = new Intent(send);
            qq.setPackage("com.tencent.mobileqq");
            main.post(() -> {
                debugExporting = false;
                if (dialog.isShowing()) dialog.dismiss();
                if (isDestroyed()) return;
                String hint = debugDeviceLogHint(part.code());
                if (hint != null) android.widget.Toast.makeText(this, hint,
                        android.widget.Toast.LENGTH_LONG).show();
                if (qq.resolveActivity(getPackageManager()) != null) startActivity(qq);
                else startActivity(Intent.createChooser(send, "发送调试日志"));
            });
        } catch (Exception failure) {
            deleteDeviceLogCopy(part.file());
            main.post(() -> {
                debugExporting = false;
                if (dialog.isShowing()) dialog.dismiss();
                if (!isDestroyed()) android.widget.Toast.makeText(this,
                        "调试日志生成中断，稍后再试一次", android.widget.Toast.LENGTH_SHORT).show();
            });
        }
    }

    /** The pull lands in cache/device-logs/<stamp>/; the zip now holds the only copy we need. */
    private void deleteDeviceLogCopy(java.io.File received) {
        if (received == null) return;
        java.io.File directory = received.getParentFile();
        java.io.File root = new java.io.File(getCacheDir(), "device-logs");
        if (directory == null || !root.equals(directory.getParentFile())) return;
        java.io.File[] files = directory.listFiles();
        if (files != null) {
            for (java.io.File file : files) file.delete();
        }
        directory.delete();
    }

    private TextView backgroundStatus;
    private TextView hostStatus;
    private TextView healthStatus;

    private String healthExtras() {
        var live = getSharedPreferences("live-service", MODE_PRIVATE);
        boolean hostEnabled = io.github.miam1ku.mibandoplusbridge.service.OppoHealthIntegration.enabled(this);
        String host = hostEnabled ? io.github.miam1ku.mibandoplusbridge.ui.Copy.healthHost(live.getString("healthHostStatus", "")) : "";
        String collectionCode = live.getString("healthCollectionStatus", "");
        String collection = !hostEnabled && "HEALTH_OUTBOX_FULL".equals(collectionCode)
                ? "" : io.github.miam1ku.mibandoplusbridge.ui.Copy.healthCollection(collectionCode);
        if (collection.isEmpty()) return host;
        return host.isEmpty() ? collection : host + "\n" + collection;
    }

    private void refreshHealthStatus() {
        String text = healthExtras();
        healthStatus.setText(text);
        healthStatus.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
    }



    private void refreshHostStatus(BridgeScreen screen) {
        boolean enabled = OppoHealthIntegration.enabled(this);
        boolean listening = HealthListenerState.active(this);
        var settings = LocalPrefs.open(this, "notification-settings");
        boolean approved = settings.getBoolean("healthApproved", false);
        String message = !enabled ? "当前使用独立模式，手环由桥接直接管理。"
                : listening ? "OPPO 健康通知通道在线，手环状态以桥接页面为准。"
                : approved ? "OPPO 联动已开启，正在等待宿主连接。"
                : "如需联动，请在 LSPosed 设置 OPPO 健康作用域并重新打开宿主。";
        hostStatus.setText(message);
        screen.setTone(hostStatus, !enabled ? Tone.NEUTRAL : listening ? Tone.POSITIVE : Tone.ATTENTION);
    }

    @Override protected void onResume() {
        super.onResume();
        refreshHealthStatus();
        var power = getSystemService(PowerManager.class);
        String battery = power == null ? "待检查"
                : power.isIgnoringBatteryOptimizations(getPackageName()) ? "已加入例外" : "使用系统省电策略";
        String link = io.github.miam1ku.mibandoplusbridge.service.BandLiveService.notificationSessionId() != 0
                ? "会话在线" : "等待连接";
        backgroundStatus.setText("电池优化：" + battery + "\n桥接会话：" + link);
    }

    private void openAppSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", getPackageName(), null)));
        } catch (ActivityNotFoundException unavailable) {
            android.widget.Toast.makeText(this, "请从系统设置打开桥接应用详情。", android.widget.Toast.LENGTH_SHORT).show();
        }
    }

    private void openLsposed() {
        Intent intent = new Intent(Intent.ACTION_MAIN);
        intent.setClassName("org.lsposed.manager", "org.lsposed.manager.ui.activity.MainActivity");
        try {
            startActivity(intent);
        } catch (ActivityNotFoundException missing) {
            Intent fallback = getPackageManager().getLaunchIntentForPackage("org.lsposed.manager");
            if (fallback == null) {
                new MaterialAlertDialogBuilder(this)
                        .setTitle("请从手机上的 LSPosed 管理器打开模块设置")
                        .setMessage("请从手机上的 LSPosed 管理入口打开模块设置，勾选本应用与作用域后重启宿主。")
                        .setPositiveButton("知道了", null)
                        .show();
            } else {
                startActivity(fallback);
            }
        }
    }
}
