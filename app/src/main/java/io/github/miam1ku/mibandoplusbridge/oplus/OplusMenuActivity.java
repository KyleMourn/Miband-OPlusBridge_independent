// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.oplus;

import android.content.ClipData;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Point;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.DragEvent;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.ViewCompat;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.snackbar.Snackbar;
import io.github.miam1ku.mibandoplusbridge.R;
import io.github.miam1ku.mibandoplusbridge.protocol.BandMenuLayout;
import io.github.miam1ku.mibandoplusbridge.service.BandLiveService;
import io.github.miam1ku.mibandoplusbridge.ui.BridgeMotion;
import io.github.miam1ku.mibandoplusbridge.ui.BridgeScreen;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.DisplayItem;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.DisplayItems;

/** Edits one confirmed physical menu. Only a fresh band readback can confirm a write. */
public final class OplusMenuActivity extends AppCompatActivity {
    private record MenuDrag(String code, long session, DisplayItems baseline, View sourceRow) {}

    private BridgeScreen screen;
    private LinearLayout list;
    private TextView status;
    private TextView hint;
    private MaterialButton reload;
    private boolean reading;
    private long session;
    private DisplayItems layout;
    private List<DisplayItem> orderPreview;
    private Map<String, Boolean> sending = Map.of();
    private final Map<String, Boolean> pending = new HashMap<>();
    private final List<ImageButton> grips = new ArrayList<>();
    private MenuDrag drag;
    private View highlighted;
    private int scrollStep;
    private float dragScreenY;
    private final int[] location = new int[2];
    private final Runnable autoScroll = new Runnable() {
        @Override public void run() {
            if (scrollStep == 0 || drag == null) return;
            var scroll = screen.scroll();
            int previous = scroll.getScrollY();
            scroll.scrollBy(0, scrollStep);
            if (previous != scroll.getScrollY()) {
                list.getLocationOnScreen(location);
                highlight(targetAt(dragScreenY - location[1]));
                list.postOnAnimation(this);
            }
        }
    };

