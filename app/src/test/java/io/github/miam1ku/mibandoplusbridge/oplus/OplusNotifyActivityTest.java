// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.oplus;

import static io.github.miam1ku.mibandoplusbridge.oplus.OplusNotifyActivity.NotificationStatus.*;
import static io.github.miam1ku.mibandoplusbridge.oplus.OplusNotifyActivity.notificationStatus;
import static org.junit.Assert.assertEquals;

import org.junit.Test;

public final class OplusNotifyActivityTest {
    @Test public void disabledAndHostRoutesNeverReportLocalReadiness() {
        assertEquals(OFF, notificationStatus(false, true, true, true, true));
        assertEquals(HOST_ACTIVE, notificationStatus(true, true, true, true, true));
        assertEquals(HOST_ACTIVE, notificationStatus(true, true, false, false, false));
    }

    @Test public void localRouteRequiresAccessListenerAndAuthenticatedLink() {
        assertEquals(NEED_ACCESS, notificationStatus(true, false, false, true, true));
        assertEquals(WAIT_LISTENER, notificationStatus(true, false, true, false, true));
        assertEquals(WAIT_BAND, notificationStatus(true, false, true, true, false));
        assertEquals(READY, notificationStatus(true, false, true, true, true));
    }
}
