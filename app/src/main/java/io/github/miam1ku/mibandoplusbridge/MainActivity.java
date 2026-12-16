// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge;

import android.Manifest;
import android.app.KeyguardManager;
import android.content.Context;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.UserManager;
import android.provider.Settings;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.appcompat.app.AppCompatActivity;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import io.github.miam1ku.mibandoplusbridge.data.BandCatalog;
import io.github.miam1ku.mibandoplusbridge.data.BandStateRepository;
import io.github.miam1ku.mibandoplusbridge.data.BindingStore;
import io.github.miam1ku.mibandoplusbridge.data.FirstConnection;
import io.github.miam1ku.mibandoplusbridge.data.HealthRecordStore;
import io.github.miam1ku.mibandoplusbridge.data.LocalPrefs;
import io.github.miam1ku.mibandoplusbridge.data.TransportObservation;
import io.github.miam1ku.mibandoplusbridge.integration.CredentialProvider;
import io.github.miam1ku.mibandoplusbridge.integration.DeviceCardProvider;
import io.github.miam1ku.mibandoplusbridge.integration.RootManagers;
import io.github.miam1ku.mibandoplusbridge.protocol.SppDiagnosticClient;
import io.github.miam1ku.mibandoplusbridge.service.BandLiveService;
import io.github.miam1ku.mibandoplusbridge.service.OwnershipController;
import io.github.miam1ku.mibandoplusbridge.ui.BridgeScreen;
import io.github.miam1ku.mibandoplusbridge.ui.BridgeScreen.StepState;
import io.github.miam1ku.mibandoplusbridge.ui.BridgeScreen.Tone;
import io.github.miam1ku.mibandoplusbridge.ui.Copy;
import io.github.miam1ku.mibandoplusbridge.ui.SetupProgress;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

/**
 * Device connection and registration, with setup, permissions and host compatibility controls.
 * Device registration stays independent of connection ownership.
 */
public final class MainActivity extends AppCompatActivity {
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private static final int BLUETOOTH_PERMISSION = 1;
    private static final int FIRST_CONNECTION_PERMISSION = 5;
    enum Change { ADD, RECONNECT, REMOVE, RESTORE }
    private enum Page { SETUP, CONNECTION, IMPORT, CAPTURE }
    private static final String EXTRA_PAGE = "bridge.connection.page";
    private Page page;

    public static Intent addIntent(Context context) { return intent(context, Page.SETUP); }
    public static Intent connectionIntent(Context context) { return intent(context, Page.CONNECTION); }
    private static Intent importIntent(Context context) { return intent(context, Page.IMPORT); }
    public static Intent captureIntent(Context context) { return intent(context, Page.CAPTURE); }

    private static Intent intent(Context context, Page page) {
        return new Intent(context, MainActivity.class).putExtra(EXTRA_PAGE, page.name());
    }

    private BridgeScreen screen;
    // status card
    private TextView deviceName;
    private TextView statusChip;
    private TextView connectionHint;
    private TextView metricsLine;
    private TextView ownershipStatus;
    private Button homePrimary;
    // setup card
    private LinearLayout setupCard;
    private TextView setupTitle;
    private TextView stepRoot;
    private TextView stepImport;
    private TextView stepAdd;
    private TextView primaryHint;
    private Button openRootManager;
    private Button firstConnection;
    private volatile SppDiagnosticClient firstProbe;
    // notices
    private LinearLayout nearbyNotice;
    // management
    private TextView manageHeading;
    private LinearLayout manageCard;
    private Button remove;
    private Button restore;
    // advanced
    private LinearLayout bonded;
    private TextView status;
    private Button open;

    private String selectedAddress = "";
    private String databaseImportNote = "";
    private boolean hostSupported;
    private boolean changingOwnership;
    private boolean versionPromptShown;
    private boolean launchHostAfterOpen;
    private boolean profileAfterRestore;
    private boolean rootGranted;
    private boolean probingRoot;
    private Change pendingPermission;

    /** Open the profile window when this restore task succeeded and the user came in from the capture entry. */
    static boolean openProfileAfterRestore(Change change, boolean restored) {
        return restored && change == Change.RESTORE;
    }

