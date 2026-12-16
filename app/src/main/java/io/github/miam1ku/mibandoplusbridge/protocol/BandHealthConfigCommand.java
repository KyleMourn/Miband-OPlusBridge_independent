// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.protocol;

import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto;

/** Band health-monitoring configuration: type 8, the health channel.
 *  Subtypes follow Gadgetbridge's XiaomiHealthService: 8/9 spO2 get/set,
 *  12/13 standing reminder get/set, 14/15 stress get/set.
 *  The band only records what these switches enable, so an empty blood-oxygen
 *  or pressure day in the health page usually means the matching switch is off. */
public final class BandHealthConfigCommand {

    private static final int TYPE_HEALTH = 8;

    private static final int SPO2_GET = 8;
    private static final int SPO2_SET = 9;
    private static final int STANDING_GET = 12;
    private static final int STANDING_SET = 13;
    private static final int STRESS_GET = 14;
    private static final int STRESS_SET = 15;

    /** The band's own threshold choices are 90, 85 and 80. */
    public static final int SPO2_ALARM_DEFAULT = 90;

    private BandHealthConfigCommand() {}

    /** Reads activity goal types, not target amounts. */
    public static XiaomiProto.Command activityGoalsQuery() {
        return XiaomiProto.Command.newBuilder().setType(TYPE_HEALTH).setSubtype(42).build();
    }

    public static XiaomiProto.Command goalReminderQuery() {
        return XiaomiProto.Command.newBuilder().setType(TYPE_HEALTH).setSubtype(21).build();
    }

    public static XiaomiProto.Command goalReminderSet(XiaomiProto.GoalNotification baseline, boolean enabled) {
        if (!baseline.hasEnabled() || baseline.getEnabled() == enabled) {
            throw new IllegalArgumentException("GOAL_REMINDER_BASELINE_REQUIRED");
        }
        var next = baseline.toBuilder().setEnabled(enabled);
        if (!baseline.hasUnknown2()) next.setUnknown2(1);
        return XiaomiProto.Command.newBuilder().setType(TYPE_HEALTH).setSubtype(22)
                .setHealth(XiaomiProto.Health.newBuilder().setGoalNotification(next)).build();
    }

    public static java.util.OptionalInt alternateDurationGoal(XiaomiProto.GoalsConfig goals) {
        int active = 0;
        var seen = new java.util.HashSet<Integer>();
        for (var goal : goals.getCurrentGoalsList()) {
            if (!goal.hasId() || !seen.add(goal.getId())) return java.util.OptionalInt.empty();
            if (goal.getId() == 3 || goal.getId() == 4) {
                if (active != 0) return java.util.OptionalInt.empty();
                active = goal.getId();
            }
        }
        if (active == 0) return java.util.OptionalInt.empty();
        boolean moving = false, standing = false;
        for (var goal : goals.getSupportedGoalsList()) {
            if (!goal.hasId()) return java.util.OptionalInt.empty();
            moving |= goal.getId() == 3;
            standing |= goal.getId() == 4;
        }
        return moving && standing ? java.util.OptionalInt.of(active == 3 ? 4 : 3) : java.util.OptionalInt.empty();
    }

    public static XiaomiProto.Command activityDurationGoal(XiaomiProto.GoalsConfig baseline, int wanted) {
        if (alternateDurationGoal(baseline).orElse(0) != wanted || wanted == 0) {
            throw new IllegalArgumentException("ACTIVITY_DURATION_GOAL_UNAVAILABLE");
        }
        var next = baseline.toBuilder();
        for (int i = 0; i < baseline.getCurrentGoalsCount(); i++) {
            var goal = baseline.getCurrentGoals(i);
            if (goal.getId() == 3 || goal.getId() == 4) next.setCurrentGoals(i, goal.toBuilder().setId(wanted));
        }
        return XiaomiProto.Command.newBuilder().setType(TYPE_HEALTH).setSubtype(43)
                .setHealth(XiaomiProto.Health.newBuilder().setGoalsConfig(next)).build();
    }

