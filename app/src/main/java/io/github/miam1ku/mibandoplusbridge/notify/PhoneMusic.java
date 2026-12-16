// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.notify;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioManager;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.util.Log;
import io.github.miam1ku.mibandoplusbridge.data.SessionLog;
import io.github.miam1ku.mibandoplusbridge.protocol.BandMusicCommand;
import io.github.miam1ku.mibandoplusbridge.service.BandLiveService;
import java.util.List;

/**
 * Reads the phone's media session from this app's own notification listener.
 * OPPO Health starts its watcher after its listener connects. This ROM leaves that listener disconnected.
 */
public final class PhoneMusic {
    private static final String TAG = "OplusBandBridge";
    private static volatile BandNotificationListener listener;
    private static Handler main;
    private static ActiveSessionsCallback activeSessionsCallback;
    private static MediaController controller;
    private static ControllerCallback controllerCallback;
    private static Snapshot lastSnapshot;
    private static String lastDrop = "";

    record Snapshot(long session, String pkg, int state, int volume, String track, String artist, int duration) {}

    private static final class ControllerCallback extends MediaController.Callback {
        private boolean current() { return currentCallback(controllerCallback, this); }

        @Override public void onPlaybackStateChanged(PlaybackState state) {
            if (current()) publish("state");
        }

        @Override public void onMetadataChanged(android.media.MediaMetadata metadata) {
            if (current()) publish("metadata");
        }

        @Override public void onSessionDestroyed() {
            if (!current()) return;
            replaceController(null);
            publish("destroyed");
        }
    }

    static boolean currentCallback(Object registered, Object incoming) {
        return incoming != null && incoming == registered;
    }

    private static final class ActiveSessionsCallback
            implements MediaSessionManager.OnActiveSessionsChangedListener {
        @Override public void onActiveSessionsChanged(List<MediaController> active) {
            if (currentCallback(activeSessionsCallback, this)) controllers(active);
        }
    }

