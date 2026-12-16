// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.oplus;

import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Bundle;
import android.widget.LinearLayout;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import com.google.android.material.materialswitch.MaterialSwitch;
import io.github.miam1ku.mibandoplusbridge.notify.AppLabels;
import io.github.miam1ku.mibandoplusbridge.notify.BandNotificationListener;
import io.github.miam1ku.mibandoplusbridge.notify.NotifyAdmission;
import io.github.miam1ku.mibandoplusbridge.ui.BridgeScreen;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Per-application notification admission. Unseen applications keep the configured default. */
public final class OplusAppsActivity extends AppCompatActivity {

    private BridgeScreen screen;
    private SharedPreferences settings;
    private LinearLayout list;
    private LinearLayout allList;
    private boolean allExpanded;
    private android.widget.TextView listMode;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        settings = getSharedPreferences(BandNotificationListener.SETTINGS, MODE_PRIVATE);
        screen = BridgeScreen.attach(this, "应用通知名单", true);
        screen.heading("已出现的应用");
        LinearLayout card = screen.card();
        list = screen.card();
        listMode = screen.bodyText(card, "");
        listMode.setText(policy().allowOnly() ? "仅转发已开启的应用。" : "默认允许，关闭的应用除外。");
        screen.caption(card, "应用发出通知后会加入名单。开关开启表示允许转发该应用的通知。");
        screen.outlined(card, "显示或隐藏更多应用", this::toggleAll);
        allList = screen.card();
        allList.setVisibility(android.view.View.GONE);
        rebuild();
    }

    private void toggleAll() {
        allExpanded = !allExpanded;
        if (allExpanded && allList.getChildCount() == 0) fillAllApps();
        allList.setVisibility(allExpanded ? android.view.View.VISIBLE : android.view.View.GONE);
    }

    private NotifyAdmission.Packages policy() {
        return NotifyAdmission.Packages.read(settings);
    }

    private void rebuild() {
        list.removeAllViews();
        List<String> observed = new ArrayList<>(settings.getStringSet("observedPackages", Set.of()));
        observed.sort((a, b) -> label(a).compareToIgnoreCase(label(b)));
        if (observed.isEmpty()) {
            screen.bodyText(list, "等待应用发出通知，也可展开更多应用。");
        } else {
            for (String pkg : observed) addRow(list, pkg);
        }
    }

    private Set<String> allAppPackages() {
        Set<String> names = new LinkedHashSet<>();
        try {
            PackageManager manager = getPackageManager();
            Intent launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> resolved = manager.queryIntentActivities(launcher, 0);
            for (ResolveInfo info : resolved) {
                if (info.activityInfo != null) names.add(info.activityInfo.packageName);
            }
        } catch (RuntimeException ignored) {
            // Fall back to the observed packages only.
        }
        names.addAll(settings.getStringSet("observedPackages", Set.of()));
        names.remove(getPackageName());
        return names;
    }

    private void fillAllApps() {
        screen.bodyText(allList, "按应用名排列，关闭开关即可屏蔽它的通知。");
        Set<String> names = allAppPackages();
        List<String> sorted = new ArrayList<>(names);
        sorted.sort((a, b) -> label(a).compareToIgnoreCase(label(b)));
        for (String pkg : sorted) {
            if (observedContains(pkg)) continue;
            addRow(allList, pkg);
        }
    }

    private boolean observedContains(String pkg) {
        return settings.getStringSet("observedPackages", Set.of()).contains(pkg);
    }

    private void addRow(LinearLayout parent, String pkg) {
        String name = label(pkg);
        MaterialSwitch row = screen.switchRow(parent, name.isBlank() ? pkg : name, pkg);
        row.setChecked(policy().allows(pkg));
        row.setOnCheckedChangeListener((view, checked) -> {
            var current = policy();
            if (current.with(pkg, checked).save(settings)) return;
            listMode.setText("请检查可用存储空间，再试一次。");
        });
    }

    private String label(String pkg) {
        String value = AppLabels.label(this, pkg);
        return value.isBlank() ? pkg : value;
    }
}
