// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.protocol;

import org.junit.Test;

import java.util.Arrays;
import java.util.HexFormat;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public final class SppNegotiationTest {
    @Test public void historyIdentityCanBeDerivedFromTheOriginalBindingAfterReplacement() throws Exception {
        var original = new org.json.JSONObject().put("did", "original-band")
                .put("address", "AA:00:00:00:00:01").put("model", "model-a");
        var replacement = new org.json.JSONObject().put("address", "AA:00:00:00:00:02")
                .put("model", "model-b");
        var expected = io.github.miam1ku.mibandoplusbridge.data.BindingStore.identityOf(original);
        var next = io.github.miam1ku.mibandoplusbridge.data.BindingStore.identityOf(replacement);
        assertFalse(expected.deviceId().equals(next.deviceId()));
        assertEquals("original-band", expected.did());
        assertEquals("", next.did());
        assertEquals("AA:00:00:00:00:02", next.address());
        assertEquals(expected, io.github.miam1ku.mibandoplusbridge.data.BindingStore.identityOf(original));
    }

    @Test public void registeredLiveConnectionMayReconnectAfterRelockButNotBeforeFirstUnlock() {
        assertTrue(SppDiagnosticClient.mayReadBinding(true, true, true));
        assertFalse(SppDiagnosticClient.mayReadBinding(false, true, true));
        assertFalse(SppDiagnosticClient.mayReadBinding(false, false, true));
    }

    @Test public void manualDiagnosticStillRequiresUnlockedScreenAndCredentialStorage() {
        assertTrue(SppDiagnosticClient.mayReadBinding(true, false, false));
        assertFalse(SppDiagnosticClient.mayReadBinding(true, true, false));
        assertFalse(SppDiagnosticClient.mayReadBinding(false, false, false));
    }

    // The first two official reconnect frames contain only envelope fields and protocol version.
    private static final byte[] REQUEST = HexFormat.of().parseHex("badcfe00c00300000300ef");
    private static final byte[] RESPONSE = HexFormat.of().parseHex("badcfe0000060001020003020fef");

    @Test public void capturedStartupRequestAndResponseHaveIndependentSerials() {
        assertArrayEquals(REQUEST, SppNegotiation.versionRequest(3));
        SppNegotiation.VersionResponse response = SppNegotiation.decodeVersionResponse(RESPONSE);
        assertEquals(2, response.opcodeSerial());
        assertEquals("3.2.15", response.versionName());
        assertEquals(197135, response.apiVersion());
    }

    @Test public void startupEnvelopeMustBeCompleteAndTerminated() {
        for (int size = 0; size < RESPONSE.length; size++) {
            byte[] truncated = Arrays.copyOf(RESPONSE, size);
            assertThrows(IllegalArgumentException.class, () -> SppNegotiation.decodeVersionResponse(truncated));
        }
        byte[] damaged = RESPONSE.clone();
        damaged[damaged.length - 1] ^= 1;
        assertThrows(IllegalArgumentException.class, () -> SppNegotiation.decodeVersionResponse(damaged));
    }
}
