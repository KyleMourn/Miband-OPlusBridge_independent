// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.service;

import io.github.miam1ku.mibandoplusbridge.protocol.BandWeatherEncoder;
import java.util.List;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto;
import org.junit.Test;
import static org.junit.Assert.*;

public final class WeatherSyncTest {
    @Test public void completedTransportEvidenceNamesOnlyTheSourceAndTransportScope() {
        assertEquals("WEATHER_DELIVERY source=PHONE_WEATHER proof=transport_ack", WeatherSync.deliveryEvent(false));
        assertEquals("WEATHER_DELIVERY source=OPEN_METEO proof=transport_ack", WeatherSync.deliveryEvent(true));
    }

    @Test public void standalonePreviewMustMatchTheCurrentSelectionAndBeFresh() {
        long now = 1797285600000L;
        var city = new OpenMeteoClient.City(1, "杭州", "浙江", 30.25, 120.17);
        var other = new OpenMeteoClient.City(2, "杭州", "浙江", 30.25, 120.17);
        var changedCoordinates = new OpenMeteoClient.City(1, "杭州", "浙江", 30.26, 120.17);
        var shown = new BandWeatherEncoder.Sample(city.bandKey(), "杭州", "杭州", "Asia/Shanghai", "c",
                now, 54, 20, null, null, null, null, null, null,
                List.of(new BandWeatherEncoder.Day(now, 54, 54, 12, 20, null, null)),
                List.of(new BandWeatherEncoder.Hour(now, 54, 20)));
        assertSame(shown, WeatherSync.requireStandalonePreview(shown, city, city, now));
        assertEquals("WEATHER_PREVIEW_CHANGED", assertThrows(WeatherSync.Failure.class,
                () -> WeatherSync.requireStandalonePreview(shown, city, other, now)).code);
        assertEquals("WEATHER_PREVIEW_CHANGED", assertThrows(WeatherSync.Failure.class,
                () -> WeatherSync.requireStandalonePreview(shown, city, changedCoordinates, now)).code);
        assertEquals("WEATHER_PREVIEW_CHANGED", assertThrows(WeatherSync.Failure.class,
                () -> WeatherSync.requireStandalonePreview(shown, city, null, now)).code);
        assertEquals("WEATHER_PREVIEW_CHANGED", assertThrows(WeatherSync.Failure.class,
                () -> WeatherSync.requireStandalonePreview(shown, other, other, now)).code);
        assertEquals("WEATHER_FORECAST_STALE", assertThrows(IllegalStateException.class,
                () -> WeatherSync.requireStandalonePreview(shown, city, city, now + 6 * 3_600_000L + 1)).getMessage());
    }

    @Test public void cityReadbackRequiresSelectedKeyUnlessListWasAlreadyUnavailable() {
        var reply = XiaomiProto.Command.newBuilder().setType(10).setSubtype(5);
        var cities = XiaomiProto.WeatherLocations.newBuilder().addLocation(
                XiaomiProto.WeatherLocation.newBuilder().setCode("om:2").setName("杭州"));
        var listed = reply.setWeather(XiaomiProto.Weather.newBuilder().setLocations(cities)).build();
        assertEquals(WeatherSync.CityReadback.CONFIRMED, WeatherSync.verifyStandaloneCity(listed, "om:2"));
        assertFalse(WeatherSync.acceptsStandaloneCityReadback(WeatherSync.verifyStandaloneCity(listed, "om:1"), true));
        var unavailable = WeatherSync.verifyStandaloneCity(reply.setStatus(2).build(), "om:2");
        assertEquals(WeatherSync.CityReadback.UNAVAILABLE, unavailable);
        assertTrue(WeatherSync.acceptsStandaloneCityReadback(unavailable, true));
        assertFalse(WeatherSync.acceptsStandaloneCityReadback(unavailable, false));
    }

    @Test public void previewMustStillMatchEntirePhoneForecast() {
        var shown = sample(1797285600000L);
        assertSame(shown, WeatherSync.requireSamePreview(shown, shown));
        assertEquals("WEATHER_PREVIEW_CHANGED", assertThrows(WeatherSync.Failure.class,
                () -> WeatherSync.requireSamePreview(shown, sample(1797285600001L))).code);
        assertEquals("WEATHER_PREVIEW_CHANGED", assertThrows(WeatherSync.Failure.class,
                () -> WeatherSync.requireSamePreview(null, shown)).code);
    }

    @Test public void unsupportedOrEmptyCityReviewCannotReuseEarlierCities() {
        var reply = XiaomiProto.Command.newBuilder().setType(10).setSubtype(5);
        for (int status : new int[]{1, 2}) {
            assertEquals(0, WeatherSync.cityReviewLocations(reply.setStatus(status).build()).getLocationCount());
        }
        reply.setStatus(0);
        assertEquals("WEATHER_CITY_LIST_INVALID", assertThrows(WeatherSync.Failure.class,
                () -> WeatherSync.cityReviewLocations(reply.build())).code);
        var empty = reply.setWeather(XiaomiProto.Weather.newBuilder()
                .setLocations(XiaomiProto.WeatherLocations.getDefaultInstance())).build();
        assertEquals(0, WeatherSync.cityReviewLocations(empty).getLocationCount());
    }

