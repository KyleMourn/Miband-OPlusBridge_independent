// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge;

import org.junit.Test;
import static org.junit.Assert.*;

public final class LabActivityTest {
    @Test public void notificationTestUsesVisibleStampAndStableDismissIdentity() {
        var time = java.time.Instant.parse("2026-12-14T13:21:08.123Z");
        var zone = java.time.ZoneOffset.UTC;
        var first = LabActivity.testNotification("example.bridge", time, zone);
        var second = LabActivity.testNotification("example.bridge", time.plusMillis(1), zone);
        var notification = first.getNotification().getNotification2().getNotification3();
        var next = second.getNotification().getNotification2().getNotification3();
        var dismiss = LabActivity.dismissTestNotification("example.bridge").getNotification()
                .getNotificationDismiss().getNotificationId(0);
        assertEquals("测试通知 132108-123", notification.getTitle());
        assertNotEquals(notification.getTitle(), next.getTitle());
        assertEquals(notification.getKey(), next.getKey());
        assertEquals(notification.getId(), dismiss.getId());
        assertEquals(notification.getPackage(), dismiss.getPackage());
        assertEquals(notification.getKey(), dismiss.getKey());
        var hidden = io.github.miam1ku.mibandoplusbridge.protocol.BandNotificationCommand.hideContent(first)
                .getNotification().getNotification2().getNotification3();
        assertEquals("新消息", hidden.getTitle());
        assertFalse(hidden.hasBody());
    }

    @Test public void syncRequestDoesNotClaimCompletionAndExplainsBlockedOwnership() {
        assertTrue(LabActivity.manualSyncMessage("ACCEPTED").startsWith("已请求"));
        assertTrue(LabActivity.manualSyncMessage("NATIVE_OWNERSHIP_REQUIRED").contains("确认接管"));
        assertTrue(LabActivity.manualSyncMessage("DEVICE_NOT_REGISTERED").contains("添加已绑定"));
        assertTrue(LabActivity.manualSyncMessage("SERVICE_STOPPING").contains("正在停止"));
    }
}
