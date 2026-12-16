// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.protocol;

import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto;

/** Type 17 subtype 16 phone-alarm alert, dismiss, and snooze. Every connected model gets the same packet. */
public final class BandAlarmCommand {
    private BandAlarmCommand() {}

    /** Read alarms stored on the band; independent of phone alarm notifications. */
    public static XiaomiProto.Command bandAlarmsQuery() {
        return XiaomiProto.Command.newBuilder().setType(17).setSubtype(0).build();
    }

    /** Firmware can move an edited alarm to the end. Compare all fields after sorting by ID. */
    public static XiaomiProto.Alarms orderedAlarms(XiaomiProto.Alarms alarms) {
        var rows = new java.util.ArrayList<>(alarms.getAlarmList());
        rows.sort((a, b) -> {
            if (a.hasId() != b.hasId()) return a.hasId() ? -1 : 1;
            return Integer.compareUnsigned(a.getId(), b.getId());
        });
        return alarms.toBuilder().clearAlarm().addAllAlarm(rows).build();
    }

    public static boolean sameAlarms(XiaomiProto.Alarms left, XiaomiProto.Alarms right) {
        return left != null && right != null && orderedAlarms(left).equals(orderedAlarms(right));
    }

    private static boolean uniqueIdentities(XiaomiProto.Alarms alarms) {
        var ids = new java.util.HashSet<Integer>();
        return alarms.getAlarmList().stream().allMatch(row -> row.hasId() && ids.add(row.getId()));
    }

    public static boolean canCreateAlarm(XiaomiProto.Alarms alarms) {
        return alarms.hasMaxAlarms() && alarms.getMaxAlarms() > alarms.getAlarmCount() && uniqueIdentities(alarms);
    }

    /** New alarms are saved disabled; enabling remains an explicit separate action. */
    public static XiaomiProto.Command createDisabledAlarm(XiaomiProto.Alarms baseline, int hour, int minute) {
        if (!canCreateAlarm(baseline) || hour < 0 || hour > 23 || minute < 0 || minute > 59) {
            throw new IllegalArgumentException("BAND_ALARM_CREATE_UNAVAILABLE");
        }
        var details = XiaomiProto.AlarmDetails.newBuilder().setEnabled(false).setRepeatMode(0).setSmart(2)
                .setTime(XiaomiProto.HourMinute.newBuilder().setHour(hour).setMinute(minute));
        return XiaomiProto.Command.newBuilder().setType(17).setSubtype(1)
                .setSchedule(XiaomiProto.Schedule.newBuilder().setCreateAlarm(details)).build();
    }

    public static boolean canDeleteAlarm(XiaomiProto.Alarms alarms, XiaomiProto.Alarm item) {
        return uniqueIdentities(alarms) && editableDisabledAlarm(alarms, item);
    }

    public static XiaomiProto.Command deleteDisabledAlarm(XiaomiProto.Alarms baseline, XiaomiProto.Alarm item) {
        if (!canDeleteAlarm(baseline, item)) throw new IllegalArgumentException("BAND_ALARM_DELETE_UNAVAILABLE");
        return XiaomiProto.Command.newBuilder().setType(17).setSubtype(4).setSchedule(XiaomiProto.Schedule.newBuilder()
                .setDeleteAlarm(XiaomiProto.AlarmDelete.newBuilder().addId(item.getId()))).build();
    }

    /** A create is verified only if precisely one new ID appears and every original entry survives. */
    public static XiaomiProto.Alarm createdAlarm(XiaomiProto.Alarms baseline, XiaomiProto.Alarms actual,
            XiaomiProto.AlarmDetails requested) {
        if (!uniqueIdentities(baseline) || !uniqueIdentities(actual)
                || actual.getAlarmCount() != baseline.getAlarmCount() + 1) return null;
        for (int i = 0; i < actual.getAlarmCount(); i++) {
            var row = actual.getAlarm(i);
            if (row.getId() == 0 || baseline.getAlarmList().stream().anyMatch(old -> old.getId() == row.getId())) continue;
            var details = row.getAlarmDetails();
            if (details.hasRepeatFlags() && details.getRepeatFlags() == 0) {
                details = details.toBuilder().clearRepeatFlags().build();
            }
            if (details.equals(requested) && sameAlarms(baseline, actual.toBuilder().removeAlarm(i).build())) return row;
        }
        return null;
    }

