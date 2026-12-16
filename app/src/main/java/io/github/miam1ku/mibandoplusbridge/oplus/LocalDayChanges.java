// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.oplus;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import androidx.core.content.ContextCompat;

/** Recompute calendar labels while a page is visible, without starting a sync. */
final class LocalDayChanges extends BroadcastReceiver {
    private final Runnable refresh;

    LocalDayChanges(Runnable refresh) { this.refresh = refresh; }

    void register(Context context) {
        var filter = new IntentFilter();
        filter.addAction(Intent.ACTION_DATE_CHANGED);
        filter.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        filter.addAction(Intent.ACTION_TIME_CHANGED);
        ContextCompat.registerReceiver(context, this, filter, ContextCompat.RECEIVER_NOT_EXPORTED);
    }

    @Override public void onReceive(Context context, Intent intent) {
        if (intent != null && affectsCalendar(intent.getAction())) refresh.run();
    }

    static boolean affectsCalendar(String action) {
        return Intent.ACTION_DATE_CHANGED.equals(action) || Intent.ACTION_TIMEZONE_CHANGED.equals(action)
                || Intent.ACTION_TIME_CHANGED.equals(action);
    }
}
