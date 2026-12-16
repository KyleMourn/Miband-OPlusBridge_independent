// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.data;

import android.content.Context;
import android.os.UserManager;
import io.github.miam1ku.mibandoplusbridge.integration.DeviceCardProvider;
import io.github.miam1ku.mibandoplusbridge.protocol.BandBatteryState;
import io.github.miam1ku.mibandoplusbridge.service.OwnershipController;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import org.json.JSONObject;

/** Single writer for public, non-secret device state projected into MyDevices. */
public final class BandStateRepository {
    private static final Object STATE_LOCK = new Object();
    private final Context context;

    public BandStateRepository(Context context) {
        Context application = context.getApplicationContext();
        this.context = application == null ? context : application;
    }

    /** True when {@code address} is the stored band. Throws when the user is still locked. */
    public boolean matchesAddress(String address) {
        synchronized (STATE_LOCK) {
            if (!isUnlocked()) throw new IllegalStateException("USER_LOCKED");
            return MacIds.same(state().getString("mac", ""), address);
        }
    }

    /** Stored band MAC, or empty while the snapshot cannot be read. Used to ask for the system bond again. */
    public String address() {
        synchronized (STATE_LOCK) {
            if (!isUnlocked()) return "";
            return state().getString("mac", "");
        }
    }

    /** Stable per-device key used for capability caches. Empty while locked or unregistered. */
    public String deviceId() {
        synchronized (STATE_LOCK) {
            if (!isUnlocked()) return "";
            return state().getString("deviceId", "");
        }
    }

    public record StepSample(long total, long measuredAtMs) {}

    /** Latest total and its sample time from a single device-state snapshot. */
    public StepSample stepSample() {
        synchronized (STATE_LOCK) {
            return readStepSample(isUnlocked() ? state() : null);
        }
    }

    static StepSample readStepSample(LocalPrefs snapshot) {
        if (snapshot == null) return new StepSample(-1, 0);
        long steps = snapshot.getLong("stepsToday", -1);
        long atMs = snapshot.getLong("stepsAtMs", 0);
        return steps >= 0 && steps <= 200_000L && atMs > 0
                ? new StepSample(steps, atMs) : new StepSample(-1, 0);
    }

    /** Resolve the persisted value for the UI without relabelling an older sample as today. */
    public static long stepsForLocalDay(long steps, long sampleAtMs, long nowMs, ZoneId zone) {
        if (steps < 0 || steps > 200_000L || sampleAtMs <= 0 || sampleAtMs > nowMs) return -1;
        return LocalDate.ofInstant(Instant.ofEpochMilli(sampleAtMs), zone)
                .equals(LocalDate.ofInstant(Instant.ofEpochMilli(nowMs), zone)) ? steps : -1;
    }

    public boolean isRegistered() {
        synchronized (STATE_LOCK) {
            // Credential-encrypted preferences and binding decryption wait until the user is unlocked.
            return isUnlocked() && state().getBoolean("registered", false);
        }
    }

