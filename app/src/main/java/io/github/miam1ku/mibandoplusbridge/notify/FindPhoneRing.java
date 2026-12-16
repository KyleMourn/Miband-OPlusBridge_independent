// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.notify;

import java.util.function.Supplier;

/** Main-thread state for one bounded ring. Repeated starts never extend its deadline. */
final class FindPhoneRing {
    static final long MAX_RING_MS = 20_000;

    interface Deadline { void schedule(Runnable callback, long delayMs); }

    private final Deadline deadline;
    private Runnable stopPlaying;
    private Object owner;
    private long generation;

    FindPhoneRing(Deadline deadline) { this.deadline = deadline; }

    boolean start(Supplier<Runnable> player) {
        return start(null, player);
    }

    boolean start(Object source, Supplier<Runnable> player) {
        if (stopPlaying != null) return source == owner;
        var stop = player.get();
        if (stop == null) return false;
        stopPlaying = stop;
        owner = source;
        long captured = ++generation;
        deadline.schedule(() -> { if (captured == generation) stop(); }, MAX_RING_MS);
        return true;
    }

    void stop() {
        var stop = stopPlaying;
        stopPlaying = null;
        owner = null;
        generation++;
        if (stop != null) stop.run();
    }

    boolean stopSession(Object source) {
        if (source == null || source != owner) return false;
        stop();
        return true;
    }
}
