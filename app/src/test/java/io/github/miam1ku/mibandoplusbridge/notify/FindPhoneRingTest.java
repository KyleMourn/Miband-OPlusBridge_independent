// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.notify;

import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import static org.junit.Assert.*;

public class FindPhoneRingTest {
    @Test public void unrelatedSessionStopDoesNotAffectLocalOrNewSessionPlayback() {
        var completed = new AtomicInteger();
        var ring = new FindPhoneRing((action, ms) -> {});
        var previous = new Object();
        var current = new Object();
        ring.start(() -> completed::incrementAndGet);
        assertFalse(ring.start(previous, () -> { throw new AssertionError("another source cannot take over"); }));
        ring.stopSession(null);
        ring.stopSession(previous);
        assertEquals(0, completed.get());
        ring.stop();
        ring.start(current, () -> completed::incrementAndGet);
        ring.stopSession(previous);
        assertEquals(1, completed.get());
        assertTrue(ring.stopSession(current));
        assertFalse(ring.stopSession(current));
        assertEquals(2, completed.get());
    }

    @Test public void repeatedStartsDoNotExtendDeadlineAndTimeoutStopsPlayback() {
        var alarms = new ArrayList<Runnable>();
        var stopped = new AtomicInteger();
        var ring = new FindPhoneRing((action, ms) -> {
            assertEquals(20_000, ms);
            alarms.add(action);
        });
        assertTrue(ring.start(() -> stopped::incrementAndGet));
        assertTrue(ring.start(() -> { throw new AssertionError("duplicate playback"); }));
        assertEquals(1, alarms.size());
        alarms.get(0).run();
        ring.stop();
        assertEquals(1, stopped.get());
    }

    @Test public void staleTimeoutCannotStopNewPlaybackAndMissingSoundDoesNotArmDeadline() {
        var alarms = new ArrayList<Runnable>();
        var stopped = new AtomicInteger();
        var ring = new FindPhoneRing((action, ms) -> alarms.add(action));
        assertFalse(ring.start(() -> null));
        assertTrue(alarms.isEmpty());
        ring.start(() -> stopped::incrementAndGet);
        ring.stop();
        ring.start(() -> stopped::incrementAndGet);
        alarms.get(0).run();
        assertEquals(1, stopped.get());
        alarms.get(1).run();
        assertEquals(2, stopped.get());
    }
}
