// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.notify;

import android.media.session.PlaybackState;
import org.junit.Test;
import static org.junit.Assert.*;

public final class PhoneMusicTest {
    @Test public void delayedMediaActionsRequireTheirOriginalAuthenticatedSession() {
        assertTrue(NativeMusic.sameBandSession(42, 42));
        assertFalse(NativeMusic.sameBandSession(42, 43));
        assertFalse(NativeMusic.sameBandSession(42, 0));
        assertFalse(NativeMusic.sameBandSession(0, 0));
    }

    @Test public void samePlayerTrackChangeAndNewBandSessionNeedFreshMetadata() {
        var first = new PhoneMusic.Snapshot(1, "player", 1, 50, "Track A", "Artist", 200);
        assertFalse(PhoneMusic.shouldPublish(first,
                new PhoneMusic.Snapshot(1, "player", 1, 50, "Track A", "Artist", 200), false));
        assertTrue(PhoneMusic.shouldPublish(first,
                new PhoneMusic.Snapshot(1, "player", 1, 50, "Track B", "Artist", 200), false));
        assertTrue(PhoneMusic.shouldPublish(first,
                new PhoneMusic.Snapshot(2, "player", 1, 50, "Track A", "Artist", 200), false));
        assertTrue(PhoneMusic.shouldPublish(first, first, true));
    }

    @Test public void stalePlayerCallbacksAreRejectedAfterSwitchAndDetach() {
        Object oldRegistration = new Object();
        Object newRegistration = new Object();
        assertTrue(PhoneMusic.currentCallback(oldRegistration, oldRegistration));
        assertFalse(PhoneMusic.currentCallback(newRegistration, oldRegistration));
        assertTrue(PhoneMusic.currentCallback(newRegistration, newRegistration));
        assertFalse(PhoneMusic.currentCallback(null, newRegistration));
        assertFalse(PhoneMusic.currentCallback(null, null));
    }

    @Test public void playingPausedAndIdleUseTheBandCodes() {
        assertEquals(1, PhoneMusic.bandState(PlaybackState.STATE_PLAYING));
        assertEquals(2, PhoneMusic.bandState(PlaybackState.STATE_PAUSED));
        assertEquals(2, PhoneMusic.bandState(PlaybackState.STATE_BUFFERING));
        assertEquals(0, PhoneMusic.bandState(PlaybackState.STATE_STOPPED));
        assertEquals(0, PhoneMusic.bandState(PlaybackState.STATE_NONE));
    }
}
