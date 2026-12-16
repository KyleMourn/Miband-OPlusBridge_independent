// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.notify;

import java.time.Instant;
import java.time.ZoneId;
import java.util.Set;
import org.junit.Test;
import static org.junit.Assert.*;

public final class NotifyAdmissionTest {
    @Test public void emptySelectionAllowsEveryPackageAndASavedSelectionDoesNot() {
        assertTrue(NotifyAdmission.packageAllowed(Set.of(), "com.tencent.mm"));
        assertFalse(NotifyAdmission.packageAllowed(Set.of("com.tencent.mm"), "com.android.mms"));
        assertTrue(NotifyAdmission.packageAllowed(Set.of("com.tencent.mm"), "com.tencent.mm"));
        assertFalse(NotifyAdmission.packageAllowed(Set.of(), " "));
    }

    @Test public void screenOnPushBlocksOnlyAnUnlockedLitScreen() {
        assertFalse(NotifyAdmission.screenBlocks(true, true, false));
        assertTrue(NotifyAdmission.screenBlocks(false, true, false));
        assertFalse(NotifyAdmission.screenBlocks(false, true, true));
        assertFalse(NotifyAdmission.screenBlocks(false, false, false));
    }

    @Test public void blockingOneAppLeavesAnUnseenAppAtTheDefault() {
        var def = NotifyAdmission.Packages.legacy(Set.of());
        var exceptOne = def.with("pkg", false);
        assertFalse(exceptOne.allows("pkg"));
        assertTrue(exceptOne.allows("newly.installed"));
        assertEquals(def, exceptOne.with("pkg", true));
    }

    @Test public void closingTheLastLegacyAllowedAppDoesNotAllowAllOrReplayPending() {
        var legacy = NotifyAdmission.Packages.legacy(Set.of("pkg"));
        var none = legacy.with("pkg", false);
        assertTrue(none.allowOnly());
        assertTrue(none.entries().isEmpty());
        assertFalse(none.allows("pkg"));
        assertFalse(none.allows("other"));
        assertEquals(legacy, none.with("pkg", true));
        var hold = new NotifyHold();
        hold.put(event("queued"));
        hold.retain(none);
        assertTrue(hold.drain().isEmpty());
    }

    @Test public void holdSurvivesUntilTheSessionAndDoesNotReplayAfterDrain() {
        NotifyHold hold = new NotifyHold();
        NotificationRelay.Event first = event("old");
        hold.put(first);
        hold.put(event("new"));
        assertTrue(hold.matches("old", 0));
        assertEquals("new", hold.drain().get(1).key());
        assertFalse(hold.matches("old", 0));
        hold.put(event("gone"));
        hold.remove("gone");
        assertTrue(hold.drain().isEmpty());
    }

    @Test public void holdDropsTheOldestWhenFull() {
        NotifyHold hold = new NotifyHold();
        for (int i = 0; i < NotifyHold.CAPACITY + 1; i++) hold.put(event("k" + i));
        assertFalse(hold.matches("k0", 0));
        assertTrue(hold.matches("k" + NotifyHold.CAPACITY, 0));
    }

    @Test public void replayRequiresSameActivePostNotJustSameKey() {
        var hold = new NotifyHold();
        var current = event("current");
        hold.put(current);
        hold.put(event("replaced"));
        hold.put(event("removed"));
        assertFalse(hold.matches("replaced", 1));
        assertEquals(java.util.List.of(current), hold.drainActive(java.util.Map.of("current", 0L, "replaced", 1L)));
        assertTrue(hold.drain().isEmpty());
    }

    private static NotificationRelay.Event event(String key) {
        return new NotificationRelay.Event("pkg", "App", key, "Title", "body",
                null, null, Instant.EPOCH.toEpochMilli(), 1, false, false, false, 3);
    }

    @Test public void samePostTwiceIsOneDeliveryAndAnEditIsAnother() {
        NotifyDedupe dedupe = new NotifyDedupe();
        var first = io.github.miam1ku.mibandoplusbridge.protocol.BandNotificationCommand.post(
                "com.tencent.mm", "微信", "key", 1, "标题", "正文", Instant.EPOCH, ZoneId.of("UTC"));
        var edit = io.github.miam1ku.mibandoplusbridge.protocol.BandNotificationCommand.post(
                "com.tencent.mm", "微信", "key", 1, "标题", "新正文", Instant.EPOCH, ZoneId.of("UTC"));
        assertTrue(dedupe.first(NotifyDedupe.identity(first), 0));
        assertFalse(dedupe.first(NotifyDedupe.identity(first), 500));
        assertTrue(dedupe.first(NotifyDedupe.identity(edit), 500));
        assertTrue(dedupe.first(NotifyDedupe.identity(first), NotifyDedupe.WINDOW_MS + 1));
    }
}
