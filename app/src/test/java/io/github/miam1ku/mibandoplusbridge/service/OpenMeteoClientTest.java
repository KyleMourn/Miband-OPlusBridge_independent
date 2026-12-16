package io.github.miam1ku.mibandoplusbridge.service;

import java.io.IOException;
import java.net.URI;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class OpenMeteoClientTest {
    @Test public void satelliteFallbackOnlyRunsWithExistingPrecisePermissionAndProvider() {
        assertTrue(ForegroundWeatherLocation.allowsSatellite(true, true));
        assertFalse(ForegroundWeatherLocation.allowsSatellite(false, true));
        assertFalse(ForegroundWeatherLocation.allowsSatellite(true, false));
    }

    @Test public void unnamedFixCanFetchWeatherWithoutInventingACityOrOverlappingRegionIds() throws Exception {
        long now = 1797285600000L;
        var fallback = new ForegroundWeatherLocation.Fix(39.9, 116.4, now).unnamedCity();
        var manual = new OpenMeteoClient.City(1, "测试城市", "", 36, 112);
        assertEquals("当前位置", fallback.name());
        assertEquals(39.9, fallback.latitude(), 0.0);
        assertEquals(116.4, fallback.longitude(), 0.0);
        assertNotEquals(ForegroundWeatherLocation.regionId("北京", "北京", "CN"), fallback.id());
        assertSame(fallback, StandaloneWeatherCity.select(true, fallback, now, now, manual));
        assertSame(manual, StandaloneWeatherCity.select(false, fallback, now, now, manual));
    }

    @Test public void automaticCityNeedsConsentAndFreshFixAndKeepsManualFallback() {
        var manual = new OpenMeteoClient.City(1, "杭州", "浙江", 30.3, 120.2);
        var auto = new OpenMeteoClient.City(2, "北京", "北京市", 39.9, 116.4);
        long now = 1797285600000L;
        long max = StandaloneWeatherCity.MAX_LOCATION_AGE_MS;
        assertSame(auto, StandaloneWeatherCity.select(true, auto, now - max, now, manual));
        assertSame(manual, StandaloneWeatherCity.select(true, auto, now - max - 1, now, manual));
        assertSame(manual, StandaloneWeatherCity.select(true, auto, now + 1, now, manual));
        assertSame(manual, StandaloneWeatherCity.select(false, auto, now, now, manual));
        assertSame(manual, StandaloneWeatherCity.select(true, null, now, now, manual));
    }

    @Test public void coordinatesAreRoundedAndAutomaticIdsAreStablePerRegion() throws Exception {
        assertFalse(ForegroundWeatherLocation.sane(Double.NaN, 90));
        assertFalse(ForegroundWeatherLocation.sane(180.1, 180));
        assertTrue(ForegroundWeatherLocation.sane(-90.0, 90));
        assertEquals(39.9, ForegroundWeatherLocation.rounded(39.9042), 0.0);
        assertEquals(-73.9, ForegroundWeatherLocation.rounded(-73.94), 0.0);
        long id = ForegroundWeatherLocation.regionId("北京", "北京", "CN");
        assertTrue(id >= 1L << 62);
        assertEquals(id, ForegroundWeatherLocation.regionId("北京", "北京", "CN"));
        assertNotEquals(id, ForegroundWeatherLocation.regionId("北京", "河北", "CN"));
    }

    @Test public void chosenCityRoundTripsWithItsStableIdAndCoordinates() throws Exception {
        var city = new OpenMeteoClient.City(1796236, "上海", "中国", 31.2304, 121.4737);
        assertEquals(city, StandaloneWeatherCity.decode(StandaloneWeatherCity.encode(city)));
        assertNull(StandaloneWeatherCity.decode(""));
        assertNull(StandaloneWeatherCity.decode("{}"));
        var invalid = new JSONObject(StandaloneWeatherCity.encode(city)).put("longitude", 181);
        assertNull(StandaloneWeatherCity.decode(invalid.toString()));
    }

    @Test public void searchEncodesTextAndKeepsDistinctNamesakes() throws Exception {
        var request = new AtomicReference<URI>();
        var client = new OpenMeteoClient(uri -> {
            request.set(uri);
            return new JSONObject("""
                    {"results":[
                     {"id":1,"name":"同名","admin1":"甲省","latitude":31,"longitude":120},
                     {"id":1,"name":"重复","latitude":32,"longitude":120},
                     {"id":20,"name":"错误","latitude":91,"longitude":120},
                     {"id":2,"name":"同名","admin1":"乙省","latitude":33,"longitude":121}]}
                    """);
        });
        var cities = client.search("  西安&count=999  ");
        assertEquals("https", request.get().getScheme());
        assertEquals("geocoding-api.open-meteo.com", request.get().getHost());
        assertTrue(request.get().getRawQuery().contains("name=%E8%A5%BF%E5%AE%89%26count%3D999"));
        assertEquals(2, cities.size());
        assertEquals("同名 · 甲省", cities.get(0).label());
        assertEquals("om:2", cities.get(1).bandKey());
    }

    @Test public void forecastDoesNotSendCityNamesOrPairingIdentifiers() throws Exception {
        var client = new OpenMeteoClient(uri -> {
            assertEquals("api.open-meteo.com", uri.getHost());
            assertTrue(uri.getRawQuery().startsWith("latitude=31.0&longitude=120.0&"));
            assertTrue(uri.getRawQuery().contains("timeformat=unixtime"));
            assertFalse(uri.getRawQuery().contains("ops-private-city"));
            return new JSONObject("""
                    {"timezone":"Asia/Shanghai",
                     "current":{"time":1797285600,"weather_code":0,"temperature_2m":4},
                     "daily":{"time":[1797264000],"weather_code":[0],"temperature_2m_min":[1],"temperature_2m_max":[8]},
                     "hourly":{"time":[1797285600],"weather_code":[0],"temperature_2m":[4]}}
                    """);
        });
        var sample = client.forecast(new OpenMeteoClient.City(92, "ops-private-city", "", 31, 120));
        assertEquals("om:92", sample.locationKey());
        assertEquals("ops-private-city", sample.cityName());
    }

    @Test public void rejectsShortQueriesBeforeNetworkAndDistinguishesApiErrors() throws Exception {
        var offline = new OpenMeteoClient(uri -> { throw new AssertionError("unexpected request"); });
        assertThrows(IllegalArgumentException.class, () -> offline.search("青"));
        assertThrows(IllegalArgumentException.class, () -> offline.search("x".repeat(81)));
        var empty = new OpenMeteoClient(uri -> new JSONObject("{}"));
        assertTrue(empty.search("青岛").isEmpty());
        var failed = new OpenMeteoClient(uri -> new JSONObject().put("error", true));
        assertEquals("WEATHER_PROVIDER_ERROR", assertThrows(IOException.class, () -> failed.search("青岛")).getMessage());
    }
}
