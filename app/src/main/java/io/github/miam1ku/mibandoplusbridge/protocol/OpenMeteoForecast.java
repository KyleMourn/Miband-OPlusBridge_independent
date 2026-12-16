// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.protocol;

import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Adapts Celsius forecasts with timeformat=unixtime to the existing band encoder. */
public final class OpenMeteoForecast {
    private OpenMeteoForecast() {}

    public static BandWeatherEncoder.Sample parse(JSONObject response, String cityKey, String cityName)
            throws JSONException {
        JSONObject current = response.getJSONObject("current");
        JSONObject daily = response.getJSONObject("daily");
        JSONObject hourly = response.getJSONObject("hourly");
        long issued = millis(current.getLong("time"));
        JSONArray dates = daily.getJSONArray("time");
        JSONArray days = daily.getJSONArray("weather_code");
        JSONArray lows = daily.getJSONArray("temperature_2m_min");
        JSONArray highs = daily.getJSONArray("temperature_2m_max");
        requireLengths(dates, days, lows, highs);
        var dayList = new ArrayList<BandWeatherEncoder.Day>();
        for (int i = 0; i < dates.length(); i++) {
            int condition = legacyCondition(days.getInt(i));
            // WMO daily code describes the whole day; the provider has no separate night code.
            dayList.add(new BandWeatherEncoder.Day(millis(dates.getLong(i)), condition, condition,
                    lows.getDouble(i), highs.getDouble(i), null, null));
        }
        JSONArray times = hourly.getJSONArray("time");
        JSONArray codes = hourly.getJSONArray("weather_code");
        JSONArray temps = hourly.getJSONArray("temperature_2m");
        requireLengths(times, codes, temps);
        var hourList = new ArrayList<BandWeatherEncoder.Hour>();
        for (int i = 0; i < times.length(); i++) {
            long time = millis(times.getLong(i));
            if (time < issued - 3_600_000L || time >= issued + 48 * 3_600_000L) continue;
            hourList.add(new BandWeatherEncoder.Hour(time, legacyCondition(codes.getInt(i)), temps.getDouble(i)));
        }
        if (hourList.isEmpty()) throw new IllegalArgumentException("WEATHER_NO_USABLE_HOURS");
        var sample = new BandWeatherEncoder.Sample(cityKey, cityName, cityName, response.getString("timezone"),
                "c", issued, legacyCondition(current.getInt("weather_code")), current.getDouble("temperature_2m"),
                null, null, null, null, null, null, List.copyOf(dayList), List.copyOf(hourList));
        BandWeatherEncoder.validateForecast(sample);
        return sample;
    }

    private static void requireLengths(JSONArray time, JSONArray... values) {
        if (time.length() < 1 || time.length() > 384) throw new IllegalArgumentException("WEATHER_SERIES_SIZE");
        for (JSONArray value : values) {
            if (value.length() != time.length()) throw new IllegalArgumentException("WEATHER_SERIES_SIZE");
        }
    }

    private static long millis(long seconds) { return Math.multiplyExact(seconds, 1000); }

    // Legacy sample values are aliases for the established Xiaomi icon table, not host calls.
    static int legacyCondition(int wmo) {
        return switch (wmo) {
            case 0 -> 54; // clear
            case 1, 2 -> 56; // partly cloudy
            case 3 -> 59; // overcast
            case 45, 48 -> 38; // fog
            case 51, 53, 55, 61 -> 1; // drizzle / light rain
            case 56, 57, 66, 67 -> 17; // freezing precipitation
            case 63 -> 8; // moderate rain
            case 65 -> 9; // heavy rain
            case 71 -> 29; // light snow
            case 73 -> 31; // moderate snow
            case 75 -> 33; // heavy snow
            case 77 -> 26; // snow grains
            case 80, 81, 82 -> 2; // showers
            case 85, 86 -> 27; // snow showers
            case 95, 96, 99 -> 22; // thunderstorms (including hail)
            default -> throw new IllegalArgumentException("WEATHER_WMO_UNSUPPORTED");
        };
    }
}
