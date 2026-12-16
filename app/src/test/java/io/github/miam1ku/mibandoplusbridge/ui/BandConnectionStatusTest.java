// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.ui;

import org.junit.Test;
import static io.github.miam1ku.mibandoplusbridge.ui.BandConnectionStatus.*;
import static org.junit.Assert.assertEquals;

public class BandConnectionStatusTest {
    @Test public void storedHandshakeCannotStandInForLiveSession() {
        assertEquals(WAITING, evaluate(true, true, false, true));
        assertEquals(WAITING, evaluate(true, true, true, false));
        assertEquals(CONNECTED, evaluate(true, true, true, true));
    }
    @Test public void ownershipAndRegistrationTakePrecedenceOverCachedState() {
        assertEquals(TAKEOVER, evaluate(true, false, true, true));
        assertEquals(SETUP, evaluate(false, true, true, true));
    }
}
