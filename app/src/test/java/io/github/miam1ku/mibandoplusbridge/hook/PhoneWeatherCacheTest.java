// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.hook;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import io.github.miam1ku.mibandoplusbridge.protocol.BandWeatherEncoder;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.Test;

public class PhoneWeatherCacheTest {
    private static final long NOW = 1_800_000_060_000L;
    private static final long PUBLISHED = 1_800_000_000_000L;

    @Test public void providerObservationPrefersEpochSecondsOverTodayDate() {
        assertEquals(PUBLISHED, PhoneWeatherCache.publicationTime("1800000000", NOW, NOW + 1, NOW));
        assertEquals(PUBLISHED, PhoneWeatherCache.publicationTime(null, PUBLISHED, 0L, NOW));
        assertEquals(Long.valueOf(PUBLISHED), PhoneWeatherCache.epochMillis(PUBLISHED));
        assertEquals(Long.valueOf(PUBLISHED), PhoneWeatherCache.epochMillis(PUBLISHED / 1000));
        assertNull(PhoneWeatherCache.epochMillis(Long.MAX_VALUE));
        assertNull(PhoneWeatherCache.epochMillis(20260206));
    }

    @Test public void manualRefreshNeedsAnAdvancedProviderObservation() {
        assertTrue(PhoneWeatherHook.hasNewObservation(PUBLISHED, NOW));
        assertTrue(PhoneWeatherHook.hasNewObservation(null, NOW));
        assertEquals(false, PhoneWeatherHook.hasNewObservation(PUBLISHED, PUBLISHED));
        assertEquals(false, PhoneWeatherHook.hasNewObservation(NOW, PUBLISHED));
    }

    @Test public void staleExpiredMalformedAndFutureObservationsFailClosed() {
        assertEquals("WEATHER_FORECAST_STALE", assertThrows(IllegalStateException.class,
                () -> PhoneWeatherCache.publicationTime("1800000000", NOW, NOW, NOW)).getMessage());
        assertEquals("WEATHER_FORECAST_STALE", assertThrows(IllegalStateException.class,
                () -> PhoneWeatherCache.publicationTime("1700000000", NOW, NOW + 1, NOW)).getMessage());
        assertEquals("WEATHER_FORECAST_STALE", assertThrows(IllegalStateException.class,
                () -> PhoneWeatherCache.publicationTime("1800001000", NOW, NOW + 1, NOW)).getMessage());
        assertEquals("WEATHER_PHONE_CACHE_EMPTY", assertThrows(IllegalStateException.class,
                () -> PhoneWeatherCache.publicationTime("bad", NOW, NOW + 1, NOW)).getMessage());
    }

    @Test public void prefersRealTimezoneAndRejectsUnknownTimezone() {
        assertEquals(ZoneId.of("America/New_York"), PhoneWeatherCache.resolveZone("America/New_York", "-5"));
        assertEquals(ZoneOffset.of("+05:30"), PhoneWeatherCache.resolveZone("unknown", "5.5"));
        assertThrows(IllegalStateException.class, () -> PhoneWeatherCache.resolveZone(null, "NaN"));
    }

    @Test public void passesCompatibleConditionCodesButNeverGuessesUnknowns() {
        assertEquals(54, PhoneWeatherCache.condition(54));
        assertEquals(58, PhoneWeatherCache.condition(58));
        assertEquals(59, PhoneWeatherCache.condition(59));
        assertEquals(-1, PhoneWeatherCache.condition(999));
        assertEquals(-1, PhoneWeatherCache.condition(null));
    }

    @Test public void onlyHashesKeysThatCannotBeSentToTheBand() throws Exception {
        assertEquals("CN:101280601", PhoneWeatherCache.bandKey("CN:101280601"));
        String fallback = PhoneWeatherCache.bandKey("测试城 市");
        assertTrue(BandWeatherEncoder.acceptableCityCode(fallback));
        assertEquals(fallback, PhoneWeatherCache.bandKey("测试城 市"));
        assertNotEquals(fallback, PhoneWeatherCache.bandKey("测试城市"));
    }
}
