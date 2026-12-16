// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.hook;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteDatabaseCorruptException;
import android.database.sqlite.SQLiteException;
import io.github.miam1ku.mibandoplusbridge.protocol.BandWeatherEncoder;
import io.github.miam1ku.mibandoplusbridge.protocol.BandWeatherEncoder.Day;
import io.github.miam1ku.mibandoplusbridge.protocol.BandWeatherEncoder.Hour;
import io.github.miam1ku.mibandoplusbridge.protocol.BandWeatherEncoder.Sample;
import io.github.miam1ku.mibandoplusbridge.protocol.WeatherConditionMap;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;

/** Read the OnePlus Weather app’s own Room cache, only inside its scoped process. */
public final class PhoneWeatherCache {
    private static final String PACKAGE_NAME = "net.oneplus.weather";
    private static final long MIN_EPOCH_MS = 1_000_000_000_000L;
    private static final long MAX_EPOCH_MS = 4_102_444_800_000L;
    private static final long MAX_OBSERVATION_AGE_MS = 24 * 60 * 60_000L;
    private static final long MAX_FUTURE_SKEW_MS = 5 * 60_000L;

    private static final String SELECTED_CITY = """
            SELECT _id, location_key, city_name, city_name_en, timezone_id, time_zone
            FROM attend_city
            WHERE visibility = 1 AND valid = 0 AND (is_location_city = 1 OR is_attend_city = 1)
            ORDER BY is_location_city DESC, sort ASC, _id ASC LIMIT 1
            """;

    private PhoneWeatherCache() {}

    record RefreshBaseline(String locationKey, Long publishedAtMs) {}

    static RefreshBaseline refreshBaseline(Context context) {
        try (SQLiteDatabase db = open(context); Cursor row = db.rawQuery("""
                WITH selected AS (%s)
                SELECT c.location_key, o.forecast_time, o.today_date
                FROM selected c LEFT JOIN observe_weather o ON o.city_id = c._id
                ORDER BY o._id DESC LIMIT 1
                """.formatted(SELECTED_CITY), null)) {
            if (!row.moveToFirst()) throw new IllegalStateException("WEATHER_PHONE_CACHE_EMPTY");
            String key = firstText(text(row, "location_key"), null);
            if (key == null) throw new IllegalStateException("WEATHER_PHONE_CACHE_EMPTY");
            return new RefreshBaseline(key, observationTime(text(row, "forecast_time"), time(row, "today_date")));
        }
    }

    private static SQLiteDatabase open(Context context) {
        if (!PACKAGE_NAME.equals(context.getPackageName())) {
            throw new IllegalArgumentException("WEATHER_PHONE_UNSUPPORTED");
        }
        File file = context.getDatabasePath("weather.db");
        if (!file.isFile()) throw new IllegalStateException("WEATHER_PHONE_CACHE_EMPTY");
        // Android’s default corruption handler can delete a damaged database. Leave it alone.
        return SQLiteDatabase.openDatabase(file.getPath(), null,
                SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS, ignored -> {});
    }

    public static Sample read(Context context, long now) throws Exception {
        try (SQLiteDatabase db = open(context)) {
            // Keep city, current conditions, and forecasts on the same read-only snapshot.
            db.beginTransactionReadOnly();
            try {
                Sample sample = read(db, now);
                db.setTransactionSuccessful();
                return sample;
            } finally {
                db.endTransaction();
            }
        } catch (SQLiteDatabaseCorruptException corrupt) {
            throw new IllegalStateException("WEATHER_PHONE_CACHE_EMPTY");
        } catch (SQLiteException incompatible) {
            throw new IllegalStateException("WEATHER_PHONE_UNSUPPORTED");
        }
    }

