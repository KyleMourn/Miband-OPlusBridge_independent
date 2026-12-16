// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.protocol;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto;
import org.junit.Test;

public class BandHeartRateQueryTest {
    @Test public void getterDoesNotSendAnySettingValues() {
        assertArrayEquals(new byte[]{8, 8, 16, 10}, BandHealthConfigCommand.heartRateQuery().toByteArray());
    }

    @Test public void intervalWriterChangesExactlyOneFieldIncludingUnknownFieldPreservation() throws Exception {
        var baseline = XiaomiProto.HeartRate.parseFrom(java.util.HexFormat.of().parseHex(
                "08001000180020642a020801380142040800103248025001"));
        var command = BandHealthConfigCommand.heartRateInterval(baseline, 10);
        assertEquals(11, command.getSubtype());
        assertArrayEquals(java.util.HexFormat.of().parseHex("0800100a180020642a020801380142040800103248025001"),
                command.getHealth().getHeartRate().toByteArray());
        assertThrows(IllegalArgumentException.class, () -> BandHealthConfigCommand.heartRateInterval(
                baseline.toBuilder().clearHeartRateAlarmLow().build(), 10));
    }

    @Test public void alarmTogglesPreserveThresholdsAndUnknownFields() throws Exception {
        var hex = java.util.HexFormat.of();
        var base = XiaomiProto.HeartRate.parseFrom(hex.parseHex("08001000180020642a020801380142040800103248025001"));
        var high = BandHealthConfigCommand.heartRateAlert(base, BandHealthConfigCommand.HeartRateAlert.HIGH, true);
        var low = BandHealthConfigCommand.heartRateAlert(base, BandHealthConfigCommand.HeartRateAlert.LOW, true);
        assertEquals(11, high.getSubtype());
        assertEquals(11, low.getSubtype());
        assertArrayEquals(hex.parseHex("08001000180120642a020801380142040800103248025001"),
                high.getHealth().getHeartRate().toByteArray());
        assertArrayEquals(hex.parseHex("08001000180020642a020801380142040801103248025001"),
                low.getHealth().getHeartRate().toByteArray());
        assertThrows(IllegalArgumentException.class, () -> BandHealthConfigCommand.withHeartRateAlert(
                base.toBuilder().clearAlarmHighThreshold().build(), BandHealthConfigCommand.HeartRateAlert.HIGH, true));
    }

    @Test public void thresholdWritesPreserveAlertFlagsAndRejectUnsupportedChoices() throws Exception {
        var hex = java.util.HexFormat.of();
        var base = XiaomiProto.HeartRate.parseFrom(hex.parseHex("08001000180020642a020801380142040801103248025001"));
        var highEnabled = base.toBuilder().setAlarmHighEnabled(true).build();
        var high = BandHealthConfigCommand.heartRateThreshold(highEnabled, BandHealthConfigCommand.HeartRateAlert.HIGH, 110);
        var low = BandHealthConfigCommand.heartRateThreshold(base, BandHealthConfigCommand.HeartRateAlert.LOW, 45);
        assertArrayEquals(hex.parseHex("080010001801206e2a020801380142040801103248025001"),
                high.getHealth().getHeartRate().toByteArray());
        assertArrayEquals(hex.parseHex("08001000180020642a020801380142040801102d48025001"),
                low.getHealth().getHeartRate().toByteArray());
        assertThrows(IllegalArgumentException.class, () -> BandHealthConfigCommand.heartRateThreshold(
                base, BandHealthConfigCommand.HeartRateAlert.LOW, 55));
        assertThrows(IllegalArgumentException.class, () -> BandHealthConfigCommand.heartRateThreshold(
                base, BandHealthConfigCommand.HeartRateAlert.HIGH, 110));
    }
}
