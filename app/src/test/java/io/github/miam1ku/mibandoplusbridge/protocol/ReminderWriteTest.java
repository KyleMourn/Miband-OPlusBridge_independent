package io.github.miam1ku.mibandoplusbridge.protocol;

import java.time.Instant;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto;
import org.junit.Test;
import static org.junit.Assert.*;

public final class ReminderWriteTest {
    @Test public void readbackAcceptsOnlyOneIntendedChangeAndPreservesOtherEntries() {
        var when = Instant.parse("2026-12-16T00:00:00Z");
        var existing = XiaomiProto.Reminder.newBuilder().setId(7)
                .setReminderDetails(BandReminderCommand.once("existing", when)).build();
        var newDetails = BandReminderCommand.once("new", when);
        var added = XiaomiProto.Reminder.newBuilder().setId(8).setReminderDetails(newDetails).build();
        var baseline = XiaomiProto.Reminders.newBuilder().setMaxReminders(40).addReminder(existing).build();
        var readback = baseline.toBuilder().clearReminder().addReminder(added).addReminder(existing).build();
        assertTrue(BandReminderCommand.matchesChange(baseline, readback, newDetails, null));
        assertTrue(BandReminderCommand.matchesChange(readback, baseline, null, 8));
        assertFalse(BandReminderCommand.matchesChange(readback, baseline, null, 7));
        assertFalse(BandReminderCommand.matchesChange(baseline, readback.toBuilder().setMaxReminders(41).build(), newDetails, null));
        assertFalse(BandReminderCommand.matchesChange(baseline, readback.toBuilder().setReminder(1,
                existing.toBuilder().setReminderDetails(existing.getReminderDetails().toBuilder().setTitle("changed"))).build(),
                newDetails, null));
        assertThrows(IllegalArgumentException.class, () -> BandReminderCommand.matchesChange(baseline,
                readback.toBuilder().addReminder(existing).build(), newDetails, null));
    }

    @Test public void onceUsesUtcAndDeleteReferencesOnlyTheExactId() {
        var details = BandReminderCommand.once("桥接验收", Instant.parse("2026-12-16T00:15:00+08:00"));
        assertEquals(15, details.getDate().getDay());
        assertEquals(16, details.getTime().getHour());
        assertEquals(15, details.getTime().getMinute());
        assertEquals(15, BandReminderCommand.create(details).getSubtype());
        assertEquals(18, BandReminderCommand.delete(9).getSubtype());
        assertEquals(java.util.List.of(9), BandReminderCommand.delete(9).getSchedule().getDeleteReminder().getIdList());
    }

    @Test public void verifiesSemanticFieldsAndRejectsInvalidTitle() {
        var instant = Instant.parse("2026-12-15T15:30:00Z");
        var details = BandReminderCommand.once("test", instant);
        assertTrue(BandReminderCommand.matchesOnce(details, details.toBuilder().clearRepeatMode().build()));
        assertFalse(BandReminderCommand.matchesOnce(details, details.toBuilder().setRepeatMode(1).build()));
        assertFalse(BandReminderCommand.matchesOnce(details, details.toBuilder().clearDate().build()));
        var midnight = BandReminderCommand.once("test", Instant.parse("2026-12-16T00:00:00Z"));
        assertFalse(BandReminderCommand.matchesOnce(midnight, midnight.toBuilder()
                .setTime(midnight.getTime().toBuilder().clearHour().clearMinute().buildPartial()).buildPartial()));
        assertThrows(IllegalArgumentException.class, () -> BandReminderCommand.once("试".repeat(17), instant));
    }

    @Test public void editUsesExistingIdAndScheduleField15WithUtcDetails() {
        var previous = BandReminderCommand.once("old", Instant.parse("2026-12-14T16:00:00Z"))
                .toBuilder().setRepeatFlags(64).build();
        var item = XiaomiProto.Reminder.newBuilder().setId(9).setReminderDetails(previous).build();
        var replacement = BandReminderCommand.once("x", Instant.parse("2026-12-16T00:15:00+08:00"));
        var command = BandReminderCommand.edit(item, replacement);
        assertArrayEquals(new byte[]{8, 17, 16, 17, (byte) 0x9a, 1, 32,
                122, 30, 8, 9, 18, 26, 10, 7, 8, (byte) 0xea, 15, 16, 12, 24, 15,
                18, 8, 8, 16, 16, 15, 24, 0, 32, 0, 24, 0, 32, 64, 42, 1, 120}, command.toByteArray());
        assertEquals(Instant.parse("2026-12-15T16:15:00Z"),
                BandReminderCommand.editableOnceTime(command.getSchedule().getEditReminder()).orElseThrow());
    }

