// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.service;

import com.google.protobuf.ByteString;
import io.github.miam1ku.mibandoplusbridge.protocol.LiveCommandQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto;
import org.junit.Test;
import static org.junit.Assert.*;

public final class LiveHistorySyncTest {
    @Test public void acknowledgedButMissingFileTimesOutAndNextSyncRecovers() throws Exception {
        exerciseRecovery(false);
    }

    @Test public void rejectedDownloadDoesNotStrandFutureSync() throws Exception {
        exerciseRecovery(true);
    }

    @Test public void closedHistoryCannotRestartWhileQueueIsStillCurrent() throws Exception {
        var worker = Executors.newSingleThreadScheduledExecutor();
        var starts = new AtomicInteger();
        var sends = new AtomicInteger();
        try (var queue = new LiveCommandQueue(0, 5_000, (sequence, command) -> sends.incrementAndGet())) {
            var history = new LiveHistorySync(queue, worker, starts::incrementAndGet,
                    () -> fail("closed history completed"), reason -> fail(reason),
                    () -> true, 10, () -> true);
            worker.submit(() -> {
                history.close();
                history.saved(new byte[] {1, 0, 0, 0, 0, 4, 0});
                history.request(true);
                history.resume();
            }).get(5, TimeUnit.SECONDS);
            assertEquals(0, starts.get());
            assertEquals(0, sends.get());
        } finally {
            worker.shutdownNow();
        }
    }

    @Test public void startNoticeAndDiagnosticFailuresDoNotPreventCompletion() throws Exception {
        var worker = Executors.newSingleThreadScheduledExecutor();
        var queueRef = new AtomicReference<LiveCommandQueue>();
        var requests = new LinkedBlockingQueue<Integer>();
        var outcomes = new LinkedBlockingQueue<String>();
        try (var queue = new LiveCommandQueue(0, 5_000, (sequence, command) -> {
            requests.add(command.getSubtype());
            queueRef.get().onAck(sequence);
            queueRef.get().onCommand(XiaomiProto.Command.newBuilder().setType(8)
                    .setSubtype(command.getSubtype()).setStatus(0).setHealth(XiaomiProto.Health.newBuilder()
                            .setActivityRequestFileIds(ByteString.EMPTY)).build());
        })) {
            queueRef.set(queue);
            var history = new LiveHistorySync(queue, worker,
                    () -> { throw new IllegalStateException("notice unavailable"); },
                    () -> outcomes.add("complete"), outcomes::add, () -> true);
            history.setDiagnostic(message -> { throw new IllegalStateException("logging unavailable"); });
            worker.execute(() -> history.request(true));
            assertEquals("complete", outcomes.poll(5, TimeUnit.SECONDS));
            worker.execute(() -> history.request(false));
            assertEquals("complete", outcomes.poll(5, TimeUnit.SECONDS));
            assertEquals(java.util.List.of(1, 2, 1), new java.util.ArrayList<>(requests));
        } finally {
            worker.shutdownNow();
        }
    }

    @Test public void terminalNoticeFailuresAreDiagnosedAndDoNotPreventLaterCompletion() throws Exception {
        var worker = Executors.newSingleThreadScheduledExecutor();
        var queueRef = new AtomicReference<LiveCommandQueue>();
        var attempts = new AtomicInteger();
        var completions = new AtomicInteger();
        var events = new LinkedBlockingQueue<String>();
        try (var queue = new LiveCommandQueue(0, 5_000, (sequence, command) -> {
            var response = XiaomiProto.Command.newBuilder().setType(8).setSubtype(command.getSubtype());
            if (attempts.getAndIncrement() == 0) response.setStatus(1);
            else response.setStatus(0).setHealth(XiaomiProto.Health.newBuilder()
                    .setActivityRequestFileIds(ByteString.EMPTY));
            queueRef.get().onAck(sequence);
            queueRef.get().onCommand(response.build());
        })) {
            queueRef.set(queue);
            var history = new LiveHistorySync(queue, worker, () -> {
                if (completions.getAndIncrement() == 0) throw new IllegalStateException("completion unavailable");
                events.add("complete");
            }, reason -> { throw new IllegalStateException("failure notice unavailable"); }, () -> true);
            history.setDiagnostic(event -> { if (event.endsWith("notice_failed")) events.add(event); });
            worker.execute(() -> history.request(false));
            assertEquals("HISTORY_SYNC failure_notice_failed", events.poll(5, TimeUnit.SECONDS));
            worker.execute(() -> history.request(false));
            assertEquals("HISTORY_SYNC completion_notice_failed", events.poll(5, TimeUnit.SECONDS));
            worker.execute(() -> history.request(false));
            assertEquals("complete", events.poll(5, TimeUnit.SECONDS));
            assertEquals(3, attempts.get());
        } finally {
            worker.shutdownNow();
        }
    }

