// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge;

import android.app.Application;
import android.content.Context;
import io.github.miam1ku.mibandoplusbridge.data.HealthRecordStore;
import io.github.miam1ku.mibandoplusbridge.data.LegacyPrefsMigration;
import io.github.miam1ku.mibandoplusbridge.data.SessionLog;

public final class BridgeApplication extends Application {
    private static final java.util.concurrent.atomic.AtomicBoolean unlockedInitialized =
            new java.util.concurrent.atomic.AtomicBoolean();
    @Override protected void attachBaseContext(Context base) {
        super.attachBaseContext(base);
        // Content providers open preferences before Application.onCreate runs.
        if (io.github.miam1ku.mibandoplusbridge.service.BridgePhoneAlarm.userUnlocked(base)) {
            LegacyPrefsMigration.run(base);
        }
    }

    @Override public void onCreate() {
        super.onCreate();
        initializeUnlocked(this);
    }

    public static void initializeUnlocked(Context context) {
        if (!io.github.miam1ku.mibandoplusbridge.service.BridgePhoneAlarm.userUnlocked(context)
                || !unlockedInitialized.compareAndSet(false, true)) return;
        LegacyPrefsMigration.run(context);
        io.github.miam1ku.mibandoplusbridge.integration.PhoneAlarmProvider.exposeToClock(context);
        adoptLocalAccount(context);
        io.github.miam1ku.mibandoplusbridge.service.BridgePhoneAlarm.restore(context);
    }

    /**
     * OHealth only confirms an account once the host app is signed in. Without that the outbox
     * refuses every measurement, so a signed-out host would show nothing at all. When no account
     * has been adopted yet we confirm a local-only one; a real OHealth account adopted later
     * re-points the stored rows in {@link HealthRecordStore#confirmAccountHash(String)}.
     */
    private static void adoptLocalAccount(Context context) {
        try (HealthRecordStore store = new HealthRecordStore(context)) {
            if (!"ACCOUNT_UNCONFIRMED".equals(store.accountState())) return;
            store.confirmAccountHash(HealthRecordStore.hashAccount("miband-bridge-local-guest"));
            SessionLog.line(context, "HEALTH_LOCAL_ACCOUNT adopted=local-guest");
        } catch (RuntimeException failure) {
            SessionLog.line(context, "HEALTH_LOCAL_ACCOUNT failed=" + failure.getClass().getSimpleName());
        }
    }
}