    public static XiaomiProto.Command heartRateQuery() {
        return XiaomiProto.Command.newBuilder().setType(TYPE_HEALTH).setSubtype(10).build();
    }

    public static boolean canChangeHeartRateInterval(XiaomiProto.HeartRate hr) {
        var low = hr.getHeartRateAlarmLow();
        return hr.hasDisabled() && !hr.getDisabled() && hr.hasInterval()
                && (hr.getInterval() == 0 || hr.getInterval() == 10)
                && hr.hasAlarmHighEnabled() && hr.hasAlarmHighThreshold()
                && low.hasAlarmLowEnabled() && low.hasAlarmLowThreshold();
    }

    public static XiaomiProto.Command heartRateInterval(XiaomiProto.HeartRate baseline, int minutes) {
        if (!canChangeHeartRateInterval(baseline) || (minutes != 0 && minutes != 10)
                || baseline.getInterval() == minutes) throw new IllegalArgumentException("HEART_RATE_INTERVAL_UNVERIFIED");
        return heartRateSettings(baseline.toBuilder().setInterval(minutes).build());
    }

    public enum HeartRateAlert { HIGH, LOW }

    public static boolean canToggleHeartRateAlert(XiaomiProto.HeartRate baseline, HeartRateAlert alert) {
        if (!canChangeHeartRateInterval(baseline)) return false;
        int threshold = alert == HeartRateAlert.HIGH ? baseline.getAlarmHighThreshold()
                : baseline.getHeartRateAlarmLow().getAlarmLowThreshold();
        return validHeartRateThreshold(alert, threshold);
    }

    public static int[] heartRateThresholdOptions(HeartRateAlert alert) {
        return switch (alert) {
            case HIGH -> new int[]{100, 110, 120, 130, 140, 150};
            case LOW -> new int[]{40, 45, 50};
        };
    }

    private static boolean validHeartRateThreshold(HeartRateAlert alert, int threshold) {
        for (int option : heartRateThresholdOptions(alert)) if (option == threshold) return true;
        return false;
    }

    public static XiaomiProto.HeartRate withHeartRateAlert(XiaomiProto.HeartRate baseline,
            HeartRateAlert alert, boolean enabled) {
        if (!canToggleHeartRateAlert(baseline, alert)) throw new IllegalArgumentException("HEART_RATE_ALERT_UNVERIFIED");
        var settings = baseline.toBuilder();
        return switch (alert) {
            case HIGH -> settings.setAlarmHighEnabled(enabled).build();
            case LOW -> settings.setHeartRateAlarmLow(baseline.getHeartRateAlarmLow().toBuilder()
                    .setAlarmLowEnabled(enabled)).build();
        };
    }

    public static XiaomiProto.Command heartRateAlert(XiaomiProto.HeartRate baseline, HeartRateAlert alert, boolean enabled) {
        return heartRateSettings(withHeartRateAlert(baseline, alert, enabled));
    }

    public static XiaomiProto.HeartRate withHeartRateThreshold(XiaomiProto.HeartRate baseline,
            HeartRateAlert alert, int threshold) {
        boolean enabled = switch (alert) {
            case HIGH -> baseline.getAlarmHighEnabled();
            case LOW -> baseline.getHeartRateAlarmLow().getAlarmLowEnabled();
        };
        if (!enabled || !canToggleHeartRateAlert(baseline, alert) || !validHeartRateThreshold(alert, threshold)) {
            throw new IllegalArgumentException("HEART_RATE_THRESHOLD_UNVERIFIED");
        }
        var settings = baseline.toBuilder();
        return switch (alert) {
            case HIGH -> settings.setAlarmHighThreshold(threshold).build();
            case LOW -> settings.setHeartRateAlarmLow(baseline.getHeartRateAlarmLow().toBuilder()
                    .setAlarmLowThreshold(threshold)).build();
        };
    }

    public static XiaomiProto.Command heartRateThreshold(XiaomiProto.HeartRate baseline, HeartRateAlert alert, int threshold) {
        return heartRateSettings(withHeartRateThreshold(baseline, alert, threshold));
    }

