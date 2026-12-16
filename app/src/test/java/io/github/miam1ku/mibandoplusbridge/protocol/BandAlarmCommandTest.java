// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.protocol;

import org.junit.Test;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto;
import static org.junit.Assert.*;

public final class BandAlarmCommandTest {
    @Test public void createUsesDisabledOnceAndRequiresKnownFreeCapacity() {
        var baseline = XiaomiProto.Alarms.newBuilder().setMaxAlarms(2).build();
        var command = BandAlarmCommand.createDisabledAlarm(baseline, 23, 47);
        assertEquals(17, command.getType());
        assertEquals(1, command.getSubtype());
        var request = command.getSchedule().getCreateAlarm();
        assertTrue(request.hasEnabled());
        assertFalse(request.getEnabled());
        assertEquals(0, request.getRepeatMode());
        assertEquals(2, request.getSmart());
        assertEquals(47, request.getTime().getMinute());
        assertThrows(IllegalArgumentException.class, () -> BandAlarmCommand.createDisabledAlarm(baseline, 24, 0));
        assertThrows(IllegalArgumentException.class, () -> BandAlarmCommand.createDisabledAlarm(
                baseline.toBuilder().clearMaxAlarms().build(), 23, 47));
    }

    @Test public void createAndDeleteRequireExactPreservationOfExistingRows() {
        var baseline = XiaomiProto.Alarms.newBuilder().setMaxAlarms(2).build();
        var details = BandAlarmCommand.createDisabledAlarm(baseline, 23, 47).getSchedule().getCreateAlarm();
        var old = XiaomiProto.Alarm.newBuilder().setId(0).setAlarmDetails(details).build();
        baseline = baseline.toBuilder().addAlarm(old).build();
        var created = XiaomiProto.Alarm.newBuilder().setId(9).setAlarmDetails(details.toBuilder().setRepeatFlags(0)).build();
        var after = baseline.toBuilder().addAlarm(created).build();
        assertEquals(created, BandAlarmCommand.createdAlarm(baseline, after, details));
        assertNull(BandAlarmCommand.createdAlarm(baseline, after.toBuilder().setAlarm(0,
                old.toBuilder().setAlarmDetails(details.toBuilder().setEnabled(true))).build(), details));
        assertFalse(BandAlarmCommand.canCreateAlarm(after));
        assertFalse(BandAlarmCommand.canDeleteAlarm(after, old));
        var delete = BandAlarmCommand.deleteDisabledAlarm(after, created);
        assertEquals(4, delete.getSubtype());
        assertEquals(java.util.List.of(9), delete.getSchedule().getDeleteAlarm().getIdList());
        assertTrue(BandAlarmCommand.deletedAlarm(after, created, baseline));
        assertFalse(BandAlarmCommand.deletedAlarm(after, created, baseline.toBuilder().clearAlarm().build()));
        assertFalse(BandAlarmCommand.canDeleteAlarm(after.toBuilder().addAlarm(created).build(), created));
    }

    @Test public void onlySuccessfulDismissAndSnoozeArePhoneActions() {
        var dismiss = BandAlarmCommand.operation(1, 7, -1, "");
        assertEquals(new BandAlarmCommand.PhoneAlarmAction(1, 7), BandAlarmCommand.phoneAlarmAction(dismiss));
        assertEquals(new BandAlarmCommand.PhoneAlarmAction(2, 0),
                BandAlarmCommand.phoneAlarmAction(BandAlarmCommand.operation(2, 0, -1, "")));
        assertNull(BandAlarmCommand.phoneAlarmAction(BandAlarmCommand.operation(0, 7, -1, "")));
        assertNull(BandAlarmCommand.phoneAlarmAction(dismiss.toBuilder().setStatus(3).build()));
        assertNull(BandAlarmCommand.phoneAlarmAction(dismiss.toBuilder().setSubtype(2).build()));
        var operation = dismiss.getSchedule().getPhoneAlarmOperation().toBuilder();
        var unknown = dismiss.getSchedule().toBuilder();
        assertNull(BandAlarmCommand.phoneAlarmAction(dismiss.toBuilder().setSchedule(unknown
                .setPhoneAlarmOperation(operation.setPhoneAlarm(XiaomiProto.PhoneAlarmTarget.newBuilder().setId(-1)))).build()));
        assertEquals(new BandAlarmCommand.PhoneAlarmAction(1, -1), BandAlarmCommand.phoneAlarmAction(dismiss.toBuilder()
                .setSchedule(unknown.setPhoneAlarmOperation(operation.clearPhoneAlarm())).build()));
    }