    public static boolean deletedAlarm(XiaomiProto.Alarms baseline, XiaomiProto.Alarm item, XiaomiProto.Alarms actual) {
        if (!canDeleteAlarm(baseline, item)) return false;
        int index = baseline.getAlarmList().indexOf(item);
        return sameAlarms(baseline.toBuilder().removeAlarm(index).build(), actual);
    }

    /** The weekday mask is inactive for once/daily. Ignore only absent versus explicit zero on the edited alarm. */
    public static boolean sameAlarmRepeatReadback(XiaomiProto.Alarms actual, XiaomiProto.Alarms expected, int editedId) {
        if (actual == null || expected == null || editedId == 0) return false;
        return sameAlarms(normalizeInactiveMask(actual, editedId), normalizeInactiveMask(expected, editedId));
    }

    private static XiaomiProto.Alarms normalizeInactiveMask(XiaomiProto.Alarms list, int editedId) {
        int index = -1;
        for (int i = 0; i < list.getAlarmCount(); i++) {
            var alarm = list.getAlarm(i);
            if (!alarm.hasId() || alarm.getId() != editedId) continue;
            if (index != -1) return list;
            index = i;
        }
        if (index == -1) return list;
        var alarm = list.getAlarm(index);
        var details = alarm.getAlarmDetails();
        if (!details.hasRepeatMode() || (details.getRepeatMode() != 0 && details.getRepeatMode() != 1)
                || !details.hasRepeatFlags() || details.getRepeatFlags() != 0) return list;
        return list.toBuilder().setAlarm(index, alarm.toBuilder()
                .setAlarmDetails(details.toBuilder().clearRepeatFlags())).build();
    }

    public static boolean editableDisabledAlarm(XiaomiProto.Alarms alarms, XiaomiProto.Alarm item) {
        return hasEditableAlarmIdentity(alarms, item) && !item.getAlarmDetails().getEnabled();
    }

    private static boolean hasEditableAlarmIdentity(XiaomiProto.Alarms alarms, XiaomiProto.Alarm item) {
        var details = item.getAlarmDetails();
        var time = details.getTime();
        return item.hasId() && item.getId() != 0 && details.hasEnabled()
                && details.hasTime() && time.hasHour() && time.hasMinute()
                && time.getHour() >= 0 && time.getHour() < 24 && time.getMinute() >= 0 && time.getMinute() < 60
                && alarms.getAlarmList().stream().filter(a -> a.hasId() && a.getId() == item.getId()).count() == 1
                && alarms.getAlarmList().contains(item);
    }

    public static boolean canToggleAlarm(XiaomiProto.Alarms alarms, XiaomiProto.Alarm item) {
        if (!hasEditableAlarmIdentity(alarms, item)) return false;
        var details = item.getAlarmDetails();
        if (details.getEnabled()) return true;
        if (!details.hasRepeatMode()) return false;
        return switch (details.getRepeatMode()) {
            case 0, 1 -> true;
            case 5 -> details.hasRepeatFlags() && details.getRepeatFlags() > 0 && details.getRepeatFlags() <= 127;
            default -> false;
        };
    }

    public static XiaomiProto.Command toggleAlarm(XiaomiProto.Alarms alarms, XiaomiProto.Alarm item) {
        if (!canToggleAlarm(alarms, item)) throw new IllegalArgumentException("BAND_ALARM_BASELINE_REQUIRED");
        var details = item.getAlarmDetails();
        return alarmEdit(item.toBuilder().setAlarmDetails(details.toBuilder().setEnabled(!details.getEnabled())).build());
    }

