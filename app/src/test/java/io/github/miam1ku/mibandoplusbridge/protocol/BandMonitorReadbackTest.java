// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.protocol;

import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto;
import org.junit.Test;
import static org.junit.Assert.*;

public class BandMonitorReadbackTest {
    @Test public void allGettersSendNoHealthPayload() {
        for (var monitor : BandMonitorReadback.values()) {
            assertArrayEquals(new byte[]{8, 8, 16, (byte) monitor.subtype}, monitor.query().toByteArray());
            assertFalse(monitor.query().hasHealth());
        }
    }

    @Test public void separatesMissingFieldsFromExplicitOffAndSleepOnly() {
        var health = XiaomiProto.Health.newBuilder().setSpo2(XiaomiProto.SpO2.newBuilder().setUnknown1(1));
        for (var monitor : BandMonitorReadback.values()) assertTrue(monitor.describe(health.build()).isEmpty());
        health.setSpo2(XiaomiProto.SpO2.newBuilder().setMode(XiaomiProto.Spo2Mode.SPO2_MODE_SLEEP_ONLY));
        health.setStress(XiaomiProto.Stress.newBuilder().setAllDayTracking(false));
        assertEquals("仅睡眠", BandMonitorReadback.SPO2.describe(health.build()).orElseThrow());
        assertEquals("关闭", BandMonitorReadback.STRESS.describe(health.build()).orElseThrow());
    }

    @Test public void spo2EditsKeepTheOtherSettingsAndPresence() {
        var alarm = XiaomiProto.Spo2AlarmLow.newBuilder().setAlarmLowEnabled(false).setAlarmLowThreshold(85);
        var baseline = XiaomiProto.Health.newBuilder().setSpo2(XiaomiProto.SpO2.newBuilder()
                .setUnknown1(1).setMode(XiaomiProto.Spo2Mode.SPO2_MODE_SLEEP_ONLY).setAlarmLow(alarm)).build();
        var threshold = BandMonitorReadback.withSpo2Threshold(baseline, 90);
        assertEquals(baseline.getSpo2().toBuilder().setAlarmLow(alarm.setAlarmLowThreshold(90)).build(),
                threshold.getSpo2());
        var turnedOff = BandMonitorReadback.SPO2.withEnabled(baseline, false);
        assertEquals(baseline.getSpo2().getAlarmLow(), turnedOff.getSpo2().getAlarmLow());
        assertEquals(9, BandMonitorReadback.SPO2.write(turnedOff).getSubtype());
        assertNotEquals(turnedOff, baseline);
    }

    @Test public void sleepOnlyRoundTripsAndDoesNotOverwriteOtherFields() {
        var initial = XiaomiProto.SpO2.newBuilder().setUnknown1(1)
                .setMode(XiaomiProto.Spo2Mode.SPO2_MODE_ALL_DAY)
                .setAlarmLow(XiaomiProto.Spo2AlarmLow.newBuilder().setAlarmLowEnabled(true).setAlarmLowThreshold(90));
        var baseline = XiaomiProto.Health.newBuilder().setSpo2(initial).build();
        var target = XiaomiProto.Spo2Mode.SPO2_MODE_SLEEP_ONLY;
        var changed = BandMonitorReadback.withSpo2Mode(baseline, target);
        assertEquals(initial.setMode(target).build(), changed.getSpo2());
        assertEquals("仅睡眠", BandMonitorReadback.SPO2.describe(changed).orElseThrow());
        assertEquals(changed, BandMonitorReadback.SPO2.write(changed).getHealth());
        assertEquals(baseline, BandMonitorReadback.withSpo2Mode(changed, baseline.getSpo2().getMode()));
        assertThrows(IllegalArgumentException.class, () -> BandMonitorReadback.withSpo2Mode(
                XiaomiProto.Health.getDefaultInstance(), target));
    }

    @Test public void choicesFollowReportedIntervalAndAllDayCapability() {
        var off = XiaomiProto.Spo2Mode.SPO2_MODE_OFF;
        var sleep = XiaomiProto.Spo2Mode.SPO2_MODE_SLEEP_ONLY;
        var allDay = XiaomiProto.Spo2Mode.SPO2_MODE_ALL_DAY;
        var config = XiaomiProto.SpO2.newBuilder().setMode(off);
        assertEquals(java.util.List.of(off), BandMonitorReadback.spo2Choices(config.build()));
        assertEquals(java.util.List.of(off, allDay), BandMonitorReadback.spo2Choices(config.setUnknown1(1).build()));
        assertEquals(java.util.List.of(off, sleep, allDay), BandMonitorReadback.spo2Choices(config.setInterval(10).build()));
    }

    @Test public void alarmOffRetainsThresholdAndSettingThresholdEnablesAlarm() {
        var alarm = XiaomiProto.Spo2AlarmLow.newBuilder().setAlarmLowEnabled(true).setAlarmLowThreshold(85).build();
        var spo2 = XiaomiProto.SpO2.newBuilder().setMode(XiaomiProto.Spo2Mode.SPO2_MODE_ALL_DAY)
                .setAlarmLow(alarm).setInterval(10).build();
        var baseline = XiaomiProto.Health.newBuilder().setSpo2(spo2).build();
        var off = BandMonitorReadback.withSpo2Alarm(baseline, 0);
        assertEquals(spo2.toBuilder().setAlarmLow(alarm.toBuilder().setAlarmLowEnabled(false)).build(), off.getSpo2());
        assertEquals(baseline, BandMonitorReadback.withSpo2Alarm(off, 85));
        assertThrows(IllegalArgumentException.class, () -> BandMonitorReadback.withSpo2Alarm(baseline, 75));
    }

    @Test public void standingEditPreservesDndAndStressEditPreservesRelaxReminder() {
        var time = XiaomiProto.HourMinute.newBuilder().setHour(9).setMinute(0).build();
        var standing = XiaomiProto.StandingReminder.newBuilder().setEnabled(true).setStart(time).setEnd(time)
                .setDnd(true).setDndStart(time).setDndEnd(time).build();
        var stress = XiaomiProto.Stress.newBuilder().setAllDayTracking(true)
                .setRelaxReminder(XiaomiProto.RelaxReminder.newBuilder().setEnabled(true).setUnknown2(0)).build();
        var baseline = XiaomiProto.Health.newBuilder().setStandingReminder(standing).setStress(stress).build();
        var window = BandMonitorReadback.withStandingWindow(baseline, 8, 0, 20, 0);
        assertEquals(standing.toBuilder().setStart(time.toBuilder().setHour(8))
                .setEnd(time.toBuilder().setHour(20)).build(), window.getStandingReminder());
        assertFalse(window.hasStress());
        assertEquals(13, BandMonitorReadback.STANDING.write(window).getSubtype());
        var stressOff = BandMonitorReadback.STRESS.withEnabled(baseline, false);
        assertEquals(stress.toBuilder().setAllDayTracking(false).build(), stressOff.getStress());
        assertEquals(15, BandMonitorReadback.STRESS.write(stressOff).getSubtype());
    }

    @Test public void blocksEditsWithoutKnownBaseState() {
        assertThrows(IllegalArgumentException.class, () -> BandMonitorReadback.STRESS.withEnabled(
                XiaomiProto.Health.getDefaultInstance(), true));
        var incomplete = XiaomiProto.Health.newBuilder().setStandingReminder(
                XiaomiProto.StandingReminder.newBuilder().setEnabled(false)).build();
        assertThrows(IllegalArgumentException.class, () -> BandMonitorReadback.withStandingWindow(incomplete, 9, 0, 21, 0));
    }
}
