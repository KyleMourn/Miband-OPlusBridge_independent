// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.service;

import android.app.*;
import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.RingtoneManager;
import android.media.ToneGenerator;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import io.github.miam1ku.mibandoplusbridge.data.SessionLog;
import io.github.miam1ku.mibandoplusbridge.protocol.BandAlarmCommand;

public final class BridgeAlarmRingService extends Service {
    private static final String CHANNEL = "bridge-phone-alarm-ring";
    private static final int NOTIFICATION = 0x4241;
    private static final int ID_MIN = 0x40000000;
    private static final long RING_LIMIT_MS = 120_000;
    private static final long AUDIO_START_LIMIT_MS = 8_000;
    private static volatile Ring active;
    private record Ring(BridgeAlarmRingService owner, int id, long session) {}
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable deadline = () -> end("timeout", 1);
    private final Runnable audioDeadline = this::fallbackTone;
    private final Runnable fallbackPulse = this::pulse;
    private MediaPlayer player;
    private ToneGenerator tone;
    private volatile long pendingAt;
    static boolean isRinging() { Ring ring = active; return ring != null && ring.owner().pendingAt == 0; }
    static boolean isStarting() { Ring ring = active; return ring != null && ring.owner().pendingAt != 0; }

    static boolean acceptsBandAction(int activeId, long activeSession, int id, long session) {
        return session != 0 && session == activeSession && activeId == id;
    }

    static boolean perform(Context context, int op, int id, long session) {
        if (op != 1 && op != 2) return false;
        Ring ring = active;
        if (ring == null) return false;
        if (session != 0 && !acceptsBandAction(ring.id(), ring.session(), id, session)) return false;
        if (Looper.myLooper() == Looper.getMainLooper()) return ring.owner().act(ring, op, session);
        ring.owner().handler.post(() -> ring.owner().act(ring, op, session));
        return true;
    }

    static void performLocal(Context context, int op, int id) {
        Ring ring = active;
        if (ring != null && ring.id() == id && (op == 1 || op == 2)) ring.owner().act(ring, op, 0);
    }