    @Test public void repeatReadbackOnlyNormalizesZeroMaskForEditedNonWeeklyAlarm() {
        var details = XiaomiProto.AlarmDetails.newBuilder().setRepeatMode(0).setEnabled(false);
        var alarm = XiaomiProto.Alarm.newBuilder().setId(1).setAlarmDetails(details);
        var expected = XiaomiProto.Alarms.newBuilder().addAlarm(alarm).build();
        var explicit = expected.toBuilder().setAlarm(0, alarm.setAlarmDetails(details.setRepeatFlags(0))).build();
        assertFalse(BandAlarmCommand.sameAlarms(expected, explicit));
        assertTrue(BandAlarmCommand.sameAlarmRepeatReadback(expected, explicit, 1));
        assertFalse(BandAlarmCommand.sameAlarmRepeatReadback(expected, explicit, 2));
        var enabled = explicit.toBuilder().setAlarm(0, alarm.setAlarmDetails(details.setEnabled(true))).build();
        assertFalse(BandAlarmCommand.sameAlarmRepeatReadback(expected, enabled, 1));
        var weekly = explicit.toBuilder().setAlarm(0, alarm.setAlarmDetails(details.setRepeatMode(5).setRepeatFlags(9))).build();
        var otherDay = explicit.toBuilder().setAlarm(0, alarm.setAlarmDetails(details.setRepeatFlags(1))).build();
        assertFalse(BandAlarmCommand.sameAlarmRepeatReadback(weekly, otherDay, 1));
    }

    @Test public void selectsWeekdaysAndRestoresNonWeeklyModeWithoutEnabling() {
        var details = XiaomiProto.AlarmDetails.newBuilder().setEnabled(false).setRepeatMode(0).setRepeatFlags(0)
                .setTime(XiaomiProto.HourMinute.newBuilder().setHour(6).setMinute(30)).setSmart(2);
        var once = XiaomiProto.Alarm.newBuilder().setId(1).setAlarmDetails(details).build();
        var list = XiaomiProto.Alarms.newBuilder().addAlarm(once).build();
        var weekly = BandAlarmCommand.editAlarmRepeat(list, once, 5, 65).getSchedule().getEditAlarm();
        assertEquals(once.toBuilder().setAlarmDetails(details.setRepeatMode(5).setRepeatFlags(65)).build(), weekly);
        assertEquals(once, BandAlarmCommand.editAlarmRepeat(list.toBuilder().setAlarm(0, weekly).build(), weekly, 0, 0)
                .getSchedule().getEditAlarm());
        for (int mask : new int[]{0, 128, -1}) {
            assertThrows(IllegalArgumentException.class, () -> BandAlarmCommand.editAlarmRepeat(list, once, 5, mask));
        }
        assertThrows(IllegalArgumentException.class, () -> BandAlarmCommand.editAlarmRepeat(list, once, 1, 1));
    }

    @Test public void repeatRoundTripPreservesTimeAndNeverEnablesAlarm() {
        var details = XiaomiProto.AlarmDetails.newBuilder().setEnabled(false).setRepeatMode(0).setRepeatFlags(0)
                .setTime(XiaomiProto.HourMinute.newBuilder().setHour(6).setMinute(30)).setSmart(2);
        var once = XiaomiProto.Alarm.newBuilder().setId(1).setAlarmDetails(details).build();
        var list = XiaomiProto.Alarms.newBuilder().addAlarm(once).build();
        var daily = BandAlarmCommand.toggleAlarmRepeat(list, once).getSchedule().getEditAlarm();
        assertEquals(once.toBuilder().setAlarmDetails(details.setRepeatMode(1)).build(), daily);
        assertEquals(once, BandAlarmCommand.toggleAlarmRepeat(list.toBuilder().setAlarm(0, daily).build(), daily)
                .getSchedule().getEditAlarm());
        var weekly = once.toBuilder().setAlarmDetails(details.setRepeatMode(5).setRepeatFlags(31)).build();
        var enabled = once.toBuilder().setAlarmDetails(details.setRepeatMode(0).setRepeatFlags(0).setEnabled(true)).build();
        for (var excluded : java.util.List.of(weekly, enabled)) {
            assertThrows(IllegalArgumentException.class, () -> BandAlarmCommand.toggleAlarmRepeat(
                    list.toBuilder().setAlarm(0, excluded).build(), excluded));
        }
    }

    @Test public void togglesOnlyEnabledFieldAndCanRestoreOriginal() {
        var details = XiaomiProto.AlarmDetails.newBuilder().setEnabled(false).setRepeatMode(0).setSmart(2)
                .setTime(XiaomiProto.HourMinute.newBuilder().setHour(6).setMinute(30));
        var off = XiaomiProto.Alarm.newBuilder().setId(1).setAlarmDetails(details).build();
        var list = XiaomiProto.Alarms.newBuilder().addAlarm(off).build();
        var cmd = BandAlarmCommand.toggleAlarm(list, off);
        assertEquals(2, cmd.getSubtype());
        var on = cmd.getSchedule().getEditAlarm();
        assertEquals(off.toBuilder().setAlarmDetails(details.setEnabled(true)).build(), on);
        assertEquals(off, BandAlarmCommand.toggleAlarm(list.toBuilder().setAlarm(0, on).build(), on)
                .getSchedule().getEditAlarm());
        var unknown = off.toBuilder().setAlarmDetails(off.getAlarmDetails().toBuilder().clearRepeatMode()).build();
        assertFalse(BandAlarmCommand.canToggleAlarm(list.toBuilder().setAlarm(0, unknown).build(), unknown));
        assertFalse(BandAlarmCommand.canToggleAlarm(list.toBuilder().addAlarm(off).build(), off));
    }

