// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.service;

import io.github.miam1ku.mibandoplusbridge.notify.NotifyAdmission;
import io.github.miam1ku.mibandoplusbridge.notify.NotifyCoalescer;
import io.github.miam1ku.mibandoplusbridge.notify.PhoneDnd;
import io.github.miam1ku.mibandoplusbridge.protocol.BandNotificationCommand;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Set;
import org.junit.Test;
import static org.junit.Assert.*;

public final class BandNotificationPackagePolicyTest {
    @Test public void callTransportLogContainsOnlyFrameKindAndResult() {
        var call = BandNotificationCommand.incomingCall("Private caller", Instant.EPOCH, ZoneOffset.UTC);
        assertEquals("CALL_TRANSPORT subtype=0 result=ack", BandLiveService.callTransportEvent(call, true));
        assertEquals("CALL_TRANSPORT subtype=0 result=failed", BandLiveService.callTransportEvent(call, false));
        assertEquals("CALL_TRANSPORT subtype=1 result=ack",
                BandLiveService.callTransportEvent(BandNotificationCommand.endCall(), true));
        assertNull(BandLiveService.callTransportEvent(BandNotificationCommand.dismiss("pkg", "key", 1), true));
        assertNull(BandLiveService.callTransportEvent(BandNotificationCommand.post("pkg", "App", "key", 1,
                "title", "body", Instant.EPOCH, ZoneOffset.UTC), true));
    }

    @Test public void transportLogContainsOnlyOrdinaryPostOutcomeAndPackage() {
        var post = BandNotificationCommand.post("com.example.app", "Private app label", "private-key",
                1, "Private title", "Private body", Instant.EPOCH, ZoneOffset.UTC);
        assertEquals("NOTIFY_TRANSPORT result=ack pkg=com.example.app",
                BandLiveService.ordinaryPostTransportEvent(post, true));
        assertEquals("NOTIFY_TRANSPORT result=failed pkg=com.example.app",
                BandLiveService.ordinaryPostTransportEvent(post, false));
        assertNull(BandLiveService.ordinaryPostTransportEvent(BandNotificationCommand.dismiss("pkg", "key", 1), true));
        assertNull(BandLiveService.ordinaryPostTransportEvent(
                BandNotificationCommand.incomingCall("Private caller", Instant.EPOCH, ZoneOffset.UTC), true));
    }

    @Test public void newlyEnabledDndSuppressesPendingPostButNotDismissOrCall() {
        var post = BandNotificationCommand.post("pkg", "App", "key", 1, "title", "body", Instant.EPOCH, ZoneOffset.UTC);
        var dismiss = BandNotificationCommand.dismiss("pkg", "key", 1);
        var call = BandNotificationCommand.incomingCall("Caller", Instant.EPOCH, ZoneOffset.UTC);
        var coalescer = new NotifyCoalescer();
        assertFalse(BandLiveService.suppressForDnd(post, PhoneDnd.ALL));
        coalescer.offer(post, 1_000L);
        var pending = coalescer.pollNext(1_000L + NotifyCoalescer.COALESCE_MS);
        assertNotNull(pending);
        for (int filter : new int[] {PhoneDnd.PRIORITY, PhoneDnd.ALARMS, PhoneDnd.NONE}) {
            assertTrue(BandLiveService.suppressForDnd(pending.command, filter));
            assertFalse(BandLiveService.suppressForDnd(dismiss, filter));
            assertFalse(BandLiveService.suppressForDnd(call, filter));
        }
    }

    @Test public void finalSendGateFiltersPostsButNotCallAndDismissCommands() {
        var denied = new NotifyAdmission.Packages(false, Set.of("pkg"));
        var all = NotifyAdmission.Packages.legacy(Set.of());
        var post = BandNotificationCommand.post("pkg", "App", "key", 1, "title", "body", Instant.EPOCH, ZoneOffset.UTC);
        var dismiss = BandNotificationCommand.dismiss("pkg", "key", 1);
        var call = BandNotificationCommand.incomingCall("Caller", Instant.EPOCH, ZoneOffset.UTC);
        assertTrue(BandLiveService.blockedOrdinaryPost(post, true, denied));
        assertTrue(BandLiveService.blockedOrdinaryPost(post, false, all));
        assertFalse(BandLiveService.blockedOrdinaryPost(post, true, all));
        assertFalse(BandLiveService.blockedOrdinaryPost(dismiss, false, denied));
        assertFalse(BandLiveService.blockedOrdinaryPost(call, false, denied));
    }
}