    private static XiaomiProto.Command heartRateSettings(XiaomiProto.HeartRate settings) {
        return XiaomiProto.Command.newBuilder().setType(TYPE_HEALTH).setSubtype(11)
                .setHealth(XiaomiProto.Health.newBuilder().setHeartRate(settings))
                .build();
    }

    /** 0 off, 1 sleep-only, 2 all day. Sleep-only is not exposed by the band UI,
     *  so only off and all-day are offered here. */
    public static XiaomiProto.Command spo2Mode(int mode, boolean alarmEnabled, int alarmThreshold) {
        var alarm = XiaomiProto.Spo2AlarmLow.newBuilder()
                .setAlarmLowEnabled(alarmEnabled)
                .setAlarmLowThreshold(alarmThreshold);
        var spo2 = XiaomiProto.SpO2.newBuilder()
                .setUnknown1(1)
                .setMode(XiaomiProto.Spo2Mode.forNumber(mode))
                .setAlarmLow(alarm);
        return XiaomiProto.Command.newBuilder()
                .setType(TYPE_HEALTH).setSubtype(SPO2_SET)
                .setHealth(XiaomiProto.Health.newBuilder().setSpo2(spo2))
                .build();
    }

    public static XiaomiProto.Command spo2AllDay(boolean on) {
        return spo2Mode(on ? 2 : 0, on, SPO2_ALARM_DEFAULT);
    }

    public static XiaomiProto.Command spo2Query() {
        return XiaomiProto.Command.newBuilder()
                .setType(TYPE_HEALTH).setSubtype(SPO2_GET)
                .setHealth(XiaomiProto.Health.newBuilder()
                        .setSpo2(XiaomiProto.SpO2.newBuilder().setUnknown1(1)))
                .build();
    }

    /** All-day pressure tracking plus the band's relax reminder. */
    public static XiaomiProto.Command stress(boolean allDay, boolean relaxReminder) {
        var stress = XiaomiProto.Stress.newBuilder()
                .setAllDayTracking(allDay)
                .setRelaxReminder(XiaomiProto.RelaxReminder.newBuilder()
                        .setEnabled(relaxReminder)
                        .setUnknown2(0));
        return XiaomiProto.Command.newBuilder()
                .setType(TYPE_HEALTH).setSubtype(STRESS_SET)
                .setHealth(XiaomiProto.Health.newBuilder().setStress(stress))
                .build();
    }

    public static XiaomiProto.Command stressQuery() {
        return XiaomiProto.Command.newBuilder()
                .setType(TYPE_HEALTH).setSubtype(STRESS_GET)
                .setHealth(XiaomiProto.Health.newBuilder()
                        .setStress(XiaomiProto.Stress.newBuilder()))
                .build();
    }

    /** Standing reminder window, HH:MM. The band shows it as 久坐提醒. */
    public static XiaomiProto.Command standingReminder(boolean enabled, int startHour, int startMinute,
            int endHour, int endMinute) {
        var reminder = XiaomiProto.StandingReminder.newBuilder()
                .setEnabled(enabled)
                .setStart(hourMinute(startHour, startMinute))
                .setEnd(hourMinute(endHour, endMinute))
                .setDnd(false)
                .setDndStart(hourMinute(22, 0))
                .setDndEnd(hourMinute(7, 0));
        return XiaomiProto.Command.newBuilder()
                .setType(TYPE_HEALTH).setSubtype(STANDING_SET)
                .setHealth(XiaomiProto.Health.newBuilder().setStandingReminder(reminder))
                .build();
    }

    public static XiaomiProto.Command standingQuery() {
        return XiaomiProto.Command.newBuilder()
                .setType(TYPE_HEALTH).setSubtype(STANDING_GET)
                .setHealth(XiaomiProto.Health.newBuilder()
                        .setStandingReminder(XiaomiProto.StandingReminder.newBuilder()))
                .build();
    }

    private static XiaomiProto.HourMinute hourMinute(int hour, int minute) {
        return XiaomiProto.HourMinute.newBuilder().setHour(hour).setMinute(minute).build();
    }
}
