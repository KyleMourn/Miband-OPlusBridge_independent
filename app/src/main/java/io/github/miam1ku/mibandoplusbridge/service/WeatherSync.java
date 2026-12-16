// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.service;

import android.content.Context;
import io.github.miam1ku.mibandoplusbridge.integration.PhoneWeatherSource;
import io.github.miam1ku.mibandoplusbridge.data.SessionLog;
import io.github.miam1ku.mibandoplusbridge.protocol.BandWeatherEncoder;
import io.github.miam1ku.mibandoplusbridge.protocol.LiveCommandQueue;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.function.Supplier;

/** Weather transactions run on the service's single-thread coordinator. The live session owns the socket. */
public final class WeatherSync implements AutoCloseable {
    public static final class Failure extends IllegalStateException {
        public final String code;
        public Failure(String code) { super(code); this.code = code; }
    }

enum Operation { REFRESH, IF_CHANGED, INSPECT, SEND, SEND_FRESH }
    private final Context context;
    private final Supplier<LiveCommandQueue> queue;
    private final ScheduledExecutorService coordinator;
    private volatile boolean closed;
    private volatile boolean awaitingCities;
    /** History sync owns the radio until {@link #releaseForecast(int)} for this epoch. */
    private record ForecastGate(int epoch, boolean deferred) {}
    private volatile ForecastGate forecastGate = new ForecastGate(0, false);
    private CompletableFuture<Void> active;
    private Operation operation;
    private LiveCommandQueue transactionQueue;
    private int transactionForecastEpoch;
    private OpenMeteoClient.City transactionStandaloneCity;
    private BandWeatherEncoder.Sample lastSent;
    private LiveCommandQueue lastSentQueue;
    private String lastLoggedStatus;

    public WeatherSync(Context context, Supplier<LiveCommandQueue> queue,
                       ScheduledExecutorService coordinator) {
        this.context = context.getApplicationContext();
        this.queue = queue;
        this.coordinator = coordinator;
    }

    public CompletionStage<Void> refreshAndSend() {
        return submit(Operation.REFRESH, null);
    }

    /** A manual push must distinguish transport completion from an automatic deferral. */
    public CompletionStage<Void> refreshAndSendManually() {
        return submit(Operation.REFRESH, null, true);
    }

    /**
     * The connect burst also lists and pulls activity files. This firmware drops the GATT
     * link when a weather forecast (10/0) is written while that transfer is still open,
     * and the service then reconnects three seconds later. Hold forecasts off the radio
     * until the history round finishes. Returns the epoch {@link #releaseForecast(int)} must pass.
     */
    public synchronized int deferForecast() {
        int epoch = forecastGate.epoch() + 1;
        forecastGate = new ForecastGate(epoch, true);
        return epoch;
    }

    /** One forecast after the matching history round. A stale epoch is a session that already ended. */
    public synchronized void releaseForecast(int epoch) {
        if (!forecastGate.deferred() || epoch != forecastGate.epoch()) return;
        forecastGate = new ForecastGate(epoch, false);
        refreshAndSend();
    }
    /** Idle poll. The watch's own weather request still uses {@link #refreshAndSend()}. */
    public CompletionStage<Void> sendIfChanged() { return submit(Operation.IF_CHANGED, null); }
    public CompletionStage<Void> inspectCities(BandWeatherEncoder.Sample sample) {
        return submit(Operation.INSPECT, sample);
    }
    public CompletionStage<Void> send(BandWeatherEncoder.Sample sample) { return submit(Operation.SEND, sample); }

    public CompletionStage<Void> sendFresh(BandWeatherEncoder.Sample sample) {
        return submit(Operation.SEND_FRESH, sample, true);
    }

    CompletionStage<Void> submitStandalone(BandWeatherEncoder.Sample sample, boolean inspect,
                                            OpenMeteoClient.City city) {
        return submit(inspect ? Operation.INSPECT : Operation.SEND_FRESH, sample, true,
                java.util.Objects.requireNonNull(city));
    }

    private CompletionStage<Void> submit(Operation requested, BandWeatherEncoder.Sample sample) {
        return submit(requested, sample, requested == Operation.SEND || requested == Operation.INSPECT);
    }

    static CompletionStage<Void> forecastDeferred(boolean explicit) {
        return explicit ? CompletableFuture.failedFuture(new Failure("WEATHER_HISTORY_BUSY"))
                : CompletableFuture.completedFuture(null);
    }

    static boolean canShareResult(Operation active, Operation requested) {
        // Only source-driven operations have no caller-specific preview to validate.
        return active == requested && sourceDriven(requested);
    }

