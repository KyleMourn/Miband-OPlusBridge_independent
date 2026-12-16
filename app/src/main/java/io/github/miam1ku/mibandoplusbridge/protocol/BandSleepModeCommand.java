// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.protocol;

import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto;
import java.util.Locale;

/** The band’s scheduled sleep mode is separate from sleep history and current sleep detection. */
public final class BandSleepModeCommand {
    private BandSleepModeCommand() {}

    public static XiaomiProto.Command query() {
        return XiaomiProto.Command.newBuilder().setType(17).setSubtype(8).build();
    }

    public static String describe(XiaomiProto.SleepMode mode) {
        String state = !mode.hasEnabled() ? "开关待确认" : mode.getEnabled() ? "已开启" : "已关闭";
        var schedule = mode.getSchedule();
        String start = time(schedule.getStart());
        String end = time(schedule.getEnd());
        return "睡眠模式：" + state + (start.isEmpty() || end.isEmpty() ? " · 时段待确认"
                : " · " + start + "–" + end + (end.compareTo(start) < 0 ? "（跨午夜）" : ""));
    }

    private static String time(XiaomiProto.HourMinute time) {
        if (!time.hasHour() || !time.hasMinute() || time.getHour() < 0 || time.getHour() >= 24
                || time.getMinute() < 0 || time.getMinute() >= 60) return "";
        return String.format(Locale.ROOT, "%02d:%02d", time.getHour(), time.getMinute());
    }
}