    @Test public void closingAfterDownloadPreparationDoesNotSendBatch() throws Exception {
        var worker = Executors.newSingleThreadScheduledExecutor();
        var queueRef = new AtomicReference<LiveCommandQueue>();
        var sent = new LinkedBlockingQueue<Integer>();
        var closed = new java.util.concurrent.CountDownLatch(1);
        try (var queue = new LiveCommandQueue(0, 5_000, (sequence, command) -> {
            sent.add(command.getSubtype());
            if (command.getSubtype() != 1) return;
            queueRef.get().onAck(sequence);
            queueRef.get().onCommand(XiaomiProto.Command.newBuilder().setType(8).setSubtype(1)
                    .setHealth(XiaomiProto.Health.newBuilder().setActivityRequestFileIds(
                            ByteString.copyFrom(new byte[] {1, 0, 0, 0, 0, 4, 0}))).build());
        })) {
            queueRef.set(queue);
            var history = new LiveHistorySync(queue, worker, () -> fail("closed history completed"),
                    reason -> fail(reason), () -> true);
            history.setDiagnostic(event -> {
                if (event.startsWith("HISTORY_SYNC download requested=")) {
                    history.close();
                    closed.countDown();
                }
            });
            worker.execute(() -> history.request(false));
            assertTrue(closed.await(5, TimeUnit.SECONDS));
            worker.submit(() -> {}).get(5, TimeUnit.SECONDS);
            assertEquals(Integer.valueOf(1), sent.poll());
            assertNull(sent.poll(300, TimeUnit.MILLISECONDS));
        } finally {
            worker.shutdownNow();
        }
    }

    @Test public void lateTodayListAfterSessionLossCannotPublishCompletion() throws Exception {
        var worker = Executors.newSingleThreadScheduledExecutor();
        var sequences = new LinkedBlockingQueue<Integer>();
        var outcomes = new LinkedBlockingQueue<String>();
        var current = new java.util.concurrent.atomic.AtomicBoolean(true);
        try (var queue = new LiveCommandQueue(0, 5_000, (sequence, command) -> sequences.add(sequence))) {
            var history = new LiveHistorySync(queue, worker, () -> {}, () -> outcomes.add("complete"),
                    outcomes::add, () -> true, 5_000, current::get);
            worker.submit(() -> history.request(false)).get(5, TimeUnit.SECONDS);
            Integer sequence = sequences.poll(5, TimeUnit.SECONDS);
            assertNotNull(sequence);

            // Ownership of the live queue was lost, but coordinator cleanup has not run yet.
            current.set(false);
            queue.onAck(sequence);
            queue.onCommand(XiaomiProto.Command.newBuilder().setType(8).setSubtype(1).setStatus(0)
                    .setHealth(XiaomiProto.Health.newBuilder().setActivityRequestFileIds(ByteString.EMPTY)).build());
            worker.submit(() -> {}).get(5, TimeUnit.SECONDS);
            assertNull(outcomes.poll());
            worker.submit(history::close).get(5, TimeUnit.SECONDS);
        } finally {
            worker.shutdownNow();
        }
    }

