// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.service;

import android.content.Context;
import android.location.Address;
import android.location.Geocoder;
import android.location.Location;
import android.location.LocationManager;
import android.location.LocationListener;
import android.location.LocationRequest;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.function.Consumer;

/** The activity owns lifecycle and timeout. The live weather service never calls this class. */
public final class ForegroundWeatherLocation {
    static final long MAX_FIX_AGE_MS = 15 * 60 * 1000L;
    static final long MAX_CACHED_FIX_AGE_MS = 2 * 60 * 1000L;
    static final long GPS_FALLBACK_DELAY_MS = 4_000L;
    public static final long GPS_WINDOW_MS = 60_000L;
    public enum Status { READY, PERMISSION, DISABLED, UNAVAILABLE, REGION_UNAVAILABLE }
    public record Result(Status status, OpenMeteoClient.City city, long sampledAtMs) {}
    public record Fix(double latitude, double longitude, long sampledAtMs) {
        public OpenMeteoClient.City unnamedCity() {
            return new OpenMeteoClient.City(Long.MAX_VALUE, "当前位置", "", latitude, longitude);
        }
    }

    private ForegroundWeatherLocation() {}

    public static void request(Context context, CancellationSignal cancel, Runnable onSatelliteFallback,
                               Consumer<Fix> fixed, Consumer<Result> done) {
        if (!StandaloneWeatherCity.hasLocationPermission(context)) { complete(done, Status.PERMISSION); return; }
        LocationManager manager = context.getSystemService(LocationManager.class);
        if (manager == null) { complete(done, Status.UNAVAILABLE); return; }
        try {
            if (!manager.isLocationEnabled()) { complete(done, Status.DISABLED); return; }
            var providers = java.util.List.of(LocationManager.NETWORK_PROVIDER, LocationManager.FUSED_PROVIDER).stream()
                    .filter(manager::isProviderEnabled).toList();
            boolean satellite = allowsSatellite(context.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)
                    == android.content.pm.PackageManager.PERMISSION_GRANTED,
                    manager.isProviderEnabled(LocationManager.GPS_PROVIDER));
            if (providers.isEmpty() && !satellite) { complete(done, Status.UNAVAILABLE); return; }
            Fix recent = null;
            for (String provider : providers) {
                Fix candidate = recentFix(manager, provider);
                if (candidate != null && (recent == null || candidate.sampledAtMs() > recent.sampledAtMs())) recent = candidate;
            }
            if (recent != null) { describeFix(context, cancel, recent, fixed, done); return; }
            var requests = providers.stream().map(ignored -> new CancellationSignal()).toList();
            var gps = new CancellationSignal();
            var main = new Handler(Looper.getMainLooper());
            int[] pending = { providers.size() + (satellite ? 1 : 0) };
            boolean[] resolved = { false };
            Runnable[] startGps = { null };
            Consumer<Location> reply = location -> {
                if (cancel.isCanceled() || resolved[0]) return;
                Fix candidate = asFix(location, MAX_FIX_AGE_MS);
                if (candidate == null) {
                    if (--pending[0] == 0) complete(done, Status.UNAVAILABLE);
                    return;
                }
                resolved[0] = true;
                if (startGps[0] != null) main.removeCallbacks(startGps[0]);
                requests.forEach(CancellationSignal::cancel);
                gps.cancel();
                describeFix(context, cancel, candidate, fixed, done);
            };
            startGps[0] = () -> {
                if (cancel.isCanceled() || resolved[0]) return;
                onSatelliteFallback.run();
                Fix cached = recentFix(manager, LocationManager.GPS_PROVIDER);
                if (cached != null) {
                    resolved[0] = true;
                    requests.forEach(CancellationSignal::cancel);
                    describeFix(context, cancel, cached, fixed, done);
                } else {
                    try {
                        LocationListener listener = location -> {
                            if (asFix(location, MAX_CACHED_FIX_AGE_MS) != null) reply.accept(location);
                        };
                        var request = new LocationRequest.Builder(1_000L)
                                .setQuality(LocationRequest.QUALITY_HIGH_ACCURACY)
                                .setDurationMillis(GPS_WINDOW_MS).build();
                        manager.requestLocationUpdates(LocationManager.GPS_PROVIDER, request, context.getMainExecutor(), listener);
                        gps.setOnCancelListener(() -> {
                            try { manager.removeUpdates(listener); } catch (RuntimeException ignored) { }
                        });
                    }
                    catch (RuntimeException unavailable) { reply.accept(null); }
                }
            };
            cancel.setOnCancelListener(() -> {
                main.removeCallbacks(startGps[0]);
                requests.forEach(CancellationSignal::cancel);
                gps.cancel();
            });
            if (satellite) main.postDelayed(startGps[0], providers.isEmpty() ? 0 : GPS_FALLBACK_DELAY_MS);
            for (int i = 0; i < providers.size(); i++) {
                try {
                    manager.getCurrentLocation(providers.get(i), requests.get(i), context.getMainExecutor(), reply);
                } catch (RuntimeException unavailable) { reply.accept(null); }
            }
        } catch (SecurityException denied) { complete(done, Status.PERMISSION); }
        catch (RuntimeException unavailable) { complete(done, Status.UNAVAILABLE); }
    }

    static boolean allowsSatellite(boolean alreadyPrecise, boolean gpsEnabled) { return alreadyPrecise && gpsEnabled; }

    private static Fix recentFix(LocationManager manager, String provider) {
        try { return asFix(manager.getLastKnownLocation(provider), MAX_CACHED_FIX_AGE_MS); }
        catch (RuntimeException unavailable) { return null; }
    }

    private static Fix asFix(Location location, long maxAge) {
        if (location == null) return null;
        long age = location.getElapsedRealtimeAgeMillis();
        if (age < 0 || age > maxAge || !sane(location.getLatitude(), 90) || !sane(location.getLongitude(), 180)) return null;
        return new Fix(rounded(location.getLatitude()), rounded(location.getLongitude()), System.currentTimeMillis() - age);
    }

    private static void describeFix(Context context, CancellationSignal cancel, Fix fix, Consumer<Fix> fixed, Consumer<Result> done) {
        if (cancel.isCanceled()) return;
        fixed.accept(fix);
        if (!cancel.isCanceled()) resolveRegion(context, cancel, fix.latitude(), fix.longitude(), fix.sampledAtMs(), done);
    }

    private static void resolveRegion(Context context, CancellationSignal cancel, double latitude, double longitude,
                                      long sampled, Consumer<Result> done) {
        try {
            if (!Geocoder.isPresent()) { complete(done, Status.REGION_UNAVAILABLE); return; }
            new Geocoder(context, Locale.getDefault()).getFromLocation(latitude, longitude, 1, new Geocoder.GeocodeListener() {
                @Override public void onGeocode(java.util.List<Address> results) {
                    context.getMainExecutor().execute(() -> {
                        if (cancel.isCanceled()) return;
                        if (results.isEmpty()) { complete(done, Status.REGION_UNAVAILABLE); return; }
                        try {
                            Address address = results.get(0);
                            String name = first(address.getLocality(), address.getSubAdminArea(), address.getAdminArea());
                            String region = first(address.getAdminArea());
                            String country = first(address.getCountryCode());
                            var city = new OpenMeteoClient.City(regionId(name, region, country), name,
                                    name.equals(region) ? "" : region, latitude, longitude);
                            done.accept(new Result(Status.READY, city, sampled));
                        } catch (Exception invalid) { complete(done, Status.REGION_UNAVAILABLE); }
                    });
                }
                @Override public void onError(String ignored) {
                    context.getMainExecutor().execute(() -> {
                        if (!cancel.isCanceled()) complete(done, Status.REGION_UNAVAILABLE);
                    });
                }
            });
        } catch (RuntimeException unavailable) { complete(done, Status.REGION_UNAVAILABLE); }
    }

    static double rounded(double coordinate) { return Math.round(coordinate * 10.0) / 10.0; }

    static boolean sane(double coordinate, int limit) {
        return Double.isFinite(coordinate) && Math.abs(coordinate) <= limit;
    }

    static long regionId(String name, String region, String country) throws java.security.NoSuchAlgorithmException {
        byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest((country + "\n" + region + "\n" + name).getBytes(StandardCharsets.UTF_8));
        // Separate these locally derived IDs from the gazetteer IDs used by manually selected cities.
        long id = (ByteBuffer.wrap(digest).getLong() & ((1L << 62) - 1)) | (1L << 62);
        return id == Long.MAX_VALUE ? id - 1 : id;
    }

    private static String first(String... values) {
        for (String value : values) if (value != null && !value.isBlank()) return value.strip();
        return "";
    }

    private static void complete(Consumer<Result> done, Status status) { done.accept(new Result(status, null, 0)); }
}
