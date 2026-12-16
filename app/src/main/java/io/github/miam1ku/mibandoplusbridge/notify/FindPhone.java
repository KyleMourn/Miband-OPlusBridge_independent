// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.notify;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.RingtoneManager;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import io.github.miam1ku.mibandoplusbridge.data.SessionLog;
import io.github.miam1ku.mibandoplusbridge.protocol.BandSystemCommand;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto;

/** Plays the phone ringtone locally, without the OPPO Health process or a hook. */
public final class FindPhone {
    // Kept for the existing host music broadcast, which shares this signature permission.
    public static final String PERMISSION = io.github.miam1ku.mibandoplusbridge.BuildConfig.APPLICATION_ID + ".permission.FIND_PHONE";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final FindPhoneRing RING = new FindPhoneRing(MAIN::postDelayed);

    private FindPhone() {}

    public static void onBandCommand(Context context, XiaomiProto.Command command, Object session) {
        if (session == null) return;
        var action = BandSystemCommand.findPhone(command);
        if (action == BandSystemCommand.FindPhone.START) {
            start(context, session).thenAccept(accepted ->
                    SessionLog.line(context, "FIND_PHONE_BAND action=start accepted=" + accepted));
        } else if (action == BandSystemCommand.FindPhone.STOP) {
            dispatch(() -> {
                boolean accepted = RING.stopSession(session);
                SessionLog.line(context, "FIND_PHONE_BAND action=stop accepted=" + accepted);
            });
        }
    }

    public static CompletionStage<Boolean> start(Context context) {
        return start(context, null);
    }

    private static CompletionStage<Boolean> start(Context context, Object session) {
        var result = new CompletableFuture<Boolean>();
        Context app = context.getApplicationContext();
        dispatch(() -> {
            try {
                boolean started = RING.start(session, () -> {
                    var uri = RingtoneManager.getActualDefaultRingtoneUri(app, RingtoneManager.TYPE_RINGTONE);
                    if (uri == null) return null;
                    var tone = RingtoneManager.getRingtone(app, uri);
                    if (tone == null) return null;
                    tone.setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build());
                    tone.setLooping(true);
                    try {
                        tone.play();
                    } catch (RuntimeException failure) {
                        try { tone.stop(); } catch (RuntimeException ignored) { }
                        throw failure;
                    }
                    return () -> {
                        try { tone.stop(); } catch (RuntimeException ignored) { }
                        Log.i("OplusBandBridge", "FIND_PHONE local_stop");
                    };
                });
                Log.i("OplusBandBridge", "FIND_PHONE local_request=" + started);
                result.complete(started);
            } catch (RuntimeException failure) {
                Log.i("OplusBandBridge", "FIND_PHONE local_unavailable");
                result.complete(false);
            }
        });
        return result;
    }

    public static void stop(Context ignored) { stop(); }

    public static void stop() { dispatch(RING::stop); }

    public static void stopSession(Object session) { dispatch(() -> RING.stopSession(session)); }

    private static void dispatch(Runnable action) {
        if (Looper.myLooper() == Looper.getMainLooper()) action.run();
        else MAIN.post(action);
    }
}