    @Test public void rejectedTodayListIsNotACompletedSyncAndNextTodayOnlyPassRecovers() throws Exception {
        var worker = Executors.newSingleThreadScheduledExecutor();
        var queueRef = new AtomicReference<LiveCommandQueue>();
        var requests = new LinkedBlockingQueue<Integer>();
        var outcomes = new LinkedBlockingQueue<String>();
        var attempts = new AtomicInteger();
        try (var queue = new LiveCommandQueue(0, 5_000, (sequence, command) -> {
            requests.add(command.getSubtype());
            var response = XiaomiProto.Command.newBuilder().setType(8).setSubtype(command.getSubtype());
            if (attempts.getAndIncrement() == 0) response.setStatus(1);
            else response.setStatus(0).setHealth(XiaomiProto.Health.newBuilder()
                    .setActivityRequestFileIds(ByteString.EMPTY));
            queueRef.get().onAck(sequence);
            queueRef.get().onCommand(response.build());
        })) {
            queueRef.set(queue);
            var history = new LiveHistorySync(queue, worker, () -> outcomes.add("complete"),
                    outcomes::add, () -> true);
            worker.execute(() -> history.request(false));
            assertEquals("HEALTH_LIST_FAILED", outcomes.poll(5, TimeUnit.SECONDS));
            worker.execute(() -> history.request(false));
            assertEquals("complete", outcomes.poll(5, TimeUnit.SECONDS));
            assertEquals(java.util.List.of(1, 1), new java.util.ArrayList<>(requests));
            assertNull(outcomes.poll());
        } finally {
            worker.shutdownNow();
        }
    }

    @Test public void lateDownloadRejectionDoesNotAbortTodayList() throws Exception {
        var worker = Executors.newSingleThreadScheduledExecutor();
        var sequences = new LinkedBlockingQueue<Integer>();
        var outcomes = new LinkedBlockingQueue<String>();
        try (var queue = new LiveCommandQueue(0, 5_000, (sequence, command) -> sequences.add(sequence))) {
            var history = new LiveHistorySync(queue, worker, () -> outcomes.add("complete"),
                    outcomes::add, () -> true);
            worker.submit(() -> history.request(false)).get(5, TimeUnit.SECONDS);
            Integer sequence = sequences.poll(5, TimeUnit.SECONDS);
            assertNotNull(sequence);
            worker.submit(() -> history.onCommand(XiaomiProto.Command.newBuilder()
                    .setType(8).setSubtype(4).setStatus(1).build())).get(5, TimeUnit.SECONDS);
            worker.submit(() -> {
                history.rejected("HISTORY_FILE_REJECTED");
                history.rejected("HISTORY_CONFIRMATION_PENDING");
                history.rejected("HISTORY_STORAGE_FAILED");
            }).get(5, TimeUnit.SECONDS);
            assertNull(outcomes.poll());
            queue.onAck(sequence);
            queue.onCommand(XiaomiProto.Command.newBuilder().setType(8).setSubtype(1).setStatus(0)
                    .setHealth(XiaomiProto.Health.newBuilder().setActivityRequestFileIds(ByteString.EMPTY)).build());
            assertEquals("complete", outcomes.poll(5, TimeUnit.SECONDS));
            assertNull(outcomes.poll());
        } finally {
            worker.shutdownNow();
        }
    }

    private void exerciseRecovery(boolean rejection) throws Exception {
        var worker = Executors.newSingleThreadScheduledExecutor();
        var queueRef = new AtomicReference<LiveCommandQueue>();
        var historyRef = new AtomicReference<LiveHistorySync>();
        var requests = new AtomicInteger();
        BlockingQueue<String> outcomes = new LinkedBlockingQueue<>();
        try (var queue = new LiveCommandQueue(0, rejection ? 10_000 : 300, (sequence, command) -> {
            var current = queueRef.get();
            if (command.getSubtype() == 1) {
                byte[] ids = requests.getAndIncrement() == 0 ? new byte[]{1, 0, 0, 0, 0, 4, 0} : new byte[0];
                current.onCommand(XiaomiProto.Command.newBuilder().setType(8).setSubtype(1)
                        .setHealth(XiaomiProto.Health.newBuilder().setActivityRequestFileIds(ByteString.copyFrom(ids))).build());
            } else if (rejection && command.getSubtype() == 3) {
                worker.execute(() -> historyRef.get().onCommand(
                        XiaomiProto.Command.newBuilder().setType(8).setSubtype(3).setStatus(1).build()));
            }
            current.onAck(sequence);
        })) {
            queueRef.set(queue);
            var history = new LiveHistorySync(queue, worker, () -> outcomes.add("complete"), outcomes::add, () -> true);
            historyRef.set(history);
            worker.execute(() -> history.request(false));
            String failure = outcomes.poll(5, TimeUnit.SECONDS);
            assertNotNull("A missing or rejected file must release the sync round", failure);
            assertNotEquals("complete", failure);
            worker.execute(() -> history.request(false));
            assertEquals("complete", outcomes.poll(5, TimeUnit.SECONDS));
            assertEquals(2, requests.get());
        } finally {
            worker.shutdownNow();
        }
    }