    public void registerDevice() throws Exception {
        synchronized (STATE_LOCK) {
            LocalPrefs state = state();
            JSONObject binding = new BindingStore(context).read();
            if (binding == null) throw new IllegalStateException("UNPROVISIONED");
            String model = binding.optString("model", "");
            if (model.isBlank()
                    || !TransportObservation.supportsLive(TransportObservation.liveProfileForBinding(context, binding), model)) {
                throw new IllegalStateException("OBSERVED_PROFILE_REQUIRED");
            }
            normalizeStoredSecrets(binding);
            String problem = BindingShape.reject(binding);
            SessionLog.line(context, "bridge BINDING_CHECK " + BindingShape.describe(binding)
                    + " reject=" + (problem == null ? "none" : problem));
            if (problem != null) throw new IllegalStateException(problem);
            String mac = binding.optString("address", "");
            String deviceId = deviceId(binding);
            String existing = state.getString("deviceId", "");
            // A retained snapshot owns its existing history, even after removal.
            if (!existing.isEmpty() && !existing.equals(deviceId)) {
                throw new IllegalStateException("DEVICE_IDENTITY_CHANGED");
            }
            if (state.getBoolean("registered", false)) {
                requireMatchingBinding(state, binding);
                return;
            }
            String name = BandCatalog.displayName(model, binding.optString("deviceName", ""));
            long now = System.currentTimeMillis();
            if (!state.edit().putString("deviceId", deviceId)
                    .putString("identitySource", binding.optString("did", "").isBlank() ? "verifiedMac" : "did")
                    .putString("name", name).putString("mac", mac).putString("modelId", model)
                    .remove("firmware")
                    .putBoolean("registered", true).putBoolean("connected", false)
                    .putLong("registeredAtMs", state.getLong("registeredAtMs", 0) > 0
                            ? state.getLong("registeredAtMs", 0) : now)
                    .putLong("lastUpdateMs", now)
                    .putLong("revision", state.getLong("revision", 0) + 1).commit()) {
                throw new IllegalStateException("BAND_STATE_STORAGE_FAILED");
            }
            context.getContentResolver().notifyChange(DeviceCardProvider.URI, null);
        }
    }

    public void unregisterDevice() {
        synchronized (STATE_LOCK) {
            LocalPrefs state = state();
            if (!state.edit().putBoolean("registered", false).putBoolean("connected", false)
                    .putLong("lastUpdateMs", System.currentTimeMillis())
                    .putLong("revision", state.getLong("revision", 0) + 1).commit()) {
                throw new IllegalStateException("BAND_STATE_STORAGE_FAILED");
            }
            context.getContentResolver().notifyChange(DeviceCardProvider.URI, null);
        }
    }

    public void recordVerifiedDevice(BindingStore.Identity authenticated, int battery, Integer chargerState, boolean connected,
                                     String firmware, String hardware, String sku) throws Exception {
        if (!isRegistered()) return;
        boolean nativeReady = new OwnershipController(context).nativeReady();
        synchronized (STATE_LOCK) {
            if (!isRegistered()) return;
            if (!nativeReady) {
                throw new IllegalStateException("OFFICIAL_MODE");
            }
            BandBatteryState batteryState = new BandBatteryState(battery, chargerState);
            LocalPrefs state = state();
            BindingStore.Identity binding = new BindingStore(context).readIdentity();
            if (!matchesVerifiedBinding(state, authenticated, binding)) {
                throw new IllegalStateException("DEVICE_IDENTITY_CHANGED");
            }
            if (firmware == null || firmware.isBlank() || hardware == null || hardware.isBlank()) {
                throw new IllegalStateException("FIRMWARE_OR_MODEL_UNSUPPORTED");
            }
            int previousBattery = state.getInt("battery", -1);
            int previousChargerState = state.getInt("chargerState", 0);
            applyVerifiedDevice(state, batteryState, connected, firmware, hardware, sku,
                    System.currentTimeMillis(), () -> {
                        if (previousBattery != battery
                                || previousChargerState != (batteryState.chargerState() == null
                                        ? 0 : batteryState.chargerState())) {
                            // One line per change: the wrist value and the phone value can be compared later.
                            SessionLog.line(context, "BATTERY level=" + battery + " chargerState=" + chargerState);
                        }
                        context.getContentResolver().notifyChange(DeviceCardProvider.URI, null);
                    });
        }
    }

    static boolean matchesVerifiedBinding(LocalPrefs state, BindingStore.Identity authenticated, BindingStore.Identity current) {
        return authenticated != null && authenticated.equals(current)
                && matchesRegisteredDevice(state, authenticated.deviceId())
                && state.getString("mac", "").equals(authenticated.address())
                && state.getString("modelId", "").equals(authenticated.model());
    }

