// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.protocol;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto;

/** Read-only interpretation of the hand-written protocol for stored vibration patterns. */
public final class BandCustomVibrationSnapshot {
    private BandCustomVibrationSnapshot() {}

    public static XiaomiProto.VibrationPatterns fromQueryReply(XiaomiProto.Command reply) {
        if (reply.getType() != 2 || reply.getSubtype() != 46 || reply.getStatus() != 0
                || !reply.hasSystem() || !reply.getSystem().hasVibrationPatterns()
                || reply.getSystem().getVibrationPatterns().getNotificationTypeCount() == 0) {
            // A write echo can contain a pattern list but no assignment table.
            throw new IllegalStateException("VIBRATION_PATTERNS_UNAVAILABLE");
        }
        return reply.getSystem().getVibrationPatterns();
    }

    /** The assignment table in the measured Band 10 Ceramic 2/46 response includes these types. */
    public static boolean hasCompleteBand10Assignments(XiaomiProto.VibrationPatterns patterns) {
        var types = new HashSet<Integer>();
        for (var row : patterns.getNotificationTypeList()) {
            if (!row.hasNotificationType() || row.getNotificationType() == 0 || !row.hasPreset()
                    || !types.add(row.getNotificationType())) return false;
        }
        return types.containsAll(List.of(1, 2, 3, 4, 5, 7, 8));
    }

    /** Model-specific IDs from Gadgetbridge MiBand10Coordinator (0 is always the default). */
    public static boolean isBand10Protected(int id) {
        return id == 0 || (id >= 250 && id <= 255);
    }

    public static boolean hasUniqueId(XiaomiProto.VibrationPatterns patterns, int id) {
        int matches = 0;
        for (var row : patterns.getCustomVibrationPatternList()) {
            if (row.hasId() && row.getId() == id && ++matches > 1) return false;
        }
        return matches == 1;
    }

    /** Report only explicit links; no matching row in a partial response does not prove non-use. */
    public static List<Integer> reportedAssignments(XiaomiProto.VibrationPatterns patterns, int id) {
        var result = new ArrayList<Integer>();
        for (var row : patterns.getNotificationTypeList()) {
            if (row.hasNotificationType() && row.hasPreset() && row.getPreset() == id
                    && !result.contains(row.getNotificationType())) result.add(row.getNotificationType());
        }
        return List.copyOf(result);
    }
}