    @Test public void anAlreadyStoredFileIsNotDownloadedAgain() throws Exception {
        var worker = Executors.newSingleThreadScheduledExecutor();
        var queueRef = new AtomicReference<LiveCommandQueue>();
        var historyRef = new AtomicReference<LiveHistorySync>();
        var downloads = new AtomicInteger();
        byte[] id = new byte[] {1, 0, 0, 0, 0, 4, 0};
        BlockingQueue<String> outcomes = new LinkedBlockingQueue<>();
        try (var queue = new LiveCommandQueue(0, 5_000, (sequence, command) -> {
            var current = queueRef.get();
            if (command.getSubtype() == 1) {
                current.onCommand(XiaomiProto.Command.newBuilder().setType(8).setSubtype(1)
                        .setHealth(XiaomiProto.Health.newBuilder()
                                .setActivityRequestFileIds(ByteString.copyFrom(id))).build());
            } else if (command.getSubtype() == 3) {
                downloads.incrementAndGet();
                worker.execute(() -> historyRef.get().saved(id));
            }
            current.onAck(sequence);
        })) {
            queueRef.set(queue);
            var history = new LiveHistorySync(queue, worker, () -> outcomes.add("complete"), outcomes::add, () -> true);
            historyRef.set(history);
            worker.execute(() -> history.request(false));
            assertEquals("complete", outcomes.poll(5, TimeUnit.SECONDS));
            worker.execute(() -> history.request(false));
            assertEquals("complete", outcomes.poll(5, TimeUnit.SECONDS));
            assertEquals(1, downloads.get());
        } finally {
            worker.shutdownNow();
        }
    }
    @Test public void storageFailureReleasesTheRound() throws Exception {
        var worker = Executors.newSingleThreadScheduledExecutor();
        var queueRef = new AtomicReference<LiveCommandQueue>();
        var listed = new AtomicInteger();
        var opens = new AtomicInteger();
        BlockingQueue<String> outcomes = new LinkedBlockingQueue<>();
        try (var queue = new LiveCommandQueue(0, 5_000, (sequence, command) -> {
            var current = queueRef.get();
            if (command.getSubtype() == 1) {
                byte[] ids = listed.getAndIncrement() == 0 ? new byte[] {1, 0, 0, 0, 0, 4, 0} : new byte[0];
                current.onCommand(XiaomiProto.Command.newBuilder().setType(8).setSubtype(1)
                        .setHealth(XiaomiProto.Health.newBuilder()
                                .setActivityRequestFileIds(ByteString.copyFrom(ids))).build());
            }
            current.onAck(sequence);
        })) {
            queueRef.set(queue);
            var history = new LiveHistorySync(queue, worker, () -> outcomes.add("complete"), outcomes::add, () -> {
                if (opens.getAndIncrement() == 0) throw new IllegalStateException("HEALTH_STORAGE_UNAVAILABLE");
                return true;
            });
            worker.execute(() -> history.request(false));
            assertEquals("HEALTH_STORAGE_UNAVAILABLE", outcomes.poll(5, TimeUnit.SECONDS));
            worker.execute(() -> history.request(false));
            assertEquals("complete", outcomes.poll(5, TimeUnit.SECONDS));
        } finally {
            worker.shutdownNow();
        }
    }

    @Test public void archiveStorageFailureRetriesTodayAutomatically() throws Exception {
        exerciseStorageRetry(true, false);
    }

    @Test public void downloadTimeoutRelistsAndSkipsOnlyFilesAlreadySaved() throws Exception {
        exerciseDownloadTimeout(false);
    }

    @Test public void persistentDownloadTimeoutStopsAfterOneAutomaticRetry() throws Exception {
        exerciseDownloadTimeout(true);
    }