    public static XiaomiProto.Command editDisabledAlarmTime(XiaomiProto.Alarms alarms, XiaomiProto.Alarm item,
            int hour, int minute) {
        if (!editableDisabledAlarm(alarms, item) || hour < 0 || hour >= 24 || minute < 0 || minute >= 60) {
            throw new IllegalArgumentException("BAND_ALARM_BASELINE_REQUIRED");
        }
        var details = item.getAlarmDetails();
        var time = details.getTime().toBuilder().setHour(hour).setMinute(minute);
        var edit = item.toBuilder().setAlarmDetails(details.toBuilder().setTime(time));
        return alarmEdit(edit.build());
    }

    public static boolean canChangeAlarmRepeat(XiaomiProto.Alarms alarms, XiaomiProto.Alarm item) {
        var details = item.getAlarmDetails();
        return editableDisabledAlarm(alarms, item) && details.hasRepeatMode()
                && switch (details.getRepeatMode()) {
                    case 0, 1 -> details.getRepeatFlags() == 0;
                    case 5 -> details.hasRepeatFlags() && details.getRepeatFlags() > 0 && details.getRepeatFlags() <= 127;
                    default -> false;
                };
    }

    public static XiaomiProto.Command editAlarmRepeat(XiaomiProto.Alarms alarms, XiaomiProto.Alarm item,
            int mode, int days) {
        boolean valid = switch (mode) {
            case 0, 1 -> days == 0;
            case 5 -> days > 0 && days <= 127;
            default -> false;
        };
        if (!valid || !canChangeAlarmRepeat(alarms, item)) {
            throw new IllegalArgumentException("BAND_ALARM_REPEAT_UNAVAILABLE");
        }
        var original = item.getAlarmDetails();
        var updated = original.toBuilder().setRepeatMode(mode);
        if (mode == 5 || original.hasRepeatFlags()) updated.setRepeatFlags(days);
        return alarmEdit(item.toBuilder().setAlarmDetails(updated).build());
    }

    public static XiaomiProto.Command toggleAlarmRepeat(XiaomiProto.Alarms alarms, XiaomiProto.Alarm item) {
        if (item.getAlarmDetails().getRepeatMode() == 5) throw new IllegalArgumentException("BAND_ALARM_REPEAT_UNAVAILABLE");
        return editAlarmRepeat(alarms, item, item.getAlarmDetails().getRepeatMode() == 0 ? 1 : 0, 0);
    }

    private static XiaomiProto.Command alarmEdit(XiaomiProto.Alarm edit) {
        return XiaomiProto.Command.newBuilder().setType(17).setSubtype(2)
                .setSchedule(XiaomiProto.Schedule.newBuilder().setEditAlarm(edit)).build();
    }

    public record PhoneAlarmAction(int opCode, int alarmId) {}

    /** Only a valid band-side dismiss or snooze may reach the phone clock. */
    public static PhoneAlarmAction phoneAlarmAction(XiaomiProto.Command command) {
        if (command.getType() != 17 || command.getSubtype() != 16 || command.getStatus() != 0
                || !command.hasSchedule() || !command.getSchedule().hasPhoneAlarmOperation()) return null;
        var operation = command.getSchedule().getPhoneAlarmOperation();
        int op = operation.getOpCode();
        if (op != 1 && op != 2) return null;
        var target = operation.getPhoneAlarm();
        if (target.hasId() && target.getId() < 0) return null;
        return new PhoneAlarmAction(op, target.hasId() ? target.getId() : -1);
    }

    public static XiaomiProto.Command operation(int opCode, int alarmId, int alertTimeSec, String label) {
        if (opCode != 0 && opCode != 1 && opCode != 2) {
            throw new IllegalArgumentException("PHONE_ALARM_OP");
        }
        if (alarmId < 0) throw new IllegalArgumentException("PHONE_ALARM_ID");
        var target = XiaomiProto.PhoneAlarmTarget.newBuilder()
                .setId(alarmId)
                .setLabel(label == null ? "" : label);
        if (alertTimeSec >= 0) target.setAlertTime(alertTimeSec);
        return XiaomiProto.Command.newBuilder().setType(17).setSubtype(16)
                .setSchedule(XiaomiProto.Schedule.newBuilder().setPhoneAlarmOperation(
                        XiaomiProto.PhoneAlarmOperation.newBuilder()
                                .setOpCode(opCode)
                                .setPhoneAlarm(target)))
                .build();
    }
}
