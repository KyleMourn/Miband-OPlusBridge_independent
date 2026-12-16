package io.github.miam1ku.mibandoplusbridge.integration;

import org.junit.Test;
import static org.junit.Assert.*;

public final class PhoneAlarmProviderTest {
    @Test public void controlsRequireTheCurrentSessionAndMatchingId() {
        assertTrue(PhoneAlarmProvider.matchesRing(24, 7, 24, 7));
        assertFalse(PhoneAlarmProvider.matchesRing(24, 7, -1, 7));
        assertFalse(PhoneAlarmProvider.matchesRing(24, 7, 25, 7));
        assertFalse(PhoneAlarmProvider.matchesRing(24, 7, 24, 8));
        assertFalse(PhoneAlarmProvider.matchesRing(24, 0, 24, 0));
        assertFalse(PhoneAlarmProvider.matchesRing(-1, 7, -1, 7));
    }

    @Test public void staleOrAnonymousReplyCannotTargetTheNextRingOnTheSameSession() {
        assertTrue(PhoneAlarmProvider.matchesRing(24, 7, 24, 7));
        assertFalse(PhoneAlarmProvider.matchesRing(25, 7, 24, 7));
        assertFalse(PhoneAlarmProvider.matchesRing(25, 7, -1, 7));
        assertTrue(PhoneAlarmProvider.matchesRing(25, 7, 25, 7));
    }
}
