// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.integration;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.junit.Test;
import static org.junit.Assert.*;

public final class PhoneAlarmDeliveryTest {
    private static final String CLOCK = "com.oneplus.deskclock";
    private static final String OTHER_CLOCK = "com.coloros.alarmclock";
    private static final int FALLBACK = PhoneAlarmDelivery.FALLBACK_ALARM_ID;
    private record Op(long session, boolean hook, int op, int id) {}

    private static final class Fixture {
        long session = 7;
        final List<Op> sent = new ArrayList<>();
        final ArrayDeque<CompletableFuture<Void>> acks = new ArrayDeque<>();
        final PhoneAlarmDelivery delivery = new PhoneAlarmDelivery(() -> session, (epoch, hook, op, id, at, label) -> {
            sent.add(new Op(epoch, hook, op, id));
            var ack = new CompletableFuture<Void>();
            acks.add(ack);
            return ack;
        });

        boolean ring(int id) { return delivery.ring(session, CLOCK, true, id, 12, "ring", (op, alarm) -> {}); }
        boolean stop(int op, int id) { return delivery.stop(session, CLOCK, op, id); }
        void post(String key) { delivery.notice(session, CLOCK, true, key, false, 12, "ring"); }
        void remove(String key) { delivery.notice(session, CLOCK, false, key, true, 12, ""); }
        void ok() { acks.remove().complete(null); }
        void fail() { acks.remove().completeExceptionally(new IllegalStateException("TRANSPORT_FAILURE")); }
    }

    @Test public void startAndStopFailuresEachRetryOnceOnTheSameLink() {
        Fixture f = new Fixture();
        assertTrue(f.ring(24));
        assertFalse(f.ring(24));
        assertEquals(1, f.acks.size());
        f.fail();
        assertEquals(1, f.acks.size());
        f.ok();
        assertFalse(f.ring(24));
        assertFalse(f.stop(2, 25));
        assertTrue(f.stop(2, 24));
        assertFalse(f.stop(2, 24));
        f.fail();
        f.fail();
        assertTrue(f.acks.isEmpty());
        assertEquals(List.of(new Op(7, true, 0, 24), new Op(7, true, 0, 24),
                new Op(7, true, 2, 24), new Op(7, true, 2, 24)), f.sent);
        assertTrue(f.ring(24));
    }

    @Test public void stopWaitingOnAStartAckNeverRetriesTheObsoleteStart() {
        Fixture f = new Fixture();
        assertTrue(f.ring(24));
        assertTrue(f.stop(1, 24));
        assertEquals(1, f.sent.size());
        f.fail(); // The band might still have received the ring, so try to clear its exact ID.
        assertEquals(List.of(new Op(7, true, 0, 24), new Op(7, true, 1, 24)), f.sent);
        f.ok();
        assertNull(f.delivery.takeReply(7, 1, 24));
    }

    @Test public void ringOnlyHookKeepsItsExactNotificationRemovalAndClearsTheRealId() {
        Fixture f = new Fixture();
        assertTrue(f.ring(24));
        f.post("ring-key");
        f.delivery.notice(7, OTHER_CLOCK, false, "ring-key", true, 12, "");
        f.remove("different-key");
        assertEquals(1, f.sent.size());
        f.remove("ring-key");
        f.ok();
        f.fail();
        f.ok();
        assertEquals(List.of(new Op(7, true, 0, 24), new Op(7, true, 1, 24),
                new Op(7, true, 1, 24)), f.sent);
    }

    @Test public void stopOnlyHookCannotClearAnUnassociatedFallbackButItsOwnKeyCan() {
        Fixture f = new Fixture();
        f.post("ring-key");
        f.fail();
        f.ok();
        assertFalse(f.stop(2, 24));
        f.remove("different-key");
        assertNull(f.delivery.takeReply(7, 1, FALLBACK));
        f.remove("ring-key");
        f.fail();
        f.ok();
        assertEquals(List.of(new Op(7, false, 0, FALLBACK), new Op(7, false, 0, FALLBACK),
                new Op(7, false, 1, FALLBACK), new Op(7, false, 1, FALLBACK)), f.sent);
    }

    @Test public void fallbackFirstDoesNotOpenRealRingUntilFallbackClearAcknowledged() {
        Fixture f = new Fixture();
        f.post("ring-key");
        assertTrue(f.ring(24));
        assertEquals(1, f.sent.size());
        f.ok();
        f.fail();
        assertEquals(List.of(new Op(7, false, 0, FALLBACK), new Op(7, false, 1, FALLBACK),
                new Op(7, false, 1, FALLBACK)), f.sent);
        f.ok();
        f.ok();
        f.remove("ring-key");
        f.ok();
        assertEquals(List.of(new Op(7, false, 0, FALLBACK), new Op(7, false, 1, FALLBACK),
                new Op(7, false, 1, FALLBACK), new Op(7, true, 0, 24), new Op(7, true, 1, 24)), f.sent);
    }

