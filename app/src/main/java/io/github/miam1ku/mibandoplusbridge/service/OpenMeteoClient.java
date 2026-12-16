// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.service;

import io.github.miam1ku.mibandoplusbridge.protocol.BandWeatherEncoder;
import io.github.miam1ku.mibandoplusbridge.protocol.OpenMeteoForecast;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONException;
import org.json.JSONObject;

/** Blocking calls: use a worker, never the main thread or the band command executor. */
public final class OpenMeteoClient {
    private static final String SEARCH = "https://geocoding-api.open-meteo.com/v1/search";
    private static final String FORECAST = "https://api.open-meteo.com/v1/forecast";
    private static final int SEARCH_LIMIT = 10;
    private static final int MAX_BYTES = 128 * 1024;

    public record City(long id, String name, String region, double latitude, double longitude) {
        public City {
            if (id <= 0 || name == null || name.isBlank() || name.length() > 80
                    || region == null || region.length() > 160
                    || !Double.isFinite(latitude) || Math.abs(latitude) > 90
                    || !Double.isFinite(longitude) || Math.abs(longitude) > 180) {
                throw new IllegalArgumentException("WEATHER_CITY_INVALID");
            }
        }

        public String bandKey() { return "om:" + id; }
        public String label() { return region.isEmpty() ? name : name + " · " + region; }
    }

    @FunctionalInterface interface Transport { JSONObject get(URI uri) throws IOException, JSONException; }
    private final Transport transport;

    public OpenMeteoClient() { this(OpenMeteoClient::getJson); }
    OpenMeteoClient(Transport transport) { this.transport = transport; }

    /** Only a manually entered search term is sent. No device location or account is read. */
    public List<City> search(String query) throws IOException, JSONException {
        String name = query == null ? "" : query.strip();
        int length = name.codePointCount(0, name.length());
        if (length < 2 || length > 80) throw new IllegalArgumentException("WEATHER_CITY_QUERY_LENGTH");
        JSONObject result = checked(transport.get(URI.create(SEARCH + "?count=" + SEARCH_LIMIT
                + "&language=zh&format=json&name=" + URLEncoder.encode(name, StandardCharsets.UTF_8))));
        var cities = new LinkedHashMap<Long, City>();
        if (!result.has("results")) return List.of();
        var items = result.getJSONArray("results");
        for (int i = 0; i < Math.min(items.length(), SEARCH_LIMIT); i++) {
            var item = items.optJSONObject(i);
            if (item == null) continue;
            try {
                String region = item.optString("admin1", "").strip();
                String country = item.optString("country", "").strip();
                if (!country.isEmpty() && !region.equals(country)) {
                    region = region.isEmpty() ? country : region + " · " + country;
                }
                var city = new City(item.getLong("id"), item.getString("name").strip(), region,
                        item.getDouble("latitude"), item.getDouble("longitude"));
                cities.putIfAbsent(city.id(), city);
            } catch (JSONException | IllegalArgumentException invalidCandidate) {
                // One malformed candidate should not hide other valid namesakes.
            }
        }
        return List.copyOf(cities.values());
    }

    /** The forecast request carries the chosen city coordinates, not its name or any band identifiers. */
    public BandWeatherEncoder.Sample forecast(City city) throws IOException, JSONException {
        URI query = URI.create(FORECAST + "?latitude=" + city.latitude() + "&longitude=" + city.longitude()
                + "&current=temperature_2m,weather_code&hourly=temperature_2m,weather_code"
                + "&daily=temperature_2m_min,temperature_2m_max,weather_code"
                + "&timezone=auto&temperature_unit=celsius&timeformat=unixtime&forecast_days=4");
        return OpenMeteoForecast.parse(checked(transport.get(query)), city.bandKey(), city.name());
    }

    private static JSONObject checked(JSONObject result) throws IOException {
        if (result.optBoolean("error")) throw new IOException("WEATHER_PROVIDER_ERROR");
        return result;
    }

    private static JSONObject getJson(URI uri) throws IOException, JSONException {
        HttpsURLConnection connection = (HttpsURLConnection) uri.toURL().openConnection();
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(8000);
            connection.setReadTimeout(6000);
            connection.setUseCaches(false);
            connection.setRequestProperty("Accept", "application/json");
            int status = connection.getResponseCode();
            if (status != 200) throw new IOException("WEATHER_HTTP_" + status);
            long declaredSize = connection.getContentLengthLong();
            if (declaredSize > MAX_BYTES) throw new IOException("WEATHER_RESPONSE_TOO_LARGE");
            try (var input = connection.getInputStream()) {
                byte[] data = input.readNBytes(MAX_BYTES + 1);
                if (data.length > MAX_BYTES) throw new IOException("WEATHER_RESPONSE_TOO_LARGE");
                return new JSONObject(new String(data, StandardCharsets.UTF_8));
            }
        } finally {
            connection.disconnect();
        }
    }
}
