// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.ui;

import android.content.Context;
import io.github.miam1ku.mibandoplusbridge.service.BandLiveService;
import io.github.miam1ku.mibandoplusbridge.service.OwnershipController;

/** A cached handshake alone is never sufficient to show a live connection. */
public enum BandConnectionStatus {
    SETUP("待添加"), TAKEOVER("待接管"), WAITING("等待连接"), CONNECTED("已连接");

    public final String label;

    BandConnectionStatus(String label) { this.label = label; }

    public static BandConnectionStatus read(Context context, boolean registered, boolean recordedConnected) {
        if (!registered) return SETUP;
        return evaluate(true, new OwnershipController(context).nativeReady(),
                BandLiveService.notificationSessionId() != 0, recordedConnected);
    }

    static BandConnectionStatus evaluate(boolean registered, boolean nativeReady,
            boolean liveSession, boolean recordedConnected) {
        if (!registered) return SETUP;
        if (!nativeReady) return TAKEOVER;
        return liveSession && recordedConnected ? CONNECTED : WAITING;
    }
}
