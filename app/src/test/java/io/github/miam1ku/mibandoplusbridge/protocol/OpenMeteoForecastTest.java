package io.github.miam1ku.mibandoplusbridge.protocol;

import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class OpenMeteoForecastTest {
    private static JSONObject response() throws Exception {
        return new JSONObject("""
                {"timezone":"Asia/Shanghai",
                 "current":{"time":1797285600,"temperature_2m":4.2,"weather_code":0},
                 "daily":{"time":[1797264000,1797350400],"weather_code":[0,63],
                          "temperature_2m_min":[1,2],"temperature_2m_max":[8,9]},
                 "hourly":{"time":[1797278400,1797282000,1797285600,1797289200],
                           "temperature_2m":[0,2,4.2,5],"weather_code":[0,45,0,71]}}
                """);
    }

    @Test public void forecastUsesKnownIconsAndEncodesCurrentDailyHourlyFrames() throws Exception {
        var sample = OpenMeteoForecast.parse(response(), "om:1", "测试城市");
        assertEquals("Asia/Shanghai", sample.timezone());
        assertEquals(1797285600000L, sample.publishedAtMs());
        assertEquals(3, sample.hourly().size());
        assertEquals(8, WeatherConditionMap.fromOHealth(sample.daily().get(1).dayCode()));
        assertEquals(14, WeatherConditionMap.fromOHealth(sample.hourly().get(2).conditionCode()));
        assertEquals(java.util.List.of(0, 1, 2), BandWeatherEncoder.encode(sample).stream()
                .map(command -> command.getSubtype()).toList());
    }

    @Test public void rejectsMismatchedArrays() throws Exception {
        var invalid = response();
        invalid.getJSONObject("hourly").getJSONArray("temperature_2m").remove(0);
        assertThrows(IllegalArgumentException.class, () -> OpenMeteoForecast.parse(invalid, "om:1", "城市"));
    }

    @Test public void unknownConditionsAreNotSentAsClearSkies() throws Exception {
        var invalid = response();
        invalid.getJSONObject("current").put("weather_code", 100);
        assertThrows(IllegalArgumentException.class, () -> OpenMeteoForecast.parse(invalid, "om:1", "城市"));
    }
}
