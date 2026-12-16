// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.data;

import static org.junit.Assert.*;
import io.github.miam1ku.mibandoplusbridge.protocol.BandBatteryState;
import java.io.File;
import java.nio.file.Files;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Test;

public class BandStateBatteryTest {
    @After public void tearDown() {
        LocalPrefs.clearCacheForTest();
    }
    @Test public void unknownStatusClearsStaleChargingWhileUpdatingBattery() throws Exception {
        for (Integer status : new Integer[] {null, 0, 9}) {
            JSONObject stored = persist(new JSONObject().put("charging", true).put("chargerState", 1)
                    .put("battery", 10).put("connected", true), new BandBatteryState(72, status));
            assertEquals(72, stored.getInt("battery"));
            assertTrue(stored.getBoolean("connected"));
            assertFalse(stored.has("charging"));
            assertFalse(stored.has("chargerState"));
        }
    }

    @Test public void knownStatusPersistsChargingAndFullOrIdle() throws Exception {
        for (int status = 1; status <= 3; status++) {
            JSONObject stored = persist(new JSONObject(), new BandBatteryState(100, status));
            assertEquals(status, stored.getInt("chargerState"));
            assertEquals(status == 1, stored.getBoolean("charging"));
            assertEquals(100, stored.getInt("battery"));
        }
    }

    @Test public void unchangedVerifiedDeviceSkipsWriteRevisionBumpAndNotify() throws Exception {
        File file = Files.createTempFile("band-verified-noop", ".json").toFile();
        try {
            LocalPrefs prefs = newPrefs(file, new JSONObject().put("registered", true).put("revision", 5L));
            AtomicInteger notifies = new AtomicInteger();

            assertTrue(BandStateRepository.applyVerifiedDevice(
                    prefs, new BandBatteryState(84, 2), true, "2.1.0", "hw-a", "CN", 1_000L, notifies::incrementAndGet));
            assertEquals(1, notifies.get());
            assertEquals(6L, prefs.getLong("revision", 0));
            assertEquals(1_000L, prefs.getLong("lastUpdateMs", 0));

            // Identical telemetry returns early without writing, bumping revision, or notifying.
            assertFalse(BandStateRepository.applyVerifiedDevice(
                    prefs, new BandBatteryState(84, 2), true, "2.1.0", "hw-a", "CN", 601_000L, notifies::incrementAndGet));
            assertEquals(1, notifies.get());
            assertEquals(6L, prefs.getLong("revision", 0));
            assertEquals(1_000L, prefs.getLong("lastUpdateMs", 0));

            // Blank or null sku does not overwrite existing sku and stays a no-op.
            assertFalse(BandStateRepository.applyVerifiedDevice(
                    prefs, new BandBatteryState(84, 2), true, "2.1.0", "hw-a", "", 700_000L, notifies::incrementAndGet));
            assertFalse(BandStateRepository.applyVerifiedDevice(
                    prefs, new BandBatteryState(84, 2), true, "2.1.0", "hw-a", null, 800_000L, notifies::incrementAndGet));
            assertEquals(1, notifies.get());
            assertEquals(6L, prefs.getLong("revision", 0));
            assertEquals("CN", prefs.getString("sku", ""));

            // Clearing unknown charger state writes once, then subsequent unknown charger polls are no-ops.
            assertTrue(BandStateRepository.applyVerifiedDevice(
                    prefs, new BandBatteryState(84, null), true, "2.1.0", "hw-a", "CN", 900_000L, notifies::incrementAndGet));
            assertEquals(2, notifies.get());
            assertEquals(7L, prefs.getLong("revision", 0));
            assertFalse(prefs.has("charging"));
            assertFalse(prefs.has("chargerState"));

            assertFalse(BandStateRepository.applyVerifiedDevice(
                    prefs, new BandBatteryState(84, 0), true, "2.1.0", "hw-a", "CN", 1_000_000L, notifies::incrementAndGet));
            assertEquals(2, notifies.get());
            assertEquals(7L, prefs.getLong("revision", 0));
        } finally {
            Files.deleteIfExists(file.toPath());
        }
    }

