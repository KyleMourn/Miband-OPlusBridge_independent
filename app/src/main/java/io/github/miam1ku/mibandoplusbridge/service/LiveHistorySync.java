// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.service;

import io.github.miam1ku.mibandoplusbridge.protocol.LiveCommandQueue;
import com.google.protobuf.ByteString;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Set;
import java.util.concurrent.ScheduledExecutorService;
import java.util.function.Consumer;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto;

/** One list/download round at a time; only durably saved and acknowledged files advance a batch. */
final class LiveHistorySync {
    private final LiveCommandQueue commands;
    private final ScheduledExecutorService worker;
    private final Runnable started;
    private final Runnable completed;
    private final Consumer<String> failed;
    private final java.util.function.BooleanSupplier capacity;
    private final java.util.function.BooleanSupplier sessionCurrent;
    private final ArrayDeque<byte[]> remaining = new ArrayDeque<>();
    private final Set<String> pending = new HashSet<>();
    /** File ids already stored this session. The band keeps listing them; the next pass skips the download. */
    private final Set<String> stored = new HashSet<>();
    private boolean closed;
    private boolean busy;
    private boolean includeHistory;
    private boolean historical;
    private boolean listing;
    private long generation;
    private long batchId;
    private boolean batchAcknowledged;
    private java.util.concurrent.ScheduledFuture<?> batchDeadline;
    private java.util.concurrent.ScheduledFuture<?> roundRetry;
    private static final int MAX_STORAGE_RETRIES = 3;
    private final long storageRetryDelayMs;
    private int storageRetries;
    private boolean downloadTimeoutRetried;
    private Consumer<String> diagnostic = ignored -> {};

    LiveHistorySync(LiveCommandQueue commands, ScheduledExecutorService worker, Runnable completed, Consumer<String> failed,
            java.util.function.BooleanSupplier capacity) {
        this(commands, worker, () -> {}, completed, failed, capacity, 5_000);
    }

    LiveHistorySync(LiveCommandQueue commands, ScheduledExecutorService worker, Runnable started, Runnable completed,
            Consumer<String> failed, java.util.function.BooleanSupplier capacity) {
        this(commands, worker, started, completed, failed, capacity, 5_000);
    }

    LiveHistorySync(LiveCommandQueue commands, ScheduledExecutorService worker, Runnable completed, Consumer<String> failed,
            java.util.function.BooleanSupplier capacity, long storageRetryDelayMs) {
        this(commands, worker, () -> {}, completed, failed, capacity, storageRetryDelayMs);
    }

    LiveHistorySync(LiveCommandQueue commands, ScheduledExecutorService worker, Runnable started, Runnable completed,
            Consumer<String> failed, java.util.function.BooleanSupplier capacity, long storageRetryDelayMs) {
        this(commands, worker, started, completed, failed, capacity, storageRetryDelayMs, () -> true);
    }

    LiveHistorySync(LiveCommandQueue commands, ScheduledExecutorService worker, Runnable started, Runnable completed,
            Consumer<String> failed, java.util.function.BooleanSupplier capacity, long storageRetryDelayMs,
            java.util.function.BooleanSupplier sessionCurrent) {
        this.started = started;
        this.commands = commands;
        this.worker = worker;
        this.completed = completed;
        this.failed = failed;
        this.capacity = capacity;
        this.storageRetryDelayMs = storageRetryDelayMs;
        this.sessionCurrent = sessionCurrent;
    }

    void setDiagnostic(Consumer<String> diagnostic) { this.diagnostic = diagnostic; }

    private void log(String message) {
        try { diagnostic.accept(message); }
        catch (RuntimeException unavailable) { /* A diagnostic must not stall a transfer. */ }
    }

    // Phone-initiated, matching the official app: 8/1 lists today, then 8/2 lists older days.
    // The band's own step total arrives separately as an unsolicited 8/47 after 8/45.
    void request(boolean history) {
        if (closed) return;
        if (busy) {
            includeHistory |= history;
            return;
        }
        boolean retryHistory = roundRetry != null && includeHistory;
        cancelRoundRetry();
        storageRetries = 0;
        downloadTimeoutRetried = false;
        startRound(history || retryHistory);
    }

