// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.notify;

import android.content.Context;
import android.service.notification.StatusBarNotification;
import io.github.miam1ku.mibandoplusbridge.HostIdentity;
import io.github.miam1ku.mibandoplusbridge.integration.PhoneAlarmProvider;

/** OPPO clock ringing is a foreground notification. The band gets the phone-alarm packet, not a normal push. */
public final class PhoneAlarmNotice {
    public static final String CLOCK = io.github.miam1ku.mibandoplusbridge.HostIdentity.COLOROS_CLOCK;
    /** AlarmSnoozeService foreground id. A countdown, not a ringing alarm. */
    static final int SNOOZE_NOTIFICATION_ID = -1018;
    /** TimerService, the timer floating window, and the stopwatch service share the klaxon channel. */
    private static final int TIMER_SERVICE_ID = -1014;
    private static final int TIMER_FLOATING_ID = -1015;
    private static final int STOPWATCH_SERVICE_ID = -1016;
    private PhoneAlarmNotice() {}

    public static boolean followSystemClock(Context context) {
        return io.github.miam1ku.mibandoplusbridge.data.LocalPrefs.open(context, "notification-settings")
                .getBoolean("followSystemClock", true);
    }

    public static boolean setFollowSystemClock(Context context, boolean enabled) {
        return io.github.miam1ku.mibandoplusbridge.data.LocalPrefs.open(context, "notification-settings")
                .edit().putBoolean("followSystemClock", enabled).commit();
    }

    public static boolean mayStartSystemAlarm(boolean following, long session) {
        return following && session != 0;
    }

    public static boolean ringing(String pkg, int flags, String channel, int id, boolean fullScreen) {
        if (!HostIdentity.isPhoneClock(pkg)
                || channel == null || channel.contains("next.alarm")) return false;
        if (id == SNOOZE_NOTIFICATION_ID || runningClockTool(id, channel)) return false;
        boolean service = (flags & android.app.Notification.FLAG_FOREGROUND_SERVICE) != 0;
        // ColorOS 17 posts the klaxon on this channel. Timer and stopwatch services use it too.
        if ("clock_foreground_service_channel_id".equals(channel)) return service;
        if (id == Integer.MIN_VALUE || id == -1017) return true;
        if (!channel.contains("alarmclock")) return false;
        return fullScreen || service;
    }

    /** A running timer or stopwatch. The band has no packet for either, so the clock alarm stays on the phone. */
    private static boolean runningClockTool(int id, String channel) {
        if (id == TIMER_SERVICE_ID || id == TIMER_FLOATING_ID || id == STOPWATCH_SERVICE_ID) return true;
        return channel.contains("timer") || channel.contains("stopwatch");
    }

    public static boolean ringing(StatusBarNotification item) {
        if (item == null || item.getNotification() == null) return false;
        android.app.Notification notification = item.getNotification();
        return ringing(item.getPackageName(), notification.flags, notification.getChannelId(),
                item.getId(), notification.fullScreenIntent != null);
    }

    public static void posted(Context context, StatusBarNotification item) {
        if (!ringing(item)) return;
        CharSequence title = item.getNotification().extras == null ? null
                : item.getNotification().extras.getCharSequence(android.app.Notification.EXTRA_TITLE);
        relay(context, item.getPackageName(), item.getKey(), false, title == null ? "" : title.toString());
    }

    public static void removed(Context context, StatusBarNotification item) {
        if (item != null) relay(context, item.getPackageName(), item.getKey(), true, "");
    }

    /** Notification fallback mirrors alert/clear only; it cannot act on the phone clock. */
    public static void relay(Context context, String clock, String key, boolean removed, String label) {
        if (context == null || !HostIdentity.isPhoneClock(clock) || key == null || key.isBlank()) return;
        String title = label == null ? "" : label.strip();
        if (title.length() > 40) title = title.substring(0, 40);
        PhoneAlarmProvider.notification(context, clock, key, removed, title);
    }
}
