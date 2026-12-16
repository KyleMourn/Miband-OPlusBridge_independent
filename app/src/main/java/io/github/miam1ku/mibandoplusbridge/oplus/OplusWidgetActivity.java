// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.oplus;

import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.button.MaterialButton;
import io.github.miam1ku.mibandoplusbridge.protocol.BandSystemSettingsCommand;
import io.github.miam1ku.mibandoplusbridge.protocol.BandWidgetLayout;
import io.github.miam1ku.mibandoplusbridge.service.BandLiveService;
import io.github.miam1ku.mibandoplusbridge.ui.BridgeScreen;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto;

/** V3 reorder with semantic readback; the legacy layout and catalog remain read-only. */
public final class OplusWidgetActivity extends AppCompatActivity {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private BridgeScreen screen;
    private TextView status;
    private MaterialButton refreshButton;
    private LinearLayout rows, catalogCard;
    private int generation;
    private long v3Session;
    private XiaomiProto.WidgetV3Layout v3Layout;
    private List<Integer> v3Original;
    private List<Integer> v3LastApplied;
    private List<Integer> v3Pending;
    private LinearLayout v3Rows;
    private MaterialButton v3Restore;
    private TextView v3Status;
    private boolean v3Busy;

    @Override protected void onCreate(@Nullable Bundle state) {
        super.onCreate(state);
        screen = BridgeScreen.attach(this, "小组件", true);
        screen.heading("手环小组件");
        var card = screen.card();
        status = screen.bodyText(card, "正在读取手环…");
        refreshButton = screen.outlined(card, "重新读取", this::refresh);
        v3Status = screen.bodyText(card, "正在读取 V3 布局…");
        v3Rows = new LinearLayout(this);
        v3Rows.setOrientation(LinearLayout.VERTICAL);
        card.addView(v3Rows);
        v3Restore = screen.outlined(card, "恢复本次原布局", () -> writeV3(v3Original, true));
        v3Restore.setVisibility(android.view.View.GONE);
        rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        card.addView(rows);
        screen.caption(card, "V3 支持调整顺序。增删请在手环上操作；旧版布局仅供查看。");
        TextView diagnostic = screen.caption(card, "可检查另一种 V3 读取方式。诊断只读。");
        screen.outlined(card, "检查 V3 兼容读取", () -> {
            if (v3Busy) return;
            int token = generation;
            long session = BandLiveService.notificationSessionId();
            if (session == 0) { diagnostic.setText("连接手环后可检查。"); return; }
            diagnostic.setText("正在检查 V3 读取…");
            BandLiveService.requestWidgetV3(session, BandSystemSettingsCommand.widgetV3BareLayoutQuery())
                    .whenComplete((reply, error) -> runOnUiThread(() -> {
                        if (generation != token || isFinishing() || isDestroyed()
                                || session != BandLiveService.notificationSessionId()) return;
                        if (error != null || !reply.getSystem().hasWidgetV3Layout()) {
                            diagnostic.setText("本次读取结果待确认。");
                        } else {
                            var layout = reply.getSystem().getWidgetV3Layout();
                            diagnostic.setText("此方式读回 " + layout.getItemCount() + " 项。当前布局保持原样。");
                        }
                    }));
        });
        catalogCard = screen.card();
        catalogCard.setVisibility(android.view.View.GONE);
    }

    @Override protected void onStart() {
        super.onStart();
        refresh();
    }

    @Override protected void onStop() {
        generation++;
        v3Busy = false;
        handler.removeCallbacksAndMessages(null);
        super.onStop();
    }

