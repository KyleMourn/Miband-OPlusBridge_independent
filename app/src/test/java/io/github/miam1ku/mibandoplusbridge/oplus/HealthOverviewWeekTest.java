// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.oplus;

import static org.junit.Assert.*;

import io.github.miam1ku.mibandoplusbridge.data.HealthRecord;
import io.github.miam1ku.mibandoplusbridge.data.BandStateRepository;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import org.junit.Test;

public class HealthOverviewWeekTest {
    @Test public void metricReadKeepsReadableDaysWhenOneDayFails() {
        long now = ms("2026-12-14T00:02:00Z");
        var week = new HealthOverviewWeek(now, ZoneId.of("UTC"));
        var seen = new java.util.ArrayList<Long>();
        var result = OplusMetricActivity.readMetricDays(week, now, () -> true, (start, end) -> {
            seen.add(start);
            if (start == week.boundary(5)) throw new java.io.IOException("day unavailable");
            if (start == week.boundary(6)) {
                assertEquals(now + 1, end);
                return List.of(row("heart_rate", start, 75), row("heart_rate", now + 1, 99));
            }
            return start == week.boundary(4) ? List.of(row("heart_rate", start, 72)) : List.of();
        });
        assertEquals(7, seen.size());
        assertTrue(result.incomplete());
        assertEquals(1, result.today().size());
        assertEquals(2, result.week().size());
        assertNull(OplusMetricActivity.readMetricDays(week, now, () -> false, (a, b) -> {
            throw new AssertionError("obsolete query");
        }));
    }

    @Test public void manualZeroStressIsPlottableButContinuousZeroIsNot() {
        long now = ms("2026-12-14T11:00:00Z");
        var manual = new HealthRecord("manual", "band", "stress", now, now + 1,
                0, null, 1, "UTC", "manual", false);
        assertTrue(OplusMetricActivity.isChartSample(manual));
        assertFalse(OplusMetricActivity.isChartSample(row("stress", now, 0)));
        assertTrue(OplusMetricActivity.isChartSample(row("stress", now, 35)));
    }

    @Test public void deviceSyncRequestWaitsForActualTimestampAdvance() {
        var before = new OplusDeviceActivity.SyncStamp("band", 100);
        assertFalse(before.supersededBy(new OplusDeviceActivity.SyncStamp("band", 100)));
        assertFalse(before.supersededBy(new OplusDeviceActivity.SyncStamp("band", 99)));
        assertTrue(before.supersededBy(new OplusDeviceActivity.SyncStamp("band", 101)));
        assertTrue(before.supersededBy(new OplusDeviceActivity.SyncStamp("other", 0)));
    }

    @Test public void metricDayQueriesDiscardBoundaryOverlapsAndFutureSamples() {
        long now = ms("2026-12-14T00:02:00Z");
        var week = new HealthOverviewWeek(now, ZoneId.of("UTC"));
        assertFalse(OplusMetricActivity.belongsToMetricDay(week, 6, week.boundary(6) - 1, now));
        assertFalse(OplusMetricActivity.belongsToMetricDay(week, 5, week.boundary(6), now));
        assertTrue(OplusMetricActivity.belongsToMetricDay(week, 6, week.boundary(6), now));
        assertTrue(OplusMetricActivity.belongsToMetricDay(week, 6, now, now));
        assertFalse(OplusMetricActivity.belongsToMetricDay(week, 6, now + 1, now));
    }

    @Test public void homeSleepRefreshKeyUsesOnlyDeviceAndCompletedSync() {
        var baseline = new OplusHomeActivity.SleepKey("band", 10);
        assertEquals(baseline, new OplusHomeActivity.SleepKey("band", 10));
        assertNotEquals(baseline, new OplusHomeActivity.SleepKey("band", 11));
        assertNotEquals(baseline, new OplusHomeActivity.SleepKey("other", 10));
    }

    @Test public void oldSyncCanRemainConnectedAndFutureTimestampIsNotOld() {
        long now = ms("2026-12-14T11:00:00Z");
        assertTrue(OplusHealthActivity.olderSync(now - 30 * 60_000L - 1, now));
        assertFalse(OplusHealthActivity.olderSync(now - 30 * 60_000L, now));
        assertFalse(OplusHealthActivity.olderSync(now + 1, now));
        assertFalse(OplusHealthActivity.olderSync(0, now));
        var connected = io.github.miam1ku.mibandoplusbridge.ui.BandConnectionStatus.CONNECTED;
        var waiting = io.github.miam1ku.mibandoplusbridge.ui.BandConnectionStatus.WAITING;
        assertTrue(OplusHealthActivity.syncAgeHint(connected).contains("当前已连接"));
        assertFalse(OplusHealthActivity.syncAgeHint(waiting).contains("当前已连接"));
    }

    @Test public void realtimeReadingsChangeRefreshKeyWithoutCompletingSync() {
        var before = new OplusHealthActivity.HealthSnapshot("band", 20, 100, 25, 70, 25);
        var reading = new OplusHealthActivity.HealthSnapshot("band", 20, 100, 25, 72, 30);
        var synced = new OplusHealthActivity.HealthSnapshot("band", 31, 100, 25, 72, 30);
        assertNotEquals(before, reading);
        assertFalse(reading.syncChangedSince(before));
        assertTrue(synced.syncChangedSince(reading));
        assertTrue(new OplusHealthActivity.HealthSnapshot("other", 20, 100, 25, 70, 25).syncChangedSince(before));
    }