    @Test public void confirmedForecastCompletesEvenWhenLocalCityCacheFails() {
        var completion = new java.util.concurrent.CompletableFuture<Void>();
        WeatherSync.completeConfirmedForecast(() -> {
            throw new IllegalStateException("local storage unavailable");
        }, () -> completion.complete(null));
        assertTrue(completion.isDone());
        assertNull(completion.join());
    }

    @Test public void priorQueueCannotCompleteWeatherAfterReconnect() {
        Object old = new Object();
        Object current = new Object();
        assertTrue(WeatherSync.sameSession(current, current));
        assertFalse(WeatherSync.sameSession(old, current));
        assertFalse(WeatherSync.sameSession(old, null));
        assertFalse(WeatherSync.sameSession(null, null));
    }

    @Test public void onlyIdenticalSourceDrivenOperationsShareAResult() {
        for (var active : WeatherSync.Operation.values()) {
            for (var requested : WeatherSync.Operation.values()) {
                boolean sourceDriven = requested == WeatherSync.Operation.REFRESH
                        || requested == WeatherSync.Operation.IF_CHANGED;
                assertEquals(active + " / " + requested, active == requested && sourceDriven,
                        WeatherSync.canShareResult(active, requested));
            }
        }
    }

    @Test public void inFlightForecastStopsAtNextStageWhenHealthSyncStarts() {
        Object queue = new Object();
        assertNull(WeatherSync.transactionBlock(false, queue, queue, false, 1, 1));
        assertEquals("WEATHER_HISTORY_BUSY", WeatherSync.transactionBlock(false, queue, queue, true, 1, 2));
        assertEquals("WEATHER_HISTORY_BUSY", WeatherSync.transactionBlock(false, queue, queue, false, 1, 2));
        assertNull(WeatherSync.transactionBlock(false, queue, queue, false, 2, 2));
        assertEquals("WEATHER_DISCONNECTED", WeatherSync.transactionBlock(false, queue, new Object(), true, 1, 2));
        assertEquals("WEATHER_CLOSED", WeatherSync.transactionBlock(true, queue, queue, true, 1, 2));
    }

    @Test public void historyDeferralIsNotAConfirmedManualDelivery() {
        assertNull(WeatherSync.forecastDeferred(false).toCompletableFuture().join());
        var failure = assertThrows(java.util.concurrent.CompletionException.class,
                () -> WeatherSync.forecastDeferred(true).toCompletableFuture().join());
        assertEquals("WEATHER_HISTORY_BUSY", ((WeatherSync.Failure) failure.getCause()).code);
        assertEquals("WEATHER_HISTORY_BUSY",
                io.github.miam1ku.mibandoplusbridge.WeatherActivity.failureCode(failure));
    }

    @Test public void idlePollSkipsTheForecastTheBandAlreadyHas() {
        var forecast = sample(1_000);
        Object link = new Object();
        assertFalse(WeatherSync.transmitForecast(false, link, link, forecast, forecast));
        assertTrue(WeatherSync.transmitForecast(true, link, link, forecast, forecast));
        assertTrue(WeatherSync.transmitForecast(false, link, link, null, forecast));
        assertTrue(WeatherSync.transmitForecast(false, link, link, forecast, sample(2_000)));
        assertTrue(WeatherSync.transmitForecast(false, link, new Object(), forecast, forecast));
        assertTrue(WeatherSync.transmitForecast(false, null, null, forecast, forecast));
    }

    @Test public void band8CityListStatusStillAllowsTheForecast() {
        var unsupported = XiaomiProto.Command.newBuilder().setType(10).setSubtype(5).setStatus(1).build();
        assertTrue(WeatherSync.unsupportedCityList(unsupported));
        assertFalse(WeatherSync.unsupportedCityList(unsupported.toBuilder().setStatus(0).build()));
        assertFalse(WeatherSync.unsupportedCityList(unsupported.toBuilder().setSubtype(6).build()));
        assertTrue(WeatherSync.unsupportedCityList(unsupported.toBuilder().setStatus(2).build()));
        assertFalse(WeatherSync.unsupportedCityList(unsupported.toBuilder().setStatus(3).build()));
    }

    private static BandWeatherEncoder.Sample sample(long publishedAtMs) {
        return new BandWeatherEncoder.Sample("weathercn:101110102", "城市", "地点", "Asia/Shanghai", "C",
                publishedAtMs, 1, 21, null, null, null, null, null, null, List.of(), List.of());
    }
}
