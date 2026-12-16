// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.service;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import android.os.UserManager;
import android.provider.Settings;
import io.github.miam1ku.mibandoplusbridge.data.SessionLog;

/** One app-owned, wall-clock, one-shot phone alarm. All receivers and components are private. */
public final class BridgePhoneAlarm {
    private static final String AT = "at";
    private static final String FILE = "bridge-phone-alarm";
    private static final String ELAPSED = "elapsed";
    private static final String BOOT = "boot";
    private static final String ATTEMPTS = "attempts";
    private static final String MISSED = "missed";
    private static final String MIGRATED = "migrated";
    static final String FIRE = "bridge-alarm-fire";
    static final String CONTROL = "bridge-alarm-control";
    static final long SNOOZE_MS = 5 * 60 * 1000L;
    private static final long MAX_LATE_MS = 5 * 60 * 1000L;
    static final long START_RETRY_MS = 15_000;
    private static final int START_ATTEMPTS = 3;
    private static long pendingStart;
    private static long pendingUntil;
    private BridgePhoneAlarm() {}

    private static synchronized android.content.SharedPreferences prefs(Context c) {
        var current = c.createDeviceProtectedStorageContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
        if (!current.getBoolean(MIGRATED, false) && userUnlocked(c)) {
            var old = c.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
            var edit = current.edit().putBoolean(MIGRATED, true);
            long at = old.getLong(AT, 0);
            if (at > 0 && !current.contains(AT)) edit.putLong(AT, at);
            if (edit.commit()) old.edit().remove(AT).commit();
        }
        return current;
    }
    public static boolean userUnlocked(Context c) {
        var manager = c.getSystemService(UserManager.class);
        return manager != null && manager.isUserUnlocked();
    }

    private record Alarm(long at, long elapsed, int boot, int attempts) {
        boolean monotonic(int currentBoot) { return elapsed > 0 && boot >= 0 && boot == currentBoot; }
    }

    private static Alarm alarm(Context c) {
        var p = prefs(c);
        return new Alarm(p.getLong(AT, 0), p.getLong(ELAPSED, 0), p.getInt(BOOT, -1), p.getInt(ATTEMPTS, 0));
    }

    private static int boot(Context c) {
        return Settings.Global.getInt(c.getContentResolver(), Settings.Global.BOOT_COUNT, -1);
    }

    public static long scheduledAt(Context c) {
        Alarm value = alarm(c);
        if (value.at() <= 0 || !value.monotonic(boot(c))) return value.at();
        return System.currentTimeMillis() + value.elapsed() - SystemClock.elapsedRealtime();
    }
    public static boolean missed(Context c) { return prefs(c).getBoolean(MISSED, false); }
    public static boolean ringing(Context c) { return BridgeAlarmRingService.isRinging(); }
    public static boolean starting(Context c) { return BridgeAlarmRingService.isStarting(); }
    public static boolean canSchedule(Context c) {
        var manager = c.getSystemService(AlarmManager.class);
        return manager != null && manager.canScheduleExactAlarms();
    }

    public static synchronized boolean schedule(Context c, long at) {
        if (ringing(c) || starting(c) || pendingStart != 0 || at <= System.currentTimeMillis()) return false;
        return arm(c, new Alarm(at, 0, -1, 0));
    }

    private static boolean store(Context c, Alarm value, boolean missed) {
        return prefs(c).edit().putLong(AT, value.at()).putLong(ELAPSED, value.elapsed()).putInt(BOOT, value.boot())
                .putInt(ATTEMPTS, value.attempts()).putBoolean(MISSED, missed).putBoolean(MIGRATED, true).commit();
    }

    private static boolean arm(Context c, Alarm value) {
        if (!canSchedule(c)) return false;
        Alarm previous = alarm(c);
        boolean wasMissed = missed(c);
        if (!store(c, value, false)) return false;
        try {
            register(c, value, false);
        } catch (RuntimeException failure) {
            store(c, previous, wasMissed);
            return false;
        }
        if (previous.at() != value.at()) cancelIntent(c, previous.at());
        changed(c);
        return true;
    }

