// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.oplus;

import static org.junit.Assert.*;

import io.github.miam1ku.mibandoplusbridge.data.HealthRecord;
import io.github.miam1ku.mibandoplusbridge.hook.OHealthSleepPlan;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import org.junit.Test;

public class SleepOverviewTest {
    private static final ZoneId UTC = ZoneId.of("UTC");
    private static final LocalDate FIRST = LocalDate.of(2026, 12, 8);

    @Test public void primarySleepUsesItsStageRecordsEvenWhenNapIsLater() {
        var main = record("sleep_interval", "02:00", "07:30", null);
        var stage = record("sleep_stage", "02:00", "07:30", 3);
        var nap = record("sleep_interval", "14:00", "14:30", null);
        var week = SleepOverview.week(OHealthSleepPlan.nights(List.of(main, nap, stage), UTC), FIRST);
        var night = SleepOverview.preferred(week.get(0));
        assertEquals(main.endMs, night.wakeMs());
        assertEquals(330, night.lightMinutes());
        assertEquals(0, night.deepMinutes());
        assertTrue(SleepOverview.hasStages(night));
        assertFalse(SleepOverview.includesUnstaged(night));
        assertEquals(360, week.get(0).sleepMinutes());
    }

    @Test public void unstagedSleepKeepsDurationButHasNoMeasuredStage() {
        var main = record("sleep_interval", "02:00", "07:30", null);
        var week = SleepOverview.week(OHealthSleepPlan.nights(List.of(main), UTC), FIRST);
        var night = SleepOverview.preferred(week.get(0));
        assertEquals(330, night.sleepMinutes());
        assertFalse(SleepOverview.hasStages(night));
        assertTrue(SleepOverview.includesUnstaged(night));
    }

    @Test public void explicitUnstagedPortionsRemainDistinguishableFromMeasuredStages() {
        var main = record("sleep_interval", "02:00", "07:30", null);
        var light = record("sleep_stage", "02:00", "04:00", 3);
        var unknown = record("sleep_stage", "04:00", "07:30", 6);
        var week = SleepOverview.week(OHealthSleepPlan.nights(List.of(main, light, unknown), UTC), FIRST);
        var night = SleepOverview.preferred(week.get(0));
        assertTrue(SleepOverview.hasStages(night));
        assertTrue(SleepOverview.includesUnstaged(night));
        assertEquals(120, night.lightMinutes());
        assertEquals(330, night.sleepMinutes());
    }

    @Test public void weekUsesSleepDayBoundaryAtEightPm() {
        assertEquals(FIRST, SleepOverview.firstDay(ms("19:59"), UTC));
        assertEquals(FIRST.plusDays(1), SleepOverview.firstDay(ms("20:00"), UTC));
    }

    @Test public void trendRetainsEveryDayAndMarksMissingAsUnknown() {
        var sample = record("sleep_interval", "02:00", "07:30", null);
        var days = SleepOverview.week(OHealthSleepPlan.nights(List.of(sample), UTC), FIRST);
        var trend = SleepOverview.trend(days, FIRST);
        assertEquals(List.of("12/8", "12/9", "12/10", "12/11", "12/12", "12/13", "12/14"), trend.dates());
        assertEquals(List.of("—", "—", "—", "—", "—", "—", "5:30"), trend.durations());
        assertEquals(330f, trend.values().get(6), 0f);
    }

    private static HealthRecord record(String kind, String start, String end, Integer stage) {
        return new HealthRecord(kind + start, "band", kind, ms(start), ms(end), null, stage, 1,
                "UTC", stage == null ? "sleep" : "continuous", false);
    }

    private static long ms(String time) {
        return Instant.parse("2026-12-14T" + time + ":00Z").toEpochMilli();
    }
}
