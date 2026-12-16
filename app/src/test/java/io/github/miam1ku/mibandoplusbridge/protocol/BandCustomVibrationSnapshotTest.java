// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.protocol;

import static org.junit.Assert.*;

import java.util.HexFormat;
import java.util.List;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto;
import org.junit.Test;

public class BandCustomVibrationSnapshotTest {
    private static XiaomiProto.Command measuredBand10Reply() throws Exception {
        // Existing ceramic Mi Band 10 frame from BandVibrationQueryTest.
        return XiaomiProto.Command.parseFrom(HexFormat.of().parseHex("0802102e2238b202350a0608011000180c0a0408021000"
                + "0a060803100018300a07080410fe0118030a04080510000a04080710000a040808100010322002"));
    }

    @Test public void measuredReplyIsCompleteEvenWithoutStoredPatterns() throws Exception {
        var reply = measuredBand10Reply();
        assertFalse(reply.hasStatus());  // A zero was not explicitly encoded by the firmware.
        var snapshot = BandCustomVibrationSnapshot.fromQueryReply(reply);
        assertEquals(0, snapshot.getCustomVibrationPatternCount());
        assertTrue(BandCustomVibrationSnapshot.hasCompleteBand10Assignments(snapshot));
        assertEquals(List.of(4), BandCustomVibrationSnapshot.reportedAssignments(snapshot, 254));
    }

    @Test public void patternOnlyEchoAndErrorCannotReplaceSnapshot() throws Exception {
        var reply = measuredBand10Reply();
        var echo = reply.toBuilder().setSystem(XiaomiProto.System.newBuilder()
                .setVibrationPatterns(XiaomiProto.VibrationPatterns.newBuilder()
                        .addCustomVibrationPattern(XiaomiProto.CustomVibrationPattern.newBuilder().setId(1)))).build();
        assertThrows(IllegalStateException.class, () -> BandCustomVibrationSnapshot.fromQueryReply(echo));
        assertThrows(IllegalStateException.class, () -> BandCustomVibrationSnapshot.fromQueryReply(
                reply.toBuilder().setStatus(1).build()));
        assertThrows(IllegalStateException.class, () -> BandCustomVibrationSnapshot.fromQueryReply(
                reply.toBuilder().setSubtype(58).build()));
    }

    @Test public void missingOrDuplicateAssignmentsCannotEnablePresetMutation() throws Exception {
        var snapshot = BandCustomVibrationSnapshot.fromQueryReply(measuredBand10Reply());
        assertFalse(BandCustomVibrationSnapshot.hasCompleteBand10Assignments(snapshot.toBuilder()
                .removeNotificationType(1).build()));
        assertFalse(BandCustomVibrationSnapshot.hasCompleteBand10Assignments(snapshot.toBuilder()
                .addNotificationType(snapshot.getNotificationType(1)).build()));
        assertFalse(BandCustomVibrationSnapshot.hasCompleteBand10Assignments(snapshot.toBuilder()
                .setNotificationType(1, snapshot.getNotificationType(1).toBuilder().clearPreset()).build()));
    }

    @Test public void onlyExplicitUniqueIdsCanLinkStoredEntries() {
        var item = XiaomiProto.CustomVibrationPattern.newBuilder().setId(7).setName("样例").build();
        var snapshot = XiaomiProto.VibrationPatterns.newBuilder().addCustomVibrationPattern(item)
                .addCustomVibrationPattern(item.toBuilder().clearId())
                .addNotificationType(XiaomiProto.VibrationNotificationType.newBuilder().setNotificationType(8).setPreset(7))
                .addNotificationType(XiaomiProto.VibrationNotificationType.newBuilder().setNotificationType(2))
                .build();
        assertTrue(BandCustomVibrationSnapshot.hasUniqueId(snapshot, 7));
        assertFalse(BandCustomVibrationSnapshot.hasUniqueId(snapshot, 0));
        assertFalse(BandCustomVibrationSnapshot.hasUniqueId(snapshot.toBuilder().addCustomVibrationPattern(item).build(), 7));
        assertEquals(List.of(8), BandCustomVibrationSnapshot.reportedAssignments(snapshot, 7));
        assertTrue(BandCustomVibrationSnapshot.reportedAssignments(snapshot, 0).isEmpty());
        assertTrue(BandCustomVibrationSnapshot.isBand10Protected(0));
        for (int id = 250; id <= 255; id++) assertTrue(BandCustomVibrationSnapshot.isBand10Protected(id));
        assertFalse(BandCustomVibrationSnapshot.isBand10Protected(249));
    }
}