    @Test public void latestHeartUsesNewerValidLiveSampleAndKeepsStoredOnTie() {
        long now = ms("2026-12-14T11:00:00Z");
        var stored = row("heart_rate", now - 1000, 70);
        assertTrue(OplusHealthActivity.preferLiveHeart(80, now, now, stored));
        assertFalse(OplusHealthActivity.preferLiveHeart(80, now - 1000, now, stored));
        assertFalse(OplusHealthActivity.preferLiveHeart(80, now - 1001, now, stored));
        assertFalse(OplusHealthActivity.preferLiveHeart(80, now + 1, now, null));
        assertFalse(OplusHealthActivity.preferLiveHeart(0, now, now, null));
    }

    @Test public void calendarRefreshOnlyHandlesSystemCalendarChanges() {
        assertTrue(LocalDayChanges.affectsCalendar(android.content.Intent.ACTION_DATE_CHANGED));
        assertTrue(LocalDayChanges.affectsCalendar(android.content.Intent.ACTION_TIME_CHANGED));
        assertTrue(LocalDayChanges.affectsCalendar(android.content.Intent.ACTION_TIMEZONE_CHANGED));
        assertFalse(LocalDayChanges.affectsCalendar(android.content.Intent.ACTION_TIME_TICK));
        assertFalse(LocalDayChanges.affectsCalendar(null));
    }

    @Test public void homeHeartLabelDistinguishesPreviousDayFromTodayAndRejectsFuture() {
        var zone = ZoneId.of("Asia/Shanghai");
        long now = ms("2026-12-14T16:02:00Z");
        assertEquals("最近心率 84 次/分（12-14 23:59）", OplusHomeActivity.recentHeartLabel(
                84, ms("2026-12-14T15:59:00Z"), now, zone));
        assertEquals("最近心率 85 次/分（00:02）", OplusHomeActivity.recentHeartLabel(85, now, now, zone));
        assertEquals("", OplusHomeActivity.recentHeartLabel(85, now + 1, now, zone));
        assertEquals("", OplusHomeActivity.recentHeartLabel(85, 0, now, zone));
        assertEquals("", OplusHomeActivity.recentHeartLabel(0, now, now, zone));
    }

    @Test public void lateYesterdayAndEarlyTodayOccupyDifferentSlots() {
        var week = new HealthOverviewWeek(ms("2026-12-14T00:02:00Z"), ZoneId.of("UTC"));
        var trend = week.peaks(List.of(
                row("heart_rate", ms("2026-12-13T23:58:00Z"), 92),
                row("heart_rate", ms("2026-12-14T00:01:00Z"), 70),
                row("heart_rate", ms("2026-12-15T00:01:00Z"), 200)));
        assertEquals(List.of("12/8", "12/9", "12/10", "12/11", "12/12", "12/13", "12/14"), week.labels());
        assertEquals(List.of("—", "—", "—", "—", "—", "92", "70"), trend.valueLabels());
    }

    @Test public void daylightSavingDayUsesLocalMidnights() {
        var week = new HealthOverviewWeek(ms("2026-03-09T16:00:00Z"), ZoneId.of("America/New_York"));
        assertEquals(23 * 3_600_000L, week.boundary(6) - week.boundary(5));
        assertEquals(5, week.index(week.boundary(6) - 1));
        assertEquals(6, week.index(week.boundary(6)));
        assertEquals(-1, week.index(week.boundary(7)));
    }

    @Test public void mergesStepSourcesPerDayWithoutCountingTwiceOrInventingZeroes() {
        var week = new HealthOverviewWeek(ms("2026-12-14T11:00:00Z"), ZoneId.of("UTC"));
        var trend = week.steps(List.of(row("steps_interval", week.boundary(4), 100),
                        row("steps_interval", week.boundary(4) + 60_000, 90),
                        row("steps_interval", week.boundary(6), 75)),
                List.of(row("steps_day", week.boundary(2), 200),
                        row("steps_day", week.boundary(4), 185),
                        row("steps_day", week.boundary(5), 0)), 80);
        assertEquals(List.of("—", "—", "200", "—", "190", "0", "80"), trend.valueLabels());
        assertTrue(trend.hasData());
        assertFalse(week.steps(List.of(), List.of(), -1).hasData());
        assertEquals("0", week.steps(List.of(), List.of(), 0).valueLabels().get(6));
    }

    @Test public void liveStepsRequireSameLocalDateAndAnActualSample() {
        var zone = ZoneId.of("Asia/Shanghai");
        long now = ms("2026-12-13T16:02:00Z");
        assertEquals(-1L, BandStateRepository.stepsForLocalDay(3570, ms("2026-12-13T15:59:59Z"), now, zone));
        assertEquals(0L, BandStateRepository.stepsForLocalDay(0, ms("2026-12-13T16:00:00Z"), now, zone));
        assertEquals(-1L, BandStateRepository.stepsForLocalDay(0, 0, now, zone));
        assertEquals(-1L, BandStateRepository.stepsForLocalDay(7, now + 1, now, zone));
    }

    private static long ms(String time) { return Instant.parse(time).toEpochMilli(); }

    private static HealthRecord row(String kind, long at, int value) {
        return new HealthRecord(kind + at, "band", kind, at, at + 60_000,
                value, null, 1, "UTC", "continuous", false);
    }
}