    private void refresh() {
        if (v3Busy) return;
        int token = ++generation;
        long session = BandLiveService.notificationSessionId();
        if (session != v3Session) { v3Original = null; v3LastApplied = null; v3Pending = null; }
        v3Session = session;
        v3Layout = null;
        renderV3();
        rows.removeAllViews();
        catalogCard.removeAllViews();
        catalogCard.setVisibility(android.view.View.GONE);
        if (session == 0) {
            v3Status.setText("连接后可读取 V3 布局。");
            finish("请连接手环后重新读取。");
            return;
        }
        v3Status.setText("正在读取 V3 布局…");
        readV3(session).whenComplete((layoutV3, error) -> runOnUiThread(() -> {
            if (!currentV3(token, session)) return;
            if (error == null) {
                v3Layout = layoutV3;
                var actual = ids(layoutV3);
                if (v3Pending != null) {
                    if (v3Pending.equals(actual)) v3LastApplied = v3Pending;
                    else { v3Original = actual; v3LastApplied = null; }
                    v3Pending = null;
                }
                if (v3Original == null || (v3LastApplied != null && !v3LastApplied.equals(actual))) {
                    v3Original = actual;
                    v3LastApplied = null;
                }
            }
            v3Status.setText(error == null ? "V3 布局 · 点一项管理" : "当前显示旧版布局，供查看。");
            renderV3();
        }));
        var previousLayout = BandLiveService.widgetLayout(session);
        var previousCatalog = BandLiveService.widgetCatalog(session);
        refreshButton.setEnabled(false);
        status.setText("正在读取手环布局和可用目录…");
        BandLiveService.sendWidgetCommand(session, BandSystemSettingsCommand.widgetScreensQuery());
        BandLiveService.sendWidgetCommand(session, BandSystemSettingsCommand.widgetPartsQuery());
        poll(token, session, previousLayout, previousCatalog, SystemClock.elapsedRealtime() + 6500);
    }

    private void poll(int token, long session, BandLiveService.WidgetLayout previousLayout,
            BandLiveService.WidgetCatalog previousCatalog, long deadline) {
        if (token != generation) return;
        if (session != BandLiveService.notificationSessionId()) {
            finish("连接已变化，请重新读取小组件。");
            return;
        }
        var layout = BandLiveService.widgetLayout(session);
        var catalog = BandLiveService.widgetCatalog(session);
        boolean layoutFresh = layout != null && layout != previousLayout;
        boolean catalogFresh = catalog != null && catalog != previousCatalog;
        if (!(layoutFresh && catalogFresh) && SystemClock.elapsedRealtime() < deadline) {
            handler.postDelayed(() -> poll(token, session, previousLayout, previousCatalog, deadline), 200);
            return;
        }
        if (layoutFresh) {
            rows.setVisibility(v3Layout == null ? android.view.View.VISIBLE : android.view.View.GONE);
            int i = 1;
            for (var item : layout.value().getWidgetScreenList()) {
                var titles = new ArrayList<String>();
                for (var part : item.getWidgetPartList()) titles.add(title(part));
                screen.bodyText(rows, (i++) + " · " + (titles.isEmpty() ? "空屏" : String.join(" + ", titles)));
            }
        }
        if (catalogFresh) {
            catalogCard.setVisibility(android.view.View.VISIBLE);
            var catalogRows = screen.expander(catalogCard, "可用小组件 · " + catalog.value().getWidgetPartCount() + " 项", null);
            for (var part : catalog.value().getWidgetPartList()) screen.bodyText(catalogRows, title(part));
        }
        if (layoutFresh && catalogFresh) {
            finish("已读取 " + layout.value().getWidgetScreenCount() + " 屏，目录 "
                    + catalog.value().getWidgetPartCount() + " 项。");
        } else if (layoutFresh) {
            finish("已读取 " + layout.value().getWidgetScreenCount() + " 屏；可重新读取目录。");
        } else if (catalogFresh) {
            finish("目录读取成功；可重新读取当前布局。");
        } else {
            finish("读取超时，请重新读取。");
        }
    }

    private void finish(String message) {
        status.setText(message);
        refreshButton.setEnabled(!v3Busy);
    }

    private static java.util.concurrent.CompletionStage<XiaomiProto.WidgetV3Layout> readV3(long session) {
        return BandLiveService.readWidgetV3Layout(session);
    }

    private boolean currentV3(int token, long session) {
        if (generation != token) return false;
        if (session == BandLiveService.notificationSessionId()) return true;
        v3Busy = false;
        v3Layout = null;
        refreshButton.setEnabled(true);
        v3Status.setText("连接已变化，请重新读取以确认布局。");
        renderV3();
        return false;
    }