    @Test public void editChangesTimeOnlyAndRejectsEnabledOrAmbiguousEntries() {
        var time = XiaomiProto.HourMinute.newBuilder().setHour(6).setMinute(30);
        var details = XiaomiProto.AlarmDetails.newBuilder().setTime(time).setEnabled(false)
                .setRepeatMode(5).setRepeatFlags(65).setSmart(2);
        var item = XiaomiProto.Alarm.newBuilder().setId(3).setAlarmDetails(details).build();
        var baseline = XiaomiProto.Alarms.newBuilder().addAlarm(item).setMaxAlarms(10).build();
        var edit = BandAlarmCommand.editDisabledAlarmTime(baseline, item, 6, 35);
        assertEquals(17, edit.getType());
        assertEquals(2, edit.getSubtype());
        assertEquals(item.toBuilder().setAlarmDetails(details.setTime(time.setMinute(35))).build(),
                edit.getSchedule().getEditAlarm());
        assertThrows(IllegalArgumentException.class, () -> BandAlarmCommand.editDisabledAlarmTime(
                baseline.toBuilder().addAlarm(item).build(), item, 6, 35));
        var enabled = item.toBuilder().setAlarmDetails(item.getAlarmDetails().toBuilder().setEnabled(true)).build();
        assertThrows(IllegalArgumentException.class, () -> BandAlarmCommand.editDisabledAlarmTime(
                baseline.toBuilder().setAlarm(0, enabled).build(), enabled, 6, 35));
    }

    @Test public void ignoresFirmwareListOrderButStillDetectsChangedFields() {
        var first = XiaomiProto.Alarm.newBuilder().setId(0).build();
        var second = XiaomiProto.Alarm.newBuilder().setId(1).build();
        var expected = XiaomiProto.Alarms.newBuilder().setMaxAlarms(10).addAlarm(first).addAlarm(second).build();
        var reordered = expected.toBuilder().clearAlarm().addAlarm(second).addAlarm(first).build();
        assertTrue(BandAlarmCommand.sameAlarms(expected, reordered));
        assertFalse(BandAlarmCommand.sameAlarms(expected, reordered.toBuilder().setMaxAlarms(9).build()));
        assertFalse(BandAlarmCommand.sameAlarms(expected, reordered.toBuilder().setAlarm(0,
                second.toBuilder().setAlarmDetails(XiaomiProto.AlarmDetails.newBuilder().setEnabled(true))).build()));
        assertFalse(BandAlarmCommand.editableDisabledAlarm(expected, first));
    }

    @Test public void readBandAlarmsDoesNotSendAlarmOperations() {
        assertArrayEquals(new byte[] {8, 17, 16, 0}, BandAlarmCommand.bandAlarmsQuery().toByteArray());
    }

    @Test public void readViewPreservesWeeklyScheduleAndUnknownFields() {
        var alarm = nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.Alarm.newBuilder();
        assertEquals("时间待确认 · 状态待确认 · 重复方式待确认",
                io.github.miam1ku.mibandoplusbridge.ui.BandAlarmSummary.describe(alarm.build()));
        var details = nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.AlarmDetails.newBuilder()
                .setTime(nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.HourMinute.newBuilder()
                        .setHour(7).setMinute(5)).setEnabled(false).setRepeatMode(5).setRepeatFlags(65);
        assertEquals("07:05 · 关闭 · 周一日",
                io.github.miam1ku.mibandoplusbridge.ui.BandAlarmSummary.describe(alarm.setAlarmDetails(details).build()));
    }

    @Test public void alertCarriesOpIdTimeAndLabel() {
        var command = BandAlarmCommand.operation(0, 7, 1_700_000_000, "起床");
        var alarm = command.getSchedule().getPhoneAlarmOperation().getPhoneAlarm();
        assertEquals(17, command.getType());
        assertEquals(16, command.getSubtype());
        assertEquals(0, command.getSchedule().getPhoneAlarmOperation().getOpCode());
        assertEquals(7, alarm.getId());
        assertEquals(1_700_000_000, alarm.getAlertTime());
        assertEquals("起床", alarm.getLabel());
    }

    @Test public void negativeTimeOmitsAlertTimeAndNullLabelIsEmpty() {
        var alarm = BandAlarmCommand.operation(1, 7, -1, null)
                .getSchedule().getPhoneAlarmOperation().getPhoneAlarm();
        assertEquals("", alarm.getLabel());
        assertFalse(alarm.hasAlertTime());
    }

    @Test public void unknownOpIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> BandAlarmCommand.operation(9, 1, 0, ""));
    }
}