    private static boolean sourceDriven(Operation requested) {
        return requested == Operation.REFRESH || requested == Operation.IF_CHANGED;
    }

    private CompletionStage<Void> submit(Operation requested, BandWeatherEncoder.Sample sample, boolean explicit) {
        return submit(requested, sample, explicit, null);
    }

    private CompletionStage<Void> submit(Operation requested, BandWeatherEncoder.Sample sample, boolean explicit,
                                         OpenMeteoClient.City selectedCity) {
        CompletableFuture<Void> result = new CompletableFuture<>();
        try {
            coordinator.execute(() -> {
                if (closed) { result.completeExceptionally(new Failure("WEATHER_CLOSED")); return; }
                ForecastGate admission = forecastGate;
                if (admission.deferred()) { relay(forecastDeferred(explicit), result); return; }
                if (active != null && currentTransaction(active)) {
                    if (canShareResult(operation, requested)) relay(active, result);
                    else result.completeExceptionally(new Failure("WEATHER_BUSY"));
                    return;
                }
                active = result;
                operation = requested;
                transactionQueue = queue.get();
                transactionForecastEpoch = admission.epoch();
                transactionStandaloneCity = selectedCity;
                if (!currentTransaction(result)) return;
                try {
                    if (requested == Operation.SEND_FRESH || selectedCity != null) {
                        // Use only the snapshot from the successful manual refresh. The
                        // existing per-frame snapshot checks reject a concurrent change.
                        queryCities(freshSnapshot(sample));
                        return;
                    }
                    PhoneWeatherSource.refresh(context).whenComplete((latest, failure) -> dispatch(() -> {
                        if (!currentTransaction(result)) return;
                        try {
                            if (failure != null) {
                                finish(code(failure));
                                return;
                            }
                            if (sourceDriven(requested)) deliver(latest);
                            else queryCities(requireSamePreview(sample, latest));
                        } catch (Exception invalid) { finish(code(invalid)); }
                    }));
                } catch (Exception failure) { finish(code(failure)); }
            });
        } catch (RejectedExecutionException stopped) {
            result.completeExceptionally(new Failure("WEATHER_CLOSED"));
        }
        return result;
    }

    private static void relay(CompletionStage<Void> source, CompletableFuture<Void> target) {
        source.whenComplete((ignored, error) -> {
            if (error == null) target.complete(null); else target.completeExceptionally(error);
        });
    }

    static BandWeatherEncoder.Sample requireSamePreview(BandWeatherEncoder.Sample displayed,
                                                        BandWeatherEncoder.Sample current) {
        if (displayed == null || !displayed.equals(current)) throw new Failure("WEATHER_PREVIEW_CHANGED");
        return current;
    }

    private BandWeatherEncoder.Sample freshSnapshot(BandWeatherEncoder.Sample displayed) throws Exception {
        if (transactionStandaloneCity != null) {
            return requireStandalonePreview(displayed, transactionStandaloneCity,
                    StandaloneWeatherCity.readManual(context), System.currentTimeMillis());
        }
        return requireSamePreview(displayed, PhoneWeatherSource.cached(context));
    }

    static BandWeatherEncoder.Sample requireStandalonePreview(BandWeatherEncoder.Sample sample,
            OpenMeteoClient.City selected, OpenMeteoClient.City current, long now) {
        if (sample == null || selected == null || !selected.equals(current)
                || !selected.bandKey().equals(sample.locationKey())) {
            throw new Failure("WEATHER_PREVIEW_CHANGED");
        }
        return PhoneWeatherSource.validate(sample, now);
    }

    private void deliver(BandWeatherEncoder.Sample sample) {
        if (operation == Operation.IF_CHANGED && !transmitForecast(false,
                lastSentQueue, transactionQueue, lastSent, sample)) {
            skipUnchanged();
            return;
        }
        queryCities(sample);
    }

    /**
     * Status 1: this band has no city list. Status 2: weather was never primed, so the list
     * is empty. Either way the phone city is added and the forecast still goes out.
     */
    static boolean unsupportedCityList(XiaomiProto.Command command) {
        return command != null && command.getType() == 10 && command.getSubtype() == 5
                && command.hasStatus() && (command.getStatus() == 1 || command.getStatus() == 2);
    }

    static XiaomiProto.WeatherLocations cityReviewLocations(XiaomiProto.Command response) {
        if (unsupportedCityList(response)) return XiaomiProto.WeatherLocations.getDefaultInstance();
        if (response == null || response.getType() != 10 || response.getSubtype() != 5
                || (response.hasStatus() && response.getStatus() != 0)
                || !response.hasWeather() || !response.getWeather().hasLocations()) {
            throw new Failure("WEATHER_CITY_LIST_INVALID");
        }
        return response.getWeather().getLocations();
    }

