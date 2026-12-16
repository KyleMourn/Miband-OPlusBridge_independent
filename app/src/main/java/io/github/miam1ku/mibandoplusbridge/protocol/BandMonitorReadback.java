// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.protocol;

import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto;
import java.util.Optional;

/** Explicit reads use the bare Xiaomi health getter, without any setting values. */
public enum BandMonitorReadback {
    SPO2(8, "血氧"), STANDING(12, "久坐提醒"), STRESS(14, "全天压力");

    public final int subtype;
    public final String label;

    BandMonitorReadback(int subtype, String label) { this.subtype = subtype; this.label = label; }

    public XiaomiProto.Command query() {
        return XiaomiProto.Command.newBuilder().setType(8).setSubtype(subtype).build();
    }

    public int writeSubtype() { return subtype + 1; }

    public XiaomiProto.Health isolate(XiaomiProto.Health health) {
        if (describe(health).isEmpty()) throw new IllegalArgumentException("MONITOR_FIELD_MISSING");
        var result = XiaomiProto.Health.newBuilder();
        return switch (this) {
            case SPO2 -> result.setSpo2(health.getSpo2()).build();
            case STANDING -> result.setStandingReminder(health.getStandingReminder()).build();
            case STRESS -> result.setStress(health.getStress()).build();
        };
    }

    public XiaomiProto.Command write(XiaomiProto.Health expected) {
        return XiaomiProto.Command.newBuilder().setType(8).setSubtype(writeSubtype())
                .setHealth(isolate(expected)).build();
    }

    public XiaomiProto.Health withEnabled(XiaomiProto.Health baseline, boolean enabled) {
        var section = isolate(baseline).toBuilder();
        return switch (this) {
            case SPO2 -> withSpo2Mode(baseline, enabled
                    ? XiaomiProto.Spo2Mode.SPO2_MODE_ALL_DAY : XiaomiProto.Spo2Mode.SPO2_MODE_OFF);
            case STANDING -> section.setStandingReminder(baseline.getStandingReminder().toBuilder()
                    .setEnabled(enabled)).build();
            case STRESS -> section.setStress(baseline.getStress().toBuilder().setAllDayTracking(enabled)).build();
        };
    }

    public static XiaomiProto.Health withSpo2Mode(XiaomiProto.Health baseline, XiaomiProto.Spo2Mode mode) {
        return SPO2.isolate(baseline).toBuilder().setSpo2(baseline.getSpo2().toBuilder().setMode(mode)).build();
    }

    public static String spo2ModeLabel(XiaomiProto.Spo2Mode mode) {
        return switch (mode) {
            case SPO2_MODE_OFF -> "关闭";
            case SPO2_MODE_SLEEP_ONLY -> "仅睡眠";
            case SPO2_MODE_ALL_DAY -> "全天";
        };
    }

    public static java.util.List<XiaomiProto.Spo2Mode> spo2Choices(XiaomiProto.SpO2 config) {
        var modes = new java.util.ArrayList<XiaomiProto.Spo2Mode>();
        modes.add(XiaomiProto.Spo2Mode.SPO2_MODE_OFF);
        if (config.getInterval() > 0) modes.add(XiaomiProto.Spo2Mode.SPO2_MODE_SLEEP_ONLY);
        if (config.getUnknown1() == 1 || config.getMode() == XiaomiProto.Spo2Mode.SPO2_MODE_ALL_DAY) {
            modes.add(XiaomiProto.Spo2Mode.SPO2_MODE_ALL_DAY);
        }
        return java.util.List.copyOf(modes);
    }

    public static XiaomiProto.Health withSpo2Alarm(XiaomiProto.Health baseline, int selection) {
        if (selection != 0 && selection != 80 && selection != 85 && selection != 90 && selection != 95) {
            throw new IllegalArgumentException("MONITOR_THRESHOLD_INVALID");
        }
        var spo2 = baseline.getSpo2();
        if (!spo2.hasAlarmLow() || !spo2.getAlarmLow().hasAlarmLowEnabled()) {
            throw new IllegalArgumentException("MONITOR_ALARM_MISSING");
        }
        var alarm = spo2.getAlarmLow().toBuilder().setAlarmLowEnabled(selection != 0);
        if (selection != 0) alarm.setAlarmLowThreshold(selection);
        return SPO2.isolate(baseline).toBuilder().setSpo2(spo2.toBuilder().setAlarmLow(alarm)).build();
    }

    public static XiaomiProto.Health withSpo2Threshold(XiaomiProto.Health baseline, int threshold) {
        if (threshold != 80 && threshold != 85 && threshold != 90 && threshold != 95) {
            throw new IllegalArgumentException("MONITOR_THRESHOLD_INVALID");
        }
        var spo2 = baseline.getSpo2();
        if (!spo2.hasAlarmLow() || !spo2.getAlarmLow().hasAlarmLowEnabled()) {
            throw new IllegalArgumentException("MONITOR_ALARM_MISSING");
        }
        return SPO2.isolate(baseline).toBuilder().setSpo2(spo2.toBuilder().setAlarmLow(
                spo2.getAlarmLow().toBuilder().setAlarmLowThreshold(threshold))).build();
    }

    public static XiaomiProto.Health withStandingWindow(XiaomiProto.Health baseline,
            int startHour, int startMinute, int endHour, int endMinute) {
        var standing = baseline.getStandingReminder();
        if (!standing.hasStart() || !standing.hasEnd()) throw new IllegalArgumentException("MONITOR_WINDOW_MISSING");
        return STANDING.isolate(baseline).toBuilder().setStandingReminder(standing.toBuilder()
                .setStart(at(standing.getStart(), startHour, startMinute))
                .setEnd(at(standing.getEnd(), endHour, endMinute))).build();
    }

    private static XiaomiProto.HourMinute at(XiaomiProto.HourMinute original, int hour, int minute) {
        if (hour < 0 || hour >= 24 || minute < 0 || minute >= 60) throw new IllegalArgumentException("MONITOR_TIME_INVALID");
        return original.toBuilder().setHour(hour).setMinute(minute).build();
    }

    public Optional<String> describe(XiaomiProto.Health health) {
        return switch (this) {
            case SPO2 -> health.getSpo2().hasMode()
                    ? Optional.of(spo2ModeLabel(health.getSpo2().getMode())) : Optional.empty();
            case STANDING -> health.getStandingReminder().hasEnabled()
                    ? Optional.of(health.getStandingReminder().getEnabled() ? "开启" : "关闭") : Optional.empty();
            case STRESS -> health.getStress().hasAllDayTracking()
                    ? Optional.of(health.getStress().getAllDayTracking() ? "开启" : "关闭") : Optional.empty();
        };
    }
}