    static boolean verifiedDeviceUnchanged(LocalPrefs state, BandBatteryState battery, boolean connected,
                                           String firmware, String hardware, String sku) {
        if (!state.has("connected") || state.getBoolean("connected", false) != connected) return false;
        if (state.getInt("battery", -1) != battery.level()) return false;
        boolean telemetrySame = battery.charging() == null
                ? !state.has("charging") && !state.has("chargerState")
                : state.has("charging")
                        && state.getBoolean("charging", false) == battery.charging()
                        && state.has("chargerState")
                        && state.getInt("chargerState", 0) == battery.chargerState();
        if (!telemetrySame) return false;
        if (!firmware.equals(state.getString("verifiedFirmware", ""))) return false;
        if (!hardware.equals(state.getString("verifiedHardware", ""))) return false;
        return sku == null || sku.isBlank() || sku.equals(state.getString("sku", ""));
    }

    static boolean applyVerifiedDevice(LocalPrefs state, BandBatteryState batteryState,
                                       boolean connected, String firmware, String hardware,
                                       String sku, long nowMs, Runnable onChanged) {
        if (verifiedDeviceUnchanged(state, batteryState, connected, firmware, hardware, sku)) {
            return false;
        }
        var editor = state.edit().putBoolean("connected", connected)
                .putString("verifiedFirmware", firmware).putString("verifiedHardware", hardware)
                .putLong("lastUpdateMs", nowMs)
                .putLong("revision", state.getLong("revision", 0) + 1);
        writeBattery(editor, batteryState);
        if (sku != null && !sku.isBlank()) editor.putString("sku", sku);
        if (!editor.commit()) {
            throw new IllegalStateException("BAND_STATE_STORAGE_FAILED");
        }
        if (onChanged != null) onChanged.run();
        return true;
    }

    /** Clear stale charging telemetry when the current response supplies only a percentage. */
    static void writeBattery(LocalPrefs.Editor editor, BandBatteryState battery) {
        editor.putInt("battery", battery.level());
        if (battery.charging() == null) {
            editor.remove("charging").remove("chargerState");
        } else {
            editor.putBoolean("charging", battery.charging()).putInt("chargerState", battery.chargerState());
        }
    }

    /** The body picture changed. Bump the card revision so device space reads the new URI. */
    public void noteDeviceImage() {
        synchronized (STATE_LOCK) {
            if (!isUnlocked() || !state().getBoolean("registered", false)) return;
            LocalPrefs state = state();
            if (!state.edit().putLong("revision", state.getLong("revision", 0) + 1)
                    .putLong("lastUpdateMs", System.currentTimeMillis()).commit()) return;
            context.getContentResolver().notifyChange(DeviceCardProvider.URI, null);
        }
    }

    /** Rewrite a spaced or Base64 key, and an uppercased MAC, before the gate runs. */
    private void normalizeStoredSecrets(JSONObject binding) throws Exception {
        boolean changed = false;
        String token = AuthToken.normalize(binding.optString("token", ""));
        if (AuthToken.hex32(token) && !token.equals(binding.optString("token", ""))) {
            binding.put("token", token);
            changed = true;
        }
        String address = binding.optString("address", "").trim().toUpperCase(java.util.Locale.ROOT);
        if (BindingShape.mac(address) && !address.equals(binding.optString("address", ""))) {
            binding.put("address", address);
            changed = true;
        }
        if (changed) new BindingStore(context).save(binding);
    }

    private boolean isUnlocked() {
        UserManager users = context.getSystemService(UserManager.class);
        return users != null && users.isUserUnlocked();
    }

    private LocalPrefs state() {
        if (!isUnlocked()) throw new IllegalStateException("USER_LOCKED");
        return LocalPrefs.open(context, "band-state");
    }

