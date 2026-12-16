// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.protocol;

import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto;
import org.junit.Test;
import static org.junit.Assert.*;

public class BandReminderCommandTest {
    @Test public void querySendsOnlyScheduleReadOpcode() {
        assertArrayEquals(new byte[]{8, 17, 16, 14}, BandReminderCommand.query().toByteArray());
        assertFalse(BandReminderCommand.query().hasSchedule());
    }

    @Test public void presentsTheBandsLocalDateWithoutInventingWeekdays() {
        var details = XiaomiProto.ReminderDetails.newBuilder().setTitle("示例提醒").setRepeatMode(5)
                .setDate(XiaomiProto.Date.newBuilder().setYear(2028).setMonth(2).setDay(29))
                .setTime(XiaomiProto.Time.newBuilder().setHour(7).setMinute(5));
        var reminder = XiaomiProto.Reminder.newBuilder();
        assertEquals("示例提醒 · 2028-02-29 07:05 · 每周",
                BandReminderCommand.describe(reminder.setReminderDetails(details).build()));
        assertEquals("示例提醒 · 日期和时间待确认 · 重复方式待确认",
                BandReminderCommand.describe(reminder.setReminderDetails(details.setRepeatMode(99)
                        .setDate(details.getDate().toBuilder().setYear(2027))).build()));
    }
}