    private boolean act(Ring ring, int op, long session) {
        if (active != ring || (session != 0 && BandLiveService.notificationSessionId() != session)) return false;
        if (pendingAt != 0 && op == 2) return false;
        if (op == 2 && !BridgePhoneAlarm.snooze(this)) {
            SessionLog.line(this, "BRIDGE_ALARM_SNOOZE_FAILED");
            return false;
        }
        end(op == 2 ? "snoozed" : "stopped", op);
        return true;
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (active != null) return START_NOT_STICKY;
        long at = intent == null ? 0 : intent.getLongExtra("at", 0);
        if (!BridgePhoneAlarm.canStart(this, at)) { stopSelf(); return START_NOT_STICKY; }
        pendingAt = at;
        int id = ID_MIN | (int) (at & 0x3fffffffL);
        try { startForeground(NOTIFICATION, notification(id)); }
        catch (RuntimeException unavailable) {
            BridgePhoneAlarm.log(this, "BRIDGE_ALARM_NOTIFICATION_FAILED");
            BridgePhoneAlarm.startFailed(this, at);
            pendingAt = 0;
            stopSelf();
            return START_NOT_STICKY;
        }
        long session = BridgePhoneAlarm.userUnlocked(this) ? BandLiveService.notificationSessionId() : 0;
        if (session != 0 && !BandLiveService.notificationSessionReady(this)) session = 0;
        active = new Ring(this, id, session);
        BridgePhoneAlarm.changed(this);
        handler.postDelayed(audioDeadline, AUDIO_START_LIMIT_MS);
        try {
            player = new MediaPlayer();
            player.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build());
            var sound = RingtoneManager.getActualDefaultRingtoneUri(this, RingtoneManager.TYPE_ALARM);
            if (sound == null) sound = android.provider.Settings.System.DEFAULT_RINGTONE_URI;
            player.setDataSource(this, sound);
            player.setLooping(true);
            player.setOnPreparedListener(p -> {
                if (p != player || active == null || active.owner() != this) return;
                try { p.start(); }
                catch (RuntimeException unavailable) { fallbackTone(); return; }
                if (!audioStarted()) failStart();
            });
            player.setOnErrorListener((p, what, extra) -> { if (p == player) fallbackTone(); return true; });
            player.prepareAsync();
        } catch (Exception unavailable) {
            fallbackTone();
        }
        return START_NOT_STICKY;
    }

    private boolean audioStarted() {
        handler.removeCallbacks(audioDeadline);
        if (pendingAt == 0) return active != null && active.owner() == this;
        long at = pendingAt;
        if (!BridgePhoneAlarm.confirmStart(this, at)) return false;
        pendingAt = 0;
        BridgePhoneAlarm.log(this, "BRIDGE_ALARM_AUDIO_STARTED");
        BridgePhoneAlarm.changed(this);
        try { getSystemService(NotificationManager.class).notify(NOTIFICATION, notification(active.id())); }
        catch (RuntimeException unavailable) { BridgePhoneAlarm.log(this, "BRIDGE_ALARM_NOTIFICATION_REFRESH_FAILED"); }
        handler.postDelayed(deadline, RING_LIMIT_MS);
        long seconds = at / 1000L;
        send(active, 0, seconds <= Integer.MAX_VALUE ? (int) seconds : -1);
        return true;
    }

    private void fallbackTone() {
        if (active == null || active.owner() != this || tone != null) return;
        handler.removeCallbacks(audioDeadline);
        releasePlayer();
        BridgePhoneAlarm.log(this, "BRIDGE_ALARM_FALLBACK_TONE");
        try {
            tone = new ToneGenerator(AudioManager.STREAM_ALARM, 80);
            if (!tone.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 800)) { failStart(); return; }
        } catch (RuntimeException unavailable) { failStart(); return; }
        if (!audioStarted()) { failStart(); return; }
        handler.postDelayed(fallbackPulse, 1200);
    }

    private void pulse() {
        if (tone == null || active == null || active.owner() != this) return;
        if (!tone.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 800)) { failStart(); return; }
        handler.postDelayed(fallbackPulse, 1200);
    }

    private void failStart() {
        BridgePhoneAlarm.log(this, "BRIDGE_ALARM_AUDIO_FAILED");
        end("audio_failed", 1);
    }

    private void releasePlayer() {
        var owned = player;
        player = null;
        if (owned != null) owned.release();
    }

    private Notification notification(int id) {
        var mgr = getSystemService(NotificationManager.class);
        var channel = new NotificationChannel(CHANNEL, "桥接手机闹钟", NotificationManager.IMPORTANCE_HIGH);
        channel.setSound(null, null);
        mgr.createNotificationChannel(channel);
        var open = PendingIntent.getActivity(this, 0, new Intent(this,
                io.github.miam1ku.mibandoplusbridge.oplus.BridgeAlarmActivity.class), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentTitle("桥接手机闹钟")
                .setContentText(pendingAt != 0 ? "正在启动闹钟" : "一次性闹钟正在响铃").setCategory(Notification.CATEGORY_ALARM)
                .setContentIntent(open).setOngoing(true)
                .addAction(new Notification.Action.Builder(null, "停止", action(id, 1)).build())
                .addAction(new Notification.Action.Builder(null, "稍后提醒", action(id, 2)).build()).build();
    }

    private PendingIntent action(int id, int op) {
        var intent = new Intent(this, BridgePhoneAlarm.Receiver.class).setAction(BridgePhoneAlarm.CONTROL)
                .setData(android.net.Uri.parse("bridge-alarm://control/" + id + "/" + op))
                .putExtra("op", op).putExtra("ring", id);
        return PendingIntent.getBroadcast(this, 0, intent, PendingIntent.FLAG_IMMUTABLE);
    }

    private void send(Ring ring, int op, int at) {
        if (ring == null || ring.session() == 0 || !BandLiveService.notificationSessionReady(this)) return;
        BandLiveService.sendOwnedAlarmCommand(ring.session(), BandAlarmCommand.operation(op, ring.id(), at,
                op == 0 ? "桥接手机闹钟" : "")).whenComplete((ignored, error) ->
                SessionLog.line(this, "BRIDGE_ALARM_BAND op=" + op + " ack=" + (error == null)));
    }

    private void end(String reason, int op) {
        Ring ring = active;
        if (ring == null || ring.owner() != this) return;
        active = null;
        handler.removeCallbacks(deadline);
        handler.removeCallbacks(audioDeadline);
        handler.removeCallbacks(fallbackPulse);
        releasePlayer();
        if (tone != null) { tone.release(); tone = null; }
        long at = pendingAt;
        pendingAt = 0;
        if (at != 0) {
            if ("stopped".equals(reason)) BridgePhoneAlarm.cancel(this);
            else BridgePhoneAlarm.startFailed(this, at);
        }
        BridgePhoneAlarm.log(this, "BRIDGE_ALARM_END reason=" + reason);
        if (at == 0) send(ring, op, -1);
        stopForeground(STOP_FOREGROUND_REMOVE);
        BridgePhoneAlarm.changed(this);
        stopSelf();
    }

    @Override public void onDestroy() {
        end("service_stopped", 1);
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