    enum CityReadback { CONFIRMED, UNAVAILABLE, MISSING }

    static CityReadback verifyStandaloneCity(XiaomiProto.Command response, String key) {
        if (unsupportedCityList(response)) return CityReadback.UNAVAILABLE;
        var locations = cityReviewLocations(response);
        for (var location : locations.getLocationList()) {
            if (key.equals(location.getCode())) return CityReadback.CONFIRMED;
        }
        return CityReadback.MISSING;
    }

    /** A watch request always transmits. An idle poll keeps the same forecast off the radio. */
    static boolean transmitForecast(boolean forced, Object sentQueue, Object activeQueue, BandWeatherEncoder.Sample lastSent,
                                    BandWeatherEncoder.Sample current) {
        return forced || !sameSession(sentQueue, activeQueue) || lastSent == null || current == null || !lastSent.equals(current);
    }

    static boolean sameSession(Object captured, Object current) {
        return captured != null && captured == current;
    }

    private boolean currentTransaction(CompletableFuture<Void> transaction) {
        if (transaction == null || active != transaction) return false;
        ForecastGate current = forecastGate;
        String blocked = transactionBlock(closed, transactionQueue, queue.get(),
                current.deferred(), transactionForecastEpoch, current.epoch());
        if (blocked != null) {
            finish(blocked);
            return false;
        }
        return true;
    }

    static String transactionBlock(boolean closed, Object captured, Object current, boolean historyBusy,
                                   int capturedEpoch, int currentEpoch) {
        if (closed) return "WEATHER_CLOSED";
        if (!sameSession(captured, current)) return "WEATHER_DISCONNECTED";
        return historyBusy || capturedEpoch != currentEpoch ? "WEATHER_HISTORY_BUSY" : null;
    }

    private void queryCities(BandWeatherEncoder.Sample sample) {
        CompletableFuture<Void> transaction = active;
        if (!currentTransaction(transaction)) return;
        awaitingCities = true;
        record("WEATHER_READING_CITIES");
        transactionQueue.requestWeatherCities()
                .whenComplete((response, failure) -> dispatch(() -> {
                    if (!currentTransaction(transaction)) return;
                    awaitingCities = false;
                    if (failure != null) { finish("WEATHER_TRANSPORT_FAILED"); return; }
                    if (response != null && response.hasStatus() && response.getStatus() != 0 && !unsupportedCityList(response)) {
                        finish("WEATHER_BAND_REJECTED");
                        return;
                    }
                    try {
                        XiaomiProto.WeatherLocations cities = cityReviewLocations(response);
                        BandWeatherEncoder.Sample fresh = freshSnapshot(sample);
                        if (unsupportedCityList(response)) {
                            SessionLog.line(context, "WEATHER_CITIES unsupported");
                            if (operation == Operation.INSPECT) {
                                saveReview(fresh, cities);
                                finish(null);
                                return;
                            }
                            sendCurrentCity(transaction, fresh);
                            return;
                        }
                        SessionLog.line(context, "WEATHER_CITIES raw=" + cities.getLocationCount()
                                + " accepted=" + BandWeatherEncoder.acceptedCityCount(cities));
                        saveReview(fresh, cities);
                        if (operation == Operation.INSPECT) { finish(null); return; }
                        publish(transaction, fresh, cities);
                    } catch (Exception invalid) { finish(code(invalid)); }
                }));
    }

    private void saveReview(BandWeatherEncoder.Sample sample, XiaomiProto.WeatherLocations cities) {
        var prefs = context.getSharedPreferences("weather-city-review", 0);
        var edit = prefs.edit().putString("sourceKey", sample.locationKey())
                .putString("sourceCity", sample.cityName()).putString("sourcePlace", sample.locationName());
        int count = 0;
        for (var city : cities.getLocationList()) {
            if (!BandWeatherEncoder.acceptableCityCode(city.getCode()) || !city.hasName()
                    || city.getName().isBlank() || city.getName().length() > 80) continue;
            edit.putString("bandCode" + count, city.getCode()).putString("bandName" + count, city.getName());
            count++;
        }
        for (int i = count; i < prefs.getInt("bandCount", 0); i++) edit.remove("bandCode" + i).remove("bandName" + i);
        if (!edit.putInt("bandCount", count).commit()) throw new Failure("WEATHER_CITY_STORAGE_FAILED");

    }
    /** 10/5 status 1 or 2 has no list to edit. Try adding this one city without changing others. */
    private void sendCurrentCity(CompletableFuture<Void> transaction, BandWeatherEncoder.Sample fresh) {
        writeCity(transaction, fresh, BandWeatherEncoder.addCurrentLocation(fresh), true);
    }