    @Test public void anyChangedVerifiedDeviceFieldBumpsRevisionAndNotifies() throws Exception {
        File file = Files.createTempFile("band-verified-change", ".json").toFile();
        try {
            LocalPrefs prefs = newPrefs(file, new JSONObject().put("registered", true).put("revision", 1L));
            AtomicInteger notifies = new AtomicInteger();

            assertTrue(BandStateRepository.applyVerifiedDevice(
                    prefs, new BandBatteryState(50, 2), true, "1.0.0", "hw1", "CN", 100L, notifies::incrementAndGet));
            // Battery change
            assertTrue(BandStateRepository.applyVerifiedDevice(
                    prefs, new BandBatteryState(49, 2), true, "1.0.0", "hw1", "CN", 200L, notifies::incrementAndGet));
            // Charger state change
            assertTrue(BandStateRepository.applyVerifiedDevice(
                    prefs, new BandBatteryState(49, 1), true, "1.0.0", "hw1", "CN", 300L, notifies::incrementAndGet));
            // Connection state change
            assertTrue(BandStateRepository.applyVerifiedDevice(
                    prefs, new BandBatteryState(49, 1), false, "1.0.0", "hw1", "CN", 400L, notifies::incrementAndGet));
            // Firmware change
            assertTrue(BandStateRepository.applyVerifiedDevice(
                    prefs, new BandBatteryState(49, 1), false, "1.0.1", "hw1", "CN", 500L, notifies::incrementAndGet));
            // Hardware change
            assertTrue(BandStateRepository.applyVerifiedDevice(
                    prefs, new BandBatteryState(49, 1), false, "1.0.1", "hw2", "CN", 600L, notifies::incrementAndGet));
            // Non-blank SKU change
            assertTrue(BandStateRepository.applyVerifiedDevice(
                    prefs, new BandBatteryState(49, 1), false, "1.0.1", "hw2", "GL", 700L, notifies::incrementAndGet));

            assertEquals(7, notifies.get());
            assertEquals(8L, prefs.getLong("revision", 0));
            assertEquals("GL", prefs.getString("sku", ""));
        } finally {
            Files.deleteIfExists(file.toPath());
        }
    }

    @Test public void onlyTheRegisteredSessionDeviceCanRecordSyncCompletion() throws Exception {
        File file = Files.createTempFile("band-sync-stamp", ".json").toFile();
        try {
            LocalPrefs prefs = newPrefs(file, new JSONObject().put("registered", true)
                    .put("deviceId", "current").put("lastSyncAtMs", 100L).put("revision", 5L));
            AtomicInteger notifies = new AtomicInteger();
            assertFalse(BandStateRepository.applySyncCompleted(prefs, "old", 200L, notifies::incrementAndGet));
            assertFalse(BandStateRepository.applySyncCompleted(prefs, "", 200L, notifies::incrementAndGet));
            assertEquals(100L, LocalPrefs.readStored(file).json.getLong("lastSyncAtMs"));
            assertEquals(0, notifies.get());
            assertTrue(BandStateRepository.applySyncCompleted(prefs, "current", 300L, notifies::incrementAndGet));
            assertEquals(300L, LocalPrefs.readStored(file).json.getLong("lastSyncAtMs"));
            assertEquals(6L, prefs.getLong("revision", 0));
            assertEquals(1, notifies.get());
            assertTrue(prefs.edit().putBoolean("registered", false).commit());
            assertFalse(BandStateRepository.applySyncCompleted(prefs, "current", 400L, notifies::incrementAndGet));
            assertEquals(300L, LocalPrefs.readStored(file).json.getLong("lastSyncAtMs"));
            assertEquals(1, notifies.get());
        } finally {
            Files.deleteIfExists(file.toPath());
        }
    }

    @Test public void healthCardIdentityRejectsReplacedAndUnregisteredBindings() throws Exception {
        File file = Files.createTempFile("band-summary-device", ".json").toFile();
        try {
            LocalPrefs prefs = newPrefs(file, new JSONObject().put("registered", true).put("deviceId", "old"));
            assertTrue(BandStateRepository.matchesRegisteredDevice(prefs, "old"));
            assertTrue(prefs.edit().putString("deviceId", "current").commit());
            assertFalse(BandStateRepository.matchesRegisteredDevice(prefs, "old"));
            assertFalse(BandStateRepository.matchesRegisteredDevice(prefs, null));
            assertFalse(BandStateRepository.matchesRegisteredDevice(prefs, ""));
            assertTrue(BandStateRepository.matchesRegisteredDevice(prefs, "current"));
            assertTrue(prefs.edit().putBoolean("registered", false).commit());
            assertFalse(BandStateRepository.matchesRegisteredDevice(prefs, "current"));
        } finally {
            Files.deleteIfExists(file.toPath());
        }
    }

    @Test public void verifiedCardRequiresTheAuthenticatedBindingNotJustTheCurrentPair() throws Exception {
        File file = Files.createTempFile("band-handshake-device", ".json").toFile();
        try {
            var old = new BindingStore.Identity("old", "old-did", "AA:00:00:00:00:01", "model-a");
            var current = new BindingStore.Identity("current", "new-did", "AA:00:00:00:00:02", "model-b");
            LocalPrefs prefs = newPrefs(file, new JSONObject().put("registered", true)
                    .put("deviceId", current.deviceId()).put("mac", current.address()).put("modelId", current.model()));
            assertFalse(BandStateRepository.matchesVerifiedBinding(prefs, old, current));
            assertFalse(BandStateRepository.matchesVerifiedBinding(prefs, current, old));
            assertTrue(BandStateRepository.matchesVerifiedBinding(prefs, current, current));
            assertTrue(prefs.edit().putString("modelId", "other").commit());
            assertFalse(BandStateRepository.matchesVerifiedBinding(prefs, current, current));
        } finally {
            Files.deleteIfExists(file.toPath());
        }
    }