    @Override protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        screen = BridgeScreen.attach(this, "手环菜单", true);
        screen.heading("手环主菜单");
        var card = screen.card();
        status = screen.bodyText(card, "正在读取手环菜单…");
        reload = screen.outlined(card, "重新读取", this::refresh);
        hint = screen.caption(card, "隐藏菜单项会保留数据。系统设置始终显示。");
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setOnDragListener(this::onMenuDrag);
        card.addView(list);
        render();
    }

    @Override protected void onResume() {
        super.onResume();
        if (!reading && orderPreview == null && sending.isEmpty() && drag == null) refresh();
    }

    @Override protected void onStop() {
        stopScrolling();
        super.onStop();
    }

    private boolean current(long requested) {
        return requested != 0 && requested == BandLiveService.notificationSessionId();
    }

    private void refresh() {
        if (reading || orderPreview != null || !sending.isEmpty() || drag != null) return;
        long requested = BandLiveService.notificationSessionId();
        layout = null;
        session = 0;
        pending.clear();
        if (requested == 0) {
            status.setText("请连接手环后重新读取菜单。");
            render();
            return;
        }
        reading = true;
        status.setText("正在读取手环菜单…");
        render();
        BandLiveService.readBandMenu(requested).whenComplete((actual, error) -> runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            reading = false;
            if (error != null || !current(requested)) {
                status.setText("请检查连接，再读取手环菜单。");
            } else {
                layout = actual;
                session = requested;
                status.setText("读到 " + actual.getDisplayItemCount() + " 项。");
            }
            render();
        }));
    }

    private void render() {
        list.removeAllViews();
        grips.clear();
        boolean savingOrder = orderPreview != null;
        var order = layout == null ? List.<String>of() : BandMenuLayout.reorderableCodes(layout);
        boolean sortSupported = order.size() > 1 && BandLiveService.canReorderBandMenu(session);
        var movable = new HashSet<>(order);
        reload.setEnabled(!reading && !savingOrder && sending.isEmpty());
        hint.setText(sortSupported ? "拖住左侧手柄改变顺序，松手自动保存。系统设置、更多分区和隐藏项保留原位。"
                : "隐藏菜单项会保留数据。系统设置始终显示。");
        if (layout == null) return;
        boolean editable = BandMenuLayout.valid(layout) && current(session);
        if (!editable) screen.caption(list, "菜单仅供查看，可重新读取最新布局。");
        var displayed = savingOrder ? orderPreview : layout.getDisplayItemList();
        for (var item : displayed) {
            String code = item.getCode();
            var row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            list.addView(row, new LinearLayout.LayoutParams(-1, -2));
            var top = new LinearLayout(this);
            top.setGravity(Gravity.CENTER_VERTICAL);
            row.addView(top, new LinearLayout.LayoutParams(-1, -2));
            if (sortSupported) {
                boolean canMove = movable.contains(code);
                if (canMove) row.setTag(code);
                addGrip(top, row, item, canMove, !savingOrder && sending.isEmpty(), order);
            }
            var toggle = screen.switchRow(top, title(item), "");
            var params = (LinearLayout.LayoutParams) toggle.getLayoutParams();
            params.width = 0;
            params.weight = 1;
            toggle.setLayoutParams(params);
            toggle.setChecked(pending.getOrDefault(code, sending.getOrDefault(code, !item.getDisabled())));
            toggle.setEnabled(editable && !savingOrder && BandMenuLayout.canEdit(item));
            toggle.setOnCheckedChangeListener((button, shown) -> queueVisibility(code, shown));
            var detail = screen.caption(row, BandMenuLayout.canEdit(item) ? code : code + " · 系统项");
            if (sortSupported) detail.setPaddingRelative(BridgeScreen.dp(this, 48), 0, 0, 0);
        }
    }

    private void addGrip(LinearLayout parent, View row, DisplayItem item, boolean movable,
            boolean ready, List<String> order) {
        int size = BridgeScreen.dp(this, 48);
        if (!movable) {
            parent.addView(new View(this), new LinearLayout.LayoutParams(size, size));
            return;
        }
        var grip = new ImageButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle);
        grip.setImageResource(R.drawable.ic_bridge_drag_handle);
        grip.setImageTintList(android.content.res.ColorStateList.valueOf(MaterialColors.getColor(
                grip, com.google.android.material.R.attr.colorOnSurfaceVariant)));
        grip.setContentDescription("拖动排序：" + title(item));
        grip.setTooltipText("拖动排序");
        grip.setFocusable(true);
        grip.setEnabled(ready);
        grips.add(grip);
        parent.addView(grip, new LinearLayout.LayoutParams(size, size));
        String code = item.getCode();
        int index = order.indexOf(code);
        if (index > 0) ViewCompat.addAccessibilityAction(grip, "上移", (view, args) -> moveTo(code, order.get(index - 1)));
        if (index + 1 < order.size()) ViewCompat.addAccessibilityAction(grip, "下移", (view, args) -> moveTo(code, order.get(index + 1)));
        grip.setOnTouchListener(new View.OnTouchListener() {
            private final int slop = ViewConfiguration.get(OplusMenuActivity.this).getScaledTouchSlop();
            private float downX, downY;
            private boolean tracking;

            @Override public boolean onTouch(View view, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN -> {
                        if (!canStartDrag()) return false;
                        downX = event.getRawX();
                        downY = event.getRawY();
                        tracking = true;
                        view.getParent().requestDisallowInterceptTouchEvent(true);
                        view.setPressed(true);
                    }
                    case MotionEvent.ACTION_MOVE -> {
                        if (tracking && Math.hypot(event.getRawX() - downX, event.getRawY() - downY) > slop) {
                            tracking = false;
                            view.setPressed(false);
                            if (canStartDrag()) {
                                var active = new MenuDrag(code, session, layout, row);
                                drag = active;
                                if (view.startDragAndDrop(ClipData.newPlainText("menu", ""),
                                        menuDragShadow(view, row, title(item)), active, 0)) {
                                    // Keep the row measured so drop coordinates and scrolling stay stable.
                                    row.setVisibility(View.INVISIBLE);
                                } else {
                                    finishDrag(active);
                                }
                            }
                            view.getParent().requestDisallowInterceptTouchEvent(false);
                        }
                    }
                    case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                        tracking = false;
                        view.setPressed(false);
                        view.getParent().requestDisallowInterceptTouchEvent(false);
                    }
                    default -> { }
                }
                return true;
            }
        });
    }

    private View.DragShadowBuilder menuDragShadow(View grip, View row, String label) {
        var chip = new TextView(this);
        chip.setText(label);
        chip.setSingleLine(true);
        chip.setEllipsize(TextUtils.TruncateAt.END);
        chip.setGravity(Gravity.CENTER_VERTICAL);
        int inset = BridgeScreen.dp(this, 16);
        chip.setPaddingRelative(inset, 0, inset, 0);
        chip.setTextColor(MaterialColors.getColor(grip, com.google.android.material.R.attr.colorOnSurface));
        var background = new GradientDrawable();
        background.setColor(MaterialColors.getColor(grip, com.google.android.material.R.attr.colorSurface));
        background.setStroke(BridgeScreen.dp(this, 1),
                MaterialColors.getColor(grip, com.google.android.material.R.attr.colorOnSurfaceVariant));
        background.setCornerRadius(BridgeScreen.dp(this, 20));
        chip.setBackground(background);
        chip.measure(View.MeasureSpec.makeMeasureSpec(Math.min(row.getWidth(), BridgeScreen.dp(this, 176)),
                        View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(BridgeScreen.dp(this, 40), View.MeasureSpec.EXACTLY));
        chip.layout(0, 0, chip.getMeasuredWidth(), chip.getMeasuredHeight());
        boolean rtl = grip.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
        return new View.DragShadowBuilder() {
            @Override public void onProvideShadowMetrics(Point size, Point touch) {
                size.set(chip.getWidth(), chip.getHeight());
                int anchor = Math.min(inset, size.x / 2);
                touch.set(rtl ? size.x - anchor : anchor, size.y / 2);
            }

            @Override public void onDrawShadow(Canvas canvas) {
                chip.draw(canvas);
            }
        };
    }

    private void finishDrag(MenuDrag active) {
        if (drag != active) return;
        stopScrolling();
        highlight(null);
        active.sourceRow().setVisibility(View.VISIBLE);
        drag = null;
    }

    private boolean canStartDrag() {
        return layout != null && !reading && orderPreview == null && sending.isEmpty() && drag == null
                && BandLiveService.canReorderBandMenu(session);
    }

    private boolean onMenuDrag(View view, DragEvent event) {
        if (!(event.getLocalState() instanceof MenuDrag active) || active != drag) return false;
        switch (event.getAction()) {
            case DragEvent.ACTION_DRAG_STARTED -> { return true; }
            case DragEvent.ACTION_DRAG_LOCATION -> {
                var target = targetAt(event.getY());
                highlight(target);
                list.getLocationOnScreen(location);
                dragScreenY = location[1] + event.getY();
                updateScrollStep();
            }
            case DragEvent.ACTION_DROP -> {
                View target = targetAt(event.getY());
                if (target == null || !(target.getTag() instanceof String code) || code.equals(active.code())) return false;
                list.post(() -> {
                    finishDrag(active);
                    if (layout == active.baseline() && session == active.session()) moveTo(active.code(), code);
                });
            }
            case DragEvent.ACTION_DRAG_EXITED -> { stopScrolling(); highlight(null); }
            case DragEvent.ACTION_DRAG_ENDED -> finishDrag(active);
            default -> { }
        }
        return true;
    }

    private View targetAt(float localY) {
        for (int i = 0; i < list.getChildCount(); i++) {
            View row = list.getChildAt(i);
            if (row.getTop() <= localY && localY < row.getBottom() && row.getTag() instanceof String) return row;
        }
        return null;
    }

    private void highlight(View row) {
        if (drag != null && row == drag.sourceRow()) row = null;
        if (highlighted == row) return;
        if (highlighted != null) highlighted.setBackgroundColor(Color.TRANSPARENT);
        highlighted = row;
        if (row != null) row.setBackgroundColor(MaterialColors.getColor(
                row, com.google.android.material.R.attr.colorSecondaryContainer));
    }

    private void updateScrollStep() {
        var scroll = screen.scroll();
        scroll.getLocationOnScreen(location);
        int edge = BridgeScreen.dp(this, 56);
        int step = BridgeScreen.dp(this, 10);
        float y = dragScreenY - location[1];
        // The top of the list may start below the viewport edge when fully scrolled up.
        scrollStep = y < edge ? -step : y > scroll.getHeight() - edge ? step : 0;
        list.removeCallbacks(autoScroll);
        if (scrollStep != 0) list.postOnAnimation(autoScroll);
    }

    private void stopScrolling() {
        scrollStep = 0;
        list.removeCallbacks(autoScroll);
    }

    private boolean moveTo(String source, String destination) {
        if (!canStartDrag() || isFinishing() || isDestroyed()) return false;
        var order = BandMenuLayout.move(layout, source, destination);
        if (order.isEmpty()) return false;
        long requested = session;
        orderPreview = BandMenuLayout.withOrder(layout, order);
        status.setText("正在保存并复核菜单顺序…");
        Map<String, Float> previousPositions = new HashMap<>();
        if (BridgeMotion.enabled()) {
            for (int i = 0; i < list.getChildCount(); i++) {
                View row = list.getChildAt(i);
                if (row.getTag() instanceof String code) previousPositions.put(code, row.getY());
            }
        }
        render();
        if (!previousPositions.isEmpty()) androidx.core.view.OneShotPreDrawListener.add(list, () -> {
            if (orderPreview == null || drag != null) return;
            for (int i = 0; i < list.getChildCount(); i++) {
                View row = list.getChildAt(i);
                if (row.getTag() instanceof String code && previousPositions.containsKey(code))
                    BridgeMotion.settleRow(row, previousPositions.get(code) - row.getTop());
            }
        });
        BandLiveService.reorderBandMenu(requested, layout, order).whenComplete((actual, error) -> runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            orderPreview = null;
            completeWrite(requested, actual, error);
        }));
        return true;
    }

    private void queueVisibility(String code, boolean shown) {
        if (layout == null || reading || orderPreview != null || drag != null) return;
        if (!current(session)) { showWriteFailure(null); return; }
        pending.put(code, shown);
        // Disable reorder grips as soon as a visibility change enters the writer.
        if (sending.isEmpty()) {
            flushVisibility();
            // Keep the mounted switches intact, including a second tap or ongoing animation.
            if (!sending.isEmpty()) {
                reload.setEnabled(false);
                for (var grip : grips) grip.setEnabled(false);
            }
        }
    }

    private void flushVisibility() {
        if (!sending.isEmpty() || layout == null) return;
        for (var item : layout.getDisplayItemList()) {
            Boolean shown = pending.get(item.getCode());
            if (shown != null && shown == !item.getDisabled()) pending.remove(item.getCode());
        }
        if (pending.isEmpty()) return;
        long requested = session;
        sending = Map.copyOf(pending);
        pending.clear();
        status.setText("正在保存并复核显示状态…");
        BandLiveService.changeBandMenu(requested, layout, sending).whenComplete((actual, error) -> runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            sending = Map.of();
            completeWrite(requested, actual, error);
        }));
    }

    private void completeWrite(long requested, BandLiveService.MenuReadback actual, Throwable error) {
        if (error != null || actual == null || !current(requested)) {
            showWriteFailure(null);
        } else if (!actual.matched()) {
            showWriteFailure(actual.layout());
        } else {
            layout = actual.layout();
            status.setText("已保存，手环菜单回读一致。");
            flushVisibility();
            render();
        }
    }

    private void showWriteFailure(@Nullable DisplayItems actual) {
        pending.clear();
        layout = actual;
        if (actual == null) session = 0;
        String message = actual == null ? "菜单状态待确认，请重新读取。" : "请以手环回读为准，已显示当前菜单。";
        status.setText(message);
        render();
        Snackbar.make(list, message, Snackbar.LENGTH_SHORT).show();
    }

    private static String title(DisplayItem item) {
        if (!item.getName().isEmpty()) return item.getName();
        String code = item.getCode();
        int dot = code.lastIndexOf('.');
        return dot < 0 ? code : code.substring(dot + 1);
    }
}
