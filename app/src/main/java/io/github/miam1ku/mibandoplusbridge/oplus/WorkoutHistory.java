// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.oplus;

import io.github.miam1ku.mibandoplusbridge.data.HealthRecord;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Presentation rules for locally decoded workouts. No estimates for absent measurements. */
final class WorkoutHistory {
    static final int DAYS = 90;
    static final int LIMIT = 50;

    private WorkoutHistory() {}

    static List<HealthRecord> recent(List<HealthRecord> records, long start, long end) {
        return records.stream()
                .filter(row -> "sport_session".equals(row.kind) && row.startMs >= start && row.startMs < end)
                .sorted(Comparator.comparingLong((HealthRecord row) -> row.startMs).reversed()
                        .thenComparing(row -> row.recordId))
                .limit(LIMIT).toList();
    }

    static Integer averagePace(HealthRecord session) {
        // Pace per km is useful for on-foot workouts, not swimming, jumping, or general exercise.
        boolean onFoot = switch (session.value.intValue()) {
            case 1, 2, 10, 19, 36, 37, 506 -> true;
            default -> false;
        };
        if (!onFoot || session.duration == null || session.distance == null || session.distance <= 0) return null;
        long secondsPerKm = Math.round(session.duration * 1000d / session.distance);
        return secondsPerKm >= 30 && secondsPerKm <= 7200 ? (int) secondsPerKm : null;
    }

    /** Flat, local coordinates for drawing a route outline (not a basemap). */
    record Point(double east, double north) {}

    static List<Point> route(HealthRecord session, List<HealthRecord> records) {
        HealthRecord match = null;
        for (HealthRecord row : records) {
            // These files store separate summaries and tracks. Reject merely overlapping workouts.
            if (!"sport_track".equals(row.kind) || !session.deviceId.equals(row.deviceId)
                    || row.startMs != session.startMs || row.endMs > session.endMs) continue;
            if (match != null) return List.of();
            match = row;
        }
        if (match == null) return List.of();
        String[] fields = match.track.split(",", -1);
        // The stored format begins with field count 5 and a dummy all-zero point.
        if (fields.length != 6 + match.value.intValue() * 5
                || !match.track.startsWith("5,0,0,0,0,0,")) return List.of();
        List<Point> points = new ArrayList<>();
        double firstLat = 0, previousLon = 0, east = 0, scale = 1;
        long previousTime = match.startMs;
        boolean moved = false;
        try {
            for (int i = 6; i < fields.length; i += 5) {
                long time = Long.parseLong(fields[i]);
                double lat = Double.parseDouble(fields[i + 1]);
                double lon = Double.parseDouble(fields[i + 2]);
                if (time < previousTime || time > match.endMs || !Double.isFinite(lat) || !Double.isFinite(lon)
                        || Math.abs(lat) > 90 || Math.abs(lon) > 180 || lat == 0 && lon == 0) return List.of();
                if (points.isEmpty()) {
                    firstLat = lat;
                    scale = Math.cos(Math.toRadians(firstLat));
                } else {
                    // Keep neighbouring fixes together when the device crosses ±180° longitude.
                    double delta = lon - previousLon;
                    east += (delta > 180 ? delta - 360 : delta < -180 ? delta + 360 : delta) * scale;
                }
                double north = lat - firstLat;
                moved |= east != 0 || north != 0;
                points.add(new Point(east, north));
                previousLon = lon;
                previousTime = time;
            }
        } catch (NumberFormatException invalid) {
            return List.of();
        }
        return moved ? List.copyOf(points) : List.of();
    }
}
