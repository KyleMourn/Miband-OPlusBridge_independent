// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.integration;

import io.github.miam1ku.mibandoplusbridge.protocol.BandWeatherEncoder.*;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public final class PhoneWeatherSourceTest {
    private static final long NOW = 1797285600000L;

    @Test public void roundTripRetainsWeatherWithoutLocationCoordinates() throws Exception {
        var data = sample(NOW);
        String json = PhoneWeatherSource.encode(data, NOW);
        assertEquals(data, PhoneWeatherSource.decode(json, NOW));
        assertFalse(json.contains("latitude"));
        assertFalse(json.contains("longitude"));
    }

    @Test public void largeOrOldResponsesCannotBeUsed() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> PhoneWeatherSource.decode(" ".repeat(32_769), NOW));
        String json = PhoneWeatherSource.encode(sample(NOW), NOW);
        assertEquals("WEATHER_FORECAST_STALE", assertThrows(IllegalStateException.class,
                () -> PhoneWeatherSource.decode(json, NOW + 6 * 3_600_000L + 1)).getMessage());
    }

    @Test public void stoppedSourceCanReuseAnOlderReadButCannotRenewForecastAge() throws Exception {
        long hour = 3_600_000L;
        var forecast = sample(NOW);
        String json = PhoneWeatherSource.encode(forecast, NOW);
        assertEquals(forecast, PhoneWeatherSource.decodeStored(json, NOW, NOW + 2 * hour));
        long future = NOW + 6 * hour + 1;
        assertEquals("WEATHER_FORECAST_STALE", assertThrows(IllegalStateException.class,
                () -> PhoneWeatherSource.decodeStored(json, NOW + 5 * hour, future)).getMessage());
        assertEquals("WEATHER_SOURCE_STALE", assertThrows(IllegalStateException.class,
                () -> PhoneWeatherSource.decodeStored(json, NOW, future)).getMessage());
        assertThrows(IllegalStateException.class, () -> PhoneWeatherSource.decodeStored(json, NOW + 1, NOW));
    }

    @Test public void backendRetryIsBoundedByAttemptsAndRemainingTime() {
        assertEquals(1000, PhoneWeatherSource.retryDelayMs(0, 8000));
        for (int attempt = 1; attempt <= 3; attempt++) {
            assertEquals(2000, PhoneWeatherSource.retryDelayMs(attempt, 2001));
            assertEquals(0, PhoneWeatherSource.retryDelayMs(attempt, 2000));
        }
        assertEquals(0, PhoneWeatherSource.retryDelayMs(4, 8000));
        assertEquals(0, PhoneWeatherSource.retryDelayMs(0, 0));
    }

    @Test public void onlyAnExplicitRequestWithAVendorAcknowledgementIsFreshlyRefreshed() {
        assertEquals(PhoneWeatherSource.Origin.PHONE_CACHE, PhoneWeatherSource.replyOrigin(false, false));
        assertEquals(PhoneWeatherSource.Origin.PHONE_CACHE, PhoneWeatherSource.replyOrigin(false, true));
        assertEquals("WEATHER_PHONE_REFRESH_FAILED", assertThrows(IllegalStateException.class,
                () -> PhoneWeatherSource.replyOrigin(true, false)).getMessage());
        assertEquals(PhoneWeatherSource.Origin.PHONE_REFRESHED, PhoneWeatherSource.replyOrigin(true, true));
    }

    @Test public void unknownErrorsDoNotCrossTheSourceBoundary() {
        assertEquals("WEATHER_PHONE_UNSUPPORTED", PhoneWeatherSource.sourceFailure("sqlite error with data"));
        assertEquals("WEATHER_PHONE_CACHE_EMPTY", PhoneWeatherSource.sourceFailure("WEATHER_PHONE_CACHE_EMPTY"));
    }

    private static Sample sample(long time) {
        return new Sample("oneplus:example", "杭州", "杭州", "Asia/Shanghai", "c", time,
                54, 21, 42, null, null, null, null, null,
                List.of(new Day(time, 54, 55, 12, 24, null, null)),
                List.of(new Hour(time + 3_600_000L, 54, 22)));
    }
}