    private final ContentObserver deviceObserver = new ContentObserver(main) {
        @Override public void onChange(boolean selfChange) { refreshDevice(); }
    };
    private final ContentObserver observer = new ContentObserver(main) {
        @Override public void onChange(boolean selfChange) {
            refresh();
            refreshDevice();
        }
    };
    private final Runnable expireRefresh = this::refresh;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        String requested = getIntent().getStringExtra(EXTRA_PAGE);
        boolean registered = new BandStateRepository(this).isRegistered();
        page = Page.CAPTURE.name().equals(requested) && BuildConfig.DEBUG ? Page.CAPTURE
                : Page.IMPORT.name().equals(requested) ? Page.IMPORT
                : Page.SETUP.name().equals(requested) && !registered ? Page.SETUP : Page.CONNECTION;
        screen = BridgeScreen.attach(this, switch (page) {
            case SETUP -> "添加手环";
            case CONNECTION -> "连接管理";
            case IMPORT -> "重新导入绑定";
            case CAPTURE -> "连接参数与协议采集";
        }, true);
        if (page == Page.SETUP) {
            buildNotices();
            buildSetupCard();
            buildImportOptions();
        } else if (page == Page.CONNECTION) {
            buildStatusCard();
            buildNotices();
            buildManagement();
        } else {
            buildNotices();
            var card = screen.card();
            ownershipStatus = screen.bodyText(card, "");
            openRootManager = screen.outlined(card, "打开 Root 管理器", () -> RootManagers.open(this));
            if (page == Page.IMPORT) {
                screen.filled(card, "导入绑定", this::startBindingImport);
                buildImportOptions();
            } else {
                buildCapture();
            }
        }
        getContentResolver().registerContentObserver(CredentialProvider.URI, false, observer);
        getContentResolver().registerContentObserver(DeviceCardProvider.URI, false, deviceObserver);
        refreshDevice();
    }

    // ---- layout ----

    private void buildStatusCard() {
        LinearLayout card = screen.card();
        deviceName = screen.title(card, "小米手环");
        statusChip = screen.chip(card, "正在读取", Tone.NEUTRAL);
        connectionHint = screen.caption(card, "");
        metricsLine = screen.caption(card, "");
        ownershipStatus = screen.bodyText(card, "");
        ownershipStatus.setTextSize(14);
        homePrimary = screen.filled(card, "检查连接", this::runHomePrimary);
        connectionHint.setVisibility(View.GONE);
        metricsLine.setVisibility(View.GONE);
        openRootManager = screen.outlined(card, "打开 Root 管理器", () -> RootManagers.open(this));
    }

    private void buildSetupCard() {
        setupCard = screen.card();
        setupTitle = screen.overline(setupCard, "首次设置");
        stepRoot = screen.stepRow(setupCard, 1, "授权 Root", StepState.CURRENT);
        stepImport = screen.stepRow(setupCard, 2, "导入绑定", StepState.LATER);
        stepAdd = screen.stepRow(setupCard, 3, "登记到桥接", StepState.LATER);
        primaryHint = screen.caption(setupCard, "");
        ownershipStatus = screen.bodyText(setupCard, "");
        ownershipStatus.setVisibility(View.GONE);
        ownershipStatus.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                ownershipStatus.setVisibility(s.toString().isBlank() ? View.GONE : View.VISIBLE);
            }
            @Override public void afterTextChanged(android.text.Editable s) {}
        });
        homePrimary = screen.filled(setupCard, Copy.setupLabel(SetupProgress.Step.ROOT), this::runHomePrimary);
        openRootManager = screen.outlined(setupCard, "打开 Root 管理器", () -> RootManagers.open(this));
        firstConnection = screen.outlined(setupCard, "首次连接（已有配对密钥）", this::startFirstConnection);
        LinearLayout prereq = screen.expander(setupCard, "开始前准备", null);
        screen.caption(prereq, Copy.SETUP_PREREQ);
    }

    private void buildNotices() {
        nearbyNotice = screen.noticeCard(Tone.ATTENTION);
        screen.bodyText(nearbyNotice, "授权附近设备后即可连接手环。");
        screen.filled(nearbyNotice, "授权附近设备", () -> {
            pendingPermission = null;
            requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT}, BLUETOOTH_PERMISSION);
        });
        setShown(nearbyNotice, false);
    }

    private void buildManagement() {
        manageHeading = screen.heading("绑定管理");
        manageCard = screen.card();
        restore = screen.outlined(manageCard, "恢复小米运动健康", () -> changeOwnership(Change.RESTORE));
        remove = screen.dangerOutlined(manageCard, "从桥接移除", () -> new MaterialAlertDialogBuilder(this)
                .setTitle("从桥接移除这只手环？")
                .setMessage("桥接会断开连接。健康历史和加密绑定都会保留，之后可随时重新登记。")
                .setNegativeButton("取消", null)
                .setPositiveButton("移除", (dialog, which) -> changeOwnership(Change.REMOVE))
                .show());
        screen.navRow(manageCard, "重新导入绑定", () -> startActivity(importIntent(this)));
        screen.caption(manageCard, "绑定和健康历史始终保存在本机。");
    }

    private void buildImportOptions() {
        LinearLayout advanced = screen.expander("备用导入方式");
        LinearLayout card = screen.card(advanced);
        screen.caption(card, "本地数据库导入之外，也可在导入窗口开启后，用小米运动健康重新读取已配对手环的绑定。");
        buildBondedSelector(card);
        open = screen.filled(card, "开启导入窗口（120 秒）", () -> {
            if (!hostSupported || !rootGranted) return;
            if (selectedAddress.isBlank()) {
                status.setText("先在上方选择一只已配对设备。");
                return;
            }
            Bundle selected = new Bundle();
            selected.putString("address", selectedAddress);
            action("openWindow", selected);
        });
        open.setEnabled(false);
        screen.outlined(card, "关闭导入窗口", () -> action("closeWindow", null));
        screen.outlined(card, "打开小米运动健康", this::launchMiHealth);
        status = screen.bodyText(card, "正在检查小米运动健康…");
    }

    private void buildCapture() {
        LinearLayout card = screen.section("所选设备的采集");
        buildBondedSelector(card);
        screen.outlined(card, "采集连接参数（120 秒）", this::startProfileCapture);
        screen.outlined(card, "采集协议消息（120 秒）", () -> new MaterialAlertDialogBuilder(this)
                .setTitle("采集所选手环的协议消息")
                .setMessage("消息可能包含通知和健康数据。原始内容保存在本机私有目录，用于本次协议分析。")
                .setNegativeButton("取消", null)
                .setPositiveButton("开始采集", (dialog, which) -> action("openCapture", null))
                .show());
        screen.outlined(card, "关闭采集窗口", () -> action("closeWindow", null));
        screen.outlined(card, "打开小米运动健康", this::launchMiHealth);
        status = screen.bodyText(card, "正在检查小米运动健康…");
    }

    private void buildBondedSelector(LinearLayout card) {
        bonded = new LinearLayout(this);
        bonded.setOrientation(LinearLayout.VERTICAL);
        card.addView(bonded);
        String preselected = getIntent().getStringExtra("deviceAddress");
        if (preselected != null && preselected.matches("[0-9A-F]{2}(:[0-9A-F]{2}){5}")) {
            selectedAddress = preselected;
        }
    }

    private static void setShown(LinearLayout cardInner, boolean shown) {
        View frame = (View) cardInner.getParent();
        (frame == null ? cardInner : frame).setVisibility(shown ? View.VISIBLE : View.GONE);
    }

    // ---- lifecycle ----

    @Override protected void onResume() {
        super.onResume();
        refreshNotices();
        if (page == Page.SETUP) promptHostVersions();
        if (page == Page.CONNECTION && !new BandStateRepository(this).isRegistered() && !needsOfficialRestore()) {
            refreshDevice();
            return;
        }
        if (!rootGranted) requestRoot();
        else continueInit();
    }

    private void continueInit() {
        if (page == Page.SETUP || page == Page.CONNECTION) refreshOwnership();
        refreshDevice();
        refreshBonded();
        if (status == null) return;
        if (hostSupported) refresh();
        else worker.execute(() -> {
            boolean supported = HostIdentity.installed(this, HostIdentity.MI_PACKAGE);
            main.post(() -> {
                if (isDestroyed()) return;
                hostSupported = supported;
                if (open != null) open.setEnabled(supported && rootGranted);
                if (supported) refresh();
                else status.setText("安装小米运动健康并配对手环后，即可使用导入窗口。");
            });
        });
    }

    @Override protected void onDestroy() {
        cancelFirstProbe();
        getContentResolver().unregisterContentObserver(observer);
        getContentResolver().unregisterContentObserver(deviceObserver);
        main.removeCallbacks(expireRefresh);
        worker.shutdown();
        super.onDestroy();
    }

    // ---- notices ----

    private void refreshNotices() {
        if (nearbyNotice == null) return;
        setShown(nearbyNotice, !hasBluetoothPermission());
    }

    // ---- host compatibility ----

    private void promptHostVersions() {
        if (isDestroyed() || versionPromptShown) return;
        ArrayList<HostVersionNotice.Installed> installed = new ArrayList<>();
        for (HostVersionNotice.Expectation expect : HostVersionNotice.EXPECTATIONS) {
            try {
                var info = getPackageManager().getPackageInfo(expect.packageName(), 0);
                installed.add(new HostVersionNotice.Installed(expect.packageName(), info.versionName,
                        info.getLongVersionCode(), true));
            } catch (PackageManager.NameNotFoundException missing) {
                installed.add(new HostVersionNotice.Installed(expect.packageName(), "", 0, false));
            }
        }
        String finger = HostVersionNotice.fingerprint(installed);
        if (finger.isEmpty()) return;
        SharedPreferences prefs = getSharedPreferences("host-version-notice", MODE_PRIVATE);
        if (finger.equals(prefs.getString("dismissed", ""))) return;
        versionPromptShown = true;
        new MaterialAlertDialogBuilder(this)
                .setTitle("建议使用实测版本")
                .setMessage(HostVersionNotice.message(installed))
                .setCancelable(true)
                .setPositiveButton("好的", (dialog, which) -> prefs.edit().putString("dismissed", finger).apply())
                .setOnCancelListener(dialog -> prefs.edit().putString("dismissed", finger).apply())
                .show();
    }

    // ---- root ----

    private void requestRoot() {
        if (worker.isShutdown() || probingRoot || changingOwnership) return;
        probingRoot = true;
        ownershipStatus.setText("正在检查 Root 授权…");
        worker.execute(() -> {
            boolean granted = new OwnershipController(this).probeRoot();
            main.post(() -> {
                if (isDestroyed()) return;
                probingRoot = false;
                rootGranted = granted;
                ownershipStatus.setText(granted ? "Root 权限已授权。"
                        : page == Page.SETUP ? "" : Copy.setupHint(SetupProgress.Step.ROOT));
                updateControls();
                refreshDevice();
                if (granted) continueInit();
            });
        });
    }



    // ---- ownership ----

    private void refreshOwnership() {
        if (worker.isShutdown() || changingOwnership || !rootGranted) return;
        worker.execute(() -> {
            if (!isUnlocked()) return;
            OwnershipController owner = new OwnershipController(this);
            BandStateRepository repository = new BandStateRepository(this);
            String message;
            try {
                boolean registered = repository.isRegistered();
                boolean ready = owner.nativeReady();
                boolean standalone = owner.officialAbsent();
                if (!registered) {
                    BandLiveService.stop(this);
                    if (!SppDiagnosticClient.stopAllAndWait()) {
                        throw new OwnershipController.Failure("DIAGNOSTIC_SOCKET_STILL_ACTIVE");
                    }
                    repository.disconnected();
                }
                if (registered && ready && hasBluetoothPermission()) {
                    BandLiveService.start(this);
                }
                message = !registered
                        ? (needsOfficialRestore()
                                ? standalone ? "可在「连接管理」中清理旧接管状态。"
                                        : "小米运动健康仍在暂停。可以登记设备，或在「连接管理」中恢复小米运动健康。"
                                : "")
                        : ready
                                ? "由桥接管理，连接状态以手环实际响应为准。"
                                : "点「重新接管手环」，确认由桥接接管。";
            } catch (Exception failure) {
                message = repository.isRegistered()
                        ? "设备登记已保留。点「立即同步」再连接一次。"
                        : "请在「连接管理」中检查接管状态后重试。";
            }
            String idle = message;
            main.post(() -> {
                if (isDestroyed()) return;
                ownershipStatus.setText(databaseImportNote.isEmpty() ? idle : databaseImportNote);
                updateControls();
            });
        });
    }

    private void changeOwnership(Change change) {
        changeOwnership(change, false, false, change == Change.ADD);
    }

    private void changeOwnership(Change change, boolean manualSync, boolean queuedSyncNotice, boolean allowTakeover) {
        if (worker.isShutdown() || changingOwnership) return;
        if (!rootGranted) {
            requestRoot();
            return;
        }
        if (!isUnlocked()) {
            ownershipStatus.setText("解锁手机后再管理设备。");
            return;
        }
        changingOwnership = true;
        updateControls();
        ownershipStatus.setText(manualSync ? "正在连接并立即同步…" : "正在处理，请稍候…");
        worker.execute(() -> {
            OwnershipController owner = new OwnershipController(this);
            BandStateRepository repository = new BandStateRepository(this);
            String message;
            boolean registrationSaved = false;
            boolean removalSaved = false;
            boolean officialRestored = false;
            boolean[] syncAccepted = {false};
            try {
                if (change == Change.ADD || change == Change.RECONNECT) {
                    if (!isUnlocked()) throw new IllegalStateException("USER_LOCKED");
                    if (!owner.probeRoot()) throw new OwnershipController.Failure("ROOT_REQUIRED");
                    if (!hasBluetoothPermission()) throw new IllegalStateException("NEARBY_PERMISSION_REQUIRED");
                    if (change == Change.ADD) {
                        repository.registerDevice();
                        registrationSaved = true;
                    }
                    if (!repository.isRegistered()) throw new IllegalStateException("DEVICE_NOT_REGISTERED");
                    if (!owner.nativeReady()) {
                        if (!allowTakeover) throw new IllegalStateException("NATIVE_OWNERSHIP_REQUIRED");
                        BandLiveService.stop(this);
                        if (!SppDiagnosticClient.stopAllAndWait()) {
                            throw new OwnershipController.Failure("DIAGNOSTIC_SOCKET_STILL_ACTIVE");
                        }
                        owner.takeOver();
                    }
                    if (!repository.isRegistered() || !owner.nativeReady()) {
                        throw new IllegalStateException("NATIVE_OWNERSHIP_REQUIRED");
                    }
                    BandLiveService.start(this);
                    String accepted = manualSync
                            ? BandLiveService.requestManualSync(this)
                            : BandLiveService.requestSync(this);
                    if (!"ACCEPTED".equals(accepted)) throw new IllegalStateException(accepted);
                    syncAccepted[0] = true;
                    message = manualSync ? "正在连接并立即同步。" : "设备已登记，正在连接。";
                } else {
                    if (change == Change.REMOVE) {
                        repository.unregisterDevice();
                        removalSaved = true;
                        main.post(this::refreshDevice);
                    }
                    BandLiveService.stop(this);
                    if (!SppDiagnosticClient.stopAllAndWait()) {
                        throw new OwnershipController.Failure("DIAGNOSTIC_SOCKET_STILL_ACTIVE");
                    }
                    repository.disconnected();
                    owner.restoreOfficial();
                    boolean standalone = owner.officialAbsent();
                    officialRestored = change == Change.RESTORE && !standalone;
                    message = standalone ? (change == Change.REMOVE
                            ? "已从桥接移除。绑定和健康历史都已保留。"
                            : "旧接管状态已清理，绑定和健康历史都已保留。")
                            : (change == Change.REMOVE ? "已移除，小米运动健康已恢复。绑定和健康历史都已保留。"
                                    : "小米运动健康已恢复。绑定和健康历史都已保留。");
                }
            } catch (Exception failure) {
                String hint = Copy.ownershipFailure(failureCode(failure));
                if (removalSaved || (change == Change.RESTORE && !repository.isRegistered())) {
                    message = "已移除，小米运动健康待恢复。" + hint;
                } else if (change == Change.REMOVE) {
                    message = "设备仍在登记中，再点一次「从桥接移除」。";
                } else if (registrationSaved || (change == Change.RECONNECT && repository.isRegistered())) {
                    message = "设备登记已保留，连接稍后继续。" + hint;
                } else {
                    message = hint;
                }
            }
            String visible = queuedSyncNotice && syncAccepted[0]
                    ? "当前同步已排队，睡眠保护解除后继续。" : message;
            boolean followProfile = openProfileAfterRestore(change, officialRestored);
            main.post(() -> {
                if (isDestroyed()) return;
                changingOwnership = false;
                ownershipStatus.setText(visible);
                updateControls();
                refreshDevice();
                if (profileAfterRestore && followProfile) {
                    profileAfterRestore = false;
                    startProfileWindow();
                }
            });
        });
    }

    private static String failureCode(Exception failure) {
        return failure instanceof OwnershipController.Failure
                ? ((OwnershipController.Failure) failure).code : failure.getMessage();
    }

    private void requestNative(Change change) {
        if (changingOwnership) return;
        if (!rootGranted) {
            requestRoot();
            return;
        }
        if (!isUnlocked()) {
            ownershipStatus.setText("解锁手机后再管理设备。");
            return;
        }
        if (!hasBluetoothPermission()) {
            pendingPermission = change;
            requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT}, BLUETOOTH_PERMISSION);
            return;
        }
        if (change == Change.RECONNECT) {
            if (new OwnershipController(this).nativeReady()) {
                confirmManualSync(false);
            } else {
                new MaterialAlertDialogBuilder(this)
                        .setTitle("由桥接接管手环？")
                        .setMessage("桥接会暂停小米运动健康，绑定和健康历史会保留。")
                        .setNegativeButton("取消", null)
                        .setPositiveButton("接管", (dialog, which) -> confirmManualSync(true))
                        .show();
            }
            return;
        }
        if (new OwnershipController(this).officialAbsent()) {
            new MaterialAlertDialogBuilder(this).setTitle("登记到桥接？")
                    .setMessage("桥接会使用已保存的绑定和系统蓝牙配对连接手环。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("登记并连接", (dialog, which) -> changeOwnership(change, false, false, false))
                    .show();
            return;
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle("登记到桥接并接管？")
                .setMessage("小米运动健康会暂停，由桥接接管手环。开始前请结束表盘安装、OTA 升级和 NFC 操作。"
                        + "绑定和健康历史都会保留。")
                .setNegativeButton("取消", null)
                .setPositiveButton("登记并接管", (dialog, which) -> changeOwnership(change))
                .show();
    }

    private void confirmManualSync(boolean allowTakeover) {
        if (!BandLiveService.isSleepProtectionWindow(java.time.LocalTime.now().getHour())) {
            changeOwnership(Change.RECONNECT, true, false, allowTakeover);
            return;
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle("立即同步健康记录？")
                .setMessage("当前处于睡眠保护时段。立即同步可能结束手环当前的睡眠文件，"
                        + "导致睡眠图出现短暂清醒。是否仍要同步？")
                .setNegativeButton("等待自动同步", (dialog, which) ->
                        changeOwnership(Change.RECONNECT, false, true, allowTakeover))
                .setPositiveButton("仍然同步", (dialog, which) ->
                        changeOwnership(Change.RECONNECT, true, false, allowTakeover))
                .show();
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == FIRST_CONNECTION_PERMISSION) {
            refreshNotices();
            if (hasBluetoothPermission()) startFirstConnection();
            else ownershipStatus.setText("允许附近设备权限后，再选择已配对手环。");
            return;
        }
        if (requestCode != BLUETOOTH_PERMISSION) return;
        Change requested = pendingPermission;
        pendingPermission = null;
        refreshNotices();
        refreshDevice();
        refreshBonded();
        if (hasBluetoothPermission()) {
            if (requested != null) requestNative(requested);
            else refreshOwnership();
        } else {
            ownershipStatus.setText("授权附近设备后即可添加和连接，已有登记保持原样。");
        }
    }

    private boolean isUnlocked() {
        return getSystemService(UserManager.class).isUserUnlocked()
                && !getSystemService(KeyguardManager.class).isDeviceLocked();
    }

    private boolean hasBluetoothPermission() {
        return checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean needsOfficialRestore() {
        var ownership = LocalPrefs.open(this, "ownership");
        return ownership.getBoolean("ownsDisable", false) || ownership.getBoolean("transitionPending", false);
    }

    // ---- controls ----

    private void updateControls() {
        boolean registered = new BandStateRepository(this).isRegistered();
        SetupProgress progress = readProgress();
        if (setupCard != null) {
            if (progress.showChecklist()) bindChecklist(progress);
            else {
                setupTitle.setText("已登记到桥接");
                screen.setStep(stepRoot, 1, "授权 Root", StepState.DONE);
                screen.setStep(stepImport, 2, "导入绑定", StepState.DONE);
                screen.setStep(stepAdd, 3, "登记到桥接", StepState.DONE);
                primaryHint.setVisibility(View.GONE);
            }
            firstConnection.setVisibility(!progress.hasBinding && !registered ? View.VISIBLE : View.GONE);
            firstConnection.setEnabled(!changingOwnership);
        }
        if (openRootManager != null) {
            openRootManager.setVisibility(!rootGranted && (page != Page.CONNECTION
                    || registered || needsOfficialRestore()) ? View.VISIBLE : View.GONE);
            openRootManager.setEnabled(!probingRoot);
        }
        if (homePrimary != null) {
            homePrimary.setText(page == Page.SETUP && registered ? "完成"
                    : page == Page.CONNECTION && !registered ? "添加手环" : progress.primaryLabel());
            homePrimary.setEnabled(!changingOwnership && (!probingRoot || page == Page.CONNECTION && !registered));
        }
        if (manageCard != null) {
            boolean officialPaused = needsOfficialRestore();
            boolean manage = registered || officialPaused;
            manageHeading.setVisibility(manage ? View.VISIBLE : View.GONE);
            setShown(manageCard, manage);
            remove.setVisibility(registered ? View.VISIBLE : View.GONE);
            remove.setEnabled(!changingOwnership);
            restore.setVisibility(officialPaused ? View.VISIBLE : View.GONE);
            if (officialPaused) restore.setText(new OwnershipController(this).officialAbsent()
                    ? "清理旧接管状态" : "恢复小米运动健康");
            restore.setEnabled(!changingOwnership);
        }
    }

    private SetupProgress readProgress() {
        boolean registered = new BandStateRepository(this).isRegistered();
        JSONObject binding = null;
        try {
            binding = new BindingStore(this).read();
        } catch (Exception ignored) { }
        boolean hasBinding = binding != null;
        boolean hasProfile = hasBinding && TransportObservation.supportsLive(
                TransportObservation.liveProfileForBinding(this, binding), binding.optString("model", ""));
        boolean nativeOwned = false;
        try {
            nativeOwned = new OwnershipController(this).nativeReady();
        } catch (RuntimeException ignored) { }
        boolean accountConfirmed = false;
        try (HealthRecordStore store = new HealthRecordStore(this)) {
            accountConfirmed = store.confirmedAccountHash() != null;
        } catch (Exception ignored) { }
        return new SetupProgress(rootGranted, hasBinding, hasProfile, registered, nativeOwned, accountConfirmed);
    }

    private void bindChecklist(SetupProgress progress) {
        setupTitle.setText("首次设置 · 第 " + progress.visibleIndex() + "/3 步");
        int current = progress.visibleIndex();
        screen.setStep(stepRoot, 1, "授权 Root", stepState(1, current));
        screen.setStep(stepImport, 2, "导入绑定", stepState(2, current));
        screen.setStep(stepAdd, 3, "登记到桥接", stepState(3, current));
        String hint = progress.primaryHint();
        primaryHint.setText(hint);
        primaryHint.setVisibility(hint.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private static StepState stepState(int index, int current) {
        if (index < current) return StepState.DONE;
        return index == current ? StepState.CURRENT : StepState.LATER;
    }

    private void runHomePrimary() {
        var progress = readProgress();
        if (page == Page.CONNECTION && !progress.registered) {
            startActivity(addIntent(this));
            return;
        }
        if (changingOwnership || probingRoot) return;
        if (page == Page.SETUP && progress.registered) {
            finish();
            return;
        }
        if (progress.requiresTakeover()) {
            requestNative(Change.RECONNECT);
            return;
        }
        switch (progress.current()) {
            case ROOT -> requestRoot();
            case IMPORT -> startBindingImport();
            case PROFILE -> startProfileCapture();
            case ADD -> requestNative(Change.ADD);
            case DONE -> requestNative(Change.RECONNECT);
        }
    }

    // ---- status card ----

    private void refreshDevice() {
        if (isDestroyed() || worker.isShutdown()) return;
        updateControls();
        refreshNotices();
        if (deviceName == null) return;
        if (!isUnlocked()) {
            deviceName.setText("小米手环");
            screen.setChip(statusChip, "解锁后显示", Tone.NEUTRAL);
            setOptionalCaption(connectionHint, "解锁手机后显示手环信息。");
            metricsLine.setVisibility(View.GONE);
            return;
        }
        var state = LocalPrefs.open(this, "band-state");
        if (new BandStateRepository(this).isRegistered()) {
            deviceName.setText(safeIdentity(
                    BandCatalog.displayName(state.getString("modelId", ""), state.getString("name", "")),
                    "已登记手环"));
            var connection = io.github.miam1ku.mibandoplusbridge.ui.BandConnectionStatus
                    .read(this, true, state.getBoolean("connected", false));
            screen.setChip(statusChip, connection.label,
                    connection == io.github.miam1ku.mibandoplusbridge.ui.BandConnectionStatus.CONNECTED
                            ? Tone.POSITIVE : Tone.NEUTRAL);
            setOptionalCaption(connectionHint, switch (connection) {
                case CONNECTED -> "";
                case TAKEOVER -> "确认接管后，桥接会连接手环。";
                default -> Copy.offlineReason(liveStatus());
            });
            setOptionalCaption(metricsLine, metricsText(state));
            return;
        }
        deviceName.setText("小米手环");
        screen.setChip(statusChip, "待添加", Tone.NEUTRAL);
        setOptionalCaption(connectionHint, "");
        try {
            JSONObject binding = new BindingStore(this).read();
            setOptionalCaption(metricsLine, binding == null
                    ? "导入绑定后即可登记手环。" : "绑定已导入，点「登记到桥接」即可连接。");
        } catch (Exception unavailable) {
            setOptionalCaption(metricsLine, "解锁手机后显示绑定信息，已有数据都在。");
        }
    }

    private static String metricsText(LocalPrefs state) {
        int battery = state.getInt("battery", -1);
        long lastSync = state.getLong("lastSyncAtMs", 0);
        String batteryText = battery >= 0 && battery <= 100 ? "电量 " + battery + "%" : "";
        String syncText = lastSync > 0
                ? "同步于 " + java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM,
                        java.text.DateFormat.SHORT).format(new java.util.Date(lastSync))
                : "";
        if (batteryText.isEmpty()) return syncText;
        if (syncText.isEmpty()) return batteryText;
        return batteryText + " · " + syncText;
    }

    private String liveStatus() {
        java.io.File file = new java.io.File(getNoBackupFilesDir(), "live-status.txt");
        if (file.isFile() && file.length() > 0 && file.length() < 256) {
            try (java.io.FileInputStream in = new java.io.FileInputStream(file)) {
                byte[] bytes = new byte[(int) file.length()];
                int n = in.read(bytes);
                if (n > 0) return new String(bytes, 0, n, java.nio.charset.StandardCharsets.UTF_8).trim();
            } catch (Exception ignored) { }
        }
        return "";
    }

    private static void setOptionalCaption(TextView view, String value) {
        boolean show = value != null && !value.isBlank();
        view.setVisibility(show ? View.VISIBLE : View.GONE);
        view.setText(show ? value : "");
    }

    private static String safeIdentity(String value, String fallback) {
        String clean = value == null ? "" : value.replaceAll("[\\p{Cntrl}\\p{Cf}]", "").trim();
        return clean.isEmpty() || clean.length() > 80 ? fallback : clean;
    }

    // ---- credential provider ----

    private void action(String method, Bundle arguments) {
        if (isDestroyed() || worker.isShutdown()) return;
        worker.execute(() -> {
            try {
                Bundle response = getContentResolver().call(CredentialProvider.URI, method, null, arguments);
                main.post(() -> {
                    if (isDestroyed()) return;
                    show(response);
                    if ("openWindow".equals(method) || "openDiagnostics".equals(method) || "openCapture".equals(method)) {
                        main.removeCallbacks(expireRefresh);
                        main.postDelayed(expireRefresh, 120_100);
                    }
                });
            } catch (RuntimeException rejected) {
                main.post(() -> {
                    if (!isDestroyed()) status.setText("解锁手机、核对所选设备后再点一次。");
                });
            }
        });
    }

    private void refresh() { if (status != null) action("status", null); }

    private void show(Bundle response) {
        if (response == null) {
            status.setText("导入服务正在启动，稍后再点一次。");
            return;
        }
        String code = response.getString("status", "CREDENTIAL_STORAGE_FAILED");
        String text = Copy.importResult(code, response.getString("model", ""),
                response.getString("productId", ""), response.getString("firmware", ""));
        String observation = response.getString("transportObservation", "");
        if (!observation.isBlank()) text += "\n连接参数（仅观察）：\n" + observation;
        if (response.getBoolean("diagnosticOpen", false)) text += "\n连接参数采集窗口开启中。";
        if (response.getBoolean("captureOpen", false)) text += "\n协议消息采集窗口开启中。";
        String captureFile = response.getString("captureFile", "");
        if (!captureFile.isBlank()) text += "\n采集记录：" + response.getInt("captureRecords")
                + "，字节：" + response.getLong("captureBytes") + "\n文件：" + captureFile;
        String captureError = response.getString("captureError", "");
        if (!captureError.isBlank()) text += "\n采集中断：" + captureError;
        status.setText(text);
        if ("IMPORT_WINDOW_OPEN".equals(code) || "DIAGNOSTIC_WINDOW_OPEN".equals(code)) {
            ownershipStatus.setText(text);
            if (launchHostAfterOpen) {
                launchHostAfterOpen = false;
                if (hostSupported) launchMiHealth();
            }
        }
    }

    private void launchMiHealth() {
        Intent launch = getPackageManager().getLaunchIntentForPackage(HostIdentity.MI_PACKAGE);
        if (launch == null) {
            String text = "在桌面打开小米运动健康，确认它已安装并启用。";
            status.setText(text);
            ownershipStatus.setText(text);
            return;
        }
        startActivity(launch);
    }

    // ---- bonded devices (advanced) ----

    private void refreshBonded() {
        if (bonded == null) return;
        bonded.removeAllViews();
        if (!hasBluetoothPermission()) {
            screen.caption(bonded, "授权附近设备后，这里会列出已配对设备。");
            return;
        }
        BluetoothAdapter adapter = getSystemService(BluetoothManager.class).getAdapter();
        if (adapter == null) {
            screen.caption(bonded, "这台手机需要蓝牙才能连接手环。");
            return;
        }
        java.util.Set<BluetoothDevice> devices;
        try {
            devices = adapter.getBondedDevices();
        } catch (SecurityException denied) {
            screen.caption(bonded, "授权附近设备后，这里会列出已配对设备。");
            return;
        }
        if (devices == null || devices.isEmpty()) {
            screen.caption(bonded, "在系统蓝牙设置中配对手环后，它会出现在这里。");
            return;
        }
        screen.caption(bonded, "选择已配对设备");
        java.util.List<BluetoothDevice> listed = sortedBonded(devices);
        preferXiaomiWearable(listed);
        for (BluetoothDevice device : listed) {
            String mac = device.getAddress() == null ? "" : device.getAddress().toUpperCase(java.util.Locale.ROOT);
            String name = BandCatalog.displayName(null, device.getName());
            boolean chosen = !mac.isBlank() && mac.equals(selectedAddress);
            Button choice = screen.outlined(bonded, (chosen ? "✓ " : "") + name, () -> {
                selectedAddress = mac;
                refreshBonded();
            });
            choice.setEnabled(!chosen);
        }
    }

    private static java.util.List<BluetoothDevice> sortedBonded(java.util.Set<BluetoothDevice> devices) {
        ArrayList<BluetoothDevice> listed = new ArrayList<>(devices);
        listed.sort(Comparator.comparing((BluetoothDevice device) -> !BandCatalog.looksLikeXiaomiWearable(device.getName()))
                .thenComparing(device -> BandCatalog.displayName(null, device.getName()),
                        String.CASE_INSENSITIVE_ORDER));
        return listed;
    }

    private void preferXiaomiWearable(java.util.List<BluetoothDevice> devices) {
        if (!selectedAddress.isBlank()) return;
        String onlyBand = null;
        int bands = 0;
        for (BluetoothDevice device : devices) {
            if (!BandCatalog.looksLikeXiaomiWearable(device.getName())) continue;
            String mac = device.getAddress();
            if (mac == null || mac.isBlank()) continue;
            bands++;
            onlyBand = mac.toUpperCase(java.util.Locale.ROOT);
        }
        if (bands == 1) {
            selectedAddress = onlyBand;
            return;
        }
        if (devices.size() != 1) return;
        String only = devices.get(0).getAddress();
        if (only != null) selectedAddress = only.toUpperCase(java.util.Locale.ROOT);
    }

    // ---- first connection with independently provisioned credentials ----

    private void startFirstConnection() {
        if (changingOwnership || worker.isShutdown()) return;
        if (!isUnlocked()) {
            ownershipStatus.setText("解锁手机后再设置手环。");
            return;
        }
        if (!hasBluetoothPermission()) {
            requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT}, FIRST_CONNECTION_PERMISSION);
            return;
        }
        try {
            new OwnershipController(this).requireFirstConnection();
            new BindingStore(this).requireFirstSlot();
            BluetoothManager bluetooth = getSystemService(BluetoothManager.class);
            BluetoothAdapter adapter = bluetooth == null ? null : bluetooth.getAdapter();
            if (adapter == null) {
                ownershipStatus.setText("请在支持蓝牙的手机上试用。");
                return;
            }
            var devices = adapter.isEnabled() ? sortedBonded(adapter.getBondedDevices()) : new ArrayList<BluetoothDevice>();
            String[] labels = devices.stream().map(device -> {
                String name = device.getName();
                String mac = device.getAddress();
                return (name == null || name.isBlank() ? "蓝牙设备" : name) + " · " + mac;
            }).toArray(String[]::new);
            var dialog = new MaterialAlertDialogBuilder(this).setTitle("选择已配对的小米或 REDMI 穿戴设备")
                    .setNegativeButton("取消", null)
                    .setNeutralButton("系统蓝牙设置", (d, w) -> {
                        try { startActivity(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS)); }
                        catch (android.content.ActivityNotFoundException unavailable) {
                            ownershipStatus.setText("请手动打开系统蓝牙设置。");
                        }
                    });
            if (devices.isEmpty()) dialog.setMessage("先在系统蓝牙里配对手表或手环，再回到这里。随后还需输入已有的小米绑定密钥。");
            else dialog.setItems(labels, (d, w) -> showFirstModel(devices.get(w)));
            dialog.show();
        } catch (Exception failure) {
            ownershipStatus.setText(Copy.firstConnectionFailure(failureCode(failure)));
        }
    }

    private void showFirstModel(BluetoothDevice device) {
        int type = device.getType();
        var models = FirstConnection.modelsForTransport(type != BluetoothDevice.DEVICE_TYPE_LE,
                type != BluetoothDevice.DEVICE_TYPE_CLASSIC);
        String[] labels = models.stream().map(model -> BandCatalog.displayName(model, "") + " · " + model)
                .toArray(String[]::new);
        new MaterialAlertDialogBuilder(this).setTitle("选择准确型号（新增机型待实测）")
                .setItems(labels, (d, w) -> enterFirstCredentials(device.getAddress(), models.get(w)))
                .setNegativeButton("取消", null).show();
    }

    private void enterFirstCredentials(String address, String model) {
        var fields = new LinearLayout(this);
        fields.setOrientation(LinearLayout.VERTICAL);
        var region = new android.widget.EditText(this);
        region.setHint("密钥对应的地区代码，如 CN");
        region.setSingleLine(true);
        region.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(2)});
        fields.addView(region);
        var key = new android.widget.EditText(this);
        key.setHint("该设备的绑定密钥（32 位十六进制或 Base64）");
        key.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        key.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(128)});
        key.setSaveEnabled(false);
        key.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        fields.addView(key);
        var dialog = new MaterialAlertDialogBuilder(this).setTitle("验证绑定密钥")
                .setMessage("请输入该设备已有的绑定密钥，验证全程在本机完成。")
                .setView(fields).setNegativeButton("取消", null).setPositiveButton("验证并保存", null).create();
        dialog.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
        dialog.setOnDismissListener(d -> key.getText().clear());
        dialog.show();
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener(v -> {
            try {
                var candidate = FirstConnection.candidate(address, model, region.getText().toString(), key.getText().toString());
                dialog.dismiss();
                verifyFirstConnection(candidate);
            } catch (Exception invalid) {
                String code = failureCode(invalid);
                if ("BINDING_REGION".equals(code)) region.setError(Copy.firstConnectionFailure(code));
                else key.setError(Copy.firstConnectionFailure(code));
            }
        });
    }

    private void verifyFirstConnection(JSONObject candidate) {
        if (changingOwnership || worker.isShutdown()) return;
        changingOwnership = true;
        databaseImportNote = "";
        updateControls();
        var probe = new SppDiagnosticClient(this, code -> {});
        firstProbe = probe;
        var waiting = new MaterialAlertDialogBuilder(this).setTitle("正在验证连接")
                .setMessage("请让手表或手环靠近手机。验证通过后才保存绑定。")
                .setNegativeButton("取消", (d, w) -> cancelFirstProbe()).create();
        waiting.setOnCancelListener(d -> cancelFirstProbe());
        waiting.show();
        worker.execute(() -> {
            SppDiagnosticClient.Result verified = null;
            String failure = null;
            try (probe) {
                if (firstProbe == probe) verified = probe.verifyFirstConnection(candidate);
            } catch (Exception rejected) {
                failure = failureCode(rejected);
            }
            var result = verified;
            var reason = failure;
            main.post(() -> {
                if (isDestroyed()) return;
                boolean cancelled = firstProbe != probe;
                firstProbe = null;
                waiting.dismiss();
                changingOwnership = false;
                if (cancelled) ownershipStatus.setText("已取消验证，绑定保持原样。");
                else if (result == null) ownershipStatus.setText(Copy.firstConnectionFailure(reason));
                else {
                    try {
                        if (!isUnlocked()) throw new IllegalStateException("USER_LOCKED");
                        new OwnershipController(this).requireFirstConnection();
                        candidate.put("firmware", result.firmware());
                        new BindingStore(this).saveFirst(candidate);
                        databaseImportNote = rootGranted ? "设备认证通过，绑定已保存。点「登记到桥接」完成设置。"
                                : "设备认证通过，绑定已保存。授权 Root 后再登记到桥接。";
                        ownershipStatus.setText(databaseImportNote);
                        getContentResolver().notifyChange(CredentialProvider.URI, null);
                    } catch (Exception rejected) {
                        ownershipStatus.setText(Copy.firstConnectionFailure(failureCode(rejected)));
                    }
                }
                refreshDevice();
            });
        });
    }

    private void cancelFirstProbe() {
        var probe = firstProbe;
        firstProbe = null;
        if (probe != null) probe.close();
    }

    // ---- database import ----

    private void startBindingImport() {
        if (changingOwnership) return;
        if (!rootGranted) {
            requestRoot();
            return;
        }
        if (!isUnlocked()) {
            ownershipStatus.setText("解锁手机后再导入绑定。");
            return;
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle("导入绑定？")
                .setMessage("用 root 读取小米运动健康本地数据库中的手环密钥。全程在本机完成，密钥保存在本应用的私有目录里。")
                .setNegativeButton("取消", null)
                .setPositiveButton("读取", (dialog, which) -> importFromDatabase(selectedAddress))
                .show();
    }

    private void importFromDatabase(String address) {
        if (worker.isShutdown()) return;
        databaseImportNote = "";
        ownershipStatus.setText("正在读取本地数据库…");
        worker.execute(() -> {
            Bundle selected = new Bundle();
            if (address != null && !address.isBlank()) selected.putString("address", address);
            Bundle response;
            try {
                response = getContentResolver().call(CredentialProvider.URI, "importFromDatabase", null, selected);
            } catch (RuntimeException rejected) {
                response = null;
            }
            Bundle shown = response;
            main.post(() -> {
                if (isDestroyed()) return;
                if (shown != null && "MULTIPLE_BANDS".equals(shown.getString("status"))) {
                    chooseDatabaseBand(shown.getStringArray("choices"));
                    return;
                }
                show(shown);
                databaseImportNote = status.getText().toString();
                ownershipStatus.setText(databaseImportNote);
                updateControls();
                refreshDevice();
            });
        });
    }

    private void chooseDatabaseBand(String[] choices) {
        if (choices == null || choices.length == 0) {
            ownershipStatus.setText(Copy.importResult("NO_BAND_KEY", "", "", ""));
            return;
        }
        String[] labels = new String[choices.length];
        String[] addresses = new String[choices.length];
        for (int index = 0; index < choices.length; index++) {
            String[] parts = choices[index].split("\t", 3);
            addresses[index] = parts.length > 0 ? parts[0] : "";
            String model = parts.length > 1 ? parts[1] : "";
            String name = parts.length > 2 ? parts[2] : "";
            labels[index] = BandCatalog.displayName(model, name);
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle("选择要导入的手环")
                .setItems(labels, (dialog, which) -> importFromDatabase(addresses[which]))
                .show();
    }

    // ---- connection profile capture (debug) ----

    private void startProfileCapture() {
        if (changingOwnership) return;
        if (!rootGranted) {
            requestRoot();
            return;
        }
        if (!isUnlocked()) {
            ownershipStatus.setText("解锁手机后再采集连接参数。");
            return;
        }
        if (!hostSupported) {
            ownershipStatus.setText("安装小米运动健康并配对手环后，即可采集连接参数。");
            return;
        }
        if (needsOfficialRestore()) {
            new MaterialAlertDialogBuilder(this)
                    .setTitle("先恢复官方管理")
                    .setMessage("采集连接参数时要用到小米运动健康。先恢复官方管理，随后会打开采集窗口。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("恢复", (dialog, which) -> {
                        profileAfterRestore = true;
                        changeOwnership(Change.RESTORE);
                    })
                    .show();
            return;
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle("采集连接参数？")
                .setMessage("将开启 120 秒采集窗口，随后打开小米运动健康。点开这只手环，让它重新连上。")
                .setNegativeButton("取消", null)
                .setPositiveButton("开始采集", (dialog, which) -> startProfileWindow())
                .show();
    }

    private void startProfileWindow() {
        launchHostAfterOpen = true;
        action("openDiagnostics", null);
    }
}