    private static List<Integer> ids(XiaomiProto.WidgetV3Layout layout) {
        return BandWidgetLayout.v3Ids(layout);
    }

    private static String v3Title(XiaomiProto.WidgetV3Item item) {
        return item.getTitle().isBlank() ? "小组件 " + Integer.toUnsignedString(item.getId()) : item.getTitle();
    }

    private void renderV3() {
        v3Rows.removeAllViews();
        v3Restore.setVisibility(android.view.View.GONE);
        rows.setVisibility(v3Layout == null ? android.view.View.VISIBLE : android.view.View.GONE);
        if (v3Layout == null) return;
        var current = ids(v3Layout);
        boolean canEdit = !v3Busy && BandWidgetLayout.validV3Order(current);
        for (int i = 0; i < v3Layout.getItemCount(); i++) {
            int index = i;
            var item = v3Layout.getItem(i);
            String title = v3Title(item);
            var actions = new ArrayList<String>();
            if (index > 0) actions.add("上移");
            if (index + 1 < current.size()) actions.add("下移");
            screen.navRow(v3Rows, (i + 1) + " · " + title, () -> {
                new MaterialAlertDialogBuilder(this).setTitle(title)
                        .setItems(actions.toArray(String[]::new), (dialog, which) -> {
                            if (v3Layout == null || !current.equals(ids(v3Layout))) return;
                            String action = actions.get(which);
                            var wanted = new ArrayList<>(current);
                            Collections.swap(wanted, index, index + ("上移".equals(action) ? -1 : 1));
                            writeV3(wanted, false);
                        }).setNegativeButton("取消", null).show();
            }).setEnabled(canEdit && !actions.isEmpty());
        }
        if (canEdit && current.equals(v3LastApplied) && v3Original != null && !v3Original.equals(current)
                && BandWidgetLayout.fitsV3(v3Layout, v3Original)) {
            v3Restore.setVisibility(android.view.View.VISIBLE);
        }
    }

    private void writeV3(List<Integer> wanted, boolean restore) {
        if (v3Busy || v3Layout == null || wanted == null) return;
        long session = v3Session;
        int token = generation;
        if (!currentV3(token, session)) return;
        var baseline = ids(v3Layout);
        if (baseline.size() != wanted.size()) return;
        if (baseline.equals(wanted) || !BandWidgetLayout.fitsV3(v3Layout, wanted)) return;
        if (restore && (!wanted.equals(v3Original) || !baseline.equals(v3LastApplied))) return;
        if (!restore && !baseline.equals(v3LastApplied)) v3Original = baseline;
        v3Busy = true;
        refreshButton.setEnabled(false);
        v3Status.setText("正在校验并保存布局…");
        renderV3();
        BandLiveService.writeWidgetV3Layout(session, baseline, wanted).whenComplete((result, error) -> runOnUiThread(() -> {
            if (!currentV3(token, session)) return;
            var actual = result == null ? null : result.layout();
            if (error != null || result == null) {
                finishV3(null, "请重新读取。确认当前布局后可核对原设置。");
                return;
            }
            if (result.attempted() && actual == null) {
                v3Pending = List.copyOf(wanted);
                finishV3(null, "请重新读取。确认当前布局后可核对原设置。");
                return;
            }
            v3Pending = null;
            if (!result.attempted()) {
                v3LastApplied = null;
                v3Original = actual == null ? null : ids(actual);
                finishV3(actual, "请重新读取以确认当前布局。");
                return;
            }
            boolean matched = wanted.equals(ids(actual));
            v3LastApplied = matched ? List.copyOf(wanted) : null;
            finishV3(actual, matched ? "布局已保存，手环回读一致。" : "当前显示手环回读的实际布局。");
        }));
    }

    private void finishV3(XiaomiProto.WidgetV3Layout layout, String message) {
        v3Layout = layout;
        v3Busy = false;
        refreshButton.setEnabled(true);
        v3Status.setText(message);
        renderV3();
    }

    private static String title(XiaomiProto.WidgetPart part) {
        return part.getTitle().isBlank() ? "小组件 " + part.getFunction() + " · " + part.getId() : part.getTitle();
    }
}
