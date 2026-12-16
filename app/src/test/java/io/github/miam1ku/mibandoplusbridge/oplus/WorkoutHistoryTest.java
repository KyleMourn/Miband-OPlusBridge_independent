// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.oplus;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import io.github.miam1ku.mibandoplusbridge.data.HealthRecord;
import io.github.miam1ku.mibandoplusbridge.protocol.SportGpsParser;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public final class WorkoutHistoryTest {
    private static final String DEVICE = "band";
    private static final long START = 1_700_000_000_000L;
    private static final long END = START + 600_000L;

    @Test
    public void historyOnlyListsRecentSummariesNewestFirstAndLimitsResults() {
        List<HealthRecord> records = new ArrayList<>();
        records.add(session(START - 1, 2, 1200, 360));
        records.add(session(END, 2, 1200, 360));
        records.add(track(DEVICE, START, 30, 120, 31, 120));
        for (int i = 0; i <= WorkoutHistory.LIMIT; i++) {
            records.add(session(START + i, 2, 1200, 360));
        }
        var recent = WorkoutHistory.recent(records, START, END);
        assertEquals(WorkoutHistory.LIMIT, recent.size());
        assertEquals(START + WorkoutHistory.LIMIT, recent.get(0).startMs);
        assertEquals(START + 1, recent.get(recent.size() - 1).startMs);
    }

    @Test
    public void averagePaceUsesRecordedMovingTimeAndDistanceForFootWorkouts() {
        assertEquals(Integer.valueOf(300), WorkoutHistory.averagePace(session(START, 2, 1200, 360)));
        assertEquals(Integer.valueOf(301), WorkoutHistory.averagePace(session(START, 19, 1197, 360)));
        assertNull(WorkoutHistory.averagePace(session(START, 3, 1200, 360)));
        assertNull(WorkoutHistory.averagePace(session(START, 2, 0, 360)));
        assertNull(WorkoutHistory.averagePace(session(START, 2, null, 360)));
        assertNull(WorkoutHistory.averagePace(session(START, 2, 1200, null)));
        assertNull(WorkoutHistory.averagePace(session(START, 2, 1200, 1)));
    }

    @Test
    public void routeUsesOnlyUniqueSameDeviceSameStartTrackAndIgnoresTheDummyPoint() {
        var summary = session(START, 2, 1200, 360);
        var wrongDevice = track("other", START, 30, 120, 31, 120);
        var overlapping = track(DEVICE, START + 1_000, 30, 120, 31, 120);
        var correct = track(DEVICE, START, 30, 120, 31, 120);
        assertTrue(WorkoutHistory.route(summary, List.of(wrongDevice, overlapping)).isEmpty());
        assertEquals(List.of(new WorkoutHistory.Point(0, 0), new WorkoutHistory.Point(0, 1)),
                WorkoutHistory.route(summary, List.of(wrongDevice, overlapping, correct)));
        assertTrue(WorkoutHistory.route(summary, List.of(correct, correct)).isEmpty());
    }

    @Test
    public void routeRejectsInvalidFixesCountTimestampsAndAnUnmovingTrack() {
        var summary = session(START, 2, 1200, 360);
        var invalidFix = track(DEVICE, START, 30, 120, 91, 120);
        var nan = track(DEVICE, START, 30, 120, 31, Double.NaN);
        var invalidCount = rawTrack(DEVICE, START, 3, track(DEVICE, START, 30, 120, 31, 120).track);
        var invalidTime = rawTrack(DEVICE, START, 2, track(DEVICE, START, 30, 120, 31, 120).track
                .replace(Long.toString(START + 300_000L), Long.toString(START - 1000L)));
        var stationary = track(DEVICE, START, 30, 120, 30, 120);
        for (HealthRecord row : List.of(invalidFix, nan, invalidCount, invalidTime, stationary)) {
            assertTrue(WorkoutHistory.route(summary, List.of(row)).isEmpty());
        }
    }

    @Test
    public void routeProjectsNeighbouringFixesAcrossTheDateline() {
        var summary = session(START, 3, 1200, 360);
        var crossing = track(DEVICE, START, 0, 179.99, 0, -179.99);
        var route = WorkoutHistory.route(summary, List.of(crossing));
        assertEquals(2, route.size());
        assertEquals(0.02, route.get(1).east(), 0.000001);
        assertEquals(0, route.get(1).north(), 0.000001);
    }

    private static HealthRecord session(long start, int mode, Integer distance, Integer duration) {
        return new HealthRecord("session:" + start, DEVICE, "sport_session", start, start + 600_000L,
                mode, null, 1, null, "continuous", false, null, distance, null, null, null, duration, null, null);
    }

    private static HealthRecord track(String device, long start, double firstLat, double firstLon,
            double secondLat, double secondLon) {
        return rawTrack(device, start, 2, SportGpsParser.payload(List.of(
                new double[] {firstLat, firstLon, start}, new double[] {secondLat, secondLon, start + 300_000L})));
    }

    private static HealthRecord rawTrack(String device, long start, int pointCount, String payload) {
        return new HealthRecord("track:" + start, device, "sport_track", start, start + 300_000L,
                pointCount, null, 1, null, "continuous", false, null, null, null, null, null, null, null, payload);
    }
}
