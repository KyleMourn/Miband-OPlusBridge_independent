// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.service;

import android.content.Context;
import io.github.miam1ku.mibandoplusbridge.HostIdentity;
import io.github.miam1ku.mibandoplusbridge.data.LocalPrefs;

/** The bridge connects to the band itself. Binding the OPPO host is a compatibility option. */
public final class OppoHealthIntegration {
    private static final String PREFS = "host-integration";
    private static final String KEY = "oppoHealthEnabled";

    private OppoHealthIntegration() {}

    public static boolean available(Context context) {
        return HostIdentity.installed(context, HostIdentity.HEALTH_PACKAGE);
    }

    public static boolean enabled(Context context) {
        if (!available(context)) return false;
        var settings = LocalPrefs.open(context, PREFS);
        var saved = settings.getString(KEY, "");
        return enabled(true, saved, "".equals(saved)
                && LocalPrefs.open(context, "notification-settings").getBoolean("healthApproved", false));
    }

    static boolean enabled(boolean available, String saved, boolean previouslyApproved) {
        if (!available) return false;
        if ("true".equals(saved)) return true;
        return "".equals(saved) && previouslyApproved;
    }

    public static boolean setEnabled(Context context, boolean enabled) {
        boolean saved = LocalPrefs.open(context, PREFS).edit().putString(KEY, Boolean.toString(enabled)).commit();
        if (saved) {
            try {
                context.getContentResolver().notifyChange(
                        io.github.miam1ku.mibandoplusbridge.integration.DeviceCardProvider.URI, null);
            } catch (RuntimeException ignored) { /* The saved preference still controls subsequent reads. */ }
        }
        return saved;
    }
}
