// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.service;

import org.junit.Test;
import static org.junit.Assert.*;

public final class BridgePhoneAlarmTest {
    @Test public void snoozeIgnoresWallClockChangesWithinTheSameBoot() {
        assertEquals(120_000, BridgePhoneAlarm.remaining(500_000, 400_000, 7, 7, 3_800_000, 280_000));
        assertEquals(120_000, BridgePhoneAlarm.remaining(500_000, 400_000, 7, 7, 10_000, 280_000));
        assertEquals(0, BridgePhoneAlarm.remaining(500_000, 400_000, 7, 7, 10_000, 400_000));
    }

    @Test public void rebootAndOrdinaryAlarmUseStoredWallDeadline() {
        assertEquals(5_000, BridgePhoneAlarm.remaining(500_000, 400_000, 7, 8, 495_000, 1_000));
        assertEquals(-1_000, BridgePhoneAlarm.remaining(500_000, 400_000, 7, 8, 501_000, 1_000));
        assertEquals(5_000, BridgePhoneAlarm.remaining(500_000, 0, -1, 7, 495_000, 700_000));
    }

    @Test public void givesLateAlarmBoundedRecoveryInsteadOfDroppingOnFirstFailure() {
        assertFalse(BridgePhoneAlarm.missedDeadline(-1_000, 1));
        assertFalse(BridgePhoneAlarm.missedDeadline(-300_000, 2));
        assertTrue(BridgePhoneAlarm.missedDeadline(-300_001, 1));
        assertTrue(BridgePhoneAlarm.missedDeadline(-1_000, 3));
    }

    @Test public void rejectsStaleEarlyAndExcessivelyLateDeliveries() {
        assertTrue(BridgePhoneAlarm.acceptsDelivery(1000, 1000, 1000));
        assertFalse(BridgePhoneAlarm.acceptsDelivery(1000, 1001, 1001));
        assertFalse(BridgePhoneAlarm.acceptsDelivery(1000, 1000, 999));
        assertFalse(BridgePhoneAlarm.acceptsDelivery(1000, 1000, 301001));
        assertFalse(BridgePhoneAlarm.acceptsDelivery(0, 0, 0));
    }

    @Test public void bandControlRequiresExactAlarmIdAndCurrentSession() {
        assertTrue(BridgeAlarmRingService.acceptsBandAction(123, 7, 123, 7));
        assertFalse(BridgeAlarmRingService.acceptsBandAction(123, 7, -1, 7));
        assertFalse(BridgeAlarmRingService.acceptsBandAction(123, 7, 124, 7));
        assertFalse(BridgeAlarmRingService.acceptsBandAction(123, 7, 123, 6));
        assertFalse(BridgeAlarmRingService.acceptsBandAction(123, 0, 123, 0));
    }
}
