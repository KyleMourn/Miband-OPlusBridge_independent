// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.service;

import org.junit.Test;
import static org.junit.Assert.*;

public final class HealthReplayTest {
    @Test public void capacityCallbackFailureCannotStrandARequestArrivingDuringDrain() {
        var pending = new java.util.concurrent.atomic.AtomicBoolean();
        var rescheduled = new java.util.concurrent.atomic.AtomicInteger();
        HealthReplay.finishDrain(() -> {
            pending.set(true);
            throw new IllegalStateException("capacity listener unavailable");
        }, pending::get, rescheduled::incrementAndGet);
        assertEquals(1, rescheduled.get());

        pending.set(false);
        HealthReplay.finishDrain(() -> {}, pending::get, rescheduled::incrementAndGet);
        assertEquals(1, rescheduled.get());
    }

    @Test public void walkingBackfillMarkerIsIndependentPerAccountAndBand() {
        String key = HealthReplay.walkingBackfillKey("guest", "band-one");
        assertEquals(key, HealthReplay.walkingBackfillKey("guest", "band-one"));
        assertNotEquals(key, HealthReplay.walkingBackfillKey("guest", "band-two"));
        assertNotEquals(key, HealthReplay.walkingBackfillKey("other", "band-one"));
        assertNotEquals(HealthReplay.walkingBackfillKey("a:b", "c"),
                HealthReplay.walkingBackfillKey("a", "b:c"));
    }

    @Test public void sleepAlignmentCannotBeReusedAcrossDevicesOrAccounts() {
        var aligned = new HealthReplay.SleepScope("guest", "band-one");
        assertEquals(aligned, new HealthReplay.SleepScope("guest", "band-one"));
        assertNotEquals(aligned, new HealthReplay.SleepScope("guest", "band-two"));
        assertNotEquals(aligned, new HealthReplay.SleepScope("other", "band-one"));
    }
}
