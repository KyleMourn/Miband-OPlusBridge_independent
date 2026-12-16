// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.ui;

import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto;
import java.util.Locale;

public final class BandAlarmSummary {
    private BandAlarmSummary() {}

    public static String describe(XiaomiProto.Alarm alarm) {
        var detail = alarm.getAlarmDetails();
        var time = detail.getTime();
        String clock = detail.hasTime() && time.getHour() >= 0 && time.getHour() < 24
                && time.getMinute() >= 0 && time.getMinute() < 60
                ? String.format(Locale.ROOT, "%02d:%02d", time.getHour(), time.getMinute()) : "时间待确认";
        String state = detail.hasEnabled() ? (detail.getEnabled() ? "开启" : "关闭") : "状态待确认";
        String repeat = detail.hasRepeatMode() ? switch (detail.getRepeatMode()) {
            case 0 -> "一次";
            case 1 -> "每天";
            case 5 -> weekdays(detail.hasRepeatFlags() ? detail.getRepeatFlags() : 0);
            default -> "重复方式待确认";
        } : "重复方式待确认";
        return clock + " · " + state + " · " + repeat;
    }

    private static String weekdays(int flags) {
        if (flags <= 0 || flags > 127) return "重复日期待确认";
        StringBuilder days = new StringBuilder("周");
        for (int i = 0; i < 7; i++) if ((flags & (1 << i)) != 0) days.append("一二三四五六日".charAt(i));
        return days.toString();
    }
}
