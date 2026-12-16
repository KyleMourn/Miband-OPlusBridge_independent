// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.hook;

import io.github.miam1ku.mibandoplusbridge.hook.xposed.HookRuntime;
import android.content.Context;
import android.os.Bundle;
import io.github.miam1ku.mibandoplusbridge.hook.xposed.XC_MethodHook;
import io.github.miam1ku.mibandoplusbridge.hook.xposed.XposedHelpers;
import io.github.miam1ku.mibandoplusbridge.integration.HostNotifyProvider;

/** The OPPO Health device-page find row routes to this band. */
public final class OHealthFindPhoneHook {
    private static final String FIND_ROW =
            "com.heytap.health.device.tab.itemview.wearable.MenuFindDeviceItem";
    private static final String FIND_ROW_6117 =
            "com.heytap.health.device.tab.itemview.wearable.f0";
    private static boolean findingWatch;

    private OHealthFindPhoneHook() {}

    public static void install(Context context, ClassLoader loader) {
        if (!"com.heytap.health".equals(android.app.Application.getProcessName())) return;
        Context app = context.getApplicationContext() == null ? context : context.getApplicationContext();
        XC_MethodHook click = new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (!ourBand(param.thisObject)) return;
                param.setResult(null);
                findingWatch = !findingWatch;
                Bundle extras = new Bundle();
                extras.putBoolean("start", findingWatch);
                try {
                    Bundle result = app.getContentResolver().call(
                            HostNotifyProvider.URI, "findWatch", null, extras);
                    if (result == null || !"QUEUED".equals(result.getString("status"))) {
                        findingWatch = !findingWatch;
                        HookRuntime.log("FIND_WATCH native unavailable");
                        return;
                    }
                    HookRuntime.log(findingWatch ? "FIND_WATCH start" : "FIND_WATCH stop");
                } catch (RuntimeException failure) {
                    findingWatch = !findingWatch;
                    HookRuntime.log("FIND_WATCH native unavailable");
                }
            }
        };
        try {
            XposedHelpers.findAndHookMethod(FIND_ROW, loader, "itemClick", click);
        } catch (Throwable renamed) {
            try {
                XposedHelpers.findAndHookMethod(FIND_ROW_6117, loader, "J", click);
            } catch (Throwable failure) {
                HookRuntime.log("FIND_WATCH native unavailable");
            }
        }
    }

    private static boolean ourBand(Object item) {
        Bundle band = OHealthDeviceHook.registeredSnapshot();
        if (item == null || band == null || !band.getBoolean("registered", false)) return false;
        String expected = band.getString("mac", "");
        if (expected.isBlank()) return false;
        try {
            Object info;
            try {
                info = XposedHelpers.callMethod(item, "getCurrSelectWearableDevice");
            } catch (Throwable renamed) {
                Object controller = XposedHelpers.getObjectField(item, "i");
                info = XposedHelpers.callMethod(controller, "k");
            }
            if (info == null) return false;
            Object mac = XposedHelpers.callMethod(info, "getMac");
            return mac != null && expected.equalsIgnoreCase(String.valueOf(mac));
        } catch (Throwable ignored) {
            return false;
        }
    }
}
