// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.protocol;

import static org.junit.Assert.*;
import java.util.HexFormat;
import java.util.List;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto;
import org.junit.Test;

public class BandVibrationQueryTest {
    @Test public void queryUsesHardwareVerifiedEnvelope() {
        assertArrayEquals(HexFormat.of().parseHex("0802102e2200"),
                BandSystemSettingsCommand.vibrationQuery().toByteArray());
    }

    @Test public void retainsExplicitDefaultAndUnknownPresetFromBand10() throws Exception {
        var bytes = HexFormat.of().parseHex("0802102e2238b202350a0608011000180c0a0408021000"
                + "0a060803100018300a07080410fe0118030a04080510000a04080710000a040808100010322002");
        var command = XiaomiProto.Command.parseFrom(bytes);
        var patterns = command.getSystem().getVibrationPatterns();
        assertEquals(List.of(1, 2, 3, 4, 5, 7, 8), patterns.getNotificationTypeList().stream()
                .map(XiaomiProto.VibrationNotificationType::getNotificationType).toList());
        assertTrue(patterns.getNotificationType(0).hasPreset());
        assertEquals(0, patterns.getNotificationType(0).getPreset());
        assertEquals(254, patterns.getNotificationType(3).getPreset());
        assertEquals(0, patterns.getCustomVibrationPatternCount());
        assertEquals(254, BandSystemSettingsCommand.notificationVibrationPreset(patterns).orElseThrow());
    }

    @Test public void writeAllowsOnlyKnownApplicationPresetsAndEncodesExplicitZero() {
        assertArrayEquals(HexFormat.of().parseHex("0802102f2207ba020408041000"),
                BandSystemSettingsCommand.notificationVibrationPreset(0).toByteArray());
        assertArrayEquals(HexFormat.of().parseHex("0802102f2208ba0205080410fe01"),
                BandSystemSettingsCommand.notificationVibrationPreset(254).toByteArray());
        assertThrows(IllegalArgumentException.class, () -> BandSystemSettingsCommand.notificationVibrationPreset(1));
    }

    @Test public void callPresetWritePreservesOtherAssignmentsAndUnknownFields() throws Exception {
        var before = XiaomiProto.Command.parseFrom(HexFormat.of().parseHex("0802102e2238b202350a0608011000180c0a0408021000"
                + "0a060803100018300a07080410fe0118030a04080510000a04080710000a040808100010322002"))
                .getSystem().getVibrationPatterns();
        assertArrayEquals(HexFormat.of().parseHex("0802102f2208ba0205080110fe01"),
                BandSystemSettingsCommand.vibrationPreset(1, 254).toByteArray());
        var expected = BandSystemSettingsCommand.withVibrationPreset(before, 1, 254);
        assertEquals(before.getNotificationType(0).toBuilder().setPreset(254).build(), expected.getNotificationType(0));
        assertEquals(before, BandSystemSettingsCommand.withVibrationPreset(expected, 1, 0));
        assertThrows(IllegalArgumentException.class, () -> BandSystemSettingsCommand.withVibrationPreset(before, 3, 254));
        assertThrows(IllegalArgumentException.class, () -> BandSystemSettingsCommand.withVibrationPreset(
                before.toBuilder().addNotificationType(before.getNotificationType(0)).build(), 1, 254));
    }
}