    @Test public void unconfirmedHandoffDoesNotCreateTwoBandRingsAndRemovalCanStillCleanUp() {
        Fixture f = new Fixture();
        f.post("ring-key");
        f.ok();
        assertTrue(f.ring(24));
        f.fail();
        f.fail();
        assertTrue(f.acks.isEmpty());
        f.remove("ring-key");
        f.ok();
        assertEquals(List.of(new Op(7, false, 0, FALLBACK), new Op(7, false, 1, FALLBACK),
                new Op(7, false, 1, FALLBACK), new Op(7, false, 1, FALLBACK)), f.sent);
    }

    @Test public void staleAckAndNotificationUpdatesCannotReplayOnTheNextLink() {
        Fixture f = new Fixture();
        f.post("old-key");
        f.session = 0;
        f.post("offline-key");
        assertFalse(f.ring(24));
        f.session = 8;
        f.post("old-key");
        f.post("offline-key");
        f.fail(); // Late completion from session 7 cannot enqueue a retry or alter session 8.
        assertEquals(List.of(new Op(7, false, 0, FALLBACK)), f.sent);
        f.remove("old-key");
        f.post("old-key");
        f.ok();
        assertEquals(new Op(8, false, 0, FALLBACK), f.sent.get(1));
    }

    @Test public void verifiedNoticeCanTakeOverAfterBothRealAlertAttemptsFail() {
        Fixture f = new Fixture();
        assertTrue(f.ring(24));
        f.post("ring-key");
        f.fail();
        f.fail();
        assertEquals(List.of(new Op(7, true, 0, 24), new Op(7, true, 0, 24), new Op(7, true, 1, 24)), f.sent);
        f.ok(); // No synthetic alert until the potentially delivered real alert is cleared.
        f.ok();
        f.remove("ring-key");
        f.ok();
        assertEquals(List.of(new Op(7, true, 0, 24), new Op(7, true, 0, 24), new Op(7, true, 1, 24),
                new Op(7, false, 0, FALLBACK), new Op(7, false, 1, FALLBACK)), f.sent);
    }

    @Test public void delayedPreviousAckDoesNotUnlockANewerInFlightRing() {
        Fixture f = new Fixture();
        assertTrue(f.ring(23));
        f.session = 8;
        assertTrue(f.ring(24));
        assertTrue(f.stop(1, 24));
        f.fail(); // Session 7.
        assertEquals(2, f.sent.size());
        f.ok(); // Current ring ACK unblocks its stop.
        assertEquals(new Op(8, true, 1, 24), f.sent.get(2));
    }

    @Test public void oneClockCannotStopAnotherAndRepliesRemainOneShotAndExact() {
        Fixture f = new Fixture();
        assertTrue(f.ring(24));
        f.ok();
        assertFalse(f.delivery.stop(7, OTHER_CLOCK, 1, 24));
        assertNull(f.delivery.takeReply(7, 1, -1));
        assertNull(f.delivery.takeReply(7, 1, 25));
        assertNull(f.delivery.takeReply(6, 1, 24));
        assertNotNull(f.delivery.takeReply(7, 2, 24));
        assertFalse(f.ring(24));
        assertNull(f.delivery.takeReply(7, 2, 24));
    }

    @Test public void notificationRemovalCannotGuessBetweenOverlappingRealIds() {
        Fixture f = new Fixture();
        assertTrue(f.ring(24));
        f.ok();
        f.post("ring-key");
        assertTrue(f.ring(25));
        f.ok();
        f.remove("ring-key");
        assertEquals(2, f.sent.size());
        assertTrue(f.stop(1, 25));
        f.ok();
        assertEquals(new Op(7, true, 1, 25), f.sent.get(2));
    }

    @Test public void disabledFollowPreventsNewRingsButDoesNotBlockAnExistingClear() {
        Fixture f = new Fixture();
        assertFalse(f.delivery.ring(7, CLOCK, false, 24, 12, "ring", null));
        f.delivery.notice(7, CLOCK, false, "ring-key", false, 12, "ring");
        assertTrue(f.sent.isEmpty());
        f.post("ring-key");
        f.ok();
        f.remove("ring-key");
        assertEquals(new Op(7, false, 1, FALLBACK), f.sent.get(1));
    }
}
