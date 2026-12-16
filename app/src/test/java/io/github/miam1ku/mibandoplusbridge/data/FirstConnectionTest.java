// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.data;

import static org.junit.Assert.*;

import org.junit.Test;

public final class FirstConnectionTest {
    private static final String MAC = "12:34:56:78:9a:bc";
    private static final String MODEL = "miwear.watch.o66tc";
    private static final String KEY = "000102030405060708090a0b0c0d0e0f";

    @Test public void buildsOnlyFromSuppliedCredentials() throws Exception {
        var binding = FirstConnection.candidate(" " + MAC + " ", MODEL, "cn", "AAECAwQFBgcICQoLDA0ODw==");
        assertEquals("12:34:56:78:9A:BC", binding.getString("address"));
        assertEquals("CN", binding.getString("region"));
        assertEquals(KEY, binding.getString("token"));
        assertFalse(binding.has("userId"));
        assertFalse(binding.has("did"));
        assertNull(BindingShape.reject(binding));
    }

    @Test public void knownVariantsUseSameProfileForProbeAndRegistration() throws Exception {
        for (String model : FirstConnection.MODELS) {
            var binding = FirstConnection.candidate(MAC, model, "CN", KEY.toUpperCase(java.util.Locale.ROOT));
            var profile = TransportObservation.liveProfileForBinding(null, binding);
            assertEquals(profile.toString(), FirstConnection.profile(model).toString());
            assertEquals(profile.getString("transport"), binding.getString("observedTransport"));
            assertEquals("WearAuthV2", binding.getString("authenticationBranch"));
            assertTrue(TransportObservation.supportsLive(profile, model));
            assertEquals("", TransportObservation.missingForLive(binding, profile));
        }
    }

    @Test public void refusesInvalidInput() {
        reject("BINDING_ADDRESS", "bad address", MODEL, "CN", KEY);
        reject("BINDING_ADDRESS", "FF:FF:FF:FF:FF:FF", MODEL, "CN", KEY);
        reject("BINDING_ADDRESS", "00:00:00:00:00:00", MODEL, "CN", KEY);
        reject("FIRST_MODEL_UNSUPPORTED", MAC, "miwear.watch.o66fake", "CN", KEY);
        reject("FIRST_MODEL_UNSUPPORTED", MAC, "mijia.watch.n62s", "CN", KEY);
        reject("FIRST_MODEL_UNSUPPORTED", MAC, "oppo.watch.4", "CN", KEY);
        reject("BINDING_REGION", MAC, MODEL, "CHN", KEY);
        reject("TOKEN_ENCODING_UNSUPPORTED", MAC, MODEL, "CN", "not-a-key");
    }

    @Test public void refusesKnownModelMismatchButAcceptsHardwareName() {
        FirstConnection.checkReportedModel(MODEL, "M2457B1");
        FirstConnection.checkReportedModel(MODEL, MODEL);
        FirstConnection.checkReportedModel("miwear.watch.n66", "MIWEAR.WATCH.N66CN");
        FirstConnection.checkReportedModel("miwear.watch.n66cn", "miwear.watch.n66");
        assertEquals("FIRST_MODEL_MISMATCH", assertThrows(IllegalArgumentException.class,
                () -> FirstConnection.checkReportedModel(MODEL, "miwear.watch.o66")).getMessage());
    }

    @Test public void neverAdoptsOverBindingOrRetainedHistory() {
        assertTrue(FirstConnection.vacant(false, false));
        assertFalse(FirstConnection.vacant(true, false));
        assertFalse(FirstConnection.vacant(false, true));
        assertFalse(FirstConnection.vacant(true, true));
    }

    @Test public void bluetoothTypeSeparatesLeAndClassicOptions() {
        var le = FirstConnection.modelsForTransport(false, true);
        var classic = FirstConnection.modelsForTransport(true, false);
        assertTrue(le.contains("miwear.watch.m66"));
        assertFalse(classic.contains("miwear.watch.m66"));
        assertFalse(le.contains("miwear.watch.o66tc"));
        assertTrue(classic.contains("miwear.watch.o66tc"));
        assertTrue(classic.contains("lchz.watch.n65"));
        assertEquals(FirstConnection.MODELS, FirstConnection.modelsForTransport(true, true));
    }

    private static void reject(String code, String address, String model, String region, String key) {
        assertEquals(code, assertThrows(IllegalArgumentException.class,
                () -> FirstConnection.candidate(address, model, region, key)).getMessage());
    }
}