    @Test public void lateConfirmationBeforeRelistDoesNotDownloadTheSameFileAgain() throws Exception {
        var worker = Executors.newSingleThreadScheduledExecutor();
        var queueRef = new AtomicReference<LiveCommandQueue>();
        var historyRef = new AtomicReference<LiveHistorySync>();
        var downloads = new AtomicInteger();
        var lists = new AtomicInteger();
        var outcomes = new LinkedBlockingQueue<String>();
        byte[] id = {1, 0, 0, 0, 0, 4, 0};
        try (var queue = new LiveCommandQueue(0, 300, (sequence, command) -> {
            var current = queueRef.get();
            if (command.getSubtype() == 1) {
                lists.incrementAndGet();
                current.onCommand(XiaomiProto.Command.newBuilder().setType(8).setSubtype(1)
                        .setHealth(XiaomiProto.Health.newBuilder()
                                .setActivityRequestFileIds(ByteString.copyFrom(id))).build());
            } else if (command.getSubtype() == 3) downloads.incrementAndGet();
            current.onAck(sequence);
        })) {
            queueRef.set(queue);
            var history = new LiveHistorySync(queue, worker, () -> outcomes.add("complete"), reason -> {
                historyRef.get().saved(id);
                outcomes.add(reason);
            }, () -> true, 10);
            historyRef.set(history);
            worker.execute(() -> history.request(false));
            assertEquals("HEALTH_DOWNLOAD_TIMEOUT", outcomes.poll(5, TimeUnit.SECONDS));
            assertEquals("complete", outcomes.poll(5, TimeUnit.SECONDS));
            assertEquals(2, lists.get());
            assertEquals(1, downloads.get());
            worker.submit(history::close).get(5, TimeUnit.SECONDS);
        } finally {
            worker.shutdownNow();
        }
    }

    @Test public void lateConfirmationAfterTerminalFailureIsReusedOnNextRequest() throws Exception {
        var worker = Executors.newSingleThreadScheduledExecutor();
        var queueRef = new AtomicReference<LiveCommandQueue>();
        var downloads = new AtomicInteger();
        var outcomes = new LinkedBlockingQueue<String>();
        byte[] id = {1, 0, 0, 0, 0, 4, 0};
        try (var queue = new LiveCommandQueue(0, 300, (sequence, command) -> {
            if (command.getSubtype() == 3) {
                downloads.incrementAndGet();
                return;
            }
            var current = queueRef.get();
            current.onCommand(XiaomiProto.Command.newBuilder().setType(8).setSubtype(1)
                    .setHealth(XiaomiProto.Health.newBuilder().setActivityRequestFileIds(ByteString.copyFrom(id)))
                    .build());
            current.onAck(sequence);
        })) {
            queueRef.set(queue);
            var history = new LiveHistorySync(queue, worker, () -> outcomes.add("complete"), outcomes::add, () -> true);
            worker.execute(() -> history.request(false));
            assertEquals("HEALTH_DOWNLOAD_REQUEST_FAILED", outcomes.poll(5, TimeUnit.SECONDS));
            worker.execute(() -> {
                history.saved(id);
                history.request(false);
            });
            assertEquals("complete", outcomes.poll(5, TimeUnit.SECONDS));
            assertEquals(1, downloads.get());
        } finally {
            worker.shutdownNow();
        }
    }

    @Test public void unacknowledgedDownloadIsRequestFailureNotDataTimeout() throws Exception {
        var worker = Executors.newSingleThreadScheduledExecutor();
        var queueRef = new AtomicReference<LiveCommandQueue>();
        var events = new LinkedBlockingQueue<String>();
        try (var queue = new LiveCommandQueue(0, 200, (sequence, command) -> {
            if (command.getSubtype() != 1) return;
            queueRef.get().onCommand(XiaomiProto.Command.newBuilder().setType(8).setSubtype(1)
                    .setHealth(XiaomiProto.Health.newBuilder().setActivityRequestFileIds(
                            ByteString.copyFrom(new byte[] {1, 0, 0, 0, 0, 4, 0}))).build());
            queueRef.get().onAck(sequence);
        })) {
            queueRef.set(queue);
            var history = new LiveHistorySync(queue, worker, () -> events.add("complete"),
                    events::add, () -> true);
            history.setDiagnostic(events::add);
            worker.execute(() -> history.request(false));
            assertEquals("HISTORY_SYNC list subtype=1 listed=1 needed=1", events.poll(5, TimeUnit.SECONDS));
            assertEquals("HISTORY_SYNC download requested=1", events.poll(5, TimeUnit.SECONDS));
            assertEquals("HEALTH_DOWNLOAD_REQUEST_FAILED", events.poll(5, TimeUnit.SECONDS));
            assertNull(events.poll(100, TimeUnit.MILLISECONDS));
            worker.submit(history::close).get(5, TimeUnit.SECONDS);
        } finally {
            worker.shutdownNow();
        }
    }

