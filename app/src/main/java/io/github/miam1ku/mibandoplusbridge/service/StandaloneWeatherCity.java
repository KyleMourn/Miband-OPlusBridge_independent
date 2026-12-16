// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.service;

import android.content.Context;
import org.json.JSONException;
import org.json.JSONObject;

/** Separate from the OPPO forecast and band city-association stores. */
public final class StandaloneWeatherCity {
    private static final String PREFS = "standalone-weather";
    private static final String SELECTION = "city";
    private static final String AUTO = "follow-location";
    private static final String LOCATED = "located-city";
    private static final String LOCATED_AT = "located-at";
    static final long MAX_LOCATION_AGE_MS = 24 * 60 * 60 * 1000L;

    private StandaloneWeatherCity() {}

    public static OpenMeteoClient.City readManual(Context context) {
        return decode(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(SELECTION, ""));
    }

    public static OpenMeteoClient.City read(Context context) {
        var prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        return select(prefs.getBoolean(AUTO, false) && hasLocationPermission(context),
                decode(prefs.getString(LOCATED, "")), prefs.getLong(LOCATED_AT, 0), System.currentTimeMillis(),
                decode(prefs.getString(SELECTION, "")));
    }

    static OpenMeteoClient.City select(boolean follow, OpenMeteoClient.City auto, long sampleTime, long now,
                                     OpenMeteoClient.City manual) {
        return follow && auto != null && sampleTime > 0 && sampleTime <= now && now - sampleTime <= MAX_LOCATION_AGE_MS
                ? auto : manual;
    }

    public static boolean followsLocation(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(AUTO, false);
    }

    public static boolean hasLocationPermission(Context context) {
        return context.checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION)
                == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    public static boolean setFollowLocation(Context context, boolean enabled) {
        var edit = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(AUTO, enabled);
        if (!enabled) edit.remove(LOCATED).remove(LOCATED_AT);
        return edit.commit();
    }

    public static boolean publishLocation(Context context, OpenMeteoClient.City city, long sampleTime) {
        if (!followsLocation(context) || !hasLocationPermission(context)) return false;
        try {
            return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putString(LOCATED, encode(city)).putLong(LOCATED_AT, sampleTime).commit();
        } catch (JSONException invalid) {
            return false;
        }
    }

    public static boolean write(Context context, OpenMeteoClient.City city) {
        try {
            return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putString(SELECTION, encode(city)).putBoolean(AUTO, false)
                    .remove(LOCATED).remove(LOCATED_AT).commit();
        } catch (JSONException invalid) {
            return false;
        }
    }

    static String encode(OpenMeteoClient.City city) throws JSONException {
        return new JSONObject().put("id", city.id()).put("name", city.name()).put("region", city.region())
                .put("latitude", city.latitude()).put("longitude", city.longitude()).toString();
    }

    static OpenMeteoClient.City decode(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            JSONObject json = new JSONObject(value);
            return new OpenMeteoClient.City(json.getLong("id"), json.getString("name"), json.getString("region"),
                    json.getDouble("latitude"), json.getDouble("longitude"));
        } catch (JSONException | IllegalArgumentException invalid) {
            return null;
        }
    }
}