    private static Sample read(SQLiteDatabase db, long now) throws Exception {
        // Use only a visible local or tracked city; do not silently swap cities on a cache miss.
        try (Cursor row = db.rawQuery("""
                WITH selected AS (%s)
                SELECT c._id, c.location_key, c.city_name, c.city_name_en, c.timezone_id, c.time_zone,
                       o.temp, o.weather_code, o.forecast_time, o.today_date, o.expire_time,
                       o.humidity, o.wind_power, o.wind_degree, o.uvIndex, o.pressure,
                       (SELECT a.`index` FROM air_quality a WHERE a.city_id = c._id
                        AND a.expire_time > CAST(? AS INTEGER) ORDER BY a._id DESC LIMIT 1) AS aqi
                FROM selected c LEFT JOIN observe_weather o ON o.city_id = c._id
                ORDER BY o._id DESC LIMIT 1
                """.formatted(SELECTED_CITY), new String[]{Long.toString(now)})) {
            if (!row.moveToFirst()) throw new IllegalStateException("WEATHER_PHONE_CACHE_EMPTY");
            String key = firstText(text(row, "location_key"), null);
            String city = firstText(text(row, "city_name"), text(row, "city_name_en"));
            if (key == null || city == null) throw new IllegalStateException("WEATHER_PHONE_CACHE_EMPTY");
            ZoneId zone = resolveZone(text(row, "timezone_id"), text(row, "time_zone"));

            Double temperature = temperature(row, "temp");
            int code = condition(integer(row, "weather_code"));
            if (temperature == null || code < 0) {
                throw new IllegalStateException("WEATHER_PHONE_CACHE_EMPTY");
            }
            long published = publicationTime(text(row, "forecast_time"), time(row, "today_date"),
                    count(row, "expire_time"), now);
            ZonedDateTime observed = Instant.ofEpochMilli(published).atZone(zone);
            String cityId = text(row, "_id");
            List<Day> daily = readDaily(db, cityId, observed.toLocalDate(), zone, now);
            List<Hour> hourly = readHourly(db, cityId, observed.truncatedTo(ChronoUnit.HOURS), now);
            Double pressure = number(row, "pressure");
            if (pressure != null && !(pressure >= 800 && pressure <= 1100
                    || pressure >= 80_000 && pressure <= 110_000)) pressure = null;
            Sample sample = new Sample(bandKey(key), city, city, zone.getId(), "c", published,
                    code, temperature, range(row, "humidity", 0, 100), range(row, "aqi", 0, 500),
                    range(row, "wind_power", 0, 17), range(row, "wind_degree", 0, 360),
                    range(row, "uvIndex", 0, 15), pressure, daily, hourly);
            try {
                BandWeatherEncoder.validateForecast(sample);
            } catch (IllegalArgumentException invalid) {
                throw new IllegalStateException("WEATHER_FORECAST_INCOMPLETE");
            }
            return sample;
        }
    }