    private void publish(CompletableFuture<Void> transaction, BandWeatherEncoder.Sample fresh,
                         XiaomiProto.WeatherLocations cities) {
        try {
            // Preserve cities already configured on the band; do not delete any to make room.
            var plan = BandWeatherEncoder.planStandaloneCity(fresh, cities);
            writeCity(transaction, fresh, plan.write(), false);
        } catch (Exception invalid) { finish(code(invalid)); }
    }

    private void writeCity(CompletableFuture<Void> transaction, BandWeatherEncoder.Sample fresh,
                           XiaomiProto.Command write, boolean initiallyUnreadable) {
        if (!currentTransaction(transaction)) return;
        if (write == null) {
            sendFrame(transaction, fresh, BandWeatherEncoder.encode(fresh), 0);
            return;
        }
        try { freshSnapshot(fresh); }
        catch (Exception changed) { finish(code(changed)); return; }
        SessionLog.line(context, "WEATHER_SET_CURRENT_CITY");
        int subtype = write.getSubtype();
        transactionQueue.request(write, 10, subtype).whenComplete((set, setFailure) -> dispatch(() -> {
            if (!currentTransaction(transaction)) return;
            if (setFailure != null) { finish("WEATHER_TRANSPORT_FAILED"); return; }
            if (set == null || set.getType() != 10 || set.getSubtype() != 7) {
                finish("WEATHER_CITY_UNCONFIRMED");
                return;
            }
            int status = set.hasStatus() ? set.getStatus() : 0;
            if (status != 0 && status != 3) { finish("WEATHER_BAND_REJECTED"); return; }
            confirmStandaloneCity(transaction, fresh, initiallyUnreadable && status == 0);
        }));
    }

    private void confirmStandaloneCity(CompletableFuture<Void> transaction, BandWeatherEncoder.Sample sample,
                                       boolean initiallyUnreadable) {
        if (!currentTransaction(transaction)) return;
        awaitingCities = true;
        transactionQueue.requestWeatherCities()
                .whenComplete((response, failure) -> dispatch(() -> {
                    if (!currentTransaction(transaction)) return;
                    awaitingCities = false;
                    if (failure != null) { finish("WEATHER_TRANSPORT_FAILED"); return; }
                    try {
                        CityReadback readback = verifyStandaloneCity(response, sample.locationKey());
                        if (!acceptsStandaloneCityReadback(readback, initiallyUnreadable)) {
                            finish("WEATHER_CITY_UNCONFIRMED");
                            return;
                        }
                        SessionLog.line(context, "WEATHER_CITY_READBACK result=" + readback);
                        sendFrame(transaction, sample, BandWeatherEncoder.encode(sample), 0);
                    } catch (Exception invalid) { finish(code(invalid)); }
                }));
    }

    static boolean acceptsStandaloneCityReadback(CityReadback readback, boolean initiallyUnreadable) {
        // Some firmware explicitly reports the city list unavailable even after an accepted add.
        return readback == CityReadback.CONFIRMED || (initiallyUnreadable && readback == CityReadback.UNAVAILABLE);
    }

    private void sendFrame(CompletableFuture<Void> transaction, BandWeatherEncoder.Sample sample,
                           List<XiaomiProto.Command> frames, int index) {
        if (!currentTransaction(transaction)) return;
        if (index == frames.size()) {
            lastSent = sample;
            lastSentQueue = transactionQueue;
            completeConfirmedForecast(() -> {
                rememberCurrent(sample);
                SessionLog.line(context, deliveryEvent(transactionStandaloneCity != null));
            }, () -> finish(null));
            return;
        }
        try {
            freshSnapshot(sample);
            transactionQueue.send(frames.get(index)).whenComplete((ignored, failure) -> dispatch(() -> {
                if (!currentTransaction(transaction)) return;
                if (failure != null) finish("WEATHER_TRANSPORT_FAILED");
                else sendFrame(transaction, sample, frames, index + 1);
            }));
        } catch (Exception failure) { finish(code(failure)); }
    }

