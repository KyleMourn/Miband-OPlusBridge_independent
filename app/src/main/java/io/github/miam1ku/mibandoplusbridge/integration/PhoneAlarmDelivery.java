// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.integration;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.concurrent.CompletionStage;
import java.util.function.LongSupplier;

/** Serializes phone alarm delivery until transport ACK, scoped to one authenticated link. */
final class PhoneAlarmDelivery {
    private static final int MAX_ATTEMPTS = 2;
    private static final int MAX_RINGS = 8;
    private static final int MAX_RETIRED_NOTICES = 32;
    static final int FALLBACK_ALARM_ID = 0x3fffffff;

    interface Transport {
        CompletionStage<Void> send(long session, boolean hook, int op, int id, int alertTimeSec, String label);
    }

    interface Reply { void send(int op, int id); }

    private record Target(boolean hook, int id, int alertTimeSec, String label) {}
    private record NoticeKey(String clock, String key) {}
    private static final class Ring {
        final String clock;
        String key;
        Target fallback, hook, attempted;
        Reply reply;
        boolean noticeRemoved, replyUsed, alertDone, alertFailed, handoffFailed, fallbackTried, preferFallback;
        int stopOp, alertAttempts, clearAttempts;

        Ring(String clock) { this.clock = clock; }
        Target desired() { return hook == null || preferFallback ? fallback : hook; }
    }
    private record Transfer(long session, Ring ring, Target target, int op) {}

    private final LongSupplier liveSession;
    private final Transport transport;
    private final ArrayList<Ring> rings = new ArrayList<>();
    private final LinkedHashSet<NoticeKey> retiredNotices = new LinkedHashSet<>();
    private long epoch;
    private Transfer inFlight;

    PhoneAlarmDelivery(LongSupplier liveSession, Transport transport) {
        this.liveSession = liveSession;
        this.transport = transport;
    }

    private boolean current(long session) {
        long live = liveSession.getAsLong();
        if (epoch != live) {
            for (Ring ring : rings) retireNotice(ring);
            rings.clear();
            inFlight = null;
            epoch = live;
        }
        return session != 0 && session == live;
    }

    synchronized boolean ring(long session, String clock, boolean following, int id, int at,
            String label, Reply reply) {
        if (!current(session) || !following || id < 0) return false;
        Ring ring = hookRing(clock, id);
        if (ring != null && ring.stopOp == 0) {
            // Clock creates a fresh messenger for each report, even for a duplicate ring.
            if (!ring.replyUsed && reply != null) ring.reply = reply;
            return false;
        }
        ring = unpaired(clock, false);
        if (ring == null) ring = add(clock);
        if (ring == null) return false;
        ring.hook = new Target(true, id, at, label);
        ring.reply = reply;
        drain();
        return true;
    }

    synchronized boolean stop(long session, String clock, int op, int id) {
        if (!current(session) || (op != 1 && op != 2) || id < 0) return false;
        Ring ring = hookRing(clock, id);
        // A stop-only hook supplies no notification key; only a matched removal can end
        // a fallback-only alarm. Guessing that it owns a synthetic ID can clear another alarm.
        if (ring == null || ring.stopOp != 0) return false;
        end(ring, op);
        return true;
    }

    synchronized void notice(long session, String clock, boolean following, String key,
            boolean removed, int at, String title) {
        if (key == null || key.isBlank()) return;
        boolean connected = current(session);
        NoticeKey identity = new NoticeKey(clock, key);
        if (removed && retiredNotices.remove(identity)) return;
        if (!connected) {
            if (!removed) retireNotice(identity);
            return;
        }
        if (retiredNotices.contains(identity)) return;
        for (Ring ring : rings) {
            if (!clock.equals(ring.clock) || !key.equals(ring.key) || ring.noticeRemoved) continue;
            if (removed) {
                ring.noticeRemoved = true;
                if (ring.stopOp == 0 && (ring.hook == null || uniqueHookForNotice(ring))) end(ring, 1);
            }
            return;
        }
        if (removed || !following) return;
        Ring ring = unpaired(clock, true);
        if (ring == null) {
            // All notification-only rings would use the same wire ID. Do not let a second key
            // acquire that ID while the first key still owns it or is being cleared.
            if (rings.stream().anyMatch(active -> active.stopOp == 0 && ownsFallback(active))) return;
            ring = add(clock);
        }
        if (ring == null) return;
        ring.key = key;
        ring.fallback = new Target(false, FALLBACK_ALARM_ID, at, title);
        considerFallback(ring);
        drain();
    }

    synchronized Reply takeReply(long session, int op, int id) {
        if (!current(session) || (op != 1 && op != 2) || id < 0) return null;
        Ring match = null;
        for (Ring ring : rings) {
            if (ring.attempted == null || !matchesRing(ring.attempted.id(), epoch, id, session)) continue;
            if (ring.stopOp != 0 || ring.hook == null || ring.hook != ring.attempted) return null;
            if (match != null) return null; // The wire reply includes no clock package.
            match = ring;
        }
        if (match == null || match.replyUsed || match.reply == null) return null;
        match.replyUsed = true;
        Reply reply = match.reply;
        match.reply = null;
        return reply;
    }

