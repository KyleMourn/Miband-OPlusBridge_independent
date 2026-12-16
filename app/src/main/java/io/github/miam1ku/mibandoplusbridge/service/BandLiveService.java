// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.service;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.os.IBinder;
import io.github.miam1ku.mibandoplusbridge.data.BandStateRepository;
import io.github.miam1ku.mibandoplusbridge.protocol.LiveCommandQueue;
import io.github.miam1ku.mibandoplusbridge.protocol.SppDiagnosticClient;
import io.github.miam1ku.mibandoplusbridge.protocol.BandMonitorReadback;
import io.github.miam1ku.mibandoplusbridge.protocol.BandMenuLayout;
import io.github.miam1ku.mibandoplusbridge.protocol.BandMiscSettings;
import io.github.miam1ku.mibandoplusbridge.protocol.BandSystemSettingsCommand;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto;
import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** Keeps one authenticated SPP session for the whole NATIVE ownership period and reconnects after the link drops. */
public final class BandLiveService extends Service {
    private static final String ACTION_SYNC = "io.github.miam1ku.mibandoplusbridge.SYNC";
    private static final String ACTION_REPAIR = "io.github.miam1ku.mibandoplusbridge.REPAIR";
    private static final long PENDING_MANUAL_SYNC_TTL_MS = 30_000L;
    private static final long MANUAL_SYNC_OVERRIDE_TTL_MS = 60_000L;
    private static volatile BandLiveService instance;
    private static volatile long pendingManualSyncAtMs;
    private static final Object DEVICE_LOG_LOCK = new Object();
    private static volatile io.github.miam1ku.mibandoplusbridge.protocol.XiaomiMassReceive deviceLogReceiver;
    private static volatile boolean diagnosticPaused;
    private volatile java.util.concurrent.CountDownLatch stopped = new java.util.concurrent.CountDownLatch(0);
    private final java.util.concurrent.CountDownLatch destroyed = new java.util.concurrent.CountDownLatch(1);
    private final java.util.concurrent.ScheduledExecutorService coordinator =
            Executors.newSingleThreadScheduledExecutor(r -> new Thread(r, "OplusBandCoordinator"));
    private volatile io.github.miam1ku.mibandoplusbridge.protocol.LiveCommandQueue commands;
    private LiveHistorySync historySync;
    private volatile boolean syncRequested;
    private final AtomicBoolean manualSyncRequested = new AtomicBoolean();
    private final AtomicBoolean monitorWriteBusy = new AtomicBoolean();
    private final AtomicBoolean menuWriteBusy = new AtomicBoolean();
    private final AtomicBoolean vibrationWriteBusy = new AtomicBoolean();
    private final AtomicBoolean miscWriteBusy = new AtomicBoolean();
    private volatile long manualSyncRequestedAtMs;
    private volatile boolean realtimeStatsStopPending;
    /** Last sign of life from the supervisor. ColorOS freezing the process, or a dead worker
     *  thread, used to leave the service foreground on 「正在连接手环」 for hours with no retry. */
    private volatile long supervisorBeatMs;
    private static final long SUPERVISOR_STALL_MS = 180_000L;
    private long nextBatteryAt;
    // Unlike the coordinator tick, the health deadline counts time spent in device suspend.
    private long nextHealthAtElapsedMs;
    private long nextWeatherAt;
    /** Daytime idle cadence. Night history requests are deliberately much less frequent. */
    private static final long IDLE_POLL_MINUTES = 30;
    private static final long NIGHT_POLL_MINUTES = 120;
    private static final int NIGHT_START_HOUR = 22;
    private static final int NIGHT_END_HOUR = 8;
    private static final int NIGHT_HARD_END_HOUR = 14;
    private static final long QUIET_STEPS_MINUTES = 60;
    private static final long QUIET_SAMPLE_MAX_AGE_MINUTES = 90;
    private static final long QUIET_WAKE_STEPS = 30;
    private static final long NIGHT_STATS_REFRESH_MINUTES = 60;
    private static final int AWAKE_CONFIRM_SAMPLES = 2;
    private static final int SLEEP_STATE_MISS_LIMIT = 2;
    /** A band sleep report older than this is re-asked before any history request. */
    private static final long SLEEP_STATE_FRESH_MINUTES = 5;
    /** Second AWAKE sample during the late hold; the first is often minutes after waking. */
    private static final long LATE_AWAKE_CONFIRM_SECONDS = 60;
    private static final long DAY_ASLEEP_DEFER_HOURS = 3;
    private static final long NIGHT_RESTART_COOLDOWN_MINUTES = 60;
    private static final String LIVE_PREFS = "live-service";
    private static final String LAST_NIGHT_FLUSH = "lastNightFlushAtMs";
    private static final String WAKE_CATCHUP_DATE = "wakeCatchupDate";
    /**
     * The band reports the level itself and only pushes a change when its own counter moves, so
     * the phone copy is whatever the last request returned. The idle session is already up, and
     * one 4-byte request costs no extra link, so ask more often than the file list.
     */
    private static final long BATTERY_POLL_MINUTES = 10;
    /**
     * Sleep is tracked independently from the music feature. History file lists close the band's
     * open sleep file, so that request must never run until the band is known to be awake.
     */
    private static final long SLEEP_STATE_POLL_MINUTES = 5;
    private static final long INITIAL_HISTORY_SYNC_WAIT_SECONDS = 20;
    private static final long REALTIME_STATS_TIMEOUT_SECONDS = 30;
    /** 8/45 opens the band's live-stats stream. The band measures heart rate while that stream runs, so only the first snapshot is kept. */
    private static final int REALTIME_STATS_START = 45;
    /** 8/46 stops the live stream after the first snapshot. */
    private static final int REALTIME_STATS_STOP = 46;
    private WeatherSync weatherSync;
    private WorkoutGpsBridge workoutGps;
    private volatile boolean gpsForegroundActive;
    private final android.location.LocationListener workoutLocationListener = this::onWorkoutLocation;
    private HealthReplay healthReplay;
    private io.github.miam1ku.mibandoplusbridge.assistant.BandVoiceBridge voiceBridge;
    private volatile long sessionEpoch;
    private static final java.util.concurrent.atomic.AtomicLong SESSION_IDS = new java.util.concurrent.atomic.AtomicLong();
    private io.github.miam1ku.mibandoplusbridge.notify.PhoneCallMonitor calls;
    private static final String HEALTH_PACKAGE = "com.heytap.health";
    private static final android.content.ComponentName HEALTH_SERVICE = new android.content.ComponentName(
            HEALTH_PACKAGE, "com.heytap.health.rpc.host.HealthRpcMsgService");
    private final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
    private volatile boolean healthBound;
    private final android.content.ServiceConnection healthConnection = new android.content.ServiceConnection() {
        @Override public void onServiceConnected(android.content.ComponentName name, IBinder binder) {
            if (!OppoHealthIntegration.enabled(BandLiveService.this)) {
                unbindHealthHost();
                healthHostStatus("DISABLED");
                return;
            }
            healthHostStatus("READY");
        }
        @Override public void onServiceDisconnected(android.content.ComponentName name) {
            healthHostStatus("UNAVAILABLE");
        }
        @Override public void onBindingDied(android.content.ComponentName name) {
            unbindHealthHost();
            healthHostStatus("UNAVAILABLE");
            reviveHealth();
        }
        @Override public void onNullBinding(android.content.ComponentName name) {
            unbindHealthHost();
            healthHostStatus("UNAVAILABLE");
        }
    };
    private static final String CHANNEL = "band-live";
    private static final io.github.miam1ku.mibandoplusbridge.notify.NotifyDedupe NOTIFICATIONS =
            new io.github.miam1ku.mibandoplusbridge.notify.NotifyDedupe();
    private static final io.github.miam1ku.mibandoplusbridge.notify.NotifyReplay HELD_NOTIFICATIONS =
            new io.github.miam1ku.mibandoplusbridge.notify.NotifyReplay();
    static final long HELD_EXPIRE_INTERVAL_MS = 5_000L;
    private final HeldExpiryScheduler heldExpiry = new HeldExpiryScheduler(
            coordinator, HELD_NOTIFICATIONS::size, this::expireHeld, HELD_EXPIRE_INTERVAL_MS);
    private final io.github.miam1ku.mibandoplusbridge.notify.NotifyCoalescer notifyCoalescer =
            new io.github.miam1ku.mibandoplusbridge.notify.NotifyCoalescer();
    private final NotificationFlushTimer notificationFlush = new NotificationFlushTimer(coordinator,
            notifyCoalescer::nextDueAtMs, android.os.SystemClock::elapsedRealtime, () -> this.stopRequested,
            this::flushCoalescedNotifications,
            () -> notifyCoalescer.failAll(new IllegalStateException("NOTIFICATION_SESSION_UNAVAILABLE")));
    private final java.util.ArrayDeque<String> iconPackages = new java.util.ArrayDeque<>();
    private final AtomicBoolean iconUploadBusy = new AtomicBoolean();
    private volatile String iconPackage;
    private static final int NOTICE = 7;
    private static final long INITIAL_BACKOFF_MS = 3_000;
    private static final long MAX_BACKOFF_MS = 30_000;
    /** Config errors stay in this process. Exiting is what makes health launch the app. */
    private static final long QUIET_BACKOFF_MS = 120_000;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "OplusBandLive");
        thread.setDaemon(false);
        return thread;
    });
    private final AtomicBoolean running = new AtomicBoolean();
    private final Object stopLock = new Object();
    private volatile boolean stopRequested;
    private volatile long lastDndSentNanos;
    private int lastDndFilter = Integer.MIN_VALUE;
    private long dndSyncAtNanos;
    private final Object dndSyncLock = new Object();
    private Runnable dndRulesAgain;
    private volatile boolean dndPushPhone;
    private volatile boolean dndBandKnown;
    private volatile boolean dndBandOn;
    private final java.util.concurrent.atomic.AtomicBoolean dndAdopted = new java.util.concurrent.atomic.AtomicBoolean();
    /** The band's own 同步手机勿扰 switch. Off is the user's choice there, and it outlives a link. */
    private final io.github.miam1ku.mibandoplusbridge.notify.BandDndSync dndSync =
            new io.github.miam1ku.mibandoplusbridge.notify.BandDndSync();
    private static final String FEATURES = "features";
    private static final String DND_SYNC_OFF_KEY = "dndSyncOff";
    private static final String WORKOUT_GPS_KEY = "workoutPhoneGps";
    /** A band that does not answer subtype 14 still gets the mirror, just this much later. */
    private static final long DND_ASK_FALLBACK_MS = 1_500;
    /** Last value written to prefs, so a reply from every mirror does not hit the disk. */
    private volatile Boolean dndSyncStored;
    private final io.github.miam1ku.mibandoplusbridge.notify.SleepMusic sleepMusic =
            new io.github.miam1ku.mibandoplusbridge.notify.SleepMusic();
    private volatile boolean sleepPauseOn;
    private volatile long sleepArmedAtMs = Long.MAX_VALUE;
    private volatile Boolean bandAsleep;
    /** Elapsed-realtime timestamp of the last 2/78 or 2/79 report behind {@link #bandAsleep}. */
    private volatile long bandAsleepAtElapsedMs = -1;
    /** First deferral of the pending pull; -1 when nothing is held. */
    private volatile long historyDeferredSinceElapsedMs = -1;
    private volatile boolean sleepStateUnsupported;
    private int sleepStateMisses;
    // Coordinator only. A queued history check and a regular poll must not count the same miss twice.
    private io.github.miam1ku.mibandoplusbridge.protocol.LiveCommandQueue sleepProbeQueue;
    private long sleepReportSerial;
    private volatile boolean waitingForInitialSleepState;
    private volatile boolean historySyncPending;
    /** Last deferred verdict written to the session log; identical repeats are dropped. */
    private volatile String lastHistoryDeferLine;
    private volatile boolean pendingHistoryIncludesHistory;
    private volatile long historyCooldownUntilElapsedMs;
    private long historyStateDeadlineElapsedMs;
    private long nextSleepStateAt;
    private long sessionStartAtMs;
    private volatile long lastNightFlushAtMs;
    private int awakeSamples;
    private long nextNightStatsAt;
    /*
     * The quiet tracker is owned by the single coordinator thread. volatile keeps reads safe for
     * diagnostics while all updates remain serialized with tick(), noteSleep(), and flush.
     */
    private volatile boolean nightHadQuiet;
    private long quietStepsValue = Long.MIN_VALUE;
    private long quietSinceElapsedMs = -1;
    private long quietCheckedAtElapsedMs = -1;
    private long quietBaselineSteps = -1;
    private long quietSampleAtMs;
    private volatile boolean quietSignalStale;
    private volatile boolean nightQuietResult;
    private final NightWakeEvidence wakeEvidence = new NightWakeEvidence();
    private long wakeEvidenceCheckedAtElapsedMs = -1;
    private volatile boolean retryNow;
    /** SPP needs the system bond. This keeps the re-pair budget for one bond loss. */
    private final BondRecovery bondRecovery = new BondRecovery();
    private boolean bondGaveUpLogged;
    /** Tracks foreground notice title, one-shot bond-repair action, and one-time channel setup. */
    private final NoticeState noticeState = new NoticeState();
    private volatile SppDiagnosticClient client;
    private boolean receiverRegistered;
    private boolean dndReceiverRegistered;
    private boolean officialReceiverRegistered;
    private final BroadcastReceiver officialPackageEvents = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (intent == null || intent.getData() == null || !officialPackageEvent(intent.getAction(),
                    intent.getData().getScheme(), intent.getData().getSchemeSpecificPart())) return;
            checkLiveOwnership();
        }
    };
    private final BroadcastReceiver bluetoothEvents = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (intent == null) return;
            if (BluetoothDevice.ACTION_BOND_STATE_CHANGED.equals(intent.getAction())) {
                noteBond(context, intent);
                return;
            }
            if (!BluetoothAdapter.ACTION_STATE_CHANGED.equals(intent.getAction())) return;
            int state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR);
            io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(context, "bt adapter state=" + state
                    + "/" + adapterState(state));
            if (state == BluetoothAdapter.STATE_OFF || state == BluetoothAdapter.STATE_TURNING_OFF) {
                SppDiagnosticClient active = client;
                if (active != null) active.close();
                // The system sends this broadcast. Clear the card immediately; the socket
                // thread may still be blocked in a read when the adapter is powered off.
                try { new BandStateRepository(context).markSessionClosed(); }
                catch (RuntimeException ignored) { }
            } else if (state == BluetoothAdapter.STATE_ON) {
                synchronized (stopLock) {
                    retryNow = true;
                    stopLock.notifyAll();
                }
            }
        }
    };
    private final BroadcastReceiver dndEvents = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED.equals(intent.getAction())) syncDnd();
        }
    };

    static boolean officialPackageEvent(String action, String scheme, String name) {
        return "package".equals(scheme)
                && io.github.miam1ku.mibandoplusbridge.HostIdentity.MI_PACKAGE.equals(name)
                && (Intent.ACTION_PACKAGE_ADDED.equals(action) || Intent.ACTION_PACKAGE_REPLACED.equals(action)
                || Intent.ACTION_PACKAGE_CHANGED.equals(action));
    }

    private boolean checkLiveOwnership() {
        if (stopRequested) return false;
        if (new OwnershipController(this).nativeReady()) return true;
        requestStop();
        io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this, "LIVE_OWNERSHIP_RELEASED");
        return false;
    }
    private final android.database.ContentObserver zenMode = new android.database.ContentObserver(main) {
        @Override public void onChange(boolean selfChange) { syncDnd(); }
    };

    public static void start(Context context) {
        admit(context);
        launch(context, false);
    }

    /** Package update runs this off the main thread and can wait for the root start. */
    public static void startBlocking(Context context) {
        admit(context);
        launch(context, true);
    }

    /** Health card reads and notification IPC. Does nothing while this process already hosts the service. */
    public static void ensureProcess(Context context) {
        BandLiveService live = instance;
        if (live != null && !live.stopRequested) return;
        try {
            start(context);
        } catch (RuntimeException ignored) { }
    }
    /** True while this process hosts the service and a stop has not been requested. */
    public static boolean isRunning() {
        BandLiveService live = instance;
        return live != null && !live.stopRequested;
    }

    public static boolean mayWake(Context context) {
        if (context == null || diagnosticPaused) return false;
        if (!context.getSystemService(android.os.UserManager.class).isUserUnlocked()) return false;
        if (!new BandStateRepository(context).isRegistered()) return false;
        return new OwnershipController(context).nativeReady();
    }

    private static void admit(Context context) {
        if (diagnosticPaused) throw new IllegalStateException("DIAGNOSTIC_ACTIVE");
        if (!context.getSystemService(android.os.UserManager.class).isUserUnlocked()) {
            throw new IllegalStateException("USER_LOCKED");
        }
        if (!new BandStateRepository(context).isRegistered()) {
            throw new IllegalStateException("DEVICE_NOT_REGISTERED");
        }
        if (!new OwnershipController(context).nativeReady()) {
            throw new IllegalStateException("NATIVE_OWNERSHIP_REQUIRED");
        }
    }

    private static void launch(Context context, boolean waitForRoot) {
        try {
            context.startForegroundService(new Intent(context, BandLiveService.class));
        } catch (RuntimeException backgroundRejected) {
            if (waitForRoot) HostKeepAlive.startBridge(context);
            else HostKeepAlive.startBridgeAsync(context);
        }
    }

    public static void stop(Context context) {
        BandLiveService live = instance;
        if (live != null) live.requestStop();
        context.stopService(new Intent(context, BandLiveService.class));
    }

    public static void pauseForDiagnostic(Context context) throws InterruptedException {
        diagnosticPaused = true;
        BandLiveService live = instance;
        stop(context);
        if (live != null && (!live.destroyed.await(10, TimeUnit.SECONDS)
                || !live.stopped.await(10, TimeUnit.SECONDS))) {
            throw new IllegalStateException("LIVE_SESSION_STILL_ACTIVE");
        }
        if (!SppDiagnosticClient.stopAllAndWait()) throw new IllegalStateException("DIAGNOSTIC_SOCKET_STILL_ACTIVE");
    }

    public static void resumeAfterDiagnostic(Context context) {
        diagnosticPaused = false;
        if (new BandStateRepository(context).isRegistered() && new OwnershipController(context).nativeReady()) start(context);
    }

    /** Accepts a request without waiting for root checks, Bluetooth, or a Binder transaction. */
    public static String requestSync(Context context) {
        String blocked = ownershipBlocker(context);
        if (blocked != null) return blocked;
        BandLiveService live = instance;
        if (live != null && !live.stopRequested) {
            live.syncRequested = true;
            synchronized (live.stopLock) {
                live.retryNow = true;
                live.stopLock.notifyAll();
            }
            try {
                live.coordinator.execute(live::tick);
                return "ACCEPTED";
            } catch (java.util.concurrent.RejectedExecutionException stopping) {
                return "OPEN_CONFIG_REQUIRED";
            }
        }
        try {
            start(context);
            return "ACCEPTED";
        } catch (RuntimeException denied) {
            return "OPEN_CONFIG_REQUIRED";
        }
    }

    /** One explicit user sync may bypass the sleep gate; later periodic rounds stay protected. */
    public static String requestManualSync(Context context) {
        String blocked = ownershipBlocker(context);
        if (blocked != null) return blocked;
        BandLiveService live = instance;
        if (live != null && !live.stopRequested) {
            return live.requestManualSyncNow() ? "ACCEPTED" : "SERVICE_STOPPING";
        }
        pendingManualSyncAtMs = android.os.SystemClock.elapsedRealtime();
        try {
            start(context);
            return "ACCEPTED";
        } catch (RuntimeException denied) {
            pendingManualSyncAtMs = 0;
            return "OPEN_CONFIG_REQUIRED";
        }
    }

    private static String ownershipBlocker(Context context) {
        if (diagnosticPaused) return "OPEN_CONFIG_REQUIRED";
        if (!context.getSystemService(android.os.UserManager.class).isUserUnlocked()) return "OPEN_CONFIG_REQUIRED";
        if (!new BandStateRepository(context).isRegistered()) return "DEVICE_NOT_REGISTERED";
        if (!new OwnershipController(context).nativeReady()) return "NATIVE_OWNERSHIP_REQUIRED";
        return null;
    }

    private boolean requestManualSyncNow() {
        manualSyncRequestedAtMs = android.os.SystemClock.elapsedRealtime();
        manualSyncRequested.set(true);
        syncRequested = true;
        synchronized (stopLock) {
            retryNow = true;
            stopLock.notifyAll();
        }
        try {
            coordinator.execute(this::tick);
            return true;
        } catch (java.util.concurrent.RejectedExecutionException stopping) {
            manualSyncRequested.set(false);
            manualSyncRequestedAtMs = 0;
            clearTransientCollectionStatus();
            return false;
        }
    }

    /** Switch-on starts a new baseline. A sleep already underway keeps playing. */
    public static void sleepPauseChanged(Context context) {
        BandLiveService live = instance;
        if (live == null || live.stopRequested) return;
        live.sleepPauseOn = io.github.miam1ku.mibandoplusbridge.notify.SleepMusic.enabled(context);
        live.sleepMusic.reset();
        live.sleepArmedAtMs = io.github.miam1ku.mibandoplusbridge.notify.SleepMusic.armedAt(context);
        if (live.sleepPauseOn) {
            live.nextSleepStateAt = System.nanoTime();
            try {
                live.coordinator.execute(() -> live.requestSleepState(false));
            } catch (java.util.concurrent.RejectedExecutionException stopping) { }
        }
    }

    public static java.util.concurrent.CompletionStage<Void> requestWeather(Context context,
            io.github.miam1ku.mibandoplusbridge.protocol.BandWeatherEncoder.Sample sample, boolean inspect) {
        return requestWeather(context, sample, inspect, null);
    }

    public static java.util.concurrent.CompletionStage<Void> requestWeather(Context context,
            io.github.miam1ku.mibandoplusbridge.protocol.BandWeatherEncoder.Sample sample, boolean inspect,
            OpenMeteoClient.City selectedCity) {
        BandLiveService live = instance;
        if (live == null || live.stopRequested || live.commands == null
                || !new BandStateRepository(context).isRegistered()) {
            return java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException("LIVE_SESSION_REQUIRED"));
        }
        if (selectedCity != null) return live.weatherSync.submitStandalone(sample, inspect, selectedCity);
        return inspect ? live.weatherSync.inspectCities(sample) : live.weatherSync.sendFresh(sample);
    }

    /**
     * Requests the band's complete report-data log bundle and receives the reverse MASS stream.
     * The receiver is installed before report 2/80, so the first file fragment cannot race past us.
     */
    public static java.util.concurrent.CompletionStage<
            io.github.miam1ku.mibandoplusbridge.protocol.XiaomiMassReceive.Result>
            requestDeviceLogExport(Context context,
                    java.util.function.Consumer<
                            io.github.miam1ku.mibandoplusbridge.protocol.XiaomiMassReceive.Progress> observer) {
        BandLiveService live = instance;
        var client = live == null ? null : live.client;
        var queue = live == null ? null : live.commands;
        if (client == null || queue == null || live.stopRequested) {
            return java.util.concurrent.CompletableFuture.failedFuture(
                    new IllegalStateException("LIVE_SESSION_REQUIRED"));
        }
        File directory = new File(context.getCacheDir(),
                "device-logs/" + System.currentTimeMillis());
        if (!directory.isDirectory() && !directory.mkdirs()) {
            return java.util.concurrent.CompletableFuture.failedFuture(
                    new IllegalStateException("DEVICE_LOG_DIRECTORY_FAILED"));
        }
        java.util.function.Consumer<
                io.github.miam1ku.mibandoplusbridge.protocol.XiaomiMassReceive.Progress> safe =
                progress -> {
                    if (observer == null) return;
                    try {
                        observer.accept(progress);
                    } catch (RuntimeException ignored) { }
                };
        var receiver = new io.github.miam1ku.mibandoplusbridge.protocol.XiaomiMassReceive(
                directory, safe);
        synchronized (DEVICE_LOG_LOCK) {
            if (deviceLogReceiver != null) {
                return java.util.concurrent.CompletableFuture.failedFuture(
                        new IllegalStateException("DEVICE_LOG_RECEIVE_ACTIVE"));
            }
            deviceLogReceiver = receiver;
        }
        final long startedAtNanos = System.nanoTime();
        final java.util.concurrent.atomic.AtomicLong reportAcceptedAtNanos =
                new java.util.concurrent.atomic.AtomicLong(0L);
        try {
            client.beginDeviceLogReceive(receiver, () ->
                    reportAcceptedAtNanos.compareAndSet(0L, System.nanoTime()));
        } catch (Exception unavailable) {
            synchronized (DEVICE_LOG_LOCK) {
                if (deviceLogReceiver == receiver) deviceLogReceiver = null;
            }
            return java.util.concurrent.CompletableFuture.failedFuture(unavailable);
        }
        io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(context,
                "DEVICE_LOG_EXPORT request");
        java.util.concurrent.CompletableFuture<
                io.github.miam1ku.mibandoplusbridge.protocol.XiaomiMassReceive.Result>
                completion = receiver.completion().toCompletableFuture();
        // Watchdog modeled on Xiaomi's reverse-MASS export lifecycle:
        // - up to 180s for the band to pack logs and either answer 2/81 or start streaming MASS;
        // - up to 60s after 2/81 SUCCESS for the first MASS fragment to arrive;
        // - up to 30s idle between MASS fragments once streaming has begun;
        // - 10 minute hard cap for very large log bundles.
        java.util.concurrent.ScheduledFuture<?> watchdog = live.coordinator.scheduleAtFixedRate(() -> {
            if (completion.isDone()) return;
            long now = System.nanoTime();
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(now - startedAtNanos);
            if (elapsedMs >= TimeUnit.MINUTES.toMillis(10)) {
                client.cancelDeviceLogReceive(receiver, "DEVICE_LOG_STREAM_STALLED");
                return;
            }
            if (receiver.hasStarted()) {
                long lastActivity = receiver.lastActivityNanos();
                if (lastActivity > 0 && TimeUnit.NANOSECONDS.toMillis(now - lastActivity) >= 30_000L) {
                    client.cancelDeviceLogReceive(receiver, "DEVICE_LOG_STREAM_STALLED");
                }
                return;
            }
            long acceptedAt = reportAcceptedAtNanos.get();
            if (acceptedAt > 0) {
                if (TimeUnit.NANOSECONDS.toMillis(now - acceptedAt) >= 60_000L) {
                    client.cancelDeviceLogReceive(receiver, "DEVICE_LOG_STREAM_TIMEOUT");
                }
                return;
            }
            if (elapsedMs >= 180_000L) {
                client.cancelDeviceLogReceive(receiver, "LIVE_COMMAND_TIMEOUT");
            }
        }, 5, 5, TimeUnit.SECONDS);
        // Send 2/80 without blocking completion on 2/81: some firmwares stream reverse MASS
        // immediately and send 2/81 at the end (or not at all), while 2/81 errors are handled
        // synchronously by DeviceLogMassGate on the reader thread.
        queue.send(io.github.miam1ku.mibandoplusbridge.protocol.BandLogCommand.exportDeviceLog())
                .whenComplete((ignored, sendError) -> {
                    if (sendError != null && !completion.isDone()) {
                        client.cancelDeviceLogReceive(receiver, unwrapFailureCode(sendError));
                    }
                });
        return completion.whenComplete((result, error) -> {
            watchdog.cancel(false);
            synchronized (DEVICE_LOG_LOCK) {
                if (deviceLogReceiver == receiver) deviceLogReceiver = null;
            }
            if (error != null) {
                String code = unwrapFailureCode(error);
                client.cancelDeviceLogReceive(receiver, code);
                io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(context,
                        "DEVICE_LOG_EXPORT failed " + code);
            } else {
                io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(context,
                        "DEVICE_LOG_EXPORT complete bytes=" + result.bytes());
            }
        });
    }

    /** Cancels an in-flight device-log pull so subsequent pulls are not blocked by DEVICE_LOG_RECEIVE_ACTIVE. */
    public static void cancelDeviceLogExport(String reason) {
        String code = reason == null || reason.isBlank() ? "DEVICE_LOG_CANCELLED" : reason;
        io.github.miam1ku.mibandoplusbridge.protocol.XiaomiMassReceive active;
        synchronized (DEVICE_LOG_LOCK) {
            active = deviceLogReceiver;
            deviceLogReceiver = null;
        }
        if (active == null) return;
        BandLiveService live = instance;
        SppDiagnosticClient client = live == null ? null : live.client;
        io.github.miam1ku.mibandoplusbridge.protocol.LiveCommandQueue queue = live == null ? null : live.commands;
        if (client != null) client.cancelDeviceLogReceive(active, code);
        else active.fail(code);
        if (queue != null) {
            queue.cancelResponse(2,
                    io.github.miam1ku.mibandoplusbridge.protocol.BandLogCommand.RESULT_SUBTYPE,
                    code);
        }
    }

    private static String unwrapFailureCode(Throwable error) {
        Throwable cause = error;
        while ((cause instanceof java.util.concurrent.CompletionException
                || cause instanceof java.util.concurrent.ExecutionException) && cause.getCause() != null) {
            cause = cause.getCause();
        }
        String message = cause.getMessage();
        if (message != null && message.matches("[A-Z0-9_]{3,64}")) return message;
        return cause.getClass().getSimpleName();
    }

    public static io.github.miam1ku.mibandoplusbridge.protocol.XiaomiMassReceive.Progress
            deviceLogProgressSnapshot() {
        var receiver = deviceLogReceiver;
        return receiver == null
                ? new io.github.miam1ku.mibandoplusbridge.protocol.XiaomiMassReceive.Progress(
                        0, 0, "", 0)
                : receiver.progressSnapshot();
    }

    private static String deviceLogStatus(int status) {
        return io.github.miam1ku.mibandoplusbridge.protocol.BandLogCommand.statusCode(status);
    }

    public static void refreshWeather(Context context) {
        BandLiveService live = instance;
        if (live != null && !live.stopRequested && new BandStateRepository(context).isRegistered()) {
            live.weatherSync.refreshAndSend();
        }
    }

    public static java.util.concurrent.CompletionStage<Void> pushWeather(Context context) {
        var live = instance;
        var queue = live == null ? null : live.commands;
        if (queue == null || live.stopRequested || !new BandStateRepository(context).isRegistered()
                || !new OwnershipController(context).nativeReady()) {
            return java.util.concurrent.CompletableFuture.failedFuture(new WeatherSync.Failure("WEATHER_DISCONNECTED"));
        }
        return live.weatherSync.refreshAndSendManually().thenRun(() -> {
            if (live != instance || live.commands != queue || live.stopRequested) {
                throw new WeatherSync.Failure("WEATHER_DISCONNECTED");
            }
        });
    }

    public static boolean notificationSessionReady(Context context) {
        BandLiveService live = instance;
        if (live == null || live.stopRequested || live.commands == null
                || !new BandStateRepository(context).isRegistered()) return false;
        // The persisted claim alone may outlive the user re-enabling the official app.
        return new OwnershipController(context).nativeReady();
    }
    private static String sessionReason(Context context) {
        BandLiveService live = instance;
        if (live == null || live.stopRequested || live.commands == null) return "service";
        boolean registered = new BandStateRepository(context).isRegistered();
        var owner = io.github.miam1ku.mibandoplusbridge.data.LocalPrefs.open(context, "ownership");
        return "session registered=" + registered
                + " mode=" + owner.getString("mode", "OFFICIAL")
                + " ownsDisable=" + owner.getBoolean("ownsDisable", false)
                + " restored=" + owner.getBoolean("officialRestored", false)
                + " transitionPending=" + owner.getBoolean("transitionPending", false)
                + " nativeReady=" + new OwnershipController(context).nativeReady();
    }

    public static boolean callsOwned() {
        BandLiveService live = instance;
        return live != null && live.calls != null && live.calls.ownsCalls();
    }

    public static boolean callMonitorReady(Context context) {
        var live = instance;
        return notificationSessionReady(context) && live != null && live.calls != null && live.calls.ready();
    }

    public static void noteCallAnswered() {
        BandLiveService live = instance;
        if (live != null && live.calls != null) live.calls.noteAnswered();
    }

    private void logFeatures() {
        var settings = getSharedPreferences("notification-settings", MODE_PRIVATE);
        boolean access = io.github.miam1ku.mibandoplusbridge.notify.BandNotificationListener.accessGranted(this);
        boolean up = io.github.miam1ku.mibandoplusbridge.notify.BandNotificationListener.listenerConnected();
        String enabled = android.provider.Settings.Secure.getString(getContentResolver(), "enabled_notification_listeners");
        boolean health = enabled != null && enabled.contains(
                "com.heytap.health/com.heytap.health.watch.commonnotification.HeytapNotificationListenerService");
        io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this, "features local="
                + (up ? "up" : access ? "granted" : "absent")
                + " healthListener=" + health
                + " healthApproved=" + io.github.miam1ku.mibandoplusbridge.data.LocalPrefs.open(this,
                        "notification-settings").getBoolean("healthApproved", false)
                + " healthLive=" + io.github.miam1ku.mibandoplusbridge.notify.HealthListenerState.connected()
                + " notify=" + settings.getBoolean("enabled", true)
                + " packages=" + settings.getStringSet("packages", java.util.Set.of()).size()
                + " calls=" + settings.getBoolean("callsEnabled", false)
                + " callOwner=" + (calls != null && calls.ownsCalls())
                + " music=" + io.github.miam1ku.mibandoplusbridge.notify.PhoneMusic.attached());
        io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this, "hosts "
                + hostVersion("com.coloros.alarmclock")
                + " " + hostVersion("com.heytap.health")
                + " " + hostVersion("com.heytap.mydevices")
                + " " + hostVersion(getPackageName()));
    }

    private String hostVersion(String pkg) {
        String name = pkg == null ? "" : pkg.substring(pkg.lastIndexOf('.') + 1);
        try {
            android.content.pm.PackageInfo info = getPackageManager().getPackageInfo(pkg, 0);
            return name + "=" + info.versionName + "/" + info.getLongVersionCode();
        } catch (android.content.pm.PackageManager.NameNotFoundException missing) {
            return name + "=absent";
        }
    }


    public static long notificationSessionId() {
        BandLiveService live = instance;
        return live == null || live.stopRequested || live.commands == null ? 0 : live.sessionEpoch;
    }

   public static int notificationPayloadLimit() {
        BandLiveService live = instance;
        SppDiagnosticClient active = live == null ? null : live.client;
       return active == null || live.commands == null ? 0 : active.notificationPayloadLimit();
   }

    public static java.util.concurrent.CompletionStage<Void> findBand(long session, boolean start) {
        var live = instance;
        var queue = live == null ? null : live.commands;
        if (session == 0 || queue == null || notificationSessionId() != session) {
            return java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException("FIND_WATCH_SESSION_UNAVAILABLE"));
        }
        return queue.request(io.github.miam1ku.mibandoplusbridge.protocol.BandSystemCommand.findWatch(start),
                2, 18, 4000).thenAccept(reply -> {
                    if (instance != live || live.commands != queue || notificationSessionId() != session) {
                        throw new IllegalStateException("FIND_WATCH_SESSION_CHANGED");
                    }
                    if (!io.github.miam1ku.mibandoplusbridge.protocol.BandSystemCommand.confirmsFindWatch(reply, start)) {
                        throw new IllegalStateException("FIND_WATCH_REPLY_MISMATCH");
                    }
                });
    }

    public static java.util.concurrent.CompletionStage<Void> sendSessionCommand(
            nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.Command command) {
        BandLiveService live = instance;
        var queue = live == null ? null : live.commands;
        if (queue == null || command == null || !command.isInitialized()) {
            return java.util.concurrent.CompletableFuture.failedFuture(
                    new IllegalStateException("NOTIFICATION_SESSION_UNAVAILABLE"));
        }
        return queue.send(command);
    }

    public static java.util.concurrent.CompletionStage<Void> sendOwnedAlarmCommand(long epoch, XiaomiProto.Command command) {
        BandLiveService live = instance;
        var queue = live == null ? null : live.commands;
        if (command == null || command.getType() != 17 || command.getSubtype() != 16
                || epoch == 0 || queue == null || live.stopRequested || live.sessionEpoch != epoch
                || instance != live || !notificationSessionReady(live)) {
            return java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException("ALARM_SESSION_CHANGED"));
        }
        return queue.send(command);
    }


    public static java.util.concurrent.CompletionStage<Void> sendNotification(Context context,
            nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.Command command) {
        if (!notificationCommand(command)) {
            io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(context, "NOTIFY_DROP reason=command");
            return java.util.concurrent.CompletableFuture.failedFuture(
                    new IllegalStateException("NOTIFICATION_SESSION_UNAVAILABLE"));
        }
        BandLiveService live = instance;
        var queue = live == null ? null : live.commands;
        var notification = command.getNotification();
        boolean call = command.getSubtype() == 0 && notification.hasNotification2()
                && io.github.miam1ku.mibandoplusbridge.protocol.BandNotificationCommand.isCall(
                        notification.getNotification2().getNotification3());
        boolean clearCall = command.getSubtype() == 1 && notification.hasNotificationDismiss()
                && notification.getNotificationDismiss().getNotificationIdCount() == 1
                && "phone".equals(notification.getNotificationDismiss().getNotificationId(0).getPackage())
                && notification.getNotificationDismiss().getNotificationId(0).getId() == 0;
        var settings = context.getSharedPreferences("notification-settings", MODE_PRIVATE);
        if (call && (!settings.getBoolean("callsEnabled", false)
                || context.checkSelfPermission(android.Manifest.permission.READ_PHONE_STATE)
                        != android.content.pm.PackageManager.PERMISSION_GRANTED)) {
            io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(context, "NOTIFY_DROP reason=call-permission");
            return java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException("CALL_PERMISSION_REQUIRED"));
        }
        if (!call && !clearCall) {
            var manager = context.getSystemService(NotificationManager.class);
            if (!settings.getBoolean("enabled", true) || !manager.isNotificationListenerAccessGranted(
                    new android.content.ComponentName(context, io.github.miam1ku.mibandoplusbridge.notify.BandNotificationListener.class))) {
                io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(context, "NOTIFY_DROP reason=access");
                return java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException("NOTIFICATION_ACCESS_REQUIRED"));
            }
        }
        if (suppressForDnd(command, io.github.miam1ku.mibandoplusbridge.notify.PhoneDnd.currentFilter(context))) {
            android.util.Log.i("OplusBandBridge", "NOTIFY_SUPPRESSED_DND");
            io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(context, "NOTIFY_SUPPRESSED_DND");
            return java.util.concurrent.CompletableFuture.failedFuture(
                    new io.github.miam1ku.mibandoplusbridge.notify.NotificationRelay.SuppressedByDnd());
        }
        if (queue == null || !notificationSessionReady(context)) {
            if (mayWake(context)) return holdNotification(context, command);
            io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(context, "NOTIFY_DROP reason="
                    + (queue == null ? "service" : sessionReason(context)));
            return java.util.concurrent.CompletableFuture.failedFuture(
                    new IllegalStateException("NOTIFICATION_SESSION_UNAVAILABLE"));
        }
        if (duplicate(context, command)) return java.util.concurrent.CompletableFuture.completedFuture(null);
        try {
            var fitted = io.github.miam1ku.mibandoplusbridge.protocol.BandNotificationCommand.fitToPayload(command,
                    notificationPayloadLimit());
            if (ordinaryPost(fitted) || ordinaryDismiss(fitted)) {
                return live.enqueueOrdinaryNotification(fitted);
            }
            io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(context, "NOTIFY_OUT type=" + fitted.getType()
                    + " subtype=" + fitted.getSubtype() + " bytes=" + fitted.getSerializedSize());
            noteIconPackage(fitted);
            routeWatchCall(context, fitted);
            return sendCallAware(context, queue, fitted);
        } catch (IllegalArgumentException tooLarge) {
            io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(context, "NOTIFY_DROP reason=too-large");
            return java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException("NOTIFICATION_IDENTITY_TOO_LARGE"));
        }
    }

    /** OHealth admitted the event; bridge privacy and app settings still apply. */
    public static java.util.concurrent.CompletionStage<Void> forwardHostNotification(Context context,
            nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.Command command) {
        if (!notificationCommand(command)) {
            android.util.Log.i("OplusBandBridge", "NOTIFY_DROP reason=command");
            io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(context, "NOTIFY_DROP reason=command");
            return java.util.concurrent.CompletableFuture.failedFuture(
                    new IllegalStateException("NOTIFICATION_SESSION_UNAVAILABLE"));
        }
        if (!context.getSharedPreferences("notification-settings", MODE_PRIVATE).getBoolean("showBody", true)) {
            command = io.github.miam1ku.mibandoplusbridge.protocol.BandNotificationCommand.hideContent(command);
        }
        BandLiveService live = instance;
        var queue = live == null ? null : live.commands;
        if (suppressForDnd(command,
                io.github.miam1ku.mibandoplusbridge.notify.PhoneDnd.currentFilter(context))) {
            android.util.Log.i("OplusBandBridge", "NOTIFY_SUPPRESSED_DND");
            io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(context, "NOTIFY_SUPPRESSED_DND");
            return java.util.concurrent.CompletableFuture.failedFuture(
                    new io.github.miam1ku.mibandoplusbridge.notify.NotificationRelay.SuppressedByDnd());
        }
        if (queue == null || !notificationSessionReady(context)) {
            if (mayWake(context)) return holdNotification(context, command);
            String reason = queue == null ? "service" : sessionReason(context);
            android.util.Log.i("OplusBandBridge", "NOTIFY_DROP reason=" + reason);
            io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(context, "NOTIFY_DROP reason=" + reason);
            return java.util.concurrent.CompletableFuture.failedFuture(
                    new IllegalStateException("NOTIFICATION_SESSION_UNAVAILABLE"));
        }
        if (duplicate(context, command)) return java.util.concurrent.CompletableFuture.completedFuture(null);
        try {
            var fitted = io.github.miam1ku.mibandoplusbridge.protocol.BandNotificationCommand.fitToPayload(
                    command, notificationPayloadLimit());
            if (ordinaryPost(fitted) || ordinaryDismiss(fitted)) {
                return live.enqueueOrdinaryNotification(fitted);
            }
            android.util.Log.i("OplusBandBridge", "NOTIFY_OUT type=" + fitted.getType()
                    + " subtype=" + fitted.getSubtype() + " bytes=" + fitted.getSerializedSize()
                    + " limit=" + notificationPayloadLimit());
            io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(context, "NOTIFY_OUT type=" + fitted.getType()
                    + " subtype=" + fitted.getSubtype() + " bytes=" + fitted.getSerializedSize());
            noteIconPackage(fitted);
            routeWatchCall(context, fitted);
            return sendCallAware(context, queue, fitted);
        } catch (IllegalArgumentException tooLarge) {
            io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(context, "NOTIFY_DROP reason=too-large");
            return java.util.concurrent.CompletableFuture.failedFuture(
                    new IllegalStateException("NOTIFICATION_IDENTITY_TOO_LARGE"));
        }
    }

    /** Watches show the call over HFP. The notification packet still carries the name. */
    /** Foreground synthetic test; only the bridge's ordinary posts and dismissals are accepted. */
    public static java.util.concurrent.CompletionStage<Void> sendDiagnosticNotification(Context context,
            XiaomiProto.Command command) {
        if (!diagnosticNotificationFor(context.getPackageName(), command)) {
            return java.util.concurrent.CompletableFuture.failedFuture(
                    new IllegalArgumentException("DIAGNOSTIC_NOTIFICATION_REQUIRED"));
        }
        var live = instance;
        var queue = live == null ? null : live.commands;
        if (queue == null || !notificationSessionReady(context)) {
            return java.util.concurrent.CompletableFuture.failedFuture(
                    new IllegalStateException("NOTIFICATION_SESSION_UNAVAILABLE"));
        }
        var settings = context.getSharedPreferences("notification-settings", MODE_PRIVATE);
        if (blockedOrdinaryPost(command, settings.getBoolean("enabled", true),
                io.github.miam1ku.mibandoplusbridge.notify.NotifyAdmission.Packages.read(settings))) {
            return java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException("NOTIFICATION_FILTERED"));
        }
        if (suppressForDnd(command, io.github.miam1ku.mibandoplusbridge.notify.PhoneDnd.currentFilter(context))) {
            return java.util.concurrent.CompletableFuture.failedFuture(
                    new io.github.miam1ku.mibandoplusbridge.notify.NotificationRelay.SuppressedByDnd());
        }
        var outgoing = settings.getBoolean("showBody", true) ? command
                : io.github.miam1ku.mibandoplusbridge.protocol.BandNotificationCommand.hideContent(command);
        final XiaomiProto.Command fitted;
        try {
            fitted = io.github.miam1ku.mibandoplusbridge.protocol.BandNotificationCommand.fitToPayload(
                    outgoing, notificationPayloadLimit());
        } catch (IllegalArgumentException rejected) {
            return java.util.concurrent.CompletableFuture.failedFuture(rejected);
        }
        if (instance != live || live.commands != queue || live.stopRequested) {
            return java.util.concurrent.CompletableFuture.failedFuture(
                    new IllegalStateException("NOTIFICATION_SESSION_UNAVAILABLE"));
        }
        return queue.send(fitted).whenComplete((ignored, error) ->
                io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(context,
                        "NOTIFY_TEST_TRANSPORT subtype=" + fitted.getSubtype()
                                + " result=" + (error == null ? "ack" : "failed")));
    }

    static boolean diagnosticNotificationFor(String packageName, XiaomiProto.Command command) {
        if (!notificationCommand(command)) return false;
        if (ordinaryPost(command)) {
            var data = command.getNotification().getNotification2();
            return data.hasNotification3() && packageName.equals(data.getNotification3().getPackage());
        }
        return ordinaryDismiss(command) && packageName.equals(command.getNotification()
                .getNotificationDismiss().getNotificationId(0).getPackage());
    }

    private static void routeWatchCall(Context context,
            nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.Command command) {
        var notification = command.getNotification();
        boolean call = command.getSubtype() == 0 && notification.hasNotification2()
                && io.github.miam1ku.mibandoplusbridge.protocol.BandNotificationCommand.isCall(
                        notification.getNotification2().getNotification3());
        boolean clearCall = command.getSubtype() == 1 && notification.hasNotificationDismiss()
                && notification.getNotificationDismiss().getNotificationIdCount() == 1
                && "phone".equals(notification.getNotificationDismiss().getNotificationId(0).getPackage())
                && notification.getNotificationDismiss().getNotificationId(0).getId() == 0;
        if (!call && !clearCall) return;
        String model = io.github.miam1ku.mibandoplusbridge.data.LocalPrefs.open(context, "band-state")
                .getString("modelId", "");
        if (!io.github.miam1ku.mibandoplusbridge.data.BandCatalog.watchForm(model)) return;
        int state = call ? notification.getNotification2().getNotification3().getCallState() : 0;
        io.github.miam1ku.mibandoplusbridge.notify.WatchCallHeadset.apply(context,
                io.github.miam1ku.mibandoplusbridge.notify.WatchCallRoute.link(true, state));
    }

    private static boolean notificationCommand(
            nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.Command command) {
        return command != null && command.getType() == 7
                && (command.getSubtype() == 0 || command.getSubtype() == 1)
                && command.hasNotification();
    }

    private static java.util.concurrent.CompletionStage<Void> holdNotification(Context context,
            nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.Command command) {
        return holdNotification(context, command, false);
    }

    private static java.util.concurrent.CompletionStage<Void> holdNotification(Context context,
            XiaomiProto.Command command, boolean admitted) {
        io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(context, "NOTIFY_HOLD");
        var waiter = HELD_NOTIFICATIONS.add(command, android.os.SystemClock.elapsedRealtime(), admitted);
        BandLiveService live = instance;
        if (live != null) live.heldExpiry.sync();
        return waiter;
    }

    private void expireHeld() {
        if (stopRequested) return;
        int expired = HELD_NOTIFICATIONS.expire(android.os.SystemClock.elapsedRealtime());
        if (expired > 0) io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this,
                "NOTIFY_DROP reason=expired count=" + expired);
    }

    private void replayHeld() {
        long now = android.os.SystemClock.elapsedRealtime();
        int expired = HELD_NOTIFICATIONS.expire(now);
        if (expired > 0) io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this,
                "NOTIFY_DROP reason=expired count=" + expired);
        var ready = HELD_NOTIFICATIONS.poll(now);
        heldExpiry.sync();
        for (var held : ready) deliverHeld(held);
    }

    private void deliverHeld(io.github.miam1ku.mibandoplusbridge.notify.NotifyReplay.Held held) {
        var command = held.command;
        var queue = commands;
        if (queue == null || !notificationSessionReady(this)) {
            held.fail(new IllegalStateException("NOTIFICATION_SESSION_UNAVAILABLE"));
            io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this, "NOTIFY_DROP reason=service");
            return;
        }
        if (suppressForDnd(command,
                io.github.miam1ku.mibandoplusbridge.notify.PhoneDnd.currentFilter(this))) {
            io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this, "NOTIFY_SUPPRESSED_DND");
            held.fail(new io.github.miam1ku.mibandoplusbridge.notify.NotificationRelay.SuppressedByDnd());
            return;
        }
        if (held.needsDeduplication() && duplicate(this, command)) {
            held.succeed();
            return;
        }
        try {
            var fitted = io.github.miam1ku.mibandoplusbridge.protocol.BandNotificationCommand.fitToPayload(
                    command, notificationPayloadLimit());
            if (ordinaryPost(fitted) || ordinaryDismiss(fitted)) {
                enqueueOrdinaryNotification(fitted).whenComplete((ignored, error) -> {
                    if (error == null) held.succeed();
                    else held.fail(error);
                });
                return;
            }
            io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this, "NOTIFY_OUT type=" + fitted.getType()
                    + " subtype=" + fitted.getSubtype() + " bytes=" + fitted.getSerializedSize());
            noteIconPackage(fitted);
            routeWatchCall(this, fitted);
            sendCallAware(this, queue, fitted).whenComplete((ignored, error) -> {
                if (error == null) held.succeed();
                else held.fail(error);
            });
        } catch (IllegalArgumentException tooLarge) {
            io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this, "NOTIFY_DROP reason=too-large");
            held.fail(new IllegalStateException("NOTIFICATION_IDENTITY_TOO_LARGE"));
        }
    }

    static boolean suppressForDnd(
            nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.Command command, int filter) {
        return ordinaryPost(command) && io.github.miam1ku.mibandoplusbridge.notify.PhoneDnd
                .blocksNotifications(filter);
    }

    private static boolean ordinaryPost(nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.Command command) {
        if (command.getSubtype() != 0 || !command.hasNotification()
                || !command.getNotification().hasNotification2()) return false;
        return !io.github.miam1ku.mibandoplusbridge.protocol.BandNotificationCommand.isCall(
                command.getNotification().getNotification2().getNotification3());
    }

    static boolean blockedOrdinaryPost(XiaomiProto.Command command, boolean enabled,
            io.github.miam1ku.mibandoplusbridge.notify.NotifyAdmission.Packages packages) {
        return ordinaryPost(command) && (!enabled || !packages.allows(
                command.getNotification().getNotification2().getNotification3().getPackage()));
    }

    static String ordinaryPostTransportEvent(XiaomiProto.Command command, boolean acknowledged) {
        if (!ordinaryPost(command)) return null;
        String pkg = command.getNotification().getNotification2().getNotification3().getPackage();
        if (!pkg.matches("[A-Za-z0-9_.]{1,255}")) pkg = "unknown";
        return "NOTIFY_TRANSPORT result=" + (acknowledged ? "ack" : "failed") + " pkg=" + pkg;
    }

    private static java.util.concurrent.CompletionStage<Void> sendCallAware(
            Context context, io.github.miam1ku.mibandoplusbridge.protocol.LiveCommandQueue queue,
            XiaomiProto.Command command) {
        var sent = queue.send(command);
        sent.whenComplete((ignored, error) -> {
            String event = callTransportEvent(command, error == null);
            if (event != null) io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(context, event);
        });
        return sent;
    }

    static String callTransportEvent(XiaomiProto.Command command, boolean acknowledged) {
        if (command == null || command.getType() != 7 || !command.hasNotification()) return null;
        var notification = command.getNotification();
        int subtype = command.getSubtype();
        if (subtype == 0 && notification.hasNotification2()
                && io.github.miam1ku.mibandoplusbridge.protocol.BandNotificationCommand.isCall(
                        notification.getNotification2().getNotification3())) {
            return "CALL_TRANSPORT subtype=0 result=" + (acknowledged ? "ack" : "failed");
        }
        if (subtype == 1 && notification.hasNotificationDismiss()) {
            var dismiss = notification.getNotificationDismiss();
            if (dismiss.getNotificationIdCount() == 1 && "phone".equals(dismiss.getNotificationId(0).getPackage())
                    && dismiss.getNotificationId(0).getId() == 0) {
                return "CALL_TRANSPORT subtype=1 result=" + (acknowledged ? "ack" : "failed");
            }
        }
        return null;
    }

    private static boolean duplicate(Context context,
            nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.Command command) {
        if (command == null || (!ordinaryPost(command) && !ordinaryDismiss(command))) return false;
        if (NOTIFICATIONS.first(command, android.os.SystemClock.elapsedRealtime())) return false;
        io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(context, "NOTIFY_DROP reason=duplicate");
        return true;
    }

    private static boolean ordinaryDismiss(
            nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.Command command) {
        if (command.getSubtype() != 1 || !command.hasNotification()
                || !command.getNotification().hasNotificationDismiss()) return false;
        var dismiss = command.getNotification().getNotificationDismiss();
        if (dismiss.getNotificationIdCount() != 1) return false;
        var id = dismiss.getNotificationId(0);
        return !"phone".equals(id.getPackage());
    }

    public static void cancelNotifications(Context context) {
        BandLiveService live = instance;
        var queue = live == null ? null : live.commands;
        if (live != null) live.cancelCoalescedNotifications(new IllegalStateException("NOTIFICATION_CANCELLED"));
        if (queue != null) queue.cancelNotifications(new IllegalStateException("NOTIFICATION_CANCELLED"));
    }

    private java.util.concurrent.CompletionStage<Void> enqueueOrdinaryNotification(
            nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.Command fitted) {
        var waiter = notifyCoalescer.offer(fitted, android.os.SystemClock.elapsedRealtime());
        scheduleCoalescerFlush();
        return waiter;
    }

    private void scheduleCoalescerFlush() {
        notificationFlush.schedule();
    }

    private void flushCoalescedNotifications() {
        io.github.miam1ku.mibandoplusbridge.notify.NotifyCoalescer.Entry entry;
        while ((entry = notifyCoalescer.pollNext(android.os.SystemClock.elapsedRealtime())) != null) {
            var current = entry;
            var settings = getSharedPreferences("notification-settings", MODE_PRIVATE);
            if (blockedOrdinaryPost(current.command, settings.getBoolean("enabled", true),
                    io.github.miam1ku.mibandoplusbridge.notify.NotifyAdmission.Packages.read(settings))) {
                io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this, "NOTIFY_DROP reason=app-selection");
                current.fail(new IllegalStateException("NOTIFICATION_FILTERED"));
                continue;
            }
            if (suppressForDnd(current.command,
                    io.github.miam1ku.mibandoplusbridge.notify.PhoneDnd.currentFilter(this))) {
                io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this, "NOTIFY_SUPPRESSED_DND stage=flush");
                current.fail(new io.github.miam1ku.mibandoplusbridge.notify.NotificationRelay.SuppressedByDnd());
                continue;
            }
            var outgoing = settings.getBoolean("showBody", true) ? current.command
                    : io.github.miam1ku.mibandoplusbridge.protocol.BandNotificationCommand.hideContent(current.command);
            var queue = commands;
            if (queue != null && notificationSessionReady(this)) {
                int limit = notificationPayloadLimit();
                XiaomiProto.Command fitted;
                try {
                    fitted = io.github.miam1ku.mibandoplusbridge.protocol.BandNotificationCommand.fitToPayload(outgoing, limit);
                } catch (IllegalArgumentException rejected) {
                    current.fail(rejected);
                    continue;
                }
                io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this, "NOTIFY_OUT type="
                        + fitted.getType() + " subtype=" + fitted.getSubtype() + " bytes=" + fitted.getSerializedSize());
                noteIconPackage(fitted);
                queue.send(fitted).whenComplete((ignored, error) -> {
                    String event = ordinaryPostTransportEvent(fitted, error == null);
                    if (event != null) io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this, event);
                    if (error == null) current.succeed();
                    else current.fail(error);
                });
            } else if (mayWake(this)) {
                holdNotification(this, outgoing, true).whenComplete((ignored, error) -> {
                    if (error == null) current.succeed();
                    else current.fail(error);
                });
            } else {
                current.fail(new IllegalStateException("NOTIFICATION_SESSION_UNAVAILABLE"));
            }
        }
        scheduleCoalescerFlush();
    }

    private void cancelCoalescedNotifications(Throwable reason) {
        notificationFlush.cancel();
        notifyCoalescer.failAll(reason);
    }

    private void onCoalescerDisconnected() {
        notificationFlush.cancel();
        notifyCoalescer.resetSession();
        var pending = notifyCoalescer.drainAll();
        if (pending.isEmpty()) return;
        boolean wake = mayWake(this);
        for (var entry : pending) {
            if (wake) {
                holdNotification(this, entry.command, true).whenComplete((ignored, error) -> {
                    if (error == null) entry.succeed();
                    else entry.fail(error);
                });
            } else {
                entry.fail(new IllegalStateException("NOTIFICATION_SESSION_UNAVAILABLE"));
            }
        }
    }

    public static void cancelCall(Context context) {
        BandLiveService live = instance;
        var queue = live == null ? null : live.commands;
        if (queue != null) queue.cancelCall(new IllegalStateException("CALL_CANCELLED"));
    }

    public static void refreshNotificationSettings(Context context) {
        io.github.miam1ku.mibandoplusbridge.notify.BandNotificationListener.connectionChanged();
        BandLiveService live = instance;
        if (live != null && !live.stopRequested) live.calls.refresh();
    }

    @Override public void onCreate() {
        super.onCreate();
        io.github.miam1ku.mibandoplusbridge.data.SessionLog.start(this);
        io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this, "module start");
        io.github.miam1ku.mibandoplusbridge.data.DeviceImageStore.requestRefresh(this);
        dndSync.seed(bandSyncEnabled(this));
        dndSyncStored = dndSync.on();
        weatherSync = new WeatherSync(this, () -> commands, coordinator);
        voiceBridge = io.github.miam1ku.mibandoplusbridge.assistant.BandVoiceBridge.forService(this, reply -> {
            var queue = commands;
            if (queue != null && reply != null) queue.send(reply);
        });
        workoutGps = new WorkoutGpsBridge(new WorkoutGpsBridge.Host() {
            @Override public WorkoutGpsBridge.Access checkAccess() {
                return checkWorkoutGpsAccess();
            }
            @Override public boolean startGps() {
                return startWorkoutGps();
            }
            @Override public void stopGps() {
                stopWorkoutGps();
            }
            @Override public java.util.concurrent.CompletionStage<Void> sendCommand(
                    nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.Command command) {
                var queue = commands;
                return queue != null ? queue.send(command) : null;
            }
            @Override public Runnable scheduleTimeout(long delayMs, Runnable task) {
                try {
                    var future = coordinator.schedule(() -> {
                        if (!stopRequested) task.run();
                    }, delayMs, TimeUnit.MILLISECONDS);
                    return () -> future.cancel(false);
                } catch (java.util.concurrent.RejectedExecutionException stopping) {
                    return () -> { };
                }
            }
            @Override public void onWorkoutFinished(boolean hasActivityFiles) {
                if (!stopRequested && historySync != null && commands != null) {
                    requestHistoryWhenAwake(false);
                }
            }
            @Override public void log(String message) {
                io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(BandLiveService.this, message);
            }
        });
        healthReplay = new HealthReplay(this, this::healthCollectionStatus, () -> {
            try {
                coordinator.execute(() -> { if (!stopRequested && historySync != null) historySync.resume(); });
            } catch (java.util.concurrent.RejectedExecutionException stopping) { }
        });
        calls = new io.github.miam1ku.mibandoplusbridge.notify.PhoneCallMonitor(this, coordinator);
        io.github.miam1ku.mibandoplusbridge.notify.BandNotificationListener.ensureEnabled(this);
        HostKeepAlive.runRoot(() -> {
            try {
                new OwnershipController(this).keepAwake();
                io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this, "KEEP_AWAKE");
            } catch (RuntimeException ignored) { }
            // ColourOS freezes this process through the framework cgroup freezer; root can undo
            // that within seconds and the guard shell survives the freeze itself.
            io.github.miam1ku.mibandoplusbridge.service.RootFreezeGuard.start(this);
        });
        instance = this;
        sleepPauseOn = io.github.miam1ku.mibandoplusbridge.notify.SleepMusic.enabled(this);
        long armed = io.github.miam1ku.mibandoplusbridge.notify.SleepMusic.armedAt(this);
        if (sleepPauseOn && armed == Long.MAX_VALUE) {
            armed = System.currentTimeMillis();
            io.github.miam1ku.mibandoplusbridge.notify.SleepMusic.rememberCutoff(this, armed);
        }
        sleepArmedAtMs = sleepPauseOn ? armed : Long.MAX_VALUE;
        coordinator.scheduleAtFixedRate(resilientTick(this::tick, this::reportTickFailure),
                1, 1, TimeUnit.MINUTES);
        heldExpiry.sync();
        try {
            IntentFilter bluetooth = new IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED);
            bluetooth.addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED);
            registerReceiver(bluetoothEvents, bluetooth, RECEIVER_EXPORTED);
            receiverRegistered = true;
        } catch (RuntimeException ignored) { }
        try {
            registerReceiver(dndEvents, new IntentFilter(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED),
                    RECEIVER_EXPORTED);
            dndReceiverRegistered = true;
        } catch (RuntimeException ignored) { }
        try {
            IntentFilter official = new IntentFilter(Intent.ACTION_PACKAGE_ADDED);
            official.addAction(Intent.ACTION_PACKAGE_REPLACED);
            official.addAction(Intent.ACTION_PACKAGE_CHANGED);
            official.addDataScheme("package");
            registerReceiver(officialPackageEvents, official, RECEIVER_NOT_EXPORTED);
            officialReceiverRegistered = true;
        } catch (RuntimeException ignored) { }
        try {
            android.content.ContentResolver resolver = getContentResolver();
            resolver.registerContentObserver(
                    android.provider.Settings.Global.getUriFor("zen_mode"), false, zenMode);
            resolver.registerContentObserver(
                    android.provider.Settings.Secure.getUriFor("focusmode_switch"), false, zenMode);
            resolver.registerContentObserver(
                    android.provider.Settings.Secure.getUriFor("focusmode_switch_new"), false, zenMode);
            resolver.registerContentObserver(
                    android.provider.Settings.Secure.getUriFor("op_breath_mode_status"), false, zenMode);
        } catch (RuntimeException ignored) { }
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (diagnosticPaused || !getSystemService(android.os.UserManager.class).isUserUnlocked()
                || !new BandStateRepository(this).isRegistered()) {
            pendingManualSyncAtMs = 0;
            clearTransientCollectionStatus();
            requestStop();
            stopSelf();
            return START_NOT_STICKY;
        }
        synchronized (stopLock) {
            stopRequested = false;
            stopLock.notifyAll();
        }
        heldExpiry.resume();
        if (intent != null && ACTION_SYNC.equals(intent.getAction())) syncRequested = true;
        long pendingManualAtMs = pendingManualSyncAtMs;
        pendingManualSyncAtMs = 0;
        if (pendingManualAtMs > 0
                && android.os.SystemClock.elapsedRealtime() - pendingManualAtMs <= PENDING_MANUAL_SYNC_TTL_MS) {
            requestManualSyncNow();
        } else if (pendingManualAtMs > 0) {
            clearTransientCollectionStatus();
        }
        if (intent != null && ACTION_REPAIR.equals(intent.getAction())) {
            // The user tapped 「重新配对」, so one more pairing request is expected on the wrist.
            io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this, "bond repair manual");
            bondRecovery.manualRetry();
            repairBond();
            synchronized (stopLock) {
                retryNow = true;
                stopLock.notifyAll();
            }
        }
        if (running.compareAndSet(false, true)) {
            stopped = new java.util.concurrent.CountDownLatch(1);
            show("正在连接手环");
            worker.execute(this::supervise);
        }
        io.github.miam1ku.mibandoplusbridge.notify.BandNotificationListener.ensureEnabled(this);
        return START_STICKY;
    }

    /** ColorOS freezes a process whose task was swiped, even while this service is still running. */
    @Override public void onTaskRemoved(android.content.Intent rootIntent) {
        if (stopRequested || !mayWake(this)) return;
        io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this, "TASK_REMOVED keep");
        show(noticeState.invalidateTitleForTaskRemoved("正在连接手环"));
        io.github.miam1ku.mibandoplusbridge.notify.BandNotificationListener.ensureEnabled(this);
        synchronized (stopLock) {
            retryNow = true;
            stopLock.notifyAll();
        }
    }

    private void requestStop() {
        synchronized (stopLock) {
            stopRequested = true;
            stopLock.notifyAll();
        }
        heldExpiry.stop();
        int dropped = HELD_NOTIFICATIONS.failAll(new IllegalStateException("NOTIFICATION_SESSION_UNAVAILABLE"));
        if (dropped > 0) io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this,
                "NOTIFY_DROP reason=stopped count=" + dropped);
        SppDiagnosticClient active = client;
        if (active != null) active.close();
    }

    private void supervise() {
        supervisorBeatMs = android.os.SystemClock.elapsedRealtime();
        try {
            superviseLoop();
        } catch (Throwable fatal) {
            // A worker thread that dies here takes every scheduled reconnect with it, while the
            // foreground notice still says 「正在连接手环」. Keep the service recoverable instead.
            io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this,
                    "supervise crashed " + fatal.getClass().getSimpleName()
                            + (fatal.getMessage() == null ? "" : " " + fatal.getMessage()));
            running.set(false);
            try { stopForeground(STOP_FOREGROUND_REMOVE); } catch (RuntimeException ignored) { }
            try { stopSelf(); } catch (RuntimeException ignored) { }
        }
    }

    private void superviseLoop() {
        BandStateRepository repository = new BandStateRepository(this);
        long backoff = INITIAL_BACKOFF_MS;
        String status = "STARTING";
        try {
            try { repository.markSessionClosed(); } catch (RuntimeException ignored) { }
            while (!stopRequested) {
                supervisorBeatMs = android.os.SystemClock.elapsedRealtime();
                OwnershipController owner = new OwnershipController(this);
                if (!repository.isRegistered() || !owner.nativeReady()) {
                    status = "REGISTERED_NATIVE_DEVICE_REQUIRED registered="
                            + repository.isRegistered() + " mode=" + owner.mode()
                            + " ready=" + owner.nativeReady();
                    android.util.Log.i("OplusBandBridge", status);
                    show("连接已暂停");
                    break;
                }
                writeStatus("CONNECTING");
                bindHealthHost();
                String sessionDeviceId = repository.deviceId();
                AtomicInteger stored = new AtomicInteger();
                AtomicBoolean authenticated = new AtomicBoolean();
                long epoch = SESSION_IDS.incrementAndGet();
                sessionEpoch = epoch;
                SppDiagnosticClient active = new SppDiagnosticClient(this, code -> {
                    if (stopRequested || epoch != sessionEpoch) return;
                    if ("HISTORY_FRAGMENT_RECEIVED".equals(code)) {
                        coordinator.execute(() -> {
                            if (epoch == sessionEpoch && historySync != null) historySync.progress();
                        });
                    } else if ("HISTORY_FILE_ARCHIVED".equals(code)) {
                        healthReplay.request();
                        stored.incrementAndGet();
                    } else if ("HISTORY_FORMAT_UNSUPPORTED".equals(code)) {
                        healthCollectionStatus(code);
                    } else if ("HISTORY_FILE_REJECTED".equals(code) || "HISTORY_STORAGE_FAILED".equals(code)
                            || "HISTORY_CONFIRMATION_PENDING".equals(code)) {
                        // The current sync decides whether the callback can fail its batch.
                        // Its failure listener publishes the health status only when accepted.
                        coordinator.execute(() -> {
                            if (epoch == sessionEpoch && !stopRequested && historySync != null) {
                                historySync.rejected(code);
                            }
                        });
                    }
                });
                active.setSleepFiles(measurements -> {
                    try {
                        coordinator.execute(() -> {
                            if (epoch == sessionEpoch && client == active && !stopRequested) noteSleepFile(measurements);
                        });
                    } catch (java.util.concurrent.RejectedExecutionException stopping) { }
                });
                active.setVoiceFrames(frame -> {
                    if (voiceBridge == null || stopRequested) return;
                    try {
                        coordinator.execute(() -> {
                            if (epoch == sessionEpoch && !stopRequested && voiceBridge != null) {
                                voiceBridge.onVoiceFrame(frame.channel(), frame.payload());
                            }
                        });
                    } catch (java.util.concurrent.RejectedExecutionException stopping) { }
                });
                client = active;
                try {
                    active.runLive(result -> {
                        if (epoch != sessionEpoch || client != active || stopRequested
                                || !sessionDeviceId.equals(result.identity().deviceId())) {
                            throw new IllegalStateException("DEVICE_IDENTITY_CHANGED");
                        }
                        if (!new OwnershipController(this).nativeReady()) {
                            throw new IllegalStateException("NATIVE_OWNERSHIP_LOST");
                        }
                        try {
                            repository.recordVerifiedDevice(result.identity(), result.batteryPercent(), result.batteryState(), true,
                                    result.firmware(), result.hardware(), result.sku());
                            io.github.miam1ku.mibandoplusbridge.data.DeviceImageStore.requestRefresh(this);
                        } catch (Exception failure) {
                            throw new IllegalStateException(failure.getMessage(), failure);
                        }
                        if (!repository.isRegistered() || stopRequested) return;
                        authenticated.set(true);
                        bondRecovery.connected();
                        writeStatus("CONNECTED");
                        show("手环已连接");
                    }, queue -> {
                        coordinator.execute(() -> {
                        if (client != active || stopRequested) {
                            queue.close(new IllegalStateException("SESSION_CLOSED"));
                            return;
                        }
                        var admission = new OwnershipController(this).nativeAdmission();
                        if (admission == OwnershipController.NativeAdmission.BLOCKED) {
                            queue.close(new IllegalStateException("NATIVE_OWNERSHIP_LOST"));
                            requestStop();
                            return;
                        }
                        dndSync.newLink();
                        dndBandKnown = false;
                        dndAdopted.set(false);
                        synchronized (dndSyncLock) {
                            lastDndFilter = Integer.MIN_VALUE;
                            dndSyncAtNanos = 0;
                            dndPushPhone = false;
                        }
                        bandAlarmLink = new BandAlarmLink(epoch, active, queue, new AtomicBoolean());
                        commands = queue;
                        io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this,
                                "LIVE_SESSION_READY epoch=" + epoch);
                        io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this,
                                "LIVE_SESSION_OWNERSHIP epoch=" + epoch + " route=" + admission.name());
                        replayHeld();
                        calls.connected();
                        logFeatures();
                        io.github.miam1ku.mibandoplusbridge.notify.BandNotificationListener.connectionChanged();
                        io.github.miam1ku.mibandoplusbridge.notify.NativeMusic.requestRefresh(this);
                        int[] weatherEpoch = {0};
                        historySync = new LiveHistorySync(queue, coordinator,
                                () -> {
                                    weatherEpoch[0] = weatherSync.deferForecast();
                                    healthCollectionStatus("HISTORY_SYNCING");
                                }, () -> finishHistoryNotice(() -> {
                            try {
                                if (repository.recordSyncCompleted(sessionDeviceId)) {
                                    io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this,
                                            "HISTORY_SYNC completed");
                                    clearStoragePause();
                                    clearTransientCollectionStatus();
                                } else {
                                    io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this,
                                            "HISTORY_SYNC failed reason=DEVICE_CHANGED");
                                }
                            } catch (RuntimeException unavailable) {
                                healthCollectionStatus("HEALTH_STORAGE_UNAVAILABLE");
                                io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this,
                                        "HISTORY_SYNC failed reason=HEALTH_STORAGE_UNAVAILABLE");
                            }
                        }, () -> weatherSync.releaseForecast(weatherEpoch[0])), reason -> finishHistoryNotice(() -> {
                            healthCollectionStatus(reason);
                            io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this,
                                    "HISTORY_SYNC failed reason=" + reason);
                        }, () -> weatherSync.releaseForecast(weatherEpoch[0])), healthReplay::hasCapacity, 5_000,
                                () -> !stopRequested && client == active && commands == queue);
                        historySync.setDiagnostic(event ->
                                io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this, event));
                        long now = System.nanoTime();
                        sessionStartAtMs = System.currentTimeMillis();
                        loadSleepStateCapability(repository);
                        nextBatteryAt = now + TimeUnit.MINUTES.toNanos(BATTERY_POLL_MINUTES);
                        nextHealthAtElapsedMs = historyDeadlineMs(android.os.SystemClock.elapsedRealtime(),
                                historyPeriodMinutes());
                        nextWeatherAt = now + TimeUnit.MINUTES.toNanos(30);
                        bandAsleep = null;
                        bandAsleepAtElapsedMs = -1;
                        historyDeferredSinceElapsedMs = -1;
                        awakeSamples = 0;
                        quietStepsValue = Long.MIN_VALUE;
                        quietSinceElapsedMs = -1;
                        quietCheckedAtElapsedMs = -1;
                        quietBaselineSteps = -1;
                        quietSampleAtMs = 0;
                        quietSignalStale = false;
                        nightQuietResult = false;
                        nightHadQuiet = false;
                        wakeEvidence.reset();
                        wakeEvidenceCheckedAtElapsedMs = -1;
                        lastHistoryDeferLine = null;
                        boolean night = isNightWindow();
                        long remainingCooldownMs = nightRestartCooldownRemainingMs(night, sessionStartAtMs, lastNightFlushAtMs);
                        boolean restartCooldown = remainingCooldownMs > 0;
                        historyCooldownUntilElapsedMs = restartCooldown
                                ? android.os.SystemClock.elapsedRealtime() + remainingCooldownMs
                                : 0;
                        historySyncPending = !restartCooldown;
                        pendingHistoryIncludesHistory = !night;
                        if (sleepStateUnsupported) {
                            waitingForInitialSleepState = false;
                            historyStateDeadlineElapsedMs = 0;
                        } else {
                            waitingForInitialSleepState = true;
                            historyStateDeadlineElapsedMs = sleepStateDeadlineMs(android.os.SystemClock.elapsedRealtime());
                        }
                        if (restartCooldown) {
                            io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this,
                                    "HISTORY_SYNC restart cooldown active");
                        }
                        nextSleepStateAt = now + TimeUnit.MINUTES.toNanos(SLEEP_STATE_POLL_MINUTES);
                        nextNightStatsAt = now;
                        syncRequested = false;
                        maybeWakeCatchup(android.os.SystemClock.elapsedRealtime());
                        healthReplay.request();
                        if (!(night && restartCooldown)) {
                            queue.send(realtimeStats(REALTIME_STATS_START));
                            realtimeStatsStopPending = true;
                            nextNightStatsAt = now + TimeUnit.MINUTES.toNanos(NIGHT_STATS_REFRESH_MINUTES);
                            coordinator.schedule(() -> {
                                if (epoch == sessionEpoch) stopRealtimeStats();
                            }, REALTIME_STATS_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                        }
                        syncDnd();
                        // Baseline at every hour: the initial history pull waits for it.
                        requestSleepState(true);
                        });
                    }, fileId -> coordinator.execute(() -> {
                        if (client == active && !stopRequested && historySync != null) historySync.saved(fileId);
                    }), command -> {
                        if (command.getType() == 2) {
                            io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(BandLiveService.this,
                                    describeSystem(command));
                            if (epoch == sessionEpoch && client == active && commands != null && !stopRequested) {
                                noteBandRules(command);
                                noteBandDndSync(command);
                                if (command.getSubtype() == 109) adoptStoredBand();
                                applyBandManual(command);
                            }
                            noteBandWearingMode(command);
                            noteDisplayItems(command);
                            noteWidgets(epoch, command);
                            if (command.getSubtype() == 78 || command.getSubtype() == 79) {
                                coordinator.execute(() -> {
                                    if (epoch == sessionEpoch && client == active && commands != null && !stopRequested) {
                                        noteSleep(command);
                                    }
                                });
                            }
                        } else if (command.getType() == 10 || command.getType() == 7 || command.getType() == 18
                                || deviceLogReceiver != null) {
                            io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(BandLiveService.this,
                                    "rx type=" + command.getType() + " subtype=" + command.getSubtype()
                                            + " status=" + command.getStatus());
                        } else if (!isKnownCommandType(command.getType())) {
                            io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(BandLiveService.this,
                                    "rx unknown type=" + command.getType()
                                            + " subtype=" + (command.hasSubtype() ? command.getSubtype() : -1)
                                            + " status=" + (command.hasStatus() ? command.getStatus() : -1)
                                            + " bytes=" + command.getSerializedSize());
                        }
                        if (command.getType() == io.github.miam1ku.mibandoplusbridge.protocol.BandAivsCommand.TYPE_AIVS
                                && voiceBridge != null) {
                            try {
                                coordinator.execute(() -> {
                                    if (epoch == sessionEpoch && !stopRequested && voiceBridge != null) {
                                        voiceBridge.onBandCommand(command);
                                    }
                                });
                            } catch (java.util.concurrent.RejectedExecutionException stopping) { }
                        }
                        if (command.getType() == 7) {
                            android.util.Log.i("OplusBandBridge", "NOTIFY_IN subtype=" + command.getSubtype()
                                    + " status=" + command.getStatus());
                            if (command.getSubtype() == 16 && command.hasNotification()
                                    && command.getNotification().hasNotificationIconQuery()) {
                                offerIcon(command.getNotification().getNotificationIconQuery().getPackage());
                            }
                            if (command.getSubtype() == 15 && command.hasNotification()
                                    && command.getNotification().hasNotificationIconRequest()) {
                                uploadIcon(active, command.getNotification().getNotificationIconRequest());
                            }
                            if (epoch == sessionEpoch && client == active && calls != null) calls.onBandCommand(command);
                        }
                        if (command.getType() == 2 && command.getSubtype() == 17) {
                            var findSession = commands;
                            main.post(() -> {
                                if (findSession != null && epoch == sessionEpoch && client == active
                                        && commands == findSession && !stopRequested) {
                                    io.github.miam1ku.mibandoplusbridge.notify.FindPhone.onBandCommand(BandLiveService.this, command, findSession);
                                }
                            });
                        }
                        if (command.getType() == 18) {
                            main.post(() -> {
                                if (epoch != sessionEpoch || client != active || commands == null || stopRequested) return;
                                if (command.getSubtype() == 0) {
                                    io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(
                                            BandLiveService.this, "MUSIC_REQ");
                                    if (!io.github.miam1ku.mibandoplusbridge.notify.PhoneMusic.attached()) replyMusic();
                                }
                                io.github.miam1ku.mibandoplusbridge.notify.NativeMusic
                                        .onBandCommand(BandLiveService.this, command);
                            });
                        }
                        if (command.getType() == 2 && command.getSubtype() == 43) {
                            main.post(() -> {
                                if (epoch == sessionEpoch && client == active && commands != null && !stopRequested) {
                                    replySilent();
                                }
                            });
                        }
                        if (command.getType() == 17 && command.getSubtype() == 16
                                && epoch == sessionEpoch && client == active && commands != null && !stopRequested) {
                            var action = io.github.miam1ku.mibandoplusbridge.protocol.BandAlarmCommand.phoneAlarmAction(command);
                            if (action != null) {
                                io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(BandLiveService.this,
                                        "ALARM_FROM_BAND op=" + action.opCode());
                                if (!BridgePhoneAlarm.fromBand(BandLiveService.this, action.opCode(), action.alarmId(), epoch)) {
                                    io.github.miam1ku.mibandoplusbridge.integration.PhoneAlarmProvider.offer(action.opCode(), action.alarmId(), epoch);
                                }
                            }
                        }
                        if (command.getType() == 10 && epoch == sessionEpoch && client == active && !stopRequested) {
                            weatherSync.onCommand(command, commands);
                        }
                        if (command.getType() == 8 && command.getSubtype() == 47 && command.hasHealth()
                                && command.getHealth().hasRealTimeStats()) {
                            Integer steps = reportedRealtimeSteps(command.getHealth().getRealTimeStats());
                            if (steps != null) {
                                long receivedAtMs = System.currentTimeMillis();
                                coordinator.execute(() -> {
                                    if (epoch != sessionEpoch || client != active || commands == null || stopRequested) return;
                                    try {
                                        repository.recordDailySteps(sessionDeviceId, steps, receivedAtMs, true);
                                    } catch (RuntimeException ignored) { }
                                    if (steps > 0) stopRealtimeStats();
                                });
                            }
                        }
                        if (command.getType() == 8 && command.hasHealth()) {
                            var health = command.getHealth();
                            if (command.getSubtype() == 10 && command.getStatus() == 0 && health.hasHeartRate()) {
                                var hr = health.getHeartRate();
                                io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(BandLiveService.this,
                                        "HEALTH_CFG heart_rate interval=" + (hr.hasInterval() ? hr.getInterval() : "unknown")
                                                + " alarmHigh=" + (hr.hasAlarmHighEnabled() ? hr.getAlarmHighEnabled() : "unknown")
                                                + " highThreshold=" + (hr.hasAlarmHighThreshold() ? hr.getAlarmHighThreshold() : "unknown")
                                                + " alarmLow=" + (hr.getHeartRateAlarmLow().hasAlarmLowEnabled()
                                                        ? hr.getHeartRateAlarmLow().getAlarmLowEnabled() : "unknown")
                                                + " lowThreshold=" + (hr.getHeartRateAlarmLow().hasAlarmLowThreshold()
                                                        ? hr.getHeartRateAlarmLow().getAlarmLowThreshold() : "unknown"));
                            }
                            if (command.getSubtype() == 8 && health.hasSpo2()) {
                                io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(BandLiveService.this,
                                        "HEALTH_CFG spo2 mode=" + health.getSpo2().getMode().getNumber()
                                                + " alarm=" + health.getSpo2().hasAlarmLow()
                                                + (health.getSpo2().hasAlarmLow()
                                                        ? " threshold=" + health.getSpo2().getAlarmLow().getAlarmLowThreshold()
                                                        : ""));
                            }
                            if (command.getSubtype() == 14 && health.hasStress()) {
                                io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(BandLiveService.this,
                                        "HEALTH_CFG stress allDay=" + health.getStress().getAllDayTracking());
                            }
                            if (command.getSubtype() == 12 && health.hasStandingReminder()) {
                                var standing = health.getStandingReminder();
                                io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(BandLiveService.this,
                                        "HEALTH_CFG standing enabled=" + standing.getEnabled()
                                                + " start=" + standing.getStart().getHour() + ":"
                                                + standing.getStart().getMinute()
                                                + " end=" + standing.getEnd().getHour() + ":"
                                                + standing.getEnd().getMinute());
                            }
                        }
                        if (command.getType() == io.github.miam1ku.mibandoplusbridge.protocol.BandWorkoutCommand.TYPE
                                && (command.getSubtype() == io.github.miam1ku.mibandoplusbridge.protocol.BandWorkoutCommand.SUBTYPE_OPEN
                                        || command.getSubtype() == io.github.miam1ku.mibandoplusbridge.protocol.BandWorkoutCommand.SUBTYPE_STATUS)) {
                            coordinator.execute(() -> {
                                if (epoch == sessionEpoch && !stopRequested && workoutGps != null) {
                                    workoutGps.onCommand(command);
                                }
                            });
                        }
                        if (command.getType() == 8 && command.hasStatus() && command.getStatus() != 0) {
                            coordinator.execute(() -> {
                                if (epoch == sessionEpoch && historySync != null) historySync.onCommand(command);
                            });
                        }
                    });
                    status = "CLOSED files=" + stored.get();
                } catch (Exception failure) {
                    status = failure instanceof SppDiagnosticClient.Failure typed
                            ? typed.code : failure.getClass().getSimpleName();
                    if ("OFFICIAL_PAIRING_REQUIRED".equals(status)) repairBond();
                    show(statusCopy(status));
                } finally {
                    var disconnectedQueue = commands;
                    client = null;
                    commands = null;
                    bandAlarmLink = null;
                    io.github.miam1ku.mibandoplusbridge.notify.FindPhone.stopSession(disconnectedQueue);
                    supervisorBeatMs = android.os.SystemClock.elapsedRealtime();
                    realtimeStatsStopPending = false;
                    try {
                        coordinator.execute(() -> {
                            if (epoch == sessionEpoch && commands == null && historySync != null) {
                                historySync.close();
                                historySync = null;
                                manualSyncRequested.set(false);
                                manualSyncRequestedAtMs = 0;
                                clearTransientCollectionStatus();
                            }
                        });
                    } catch (java.util.concurrent.RejectedExecutionException stopping) { }
                    weatherSync.onDisconnected(disconnectedQueue);
                    if (voiceBridge != null) voiceBridge.onDisconnect();
                    if (workoutGps != null) workoutGps.onDisconnected();
                    calls.disconnected();
                    onCoalescerDisconnected();
                    io.github.miam1ku.mibandoplusbridge.notify.BandNotificationListener.connectionChanged();
                    try { repository.markSessionClosed(sessionDeviceId); } catch (RuntimeException ignored) { }
                }
                if (authenticated.get()) backoff = INITIAL_BACKOFF_MS;
                if (stopRequested) break;
                long delay = reconnectDelayMs(status, backoff);
                writeStatus(status);
                io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this,
                        "LIVE_RETRY status=" + status + " delayMs=" + delay);
                if (!waitForRetry(delay)) break;
                supervisorBeatMs = android.os.SystemClock.elapsedRealtime();
                if (!authenticated.get() && retryable(status)) backoff = Math.min(backoff * 2, MAX_BACKOFF_MS);
            }
        } finally {
            writeStatus(stopRequested ? "STOPPED" : status);
            running.set(false);
            stopped.countDown();
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
        }
    }

    public static void reloadOppoHealthIntegration() {
        BandLiveService live = instance;
        if (live == null) return;
        live.main.post(() -> {
            if (live.stopRequested) return;
            if (OppoHealthIntegration.enabled(live)) live.bindHealthHost();
            else {
                io.github.miam1ku.mibandoplusbridge.notify.HealthListenerState.connected(false);
                live.unbindHealthHost();
                live.healthHostStatus("DISABLED");
                if (live.healthReplay != null) live.healthReplay.request();
            }
        });
    }

    private void bindHealthHost() {
        if (healthBound || stopRequested) return;
        if (!OppoHealthIntegration.enabled(this)) {
            healthHostStatus("DISABLED");
            return;
        }
        try {
            if (!io.github.miam1ku.mibandoplusbridge.HostIdentity.installed(this, HEALTH_PACKAGE)) {
                healthHostStatus("UNAVAILABLE");
                return;
            }
            var service = getPackageManager().getServiceInfo(HEALTH_SERVICE, 0);
            // Version drift is a one-time home-screen hint, not a reason to refuse the import bind.
            if (!service.enabled || !service.exported
                    || !service.applicationInfo.enabled || !HEALTH_PACKAGE.equals(service.processName)
                    || (service.permission != null && !service.permission.isBlank())) {
                healthHostStatus("UNAVAILABLE");
                return;
            }
            main.post(() -> {
                if (healthBound || stopRequested || !OppoHealthIntegration.enabled(this)
                        || !new BandStateRepository(this).isRegistered()) return;
                try {
                    healthBound = bindService(new Intent().setComponent(HEALTH_SERVICE), healthConnection, BIND_AUTO_CREATE);
                    if (!healthBound) {
                        healthHostStatus("UNAVAILABLE");
                        reviveHealth();
                    }
                } catch (RuntimeException unavailable) {
                    healthHostStatus("UNAVAILABLE");
                    reviveHealth();
                }
            });
        } catch (android.content.pm.PackageManager.NameNotFoundException unavailable) {
            healthHostStatus("UNAVAILABLE");
        }
    }

    private void unbindHealthHost() {
        if (healthBound) {
            unbindService(healthConnection);
            healthBound = false;
        }
    }

    private void reviveHealth() {
        HostKeepAlive.startHealthAsync(this, () -> main.post(() -> {
            if (!stopRequested) bindHealthHost();
        }));
    }

    private void healthHostStatus(String status) {
        var prefs = getSharedPreferences("live-service", MODE_PRIVATE);
        if (status.equals(prefs.getString("healthHostStatus", ""))) return;
        prefs.edit().putString("healthHostStatus", status).apply();
        getContentResolver().notifyChange(io.github.miam1ku.mibandoplusbridge.integration.DeviceCardProvider.URI, null);
    }

    private void healthCollectionStatus(String status) {
        getSharedPreferences("live-service", MODE_PRIVATE).edit().putString("healthCollectionStatus", status).apply();
        getContentResolver().notifyChange(io.github.miam1ku.mibandoplusbridge.integration.DeviceCardProvider.URI, null);
    }
    /** A later successful round clears a storage pause that already ended. */
    private void clearStoragePause() {
        String current = getSharedPreferences("live-service", MODE_PRIVATE)
                .getString("healthCollectionStatus", "");
        if ("HEALTH_STORAGE_UNAVAILABLE".equals(current) || "HISTORY_STORAGE_FAILED".equals(current)) {
            healthCollectionStatus("");
        }
    }

    private void clearTransientCollectionStatus() {
        String current = getSharedPreferences("live-service", MODE_PRIVATE)
                .getString("healthCollectionStatus", "");
        if ("HISTORY_SYNCING".equals(current) || "HISTORY_SYNC_QUEUED".equals(current)) {
            healthCollectionStatus("");
        }
    }


    /** 45 starts the band's live-stats stream, 46 stops it, 47 is the periodic event. */
    private static nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.Command realtimeStats(int subtype) {
        return nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.Command.newBuilder()
                .setType(8).setSubtype(subtype).build();
    }

    static boolean isNightWindow(int hour) {
        return hour >= NIGHT_START_HOUR || hour < NIGHT_END_HOUR;
    }

    private static boolean isNightWindow() {
        return isNightWindow(java.time.LocalTime.now().getHour());
    }

    static boolean nightStillSuppressed(int hour, boolean wakeEvidence) {
        return isSleepProtectionWindow(hour) && !wakeEvidence;
    }

    public static boolean isSleepProtectionWindow(int hour) {
        return hour >= NIGHT_START_HOUR || hour < NIGHT_HARD_END_HOUR;
    }

    private static boolean isSleepSuppressionWindow() {
        return isSleepProtectionWindow(java.time.LocalTime.now().getHour());
    }

    /**
     * The band's own sleep state is the cheapest wake evidence. History stays gated until 14:00
     * without evidence, so keep asking through the late-morning hold until the band says awake;
     * a fresh process at noon otherwise never learns it and waits for the hard end.
     */
    static boolean shouldPollSleepState(int hour, boolean nightTrackingEnabled, boolean wakeObserved) {
        if (!nightTrackingEnabled) return false;
        if (isNightWindow(hour)) return true;
        return isSleepProtectionWindow(hour) && !wakeObserved;
    }

    private boolean shouldPollSleepStateNow() {
        return shouldPollSleepState(java.time.LocalTime.now().getHour(), nightTrackingEnabled(),
                wakeEvidence.observed());
    }

    private boolean nightTrackingEnabled() {
        return !sleepStateUnsupported;
    }

    static long historyPeriodMinutes(int hour) {
        return isNightWindow(hour) ? NIGHT_POLL_MINUTES : IDLE_POLL_MINUTES;
    }

    private static long historyPeriodMinutes() {
        return historyPeriodMinutes(java.time.LocalTime.now().getHour());
    }

    static long historyDeadlineMs(long nowElapsedMs, long periodMinutes) {
        return nowElapsedMs + TimeUnit.MINUTES.toMillis(periodMinutes);
    }

    static boolean historyDue(long nowElapsedMs, long deadlineElapsedMs) {
        return nowElapsedMs >= deadlineElapsedMs;
    }

    static long nightStatsRefreshMinutes() {
        return NIGHT_STATS_REFRESH_MINUTES;
    }

    static long quietSampleMaxAgeMinutes() {
        return QUIET_SAMPLE_MAX_AGE_MINUTES;
    }

    static long nightPollMinutes() {
        return NIGHT_POLL_MINUTES;
    }

    public static boolean sleepStateUnsupportedForCurrentDevice(Context context) {
        try {
            String deviceId = new BandStateRepository(context).deviceId();
            return !deviceId.isBlank() && context.getSharedPreferences(LIVE_PREFS, MODE_PRIVATE)
                    .getBoolean(sleepUnsupportedKey(deviceId), false);
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private static String sleepUnsupportedKey(String deviceId) {
        return "sleepStateUnsupported_" + deviceId;
    }

    private static String lastNightFlushKey(String deviceId) {
        return LAST_NIGHT_FLUSH + "_" + deviceId;
    }

    private void loadSleepStateCapability(BandStateRepository repository) {
        String deviceId = repository.deviceId();
        sleepStateUnsupported = !deviceId.isBlank() && getSharedPreferences(LIVE_PREFS, MODE_PRIVATE)
                .getBoolean(sleepUnsupportedKey(deviceId), false);
        sleepStateMisses = 0;
        lastNightFlushAtMs = deviceId.isBlank() ? 0
                : getSharedPreferences(LIVE_PREFS, MODE_PRIVATE).getLong(lastNightFlushKey(deviceId), 0);
    }

    private void persistSleepStateUnsupported(boolean unsupported) {
        try {
            String deviceId = new BandStateRepository(this).deviceId();
            if (deviceId.isBlank()) return;
            getSharedPreferences(LIVE_PREFS, MODE_PRIVATE).edit()
                    .putBoolean(sleepUnsupportedKey(deviceId), unsupported).apply();
        } catch (RuntimeException ignored) { }
    }

    @androidx.annotation.WorkerThread
    private void noteSleepStateMiss() {
        io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this, "SLEEP_STATE query missed");
        android.util.Log.i("OplusBandBridge", "SLEEP_STATE_QUERY_FAILED");
        sleepStateMisses++;
        if (sleepStateMisses < SLEEP_STATE_MISS_LIMIT || sleepStateUnsupported) return;
        sleepStateUnsupported = true;
        waitingForInitialSleepState = false;
        historyStateDeadlineElapsedMs = 0;
        persistSleepStateUnsupported(true);
        io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this,
                "SLEEP_STATE unsupported, switching to quiet heuristic");
    }

    @androidx.annotation.WorkerThread
    private void resetQuietTracker() {
        quietStepsValue = Long.MIN_VALUE;
        quietSinceElapsedMs = -1;
        quietCheckedAtElapsedMs = -1;
        quietBaselineSteps = -1;
        quietSampleAtMs = 0;
        quietSignalStale = false;
        nightQuietResult = false;
        nightHadQuiet = false;
    }

    /**
     * The only place that advances the quiet tracker. It runs on the coordinator thread before
     * any history gate is evaluated, so gate reads stay side-effect free.
     */
    @androidx.annotation.WorkerThread
    private void advanceQuietTracker() {
        if (!isSleepSuppressionWindow()) {
            resetQuietTracker();
            return;
        }
        long nowElapsedMs = android.os.SystemClock.elapsedRealtime();
        if (!sleepCheckDue(nowElapsedMs, quietCheckedAtElapsedMs)) return;
        quietCheckedAtElapsedMs = nowElapsedMs;
        long nowMs = System.currentTimeMillis();
        long steps;
        long stepsAt;
        try {
            var sample = new BandStateRepository(this).stepSample();
            steps = sample.total();
            stepsAt = sample.measuredAtMs();
        } catch (RuntimeException unavailable) {
            boolean changed = !quietSignalStale;
            if (changed) requestNightStatsRefreshNow();
            quietSignalStale = true;
            nightQuietResult = true;
            if (changed) {
                io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this,
                        "SLEEP_QUIET stale=true quiet=true steps=unavailable");
            }
            return;
        }
        if (steps < 0 || staleStepSample(nowMs, stepsAt)) {
            boolean changed = !quietSignalStale;
            if (changed) requestNightStatsRefreshNow();
            quietSignalStale = true;
            // Unknown is not awake. Keep history suppressed and request a fresh 8/45 sample.
            nightQuietResult = true;
            if (changed) {
                io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this,
                        "SLEEP_QUIET stale=true quiet=true steps=" + steps);
            }
            return;
        }
        boolean newSample = stepsAt != quietSampleAtMs;
        boolean wasQuiet = nightQuietResult;
        boolean counterReset = quietCounterReset(quietStepsValue, quietSampleAtMs, steps, stepsAt);
        quietSampleAtMs = stepsAt;
        quietSignalStale = false;
        if (quietStepsValue == Long.MIN_VALUE) {
            quietStepsValue = steps;
            quietBaselineSteps = steps;
            quietSinceElapsedMs = nowElapsedMs;
            nightQuietResult = false;
        } else if (counterReset) {
            // A daily reset is not movement. Preserve the established quiet period.
            quietStepsValue = steps;
            quietBaselineSteps = steps;
            nightQuietResult = quietElapsed(nowElapsedMs, quietSinceElapsedMs);
        } else if (steps != quietStepsValue) {
            if (quietStepNoise(steps, quietBaselineSteps)) {
                // A handful of pedometer ticks do not end sleep; keep the original start.
                quietStepsValue = steps;
                nightQuietResult = quietElapsed(nowElapsedMs, quietSinceElapsedMs);
            } else {
                wakeEvidence.observe();
                quietStepsValue = steps;
                quietBaselineSteps = steps;
                quietSinceElapsedMs = nowElapsedMs;
                nightQuietResult = false;
            }
        } else {
            nightQuietResult = quietElapsed(nowElapsedMs, quietSinceElapsedMs);
        }
        if (newSample || wasQuiet != nightQuietResult) {
            io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this,
                    "SLEEP_QUIET stale=false quiet=" + nightQuietResult + " steps=" + steps);
        }
    }

    private void requestNightStatsRefreshNow() {
        nextNightStatsAt = System.nanoTime();
    }

    static boolean quietSuppressesHistory(boolean quiet, boolean stale) {
        return quiet || stale;
    }

    static boolean quietConfirmsEpisode(boolean quiet, boolean stale) {
        return quiet && !stale;
    }

    private boolean nightQuietObserved() {
        return quietSuppressesHistory(nightQuietResult, quietSignalStale);
    }

    static boolean sleepCheckDue(long nowElapsedMs, long previousElapsedMs) {
        return previousElapsedMs < 0 || nowElapsedMs - previousElapsedMs >= 60_000L;
    }

    static boolean staleStepSample(long nowMs, long stepsAtMs) {
        return stepsAtMs <= 0 || stepsAtMs > nowMs
                || nowMs - stepsAtMs > TimeUnit.MINUTES.toMillis(QUIET_SAMPLE_MAX_AGE_MINUTES);
    }

    static boolean quietCounterReset(long previousSteps, long previousAtMs, long steps, long stepsAtMs) {
        if (previousSteps == Long.MIN_VALUE) return false;
        if (steps < previousSteps) return true;
        if (previousAtMs <= 0 || stepsAtMs <= previousAtMs) return false;
        var zone = java.time.ZoneId.systemDefault();
        return !java.time.Instant.ofEpochMilli(previousAtMs).atZone(zone).toLocalDate()
                .equals(java.time.Instant.ofEpochMilli(stepsAtMs).atZone(zone).toLocalDate());
    }

    static boolean quietStepNoise(long steps, long baselineSteps) {
        return baselineSteps >= 0 && steps >= baselineSteps
                && steps - baselineSteps < QUIET_WAKE_STEPS;
    }

    static boolean quietElapsed(long nowElapsedMs, long quietSinceElapsedMs) {
        return quietSinceElapsedMs >= 0
                && nowElapsedMs - quietSinceElapsedMs >= TimeUnit.MINUTES.toMillis(QUIET_STEPS_MINUTES);
    }

    static boolean shouldRequestHistory(boolean night, boolean unsupported, Boolean bandAsleep,
            boolean waitingInitial, boolean quiet, boolean cooldownActive, boolean stale) {
        if (waitingInitial || cooldownActive) return false;
        if (!unsupported) return !Boolean.TRUE.equals(bandAsleep);
        if (stale) return false;
        return !quiet;
    }

    static boolean nightAwakeConfirmed(boolean night, int awakeSamples) {
        return !night || awakeSamples >= AWAKE_CONFIRM_SAMPLES;
    }

    private void updateNightTransition(long nowElapsedMs) {
        boolean suppressionWindow = isSleepSuppressionWindow();
        if (suppressionWindow) {
            advanceQuietTracker();
            boolean quiet = nightQuietObserved();
            if (quietConfirmsEpisode(quiet, quietSignalStale)) {
                if (!nightHadQuiet) {
                    wakeEvidence.beginEpisode(System.currentTimeMillis());
                    wakeEvidenceCheckedAtElapsedMs = -1;
                    awakeSamples = 0;
                }
                nightHadQuiet = true;
            } else if (!quiet && nightHadQuiet) {
                nightHadQuiet = false;
                // A real step sample ended quiet while still inside the suppression window. This
                // is an awake sync, so a full history list remains deferred until after 08:00.
                syncRequested = true;
                nextHealthAtElapsedMs = nowElapsedMs;
                io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this,
                        "HISTORY_SYNC quiet ended wake catch-up");
            }
        }
        if (!suppressionWindow) {
            resetQuietTracker();
            wakeEvidence.reset();
            wakeEvidenceCheckedAtElapsedMs = -1;
            awakeSamples = 0;
        }
    }

    /** A daytime session after a night flush gets one full history pass. */
    private void maybeWakeCatchup(long nowElapsedMs) {
        var now = java.time.ZonedDateTime.now();
        if (!wakeCatchupNightMatches(now, lastNightFlushAtMs)) return;
        int hour = now.getHour();
        long nowMs = now.toInstant().toEpochMilli();
        if (nightStillSuppressed(hour, wakeEvidence(nowMs))) return;
        try {
            String deviceId = new BandStateRepository(this).deviceId();
            if (deviceId.isBlank()) return;
            String today = now.toLocalDate().toString();
            String key = WAKE_CATCHUP_DATE + "_" + deviceId;
            var prefs = getSharedPreferences(LIVE_PREFS, MODE_PRIVATE);
            if (today.equals(prefs.getString(key, ""))) return;
            prefs.edit().putString(key, today).apply();
            syncRequested = true;
            nextHealthAtElapsedMs = nowElapsedMs;
            io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this,
                    "HISTORY_SYNC wake catch-up");
        } catch (RuntimeException ignored) { }
    }

    static boolean wakeCatchupNightMatches(java.time.ZonedDateTime now, long flushAtMs) {
        if (flushAtMs <= 0 || isNightWindow(now.getHour())) return false;
        var day = now.toLocalDate();
        var zone = now.getZone();
        long start = day.minusDays(1).atTime(NIGHT_START_HOUR, 0).atZone(zone).toInstant().toEpochMilli();
        long end = day.atTime(NIGHT_END_HOUR, 0).atZone(zone).toInstant().toEpochMilli();
        return flushAtMs >= start && flushAtMs < end && flushAtMs <= now.toInstant().toEpochMilli();
    }

    private boolean wakeEvidence(long nowMs) {
        if (wakeEvidence.observed()) return true;
        long nowElapsedMs = android.os.SystemClock.elapsedRealtime();
        if (!sleepStateUnsupported && wakeStateConfirmed(bandAsleep, awakeSamples,
                nowElapsedMs, bandAsleepAtElapsedMs)) {
            wakeEvidence.observe();
            return true;
        }
        var localNow = java.time.Instant.ofEpochMilli(nowMs).atZone(java.time.ZoneId.systemDefault());
        long evidenceStartMs = archivedWakeEvidenceStartMs(localNow);
        if (evidenceStartMs < 0) return false;
        if (!sleepCheckDue(nowElapsedMs, wakeEvidenceCheckedAtElapsedMs)) return false;
        wakeEvidenceCheckedAtElapsedMs = nowElapsedMs;
        if (bandSleepClosed(evidenceStartMs, nowMs)) wakeEvidence.observe();
        return wakeEvidence.observed();
    }

    static long archivedWakeEvidenceStartMs(java.time.ZonedDateTime now) {
        int hour = now.getHour();
        if (hour < NIGHT_END_HOUR || hour >= NIGHT_HARD_END_HOUR) return -1;
        long nightStart = now.toLocalDate().minusDays(1).atTime(NIGHT_START_HOUR, 0)
                .atZone(now.getZone()).toInstant().toEpochMilli();
        return Math.max(nightStart, now.toInstant().toEpochMilli() - TimeUnit.HOURS.toMillis(12));
    }

    /** The latest stored sleep interval is closed only when firmware wrote open == 0. */
    private boolean bandSleepClosed(long evidenceStartMs, long nowMs) {
        try (io.github.miam1ku.mibandoplusbridge.data.HealthRecordStore store =
                     new io.github.miam1ku.mibandoplusbridge.data.HealthRecordStore(this)) {
            String deviceId = new BandStateRepository(this).deviceId();
            if (deviceId.isBlank()) return false;
            var rows = store.storedRecords(deviceId, "sleep_interval",
                    evidenceStartMs, nowMs);
            var latest = rows.stream()
                    .max(java.util.Comparator.comparingLong(record -> record.endMs))
                    .orElse(null);
            // The store returns overlapping intervals, including some that end after the query.
            return latest != null && latest.complete && latest.endMs >= evidenceStartMs
                    && wakeEvidence.acceptsClosedInterval(latest.endMs, nowMs);
        } catch (Exception unavailable) {
            io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this,
                    "SLEEP_GATE sleep interval unavailable=" + unavailable.getClass().getSimpleName());
            return false;
        }
    }

    private void persistNightCooldown() {
        lastNightFlushAtMs = System.currentTimeMillis();
        try {
            String deviceId = new BandStateRepository(this).deviceId();
            if (!deviceId.isBlank()) {
                getSharedPreferences(LIVE_PREFS, MODE_PRIVATE).edit()
                        .putLong(lastNightFlushKey(deviceId), lastNightFlushAtMs).apply();
            }
        } catch (RuntimeException ignored) { }
    }

    static Integer reportedRealtimeSteps(XiaomiProto.RealTimeStats stats) {
        if (!stats.hasSteps()) return null;
        int steps = stats.getSteps();
        return steps >= 0 && steps <= 200_000 ? steps : null;
    }

    /** Ends the live-stats stream once; a running stream keeps the band measuring heart rate. */
    private void stopRealtimeStats() {
        if (!realtimeStatsStopPending) return;
        realtimeStatsStopPending = false;
        var queue = commands;
        if (queue == null || stopRequested) return;
        queue.send(realtimeStats(REALTIME_STATS_STOP));
    }

    static boolean supervisorStalled(boolean running, boolean sessionActive, long beatMs, long nowElapsedMs) {
        return running && !sessionActive && beatMs != 0L && nowElapsedMs - beatMs > SUPERVISOR_STALL_MS;
    }

    // ScheduledExecutorService suppresses all later runs if one execution throws.
    static Runnable resilientTick(Runnable work, java.util.function.Consumer<RuntimeException> report) {
        return () -> {
            try {
                work.run();
            } catch (RuntimeException failure) {
                try {
                    report.accept(failure);
                } catch (RuntimeException unavailable) {
                    // A failing diagnostic must not cancel the periodic task either.
                }
            }
        };
    }

    private void reportTickFailure(RuntimeException failure) {
        String line = "LIVE_TICK_FAILED cause=" + failure.getClass().getSimpleName();
        android.util.Log.w("OplusBandBridge", line);
        io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this, line);
    }

    private void tick() {
        if (stopRequested) return;
        var queue = commands;
        long nowElapsed = android.os.SystemClock.elapsedRealtime();
        if (queue != null) {
            supervisorBeatMs = nowElapsed;
        } else if (supervisorStalled(running.get(), false, supervisorBeatMs, nowElapsed)) {
            long beatAge = nowElapsed - supervisorBeatMs;
            // The coordinator survives a process freeze, so it can put the worker back after the
            // frozen supervisor thread died while disconnected. Re-entry is harmless:
            // SppDiagnosticClient admits one live session at a time.
            supervisorBeatMs = nowElapsed;
            io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this,
                    "supervise stalled " + (beatAge / 1000) + "s, restarting");
            if (isNightWindow()) {
                historySyncPending = false;
                historyDeferredSinceElapsedMs = -1;
                nextHealthAtElapsedMs = historyDeadlineMs(nowElapsed, NIGHT_RESTART_COOLDOWN_MINUTES);
                historyCooldownUntilElapsedMs = nextHealthAtElapsedMs;
                persistNightCooldown();
                io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this,
                        "HISTORY_SYNC night restart cooldown");
            }
            try {
                worker.execute(this::supervise);
            } catch (java.util.concurrent.RejectedExecutionException stopping) { }
        }
        if (queue == null || historySync == null) return;
        if (!healthBound) bindHealthHost();
        if (!new BandStateRepository(this).isRegistered()) {
            requestStop();
            return;
        }
        if (!checkLiveOwnership()) return;
        long now = System.nanoTime();
        updateNightTransition(nowElapsed);
        if (now >= nextBatteryAt) {
            nextBatteryAt = now + TimeUnit.MINUTES.toNanos(BATTERY_POLL_MINUTES);
            queue.request(nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.Command
                    .newBuilder().setType(2).setSubtype(1).build(), 2, 1)
                    .whenComplete((ignored, error) -> {
                        // A failed poll is not a link transition. The supervisor owns live status.
                        if (error != null && queue == commands) {
                            io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this, "BATTERY_REFRESH_FAILED");
                        }
                    });
        }
        if (isSleepSuppressionWindow() && running.get() && now >= nextNightStatsAt) {
            nextNightStatsAt = now + TimeUnit.MINUTES.toNanos(NIGHT_STATS_REFRESH_MINUTES);
            var statsQueue = commands;
            if (statsQueue != null && !realtimeStatsStopPending) {
                statsQueue.send(realtimeStats(REALTIME_STATS_START));
                realtimeStatsStopPending = true;
                long epoch = sessionEpoch;
                coordinator.schedule(() -> {
                    if (epoch == sessionEpoch) stopRealtimeStats();
                }, REALTIME_STATS_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            }
        }
        if (now >= nextSleepStateAt) {
            nextSleepStateAt = now + TimeUnit.MINUTES.toNanos(SLEEP_STATE_POLL_MINUTES);
            // A nap holds pending history the same way a night does, so keep asking until awake.
            if (shouldPollSleepStateNow()
                    || (historySyncPending && Boolean.TRUE.equals(bandAsleep))) {
                requestSleepState(true);
            }
        }
        if (sleepStateWaitExpired(waitingForInitialSleepState, nowElapsed, historyStateDeadlineElapsedMs)) {
            waitingForInitialSleepState = false;
            io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this,
                    "HISTORY_SYNC sleep-state timeout, checking pending history");
        }
        boolean manualRequested = isManualSyncOverrideActive(manualSyncRequested,
                manualSyncRequestedAtMs, android.os.SystemClock.elapsedRealtime());
        if (syncRequested || manualRequested || historyDue(nowElapsed, nextHealthAtElapsedMs)) {
            boolean explicitRequest = syncRequested;
            boolean historical = manualRequested || (explicitRequest && !isNightWindow());
            syncRequested = false;
            long periodMinutes = historyPeriodMinutes();
            nextHealthAtElapsedMs = historyDeadlineMs(nowElapsed, periodMinutes);
            // Each trigger must report its own verdict, even if an earlier pending pull
            // was already deferred for the same reason. Subsequent ticks still deduplicate.
            lastHistoryDeferLine = null;
            io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this,
                    "HISTORY_SYNC trigger=" + (manualRequested ? "manual" : explicitRequest ? "request" : "periodic")
                            + " nextMinutes=" + periodMinutes);
            requestHistoryWhenAwake(historical);
        }
        // Pending work may become eligible on timeout or when the suppression window ends.
        flushPendingHistory();
        if (now >= nextWeatherAt) {
            nextWeatherAt = now + TimeUnit.MINUTES.toNanos(30);
            weatherSync.sendIfChanged();
        }
        maybeWakeCatchup(nowElapsed);
    }

    static void finishHistoryNotice(Runnable notice, Runnable releaseForecast) {
        try {
            notice.run();
        } finally {
            releaseForecast.run();
        }
    }

    static long reconnectDelayMs(String status, long backoff) {
        // Recheck ownership at the top of the supervisor loop immediately. If it is
        // still lost, stop the service instead of leaving an inactive instance for two minutes.
        if ("NATIVE_OWNERSHIP_LOST".equals(status)) return 0;
        return retryable(status) ? backoff : QUIET_BACKOFF_MS;
    }

    private static boolean retryable(String code) {
        if (code.indexOf('_') < 0) return true;
        return switch (code) {
            case "BLUETOOTH_DISABLED", "DIAGNOSTIC_TIMEOUT", "CANCELLED", "CONNECTION_ALREADY_ACTIVE",
                    "USER_LOCKED", "EMPTY_SOCKET_READ", "CLOSED", "CONNECT_TIMEOUT" -> true;
            // A missing bond fails before the socket exists, so retrying is cheap and the band
            // comes back within seconds of whoever restores the bond.
            case "OFFICIAL_PAIRING_REQUIRED" -> true;
            // Link loss is not a bad binding. Quiet backoff left the band down for two minutes.
            default -> code.startsWith("CLOSED") || code.startsWith("BLE_");
        };
    }

    /** reason is the hidden unbond extra. 9 means some app removed the bond; 1 means auth failed. */
    private void noteBond(Context context, Intent intent) {
        int state = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.ERROR);
        int previous = intent.getIntExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, BluetoothDevice.ERROR);
        int reason = intent.getIntExtra("android.bluetooth.device.extra.REASON", -1);
        BluetoothDevice device = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice.class);
        String ours = "unknown";
        if (device != null) {
            try {
                ours = String.valueOf(new BandStateRepository(context).matchesAddress(device.getAddress()));
            } catch (RuntimeException locked) { }
        }
        io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(context, "bond changed state=" + state
                + "/" + bondName(state) + " prev=" + previous + "/" + bondName(previous)
                + " reason=" + reason + "/" + bondReason(reason) + " ours=" + ours);
        if (state == BluetoothDevice.BOND_NONE && previous == BluetoothDevice.BOND_BONDED) {
            // One greppable line: the bond a live SPP session needs went away, and this says who
            // the stack blamed. reason 9 is a local removal; 1 and 8 are the band refusing a key.
            io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(context, "bond lost reason="
                    + bondReason(reason) + " ours=" + ours);
        }
        if (!"true".equals(ours)) return;
        // A lost or restored bond changes what the next attempt can do. Without this the worker
        // sat out the whole backoff after someone else re-paired the band.
        if (bondRecovery.note(state)) {
            synchronized (stopLock) {
                retryNow = true;
                stopLock.notifyAll();
            }
        }
    }

    /**
     * SPP opens a secure RFCOMM socket and needs the system bond. ColourOS and Mi Fitness remove
     * that bond while the bridge owns the band, and the quiet retry then waited for a repair that
     * only the official app could start. Ask for the bond here instead, a bounded number of times.
     */
    private void repairBond() {
        String address;
        try {
            address = new BandStateRepository(this).address();
        } catch (RuntimeException locked) {
            return;
        }
        if (address == null || address.isBlank()) return;
        var adapter = getSystemService(android.bluetooth.BluetoothManager.class).getAdapter();
        if (adapter == null || !adapter.isEnabled()) return;
        BluetoothDevice device;
        try {
            device = adapter.getRemoteDevice(address);
        } catch (IllegalArgumentException invalid) {
            return;
        }
        long now = android.os.SystemClock.elapsedRealtime();
        int state;
        try {
            state = device.getBondState();
        } catch (SecurityException denied) {
            return;
        }
        int action = bondRecovery.decide(state, now);
        if (action == BondRecovery.READY) {
            bondGaveUpLogged = false;
            return;
        }
        if (action == BondRecovery.GAVE_UP) {
            if (!bondGaveUpLogged) {
                bondGaveUpLogged = true;
                io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this,
                        "bond repair gave-up asks=" + bondRecovery.asks() + " state=" + state);
            }
            return;
        }
        if (action != BondRecovery.ASK) return;
        boolean started;
        try {
            started = device.createBond();
        } catch (SecurityException denied) {
            started = false;
        }
        bondRecovery.asked(now);
        bondGaveUpLogged = false;
        io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this,
                "bond repair ask=" + bondRecovery.asks() + " state=" + state + " started=" + started);
    }

    private String statusCopy(String status) {
        if ("OFFICIAL_PAIRING_REQUIRED".equals(status)) {
            boolean gaveUp = bondRecovery.gaveUp();
            noticeState.setBondRepairOffered(gaveUp);
            return BondRecovery.notice(gaveUp);
        }
        noticeState.setBondRepairOffered(false);
        return retryable(status) ? "正在重连" : "稍后自动重连";
    }

    private static String adapterState(int state) {
        return switch (state) {
            case BluetoothAdapter.STATE_OFF -> "off";
            case BluetoothAdapter.STATE_TURNING_ON -> "turning-on";
            case BluetoothAdapter.STATE_ON -> "on";
            case BluetoothAdapter.STATE_TURNING_OFF -> "turning-off";
            default -> "other";
        };
    }

    private static String bondName(int state) {
        return switch (state) {
            case BluetoothDevice.BOND_NONE -> "none";
            case BluetoothDevice.BOND_BONDING -> "bonding";
            case BluetoothDevice.BOND_BONDED -> "bonded";
            default -> "other";
        };
    }

    private static String bondReason(int reason) {
        return switch (reason) {
            case -1 -> "absent";
            case 1 -> "auth-failed";
            case 2 -> "auth-rejected";
            case 3 -> "auth-canceled";
            case 4 -> "remote-down";
            case 5 -> "discovery";
            case 6 -> "auth-timeout";
            case 7 -> "repeated";
            case 8 -> "remote-auth-canceled";
            case 9 -> "removed";
            default -> "other";
        };
    }

    private boolean waitForRetry(long delayMs) {
        long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(delayMs);
        synchronized (stopLock) {
            while (!stopRequested && !retryNow) {
                long leftMs = TimeUnit.NANOSECONDS.toMillis(end - System.nanoTime());
                if (leftMs <= 0) return true;
                try {
                    stopLock.wait(leftMs);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
            if (stopRequested) return false;
            retryNow = false;
            return true;
        }
    }

    private void writeStatus(String status) {
        try (FileWriter writer = new FileWriter(new File(getNoBackupFilesDir(), "live-status.txt"))) {
            writer.write(status);
        } catch (IOException ignored) { }
    }

    private void syncDnd() {
        var queue = commands;
        if (stopRequested || queue == null) return;
        int filter = io.github.miam1ku.mibandoplusbridge.notify.PhoneDnd.currentFilter(this);
        long now = System.nanoTime();
        synchronized (dndSyncLock) {
            long elapsed = dndSyncAtNanos == 0 ? -1 : now - dndSyncAtNanos;
            boolean phoneChanged = lastDndFilter != Integer.MIN_VALUE && lastDndFilter != filter;
            if (io.github.miam1ku.mibandoplusbridge.notify.PhoneDnd.repeatSync(lastDndFilter, elapsed, filter)) {
                return;
            }
            dndPushPhone = phoneChanged;
            lastDndFilter = filter;
            dndSyncAtNanos = now;
        }
        String detail = io.github.miam1ku.mibandoplusbridge.notify.PhoneDnd.describe(this);
        android.util.Log.i("OplusBandBridge", "DND_SYNC " + detail);
        io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this, "DND_SYNC " + detail);
        switch (dndSync.before()) {
            case ASK -> askDndSync(queue);
            case MIRROR -> mirrorDnd(queue);
            case HOLD -> {
                io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this, "DND_SYNC_HOLD bandSync=off-or-unconfirmed");
            }
        }
    }

    /**
     * A session starts by reading the band's own 同步手机勿扰 switch. Subtype 15 with enabled 1 is
     * this phone turning that switch on, so it must not go out before the answer is known: the
     * user turned it off on the band, and a plain reconnect used to switch it back on.
     */
    private void askDndSync(io.github.miam1ku.mibandoplusbridge.protocol.LiveCommandQueue queue) {
        sendQuietly(queue, io.github.miam1ku.mibandoplusbridge.protocol.BandDndCommand.querySync());
        main.postDelayed(() -> dndAskTimedOut(queue), DND_ASK_FALLBACK_MS);
    }

    /** Silence is not confirmation of the switch on this connection. */
    private void dndAskTimedOut(io.github.miam1ku.mibandoplusbridge.protocol.LiveCommandQueue queue) {
        if (stopRequested || queue != commands || !dndSync.waiting()) return;
        io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this, "DND_SYNC_SWITCH quiet");
        dndSync.answered(null);
    }

    /** Subtype 15 with enabled 1 both keeps the phone rule and leaves the switch on. */
    private void mirrorDnd(io.github.miam1ku.mibandoplusbridge.protocol.LiveCommandQueue queue) {
        if (!dndSync.canMirror() || stopRequested || queue != commands) return;
        // The band drops a rule list that arrives before sync_with_phone is on.
        // Transport ACK is earlier than that; wait for the subtype 15 body.
        queue.request(io.github.miam1ku.mibandoplusbridge.protocol.BandDndCommand.syncWithPhone(), 2, 15)
                .whenComplete((done, error) -> {
                    if (error != null) {
                        android.util.Log.i("OplusBandBridge", "DND_SYNC_REJECTED subtype=15");
                        io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this,
                                "DND_SYNC_REJECTED subtype=15");
                        return;
                    }
                    main.post(() -> pushDndState(queue, false));
                });
    }

    /** The band's switch, either answering subtype 14 or pushed after the user moved it on the band. */
    private void noteBandDndSync(nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.Command command) {
        Boolean enabled = io.github.miam1ku.mibandoplusbridge.protocol.BandDndCommand.reportedSyncEnabled(command);
        if (enabled == null) return;
        boolean mirror = dndSync.answered(enabled);
        rememberDndSync(dndSync.on());
        io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this, "DND_SYNC_SWITCH bandSync="
                + (dndSync.on() ? "on" : "off") + " mirror=" + mirror);
        if (!dndSync.on()) {
            // Nothing may reach the band again until the switch is back on there.
            return;
        }
        if (!mirror) return;
        var queue = commands;
        if (queue == null || stopRequested) return;
        main.post(() -> { if (!stopRequested && commands == queue) mirrorDnd(queue); });
    }

    /** The band's last-known 同步手机勿扰 switch, not permission to mirror on a new link. */
    public static boolean bandSyncEnabled(Context context) {
        return !io.github.miam1ku.mibandoplusbridge.data.LocalPrefs.open(context, FEATURES)
                .getBoolean(DND_SYNC_OFF_KEY, false);
    }

    private void noteBandWearingMode(nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.Command command) {
        if (command.getSubtype() != 42 && command.getSubtype() != 14) return;
        if (!command.hasSystem() || !command.getSystem().hasMiscSettingSet()) return;
        var set = command.getSystem().getMiscSettingSet();
        if (!set.getWearingMode().hasMode()) return;
        io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this,
                "WEARING_MODE_SET_FROM_BAND mode=" + set.getWearingMode().getMode());
    }

    public record MiscReadback(XiaomiProto.MiscSettingSet settings, boolean matched) {}

    public static java.util.concurrent.CompletionStage<XiaomiProto.RaiseToWake> probeRaiseToWake(long session) {
        var live = instance;
        var queue = live == null ? null : live.commands;
        if (session == 0 || queue == null || notificationSessionId() != session || !notificationSessionReady(live)) {
            return java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException("DISPLAY_SESSION_CHANGED"));
        }
        return queue.request(io.github.miam1ku.mibandoplusbridge.protocol.BandSystemSettingsCommand.raiseToWakeBareQuery(), 2, 24, 4000)
                .thenApply(reply -> {
                    if (notificationSessionId() != session || live.commands != queue || !notificationSessionReady(live)) {
                        throw new IllegalStateException("DISPLAY_SESSION_CHANGED");
                    }
                    return io.github.miam1ku.mibandoplusbridge.protocol.BandSystemSettingsCommand.raiseToWakeValue(reply);
                });
    }

    public static java.util.concurrent.CompletionStage<XiaomiProto.MiscSettingSet> readBandMisc(long session) {
        var owner = instance;
        var queue = owner == null ? null : owner.commands;
        if (queue == null || session == 0 || notificationSessionId() != session) {
            return java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException("MISC_SESSION_CHANGED"));
        }
        return queue.request(BandSystemSettingsCommand.dndSyncQuery(), 2, 14, 4000).thenApply(reply -> {
            if (instance != owner || owner.commands != queue || notificationSessionId() != session
                    || !reply.getSystem().hasMiscSettingSet()) throw new IllegalStateException("MISC_READ_UNAVAILABLE");
            return reply.getSystem().getMiscSettingSet();
        });
    }

    public static java.util.concurrent.CompletionStage<MiscReadback> changeBandMisc(long session,
            XiaomiProto.MiscSettingSet baseline, BandMiscSettings setting, int wanted) {
        var owner = instance;
        var queue = owner == null ? null : owner.commands;
        if (queue == null || session == 0 || notificationSessionId() != session
                || !owner.miscWriteBusy.compareAndSet(false, true)) {
            return java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException("MISC_WRITE_UNAVAILABLE"));
        }
        return readBandMisc(session).thenCompose(before -> {
            String model = io.github.miam1ku.mibandoplusbridge.data.LocalPrefs
                    .open(owner, "band-state").getString("modelId", "");
            if (instance != owner || owner.commands != queue || notificationSessionId() != session
                    || !"miwear.watch.o66tc".equals(model) || !before.equals(baseline)) {
                return java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException("MISC_BASELINE_CHANGED"));
            }
            var expected = setting.expected(before, wanted);
            if (expected.equals(before)) return java.util.concurrent.CompletableFuture.completedFuture(new MiscReadback(before, true));
            return queue.request(setting.write(wanted), 2, 15, 2500).handle((reply, error) -> null)
                    .thenCompose(ignored -> readBandMisc(session)).thenApply(actual -> {
                        boolean matched = expected.equals(actual);
                        io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(owner,
                                "MISC_SETTING_VERIFY setting=" + setting + " wanted=" + wanted + " matched=" + matched);
                        return new MiscReadback(actual, matched);
                    });
        }).whenComplete((ignored, error) -> owner.miscWriteBusy.set(false));
    }

    private void noteDisplayItems(XiaomiProto.Command command) {
        if (command.getSubtype() != 29 || !command.getSystem().hasDisplayItems()) return;
        var items = command.getSystem().getDisplayItems().getDisplayItemList();
        io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this,
                "DISPLAY_ITEMS items=" + items.size() + " disabled="
                        + items.stream().filter(XiaomiProto.DisplayItem::getDisabled).count());
    }

    public record MenuReadback(XiaomiProto.DisplayItems layout, boolean matched) {}

    public static java.util.concurrent.CompletionStage<XiaomiProto.DisplayItems> readBandMenu(long session) {
        var owner = instance;
        var queue = owner == null ? null : owner.commands;
        if (session == 0 || queue == null || notificationSessionId() != session) {
            return java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException("MENU_SESSION_CHANGED"));
        }
        return queue.request(BandSystemSettingsCommand.displayItemsQuery(), 2, 29, 6000).thenApply(reply -> {
            if (instance != owner || owner.commands != queue || notificationSessionId() != session
                    || !reply.getSystem().hasDisplayItems()) throw new IllegalStateException("MENU_READ_UNAVAILABLE");
            return reply.getSystem().getDisplayItems();
        });
    }

    public static java.util.concurrent.CompletionStage<MenuReadback> changeBandMenu(long session,
            XiaomiProto.DisplayItems baseline, java.util.Map<String, Boolean> visibility) {
        var wanted = java.util.Map.copyOf(visibility);
        return writeBandMenu(session, baseline, false, before -> BandMenuLayout.withVisibility(before, wanted));
    }

    public static boolean canReorderBandMenu(long session) {
        var owner = instance;
        return owner != null && session != 0 && notificationSessionId() == session
                && BandMenuLayout.REORDER_MODEL.equals(io.github.miam1ku.mibandoplusbridge.data.LocalPrefs
                        .open(owner, "band-state").getString("modelId", ""));
    }

    public static java.util.concurrent.CompletionStage<MenuReadback> reorderBandMenu(long session,
            XiaomiProto.DisplayItems baseline, java.util.List<String> order) {
        var wanted = java.util.List.copyOf(order);
        return writeBandMenu(session, baseline, true, before -> BandMenuLayout.withOrder(before, wanted));
    }

    private static java.util.concurrent.CompletionStage<MenuReadback> writeBandMenu(long session,
            XiaomiProto.DisplayItems baseline, boolean reorder,
            java.util.function.Function<XiaomiProto.DisplayItems, java.util.List<XiaomiProto.DisplayItem>> edit) {
        var owner = instance;
        var queue = owner == null ? null : owner.commands;
        if (session == 0 || queue == null || notificationSessionId() != session
                || (reorder && !canReorderBandMenu(session))
                || !owner.menuWriteBusy.compareAndSet(false, true)) {
            return java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException("MENU_WRITE_UNAVAILABLE"));
        }
        long started = android.os.SystemClock.elapsedRealtime();
        return readBandMenu(session).thenCompose(before -> {
            if (instance != owner || owner.commands != queue || notificationSessionId() != session
                    || (reorder && !canReorderBandMenu(session))
                    || !before.equals(baseline)) {
                return java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException("MENU_BASELINE_CHANGED"));
            }
            var expected = edit.apply(before);
            var payload = before.toBuilder().clearDisplayItem().addAllDisplayItem(expected).build();
            // This setter is ultimately proven by readback, not its separate 2/30 status.
            // After the transport ACK, try immediately; a slow apply may need one more read.
            return queue.send(BandSystemSettingsCommand.displayItemsSet(payload), 5000)
                    .handle((reply, error) -> null).thenCompose(ignored -> readBandMenu(session))
                    .thenCompose(actual -> {
                        if (!BandMenuLayout.matches(before.getDisplayItemList(), actual)) {
                            return java.util.concurrent.CompletableFuture.completedFuture(actual);
                        }
                        return java.util.concurrent.CompletableFuture.completedFuture(null)
                                .thenComposeAsync(ignored -> readBandMenu(session),
                                        java.util.concurrent.CompletableFuture.delayedExecutor(
                                                300, java.util.concurrent.TimeUnit.MILLISECONDS));
                    })
                    .thenApply(actual -> {
                        boolean matched = BandMenuLayout.matches(expected, actual);
                        io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(owner, "MENU_VERIFY matched=" + matched
                                + " edit=" + (reorder ? "order" : "visibility")
                                + " elapsedMs=" + (android.os.SystemClock.elapsedRealtime() - started));
                        return new MenuReadback(actual, matched);
                    });
        }).whenComplete((ignored, error) -> owner.menuWriteBusy.set(false));
    }

    public record WidgetLayout(long session, nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.WidgetScreens value) {}
    public record WidgetCatalog(long session, nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.WidgetParts value) {}
    private volatile WidgetLayout widgetLayout;
    private volatile WidgetCatalog widgetCatalog;

    public static WidgetLayout widgetLayout(long session) {
        var live = instance;
        var value = live == null ? null : live.widgetLayout;
        return value != null && value.session() == session && notificationSessionId() == session ? value : null;
    }

    public static WidgetCatalog widgetCatalog(long session) {
        var live = instance;
        var value = live == null ? null : live.widgetCatalog;
        return value != null && value.session() == session && notificationSessionId() == session ? value : null;
    }

    public static java.util.concurrent.CompletionStage<Void> sendWidgetCommand(long session,
            nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.Command command) {
        if (command == null || command.getType() != 2
                || (command.getSubtype() != 51 && command.getSubtype() != 53)) {
            return java.util.concurrent.CompletableFuture.failedFuture(
                    new IllegalArgumentException("WIDGET_READS_ONLY"));
        }
        var live = instance;
        var queue = live == null ? null : live.commands;
        if (session == 0 || queue == null || live.stopRequested || session != live.sessionEpoch) {
            return java.util.concurrent.CompletableFuture.failedFuture(
                    new IllegalStateException("WIDGET_SESSION_CHANGED"));
        }
        return queue.send(command);
    }

    public static java.util.concurrent.CompletionStage<nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.Command>
            requestWidgetV3(long session, nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.Command command) {
        var live = instance;
        var queue = live == null ? null : live.commands;
        int subtype = command.getSubtype();
        if (session == 0 || queue == null || live.stopRequested || session != live.sessionEpoch
                || command.getType() != 2 || (subtype != 83 && subtype != 85)) {
            return java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException("WIDGET_V3_UNAVAILABLE"));
        }
        return queue.request(command, 2, subtype, 4000);
    }

    private final AtomicBoolean widgetV3Write = new AtomicBoolean();

    public static java.util.concurrent.CompletionStage<XiaomiProto.WidgetV3Layout> readWidgetV3Layout(long session) {
        var live = instance;
        var queue = live == null ? null : live.commands;
        return readWidgetV3Layout(session, io.github.miam1ku.mibandoplusbridge.protocol.BandSystemSettingsCommand.widgetV3Query(false))
                .exceptionallyCompose(error -> {
                    if (session == 0 || queue == null || live != instance || live.commands != queue
                            || notificationSessionId() != session || !notificationSessionReady(live)) {
                        return java.util.concurrent.CompletableFuture.failedFuture(error);
                    }
                    return readWidgetV3Layout(session,
                            io.github.miam1ku.mibandoplusbridge.protocol.BandSystemSettingsCommand.widgetV3BareLayoutQuery());
                });
    }

    private static java.util.concurrent.CompletionStage<XiaomiProto.WidgetV3Layout> readWidgetV3Layout(
            long session, XiaomiProto.Command query) {
        return requestWidgetV3(session, query)
                .thenApply(reply -> {
                    if (notificationSessionId() != session || !reply.getSystem().hasWidgetV3Layout()) {
                        throw new IllegalStateException("WIDGET_V3_LAYOUT_MISSING");
                    }
                    return reply.getSystem().getWidgetV3Layout();
                });
    }

    public record WidgetV3WriteResult(XiaomiProto.WidgetV3Layout layout, boolean attempted) {}

    public static java.util.concurrent.CompletionStage<WidgetV3WriteResult> writeWidgetV3Layout(
            long session, java.util.List<Integer> baseline, java.util.List<Integer> wanted) {
        var live = instance;
        var queue = live == null ? null : live.commands;
        if (session == 0 || queue == null || notificationSessionId() != session || !notificationSessionReady(live)) {
            return java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException("WIDGET_SESSION_CHANGED"));
        }
        if (!live.widgetV3Write.compareAndSet(false, true)) {
            return java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException("WIDGET_V3_BUSY"));
        }
        try {
            var before = java.util.List.copyOf(baseline);
            var expected = java.util.List.copyOf(wanted);
            var command = io.github.miam1ku.mibandoplusbridge.protocol.BandSystemSettingsCommand.widgetV3Order(expected);
            if (!io.github.miam1ku.mibandoplusbridge.protocol.BandWidgetLayout.isV3Reorder(before, expected)) {
                throw new IllegalArgumentException("WIDGET_V3_REORDER_ONLY");
            }
            return readWidgetV3Layout(session).thenCompose(actual -> {
                if (live.commands != queue || notificationSessionId() != session || !notificationSessionReady(live)) {
                    throw new IllegalStateException("WIDGET_SESSION_CHANGED");
                }
                if (!before.equals(io.github.miam1ku.mibandoplusbridge.protocol.BandWidgetLayout.v3Ids(actual))
                        || !io.github.miam1ku.mibandoplusbridge.protocol.BandWidgetLayout.fitsV3(actual, expected)) {
                    return java.util.concurrent.CompletableFuture.completedFuture(new WidgetV3WriteResult(actual, false));
                }
                return queue.request(command, 2, 84, 4000).handle((ignored, failure) -> null)
                        .thenCompose(ignored -> readWidgetV3Layout(session))
                        .thenApply(readback -> {
                            io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(live,
                                    "SETTING_READBACK kind=widget matched=" + expected.equals(
                                            io.github.miam1ku.mibandoplusbridge.protocol.BandWidgetLayout.v3Ids(readback)));
                            return new WidgetV3WriteResult(readback, true);
                        }).exceptionally(unavailable -> new WidgetV3WriteResult(null, true));
            }).whenComplete((ignored, failure) -> live.widgetV3Write.set(false)).thenApply(result -> result);
        } catch (RuntimeException invalid) {
            live.widgetV3Write.set(false);
            return java.util.concurrent.CompletableFuture.failedFuture(invalid);
        }
    }

    public static java.util.concurrent.CompletionStage<nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.VibrationPatterns>
            readVibrationPatterns(long session) {
        var live = instance;
        var queue = live == null ? null : live.commands;
        if (session == 0 || queue == null || live.stopRequested || session != live.sessionEpoch) {
            return java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException("VIBRATION_SESSION_CHANGED"));
        }
        var query = io.github.miam1ku.mibandoplusbridge.protocol.BandSystemSettingsCommand.vibrationQuery();
        return queue.request(query, 2, 46, 4000).thenApply(reply -> {
            if (instance != live || live.commands != queue || notificationSessionId() != session) {
                throw new IllegalStateException("VIBRATION_SESSION_CHANGED");
            }
            return io.github.miam1ku.mibandoplusbridge.protocol.BandCustomVibrationSnapshot.fromQueryReply(reply);
        });
    }

    public static java.util.concurrent.CompletionStage<nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.HeartRate>
            readHeartRateConfig(long session) {
        var live = instance;
        var queue = live == null ? null : live.commands;
        if (session == 0 || queue == null || live.stopRequested || session != live.sessionEpoch) {
            return java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException("HEART_RATE_SESSION_CHANGED"));
        }
        var query = io.github.miam1ku.mibandoplusbridge.protocol.BandHealthConfigCommand.heartRateQuery();
        return queue.request(query, 8, 10, 4000).thenApply(reply -> {
            if (notificationSessionId() != session || !reply.hasHealth() || !reply.getHealth().hasHeartRate()) {
                throw new IllegalStateException("HEART_RATE_CONFIG_UNAVAILABLE");
            }
            return reply.getHealth().getHeartRate();
        });
    }

    public static java.util.concurrent.CompletionStage<Boolean> readGoalReminder(long session) {
        return readGoalReminderConfig(session).thenApply(config -> config.getEnabled());
    }

    private static java.util.concurrent.CompletionStage<nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.GoalNotification>
            readGoalReminderConfig(long session) {
        var live = instance;
        var queue = live == null ? null : live.commands;
        if (session == 0 || queue == null || live.stopRequested || session != live.sessionEpoch) {
            return java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException("GOALS_SESSION_CHANGED"));
        }
        var query = io.github.miam1ku.mibandoplusbridge.protocol.BandHealthConfigCommand.goalReminderQuery();
        return queue.request(query, 8, 21, 4000).thenApply(reply -> {
            var health = reply.getHealth();
            if (notificationSessionId() != session || !health.hasGoalNotification()
                    || !health.getGoalNotification().hasEnabled()) {
                throw new IllegalStateException("GOAL_REMINDER_UNAVAILABLE");
            }
            return health.getGoalNotification();
        });
    }

    public static java.util.concurrent.CompletionStage<Boolean> changeGoalReminder(long session, boolean baseline) {
        return readGoalReminderConfig(session).thenCompose(before -> {
            var live = instance;
            var queue = live == null ? null : live.commands;
            if (queue == null || live.stopRequested || session != live.sessionEpoch || before.getEnabled() != baseline
                    || !"miwear.watch.o66tc".equals(io.github.miam1ku.mibandoplusbridge.data.LocalPrefs
                            .open(live, "band-state").getString("modelId", ""))) {
                return java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException("GOAL_REMINDER_BASELINE_CHANGED"));
            }
            var command = io.github.miam1ku.mibandoplusbridge.protocol.BandHealthConfigCommand.goalReminderSet(before, !baseline);
            return queue.request(command, 8, 22, 2500).handle((reply, error) -> null)
                    .thenCompose(ignored -> readGoalReminder(session));
        });
    }

    public static java.util.concurrent.CompletionStage<nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.SleepMode> readBandSleepMode(long session) {
        var live = instance;
        var queue = live == null ? null : live.commands;
        if (session == 0 || queue == null || live.stopRequested || session != live.sessionEpoch) {
            return java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException("SLEEP_MODE_SESSION_CHANGED"));
        }
        var query = io.github.miam1ku.mibandoplusbridge.protocol.BandSleepModeCommand.query();
        return queue.request(query, 17, 8, 4000).thenApply(reply -> {
            if (notificationSessionId() != session || !reply.getSchedule().hasSleepMode()) {
                throw new IllegalStateException("SLEEP_MODE_UNAVAILABLE");
            }
            return reply.getSchedule().getSleepMode();
        });
    }

    public static java.util.concurrent.CompletionStage<String> readBandMonitor(long session,
            BandMonitorReadback monitor) {
        return readMonitorSettings(session, monitor).thenApply(value -> monitor.describe(value).orElseThrow());
    }

    public static java.util.concurrent.CompletionStage<XiaomiProto.SpO2> readSpo2Settings(long session) {
        return readMonitorSettings(session, BandMonitorReadback.SPO2).thenApply(XiaomiProto.Health::getSpo2);
    }

    public static java.util.concurrent.CompletionStage<Boolean> probeCameraHid(long session) {
        var live = instance;
        var queue = live == null ? null : live.commands;
        if (session == 0 || queue == null || notificationSessionId() != session) {
            return java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException("CAMERA_HID_SESSION_CHANGED"));
        }
        return queue.request(BandSystemSettingsCommand.cameraQuery(), 2, 7, 4000).thenApply(reply -> {
            if (instance != live || live.commands != queue || notificationSessionId() != session) {
                throw new IllegalStateException("CAMERA_HID_SESSION_CHANGED");
            }
            return BandSystemSettingsCommand.cameraEnabled(reply);
        });
    }

    private static java.util.concurrent.CompletionStage<XiaomiProto.Health> readMonitorSettings(long session,
            BandMonitorReadback monitor) {
        var live = instance;
        var queue = live == null ? null : live.commands;
        if (session == 0 || queue == null || live.stopRequested || session != live.sessionEpoch) {
            return java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException("MONITOR_SESSION_CHANGED"));
        }
        return queue.request(monitor.query(), 8, monitor.subtype, 4000).thenApply(reply -> {
            if (instance != live || live.commands != queue || notificationSessionId() != session) {
                throw new IllegalStateException("MONITOR_SESSION_CHANGED");
            }
            return monitor.isolate(reply.getHealth());
        });
    }

    public static java.util.concurrent.CompletionStage<Void> changeBandMonitor(long session,
            BandMonitorReadback monitor, java.util.function.UnaryOperator<XiaomiProto.Health> edit) {
        var live = instance;
        var queue = live == null ? null : live.commands;
        if (session == 0 || queue == null || notificationSessionId() != session
                || !live.monitorWriteBusy.compareAndSet(false, true)) {
            return java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException("MONITOR_WRITE_UNAVAILABLE"));
        }
        return readMonitorSettings(session, monitor).thenCompose(before -> {
            if (instance != live || live.commands != queue || notificationSessionId() != session) {
                throw new IllegalStateException("MONITOR_SESSION_CHANGED");
            }
            var expected = monitor.isolate(edit.apply(before));
            if (expected.equals(before)) return java.util.concurrent.CompletableFuture.<Void>completedFuture(null);
            return queue.request(monitor.write(expected), 8, monitor.writeSubtype(), 2500)
                    .handle((reply, error) -> null)
                    .thenCompose(ignored -> readMonitorSettings(session, monitor))
                    .<Void>thenApply(actual -> {
                        if (!expected.equals(actual)) throw new IllegalStateException("MONITOR_READBACK_MISMATCH");
                        return null;
                    });
        }).whenComplete((ignored, error) -> live.monitorWriteBusy.set(false));
    }

    public static java.util.concurrent.CompletionStage<java.util.List<String>> readWorkoutCatalog(long session) {
        var live = instance;
        var queue = live == null ? null : live.commands;
        if (session == 0 || queue == null || live.stopRequested || notificationSessionId() != session) {
            return java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException("WORKOUT_SESSION_CHANGED"));
        }
        return queue.request(io.github.miam1ku.mibandoplusbridge.protocol.BandWorkoutCatalog.query(), 2, 39, 4000)
                .thenApply(reply -> {
                    if (notificationSessionId() != session) throw new IllegalStateException("WORKOUT_SESSION_CHANGED");
                    var codes = io.github.miam1ku.mibandoplusbridge.protocol.BandWorkoutCatalog.codes(reply);
                    io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(live, "WORKOUT_CATALOG_READ count=" + codes.size());
                    return codes;
                });
    }

    public static java.util.concurrent.CompletionStage<nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.Reminders> readBandReminders(long session) {
        var live = instance;
        var queue = live == null ? null : live.commands;
        if (session == 0 || queue == null || live.stopRequested || session != live.sessionEpoch) {
            return java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException("REMINDER_SESSION_CHANGED"));
        }
        var query = io.github.miam1ku.mibandoplusbridge.protocol.BandReminderCommand.query();
        return queue.request(query, 17, 14, 4000).thenApply(reply -> {
            if (notificationSessionId() != session || !reply.getSchedule().hasReminders()) {
                throw new IllegalStateException("BAND_REMINDERS_UNAVAILABLE");
            }
            var reminders = reply.getSchedule().getReminders();
            io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(live,
                    "BAND_REMINDERS_READ count=" + reminders.getReminderCount()
                            + " capacity=" + (reminders.hasMaxReminders() ? reminders.getMaxReminders() : "unknown"));
            return reminders;
        });
    }

    private final AtomicBoolean reminderWrite = new AtomicBoolean();

    public static java.util.concurrent.CompletionStage<XiaomiProto.Reminders> updateBandReminder(long session,
            XiaomiProto.Reminders baseline, XiaomiProto.ReminderDetails create, Integer remove) {
        return updateBandReminder(session, baseline, create, remove, null);
    }

    public static java.util.concurrent.CompletionStage<XiaomiProto.Reminders> editBandReminder(long session,
            XiaomiProto.Reminders baseline, int id, XiaomiProto.ReminderDetails replacement) {
        return updateBandReminder(session, baseline, replacement, null, id);
    }

    private static java.util.concurrent.CompletionStage<XiaomiProto.Reminders> updateBandReminder(long session,
            XiaomiProto.Reminders baseline, XiaomiProto.ReminderDetails details, Integer remove, Integer edit) {
        var live = instance;
        var queue = live == null ? null : live.commands;
        if (session == 0 || queue == null || notificationSessionId() != session || !notificationSessionReady(live)) {
            return java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException("REMINDER_SESSION_CHANGED"));
        }
        if (!live.reminderWrite.compareAndSet(false, true)) {
            return java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException("REMINDER_BUSY"));
        }
        try {
            var before = io.github.miam1ku.mibandoplusbridge.protocol.BandReminderCommand.indexed(baseline);
            if ((details == null) == (remove == null) || (remove != null && !before.containsKey(remove))
                    || (edit != null && (details == null || !before.containsKey(edit)))
                    || (details != null && edit == null && (!baseline.hasMaxReminders()
                            || Integer.toUnsignedLong(baseline.getMaxReminders()) <= before.size()))) {
                throw new IllegalArgumentException("REMINDER_CHANGE_INVALID");
            }
            var command = edit != null
                    ? io.github.miam1ku.mibandoplusbridge.protocol.BandReminderCommand.edit(before.get(edit), details)
                    : details != null
                            ? io.github.miam1ku.mibandoplusbridge.protocol.BandReminderCommand.create(details)
                            : io.github.miam1ku.mibandoplusbridge.protocol.BandReminderCommand.delete(remove);
            return readBandReminders(session).thenCompose(actual -> {
                if (!before.equals(io.github.miam1ku.mibandoplusbridge.protocol.BandReminderCommand.indexed(actual))
                        || actual.hasMaxReminders() != baseline.hasMaxReminders()
                        || actual.getMaxReminders() != baseline.getMaxReminders() || live.commands != queue
                        || notificationSessionId() != session || !notificationSessionReady(live)) {
                    throw new IllegalStateException("REMINDER_BASELINE_CHANGED");
                }
                return queue.send(command).handle((ignored, error) -> null).thenCompose(ignored -> readBandReminders(session));
            }).thenApply(actual -> {
                boolean matches = edit != null
                        ? io.github.miam1ku.mibandoplusbridge.protocol.BandReminderCommand.matchesEdit(baseline, actual,
                                command.getSchedule().getEditReminder())
                        : io.github.miam1ku.mibandoplusbridge.protocol.BandReminderCommand.matchesChange(baseline, actual, details, remove);
                if (!matches) {
                    throw new IllegalStateException("REMINDER_READBACK_MISMATCH");
                }
                return actual;
            }).whenComplete((ignored, error) -> {
                live.reminderWrite.set(false);
                if (error == null) io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(live,
                        "SETTING_READBACK kind=reminder matched=true");
            }).thenApply(actual -> actual);
        } catch (RuntimeException invalid) {
            live.reminderWrite.set(false);
            return java.util.concurrent.CompletableFuture.failedFuture(invalid);
        }
    }

    public static java.util.concurrent.CompletionStage<nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.WorldClocks> readWorldClocks(long session) {
        var live = instance;
        var queue = live == null ? null : live.commands;
        if (session == 0 || queue == null || live.stopRequested || session != live.sessionEpoch) {
            return java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException("WORLD_CLOCK_SESSION_CHANGED"));
        }
        var query = io.github.miam1ku.mibandoplusbridge.protocol.BandWorldClockCommand.query();
        return queue.request(query, 17, 10, 4000).thenApply(reply -> {
            if (notificationSessionId() != session || !reply.hasSchedule() || !reply.getSchedule().hasWorldClocks()) {
                throw new IllegalStateException("WORLD_CLOCKS_UNAVAILABLE");
            }
            return reply.getSchedule().getWorldClocks();
        });
    }

    private final AtomicBoolean worldClockWrite = new AtomicBoolean();

    public static boolean canManageWorldClocks(Context context) {
        return "miwear.watch.o66tc".equals(io.github.miam1ku.mibandoplusbridge.data.LocalPrefs
                .open(context, "band-state").getString("modelId", ""));
    }

    public static java.util.concurrent.CompletionStage<XiaomiProto.WorldClocks> writeWorldClocks(
            long session, java.util.List<String> baseline, java.util.List<String> wanted) {
        var live = instance;
        var queue = live == null ? null : live.commands;
        if (session == 0 || queue == null || notificationSessionId() != session
                || !notificationSessionReady(live)) {
            return java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException("WORLD_CLOCK_SESSION_CHANGED"));
        }
        if (!canManageWorldClocks(live)) {
            return java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException("WORLD_CLOCK_MODEL_UNSUPPORTED"));
        }
        if (!live.worldClockWrite.compareAndSet(false, true)) {
            return java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException("WORLD_CLOCK_BUSY"));
        }
        try {
            var command = io.github.miam1ku.mibandoplusbridge.protocol.BandWorldClockCommand.replace(baseline, wanted);
            var before = java.util.List.copyOf(baseline);
            var expected = java.util.List.copyOf(wanted);
            return readWorldClocks(session).thenCompose(actual -> {
                if (!before.equals(actual.getWorldClockList()) || live.commands != queue
                        || notificationSessionId() != session || !notificationSessionReady(live)
                        || !canManageWorldClocks(live)) {
                    throw new IllegalStateException("WORLD_CLOCK_BASELINE_CHANGED");
                }
                return queue.request(command, 17, command.getSubtype(), 4000).handle((ignored, failure) -> null)
                        .thenCompose(ignored -> readWorldClocks(session));
            }).thenApply(actual -> {
                boolean matched = expected.equals(actual.getWorldClockList());
                io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(live, "SETTING_READBACK kind=world_clock matched=" + matched);
                if (!matched) throw new IllegalStateException("WORLD_CLOCK_READBACK_MISMATCH");
                return actual;
            }).whenComplete((ignored, failure) -> live.worldClockWrite.set(false)).thenApply(actual -> actual);
        } catch (RuntimeException invalid) {
            live.worldClockWrite.set(false);
            return java.util.concurrent.CompletableFuture.failedFuture(invalid);
        }
    }

    private record BandAlarmLink(long session, SppDiagnosticClient client, LiveCommandQueue queue,
                                 AtomicBoolean writeBusy) {}
    private volatile BandAlarmLink bandAlarmLink;

    private boolean ownsBandAlarmLink(BandAlarmLink link, long session) {
        return link != null && session != 0 && link.session() == session && instance == this
                && !stopRequested && bandAlarmLink == link && sessionEpoch == session
                && commands == link.queue() && client == link.client();
    }

    public static long bandAlarmSessionId() {
        var live = instance;
        var link = live == null ? null : live.bandAlarmLink;
        return link != null && live.ownsBandAlarmLink(link, link.session()) ? link.session() : 0;
    }

    public static boolean bandAlarmReconnectRequired(long session) {
        var live = instance;
        var link = live == null ? null : live.bandAlarmLink;
        return live != null && live.ownsBandAlarmLink(link, session) && link.queue().bandAlarmsBlocked();
    }

    /** A failed edit reports whether a mutation could have reached the band. */
    public static final class BandAlarmEditFailure extends IllegalStateException {
        public final boolean mayHaveWritten;

        private BandAlarmEditFailure(boolean mayHaveWritten, Throwable cause) {
            super(mayHaveWritten ? "BAND_ALARM_WRITE_UNCONFIRMED" : "BAND_ALARM_NOT_WRITTEN", cause);
            this.mayHaveWritten = mayHaveWritten;
        }
    }

    public static Throwable bandAlarmCause(Throwable failure) {
        while ((failure instanceof java.util.concurrent.CompletionException
                || failure instanceof java.util.concurrent.ExecutionException) && failure.getCause() != null) {
            failure = failure.getCause();
        }
        return failure;
    }

    public static java.util.concurrent.CompletionStage<XiaomiProto.Alarms> readBandAlarms(long session) {
        var live = instance;
        var link = live == null ? null : live.bandAlarmLink;
        if (live == null || !live.ownsBandAlarmLink(link, session)) {
            return java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException("ALARM_SESSION_CHANGED"));
        }
        return live.readBandAlarms(link);
    }

    private java.util.concurrent.CompletionStage<XiaomiProto.Alarms> readBandAlarms(BandAlarmLink link) {
        if (!ownsBandAlarmLink(link, link.session())) {
            return java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException("ALARM_SESSION_CHANGED"));
        }
        var query = io.github.miam1ku.mibandoplusbridge.protocol.BandAlarmCommand.bandAlarmsQuery();
        return link.queue().request(query, 17, 0, 4000).thenApply(reply -> {
            if (!ownsBandAlarmLink(link, link.session())) throw new IllegalStateException("ALARM_SESSION_CHANGED");
            if (!reply.hasSchedule() || !reply.getSchedule().hasAlarms()) {
                throw new IllegalStateException("BAND_ALARMS_UNAVAILABLE");
            }
            return reply.getSchedule().getAlarms();
        });
    }

    public static java.util.concurrent.CompletionStage<nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.Alarms> changeDisabledBandAlarmTime(long session,
            nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.Alarms baseline, nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.Alarm item, int hour, int minute) {
        return editBandAlarm(session, baseline, before ->
                io.github.miam1ku.mibandoplusbridge.protocol.BandAlarmCommand.editDisabledAlarmTime(before, item, hour, minute));
    }

    public static java.util.concurrent.CompletionStage<nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.Alarms> toggleBandAlarm(long session,
            nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.Alarms baseline, nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.Alarm item) {
        return editBandAlarm(session, baseline, before ->
                io.github.miam1ku.mibandoplusbridge.protocol.BandAlarmCommand.toggleAlarm(before, item));
    }

    public static java.util.concurrent.CompletionStage<nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.Alarms> changeBandAlarmRepeat(long session,
            nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.Alarms baseline, nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.Alarm item, int mode, int days) {
        return editBandAlarm(session, baseline, before ->
                io.github.miam1ku.mibandoplusbridge.protocol.BandAlarmCommand.editAlarmRepeat(before, item, mode, days));
    }

    public static java.util.concurrent.CompletionStage<XiaomiProto.Alarms> createBandAlarm(long session,
            XiaomiProto.Alarms baseline, int hour, int minute) {
        return editBandAlarm(session, baseline, before ->
                io.github.miam1ku.mibandoplusbridge.protocol.BandAlarmCommand.createDisabledAlarm(before, hour, minute));
    }

    public static java.util.concurrent.CompletionStage<XiaomiProto.Alarms> deleteBandAlarm(long session,
            XiaomiProto.Alarms baseline, XiaomiProto.Alarm item) {
        return editBandAlarm(session, baseline, before ->
                io.github.miam1ku.mibandoplusbridge.protocol.BandAlarmCommand.deleteDisabledAlarm(before, item));
    }

    private static java.util.concurrent.CompletionStage<nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.Alarms> editBandAlarm(long session,
            nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.Alarms baseline,
            java.util.function.Function<nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.Alarms, nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.Command> edit) {
        var live = instance;
        var link = live == null ? null : live.bandAlarmLink;
        if (live == null || !live.ownsBandAlarmLink(link, session) || !link.writeBusy().compareAndSet(false, true)) {
            return java.util.concurrent.CompletableFuture.failedFuture(new BandAlarmEditFailure(false,
                    new IllegalStateException("BAND_ALARM_WRITE_UNAVAILABLE")));
        }
        try {
            return live.readBandAlarms(link).handle((before, error) -> {
                if (error != null) throw new BandAlarmEditFailure(false, bandAlarmCause(error));
                try {
                    if (!notificationSessionReady(live)
                            || !io.github.miam1ku.mibandoplusbridge.protocol.BandAlarmCommand.sameAlarms(before, baseline)
                            || !"miwear.watch.o66tc".equals(io.github.miam1ku.mibandoplusbridge.data.LocalPrefs
                                    .open(live, "band-state").getString("modelId", ""))) {
                        throw new IllegalStateException("BAND_ALARM_BASELINE_CHANGED");
                    }
                    return edit.apply(before);
                } catch (RuntimeException invalid) {
                    throw new BandAlarmEditFailure(false, invalid);
                }
            }).thenCompose(command -> {
                if (!live.ownsBandAlarmLink(link, session)) {
                    return java.util.concurrent.CompletableFuture.<XiaomiProto.Alarms>failedFuture(
                            new BandAlarmEditFailure(false, new IllegalStateException("ALARM_SESSION_CHANGED")));
                }
                // An ACK alone does not verify the edit. If it was lost, a valid readback
                // can still settle the result, but it must come through this exact queue.
                return link.queue().send(command).handle((ignored, error) -> {
                    if (bandAlarmCause(error) instanceof LiveCommandQueue.BandAlarmNotWritten notWritten) {
                        throw new BandAlarmEditFailure(false, notWritten);
                    }
                    return ignored;
                }).thenCompose(ignored -> live.readBandAlarms(link).handle((actual, error) -> {
                    if (error != null) throw new BandAlarmEditFailure(true, bandAlarmCause(error));
                    return actual;
                }));
            }).whenComplete((ignored, failure) -> link.writeBusy().set(false)).thenApply(actual -> actual);
        } catch (RuntimeException failure) {
            link.writeBusy().set(false);
            return java.util.concurrent.CompletableFuture.failedFuture(new BandAlarmEditFailure(false, failure));
        }
    }

    public static java.util.concurrent.CompletionStage<nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.GoalsConfig>
            readActivityGoals(long session) {
        var live = instance;
        var queue = live == null ? null : live.commands;
        if (session == 0 || queue == null || live.stopRequested || session != live.sessionEpoch) {
            return java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException("GOALS_SESSION_CHANGED"));
        }
        var query = io.github.miam1ku.mibandoplusbridge.protocol.BandHealthConfigCommand.activityGoalsQuery();
        return queue.request(query, 8, 42, 4000).thenApply(reply -> {
            if (notificationSessionId() != session || !reply.hasHealth() || !reply.getHealth().hasGoalsConfig()) {
                throw new IllegalStateException("GOALS_CONFIG_UNAVAILABLE");
            }
            return reply.getHealth().getGoalsConfig();
        });
    }

    public static java.util.concurrent.CompletionStage<nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.GoalsConfig>
            changeActivityDurationGoal(long session, nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.GoalsConfig baseline, int wanted) {
        return readActivityGoals(session).thenCompose(before -> {
            var live = instance;
            var queue = live == null ? null : live.commands;
            if (queue == null || live.stopRequested || live.sessionEpoch != session || !before.equals(baseline)
                    || !"miwear.watch.o66tc".equals(io.github.miam1ku.mibandoplusbridge.data.LocalPrefs
                            .open(live, "band-state").getString("modelId", ""))) {
                return java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException("GOALS_BASELINE_CHANGED"));
            }
            var command = io.github.miam1ku.mibandoplusbridge.protocol.BandHealthConfigCommand.activityDurationGoal(before, wanted);
            return queue.request(command, 8, 43, 2500).handle((reply, error) -> null)
                    .thenCompose(ignored -> readActivityGoals(session));
        });
    }

    public static java.util.concurrent.CompletionStage<nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.HeartRate>
            changeHeartRateInterval(long session, nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.HeartRate baseline, int wanted) {
        return changeHeartRateSetting(session, baseline, before ->
                io.github.miam1ku.mibandoplusbridge.protocol.BandHealthConfigCommand.heartRateInterval(before, wanted));
    }

    public static java.util.concurrent.CompletionStage<XiaomiProto.HeartRate> changeHeartRateAlert(long session,
            XiaomiProto.HeartRate baseline,
            io.github.miam1ku.mibandoplusbridge.protocol.BandHealthConfigCommand.HeartRateAlert alert, boolean wanted) {
        return changeHeartRateSetting(session, baseline, before ->
                io.github.miam1ku.mibandoplusbridge.protocol.BandHealthConfigCommand.heartRateAlert(before, alert, wanted));
    }

    public static java.util.concurrent.CompletionStage<XiaomiProto.HeartRate> changeHeartRateThreshold(long session,
            XiaomiProto.HeartRate baseline,
            io.github.miam1ku.mibandoplusbridge.protocol.BandHealthConfigCommand.HeartRateAlert alert, int wanted) {
        return changeHeartRateSetting(session, baseline, before ->
                io.github.miam1ku.mibandoplusbridge.protocol.BandHealthConfigCommand.heartRateThreshold(before, alert, wanted));
    }

    private static java.util.concurrent.CompletionStage<XiaomiProto.HeartRate> changeHeartRateSetting(long session,
            XiaomiProto.HeartRate baseline, java.util.function.Function<XiaomiProto.HeartRate, XiaomiProto.Command> edit) {
        var original = instance;
        var originalQueue = original == null ? null : original.commands;
        return readHeartRateConfig(session).thenCompose(before -> {
            var live = instance;
            var queue = live == null ? null : live.commands;
            String model = live == null ? "" : io.github.miam1ku.mibandoplusbridge.data.LocalPrefs
                    .open(live, "band-state").getString("modelId", "");
            if (!"miwear.watch.o66tc".equals(model) || live != original || queue != originalQueue
                    || queue == null || live.stopRequested
                    || session != live.sessionEpoch || !before.equals(baseline)) {
                return java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException("HEART_RATE_BASELINE_CHANGED"));
            }
            var command = edit.apply(before);
            return queue.request(command, 8, 11, 2500).handle((reply, error) -> null)
                    .thenCompose(ignored -> readHeartRateConfig(session)).thenApply(actual -> {
                        io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(live,
                                "HEART_RATE_SETTING_VERIFY matched=" + actual.equals(command.getHealth().getHeartRate()));
                        return actual;
                    });
        });
    }

    public record VibrationReadback(XiaomiProto.VibrationPatterns patterns, boolean matched) {}

    public static java.util.concurrent.CompletionStage<VibrationReadback> changeBandVibration(long session,
            XiaomiProto.VibrationPatterns baseline, int category, int wanted) {
        var owner = instance;
        var currentQueue = owner == null ? null : owner.commands;
        if (session == 0 || currentQueue == null || notificationSessionId() != session
                || !owner.vibrationWriteBusy.compareAndSet(false, true)) {
            return java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException("VIBRATION_WRITE_UNAVAILABLE"));
        }
        return readVibrationPatterns(session).thenCompose(before -> {
            String model = io.github.miam1ku.mibandoplusbridge.data.LocalPrefs
                    .open(owner, "band-state").getString("modelId", "");
            if (instance != owner || owner.commands != currentQueue || notificationSessionId() != session
                    || !"miwear.watch.o66tc".equals(model) || !before.equals(baseline)
                    || !io.github.miam1ku.mibandoplusbridge.protocol.BandCustomVibrationSnapshot
                            .hasCompleteBand10Assignments(before)) {
                return java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException("VIBRATION_BASELINE_CHANGED"));
            }
            var expected = BandSystemSettingsCommand.withVibrationPreset(before, category, wanted);
            return currentQueue.request(BandSystemSettingsCommand.vibrationPreset(category, wanted), 2, 47, 4000)
                    .handle((reply, error) -> null).thenCompose(ignored -> readVibrationPatterns(session))
                    .thenApply(actual -> {
                        boolean matched = expected.equals(actual);
                        io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(owner,
                                "VIBRATION_VERIFY category=" + category + " wanted=" + wanted + " matched=" + matched);
                        return new VibrationReadback(actual, matched);
                    });
        }).whenComplete((ignored, error) -> owner.vibrationWriteBusy.set(false));
    }

    private void noteWidgets(long epoch,
            nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.Command command) {
        if (epoch != sessionEpoch || stopRequested || command.getStatus() != 0 || !command.hasSystem()) return;
        var system = command.getSystem();
        if (command.getSubtype() == 51 && system.hasWidgetScreens()) {
            var layout = system.getWidgetScreens();
            widgetLayout = new WidgetLayout(epoch, layout);
            io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this,
                    "WIDGET_SCREENS screens=" + layout.getWidgetScreenCount() + " fullList=" + layout.getIsFullList());
        } else if (command.getSubtype() == 53 && system.hasWidgetParts()) {
            var catalog = system.getWidgetParts();
            widgetCatalog = new WidgetCatalog(epoch, catalog);
            io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this,
                    "WIDGET_PARTS parts=" + catalog.getWidgetPartCount());
        }
    }

    private void rememberDndSync(boolean enabled) {
        if (dndSyncStored != null && dndSyncStored == enabled) return;
        dndSyncStored = enabled;
        try {
            io.github.miam1ku.mibandoplusbridge.data.LocalPrefs.open(this, FEATURES)
                    .edit().putBoolean(DND_SYNC_OFF_KEY, !enabled).commit();
        } catch (RuntimeException ignored) { }
    }

    private void pushDndState(io.github.miam1ku.mibandoplusbridge.protocol.LiveCommandQueue queue, boolean resend) {
        if (stopRequested || queue != commands) return;
        if (!dndSync.canMirror()) {
            io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this, "DND_SYNC_HOLD bandSync=off-or-unconfirmed push");
            return;
        }
        boolean phoneOn = io.github.miam1ku.mibandoplusbridge.notify.PhoneDnd.blocksNotifications(
                io.github.miam1ku.mibandoplusbridge.notify.PhoneDnd.currentFilter(this));
        if (!io.github.miam1ku.mibandoplusbridge.notify.PhoneDnd.sendPhoneRule(
                dndPushPhone, phoneOn, dndBandKnown, dndBandOn)) {
            io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this, "DND_HOLD phone=" + phoneOn
                    + " changed=" + dndPushPhone + " bandKnown=" + dndBandKnown + " band=" + dndBandOn);
            if (!resend) sendQuietly(queue, io.github.miam1ku.mibandoplusbridge.protocol.BandDndCommand.queryRules());
            return;
        }
        lastDndSentNanos = System.nanoTime();
        int activatedAt = io.github.miam1ku.mibandoplusbridge.protocol.BandDndCommand.activatedAt(
                System.currentTimeMillis());
        sendQuietly(queue, io.github.miam1ku.mibandoplusbridge.protocol.BandDndCommand.state(phoneOn));
        sendQuietly(queue, io.github.miam1ku.mibandoplusbridge.protocol.BandDndCommand.phoneSilent(phoneOn));
        sendQuietly(queue, io.github.miam1ku.mibandoplusbridge.protocol.BandDndCommand.phoneRules(phoneOn, activatedAt));
        if (resend) {
            sendQuietly(queue, io.github.miam1ku.mibandoplusbridge.protocol.BandDndCommand.queryRules());
            return;
        }
        sendQuietly(queue, io.github.miam1ku.mibandoplusbridge.protocol.BandDndCommand.queryRules());
        if (dndRulesAgain != null) main.removeCallbacks(dndRulesAgain);
        dndRulesAgain = () -> pushDndState(queue, true);
        main.postDelayed(dndRulesAgain, 2000);
    }

    private void replyMusic() {
        var queue = commands;
        if (stopRequested || queue == null) return;
        // Without a live watcher we cannot vouch for any earlier track or playback state.
        android.media.AudioManager audio = getSystemService(android.media.AudioManager.class);
        int volume = 0;
        if (audio != null) {
            int max = audio.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC);
            volume = io.github.miam1ku.mibandoplusbridge.protocol.BandMusicCommand.percent(
                    audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC), max);
        }
        var command = io.github.miam1ku.mibandoplusbridge.protocol.BandMusicCommand.nothing(volume);
        io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this, "MUSIC_REPLY state="
                + "0 volume=" + volume);
        sendQuietly(queue, command);
    }

    private void replySilent() {
        var queue = commands;
        if (stopRequested || queue == null) return;
        boolean on = io.github.miam1ku.mibandoplusbridge.notify.PhoneDnd.blocksNotifications(
                io.github.miam1ku.mibandoplusbridge.notify.PhoneDnd.currentFilter(this));
        io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this, "SILENT_REQ on=" + on);
        sendQuietly(queue, io.github.miam1ku.mibandoplusbridge.protocol.BandDndCommand.phoneSilent(on));
    }


    private void applyBandManual(nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.Command command) {
        // With the band's switch off the two sides are independent, in both directions.
        if (!dndSync.canMirror()) return;
        Boolean bandOn = io.github.miam1ku.mibandoplusbridge.protocol.BandDndCommand.pushedManualState(command);
        if (bandOn == null) return;
        if (!io.github.miam1ku.mibandoplusbridge.notify.PhoneDnd.acceptBandManual(
                bandOn, io.github.miam1ku.mibandoplusbridge.notify.PhoneDnd.currentFilter(this),
                lastDndSentNanos, System.nanoTime())) return;
        requestPhoneDnd(bandOn);
    }

    private void requestPhoneDnd(boolean on) {
        var queue = commands;
        java.util.function.BooleanSupplier current = () ->
                sameDndLink(queue, commands, stopRequested, dndSync.canMirror())
                        && instance == this && notificationSessionReady(this);
        main.post(() -> {
            if (!current.getAsBoolean()) return;
            if (!io.github.miam1ku.mibandoplusbridge.notify.PhoneDnd.acceptBandManual(
                    on, io.github.miam1ku.mibandoplusbridge.notify.PhoneDnd.currentFilter(this),
                    lastDndSentNanos, System.nanoTime())) return;
            var attempt = io.github.miam1ku.mibandoplusbridge.notify.PhoneDnd.apply(this, on);
            io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this, "DND_FROM_BAND on=" + on
                    + " applied=" + attempt.applied() + " policy=" + attempt.policy()
                    + " via=" + attempt.via());
            if (attempt.applied() || !current.getAsBoolean()) return;
            if (!OppoHealthIntegration.enabled(this)) {
                askRootZen(on, current);
                return;
            }
            Intent intent = new Intent(io.github.miam1ku.mibandoplusbridge.hook.OHealthDndHook.ACTION)
                    .setPackage(HEALTH_PACKAGE)
                    .putExtra("on", on);
            sendOrderedBroadcast(intent, null, new BroadcastReceiver() {
                @Override public void onReceive(Context context, Intent done) {
                    boolean applied = getResultCode() == 1;
                    io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(BandLiveService.this,
                            "DND_FROM_BAND_HOST on=" + on + " applied=" + applied
                                    + " via=" + getResultData());
                    if (!applied && current.getAsBoolean()) askRootZen(on, current);
                }
            }, main, 0, null, null);
        });
    }

    static boolean sameDndLink(Object expected, Object current, boolean stopping, boolean mirrorAllowed) {
        return expected != null && expected == current && !stopping && mirrorAllowed;
    }

    private void askRootZen(boolean on, java.util.function.BooleanSupplier current) {
        HostKeepAlive.runRoot(() -> {
            if (!current.getAsBoolean()) {
                io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this, "DND_FROM_BAND_ROOT_SKIPPED link");
                return;
            }
            boolean wrote = OwnershipController.setZenMode(on);
            boolean applied = wrote && io.github.miam1ku.mibandoplusbridge.notify.PhoneDnd.blocksNotifications(
                    io.github.miam1ku.mibandoplusbridge.notify.PhoneDnd.currentFilter(this)) == on;
            io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this, "DND_FROM_BAND_ROOT on=" + on
                    + " wrote=" + wrote + " applied=" + applied);
        });
    }

    private boolean historyMayRun() {
        int hour = java.time.LocalTime.now().getHour();
        long nowMs = System.currentTimeMillis();
        boolean evidence = wakeEvidence(nowMs);
        if (nightStillSuppressed(hour, evidence)) return false;
        boolean night = isNightWindow(hour);
        boolean cooldown = historyCooldownActive(night, android.os.SystemClock.elapsedRealtime(),
                historyCooldownUntilElapsedMs);
        boolean quiet = sleepStateUnsupported && !waitingForInitialSleepState
                && !cooldown && !evidence && nightQuietObserved();
        boolean stale = quietSignalStale && !evidence;
        Boolean gatedSleepState = evidence || napCapReached(isSleepProtectionWindow(hour),
                historyDeferredSinceElapsedMs, android.os.SystemClock.elapsedRealtime()) ? Boolean.FALSE : bandAsleep;
        return shouldRequestHistory(night, sleepStateUnsupported, gatedSleepState,
                waitingForInitialSleepState, quiet, cooldown, stale);
    }

    /**
     * History pulls make the band close an open sleep file (firmware logs "Force wk-5"), at any
     * hour, so a daytime nap is gated by the band's own state just like a night. Outside the
     * night hold a band that keeps reporting asleep is trusted for {@link #DAY_ASLEEP_DEFER_HOURS}.
     */
    static boolean napCapReached(boolean suppressionWindow, long deferredSinceElapsedMs, long nowElapsedMs) {
        return !suppressionWindow && deferredSinceElapsedMs >= 0
                && nowElapsedMs - deferredSinceElapsedMs >= TimeUnit.HOURS.toMillis(DAY_ASLEEP_DEFER_HOURS);
    }

    static long nightRestartCooldownRemainingMs(boolean night, long nowMs, long lastFlushAtMs) {
        if (!night || lastFlushAtMs <= 0 || nowMs < lastFlushAtMs) return 0;
        return Math.max(0, TimeUnit.MINUTES.toMillis(NIGHT_RESTART_COOLDOWN_MINUTES) - (nowMs - lastFlushAtMs));
    }

    static boolean historyCooldownActive(boolean night, long nowElapsedMs, long untilElapsedMs) {
        return night && untilElapsedMs > 0 && nowElapsedMs < untilElapsedMs;
    }

    static boolean sleepStateFresh(long nowElapsedMs, long reportedAtElapsedMs) {
        return reportedAtElapsedMs >= 0 && nowElapsedMs >= reportedAtElapsedMs
                && nowElapsedMs - reportedAtElapsedMs <= TimeUnit.MINUTES.toMillis(SLEEP_STATE_FRESH_MINUTES);
    }

    static boolean wakeStateConfirmed(Boolean asleep, int awakeSamples, long nowElapsedMs, long reportedAtElapsedMs) {
        return Boolean.FALSE.equals(asleep) && awakeSamples >= AWAKE_CONFIRM_SAMPLES
                && sleepStateFresh(nowElapsedMs, reportedAtElapsedMs);
    }

    static int nextAwakeSampleCount(int previous, long previousAtElapsedMs, long nowElapsedMs) {
        // Permit normal five-minute polling and scheduling jitter, but not reports
        // separated by an extended suspend or missing intermediate reports.
        if (previous <= 0 || previousAtElapsedMs < 0 || nowElapsedMs < previousAtElapsedMs
                || nowElapsedMs - previousAtElapsedMs >= TimeUnit.MINUTES.toMillis(2 * SLEEP_STATE_POLL_MINUTES)) {
            return 1;
        }
        return Math.min(previous, AWAKE_CONFIRM_SAMPLES - 1) + 1;
    }

    static long sleepStateDeadlineMs(long nowElapsedMs) {
        return nowElapsedMs + TimeUnit.SECONDS.toMillis(INITIAL_HISTORY_SYNC_WAIT_SECONDS);
    }

    static boolean sleepStateWaitExpired(boolean waiting, long nowElapsedMs, long deadlineElapsedMs) {
        return waiting && deadlineElapsedMs > 0 && nowElapsedMs >= deadlineElapsedMs;
    }

    /** Asks the band before pulling history; the reply or the timeout resumes the pending pull. */
    private boolean checkSleepStateBeforeHistory() {
        long nowElapsedMs = android.os.SystemClock.elapsedRealtime();
        if (sleepStateUnsupported || waitingForInitialSleepState || commands == null
                || sleepStateFresh(nowElapsedMs, bandAsleepAtElapsedMs)) {
            return false;
        }
        waitingForInitialSleepState = true;
        historyStateDeadlineElapsedMs = sleepStateDeadlineMs(nowElapsedMs);
        requestSleepState(true);
        return true;
    }

    private void requestHistoryWhenAwake(boolean historical) {
        pendingHistoryIncludesHistory |= historical && !isNightWindow();
        boolean manualRequested = isManualSyncOverrideActive(manualSyncRequested,
                manualSyncRequestedAtMs, android.os.SystemClock.elapsedRealtime());
        if (manualRequested) pendingHistoryIncludesHistory = true;
        historySyncPending = true;
        if (historyDeferredSinceElapsedMs < 0) {
            historyDeferredSinceElapsedMs = android.os.SystemClock.elapsedRealtime();
        }
        if (!manualRequested && checkSleepStateBeforeHistory()) return;
        if (!manualRequested && !historyMayRun()) {
            healthCollectionStatus("HISTORY_SYNC_QUEUED");
            logPendingHistoryDeferral();
            return;
        }
        flushPendingHistory();
    }

    private void logPendingHistoryDeferral() {
        String line = "HISTORY_SYNC deferred reason=" + historyDeferReason()
                + " asleep=" + bandAsleep
                + " waiting=" + waitingForInitialSleepState
                + " quiet=" + (sleepStateUnsupported && nightQuietObserved());
        // The initial pull enters through the tick, which repeats while it is pending.
        if (line.equals(lastHistoryDeferLine)) return;
        lastHistoryDeferLine = line;
        io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this, line);
    }

    /** Mirrors {@link #historyMayRun()} so a deferred line names the gate that held it. */
    private String historyDeferReason() {
        int hour = java.time.LocalTime.now().getHour();
        boolean evidence = wakeEvidence.observed();
        if (nightStillSuppressed(hour, evidence)) {
            return isNightWindow(hour) ? "night" : "late-hold-no-wake-evidence";
        }
        if (waitingForInitialSleepState) return "waiting-sleep-state";
        if (historyCooldownActive(isNightWindow(hour), android.os.SystemClock.elapsedRealtime(),
                historyCooldownUntilElapsedMs)) return "cooldown";
        if (!sleepStateUnsupported) return isSleepProtectionWindow(hour) ? "band-asleep" : "band-asleep-nap";
        if (quietSignalStale && !evidence) return "steps-stale";
        return "quiet";
    }

    private void flushPendingHistory() {
        if (!historySyncPending) return;
        boolean manualOverride = consumeManualSync(manualSyncRequested, historySync != null,
                manualSyncRequestedAtMs, android.os.SystemClock.elapsedRealtime());
        if (historySync == null) return;
        if (!historyShouldFlush(true, manualOverride, historyMayRun())) {
            logPendingHistoryDeferral();
            return;
        }
        boolean historical = pendingHistoryIncludesHistory && (manualOverride || !isNightWindow());
        historySyncPending = false;
        historyDeferredSinceElapsedMs = -1;
        lastHistoryDeferLine = null;
        pendingHistoryIncludesHistory = false;
        historySync.request(historical);
        if (isNightWindow()) {
            // Only updateNightTransition can record a quiet episode and its start time.
            persistNightCooldown();
        }
        io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this,
                "HISTORY_SYNC resume includesHistory=" + historical);
        if (historical) {
            bindHealthHost();
            nextWeatherAt = System.nanoTime() + TimeUnit.MINUTES.toNanos(30);
            weatherSync.refreshAndSend();
        }
    }

    /** Read-only: a tick checks this several times, so expiry must not clear the request. */
    static boolean isManualSyncOverrideActive(AtomicBoolean requested, long requestedAtMs, long nowMs) {
        return requested.get() && overrideWithinTtl(requestedAtMs, nowMs);
    }

    private static boolean overrideWithinTtl(long requestedAtMs, long nowMs) {
        return requestedAtMs > 0 && nowMs >= requestedAtMs
                && nowMs - requestedAtMs <= MANUAL_SYNC_OVERRIDE_TTL_MS;
    }

    static boolean consumeManualSync(AtomicBoolean requested, boolean historyReady,
            long requestedAtMs, long nowMs) {
        if (!historyReady) return false;
        if (!requested.compareAndSet(true, false)) return false;
        // Expired requests still get cleared here so a stale flag cannot outlive its round.
        return overrideWithinTtl(requestedAtMs, nowMs);
    }

    static boolean historyShouldFlush(boolean pending, boolean manualOverride, boolean mayRun) {
        return pending && (manualOverride || mayRun);
    }

    static boolean sleepProbeMissed(XiaomiProto.Command response, Throwable error, boolean newerReport) {
        return !newerReport && (error != null
                || io.github.miam1ku.mibandoplusbridge.notify.SleepMusic.asleep(response) == null);
    }

    private void requestSleepState(boolean beforeHistory) {
        var queue = commands;
        if (sleepStateUnsupported || stopRequested || queue == null || sleepProbeQueue == queue
                || !(beforeHistory || shouldPollSleepStateNow())) {
            return;
        }
        long epoch = sessionEpoch;
        long reportSerial = sleepReportSerial;
        sleepProbeQueue = queue;
        queue.request(io.github.miam1ku.mibandoplusbridge.notify.SleepMusic.query(), 2, 78)
                .whenCompleteAsync((response, error) -> {
                    if (sleepProbeQueue == queue) sleepProbeQueue = null;
                    if (epoch == sessionEpoch && commands == queue && !stopRequested
                            && sleepProbeMissed(response, error, reportSerial != sleepReportSerial)) {
                        noteSleepStateMiss();
                    }
                }, coordinator);
    }

    @androidx.annotation.WorkerThread
    private void noteSleep(nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.Command command) {
        Boolean asleep = io.github.miam1ku.mibandoplusbridge.notify.SleepMusic.asleep(command);
        if (asleep == null) return;
        sleepReportSerial++;
        sleepStateMisses = 0;
        if (sleepStateUnsupported) {
            sleepStateUnsupported = false;
            persistSleepStateUnsupported(false);
        }
        boolean changed = !asleep.equals(bandAsleep);
        long previousAtElapsedMs = bandAsleepAtElapsedMs;
        bandAsleep = asleep;
        bandAsleepAtElapsedMs = android.os.SystemClock.elapsedRealtime();
        waitingForInitialSleepState = false;
        historyStateDeadlineElapsedMs = 0;
        if (changed && historySyncPending) {
            io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this,
                    "HISTORY_SYNC sleep state=" + (asleep ? "SLEEPING" : "AWAKE")
                            + " pending=" + historySyncPending);
        }
        if (asleep) {
            if (changed) {
                wakeEvidence.beginEpisode(System.currentTimeMillis());
                wakeEvidenceCheckedAtElapsedMs = -1;
            }
            awakeSamples = 0;
        } else {
            awakeSamples = nextAwakeSampleCount(awakeSamples, previousAtElapsedMs, bandAsleepAtElapsedMs);
            if (historySyncPending && awakeSamples < AWAKE_CONFIRM_SAMPLES
                    && !isNightWindow() && isSleepSuppressionWindow()) {
                nextSleepStateAt = Math.min(nextSleepStateAt,
                        System.nanoTime() + TimeUnit.SECONDS.toNanos(LATE_AWAKE_CONFIRM_SECONDS));
            }
            if (nightAwakeConfirmed(isNightWindow(), awakeSamples)) {
                flushPendingHistory();
            } else {
                io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this,
                        "SLEEP_STATE awake streak=" + awakeSamples + " (deferred)");
            }
        }
        if (!sleepPauseOn) return;
        long now = System.currentTimeMillis();
        var report = command.getSubtype() == 79 ? sleepMusic.push(asleep, now) : sleepMusic.observe(asleep, now);
        if ((report.effect() == io.github.miam1ku.mibandoplusbridge.notify.SleepMusic.Effect.BASELINE && asleep)
                || report.effect() == io.github.miam1ku.mibandoplusbridge.notify.SleepMusic.Effect.WOKE) {
            if (io.github.miam1ku.mibandoplusbridge.notify.SleepMusic.rememberCutoff(this, now)) {
                sleepArmedAtMs = Math.max(sleepArmedAtMs, now);
            }
        }
        applySleep(report, switch (report.effect()) {
            case PAUSE -> "SLEEP_MUSIC pause";
            case BASELINE -> "SLEEP_MUSIC baseline asleep=" + asleep;
            case WOKE -> "SLEEP_MUSIC awake";
            case UNCHANGED -> null;
        });
    }

    private void noteSleepFile(java.util.List<io.github.miam1ku.mibandoplusbridge.protocol.BandHistoryParser.Measurement> measurements) {
        if (!sleepPauseOn || measurements == null) return;
        long now = System.currentTimeMillis();
        for (var measurement : measurements) {
            if (!"sleep_interval".equals(measurement.kind)) continue;
            var report = sleepMusic.currentNight(measurement.startMs, measurement.endMs, sleepArmedAtMs, now);
            if (report.effect() != io.github.miam1ku.mibandoplusbridge.notify.SleepMusic.Effect.PAUSE) continue;
            applySleep(report, "SLEEP_MUSIC pause file");
        }
    }

    private void applySleep(io.github.miam1ku.mibandoplusbridge.notify.SleepMusic.Report report, String line) {
        if (line == null) return;
        io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this, line);
        android.util.Log.i("OplusBandBridge", line);
        if (report.effect() != io.github.miam1ku.mibandoplusbridge.notify.SleepMusic.Effect.PAUSE) return;
        int generation = report.generation();
        main.post(() -> {
            if (!sleepPauseOn || sleepMusic.generation() != generation) return;
            io.github.miam1ku.mibandoplusbridge.notify.NativeMusic.pause(this);
        });
    }

    private void noteBandRules(nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.Command command) {
        Boolean on = io.github.miam1ku.mibandoplusbridge.protocol.BandDndCommand.manualState(command);
        if (on == null) return;
        dndBandKnown = true;
        dndBandOn = on;
    }

    private void adoptStoredBand() {
        if (!dndSync.canMirror() || dndPushPhone || !dndBandKnown) return;
        boolean phoneOn = io.github.miam1ku.mibandoplusbridge.notify.PhoneDnd.blocksNotifications(
                io.github.miam1ku.mibandoplusbridge.notify.PhoneDnd.currentFilter(this));
        if (dndBandOn == phoneOn || !dndAdopted.compareAndSet(false, true)) return;
        requestPhoneDnd(dndBandOn);
    }

    private static void sendQuietly(
            io.github.miam1ku.mibandoplusbridge.protocol.LiveCommandQueue queue,
            nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.Command command) {
        int subtype = command.getSubtype();
        queue.send(command).exceptionally(error -> {
            android.util.Log.i("OplusBandBridge", "DND_SYNC_REJECTED subtype=" + subtype);
            return null;
        });
    }

    private static String describeSystem(
            nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.Command command) {
        byte[] raw = command.toByteArray();
        int subtype = command.getSubtype();
        if (subtype == 9 || subtype == 21 || (command.hasSystem() && command.getSystem().hasPassword())) {
            return "rx type=2 subtype=" + subtype + " status=" + command.getStatus()
                    + " bytes=" + raw.length + " passwordPayload=redacted";
        }
        int cap = subtype == 29 ? 700
                : subtype == 39 ? 2400
                : subtype == 46 || subtype == 51 || subtype == 53 ? 1200
                : subtype == 78 || subtype == 79 || subtype == 109 ? 400
                : 120;
        StringBuilder hex = new StringBuilder(Math.min(raw.length, cap) * 2);
        int shown = Math.min(raw.length, cap);
        for (int i = 0; i < shown; i++) {
            hex.append(Character.forDigit((raw[i] >> 4) & 0xf, 16))
                    .append(Character.forDigit(raw[i] & 0xf, 16));
        }
        StringBuilder rules = new StringBuilder();
        if (command.hasSystem() && command.getSystem().hasPhoneZenRules()) {
            var list = command.getSystem().getPhoneZenRules().getRuleList();
            rules.append(" rules=").append(list.size());
            for (var rule : list) {
                rules.append(" {").append(rule.getName()).append(" manual=").append(rule.getManual())
                        .append(" state=").append(rule.getState()).append('}');
            }
        }
        StringBuilder extra = new StringBuilder();
        if (command.hasSystem()) {
            var system = command.getSystem();
            if (system.hasDisplayItems()) {
                var items = system.getDisplayItems().getDisplayItemList();
                int disabled = 0;
                StringBuilder codes = new StringBuilder();
                for (int i = 0; i < items.size(); i++) {
                    if (items.get(i).getDisabled()) disabled++;
                    if (i < 12) codes.append(i == 0 ? "" : ",").append(items.get(i).getCode());
                }
                extra.append(" displayItems=").append(items.size()).append(" disabled=").append(disabled)
                        .append(" codes=").append(codes);
            }
            if (system.hasSimpleWidgets()) {
                extra.append(" simpleWidgets=").append(system.getSimpleWidgets().getSimpleWidgetCount());
            }
            if (system.hasLanguage()) {
                extra.append(" language=").append(system.getLanguage().getCode());
            }
            if (system.hasDndStatus()) {
                extra.append(" dndStatus=").append(system.getDndStatus().getStatus());
            }
            if (system.hasPassword()) {
                extra.append(" passwordState=").append(system.getPassword().getState());
            }
            if (system.hasCamera()) {
                extra.append(" camera=").append(system.getCamera().getEnabled());
            }
            if (system.hasWorkoutTypes()) {
                var types = system.getWorkoutTypes().getWorkoutTypeList();
                StringBuilder codes = new StringBuilder();
                for (int i = 0; i < types.size() && i < 10; i++) {
                    codes.append(i == 0 ? "" : ",").append(types.get(i).getType());
                }
                extra.append(" workoutTypes=").append(types.size())
                        .append(" unknown2=").append(system.getWorkoutTypes().getUnknown2())
                        .append(" types=").append(codes);
            }
            if (system.hasVibrationPatterns()) {
                var vibration = system.getVibrationPatterns();
                extra.append(" vibrationTypes=").append(vibration.getNotificationTypeCount())
                        .append(" custom=").append(vibration.getCustomVibrationPatternCount());
            }
            if (system.hasWidgetScreens()) {
                var widgets = system.getWidgetScreens();
                extra.append(" widgetScreens=").append(widgets.getWidgetScreenCount())
                        .append(" fullList=").append(widgets.getIsFullList());
            }
            if (system.hasWidgetV3Layout()) {
                var layout = system.getWidgetV3Layout();
                extra.append(" widgetV3Items=").append(layout.getItemCount())
                        .append(" min=").append(layout.getMinCount()).append(" max=").append(layout.getMaxCount());
            }
            if (system.hasWidgetV3Catalog()) {
                var catalog = system.getWidgetV3Catalog();
                int count = 0;
                for (var group : catalog.getGroupList()) count += group.getItemCount();
                extra.append(" widgetV3Groups=").append(catalog.getGroupCount()).append(" items=").append(count);
            }
            if (system.hasBasicDeviceState()) {
                var state = system.getBasicDeviceState();
                extra.append(" charging=").append(state.getIsCharging())
                        .append(" battery=").append(state.getBatteryLevel())
                        .append(" worn=").append(state.getIsWorn())
                        .append(" asleep=").append(state.getIsUserAsleep());
            }
            if (system.hasDeviceState()) {
                var state = system.getDeviceState();
                extra.append(" charge=").append(state.getChargingState())
                        .append(" wear=").append(state.getWearingState())
                        .append(" sleep=").append(state.getSleepState());
            }
        }
        return "rx type=2 subtype=" + command.getSubtype() + " status=" + command.getStatus()
                + " bytes=" + raw.length + rules + extra + " hex=" + hex;
    }

    public static boolean workoutGpsEnabled(Context context) {
        return io.github.miam1ku.mibandoplusbridge.data.LocalPrefs.open(context, FEATURES)
                .getBoolean(WORKOUT_GPS_KEY, false);
    }

    public static boolean setWorkoutGpsEnabled(Context context, boolean enabled) {
        return io.github.miam1ku.mibandoplusbridge.data.LocalPrefs.open(context, FEATURES)
                .edit().putBoolean(WORKOUT_GPS_KEY, enabled).commit();
    }

    public static void workoutGpsChanged(Context context) {
        BandLiveService live = instance;
        if (live == null || live.stopRequested || live.workoutGps == null) return;
        try {
            live.coordinator.execute(() -> {
                if (!live.stopRequested && live.workoutGps != null) live.workoutGps.onSettingsChanged();
            });
        } catch (java.util.concurrent.RejectedExecutionException stopping) { }
    }

    private void onWorkoutLocation(android.location.Location location) {
        if (location == null || workoutGps == null) return;
        float horizontalAccuracy = location.hasAccuracy() ? location.getAccuracy() : Float.NaN;
        float verticalAccuracy = location.hasVerticalAccuracy() ? location.getVerticalAccuracyMeters() : Float.NaN;
        var fix = new io.github.miam1ku.mibandoplusbridge.protocol.BandWorkoutCommand.LocationFix(
                location.getTime(),
                location.getLatitude(),
                location.getLongitude(),
                location.hasAltitude() ? location.getAltitude() : 0.0,
                location.hasSpeed() ? location.getSpeed() : 0f,
                location.hasBearing() ? location.getBearing() : 0f,
                horizontalAccuracy,
                verticalAccuracy);
        try {
            coordinator.execute(() -> {
                if (!stopRequested && workoutGps != null) workoutGps.onLocation(fix);
            });
        } catch (java.util.concurrent.RejectedExecutionException stopping) { }
    }

    private boolean hasFineLocationPermission() {
        return checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)
                == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    private boolean hasBackgroundLocationPermission() {
        return checkSelfPermission(android.Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    private WorkoutGpsBridge.Access checkWorkoutGpsAccess() {
        if (!workoutGpsEnabled(this) || !hasFineLocationPermission()) {
            return WorkoutGpsBridge.Access.UNAVAILABLE;
        }
        android.location.LocationManager manager = getSystemService(android.location.LocationManager.class);
        if (manager == null || !manager.isProviderEnabled(android.location.LocationManager.GPS_PROVIDER)) {
            return WorkoutGpsBridge.Access.UNAVAILABLE;
        }
        if (!hasBackgroundLocationPermission()) {
            return WorkoutGpsBridge.Access.NO_BACKGROUND_PERMISSION;
        }
        return WorkoutGpsBridge.Access.READY;
    }

    private boolean startWorkoutGps() {
        if (!hasFineLocationPermission()) return false;
        android.location.LocationManager manager = getSystemService(android.location.LocationManager.class);
        if (manager == null || !manager.isProviderEnabled(android.location.LocationManager.GPS_PROVIDER)) {
            return false;
        }
        if (!upgradeForegroundForGps()) return false;
        try {
            manager.requestLocationUpdates(android.location.LocationManager.GPS_PROVIDER,
                    1_000L, 0f, workoutLocationListener, android.os.Looper.getMainLooper());
            return true;
        } catch (SecurityException | IllegalArgumentException | IllegalStateException failure) {
            downgradeForegroundFromGps();
            io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this,
                    "WORKOUT_GPS_PROVIDER_FAILED " + failure.getClass().getSimpleName());
            return false;
        }
    }

    private void stopWorkoutGps() {
        try {
            android.location.LocationManager manager = getSystemService(android.location.LocationManager.class);
            if (manager != null) manager.removeUpdates(workoutLocationListener);
        } catch (RuntimeException ignored) { }
        downgradeForegroundFromGps();
    }

    private boolean upgradeForegroundForGps() {
        if (!hasFineLocationPermission()) return false;
        gpsForegroundActive = true;
        try {
            show(noticeState.currentTitle("手环已连接"), true);
            return true;
        } catch (SecurityException | IllegalStateException failure) {
            gpsForegroundActive = false;
            io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this,
                    "WORKOUT_GPS_FGS_UPGRADE_FAILED " + failure.getClass().getSimpleName());
            return false;
        }
    }

    private void downgradeForegroundFromGps() {
        if (!gpsForegroundActive) return;
        gpsForegroundActive = false;
        try {
            show(noticeState.currentTitle("手环已连接"), false);
        } catch (RuntimeException ignored) { }
    }

    private void show(String title) {
        show(title, gpsForegroundActive);
    }

    private void show(String title, boolean includeLocation) {
        boolean withLocation = includeLocation && hasFineLocationPermission();
        noticeState.update(title, withLocation, () -> {
            NotificationManager manager = getSystemService(NotificationManager.class);
            NotificationChannel channel = new NotificationChannel(CHANNEL, "手环连接", NotificationManager.IMPORTANCE_LOW);
            channel.setShowBadge(false);
            manager.createNotificationChannel(channel);
        }, offered -> {
            Notification.Builder notice = new Notification.Builder(this, CHANNEL)
                    .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                    .setContentTitle(title)
                    .setOnlyAlertOnce(true)
                    .setOngoing(true);
            if (offered) {
                Intent repair = new Intent(this, BandLiveService.class).setAction(ACTION_REPAIR);
                notice.addAction(new Notification.Action.Builder(null, "重新配对",
                        android.app.PendingIntent.getService(this, 0, repair,
                                android.app.PendingIntent.FLAG_IMMUTABLE | android.app.PendingIntent.FLAG_UPDATE_CURRENT))
                        .build());
            }
            int type = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE;
            if (withLocation) type |= ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION;
            startForeground(NOTICE, notice.build(), type);
        });
    }

    static final class HeldExpiryScheduler {
        private final Object lock = new Object();
        private final java.util.concurrent.ScheduledExecutorService scheduler;
        private final java.util.function.IntSupplier pendingCount;
        private final Runnable onExpire;
        private final long intervalMs;
        private java.util.concurrent.ScheduledFuture<?> task;
        private boolean stopped;
        private long generation;

        HeldExpiryScheduler(java.util.concurrent.ScheduledExecutorService scheduler,
                java.util.function.IntSupplier pendingCount, Runnable onExpire, long intervalMs) {
            this.scheduler = scheduler;
            this.pendingCount = pendingCount;
            this.onExpire = onExpire;
            this.intervalMs = intervalMs;
        }

        void sync() {
            synchronized (lock) {
                if (stopped || pendingCount.getAsInt() <= 0) {
                    cancelLocked();
                    return;
                }
                if (task != null && !task.isDone()) return;
                scheduleLocked();
            }
        }

        void stop() {
            synchronized (lock) {
                stopped = true;
                cancelLocked();
            }
        }

        void resume() {
            synchronized (lock) {
                stopped = false;
                if (pendingCount.getAsInt() > 0 && (task == null || task.isDone())) {
                    scheduleLocked();
                }
            }
        }

        boolean isScheduled() {
            synchronized (lock) {
                return task != null && !task.isDone();
            }
        }

        private void run(long scheduledGen) {
            synchronized (lock) {
                if (stopped || scheduledGen != generation) return;
                task = null;
            }
            try {
                onExpire.run();
            } finally {
                sync();
            }
        }

        private void scheduleLocked() {
            long scheduledGen = ++generation;
            try {
                task = scheduler.schedule(() -> run(scheduledGen), intervalMs, TimeUnit.MILLISECONDS);
            } catch (java.util.concurrent.RejectedExecutionException ignored) {
                task = null;
            }
        }

        private void cancelLocked() {
            generation++;
            if (task != null) {
                task.cancel(false);
                task = null;
            }
        }
    }

    static final class NoticeState {
        private boolean bondRepairOffered;
        private boolean bondRepairShown;
        private boolean locationShown;
        private boolean channelCreated;
        private String title = "";

        synchronized void setBondRepairOffered(boolean offered) {
            bondRepairOffered = offered;
        }

        synchronized String currentTitle(String fallback) {
            return title == null || title.isBlank() ? fallback : title;
        }

        synchronized String invalidateTitleForTaskRemoved(String fallback) {
            String current = title == null || title.isBlank() ? fallback : title;
            title = null;
            return current;
        }

        synchronized void update(String nextTitle, Runnable createChannel,
                java.util.function.Consumer<Boolean> postNotice) {
            update(nextTitle, locationShown, createChannel, postNotice);
        }

        synchronized void update(String nextTitle, boolean includeLocation, Runnable createChannel,
                java.util.function.Consumer<Boolean> postNotice) {
            // One shot: the action rides only on the notice that statusCopy just produced.
            boolean offered = bondRepairOffered;
            bondRepairOffered = false;
            if (nextTitle.equals(title) && offered == bondRepairShown && includeLocation == locationShown) return;
            if (!channelCreated) {
                createChannel.run();
                channelCreated = true;
            }
            postNotice.accept(offered);
            title = nextTitle;
            bondRepairShown = offered;
            locationShown = includeLocation;
        }
    }

    private static void noteIconPackage(nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.Command command) {
        BandLiveService live = instance;
        if (live == null || command.getType() != 7 || command.getSubtype() != 0
                || !command.hasNotification() || !command.getNotification().hasNotification2()
                || !command.getNotification().getNotification2().hasNotification3()) return;
        String pkg = command.getNotification().getNotification2().getNotification3().getPackage();
        if (pkg == null || pkg.isBlank() || "phone".equals(pkg)) return;
        synchronized (live.iconPackages) {
            live.iconPackages.remove(pkg);
            live.iconPackages.addLast(pkg);
            while (live.iconPackages.size() > 32) live.iconPackages.removeFirst();
        }
    }

    private void offerIcon(String queried) {
        String pkg = resolveIconPackage(queried);
        if (!io.github.miam1ku.mibandoplusbridge.notify.NotificationIcons.available(this, pkg)) {
            io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this, "ICON_SKIP pkg=" + pkg);
            return;
        }
        iconPackage = pkg;
        sendSessionCommand(io.github.miam1ku.mibandoplusbridge.protocol.BandNotificationCommand.iconQueryReply(pkg));
        io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this, "ICON_QUERY pkg=" + pkg);
    }

    private String resolveIconPackage(String queried) {
        if (queried == null || queried.isBlank()) return "";
        synchronized (iconPackages) {
            for (String full : iconPackages) if (full.startsWith(queried)) return full;
        }
        return queried;
    }

    private void uploadIcon(SppDiagnosticClient active,
            nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.NotificationIconRequest request) {
        if (request.getStatus() != 0) return;
        String pkg = iconPackage;
        int size = request.getSize();
        int format = request.getPixelFormat();
        if (pkg == null || pkg.isBlank() || !iconUploadBusy.compareAndSet(false, true)) {
            io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this, "ICON_BUSY");
            return;
        }
        coordinator.execute(() -> {
            try {
                int[] pixels = io.github.miam1ku.mibandoplusbridge.notify.NotificationIcons.argb(this, pkg, size);
                byte[] encoded = io.github.miam1ku.mibandoplusbridge.protocol.NotificationIconPixels
                        .encode(pixels, size, size, format);
                var queue = commands;
                if (queue == null || client != active) {
                    iconUploadBusy.set(false);
                    return;
                }
                queue.request(io.github.miam1ku.mibandoplusbridge.protocol.NotificationIconUpload.request(encoded),
                        22, 0).whenComplete((ack, error) -> deliverIcon(active, encoded, ack, error));
            } catch (RuntimeException failure) {
                iconUploadBusy.set(false);
                io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this,
                        "ICON_ENCODE " + failure.getClass().getSimpleName());
            }
        });
    }

    private void deliverIcon(SppDiagnosticClient active, byte[] encoded,
            nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.Command ack, Throwable error) {
        try {
            if (error != null || client != active) {
                iconUploadBusy.set(false);
                io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this, "ICON_UPLOAD_FAILED");
                return;
            }
            int chunk = io.github.miam1ku.mibandoplusbridge.protocol.NotificationIconUpload
                    .acceptedChunk(ack, active.notificationPayloadLimit());
            var parts = io.github.miam1ku.mibandoplusbridge.protocol.NotificationIconUpload
                    .chunks(io.github.miam1ku.mibandoplusbridge.protocol.NotificationIconUpload.envelope(encoded), chunk);
            sendIconPart(active, parts, 0);
        } catch (RuntimeException failure) {
            iconUploadBusy.set(false);
            io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this, "ICON_UPLOAD_FAILED");
        }
    }

    private void sendIconPart(SppDiagnosticClient active, java.util.List<byte[]> parts, int index) {
        if (client != active) {
            iconUploadBusy.set(false);
            return;
        }
        if (index >= parts.size()) {
            iconUploadBusy.set(false);
            io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this, "ICON_UPLOAD parts=" + parts.size());
            return;
        }
        active.sendDataChunk(parts.get(index)).whenComplete((ignored, error) -> {
            if (error != null) {
                iconUploadBusy.set(false);
                io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(this, "ICON_UPLOAD_FAILED part=" + index);
                return;
            }
            sendIconPart(active, parts, index + 1);
        });
    }

    private static boolean isKnownCommandType(int type) {
        return switch (type) {
            case 1, 2, 4, 7, 8, 10, 12, 14, 17, 18, 20, 21, 22 -> true;
            default -> false;
        };
    }

    @Override public void onDestroy() {
        if (instance == this) instance = null;
        pendingManualSyncAtMs = 0;
        manualSyncRequested.set(false);
        manualSyncRequestedAtMs = 0;
        clearTransientCollectionStatus();
        unbindHealthHost();
        if (receiverRegistered) {
            unregisterReceiver(bluetoothEvents);
            receiverRegistered = false;
        }
        if (dndReceiverRegistered) {
            unregisterReceiver(dndEvents);
            dndReceiverRegistered = false;
        }
        if (officialReceiverRegistered) {
            unregisterReceiver(officialPackageEvents);
            officialReceiverRegistered = false;
        }
        try { getContentResolver().unregisterContentObserver(zenMode); } catch (RuntimeException ignored) { }
        requestStop();
        heldExpiry.stop();
        cancelCoalescedNotifications(new IllegalStateException("NOTIFICATION_SESSION_UNAVAILABLE"));
        calls.close();
        weatherSync.close();
        if (voiceBridge != null) voiceBridge.onDisconnect();
        if (workoutGps != null) workoutGps.close();
        healthReplay.close();
        coordinator.execute(() -> {
            if (historySync != null) {
                historySync.close();
                historySync = null;
            }
        });
        coordinator.shutdown();
        worker.shutdownNow();
        super.onDestroy();
        destroyed.countDown();
    }
}