    /** Called before queue.onCommand by the sole socket reader; only schedules work. */
    public void onCommand(XiaomiProto.Command command, LiveCommandQueue source) {
        if (closed || command.getType() != 10 || !sameSession(source, queue.get())) return;
        boolean ownCityResponse = command.getSubtype() == 5 && awaitingCities;
        dispatch(() -> {
            if (closed || !sameSession(source, queue.get())) return;
            if (active != null && !currentTransaction(active)) return;
            if (command.hasStatus() && command.getStatus() != 0) {
                // 10/5 status 1 or 2: no city list. The request handler adds the phone city.
                // 10/7: 1 means this device has no single-city add; 3 means the city is already there.
                // 10/8 status 1: remove is unsupported. The following add still runs.
                if (unsupportedCityList(command) && awaitingCities) return;
                if (command.getSubtype() == 7 && (command.getStatus() == 1 || command.getStatus() == 3)) return;
                if (command.getSubtype() == 8 && command.getStatus() == 1) return;
                if (active != null) finish("WEATHER_BAND_REJECTED");
                else record("WEATHER_BAND_REJECTED");
                return;
            }
            if (command.getSubtype() == 5 && !ownCityResponse) refreshAndSend();
            else if (command.getSubtype() == 3 && command.hasWeather() && command.getWeather().hasLocation()) {
                var review = context.getSharedPreferences("weather-city-review", 0);
                String current = review.getString("currentLocationKey", "");
                String code = command.getWeather().getLocation().getCode();
                if (code.isEmpty() || current.isEmpty() || code.equals(current)) refreshAndSend();
            }
        });
    }

    public void onDisconnected(LiveCommandQueue disconnected) {
        synchronized (this) {
            forecastGate = new ForecastGate(forecastGate.epoch() + 1, false);
        }
        dispatch(() -> {
            if (sameSession(lastSentQueue, disconnected)) {
                lastSentQueue = null;
                lastSent = null;
            }
            if (sameSession(transactionQueue, disconnected)) finish("WEATHER_DISCONNECTED");
        });
    }

    @Override public void close() {
        closed = true;
        dispatch(() -> finish("WEATHER_CLOSED"));
    }

    static void completeConfirmedForecast(Runnable remember, Runnable complete) {
        try {
            remember.run();
        } catch (RuntimeException unavailable) {
            // An optional local city-cache write cannot undo the transport acknowledgements.
        } finally {
            complete.run();
        }
    }

    static String deliveryEvent(boolean standalone) {
        return "WEATHER_DELIVERY source=" + (standalone ? "OPEN_METEO" : "PHONE_WEATHER") + " proof=transport_ack";
    }

    private void rememberCurrent(BandWeatherEncoder.Sample sample) {
        context.getSharedPreferences("weather-city-review", 0).edit()
                .putString("currentLocationKey", sample.locationKey())
                .putString("currentLocationName", sample.locationName())
                .apply();
    }

    private void skipUnchanged() {
        if (active == null) return;
        CompletableFuture<Void> result = active;
        active = null;
        awaitingCities = false;
        transactionQueue = null;
        transactionStandaloneCity = null;
        record("WEATHER_UNCHANGED");
        result.complete(null);
    }

    private void finish(String error) {
        if (active == null) return;
        CompletableFuture<Void> result = active;
        Operation completed = operation;
        active = null;
        awaitingCities = false;
        transactionQueue = null;
        transactionStandaloneCity = null;
        record(error == null ? completed == Operation.INSPECT ? "WEATHER_CITIES_READY" : "WEATHER_TRANSPORT_CONFIRMED" : error);
        if (error == null) result.complete(null); else result.completeExceptionally(new Failure(error));
    }
    private void record(String status) {
        try {
            if (status != null && !status.equals(lastLoggedStatus)
                    && !"WEATHER_READING_CITIES".equals(status) && !"WEATHER_UNCHANGED".equals(status)) {
                lastLoggedStatus = status;
                SessionLog.line(context, "WEATHER_STATUS " + status);
            }
            var edit = context.getSharedPreferences("weather-sync", 0).edit().putString("status", status);
            if ("WEATHER_TRANSPORT_CONFIRMED".equals(status)) edit.putLong("confirmedAtMs", System.currentTimeMillis());
            edit.apply();
        } catch (RuntimeException unavailable) {
            // Status persistence cannot strand a completed transport future.
        }
    }

    private static String code(Throwable error) {
        while (error instanceof java.util.concurrent.CompletionException && error.getCause() != null) {
            error = error.getCause();
        }
        if (error instanceof Failure failure) return failure.code;
        String message = error.getMessage();
        return message != null && message.startsWith("WEATHER_") ? message : "WEATHER_DATA_INVALID";
    }

    private void dispatch(Runnable work) {
        try { coordinator.execute(work); } catch (RejectedExecutionException stopped) { /* Service has stopped. */ }
    }
}