    public static String deviceId(JSONObject binding) throws Exception {
        String did = binding.optString("did", "");
        String mac = binding.optString("address", "");
        if (did.isBlank() && !mac.matches("[0-9A-F]{2}(:[0-9A-F]{2}){5}")) {
            throw new IllegalStateException("DEVICE_IDENTITY_UNCONFIRMED");
        }
        return "miband11_" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest((did.isBlank() ? mac.replace(":", "") : did).getBytes(StandardCharsets.UTF_8)));
    }

    private static void requireMatchingBinding(LocalPrefs state, JSONObject binding) throws Exception {
        if (!state.getString("deviceId", "").equals(deviceId(binding))
                || !state.getString("mac", "").equals(binding.optString("address", ""))
                || !state.getString("modelId", "").equals(binding.optString("model", ""))) {
            throw new IllegalStateException("DEVICE_IDENTITY_CHANGED");
        }
    }

    public void markSessionClosed() {
        clearConnectedCard(null);
    }

    /** Close a specific socket session without touching a different device card. */
    public void markSessionClosed(String expectedDeviceId) {
        if (expectedDeviceId == null || expectedDeviceId.isBlank()) return;
        clearConnectedCard(expectedDeviceId);
    }

    private void clearConnectedCard(String expectedDeviceId) {
        synchronized (STATE_LOCK) {
            if (!isUnlocked()) return;
            applySessionClosed(state(), expectedDeviceId, System.currentTimeMillis(),
                    () -> context.getContentResolver().notifyChange(DeviceCardProvider.URI, null));
        }
    }

    static boolean applySessionClosed(LocalPrefs state, String expectedDeviceId, long now, Runnable notify) {
        String deviceId = state.getString("deviceId", "");
        if (deviceId.isBlank() || (expectedDeviceId != null && !matchesRegisteredDevice(state, expectedDeviceId))
                || !state.getBoolean("connected", false)) return false;
        if (!state.edit().putBoolean("connected", false).putLong("lastUpdateMs", now)
                .putLong("revision", state.getLong("revision", 0) + 1).commit()) {
            throw new IllegalStateException("BAND_STATE_STORAGE_FAILED");
        }
        notify.run();
        return true;
    }

    public void disconnected() {
        synchronized (STATE_LOCK) {
            if (!isUnlocked()) return;
            LocalPrefs state = state();
            if (!state.getBoolean("connected", false)) return;
            if (!state.edit().putBoolean("connected", false).putInt("battery", -1)
                    .putLong("lastUpdateMs", System.currentTimeMillis())
                    .putLong("revision", state.getLong("revision", 0) + 1).commit()) {
                throw new IllegalStateException("BAND_STATE_STORAGE_FAILED");
            }
            context.getContentResolver().notifyChange(DeviceCardProvider.URI, null);
        }
    }

    public boolean recordSyncCompleted(String expectedDeviceId) {
        synchronized (STATE_LOCK) {
            if (!isUnlocked()) return false;
            return applySyncCompleted(state(), expectedDeviceId, System.currentTimeMillis(),
                    () -> context.getContentResolver().notifyChange(DeviceCardProvider.URI, null));
        }
    }

    static boolean applySyncCompleted(LocalPrefs state, String expectedDeviceId, long now, Runnable notify) {
        if (!matchesRegisteredDevice(state, expectedDeviceId)) return false;
        if (!state.edit().putLong("lastSyncAtMs", now)
                .putLong("revision", state.getLong("revision", 0) + 1).commit()) {
            throw new IllegalStateException("BAND_STATE_STORAGE_FAILED");
        }
        notify.run();
        return true;
    }

    static boolean matchesRegisteredDevice(LocalPrefs state, String expectedDeviceId) {
        return expectedDeviceId != null && !expectedDeviceId.isBlank()
                && state.getBoolean("registered", false)
                && expectedDeviceId.equals(state.getString("deviceId", ""));
    }

    /** Activity rows stay on this band. OHealth's shared daily statistics are written by the health hooks. */
    public void recordSport(String expectedDeviceId, long stepsToday, int heartRate, long measuredAtMs) {
        synchronized (STATE_LOCK) {
            if (!isUnlocked()) return;
            LocalPrefs state = state();
            if (!matchesRegisteredDevice(state, expectedDeviceId)) return;
            if (measuredAtMs <= 0) return;
            boolean hasSteps = stepsToday >= 0 && stepsToday <= 200_000L
                    && measuredAtMs >= state.getLong("stepsAtMs", 0);
            boolean hasHeartRate = heartRate > 0 && heartRate <= 250
                    && measuredAtMs >= state.getLong("heartRateAtMs", 0);
            if (!hasSteps && !hasHeartRate) return;
            LocalPrefs.Editor edit = state.edit();
            if (hasSteps) edit.putLong("stepsToday", stepsToday).putLong("stepsAtMs", measuredAtMs);
            if (hasHeartRate) edit.putInt("heartRate", heartRate).putLong("heartRateAtMs", measuredAtMs);
            if (!edit.remove("sportAtMs")
                    .putLong("revision", state.getLong("revision", 0) + 1).commit()) {
                throw new IllegalStateException("BAND_STATE_STORAGE_FAILED");
            }
            context.getContentResolver().notifyChange(DeviceCardProvider.URI, null);
        }
    }
    /** A fresh daily report can correct the total. Older reports cannot undo a newer same-day total. */
    public void recordDailySteps(String expectedDeviceId, long stepsToday, long measuredAtMs, boolean authoritative) {
        synchronized (STATE_LOCK) {
            if (!isUnlocked()) return;
            LocalPrefs state = state();
            if (!matchesRegisteredDevice(state, expectedDeviceId)) return;
            if (measuredAtMs <= 0 || stepsToday < 0 || stepsToday > 200_000L) return;
            long previousAt = state.getLong("stepsAtMs", 0);
            long previous = state.getLong("stepsToday", -1);
            long storedAt = dailyStepsWriteTime(previous, previousAt, stepsToday, measuredAtMs,
                    authoritative, ZoneId.systemDefault());
            if (storedAt < 0) return;
            if (!state.edit().putLong("stepsToday", stepsToday).putLong("stepsAtMs", storedAt)
                    .remove("sportAtMs").putLong("revision", state.getLong("revision", 0) + 1).commit()) {
                throw new IllegalStateException("BAND_STATE_STORAGE_FAILED");
            }
            context.getContentResolver().notifyChange(DeviceCardProvider.URI, null);
        }
    }
    static long dailyStepsWriteTime(long previous, long previousAt, long steps, long measuredAt,
                                    boolean authoritative, ZoneId zone) {
        boolean sameDay = previousAt > 0 && LocalDate.ofInstant(Instant.ofEpochMilli(previousAt), zone)
                .equals(LocalDate.ofInstant(Instant.ofEpochMilli(measuredAt), zone));
        if (measuredAt < previousAt && !(sameDay && authoritative && steps > previous)) return -1;
        if (!authoritative && sameDay && previous >= steps) return -1;
        long storedAt = Math.max(previousAt, measuredAt);
        return previous == steps && storedAt == previousAt ? -1 : storedAt;
    }

    /** Already stored files update the card without waiting for another band download. */
    public static void refreshStoredSteps(Context context) {
        ZoneId zone = ZoneId.systemDefault();
        LocalDate today = LocalDate.now(zone);
        long dayStart = today.atStartOfDay(zone).toInstant().toEpochMilli();
        long dayEnd = today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli();
        try {
            BindingStore.Identity binding = new BindingStore(context).readIdentity();
            if (binding == null || binding.deviceId().isBlank()) return;
            java.util.List<io.github.miam1ku.mibandoplusbridge.protocol.BandHistoryParser.Measurement> rows;
            try (HealthRecordStore store = new HealthRecordStore(context)) {
                rows = store.storedSteps(binding.deviceId(), dayStart, dayEnd);
            }
            io.github.miam1ku.mibandoplusbridge.protocol.BandHistoryParser.DailySteps steps =
                    io.github.miam1ku.mibandoplusbridge.protocol.BandHistoryParser.todaySteps(rows, dayStart, dayEnd);
            if (steps == null) return;
            new BandStateRepository(context).recordDailySteps(binding.deviceId(), steps.steps, steps.measuredAtMs, steps.authoritative);
        } catch (Exception unavailable) {
            // A locked or unconfirmed store leaves the last displayed total unchanged.
        }
    }



}