    private static List<Day> readDaily(SQLiteDatabase db, String cityId, LocalDate day, ZoneId zone, long now) {
        long start = day.atStartOfDay(zone).toInstant().toEpochMilli();
        long end = day.plusDays(7).atStartOfDay(zone).toInstant().toEpochMilli() - 1;
        TreeMap<LocalDate, Day> rows = new TreeMap<>();
        try (Cursor row = db.rawQuery("""
                SELECT time, day_code, night_code, temp_min, temp_max, sunrise_time, sunset_time, expire_time
                FROM daily_forecast_weather WHERE city_id = ?
                    AND (time BETWEEN ? AND ? OR time BETWEEN ? AND ?)
                ORDER BY _id DESC LIMIT 32
                """, new String[]{cityId, Long.toString(start), Long.toString(end),
                Long.toString(start / 1000), Long.toString(end / 1000)})) {
            while (row.moveToNext()) {
                Long time = time(row, "time");
                Double min = temperature(row, "temp_min"), max = temperature(row, "temp_max");
                if (time == null || min == null || max == null || max < min || expired(row, now)) continue;
                LocalDate date = Instant.ofEpochMilli(time).atZone(zone).toLocalDate();
                Long sunrise = time(row, "sunrise_time"), sunset = time(row, "sunset_time");
                if (sunrise == null || sunset == null || sunrise >= sunset
                        || !date.equals(Instant.ofEpochMilli(sunrise).atZone(zone).toLocalDate())
                        || !date.equals(Instant.ofEpochMilli(sunset).atZone(zone).toLocalDate())) {
                    sunrise = null;
                    sunset = null;
                }
                rows.putIfAbsent(date, new Day(time, condition(integer(row, "day_code")),
                        condition(integer(row, "night_code")), min, max, sunrise, sunset));
            }
        }
        // Band entries have no independent timestamps; never move later days into a gap.
        List<Day> result = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            Day next = rows.get(day.plusDays(i));
            if (next == null) break;
            result.add(next);
        }
        return List.copyOf(result);
    }

    private static List<Hour> readHourly(SQLiteDatabase db, String cityId, ZonedDateTime hour, long now) {
        long start = hour.toInstant().toEpochMilli();
        long end = hour.plusHours(23).toInstant().toEpochMilli() - 1;
        TreeMap<Instant, Hour> rows = new TreeMap<>();
        try (Cursor row = db.rawQuery("""
                SELECT time, weather_code, temp, expire_time FROM hourly_forecast_weather
                WHERE city_id = ? AND time BETWEEN ? AND ? ORDER BY _id DESC LIMIT 96
                """, new String[]{cityId, Long.toString(start), Long.toString(end)})) {
            while (row.moveToNext()) {
                Long time = time(row, "time");
                Double temp = temperature(row, "temp");
                if (time == null || temp == null || expired(row, now)) continue;
                Instant slot = Instant.ofEpochMilli(time).atZone(hour.getZone())
                        .truncatedTo(ChronoUnit.HOURS).toInstant();
                rows.putIfAbsent(slot, new Hour(time, condition(integer(row, "weather_code")), temp));
            }
        }
        List<Hour> result = new ArrayList<>();
        for (int i = 0; i < 23; i++) {
            Hour next = rows.get(hour.plusHours(i).toInstant());
            if (next == null && i == 0) continue; // Encoder can fill this slot from the observation.
            if (next == null) break;
            result.add(next);
        }
        return List.copyOf(result);
    }

    static long publicationTime(String forecastTime, Long today, Long expiry, long now) {
        Long published = observationTime(forecastTime, today);
        if (published == null) throw new IllegalStateException("WEATHER_PHONE_CACHE_EMPTY");
        if (published < now - MAX_OBSERVATION_AGE_MS || published > now + MAX_FUTURE_SKEW_MS
                || (expiry != null && expiry > 0 && expiry <= now)) {
            throw new IllegalStateException("WEATHER_FORECAST_STALE");
        }
        return published;
    }

    private static Long observationTime(String forecastTime, Long today) {
        Long published = today;
        // DefaultWeatherHandler writes the provider observation time as text in epoch seconds.
        if (forecastTime != null && !forecastTime.isBlank()) {
            try { published = epochMillis(Long.parseLong(forecastTime.trim())); }
            catch (NumberFormatException ignored) { published = null; }
        }
        return published;
    }

    static Long epochMillis(long raw) {
        if (raw >= MIN_EPOCH_MS / 1000 && raw <= MAX_EPOCH_MS / 1000) raw *= 1000;
        return raw >= MIN_EPOCH_MS && raw <= MAX_EPOCH_MS ? raw : null;
    }

    static ZoneId resolveZone(String id, String offset) {
        if (id != null && !id.isBlank()) {
            try { return ZoneId.of(id.trim()); } catch (DateTimeException ignored) {}
        }
        if (offset != null && !offset.isBlank()) {
            try {
                double hours = Double.parseDouble(offset.trim());
                if (Double.isFinite(hours) && Math.abs(hours) <= 18) {
                    return ZoneOffset.ofTotalSeconds((int) Math.round(hours * 3600));
                }
            } catch (NumberFormatException ignored) {
                try { return ZoneId.of(offset.trim()); } catch (DateTimeException invalid) {}
            }
        }
        throw new IllegalStateException("WEATHER_FORECAST_INCOMPLETE");
    }

    static int condition(Integer raw) {
        // Phone WeatherTypeUtils classifies the same raw weather codes as the OHealth table.
        // weather_icon/day_icon/night_icon are separate provider fields, not this namespace.
        return raw != null && WeatherConditionMap.fromOHealth(raw) >= 0 ? raw : -1;
    }

    static String bandKey(String raw) throws Exception {
        if (BandWeatherEncoder.acceptableCityCode(raw)) return raw;
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8));
        StringBuilder key = new StringBuilder("oneplus:");
        for (int i = 0; i < 16; i++) {
            int value = Byte.toUnsignedInt(digest[i]);
            key.append(Character.forDigit(value >>> 4, 16)).append(Character.forDigit(value & 15, 16));
        }
        return key.toString();
    }

    private static boolean expired(Cursor row, long now) {
        Long expiry = count(row, "expire_time");
        return expiry != null && expiry > 0 && expiry <= now;
    }

    private static String firstText(String preferred, String fallback) {
        if (preferred != null && !preferred.isBlank()) return preferred.trim();
        return fallback == null || fallback.isBlank() ? null : fallback.trim();
    }

    private static String text(Cursor row, String name) {
        return row.getString(row.getColumnIndexOrThrow(name));
    }

    private static Long count(Cursor row, String name) {
        int index = row.getColumnIndexOrThrow(name);
        return row.getType(index) == Cursor.FIELD_TYPE_INTEGER ? row.getLong(index) : null;
    }

    private static Long time(Cursor row, String name) {
        Long value = count(row, name);
        return value == null ? null : epochMillis(value);
    }

    private static Integer integer(Cursor row, String name) {
        Long value = count(row, name);
        return value != null && value >= Integer.MIN_VALUE && value <= Integer.MAX_VALUE ? value.intValue() : null;
    }

    private static Integer range(Cursor row, String name, int min, int max) {
        Integer value = integer(row, name);
        return value != null && value >= min && value <= max ? value : null;
    }

    private static Double number(Cursor row, String name) {
        int index = row.getColumnIndexOrThrow(name);
        int type = row.getType(index);
        if (type != Cursor.FIELD_TYPE_FLOAT && type != Cursor.FIELD_TYPE_INTEGER) return null;
        double value = row.getDouble(index);
        return Double.isFinite(value) ? value : null;
    }

    private static Double temperature(Cursor row, String name) {
        Double value = number(row, name);
        return value != null && value >= -90 && value <= 60 ? value : null;
    }
}
