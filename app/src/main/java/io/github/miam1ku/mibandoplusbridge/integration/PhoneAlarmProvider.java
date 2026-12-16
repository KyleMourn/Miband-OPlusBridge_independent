// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.integration;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.Messenger;
import io.github.miam1ku.mibandoplusbridge.HostIdentity;
import io.github.miam1ku.mibandoplusbridge.data.SessionLog;
import io.github.miam1ku.mibandoplusbridge.notify.PhoneAlarmNotice;
import io.github.miam1ku.mibandoplusbridge.protocol.BandAlarmCommand;
import io.github.miam1ku.mibandoplusbridge.service.BandLiveService;

/** Clock process to bridge. Only the OPPO clock uid may call. */
public final class PhoneAlarmProvider extends ContentProvider {
    /** A narrow, non-persistable visibility grant; call() still checks the clock UID. */
    public static void exposeToClock(Context context) {
        Uri operationUri = Uri.parse("content://"
                + io.github.miam1ku.mibandoplusbridge.BuildConfig.APPLICATION_ID + ".phone-alarm/operation");
        for (String clock : java.util.List.of(HostIdentity.COLOROS_CLOCK, HostIdentity.ONEPLUS_CLOCK)) {
            if (!HostIdentity.installed(context, clock)) continue;
            try {
                context.grantUriPermission(clock, operationUri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (RuntimeException denied) {
                android.util.Log.i("OplusBandBridge", "CLOCK_VISIBILITY_GRANT_FAILED " + denied.getClass().getSimpleName());
            }
        }
    }
    private static volatile PhoneAlarmDelivery delivery;

    private static synchronized PhoneAlarmDelivery delivery(Context context) {
        if (delivery == null) {
            Context app = context.getApplicationContext() == null ? context : context.getApplicationContext();
            delivery = new PhoneAlarmDelivery(BandLiveService::notificationSessionId,
                    (session, hook, op, id, at, label) -> {
                        if (hook) SessionLog.line(app, "ALARM_PHONE op=" + op);
                        return BandLiveService.sendOwnedAlarmCommand(session, BandAlarmCommand.operation(op, id, at, label))
                                .whenComplete((ignored, failure) -> SessionLog.line(app,
                                        (hook ? "OPPO_ALARM_TRANSPORT" : "OPPO_ALARM_NOTICE")
                                                + " op=" + op + " ack=" + (failure == null)));
                    });
        }
        return delivery;
    }

    private static long readySession(Context context) {
        long session = BandLiveService.notificationSessionId();
        return session != 0 && BandLiveService.notificationSessionReady(context) ? session : 0;
    }

    public static void notification(Context context, String clock, String key, boolean removed, String label) {
        long session = readySession(context);
        delivery(context).notice(session, clock, !removed && PhoneAlarmNotice.followSystemClock(context),
                key, removed, (int) (System.currentTimeMillis() / 1000L), label);
    }

    /** Band dismissed or snoozed. Calls the messenger the clock left when it started ringing. */
    public static void offer(int op, int id, long session) {
        PhoneAlarmDelivery active = delivery;
        PhoneAlarmDelivery.Reply reply = active == null ? null : active.takeReply(session, op, id);
        if (reply != null) reply.send(op, id);
    }

    private static void reply(Messenger messenger, int op, int id) {
        android.os.Message message = android.os.Message.obtain();
        message.arg1 = op;
        message.arg2 = id;
        try {
            messenger.send(message);
        } catch (android.os.RemoteException closed) {
            android.util.Log.i("OplusBandBridge", "CLOCK_ALARM_REPLY_DEAD");
        }
    }

    static boolean matchesRing(int activeId, long activeSession, int id, long session) {
        // An ID-less reply may belong to an earlier alarm still displayed on the band.
        return PhoneAlarmDelivery.matchesRing(activeId, activeSession, id, session);
    }

    @Override public boolean onCreate() { return true; }


    @Override public Bundle call(String method, String arg, Bundle extras) {
        if (!clockCaller()) return null;
        String clock = getCallingPackage();
        if (!HostIdentity.isPhoneClock(clock)) return null;
        if ("status".equals(method)) {
            io.github.miam1ku.mibandoplusbridge.data.SessionLog.line(getContext(),
                    "CLOCK_HOOK " + (extras == null ? "" : extras.getString("hook", "")));
            Bundle status = new Bundle();
            status.putString("status", "QUEUED");
            return status;
        }
        if (!"operation".equals(method) || extras == null) return null;
        Messenger reply = extras.getParcelable("reply", Messenger.class);
        int op = extras.getInt("op", -1);
        int id = extras.getInt("id", -1);
        if (op < 0 || op > 2 || id < 0) return null;
        int alertTimeSec = extras.getInt("alertTimeSec", -1);
        String label = extras.getString("label");
        long identity = Binder.clearCallingIdentity();
        try {
            Context context = getContext();
            long session = readySession(context);
            boolean send;
            if (op == 0) {
                boolean following = PhoneAlarmNotice.followSystemClock(context);
                if (!PhoneAlarmNotice.mayStartSystemAlarm(following, session)) {
                    SessionLog.line(context, "OPPO_ALARM_SKIPPED reason=" + (following ? "no_link" : "setting_off"));
                }
                send = delivery(context).ring(session, clock, following, id, alertTimeSec, label,
                        reply == null ? null : (action, alarmId) -> reply(reply, action, alarmId));
            } else {
                send = delivery(context).stop(session, clock, op, id);
            }
            Bundle result = new Bundle();
            result.putString("status", send ? "QUEUED" : "NO_NEW_EVENT");
            return result;
        } catch (IllegalArgumentException rejected) {
            return null;
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }

    private boolean clockCaller() {
        Context context = getContext();
        if (context == null) return false;
        String[] packages = context.getPackageManager().getPackagesForUid(Binder.getCallingUid());
        if (packages == null) return false;
        for (String name : packages) {
            if (HostIdentity.isPhoneClock(name)) return true;
        }
        return false;
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sort) {
        throw new SecurityException("PHONE_ALARM_IPC_ONLY");
    }
    @Override public String getType(Uri uri) { return null; }
    @Override public Uri insert(Uri uri, ContentValues values) { throw new SecurityException("PHONE_ALARM_IPC_ONLY"); }
    @Override public int delete(Uri uri, String selection, String[] args) {
        throw new SecurityException("PHONE_ALARM_IPC_ONLY");
    }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) {
        throw new SecurityException("PHONE_ALARM_IPC_ONLY");
    }
}
