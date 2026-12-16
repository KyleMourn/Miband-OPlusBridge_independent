// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.notify;

/**
 * The band's own 同步手机勿扰 switch, tracked for one link.
 *
 * <p>Enabling it is what subtype 15 with enabled 1 does, so the phone must know where the band
 * stands before it pushes the phone rule: the user turns the switch off on the band and the next
 * link used to turn it back on. Only a report on the current link enables mirroring. A timeout
 * does not change the last reported value and is not permission to write.</p>
 */
public final class BandDndSync {
    /** What the service may do with the phone's DND right now. */
    public enum Next { ASK, MIRROR, HOLD }

    private boolean on = true;
    private boolean asked;
    private boolean waiting;
    private boolean confirmed;

    /** Stored switch value from the previous link. Old installs have none, which reads as on. */
    public synchronized void seed(boolean enabled) {
        on = enabled;
    }

    public synchronized boolean on() {
        return on;
    }

    /** A new link starts without an answer and asks again. */
    public synchronized void newLink() {
        asked = false;
        waiting = false;
        confirmed = false;
    }

    /** True while the link still has to hear from the band before it mirrors anything. */
    public synchronized boolean waiting() {
        return waiting;
    }

    public synchronized boolean canMirror() {
        return confirmed && on;
    }

    /** One phone-side DND opportunity: the first one in a link asks instead of pushing. */
    public synchronized Next before() {
        if (!asked) {
            asked = true;
            if (!confirmed) {
                waiting = true;
                return Next.ASK;
            }
        }
        return canMirror() ? Next.MIRROR : Next.HOLD;
    }

    /**
     * The band reported its switch, or {@code null} when the ask went unanswered.
     *
     * @return true when the mirror should run now
     */
    public synchronized boolean answered(Boolean enabled) {
        waiting = false;
        if (enabled == null) return false;
        boolean shouldMirror = enabled && !canMirror();
        on = enabled;
        confirmed = true;
        return shouldMirror;
    }
}