    private void startRound(boolean history) {
        if (closed || !sessionCurrent.getAsBoolean()) return;
        includeHistory |= history;
        if (busy) return;
        busy = true;
        historical = false;
        long round = ++generation;
        try { started.run(); }
        catch (RuntimeException unavailable) { log("HISTORY_SYNC start_notice_failed"); }
        if (!closed && round == generation && sessionCurrent.getAsBoolean()) list(1, round);
    }

    private void list(int subtype, long round) {
        listing = true;
        XiaomiProto.Command.Builder command = XiaomiProto.Command.newBuilder().setType(8).setSubtype(subtype);
        if (subtype == 1) command.setHealth(XiaomiProto.Health.newBuilder().setActivitySyncRequestToday(
                XiaomiProto.ActivitySyncRequestToday.newBuilder().setUnknown1(0)));
        commands.request(command.build(), 8, subtype).whenCompleteAsync((response, error) -> {
            if (!busy || round != generation || !sessionCurrent.getAsBoolean()) return;
            listing = false;
            if (error != null) { fail("HEALTH_LIST_FAILED"); return; }
            byte[] ids = response.hasHealth() && response.getHealth().hasActivityRequestFileIds()
                    ? response.getHealth().getActivityRequestFileIds().toByteArray() : new byte[0];
            if (ids.length % 7 != 0) { fail("HEALTH_FILE_LIST_INVALID"); return; }
            Set<String> unique = new HashSet<>();
            for (int offset = 0; offset < ids.length; offset += 7) {
                byte[] id = java.util.Arrays.copyOfRange(ids, offset, offset + 7);
                String hex = HexFormat.of().formatHex(id);
                if (stored.contains(hex) || !unique.add(hex)) continue;
                remaining.addLast(id);
            }
            log("HISTORY_SYNC list subtype=" + subtype + " listed=" + (ids.length / 7)
                    + " needed=" + remaining.size());
            nextBatch(round);
        }, worker);
    }

    private void nextBatch(long round) {
        if (!currentRound(round) || listing || !pending.isEmpty()) return;
        if (remaining.isEmpty()) {
            if (!historical && includeHistory) {
                historical = true;
                includeHistory = false;
                list(2, round);
            } else {
                busy = false;
                includeHistory = false;
                try { completed.run(); }
                catch (RuntimeException unavailable) { log("HISTORY_SYNC completion_notice_failed"); }
            }
            return;
        }
        try {
            if (!capacity.getAsBoolean()) return;
        } catch (RuntimeException unavailable) {
            if (currentRound(round)) fail("HEALTH_STORAGE_UNAVAILABLE");
            return;
        }
        if (!currentRound(round)) return;
        int count = Math.min(4, remaining.size());
        byte[] ids = new byte[count * 7];
        for (int i = 0; i < count; i++) {
            byte[] id = remaining.removeFirst();
            System.arraycopy(id, 0, ids, i * 7, 7);
            pending.add(HexFormat.of().formatHex(id));
        }
        long batch = ++batchId;
        batchAcknowledged = false;
        log("HISTORY_SYNC download requested=" + count);
        if (!currentRound(round) || batch != batchId || pending.isEmpty()) return;
        commands.send(XiaomiProto.Command.newBuilder().setType(8).setSubtype(3)
                .setHealth(XiaomiProto.Health.newBuilder().setActivityRequestFileIds(ByteString.copyFrom(ids))).build())
                .whenCompleteAsync((ignored, error) -> {
                    if (!sessionCurrent.getAsBoolean() || !busy || round != generation
                            || batch != batchId || pending.isEmpty()) return;
                    if (error != null) {
                        fail("HEALTH_DOWNLOAD_REQUEST_FAILED");
                        return;
                    }
                    batchAcknowledged = true;
                    log("HISTORY_SYNC download ack pending=" + pending.size());
                    progress();
                }, worker);
    }

    private boolean currentRound(long round) {
        return !closed && busy && round == generation && sessionCurrent.getAsBoolean();
    }

