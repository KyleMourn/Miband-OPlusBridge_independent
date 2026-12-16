// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.oplus;

import io.github.miam1ku.mibandoplusbridge.data.HealthRecord;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/** Shared calendar boundaries for loading, aggregating and labelling the health overview. */
final class HealthOverviewWeek {
    private final LocalDate firstDay;
    private final long[] boundaries = new long[8];

    HealthOverviewWeek(long nowMs, ZoneId zone) {
        firstDay = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate().minusDays(6);
        for (int i = 0; i < boundaries.length; i++) {
            boundaries[i] = firstDay.plusDays(i).atStartOfDay(zone).toInstant().toEpochMilli();
        }
    }

    long boundary(int day) { return boundaries[day]; }

    int index(long atMs) {
        for (int i = 0; i < 7; i++) {
            if (atMs >= boundaries[i] && atMs < boundaries[i + 1]) return i;
        }
        return -1;
    }

    List<String> labels() {
        List<String> result = new ArrayList<>(7);
        for (int i = 0; i < 7; i++) {
            LocalDate day = firstDay.plusDays(i);
            result.add(day.getMonthValue() + "/" + day.getDayOfMonth());
        }
        return result;
    }

    Trend peaks(List<HealthRecord> records) {
        float[] values = new float[7];
        boolean[] present = new boolean[7];
        add(records, values, present, false);
        return trend(values, present);
    }

    Trend steps(List<HealthRecord> minutes, List<HealthRecord> reports, long liveToday) {
        float[] totals = new float[7];
        boolean[] present = new boolean[7];
        add(minutes, totals, present, true);
        // Daily reports and minute sums describe the same steps, not separate activity.
        add(reports, totals, present, false);
        if (liveToday >= 0) {
            totals[6] = Math.max(totals[6], liveToday);
            present[6] = true;
        }
        return trend(totals, present);
    }

    private void add(List<HealthRecord> records, float[] values, boolean[] present, boolean sum) {
        for (HealthRecord record : records) {
            int day = index(record.startMs);
            if (day < 0) continue;
            float value = record.value.floatValue();
            values[day] = sum ? values[day] + value : Math.max(values[day], value);
            present[day] = true;
        }
    }

    private static Trend trend(float[] values, boolean[] present) {
        List<Float> points = new ArrayList<>(7);
        List<String> captions = new ArrayList<>(7);
        boolean hasData = false;
        for (int i = 0; i < 7; i++) {
            points.add(values[i]);
            captions.add(present[i] ? String.valueOf(Math.round(values[i])) : "—");
            hasData |= present[i];
        }
        return new Trend(points, captions, hasData);
    }

    record Trend(List<Float> values, List<String> valueLabels, boolean hasData) {}
}