    private void exerciseDownloadTimeout(boolean persistent) throws Exception {
        var worker = Executors.newSingleThreadScheduledExecutor();
        var queueRef = new AtomicReference<LiveCommandQueue>();
        var historyRef = new AtomicReference<LiveHistorySync>();
        var downloads = new LinkedBlockingQueue<ByteString>();
        var outcomes = new LinkedBlockingQueue<String>();
        byte[] first = {1, 0, 0, 0, 0, 4, 0};
        byte[] second = {2, 0, 0, 0, 0, 4, 0};
        var both = ByteString.copyFrom(first).concat(ByteString.copyFrom(second));
        try (var queue = new LiveCommandQueue(0, 500, (sequence, command) -> {
            var current = queueRef.get();
            if (command.getSubtype() == 1) {
                current.onCommand(XiaomiProto.Command.newBuilder().setType(8).setSubtype(1)
                        .setHealth(XiaomiProto.Health.newBuilder().setActivityRequestFileIds(both)).build());
            } else if (command.getSubtype() == 3) {
                var requested = command.getHealth().getActivityRequestFileIds();
                worker.execute(() -> {
                    if (requested.equals(both)) historyRef.get().saved(first);
                    else if (!persistent) historyRef.get().saved(second);
                });
                downloads.add(requested);
            }
            current.onAck(sequence);
        })) {
            queueRef.set(queue);
            var history = new LiveHistorySync(queue, worker, () -> outcomes.add("started"),
                    () -> outcomes.add("complete"), outcomes::add, () -> true, 10);
            historyRef.set(history);
            worker.execute(() -> history.request(false));
            assertEquals("started", outcomes.poll(5, TimeUnit.SECONDS));
            assertEquals(both, downloads.poll(5, TimeUnit.SECONDS));
            assertEquals("HEALTH_DOWNLOAD_TIMEOUT", outcomes.poll(5, TimeUnit.SECONDS));
            assertEquals("started", outcomes.poll(5, TimeUnit.SECONDS));
            assertEquals(ByteString.copyFrom(second), downloads.poll(5, TimeUnit.SECONDS));
            assertEquals(persistent ? "HEALTH_DOWNLOAD_TIMEOUT" : "complete", outcomes.poll(5, TimeUnit.SECONDS));
            assertNull(downloads.poll(100, TimeUnit.MILLISECONDS));
            assertNull(outcomes.poll());
            worker.submit(history::close).get(5, TimeUnit.SECONDS);
        } finally {
            worker.shutdownNow();
        }
    }

    @Test public void archiveStorageFailureRetriesOlderDatesAutomatically() throws Exception {
        exerciseStorageRetry(true, true);
    }

    @Test public void capacityStorageFailureRetriesTodayAutomatically() throws Exception {
        exerciseStorageRetry(false, false);
    }

    @Test public void capacityStorageFailurePreservesHistoryScope() throws Exception {
        exerciseStorageRetry(false, true);
    }

