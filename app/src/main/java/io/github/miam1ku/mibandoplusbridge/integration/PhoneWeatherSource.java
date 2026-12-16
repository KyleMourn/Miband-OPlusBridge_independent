// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.integration;

import android.app.Activity;
import android.app.BroadcastOptions;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import io.github.miam1ku.mibandoplusbridge.BuildConfig;
import io.github.miam1ku.mibandoplusbridge.protocol.BandWeatherEncoder;
import io.github.miam1ku.mibandoplusbridge.protocol.BandWeatherEncoder.Sample;
import org.json.JSONArray;
import org.json.JSONObject;

/** The bridge requests a bounded forecast, never access to the weather app database. */
public final class PhoneWeatherSource {
    public static final String PACKAGE = "net.oneplus.weather";
    public static final String ACTION = BuildConfig.APPLICATION_ID + ".READ_PHONE_WEATHER";
    public static final String PERMISSION = BuildConfig.APPLICATION_ID + ".permission.READ_PHONE_WEATHER";
    public static final String SNAPSHOT = "snapshot";
    public static final String STATUS = "status";
    public static final String REFRESH = "refresh";
    private static final String PREFS = "phone-weather";
    private static final long HOUR = 3_600_000L;
    private static final int MAX_SNAPSHOT = 32_768;
    private static final String NO_RESPONSE = "WEATHER_PHONE_SCOPE_REQUIRED";
    private static final long REQUEST_TIMEOUT_MS = 8_000;
    private static CompletableFuture<Reading> pendingRead;
    private static CompletableFuture<Reading> pendingRefresh;

public enum Origin { BRIDGE_CACHE, PHONE_CACHE, PHONE_REFRESHED }

    public record Reading(Sample sample, Origin origin) {}

    private PhoneWeatherSource() {}

    public static boolean available(Context context) {
        try {
            return context.getPackageManager().getApplicationInfo(PACKAGE, 0).enabled;
        } catch (android.content.pm.PackageManager.NameNotFoundException unavailable) {
            return false;
        }
    }

    private static final class Worker {
        static final Handler HANDLER = start();
        private static Handler start() {
            HandlerThread thread = new HandlerThread("phone-weather-source");
            thread.start();
            return new Handler(thread.getLooper());
        }
    }

    public static CompletionStage<Sample> refresh(Context context) {
        return read(context).thenApply(Reading::sample);
    }

    public static CompletionStage<Reading> read(Context context) {
        return read(context, false);
    }

    public static synchronized CompletionStage<Reading> read(Context context, boolean refreshFirst) {
        if (!available(context)) {
            return CompletableFuture.failedFuture(new IllegalStateException("WEATHER_PHONE_UNAVAILABLE"));
        }
        var pending = refreshFirst ? pendingRefresh : pendingRead;
        if (pending != null && !pending.isDone()) return pending.minimalCompletionStage();
        var result = new CompletableFuture<Reading>();
        if (refreshFirst) pendingRefresh = result;
        else pendingRead = result;
        Context app = context.getApplicationContext();
        Handler worker = Worker.HANDLER;
        worker.post(() -> request(app, result, worker, refreshFirst));
        return result.minimalCompletionStage();
    }

    private static void request(Context app, CompletableFuture<Reading> result, Handler worker,
                                boolean refreshFirst) {
Runnable timeout = () -> completeWithoutReply(app, result, refreshFirst);
        long deadline = SystemClock.uptimeMillis() + REQUEST_TIMEOUT_MS;
        worker.postAtTime(timeout, deadline + (refreshFirst ? 8_000 : 0));
        attempt(app, result, worker, timeout, deadline, 0, refreshFirst);
    }

    static long retryDelayMs(int attempt, long remainingMs) {
        long delay = switch (attempt) {
            case 0 -> 1_000;
            case 1, 2, 3 -> 2_000;
            default -> 0;
        };
        return delay < remainingMs ? delay : 0;
    }

    private static void attempt(Context app, CompletableFuture<Reading> result, Handler worker,
                                Runnable timeout, long deadline, int attempt, boolean refreshFirst) {
        if (result.isDone()) return;
        try {
            // Only a receiver in the scoped weather package can change this ordered result.
            var options = BroadcastOptions.makeBasic().setShareIdentityEnabled(true);
            app.sendOrderedBroadcast(new Intent(ACTION).setPackage(PACKAGE).putExtra(REFRESH, refreshFirst)
                            .addFlags(Intent.FLAG_RECEIVER_FOREGROUND), null, options.toBundle(), new BroadcastReceiver() {
                        @Override public void onReceive(Context context, Intent intent) {
                            if (result.isDone()) return;
                            try {
                                Bundle reply = getResultExtras(false);
                                if (getResultCode() != Activity.RESULT_OK || reply == null) {
                                    // Wait briefly for the system card to reconnect the weather process.
                                    // The bridge cannot invoke the privileged card provider itself.
                                    long delay = retryDelayMs(attempt, deadline - SystemClock.uptimeMillis());
                                    if (delay > 0) {
                                        worker.postDelayed(() -> attempt(app, result, worker, timeout,
                                                deadline, attempt + 1, refreshFirst), delay);
                                    } else {
                                        worker.removeCallbacks(timeout);
                                        completeWithoutReply(app, result, refreshFirst);
                                    }
                                    return;
                                }
                                worker.removeCallbacks(timeout);
                                String status = reply.getString(STATUS, "");
                                if (!"OK".equals(status)) {
                                    // Do not keep sending the old city after a confirmed source failure.
                                    if (!refreshFirst) clearCached(app);
                                    throw new IllegalStateException(sourceFailure(status));
                                }
                                Origin origin = replyOrigin(refreshFirst, reply.getBoolean(REFRESH));
                                String json = reply.getString(SNAPSHOT);
                                long now = System.currentTimeMillis();
                                Sample sample;
                                try { sample = decode(json, now); }
                                catch (Exception invalid) { clearCached(app); throw invalid; }
                                app.getSharedPreferences(PREFS, 0).edit().putString(SNAPSHOT, json)
                                        .putLong("readAtMs", now).apply();
                                result.complete(new Reading(sample, origin));
                            } catch (Exception error) {
                                worker.removeCallbacks(timeout);
                                result.completeExceptionally(error);
                            }
                        }
                    }, worker, Activity.RESULT_CANCELED, null, null);
        } catch (RuntimeException unavailable) {
            worker.removeCallbacks(timeout);
            completeWithoutReply(app, result, refreshFirst);
        }
    }

