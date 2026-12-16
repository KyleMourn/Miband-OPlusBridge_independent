// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.oplus;

import io.github.miam1ku.mibandoplusbridge.hook.OHealthSleepPlan;
import io.github.miam1ku.mibandoplusbridge.hook.OHealthSleepPlan.Day;
import io.github.miam1ku.mibandoplusbridge.hook.OHealthSleepPlan.Night;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

final class SleepOverview {
    private SleepOverview() {}

    static LocalDate firstDay(long now, ZoneId zone) {
        return date(OHealthSleepPlan.sleepDate(now, zone)).minusDays(6);
    }

    static List<Day> week(List<Night> nights, LocalDate first) {
        LocalDate end = first.plusDays(7);
        return OHealthSleepPlan.days(nights).stream()
                .filter(day -> !date(day.date()).isBefore(first) && date(day.date()).isBefore(end))
                .toList();
    }

    static Night preferred(Day day) {
        return day.mainSession() != null ? day.mainSession() : day.nights().get(day.nights().size() - 1);
    }

    record Trend(List<Float> values, List<String> dates, List<String> durations) {}

    static Trend trend(List<Day> days, LocalDate first) {
        var values = new ArrayList<Float>(7);
        var dates = new ArrayList<String>(7);
        var durations = new ArrayList<String>(7);
        for (int i = 0; i < 7; i++) {
            LocalDate calendarDate = first.plusDays(i);
            int key = calendarDate.getYear() * 10000 + calendarDate.getMonthValue() * 100 + calendarDate.getDayOfMonth();
            Day recorded = days.stream().filter(day -> day.date() == key).findFirst().orElse(null);
            long minutes = recorded == null ? 0 : recorded.sleepMinutes();
            values.add((float) minutes);
            dates.add(calendarDate.getMonthValue() + "/" + calendarDate.getDayOfMonth());
            durations.add(recorded == null ? "—" : String.format(Locale.ROOT, "%d:%02d", minutes / 60, minutes % 60));
        }
        return new Trend(List.copyOf(values), List.copyOf(dates), List.copyOf(durations));
    }

    static boolean hasStages(Night night) {
        return night.segments().stream().anyMatch(segment -> switch (segment.sleepState()) {
            case OHealthSleepPlan.DEEP, OHealthSleepPlan.LIGHT, OHealthSleepPlan.REM -> true;
            default -> false;
        });
    }

    static boolean includesUnstaged(Night night) {
        return night.segments().stream().anyMatch(segment -> segment.sleepState() == OHealthSleepPlan.UNSTAGED);
    }

    private static LocalDate date(int value) {
        return LocalDate.of(value / 10000, value / 100 % 100, value % 100);
    }
}