    private static void register(Context c, Alarm alarm, boolean delayed) {
        long at = alarm.at();
        var show = PendingIntent.getActivity(c, 0, new Intent(c,
                io.github.miam1ku.mibandoplusbridge.oplus.BridgeAlarmActivity.class), PendingIntent.FLAG_IMMUTABLE);
        var fire = PendingIntent.getBroadcast(c, 0, fireIntent(c, at), PendingIntent.FLAG_IMMUTABLE);
        var manager = c.getSystemService(AlarmManager.class);
        long elapsed = SystemClock.elapsedRealtime();
        if (alarm.monotonic(boot(c)) && !delayed) {
            long due = Math.max(elapsed, alarm.elapsed());
            manager.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, due, fire);
        } else {
            // Alarm-clock delivery is not subject to the per-app allow-while-idle retry quota.
            long now = System.currentTimeMillis();
            manager.setAlarmClock(new AlarmManager.AlarmClockInfo(delayed ? now + START_RETRY_MS : Math.max(at, now), show), fire);
        }
    }

    private static Intent fireIntent(Context c, long at) {
        return new Intent(c, Receiver.class).setAction(FIRE).setData(android.net.Uri.parse("bridge-alarm://fire/" + at))
                .putExtra(AT, at);
    }

    private static void cancelIntent(Context c, long at) {
        if (at <= 0) return;
        var fire = PendingIntent.getBroadcast(c, 0, fireIntent(c, at),
                PendingIntent.FLAG_NO_CREATE | PendingIntent.FLAG_IMMUTABLE);
        if (fire != null) {
            try {
                c.getSystemService(AlarmManager.class).cancel(fire);
                fire.cancel();
            } catch (RuntimeException failure) {
                // The stored timestamp is authoritative; any late delivery is rejected.
                SessionLog.line(c, "BRIDGE_ALARM_CANCEL_DELIVERY_FAILED");
            }
        }
    }

    public static synchronized boolean cancel(Context c) {
        long at = alarm(c).at();
        if (at == 0 || !store(c, new Alarm(0, 0, -1, 0), false)) return false;
        pendingStart = 0;
        cancelIntent(c, at);
        changed(c);
        return true;
    }

    public static synchronized void restore(Context c) {
        Alarm current = alarm(c);
        if (current.at() <= 0 || ringing(c) || starting(c)) return;
        if (pendingStart != 0 && SystemClock.elapsedRealtime() < pendingUntil) return;
        pendingStart = 0;
        if (missedDeadline(remaining(c, current), current.attempts())) {
            markMissed(c, current.at());
            return;
        }
        try { if (canSchedule(c)) register(c, current, false); }
        catch (RuntimeException denied) { log(c, "BRIDGE_ALARM_RESTORE_FAILED"); }
    }

    private static long remaining(Context c, Alarm alarm) {
        return remaining(alarm.at(), alarm.elapsed(), alarm.boot(), boot(c),
                System.currentTimeMillis(), SystemClock.elapsedRealtime());
    }

    static long remaining(long at, long elapsed, int storedBoot, int currentBoot, long wallNow, long elapsedNow) {
        return elapsed > 0 && storedBoot >= 0 && currentBoot == storedBoot ? elapsed - elapsedNow : at - wallNow;
    }

    static boolean missedDeadline(long remainingMs, int attempts) {
        return remainingMs < -MAX_LATE_MS || attempts >= START_ATTEMPTS;
    }

    private static void markMissed(Context c, long at) {
        if (store(c, new Alarm(0, 0, -1, 0), true)) cancelIntent(c, at);
        pendingStart = 0;
        log(c, "BRIDGE_ALARM_MISSED");
        changed(c);
    }

    static synchronized boolean claim(Context c, long at) {
        Alarm value = alarm(c);
        long nowElapsed = SystemClock.elapsedRealtime();
        if (at <= 0 || at != value.at() || ringing(c) || starting(c)
                || (pendingStart != 0 && nowElapsed < pendingUntil)) return false;
        long left = remaining(c, value);
        if (left > 0) { restore(c); return false; }
        if (missedDeadline(left, value.attempts())) { markMissed(c, at); return false; }
        if (!store(c, new Alarm(at, value.elapsed(), value.boot(), value.attempts() + 1), false)) return false;
        // Keep a persisted scheduled alarm until the service really starts playback. The watchdog
        // covers a killed process between the broadcast and foreground service startup.
        try { register(c, value, true); }
        catch (RuntimeException unavailable) { log(c, "BRIDGE_ALARM_RETRY_REGISTRATION_FAILED"); }
        pendingStart = at;
        pendingUntil = nowElapsed + START_RETRY_MS - 1000;
        return true;
    }

    static synchronized boolean canStart(Context c, long at) {
        Alarm value = alarm(c);
        long left = remaining(c, value);
        return at > 0 && at == value.at() && at == pendingStart && left <= 0 && left >= -MAX_LATE_MS;
    }

    static synchronized boolean confirmStart(Context c, long at) {
        if (!canStart(c, at) || !store(c, new Alarm(0, 0, -1, 0), false)) return false;
        pendingStart = 0;
        cancelIntent(c, at);
        changed(c);
        return true;
    }

    static synchronized void startFailed(Context c, long at) {
        if (pendingStart == at) pendingStart = 0;
        Alarm current = alarm(c);
        if (current.at() != at) return;
        if (missedDeadline(remaining(c, current), current.attempts())) markMissed(c, at);
        else if (canSchedule(c)) {
            try { register(c, current, true); }
            catch (RuntimeException unavailable) { log(c, "BRIDGE_ALARM_RETRY_REGISTRATION_FAILED"); }
        }
        changed(c);
    }

    static boolean acceptsDelivery(long scheduled, long received, long now) {
        return scheduled > 0 && received == scheduled && now >= scheduled && now - scheduled <= MAX_LATE_MS;
    }

    public static boolean control(Context c, int op) {
        return BridgeAlarmRingService.perform(c, op, 0, 0);
    }

    public static boolean fromBand(Context c, int op, int id, long session) {
        return BridgeAlarmRingService.perform(c, op, id, session);
    }

    static synchronized boolean snooze(Context c) {
        int currentBoot = boot(c);
        if (currentBoot < 0) return false;
        return arm(c, new Alarm(System.currentTimeMillis() + SNOOZE_MS,
                SystemClock.elapsedRealtime() + SNOOZE_MS, currentBoot, 0));
    }

    static void log(Context c, String message) {
        if (userUnlocked(c)) SessionLog.line(c, message);
        else android.util.Log.i("OplusBandBridge", message);
    }

    public static final String STATE_CHANGED = io.github.miam1ku.mibandoplusbridge.BuildConfig.APPLICATION_ID
            + ".BRIDGE_ALARM_STATE";
    static void changed(Context c) {
        c.sendBroadcast(new Intent(STATE_CHANGED).setPackage(c.getPackageName()));
    }

    public static final class Receiver extends BroadcastReceiver {
        @Override public void onReceive(Context c, Intent intent) {
            if (FIRE.equals(intent.getAction())) {
                long at = intent.getLongExtra(AT, 0);
                if (!claim(c, at)) return;
                try {
                    c.startForegroundService(new Intent(c, BridgeAlarmRingService.class).putExtra(AT, at));
                } catch (RuntimeException unavailable) {
                    startFailed(c, at);
                    log(c, "BRIDGE_ALARM_START_FAILED");
                }
                changed(c);
            } else if (CONTROL.equals(intent.getAction())) {
                BridgeAlarmRingService.performLocal(c, intent.getIntExtra("op", 0),
                        intent.getIntExtra("ring", 0));
            } else if (AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED.equals(intent.getAction())
                    || Intent.ACTION_LOCKED_BOOT_COMPLETED.equals(intent.getAction())) {
                restore(c);
            }
        }
    }
}
