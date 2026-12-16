// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.hook;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Bundle;
import android.os.Handler;
import android.util.Log;
import io.github.miam1ku.mibandoplusbridge.BuildConfig;
import io.github.miam1ku.mibandoplusbridge.hook.xposed.HookRuntime;
import io.github.miam1ku.mibandoplusbridge.integration.PhoneWeatherSource;

/** Runs in the user-selected weather app; no vendor content-provider permissions are changed. */
final class PhoneWeatherHook {
    private static final String TAG = "BridgePhoneWeather";
    private static final long REFRESH_TIMEOUT_MS = 7_000;

    private PhoneWeatherHook() {}

    static void install(Context host) {
        var worker = new Handler(HookRuntime.thread("bridge-phone-weather").getLooper());
        HookRuntime.receive(host, new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                if (!isOrderedBroadcast() || !PhoneWeatherSource.ACTION.equals(intent.getAction())
                        || !BuildConfig.APPLICATION_ID.equals(getSentFromPackage())) return;
                if (!intent.getBooleanExtra(PhoneWeatherSource.REFRESH, false)) {
                    setResult(Activity.RESULT_OK, null, snapshot(context, null));
                    return;
                }
                var result = goAsync();
                var request = new RefreshRequest(context, worker, result);
                worker.postDelayed(request.timeout, REFRESH_TIMEOUT_MS);
                request.start();
            }
        }, new IntentFilter(PhoneWeatherSource.ACTION), PhoneWeatherSource.PERMISSION,
                worker, Context.RECEIVER_EXPORTED);
    }

    private static Bundle snapshot(Context context, PhoneWeatherCache.RefreshBaseline baseline) {
        var reply = new Bundle();
        try {
            long now = System.currentTimeMillis();
            var sample = PhoneWeatherCache.read(context, now);
            if (baseline != null && !PhoneWeatherCache.bandKey(baseline.locationKey()).equals(sample.locationKey())) {
                throw new IllegalStateException("WEATHER_PHONE_REFRESH_FAILED");
            }
            if (baseline != null && !hasNewObservation(baseline.publishedAtMs(), sample.publishedAtMs())) {
                throw new IllegalStateException("WEATHER_PHONE_NO_NEW_OBSERVATION");
            }
            reply.putString(PhoneWeatherSource.SNAPSHOT, PhoneWeatherSource.encode(sample, now));
            reply.putString(PhoneWeatherSource.STATUS, "OK");
            reply.putBoolean(PhoneWeatherSource.REFRESH, baseline != null);
        } catch (Exception | LinkageError failure) {
            reply.putString(PhoneWeatherSource.STATUS, PhoneWeatherSource.sourceFailure(failure.getMessage()));
        }
        return reply;
    }

    // A successful vendor callback can also represent HTTP 304 and thus no new observation.
    static boolean hasNewObservation(Long previous, long observed) {
        return observed > 0 && (previous == null || observed > previous);
    }

    private static final class RefreshRequest {
        final Context context;
        final Handler worker;
        final BroadcastReceiver.PendingResult result;
        final Runnable timeout = () -> finish(null, "timeout");
        boolean done;

        RefreshRequest(Context context, Handler worker, BroadcastReceiver.PendingResult result) {
            this.context = context;
            this.worker = worker;
            this.result = result;
        }

        void start() {
            try {
                var baseline = PhoneWeatherCache.refreshBaseline(context);
                boolean started = OnePlusWeatherRefresh.request(context.getClassLoader(), baseline.locationKey(),
                        success -> worker.post(() -> finish(success ? baseline : null,
                                success ? "vendor-success" : "vendor-failure")));
                if (!started) finish(null, "privacy-not-agreed");
            } catch (Exception | LinkageError failure) {
                finish(null, "unavailable:" + failure.getClass().getSimpleName());
            }
        }

        void finish(PhoneWeatherCache.RefreshBaseline baseline, String reason) {
            if (done) return;
            done = true;
            worker.removeCallbacks(timeout);
            try {
                Bundle reply = new Bundle();
                if (baseline != null) {
                    reply = snapshot(context, baseline);
                } else {
                    reply.putString(PhoneWeatherSource.STATUS, switch (reason) {
                        case "timeout" -> "WEATHER_PHONE_REFRESH_TIMEOUT";
                        case "privacy-not-agreed" -> "WEATHER_PHONE_PRIVACY_REQUIRED";
                        default -> "WEATHER_PHONE_REFRESH_FAILED";
                    });
                }
                Log.i(TAG, "manual refresh: " + reason + "; confirmed="
                        + reply.getBoolean(PhoneWeatherSource.REFRESH));
                result.setResult(Activity.RESULT_OK, null, reply);
            } finally {
                result.finish();
            }
        }
    }
}