    @Test public void rejectsRepeatModesThatAreNotExplicitlyOnceAndMalformedDates() {
        var details = BandReminderCommand.once("old", Instant.parse("2026-12-14T16:00:00Z"));
        var item = XiaomiProto.Reminder.newBuilder().setId(9).setReminderDetails(details).build();
        var recurring = item.toBuilder().setReminderDetails(details.toBuilder().setRepeatMode(5)).build();
        var unknown = item.toBuilder().setReminderDetails(details.toBuilder().clearRepeatMode()).build();
        var malformed = item.toBuilder().setReminderDetails(details.toBuilder()
                .setDate(details.getDate().toBuilder().setDay(32))).build();
        var seconds = item.toBuilder().setReminderDetails(details.toBuilder()
                .setTime(details.getTime().toBuilder().setSecond(35))).build();
        for (var invalid : java.util.List.of(recurring, unknown, malformed, seconds, item.toBuilder().clearId().build())) {
            assertTrue(BandReminderCommand.editableOnceTime(invalid).isEmpty());
            assertThrows(IllegalArgumentException.class, () -> BandReminderCommand.edit(invalid, details));
        }
    }

    @Test public void editReadbackRequiresSameIdAndNoCollateralChanges() {
        var original = BandReminderCommand.once("old", Instant.parse("2026-12-14T16:00:00Z"));
        var item = XiaomiProto.Reminder.newBuilder().setId(9)
                .setReminderDetails(original.toBuilder().setRepeatFlags(64)).build();
        var other = item.toBuilder().setId(23).build();
        var baseline = XiaomiProto.Reminders.newBuilder().addReminder(item).addReminder(other).build();
        var replacement = BandReminderCommand.once("new", Instant.parse("2026-12-15T16:15:00Z"));
        var expected = BandReminderCommand.edit(item, replacement).getSchedule().getEditReminder();
        var updated = expected.getReminderDetails();
        var normalized = expected.toBuilder().setReminderDetails(updated.toBuilder().clearRepeatMode()
                .setTime(updated.getTime().toBuilder().clearSecond().clearMillisecond())).build();
        var actual = baseline.toBuilder().clearReminder().addReminder(other).addReminder(normalized).build();
        assertTrue(BandReminderCommand.matchesEdit(baseline, actual, expected));
        assertFalse(BandReminderCommand.matchesEdit(baseline, baseline, expected));
        assertFalse(BandReminderCommand.matchesEdit(baseline, actual.toBuilder().setReminder(1,
                normalized.toBuilder().setId(99)).build(), expected));
        assertFalse(BandReminderCommand.matchesEdit(baseline, actual.toBuilder().setReminder(0,
                other.toBuilder().setId(24)).build(), expected));
        assertFalse(BandReminderCommand.matchesEdit(baseline, actual.toBuilder().setReminder(1,
                normalized.toBuilder().setReminderDetails(updated.toBuilder().clearRepeatFlags())).build(), expected));
        assertFalse(BandReminderCommand.matchesEdit(baseline, actual.toBuilder().setMaxReminders(40).build(), expected));
        assertThrows(IllegalArgumentException.class, () -> BandReminderCommand.matchesEdit(baseline,
                actual.toBuilder().addReminder(other).build(), expected));
    }

    @Test public void phoneTasksAndUntimedTasksAreReadOnly() {
        var once = BandReminderCommand.once("local", Instant.parse("2026-12-17T00:42:00Z"));
        var phone = XiaomiProto.Reminder.newBuilder().setId(3).setReminderDetails(once.toBuilder().setSource(1)).build();
        assertTrue(BandReminderCommand.describe(phone).endsWith("手机待办"));
        assertTrue(BandReminderCommand.editableOnceTime(phone).isEmpty());
        var untimed = phone.toBuilder().setReminderDetails(once.toBuilder().setRepeatMode(15).clearDate().clearTime()).build();
        assertEquals("local · 仅待办", BandReminderCommand.describe(untimed));
        assertTrue(BandReminderCommand.editableOnceTime(untimed).isEmpty());
    }
}