    static boolean matchesRing(int activeId, long activeSession, int id, long session) {
        return activeId >= 0 && session != 0 && activeSession == session && id == activeId;
    }

    private Ring hookRing(String clock, int id) {
        for (int i = rings.size() - 1; i >= 0; i--) {
            Ring ring = rings.get(i);
            if (clock.equals(ring.clock) && ring.hook != null && ring.hook.id() == id) return ring;
        }
        return null;
    }

    /** Notification posts expose no schedule ID: pair only a unique live half from that clock. */
    private Ring unpaired(String clock, boolean expectHook) {
        Ring match = null;
        for (Ring ring : rings) {
            if (ring.stopOp != 0 || !clock.equals(ring.clock)) continue;
            if (match != null) return null;
            match = ring;
        }
        if (match == null || (expectHook ? match.key != null : match.hook != null)) return null;
        return match;
    }

    private boolean uniqueHookForNotice(Ring match) {
        // A foreground notification carries no real schedule ID. If two real IDs overlap
        // for one clock, a removal is ambiguous: leave both to exact hook stops.
        return rings.stream().noneMatch(other -> other != match && match.clock.equals(other.clock)
                && other.hook != null && other.stopOp == 0);
    }

    private void considerFallback(Ring ring) {
        // An exhausted hook alert must not permanently silence a verified ringing notification.
        // Only try the synthetic ID after clearing the possibly delivered real alert.
        if (ring.alertFailed && ring.hook != null && ring.hook == ring.attempted && !ring.fallbackTried
                && ring.fallback != null && !ring.noticeRemoved && ring.stopOp == 0
                && rings.stream().noneMatch(other -> other != ring && other.stopOp == 0 && ownsFallback(other))) {
            ring.preferFallback = true;
        }
    }

    private static boolean ownsFallback(Ring ring) {
        return !ring.desired().hook() || (ring.attempted != null && !ring.attempted.hook());
    }

    private Ring add(String clock) {
        if (rings.size() >= MAX_RINGS) return null;
        Ring ring = new Ring(clock);
        rings.add(ring);
        return ring;
    }

    private void end(Ring ring, int op) {
        ring.stopOp = op;
        ring.reply = null;
        if (ring.handoffFailed) ring.clearAttempts = 0;
        drain();
    }

    private void retireNotice(Ring ring) {
        if (ring.key != null && !ring.noticeRemoved) retireNotice(new NoticeKey(ring.clock, ring.key));
    }

    private void retireNotice(NoticeKey identity) {
        retiredNotices.add(identity);
        if (retiredNotices.size() > MAX_RETIRED_NOTICES) retiredNotices.remove(retiredNotices.iterator().next());
    }

    private void drain() {
        if (inFlight != null || !current(epoch)) return;
        rings.removeIf(ring -> {
            if (ring.stopOp == 0 || ring.attempted != null) return false;
            retireNotice(ring);
            return true;
        });
        // Finish a stop or a fallback handoff before opening another ring.
        for (Ring ring : rings) {
            if (ring.attempted == null) continue;
            if (ring.stopOp != 0) {
                send(ring, ring.attempted, ring.attempted.hook() ? ring.stopOp : 1);
                return;
            }
            if (ring.attempted != ring.desired() && !ring.handoffFailed) {
                send(ring, ring.attempted, 1);
                return;
            }
        }
        for (Ring ring : rings) {
            if (!ring.alertDone && !ring.handoffFailed) {
                send(ring, ring.desired(), 0);
                return;
            }
        }
    }

    private void send(Ring ring, Target target, int op) {
        Transfer transfer = new Transfer(epoch, ring, target, op);
        inFlight = transfer;
        if (op == 0) {
            ring.attempted = target;
            ring.alertAttempts++;
            if (!target.hook()) ring.fallbackTried = true;
        } else {
            ring.clearAttempts++;
        }
        try {
            transport.send(epoch, target.hook(), op, target.id(), op == 0 ? target.alertTimeSec() : -1,
                    op == 0 ? target.label() : "").whenComplete((ignored, failure) -> done(transfer, failure));
        } catch (RuntimeException rejected) {
            done(transfer, rejected);
        }
    }

    private synchronized void done(Transfer transfer, Throwable failure) {
        if (!current(transfer.session()) || inFlight != transfer) return;
        inFlight = null;
        Ring ring = transfer.ring();
        if (transfer.op() == 0) {
            // Missing ACK is not proof the band did not receive the alert. Retain its exact
            // wire ID for stopping, but retry only while it is still supposed to be ringing.
            ring.alertFailed = failure != null && ring.alertAttempts >= MAX_ATTEMPTS;
            ring.alertDone = failure == null || ring.alertFailed;
            considerFallback(ring);
        } else if (failure == null) {
            ring.attempted = null;
            ring.clearAttempts = 0;
            ring.alertDone = false;
            ring.alertFailed = false;
            ring.alertAttempts = 0;
        } else if (ring.clearAttempts >= MAX_ATTEMPTS) {
            if (ring.stopOp != 0) {
                retireNotice(ring);
                rings.remove(ring);
            } else {
                ring.handoffFailed = true; // Do not open the real ID after an unconfirmed fallback clear.
            }
        }
        drain();
    }
}
