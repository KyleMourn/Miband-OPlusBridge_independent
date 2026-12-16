// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.integration;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.widget.Toast;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/** Opens known manager apps without making any assumptions about the active su provider. */
public final class RootManagers {
    private RootManagers() {}

    record Manager(String name, String packageName) {}
    record Candidate<T>(Manager manager, T launch) {}

    private static final List<Manager> MANAGERS = List.of(
            new Manager("KernelSU", "me.weishu.kernelsu"),
            new Manager("KernelSU Next", "com.rifsxd.ksunext"),
            new Manager("Magisk", "com.topjohnwu.magisk"),
            new Manager("APatch", "me.bmax.apatch"),
            new Manager("SukiSU Ultra", "com.sukisu.ultra"),
            new Manager("SukiSU Nova", "com.sukisu.nova"),
            new Manager("ReSukiSU", "com.resukisu.resukisu"),
            new Manager("BakaSU", "org.bakasu.bakasu"),
            new Manager("KowSU", "com.kowx712.supermanager"),
            new Manager("Kitsune Magisk", "io.github.huskydg.magisk"));

    static <T> List<Candidate<T>> available(Function<String, T> resolveLaunch) {
        List<Candidate<T>> candidates = new ArrayList<>();
        for (Manager manager : MANAGERS) {
            T launch = resolveLaunch.apply(manager.packageName());
            if (launch != null) candidates.add(new Candidate<>(manager, launch));
        }
        return List.copyOf(candidates);
    }

    public static void open(Activity activity) {
        var candidates = available(activity.getPackageManager()::getLaunchIntentForPackage);
        if (candidates.isEmpty()) {
            new MaterialAlertDialogBuilder(activity)
                    .setTitle("请手动打开 Root 管理器")
                    .setMessage("可从桌面打开已安装的 Root 管理器，为「小米手环桥接」授权，再回来点「检查 Root」。隐藏或改包名的管理器也请从桌面打开。")
                    .setPositiveButton("知道了", null)
                    .show();
        } else if (candidates.size() == 1) {
            launch(activity, candidates.get(0).launch());
        } else {
            String[] names = candidates.stream().map(candidate -> candidate.manager().name()).toArray(String[]::new);
            new MaterialAlertDialogBuilder(activity)
                    .setTitle("选择正在使用的 Root 管理器")
                    .setItems(names, (dialog, index) -> launch(activity, candidates.get(index).launch()))
                    .setNegativeButton("取消", null)
                    .show();
        }
    }

    private static void launch(Activity activity, Intent intent) {
        try {
            activity.startActivity(intent);
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            Toast.makeText(activity, "请从桌面手动打开 Root 管理器。", Toast.LENGTH_SHORT).show();
        }
    }
}