    static Origin replyOrigin(boolean refreshFirst, boolean refreshConfirmed) {
        if (!refreshFirst) return Origin.PHONE_CACHE;
        if (!refreshConfirmed) throw new IllegalStateException("WEATHER_PHONE_REFRESH_FAILED");
        return Origin.PHONE_REFRESHED;
    }

    private static void completeWithoutReply(Context app, CompletableFuture<Reading> result, boolean refreshFirst) {
        if (result.isDone()) return;
        if (refreshFirst) {
            result.completeExceptionally(new IllegalStateException(NO_RESPONSE));
            return;
        }
        try {
            result.complete(new Reading(cached(app), Origin.BRIDGE_CACHE));
        } catch (Exception unavailable) {
            result.completeExceptionally(new IllegalStateException(NO_RESPONSE));
        }
    }

    private static void clearCached(Context context) {
        context.getSharedPreferences(PREFS, 0).edit().clear().apply();
    }

    public static Sample cached(Context context) throws Exception {
        var prefs = context.getSharedPreferences(PREFS, 0);
        long now = System.currentTimeMillis();
        String json = prefs.getString(SNAPSHOT, null);
        if (json == null) throw new IllegalStateException("WEATHER_PHONE_CACHE_EMPTY");
        long readAt = prefs.getLong("readAtMs", 0);
        return decodeStored(json, readAt, now);
    }

    static Sample decodeStored(String json, long readAt, long now) throws Exception {
        // Cache reuse never advances the provider observation time or the last successful read.
        if (readAt <= 0 || readAt > now || now - readAt > 6 * HOUR) {
            throw new IllegalStateException("WEATHER_SOURCE_STALE");
        }
        return decode(json, now);
    }

    static Sample decode(String json, long now) throws Exception {
        if (json == null || json.length() > MAX_SNAPSHOT) throw new IllegalArgumentException("WEATHER_DATA_INVALID");
        JSONObject value = new JSONObject(json);
        if (value.getJSONArray("daily").length() > 7 || value.getJSONArray("hourly").length() > 23) {
            throw new IllegalArgumentException("WEATHER_DATA_INVALID");
        }
        return validate(BandWeatherEncoder.parse(value), now);
    }

    public static Sample validate(Sample sample, long now) {
        BandWeatherEncoder.validateForecast(sample);
        if (!BandWeatherEncoder.acceptableCityCode(sample.locationKey())
                || sample.daily().isEmpty() || sample.hourly().isEmpty()) {
            throw new IllegalArgumentException("WEATHER_FORECAST_INCOMPLETE");
        }
        if (sample.publishedAtMs() > now + HOUR || now - sample.publishedAtMs() > 6 * HOUR) {
            throw new IllegalStateException("WEATHER_FORECAST_STALE");
        }
        return sample;
    }

    public static String sourceFailure(String status) {
        return switch (status == null ? "" : status) {
case "WEATHER_PHONE_CACHE_EMPTY", "WEATHER_PHONE_UNSUPPORTED", "WEATHER_FORECAST_STALE",
                    "WEATHER_PHONE_REFRESH_FAILED", "WEATHER_PHONE_REFRESH_TIMEOUT", "WEATHER_PHONE_PRIVACY_REQUIRED",
                    "WEATHER_PHONE_NO_NEW_OBSERVATION",
                    "WEATHER_FORECAST_INCOMPLETE" -> status;
            default -> "WEATHER_PHONE_UNSUPPORTED";
        };
    }

    public static String encode(Sample sample, long now) throws Exception {
        validate(sample, now);
        var days = new JSONArray();
        for (var day : sample.daily()) {
            days.put(new JSONObject().put("timeMs", day.timeMs()).put("dayCode", day.dayCode())
                    .put("nightCode", day.nightCode()).put("minTemp", day.minTemp()).put("maxTemp", day.maxTemp())
                    .put("sunriseMs", day.sunriseMs()).put("sunsetMs", day.sunsetMs()));
        }
        var hours = new JSONArray();
        for (var hour : sample.hourly()) {
            hours.put(new JSONObject().put("timeMs", hour.timeMs()).put("conditionCode", hour.conditionCode())
                    .put("temperature", hour.temperature()));
        }
        return new JSONObject().put("locationKey", sample.locationKey()).put("cityName", sample.cityName())
                .put("locationName", sample.locationName()).put("timezone", sample.timezone()).put("unit", sample.unit())
                .put("publishedAtMs", sample.publishedAtMs()).put("conditionCode", sample.conditionCode())
                .put("temperature", sample.temperature()).put("humidity", sample.humidityPercent())
                .put("aqi", sample.aqi()).put("windPower", sample.windPower()).put("windDegree", sample.windDegree())
                .put("uvIndex", sample.uvIndex()).put("pressure", sample.pressure())
                .put("daily", days).put("hourly", hours).toString();
    }
}