    void saved(byte[] fileId) {
        if (closed || !sessionCurrent.getAsBoolean() || fileId == null || fileId.length != 7) return;
        String hex = HexFormat.of().formatHex(fileId);
        // The transport calls this only after durable archival and the 8/5 confirmation ACK.
        // Keep late confirmations even after a failed round with no automatic retry.
        stored.add(hex);
        if (!busy) return;
        if (pending.remove(hex)) {
            if (pending.isEmpty()) {
                cancelDeadline();
                nextBatch(generation);
            } else progress();
        } else if (busy && remaining.removeIf(id -> java.util.Arrays.equals(id, fileId))) {
            nextBatch(generation);
        }
    }

    void resume() { nextBatch(generation); }

    void rejected(String reason) {
        // Transport callbacks can outlive a download batch. A list-only round has
        // no requested file whose storage or confirmation could have failed.
        if (busy && !pending.isEmpty()) fail(reason);
    }

    void onCommand(XiaomiProto.Command command) {
        if (command.getType() == 8 && command.hasStatus() && command.getStatus() != 0
                && (command.getSubtype() == 3 || command.getSubtype() == 4)) rejected("HEALTH_DOWNLOAD_REJECTED");
    }

    void progress() {
        if (!busy || !batchAcknowledged || pending.isEmpty()) return;
        cancelDeadline();
        long round = generation;
        long batch = batchId;
        batchDeadline = worker.schedule(() -> {
            if (sessionCurrent.getAsBoolean() && busy && round == generation
                    && batch == batchId && !pending.isEmpty()) {
                log("HISTORY_SYNC download timeout pending=" + pending.size());
                fail("HEALTH_DOWNLOAD_TIMEOUT");
            }
        }, commands.timeoutMillis(), java.util.concurrent.TimeUnit.MILLISECONDS);
    }

    private void cancelDeadline() {
        if (batchDeadline != null) {
            batchDeadline.cancel(false);
            batchDeadline = null;
        }
    }

    private void cancelRoundRetry() {
        if (roundRetry != null) {
            roundRetry.cancel(false);
            roundRetry = null;
        }
    }

    void close() {
        closed = true;
        cancelRoundRetry();
        cancelDeadline();
        generation++;
        busy = false;
        listing = false;
        includeHistory = false;
        remaining.clear();
        pending.clear();
        stored.clear();
    }

    private void fail(String reason) {
        if (!sessionCurrent.getAsBoolean()) return;
        boolean retryHistory = historical || includeHistory;
        cancelDeadline();
        cancelRoundRetry();
        long round = ++generation;
        busy = false;
        listing = false;
        includeHistory = false;
        remaining.clear();
        pending.clear();
        // A durable archive failure leaves its file unconfirmed on the band. Re-listing retries
        // that file and preserves older dates as well as today's data after a transient DB lock.
        if (("HISTORY_STORAGE_FAILED".equals(reason) || "HEALTH_STORAGE_UNAVAILABLE".equals(reason))
                && storageRetries < MAX_STORAGE_RETRIES) {
            scheduleRetry(round, retryHistory, storageRetryDelayMs << storageRetries++);
        } else if ("HEALTH_DOWNLOAD_TIMEOUT".equals(reason) && !downloadTimeoutRetried) {
            // Re-list once instead of replaying an old batch. Already archived IDs stay skipped.
            downloadTimeoutRetried = true;
            scheduleRetry(round, retryHistory, storageRetryDelayMs);
        }
        try { failed.accept(reason); }
        catch (RuntimeException unavailable) { log("HISTORY_SYNC failure_notice_failed"); }
    }

    private void scheduleRetry(long round, boolean retryHistory, long delay) {
        includeHistory = retryHistory;
        log("HISTORY_SYNC retry delayMs=" + delay + " includesHistory=" + retryHistory);
        roundRetry = worker.schedule(() -> {
            roundRetry = null;
            if (round == generation) startRound(retryHistory);
        }, delay, java.util.concurrent.TimeUnit.MILLISECONDS);
    }
}
