// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.service;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class BandLiveServiceSleepPolicyTest {
    @Test public void nightWindowCoversTwentyTwoThroughSeven() {
        for (int hour = 22; hour <= 23; hour++) assertTrue(BandLiveService.isNightWindow(hour));
        for (int hour = 0; hour < 8; hour++) assertTrue(BandLiveService.isNightWindow(hour));
        for (int hour = 8; hour < 22; hour++) assertFalse(BandLiveService.isNightWindow(hour));
    }

    @Test public void wakeCatchupUsesOnlyTheNightThatJustEnded() {
        // In this zone the clocks spring forward in the middle of the window.
        var now = java.time.ZonedDateTime.parse("2026-03-08T08:00:00-04:00[America/New_York]");
        var start = now.toLocalDate().minusDays(1).atTime(22, 0).atZone(now.getZone()).toInstant();
        long end = now.toInstant().toEpochMilli();
        assertTrue(BandLiveService.wakeCatchupNightMatches(now, start.toEpochMilli()));
        assertFalse(BandLiveService.wakeCatchupNightMatches(now, start.minusMillis(1).toEpochMilli()));
        assertTrue(BandLiveService.wakeCatchupNightMatches(now, end - 1));
        assertFalse(BandLiveService.wakeCatchupNightMatches(now, end));
        assertFalse(BandLiveService.wakeCatchupNightMatches(now.minusHours(1), end - 1));
        assertFalse(BandLiveService.wakeCatchupNightMatches(now.plusDays(1), end - 1));
    }

    @Test public void archivedWakeEvidenceUsesOnlyTheEndedNightDuringMorningHold() {
        var now = java.time.ZonedDateTime.parse("2026-03-08T08:00:00-04:00[America/New_York]");
        long nightStart = java.time.Instant.parse("2026-03-08T03:00:00Z").toEpochMilli();
        assertEquals(nightStart, BandLiveService.archivedWakeEvidenceStartMs(now));
        assertEquals(-1L, BandLiveService.archivedWakeEvidenceStartMs(now.minusSeconds(1)));
        assertEquals(now.plusHours(5).minusHours(12).toInstant().toEpochMilli(),
                BandLiveService.archivedWakeEvidenceStartMs(now.plusHours(5)));
        assertEquals(-1L, BandLiveService.archivedWakeEvidenceStartMs(now.plusHours(6)));
        assertEquals(-1L, BandLiveService.archivedWakeEvidenceStartMs(now.plusHours(14)));
    }

    @Test public void historyPollIsTwoHoursAtNightAndThirtyMinutesByDay() {
        assertEquals(120, BandLiveService.historyPeriodMinutes(23));
        assertEquals(120, BandLiveService.historyPeriodMinutes(3));
        assertEquals(30, BandLiveService.historyPeriodMinutes(8));
        assertEquals(30, BandLiveService.historyPeriodMinutes(15));
    }

    @Test public void restartCooldownEndsAtTheElapsedDeadlineAndNeverGatesDaytime() {
        long deadline = BandLiveService.historyDeadlineMs(1000, 60);
        assertFalse(BandLiveService.historyCooldownActive(true, 0, 0));
        assertTrue(BandLiveService.historyCooldownActive(true, deadline - 1, deadline));
        assertFalse(BandLiveService.historyCooldownActive(true, deadline, deadline));
        assertFalse(BandLiveService.historyCooldownActive(false, deadline - 1, deadline));
    }

    @Test public void reconnectInheritsRemainingNightCooldownRatherThanRestartingIt() {
        long minute = 60_000L;
        long flush = 100 * minute;
        assertEquals(60 * minute, BandLiveService.nightRestartCooldownRemainingMs(true, flush, flush));
        assertEquals(15 * minute, BandLiveService.nightRestartCooldownRemainingMs(true, flush + 45 * minute, flush));
        assertEquals(1, BandLiveService.nightRestartCooldownRemainingMs(true, flush + 60 * minute - 1, flush));
        assertEquals(0, BandLiveService.nightRestartCooldownRemainingMs(true, flush + 60 * minute, flush));
        assertEquals(0, BandLiveService.nightRestartCooldownRemainingMs(true, flush - 1, flush));
        assertEquals(0, BandLiveService.nightRestartCooldownRemainingMs(true, flush, 0));
        assertEquals(0, BandLiveService.nightRestartCooldownRemainingMs(false, flush, flush));
    }

    @Test public void expiredAwakeSamplesCannotBecomeNewWakeEvidence() {
        long fiveMinutes = 5L * 60_000L;
        assertTrue(BandLiveService.wakeStateConfirmed(false, 2, fiveMinutes, 0));
        assertFalse(BandLiveService.wakeStateConfirmed(false, 2, fiveMinutes + 1, 0));
        assertFalse(BandLiveService.wakeStateConfirmed(false, 1, fiveMinutes, 0));
        assertFalse(BandLiveService.wakeStateConfirmed(null, 2, fiveMinutes, 0));
        assertFalse(BandLiveService.wakeStateConfirmed(true, 2, fiveMinutes, 0));
    }

    @Test public void awakeStreakRestartsAfterMissedPollAndAcceptsNormalJitter() {
        long minute = 60_000L;
        assertEquals(1, BandLiveService.nextAwakeSampleCount(0, 0, minute));
        assertEquals(1, BandLiveService.nextAwakeSampleCount(1, -1, minute));
        assertEquals(1, BandLiveService.nextAwakeSampleCount(2, 2 * minute, minute));
        assertEquals(2, BandLiveService.nextAwakeSampleCount(1, 0, 6 * minute));
        assertEquals(1, BandLiveService.nextAwakeSampleCount(1, 0, 10 * minute));
        assertEquals(1, BandLiveService.nextAwakeSampleCount(2, 0, 60 * minute));
        assertEquals(2, BandLiveService.nextAwakeSampleCount(Integer.MAX_VALUE, 0, minute));
    }

    @Test public void sleepProbeRequiresUsableStateUnlessNewerReportAlreadyArrived() {
        var empty = nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.Command.newBuilder()
                .setType(2).setSubtype(78).build();
        var valid = empty.toBuilder().setSystem(nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.System
                .newBuilder().setBasicDeviceState(nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto
                        .BasicDeviceState.newBuilder().setIsCharging(false).setIsWorn(true).setIsUserAsleep(false)))
                .build();
        assertTrue(BandLiveService.sleepProbeMissed(empty, null, false));
        assertTrue(BandLiveService.sleepProbeMissed(null, new java.util.concurrent.TimeoutException(), false));
        assertFalse(BandLiveService.sleepProbeMissed(valid, null, false));
        assertFalse(BandLiveService.sleepProbeMissed(empty, null, true));
        assertFalse(BandLiveService.sleepProbeMissed(null, new java.util.concurrent.TimeoutException(), true));
    }

    @Test public void historyGateDecisionTable() {
        assertTrue(BandLiveService.shouldRequestHistory(
                false, true, null, false, false, false, false));
        assertFalse(BandLiveService.shouldRequestHistory(
                true, true, null, false, true, false, false));
        assertTrue(BandLiveService.shouldRequestHistory(
                true, true, null, false, false, false, false));
        assertFalse(BandLiveService.shouldRequestHistory(
                true, true, null, false, false, true, false));
        assertFalse(BandLiveService.shouldRequestHistory(
                true, false, true, false, false, false, false));
        assertTrue(BandLiveService.shouldRequestHistory(
                true, false, false, false, false, false, false));
        assertFalse(BandLiveService.shouldRequestHistory(
                true, true, null, true, false, false, false));
        assertFalse(BandLiveService.shouldRequestHistory(
                true, true, null, false, false, false, true));
    }

    @Test public void quietStepNoiseDoesNotResetTheQuietWindow() {
        assertTrue(BandLiveService.quietStepNoise(1001, 1000));
        assertFalse(BandLiveService.quietStepNoise(1040, 1000));
    }

    @Test public void quietWindowRequiresAnObservedStartAndSixtyElapsedMinutes() {
        long hour = 60L * 60_000L;
        assertFalse(BandLiveService.quietElapsed(hour, -1));
        assertFalse(BandLiveService.quietElapsed(hour - 1, 0));
        assertTrue(BandLiveService.quietElapsed(hour, 0));
        assertTrue(BandLiveService.quietElapsed(hour + 500, 500));
    }

    @Test public void counterResetRebasesWithoutWakeEvidence() {
        var zone = java.time.ZoneId.systemDefault();
        long before = java.time.LocalDate.of(2026, 11, 14).atTime(23, 59).atZone(zone).toInstant().toEpochMilli();
        long after = java.time.LocalDate.of(2026, 11, 15).atTime(0, 1).atZone(zone).toInstant().toEpochMilli();
        assertTrue(BandLiveService.quietCounterReset(1000, before, 0, after));
        assertTrue(BandLiveService.quietCounterReset(5, before, 40, after));
        assertTrue(BandLiveService.quietCounterReset(1000, before, 5, before + 1000));
        assertFalse(BandLiveService.quietCounterReset(1000, before, 1040, before + 1000));
        assertFalse(BandLiveService.quietCounterReset(Long.MIN_VALUE, 0, 0, after));
    }

    @Test public void newSleepEpisodeDiscardsOldWakeEvidenceAndClosedIntervals() {
        var evidence = new NightWakeEvidence();
        evidence.observe();
        assertTrue(evidence.observed());
        evidence.beginEpisode(2000);
        assertFalse(evidence.observed());
        assertFalse(evidence.acceptsClosedInterval(1999, 2100));
        assertTrue(evidence.acceptsClosedInterval(2001, 2100));
        evidence.observe();
        assertTrue(evidence.observed());
        evidence.reset();
        assertFalse(evidence.observed());
    }

    @Test public void futureSleepEndIsNotWakeEvidence() {
        var evidence = new NightWakeEvidence();
        assertFalse(evidence.acceptsClosedInterval(0, 2000));
        evidence.beginEpisode(1000);
        assertFalse(evidence.acceptsClosedInterval(2001, 2000));
        assertTrue(evidence.acceptsClosedInterval(2000, 2000));
    }

    @Test public void nightAwakeNeedsTwoConsecutiveSamples() {
        assertTrue(BandLiveService.nightAwakeConfirmed(false, 1));
        assertFalse(BandLiveService.nightAwakeConfirmed(true, 1));
        assertTrue(BandLiveService.nightAwakeConfirmed(true, 2));
    }

    @Test public void quietAndWakeChecksUseOneMinuteOfMonotonicTime() {
        assertTrue(BandLiveService.sleepCheckDue(0, -1));
        assertFalse(BandLiveService.sleepCheckDue(59_999, 0));
        assertTrue(BandLiveService.sleepCheckDue(60_000, 0));
        assertFalse(BandLiveService.sleepCheckDue(119_999, 60_000));
        assertTrue(BandLiveService.sleepCheckDue(120_000, 60_000));
    }

    @Test public void staleStepSampleIsNeverTreatedAsQuiet() {
        long now = 100L * 60_000L;
        assertTrue(BandLiveService.staleStepSample(now, 0));
        assertTrue(BandLiveService.staleStepSample(now, now + 1));
        assertFalse(BandLiveService.staleStepSample(now, now));
        assertTrue(BandLiveService.staleStepSample(now, now - 91L * 60_000L));
        assertFalse(BandLiveService.staleStepSample(now, now - 89L * 60_000L));
        assertTrue(BandLiveService.quietSuppressesHistory(false, true));
        assertTrue(BandLiveService.quietSuppressesHistory(true, false));
        assertFalse(BandLiveService.quietSuppressesHistory(false, false));
    }

    @Test public void absentStepsCanSuppressHistoryWithoutConfirmingQuietEpisode() {
        assertTrue(BandLiveService.quietSuppressesHistory(true, true));
        assertFalse(BandLiveService.quietConfirmsEpisode(true, true));
        assertFalse(BandLiveService.quietConfirmsEpisode(false, false));
        assertTrue(BandLiveService.quietConfirmsEpisode(true, false));
    }

    @Test public void sleepStatePollingCoversTheLateHoldUntilWakeEvidence() {
        assertTrue(BandLiveService.shouldPollSleepState(23, true, false));
        assertTrue(BandLiveService.shouldPollSleepState(3, true, true));
        // 08:00-14:00 still holds history without evidence, so the band must be asked.
        assertTrue(BandLiveService.shouldPollSleepState(10, true, false));
        assertTrue(BandLiveService.shouldPollSleepState(13, true, false));
        assertFalse(BandLiveService.shouldPollSleepState(10, true, true));
        assertFalse(BandLiveService.shouldPollSleepState(14, true, false));
        assertFalse(BandLiveService.shouldPollSleepState(23, false, false));
    }

    @Test public void daytimeNapHoldsHistoryOnTheBandState() {
        // An asleep band blocks a daytime pull exactly like at night.
        assertFalse(BandLiveService.shouldRequestHistory(false, false, Boolean.TRUE,
                false, false, false, false));
        assertTrue(BandLiveService.shouldRequestHistory(false, false, Boolean.FALSE,
                false, false, false, false));
        long hour = 60L * 60_000L;
        long start = 10L * hour;
        assertFalse(BandLiveService.napCapReached(false, -1, start + 10L * hour));
        assertFalse(BandLiveService.napCapReached(false, 0, 3L * hour - 1));
        assertTrue(BandLiveService.napCapReached(false, 0, 3L * hour));
        assertFalse(BandLiveService.napCapReached(false, start, start + 2L * hour));
        assertTrue(BandLiveService.napCapReached(false, start, start + 3L * hour));
        // The night hold has its own 14:00 end; the nap cap never shortens it.
        assertFalse(BandLiveService.napCapReached(true, start, start + 5L * hour));
    }

    @Test public void sleepReportIsReaskedAfterFiveMinutes() {
        long now = 100L * 60_000L;
        assertFalse(BandLiveService.sleepStateFresh(now, -1));
        assertTrue(BandLiveService.sleepStateFresh(5L * 60_000L, 0));
        assertFalse(BandLiveService.sleepStateFresh(5L * 60_000L + 1, 0));
        assertTrue(BandLiveService.sleepStateFresh(now, now - 4L * 60_000L));
        assertTrue(BandLiveService.sleepStateFresh(now, now - 5L * 60_000L));
        assertFalse(BandLiveService.sleepStateFresh(now, now - 6L * 60_000L));
        assertFalse(BandLiveService.sleepStateFresh(now, now + 60_000L));
    }

    @Test public void sleepStateWaitExpiresAtTheFirstTickAfterItsElapsedDeadline() {
        long deadline = BandLiveService.sleepStateDeadlineMs(1000);
        assertEquals(21_000L, deadline);
        assertFalse(BandLiveService.sleepStateWaitExpired(true, 20_999, deadline));
        assertTrue(BandLiveService.sleepStateWaitExpired(true, 21_000, deadline));
        assertTrue(BandLiveService.sleepStateWaitExpired(true, 120_000, deadline));
        assertFalse(BandLiveService.sleepStateWaitExpired(false, 120_000, deadline));
        assertFalse(BandLiveService.sleepStateWaitExpired(true, 120_000, 0));
    }

    @Test public void lateWakeRequiresEvidenceBeforeTheHardEnd() {
        assertTrue(BandLiveService.nightStillSuppressed(8, false));
        assertFalse(BandLiveService.nightStillSuppressed(8, true));
        assertTrue(BandLiveService.nightStillSuppressed(11, false));
        assertTrue(BandLiveService.nightStillSuppressed(13, false));
        assertFalse(BandLiveService.nightStillSuppressed(14, false));
        assertFalse(BandLiveService.nightStillSuppressed(15, false));
    }

    @Test public void manualSyncBypassesSleepGateForOneRound() {
        assertFalse(BandLiveService.historyShouldFlush(true, false, false));
        assertTrue(BandLiveService.historyShouldFlush(true, true, false));
        assertFalse(BandLiveService.historyShouldFlush(false, true, false));
        assertTrue(BandLiveService.historyShouldFlush(true, false, true));
    }

    @Test public void manualSyncIsRetainedUntilHistoryPipelineIsReadyAndConsumedOnce() {
        var requested = new java.util.concurrent.atomic.AtomicBoolean(true);
        long requestedAtMs = 1_000L;
        assertFalse(BandLiveService.consumeManualSync(requested, false, requestedAtMs, requestedAtMs + 1));
        assertTrue(requested.get());
        assertTrue(BandLiveService.consumeManualSync(requested, true, requestedAtMs, requestedAtMs + 1));
        assertFalse(requested.get());
        assertFalse(BandLiveService.consumeManualSync(requested, true, requestedAtMs, requestedAtMs + 1));
    }

    @Test public void repeatedOverrideChecksDoNotConsumeThePendingRound() {
        var requested = new java.util.concurrent.atomic.AtomicBoolean(true);
        long requestedAtMs = 1_000L;
        assertTrue(BandLiveService.isManualSyncOverrideActive(requested, requestedAtMs, requestedAtMs + 1));
        assertTrue(BandLiveService.isManualSyncOverrideActive(requested, requestedAtMs, requestedAtMs + 2));
        assertTrue(requested.get());
        assertTrue(BandLiveService.consumeManualSync(requested, true, requestedAtMs, requestedAtMs + 2));
        assertFalse(requested.get());
    }

    @Test public void expiredOverrideCheckLeavesCleanupToConsume() {
        var requested = new java.util.concurrent.atomic.AtomicBoolean(true);
        long requestedAtMs = 1_000L;
        assertFalse(BandLiveService.isManualSyncOverrideActive(requested, requestedAtMs,
                requestedAtMs + 60_001L));
        assertTrue(requested.get());
        assertFalse(BandLiveService.consumeManualSync(requested, true, requestedAtMs,
                requestedAtMs + 60_001L));
        assertFalse(requested.get());
    }

    @Test public void manualSyncOverrideExpiresAfterOneMinute() {
        var requested = new java.util.concurrent.atomic.AtomicBoolean(true);
        long requestedAtMs = 1_000L;
        assertTrue(BandLiveService.consumeManualSync(requested, true, requestedAtMs, requestedAtMs + 60_000L));
        assertFalse(requested.get());

        requested.set(true);
        assertFalse(BandLiveService.consumeManualSync(requested, true, requestedAtMs,
                requestedAtMs + 60_001L));
        assertFalse(requested.get());
    }

    @Test public void sleepProtectionWindowEndsAtFourteen() {
        assertTrue(BandLiveService.isSleepProtectionWindow(22));
        assertTrue(BandLiveService.isSleepProtectionWindow(0));
        assertTrue(BandLiveService.isSleepProtectionWindow(13));
        assertFalse(BandLiveService.isSleepProtectionWindow(14));
        assertFalse(BandLiveService.isSleepProtectionWindow(21));
    }

    @Test public void stepRefreshMustBeatTheStaleThreshold() {
        assertTrue(BandLiveService.nightStatsRefreshMinutes()
                < BandLiveService.quietSampleMaxAgeMinutes());
        assertTrue(BandLiveService.quietSampleMaxAgeMinutes()
                < BandLiveService.nightPollMinutes());
    }

    @Test public void activeSessionIsNeverTreatedAsSupervisorStall() {
        assertFalse(BandLiveService.supervisorStalled(true, true, 1_000L, 1_000L + 240_000L));
        assertFalse(BandLiveService.supervisorStalled(true, false, 1_000L, 1_000L + 180_000L));
        assertTrue(BandLiveService.supervisorStalled(true, false, 1_000L, 1_000L + 180_001L));
        assertFalse(BandLiveService.supervisorStalled(false, false, 1_000L, 1_000L + 240_000L));
        assertFalse(BandLiveService.supervisorStalled(true, false, 0L, 240_000L));
    }
}