    @Test public void socketCloseOnlyUpdatesTheCardOfItsOwnRegisteredDevice() throws Exception {
        File file = Files.createTempFile("band-disconnect-device", ".json").toFile();
        try {
            LocalPrefs prefs = newPrefs(file, new JSONObject().put("registered", true)
                    .put("deviceId", "current").put("connected", true).put("battery", 71)
                    .put("lastSyncAtMs", 100L).put("lastUpdateMs", 110L).put("revision", 1L));
            AtomicInteger notifies = new AtomicInteger();
            assertFalse(BandStateRepository.applySessionClosed(prefs, "old", 200L, notifies::incrementAndGet));
            assertTrue(prefs.getBoolean("connected", false));
            assertEquals(110L, prefs.getLong("lastUpdateMs", 0));
            assertEquals(0, notifies.get());
            assertTrue(BandStateRepository.applySessionClosed(prefs, "current", 220L, notifies::incrementAndGet));
            assertFalse(prefs.getBoolean("connected", true));
            assertEquals(220L, prefs.getLong("lastUpdateMs", 0));
            assertEquals(100L, prefs.getLong("lastSyncAtMs", 0));
            assertEquals(71, prefs.getInt("battery", -1));
            assertFalse(BandStateRepository.applySessionClosed(prefs, "current", 240L, notifies::incrementAndGet));
            assertEquals(1, notifies.get());
        } finally {
            Files.deleteIfExists(file.toPath());
        }
    }

    @Test public void olderDailyReportCannotUndoNewerStepsButFreshCorrectionsStillApply() {
        var zone = java.time.ZoneId.of("Asia/Shanghai");
        long midnight = java.time.Instant.parse("2026-12-14T16:00:00Z").toEpochMilli();
        long recent = midnight + 60_000L;
        assertEquals(-1L, BandStateRepository.dailyStepsWriteTime(450, recent, 300, midnight, true, zone));
        assertEquals(recent, BandStateRepository.dailyStepsWriteTime(450, recent, 480, midnight, true, zone));
        assertEquals(-1L, BandStateRepository.dailyStepsWriteTime(450, recent, 480, midnight - 1, true, zone));
        assertEquals(-1L, BandStateRepository.dailyStepsWriteTime(450, recent, 440, recent + 1, false, zone));
        assertEquals(recent + 1, BandStateRepository.dailyStepsWriteTime(450, recent, 440, recent + 1, true, zone));
        assertEquals(midnight, BandStateRepository.dailyStepsWriteTime(450, midnight - 1, 0, midnight, true, zone));
    }

    @Test public void stepSampleKeepsZeroAndItsTimeButRejectsIncompletePairs() throws Exception {
        File file = Files.createTempFile("band-step-snapshot", ".json").toFile();
        try {
            LocalPrefs prefs = newPrefs(file, new JSONObject().put("stepsToday", 0));
            var missing = new BandStateRepository.StepSample(-1, 0);
            assertEquals(missing, BandStateRepository.readStepSample(null));
            assertEquals(missing, BandStateRepository.readStepSample(prefs));
            assertTrue(prefs.edit().putLong("stepsAtMs", 100).commit());
            assertEquals(new BandStateRepository.StepSample(0, 100), BandStateRepository.readStepSample(prefs));
            assertTrue(prefs.edit().remove("stepsToday").commit());
            assertEquals(missing, BandStateRepository.readStepSample(prefs));
        } finally {
            Files.deleteIfExists(file.toPath());
        }
    }

    private static LocalPrefs newPrefs(File file, JSONObject initial) throws Exception {
        // Seed the persisted state that commit merges with, not just the reader snapshot.
        assertTrue(LocalPrefs.writeJson(file, initial));
        var constructor = LocalPrefs.class.getDeclaredConstructor(File.class, JSONObject.class);
        constructor.setAccessible(true);
        return constructor.newInstance(file, initial);
    }

    private static JSONObject persist(JSONObject initial, BandBatteryState battery) throws Exception {
        File file = Files.createTempFile("band-battery", ".json").toFile();
        try {
            LocalPrefs prefs = newPrefs(file, initial);
            var editor = prefs.edit();
            BandStateRepository.writeBattery(editor, battery);
            assertTrue(editor.commit());
            return LocalPrefs.readStored(file).json;
        } finally {
            Files.deleteIfExists(file.toPath());
        }
    }
}
