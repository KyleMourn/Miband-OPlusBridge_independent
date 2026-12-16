// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.protocol;

import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto;
import org.junit.Test;
import static org.junit.Assert.*;

public class BandSleepModeCommandTest {
    @Test public void queryHasNoSchedulePayload() {
        assertArrayEquals(new byte[]{8, 17, 16, 8}, BandSleepModeCommand.query().toByteArray());
        assertFalse(BandSleepModeCommand.query().hasSchedule());
    }

    @Test public void showsOvernightAndMissingWindowWithoutDefaults() {
        var mode = XiaomiProto.SleepMode.newBuilder().setEnabled(false);
        assertEquals("睡眠模式：已关闭 · 时段待确认", BandSleepModeCommand.describe(mode.build()));
        var window = XiaomiProto.SleepModeSchedule.newBuilder().setStart(time(22, 30)).setEnd(time(7, 5));
        assertEquals("睡眠模式：已开启 · 22:30–07:05（跨午夜）",
                BandSleepModeCommand.describe(mode.setEnabled(true).setSchedule(window).build()));
        assertEquals("睡眠模式：已开启 · 时段待确认",
                BandSleepModeCommand.describe(mode.setSchedule(window.setEnd(time(25, 5))).build()));
    }

    private static XiaomiProto.HourMinute time(int hour, int minute) {
        return XiaomiProto.HourMinute.newBuilder().setHour(hour).setMinute(minute).build();
    }
}
