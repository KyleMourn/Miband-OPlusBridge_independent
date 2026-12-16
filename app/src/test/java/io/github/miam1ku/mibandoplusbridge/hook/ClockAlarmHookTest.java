package io.github.miam1ku.mibandoplusbridge.hook;

import org.junit.Test;
import static org.junit.Assert.*;

public final class ClockAlarmHookTest {
    @Test public void onlyDismissMayClearSnoozeAndVerifiedClockDoesNotRequirePriorObservation() {
        assertTrue(ClockAlarmHook.shouldCancelSnooze(1, false, true));
        assertTrue(ClockAlarmHook.shouldCancelSnooze(1, true, false));
        assertFalse(ClockAlarmHook.shouldCancelSnooze(1, false, false));
        assertFalse(ClockAlarmHook.shouldCancelSnooze(2, true, true));
        assertFalse(ClockAlarmHook.shouldCancelSnooze(0, true, true));
    }

    @Test public void ipcFailureClassifiesUnavailableProviderWithoutLoggingDetails() {
        org.junit.Assert.assertEquals("PROVIDER_UNAVAILABLE", ClockAlarmHook.ipcFailure(
                new IllegalArgumentException("Unknown authority synthetic.provider")));
        org.junit.Assert.assertEquals("PROVIDER_UNAVAILABLE", ClockAlarmHook.ipcFailure(
                new IllegalArgumentException("Unknown URI content://synthetic/operation")));
        org.junit.Assert.assertEquals("SecurityException", ClockAlarmHook.ipcFailure(
                new SecurityException("nonpublic details")));
        org.junit.Assert.assertEquals("IllegalArgumentException", ClockAlarmHook.ipcFailure(
                new IllegalArgumentException()));
    }

    @Test public void replyMustBelongToCurrentRingEvenWhenAlarmIdRepeats() {
        Object original = new Object();
        Object next = new Object();
        assertTrue(ClockAlarmHook.acceptsBandReply(original, original, 4, 4, 1, 4));
        assertTrue(ClockAlarmHook.acceptsBandReply(original, original, 4, 4, 2, 4));
        assertFalse(ClockAlarmHook.acceptsBandReply(original, original, 4, 4, 2, -1));
        assertFalse(ClockAlarmHook.acceptsBandReply(next, next, 5, 5, 1, -1));
        assertFalse(ClockAlarmHook.acceptsBandReply(next, next, 5, 5, 2, 4));
        assertTrue(ClockAlarmHook.acceptsBandReply(next, next, 5, 5, 1, 5));
        assertFalse(ClockAlarmHook.acceptsBandReply(original, next, 4, 4, 1, -1));
        assertFalse(ClockAlarmHook.acceptsBandReply(original, null, 4, 4, 1, 4));
        assertFalse(ClockAlarmHook.acceptsBandReply(original, original, 4, 5, 2, -1));
        assertFalse(ClockAlarmHook.acceptsBandReply(original, original, 4, 4, 1, 5));
    }
}
