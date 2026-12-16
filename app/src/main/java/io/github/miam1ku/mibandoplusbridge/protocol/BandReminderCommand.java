// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.protocol;

import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Optional;

/** Once-only reminder writes use the UTC fields of the Xiaomi schedule channel. */
public final class BandReminderCommand {
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT);
    private BandReminderCommand() {}

    public static XiaomiProto.Command query() {
        return XiaomiProto.Command.newBuilder().setType(17).setSubtype(14).build();
    }

    public static XiaomiProto.ReminderDetails once(String title, Instant when) {
        String label = title.strip();
        if (label.isEmpty() || label.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 48
                || label.codePoints().anyMatch(c -> Character.isISOControl(c) || Character.getType(c) == Character.FORMAT)) {
            throw new IllegalArgumentException("REMINDER_TITLE_INVALID");
        }
        var utc = when.atOffset(ZoneOffset.UTC);
        return XiaomiProto.ReminderDetails.newBuilder().setTitle(label).setRepeatMode(0)
                .setDate(XiaomiProto.Date.newBuilder().setYear(utc.getYear()).setMonth(utc.getMonthValue()).setDay(utc.getDayOfMonth()))
                .setTime(XiaomiProto.Time.newBuilder().setHour(utc.getHour()).setMinute(utc.getMinute())
                        .setSecond(0).setMillisecond(0)).build();
    }

    public static XiaomiProto.Command create(XiaomiProto.ReminderDetails details) {
        return XiaomiProto.Command.newBuilder().setType(17).setSubtype(15)
                .setSchedule(XiaomiProto.Schedule.newBuilder().setCreateReminder(details)).build();
    }

    /** Builds the documented edit command while keeping the existing ID and unedited fields. */
    public static XiaomiProto.Command edit(XiaomiProto.Reminder existing, XiaomiProto.ReminderDetails replacement) {
        var when = minuteInstant(replacement);
        if (editableOnceTime(existing).isEmpty() || when.isEmpty()
                || !replacement.hasRepeatMode() || replacement.getRepeatMode() != 0) {
            throw new IllegalArgumentException("REMINDER_EDIT_INVALID");
        }
        var updated = once(replacement.getTitle(), when.get());
        var previous = existing.getReminderDetails();
        var date = updated.getDate();
        var time = updated.getTime();
        var details = previous.toBuilder().setTitle(updated.getTitle())
                .setDate(previous.getDate().toBuilder().setYear(date.getYear()).setMonth(date.getMonth()).setDay(date.getDay()))
                .setTime(previous.getTime().toBuilder().setHour(time.getHour()).setMinute(time.getMinute())
                        .setSecond(0).setMillisecond(0));
        return XiaomiProto.Command.newBuilder().setType(17).setSubtype(17)
                .setSchedule(XiaomiProto.Schedule.newBuilder().setEditReminder(existing.toBuilder().setReminderDetails(details)))
                .build();
    }

    public static Optional<Instant> editableOnceTime(XiaomiProto.Reminder reminder) {
        if (!reminder.hasId() || !reminder.hasReminderDetails()) return Optional.empty();
        var details = reminder.getReminderDetails();
        // The schedule list also carries phone tasks. Leave records from other sources read-only.
        return details.getSource() == 0 && details.hasRepeatMode() && details.getRepeatMode() == 0
                ? minuteInstant(details) : Optional.empty();
    }

    private static Optional<Instant> minuteInstant(XiaomiProto.ReminderDetails details) {
        var time = details.getTime();
        if (time.getSecond() != 0 || time.getMillisecond() != 0) return Optional.empty();
        return dateTime(details);
    }

    private static Optional<Instant> dateTime(XiaomiProto.ReminderDetails details) {
        if (!details.hasTime() || !details.hasDate()) return Optional.empty();
        var time = details.getTime();
        var date = details.getDate();
        if (!time.hasHour() || !time.hasMinute() || !date.hasYear() || !date.hasMonth() || !date.hasDay()
                || date.getYear() < 1 || date.getYear() > 9999) return Optional.empty();
        try {
            return Optional.of(LocalDate.of(date.getYear(), date.getMonth(), date.getDay())
                    .atTime(LocalTime.of(time.getHour(), time.getMinute())).toInstant(ZoneOffset.UTC));
        } catch (DateTimeException invalid) {
            return Optional.empty();
        }
    }

    public static XiaomiProto.Command delete(int id) {
        return XiaomiProto.Command.newBuilder().setType(17).setSubtype(18)
                .setSchedule(XiaomiProto.Schedule.newBuilder().setDeleteReminder(
                        XiaomiProto.ReminderDelete.newBuilder().addId(id))).build();
    }

    public static java.util.Map<Integer, XiaomiProto.Reminder> indexed(XiaomiProto.Reminders reminders) {
        var result = new java.util.HashMap<Integer, XiaomiProto.Reminder>();
        for (var item : reminders.getReminderList()) {
            if (!item.hasId() || !item.hasReminderDetails() || result.putIfAbsent(item.getId(), item) != null) {
                throw new IllegalArgumentException("REMINDER_LIST_INVALID");
            }
        }
        return result;
    }

    public static boolean matchesOnce(XiaomiProto.ReminderDetails expected, XiaomiProto.ReminderDetails readback) {
        if (!readback.hasDate() || !readback.hasTime()) return false;
        var a = expected.getTime(); var b = readback.getTime();
        return b.hasHour() && b.hasMinute() && expected.getTitle().equals(readback.getTitle()) && readback.getRepeatMode() == 0
                && expected.getDate().equals(readback.getDate()) && b.getHour() == a.getHour()
                && b.getMinute() == a.getMinute() && b.getSecond() == 0 && b.getMillisecond() == 0;
    }

    public static boolean matchesChange(XiaomiProto.Reminders baseline, XiaomiProto.Reminders readback,
                                        XiaomiProto.ReminderDetails added, Integer removed) {
        if ((added == null) == (removed == null) || baseline.hasMaxReminders() != readback.hasMaxReminders()
                || baseline.getMaxReminders() != readback.getMaxReminders()) return false;
        var before = indexed(baseline);
        var after = indexed(readback);
        if (removed != null) return before.remove(removed) != null && before.equals(after);
        return after.size() == before.size() + 1 && after.entrySet().containsAll(before.entrySet())
                && after.entrySet().stream().anyMatch(e -> !before.containsKey(e.getKey())
                        && matchesOnce(added, e.getValue().getReminderDetails()));
    }

    public static boolean matchesEdit(XiaomiProto.Reminders baseline, XiaomiProto.Reminders readback, XiaomiProto.Reminder expected) {
        if (!expected.hasId() || !expected.hasReminderDetails()
                || baseline.hasMaxReminders() != readback.hasMaxReminders()
                || baseline.getMaxReminders() != readback.getMaxReminders()) return false;
        var before = indexed(baseline);
        var after = indexed(readback);
        var previous = before.remove(expected.getId());
        var actual = after.remove(expected.getId());
        if (previous == null || actual == null || !before.equals(after)) return false;
        var shipped = actual.getReminderDetails();
        if (!matchesOnce(expected.getReminderDetails(), shipped)) return false;
        // Like creation readback, allow protobuf omission of default zero fields, but verify untouched fields.
        return expected.equals(actual.toBuilder().setReminderDetails(shipped.toBuilder().setRepeatMode(0)
                .setTime(shipped.getTime().toBuilder().setSecond(0).setMillisecond(0))).build());
    }

    public static String describe(XiaomiProto.Reminder reminder) {
        return describe(reminder, java.time.ZoneOffset.UTC);
    }

    public static String describe(XiaomiProto.Reminder reminder, java.time.ZoneId displayZone) {
        var details = reminder.getReminderDetails();
        String title = details.getTitle().replaceAll("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]", " ").strip();
        if (title.isEmpty()) title = "手环提醒";
        if (title.codePointCount(0, title.length()) > 96) {
            title = title.substring(0, title.offsetByCodePoints(0, 96)) + "…";
        }
        boolean taskWithoutAlarm = details.hasRepeatMode() && details.getRepeatMode() == 15;
        String when = taskWithoutAlarm ? "仅待办" : dateTime(details).map(instant -> {
            var local = instant.atZone(displayZone);
            return local.toLocalDate() + " " + local.toLocalTime().format(CLOCK);
        }).orElse("日期和时间待确认");
        String repeat = details.hasRepeatMode() ? switch (details.getRepeatMode()) {
            case 0 -> "一次";
            case 1 -> "每天";
            case 5 -> "每周";
            case 7 -> "每月";
            case 8 -> "每年";
            default -> "重复方式待确认";
        } : "重复方式待确认";
        String source = details.getSource() == 1 ? " · 手机待办" : details.getSource() != 0 ? " · 外部来源" : "";
        return title + " · " + when + (taskWithoutAlarm ? "" : " · " + repeat) + source;
    }
}