    private void exerciseStorageRetry(boolean archiveFailure, boolean historicalFile) throws Exception {
        var worker = Executors.newSingleThreadScheduledExecutor();
        var queueRef = new AtomicReference<LiveCommandQueue>();
        var historyRef = new AtomicReference<LiveHistorySync>();
        var downloads = new AtomicInteger();
        var opens = new AtomicInteger();
        var todayLists = new AtomicInteger();
        var historyLists = new AtomicInteger();
        var starts = new AtomicInteger();
        byte[] id = new byte[] {1, 0, 0, 0, 0, 4, 0};
        BlockingQueue<String> outcomes = new LinkedBlockingQueue<>();
        try (var queue = new LiveCommandQueue(0, 5_000, (sequence, command) -> {
            var current = queueRef.get();
            int subtype = command.getSubtype();
            if (subtype == 1 || subtype == 2) {
                if (subtype == 1) todayLists.incrementAndGet();
                else historyLists.incrementAndGet();
                byte[] ids = (subtype == 2) == historicalFile ? id : new byte[0];
                current.onCommand(XiaomiProto.Command.newBuilder().setType(8).setSubtype(subtype)
                        .setHealth(XiaomiProto.Health.newBuilder()
                                .setActivityRequestFileIds(ByteString.copyFrom(ids))).build());
            } else if (subtype == 3) {
                int download = downloads.incrementAndGet();
                worker.execute(() -> {
                    if (archiveFailure && download == 1) historyRef.get().rejected("HISTORY_STORAGE_FAILED");
                    else historyRef.get().saved(id);
                });
            }
            current.onAck(sequence);
        })) {
            queueRef.set(queue);
            var history = new LiveHistorySync(queue, worker, starts::incrementAndGet,
                    () -> outcomes.add("complete"), outcomes::add, () -> {
                if (!archiveFailure && opens.getAndIncrement() == 0) {
                    throw new IllegalStateException("HEALTH_STORAGE_UNAVAILABLE");
                }
                return true;
            }, 10);
            historyRef.set(history);
            worker.execute(() -> history.request(true));
            assertEquals(archiveFailure ? "HISTORY_STORAGE_FAILED" : "HEALTH_STORAGE_UNAVAILABLE",
                    outcomes.poll(5, TimeUnit.SECONDS));
            assertEquals("complete", outcomes.poll(5, TimeUnit.SECONDS));
            assertEquals(2, todayLists.get());
            assertEquals(2, starts.get());
            assertEquals(historicalFile ? 2 : 1, historyLists.get());
            assertEquals(archiveFailure ? 2 : 1, downloads.get());
            worker.submit(history::close).get(5, TimeUnit.SECONDS);
        } finally {
            worker.shutdownNow();
        }
    }

    @Test public void persistentStorageFailureHasBoundedRetries() throws Exception {
        exercisePendingRetry("exhaust");
    }

    @Test public void closingSessionCancelsStorageRetry() throws Exception {
        exercisePendingRetry("close");
    }

    @Test public void manualSyncReplacesPendingStorageRetry() throws Exception {
        exercisePendingRetry("manual");
    }

    private void exercisePendingRetry(String action) throws Exception {
        var worker = Executors.newSingleThreadScheduledExecutor();
        var queueRef = new AtomicReference<LiveCommandQueue>();
        var listed = new AtomicInteger();
        BlockingQueue<String> outcomes = new LinkedBlockingQueue<>();
        try (var queue = new LiveCommandQueue(0, 5_000, (sequence, command) -> {
            var current = queueRef.get();
            if (command.getSubtype() == 1) {
                int count = listed.incrementAndGet();
                byte[] ids = "manual".equals(action) && count > 1
                        ? new byte[0] : new byte[] {1, 0, 0, 0, 0, 4, 0};
                current.onCommand(XiaomiProto.Command.newBuilder().setType(8).setSubtype(1)
                        .setHealth(XiaomiProto.Health.newBuilder()
                                .setActivityRequestFileIds(ByteString.copyFrom(ids))).build());
            }
            current.onAck(sequence);
        })) {
            queueRef.set(queue);
            var history = new LiveHistorySync(queue, worker, () -> outcomes.add("complete"), outcomes::add,
                    () -> { throw new IllegalStateException("HEALTH_STORAGE_UNAVAILABLE"); },
                    "exhaust".equals(action) ? 10 : 100);
            worker.execute(() -> history.request(false));
            assertEquals("HEALTH_STORAGE_UNAVAILABLE", outcomes.poll(5, TimeUnit.SECONDS));
            if ("exhaust".equals(action)) {
                for (int i = 0; i < 3; i++) {
                    assertEquals("HEALTH_STORAGE_UNAVAILABLE", outcomes.poll(5, TimeUnit.SECONDS));
                }
            } else if ("close".equals(action)) {
                worker.submit(history::close).get(5, TimeUnit.SECONDS);
            } else {
                worker.execute(() -> history.request(false));
                assertEquals("complete", outcomes.poll(5, TimeUnit.SECONDS));
            }
            worker.schedule(() -> {}, 300, TimeUnit.MILLISECONDS).get(5, TimeUnit.SECONDS);
            assertEquals("exhaust".equals(action) ? 4 : "close".equals(action) ? 1 : 2, listed.get());
            assertNull(outcomes.poll());
            worker.submit(history::close).get(5, TimeUnit.SECONDS);
        } finally {
            worker.shutdownNow();
        }
    }

}
