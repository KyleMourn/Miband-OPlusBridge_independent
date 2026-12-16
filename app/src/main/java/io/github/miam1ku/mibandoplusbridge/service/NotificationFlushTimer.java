// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.service;

import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/** Owns the single pending wake-up for the ordinary notification coalescer. */
final class NotificationFlushTimer {
    private final ScheduledExecutorService executor;
    private final LongSupplier deadline;
    private final LongSupplier clock;
    private final BooleanSupplier stopping;
    private final Runnable flush;
    private final Runnable rejected;
    private final AtomicLong generation = new AtomicLong();
    private ScheduledFuture<?> scheduled;

    NotificationFlushTimer(ScheduledExecutorService executor, LongSupplier deadline, LongSupplier clock,
            BooleanSupplier stopping, Runnable flush, Runnable rejected) {
        this.executor = executor;
        this.deadline = deadline;
        this.clock = clock;
        this.stopping = stopping;
        this.flush = flush;
        this.rejected = rejected;
    }

    void schedule() {
        long ticket = generation.incrementAndGet();
        // Offers can finish waiters under the queue lock. Sample outside the timer lock.
        long dueAt = deadline.getAsLong();
        synchronized (this) {
            if (ticket != generation.get()) return;
            clearLocked();
            if (dueAt == Long.MAX_VALUE || stopping.getAsBoolean()) return;
            try {
                scheduled = executor.schedule(() -> run(ticket), Math.max(1L, dueAt - clock.getAsLong()),
                        TimeUnit.MILLISECONDS);
                return;
            } catch (RejectedExecutionException stopped) {
                // Fail waiters after releasing the timer lock.
            }
        }
        rejected.run();
    }

    synchronized void cancel() {
        generation.incrementAndGet();
        clearLocked();
    }

    private void clearLocked() {
        if (scheduled == null) return;
        scheduled.cancel(false);
        scheduled = null;
    }

    private void run(long ticket) {
        synchronized (this) {
            if (ticket != generation.get()) return;
            scheduled = null;
        }
        flush.run();
    }
}