    private static final BroadcastReceiver volume = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) { publish("volume"); }
    };

    private PhoneMusic() {}

    /** Playback state 3 is playing. 2 and 6 stay paused. Everything else is idle. */
    static int bandState(int playbackState) {
        if (playbackState == PlaybackState.STATE_PLAYING) return 1;
        if (playbackState == PlaybackState.STATE_PAUSED || playbackState == PlaybackState.STATE_BUFFERING) {
            return 2;
        }
        return 0;
    }

    public static boolean attached() { return listener != null; }

    public static void attach(BandNotificationListener service, Handler handler) {
        if (listener == service) return;
        detach();
        main = handler;
        MediaSessionManager manager = service.getSystemService(MediaSessionManager.class);
        if (manager == null) {
            drop("no-manager", "", 0, 0);
            return;
        }
        ComponentName component = new ComponentName(service, BandNotificationListener.class);
        List<MediaController> active;
        var registration = new ActiveSessionsCallback();
        try {
            active = manager.getActiveSessions(component);
            manager.addOnActiveSessionsChangedListener(registration, component, handler);
        } catch (SecurityException denied) {
            drop("denied", "", 0, 0);
            return;
        }
        activeSessionsCallback = registration;
        listener = service;
        controllers(active);
        IntentFilter filter = new IntentFilter("android.media.VOLUME_CHANGED_ACTION");
        try { service.registerReceiver(volume, filter, Context.RECEIVER_NOT_EXPORTED); }
        catch (RuntimeException unavailable) { drop("volume-listener", "", 0, 0); }
        Log.i(TAG, "MUSIC_WATCH attached");
        SessionLog.line(service, "MUSIC_WATCH attached");
    }

    public static void detach() {
        BandNotificationListener service = listener;
        ActiveSessionsCallback registration = activeSessionsCallback;
        activeSessionsCallback = null;
        listener = null;
        if (service == null) return;
        MediaSessionManager manager = service.getSystemService(MediaSessionManager.class);
        if (manager != null && registration != null) {
            try { manager.removeOnActiveSessionsChangedListener(registration); }
            catch (RuntimeException ignored) { }
        }
        try { service.unregisterReceiver(volume); } catch (RuntimeException ignored) { }
        replaceController(null);
        lastSnapshot = null;
        lastDrop = "";
        Log.i(TAG, "MUSIC_WATCH detached");
    }

    /** @return false when this process is not the connected listener, so the caller can try Health */
    public static boolean handle(int key, int volumePercent, boolean refresh) {
        var owner = listener;
        var handler = main;
        if (owner == null || handler == null) return false;
        long session = BandLiveService.notificationSessionId();
        Runnable action = () -> {
            if (listener != owner || !NativeMusic.sameBandSession(session, BandLiveService.notificationSessionId())
                    || !BandLiveService.notificationSessionReady(owner)) return;
            if (refresh) publish("refresh");
            else applyKey(key, volumePercent);
        };
        if (handler.getLooper().isCurrentThread()) { action.run(); return true; }
        return handler.post(action);
    }

    private static void controllers(List<MediaController> active) {
        if (listener == null) return;
        int count = active == null ? 0 : active.size();
        MediaController next = null;
        int rank = -1;
        if (active != null) {
            for (MediaController candidate : active) {
                if (candidate == null) continue;
                PlaybackState state = candidate.getPlaybackState();
                int score = state == null ? 0 : bandState(state.getState()) == 1 ? 3
                        : bandState(state.getState()) == 2 ? 2 : 1;
                if (score > rank) {
                    rank = score;
                    next = candidate;
                }
            }
        }
        replaceController(next);
        String chosen = next == null ? "none" : next.getPackageName();
        Log.i(TAG, "MUSIC_SESSIONS count=" + count + " chosen=" + chosen);
        if (listener != null) SessionLog.line(listener, "MUSIC_SESSIONS count=" + count + " chosen=" + chosen);
        publish("sessions");
    }

    private static void replaceController(MediaController next) {
        if (controller == next) return;
        MediaController previous = controller;
        ControllerCallback registered = controllerCallback;
        // Invalidate the old registration before unregistering: queued callbacks can still run.
        controllerCallback = null;
        controller = next;
        if (previous != null && registered != null) previous.unregisterCallback(registered);
        if (next != null && main != null) {
            var callback = new ControllerCallback();
            controllerCallback = callback;
            next.registerCallback(callback, main);
        }
    }

    private static void publish(String reason) {
        BandNotificationListener service = listener;
        if (service == null) return;
        MediaController current = controller;
        PlaybackState playback = current == null ? null : current.getPlaybackState();
        int state = playback == null ? 0 : bandState(playback.getState());
        int volume = volumePercent(service);
        String pkg = current == null ? "" : current.getPackageName();
        if (!BandLiveService.notificationSessionReady(service)) {
            drop("session", pkg, state, volume);
            return;
        }
        int limit = BandLiveService.notificationPayloadLimit();
        if (limit <= 0) {
            drop("limit", pkg, state, volume);
            return;
        }
        android.media.MediaMetadata metadata = current == null ? null : current.getMetadata();
        String track = metadata == null ? "" : metadata.getString(android.media.MediaMetadata.METADATA_KEY_TITLE);
        String artist = metadata == null ? "" : metadata.getString(android.media.MediaMetadata.METADATA_KEY_ARTIST);
        long positionMs = playback == null ? 0 : playback.getPosition();
        long durationMs = metadata == null ? 0 : metadata.getLong(android.media.MediaMetadata.METADATA_KEY_DURATION);
        int position = positionMs <= 0 ? 0 : (int) Math.min(Integer.MAX_VALUE, positionMs / 1000L);
        int duration = durationMs <= 0 ? 0 : (int) Math.min(Integer.MAX_VALUE, durationMs / 1000L);
        var snapshot = new Snapshot(BandLiveService.notificationSessionId(), pkg, state, volume, track == null ? "" : track,
                artist == null ? "" : artist, duration);
        if (!shouldPublish(lastSnapshot, snapshot, "refresh".equals(reason))) return;
        try {
            var command = state == 0
                    ? BandMusicCommand.nothing(volume)
                    : BandMusicCommand.playback(volume, track == null ? "" : track, artist == null ? "" : artist,
                            position, duration, state == 1);
            var frame = BandMusicCommand.fit(command, limit);
            lastSnapshot = snapshot;
            var handler = main;
            BandLiveService.sendSessionCommand(frame).whenComplete((ignored, failure) -> {
                if (failure != null) handler.post(() -> {
                    if (lastSnapshot == snapshot) lastSnapshot = null;
                    SessionLog.line(service, "MUSIC_SEND_FAILED " + failure.getClass().getSimpleName());
                });
            });
            lastDrop = "";
            String line = "MUSIC_OUT reason=" + reason + " pkg=" + (pkg.isBlank() ? "none" : pkg)
                    + " state=" + state + " volume=" + volume;
            Log.i(TAG, line);
            SessionLog.line(service, line);
        } catch (RuntimeException failure) {
            Log.i(TAG, "MUSIC_SEND_FAILED " + failure.getClass().getSimpleName());
            SessionLog.line(service, "MUSIC_SEND_FAILED " + failure.getClass().getSimpleName());
        }
    }

    static boolean shouldPublish(Snapshot previous, Snapshot current, boolean forced) {
        return forced || !current.equals(previous);
    }

    private static void applyKey(int key, int requestedPercent) {
        BandNotificationListener service = listener;
        MediaController current = controller;
        String pkg = current == null ? "none" : current.getPackageName();
        try {
            if (key == 5) {
                AudioManager audio = service.getSystemService(AudioManager.class);
                if (audio == null) {
                    SessionLog.line(service, "MUSIC_KEY_SKIPPED key=5 reason=no_audio");
                    return;
                }
                int currentPercent = BandMusicCommand.percent(
                        audio.getStreamVolume(AudioManager.STREAM_MUSIC),
                        audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
                int direction = BandMusicCommand.volumeDirection(currentPercent, requestedPercent);
                if (direction == 0) {
                    SessionLog.line(service, "MUSIC_KEY_SKIPPED key=5 reason=unchanged");
                    return;
                }
                audio.adjustStreamVolume(AudioManager.STREAM_MUSIC,
                        direction > 0 ? AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER, 0);
            } else if (current == null) {
                SessionLog.line(service, "MUSIC_KEY_SKIPPED key=" + key + " reason=no_player");
                return;
            } else {
                MediaController.TransportControls controls = current.getTransportControls();
                switch (key) {
                    case 0 -> controls.play();
                    case 1 -> controls.pause();
                    case 3 -> controls.skipToPrevious();
                    case 4 -> controls.skipToNext();
                    default -> {
                        SessionLog.line(service, "MUSIC_KEY_SKIPPED key=" + key + " reason=unsupported");
                        return;
                    }
                }
            }
            Log.i(TAG, "MUSIC_KEY key=" + key + " pkg=" + pkg);
            SessionLog.line(service, "MUSIC_KEY key=" + key + " pkg=" + pkg);
        } catch (RuntimeException failure) {
            Log.i(TAG, "MUSIC_KEY_FAILED key=" + key + " " + failure.getClass().getSimpleName());
            SessionLog.line(service, "MUSIC_KEY_FAILED key=" + key);
        }
    }

    private static int volumePercent(Context context) {
        AudioManager audio = context.getSystemService(AudioManager.class);
        if (audio == null) return 0;
        return BandMusicCommand.percent(audio.getStreamVolume(AudioManager.STREAM_MUSIC),
                audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
    }

    private static void drop(String reason, String pkg, int state, int volume) {
        String line = reason + " " + pkg + " " + state + " " + volume;
        if (line.equals(lastDrop)) return;
        lastDrop = line;
        String message = "MUSIC_DROP reason=" + reason + " pkg=" + (pkg == null || pkg.isBlank() ? "none" : pkg)
                + " state=" + state + " volume=" + volume;
        Log.i(TAG, message);
        if (listener != null) SessionLog.line(listener, message);
    }
}
