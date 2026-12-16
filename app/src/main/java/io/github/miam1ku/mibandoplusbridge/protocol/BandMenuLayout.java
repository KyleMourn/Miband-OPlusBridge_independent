// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.protocol;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.DisplayItem;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.DisplayItems;

/** Safety checks for the whole-list menu setter. */
public final class BandMenuLayout {
    public static final String REORDER_MODEL = "miwear.watch.o66tc";

    private BandMenuLayout() {}

    public static boolean valid(DisplayItems layout) {
        var codes = new HashSet<String>();
        if (layout.getDisplayItemCount() == 0) return false;
        for (var item : layout.getDisplayItemList()) {
            if (item.getCode().isBlank() || !codes.add(item.getCode())) return false;
        }
        return true;
    }

    public static boolean canEdit(DisplayItem item) {
        return item.getIsSettings() == 0 && !"com.xiaomi.miwear.settings".equals(item.getCode());
    }

    public static List<DisplayItem> withVisibility(DisplayItems layout, String code, boolean shown) {
        return withVisibility(layout, Map.of(code, shown));
    }

    public static List<DisplayItem> withVisibility(DisplayItems layout, Map<String, Boolean> changes) {
        if (!valid(layout)) throw new IllegalArgumentException("MENU_LAYOUT_INVALID");
        if (changes.isEmpty()) throw new IllegalArgumentException("MENU_EDIT_UNAVAILABLE");
        var visible = new ArrayList<DisplayItem>();
        var hidden = new ArrayList<DisplayItem>();
        int found = 0;
        for (var item : layout.getDisplayItemList()) {
            Boolean shown = changes.get(item.getCode());
            if (shown != null && (!canEdit(item) || item.getDisabled() == !shown)) {
                throw new IllegalArgumentException("MENU_EDIT_UNAVAILABLE");
            }
            if (shown != null) found++;
            boolean keep = shown == null ? !item.getDisabled() : shown;
            if (keep) visible.add(item.toBuilder().clearDisabled().build());
            else hidden.add(item.toBuilder().setDisabled(true).build());
        }
        if (found != changes.size()) throw new IllegalArgumentException("MENU_ITEM_MISSING");
        visible.addAll(hidden);
        return List.copyOf(visible);
    }

    private static boolean movable(DisplayItem item) {
        return canEdit(item) && !item.getDisabled() && !item.getInMoreSection();
    }

    public static List<String> reorderableCodes(DisplayItems layout) {
        if (!valid(layout)) return List.of();
        boolean seenHidden = false;
        var order = new ArrayList<String>();
        for (var item : layout.getDisplayItemList()) {
            if (item.getDisabled()) seenHidden = true;
            else if (seenHidden) return List.of(); // Do not rewrite an unknown partition layout.
            if (movable(item)) order.add(item.getCode());
        }
        return List.copyOf(order);
    }

    /** Move into the destination slot and shift only intervening movable items. */
    public static List<String> move(DisplayItems layout, String fromCode, String toCode) {
        var order = new ArrayList<>(reorderableCodes(layout));
        int from = order.indexOf(fromCode);
        int to = order.indexOf(toCode);
        if (from < 0 || to < 0 || from == to) return List.of();
        order.add(to, order.remove(from));
        return List.copyOf(order);
    }

    /** Permute visible main-menu slots only. Keep every non-movable item in its original slot. */
    public static List<DisplayItem> withOrder(DisplayItems layout, List<String> wanted) {
        var baseline = reorderableCodes(layout);
        if (baseline.size() < 2 || wanted == null || wanted.size() != baseline.size()
                || baseline.equals(wanted) || !new HashSet<>(baseline).equals(new HashSet<>(wanted))) {
            throw new IllegalArgumentException("MENU_ORDER_INVALID");
        }
        var movableByCode = new HashMap<String, DisplayItem>();
        for (var item : layout.getDisplayItemList()) {
            if (movable(item)) movableByCode.put(item.getCode(), item);
        }
        var result = new ArrayList<DisplayItem>(layout.getDisplayItemCount());
        int index = 0;
        for (var item : layout.getDisplayItemList()) {
            var next = movable(item) ? movableByCode.get(wanted.get(index++)) : item;
            result.add(next.getDisabled() ? next : next.toBuilder().clearDisabled().build());
        }
        return List.copyOf(result);
    }

    /** Firmware may emit explicit false; partition order and all remaining fields must match. */
    public static boolean matches(List<DisplayItem> expected, DisplayItems actual) {
        if (!valid(actual) || expected.size() != actual.getDisplayItemCount()) return false;
        for (int i = 0; i < expected.size(); i++) {
            var a = expected.get(i);
            var b = actual.getDisplayItem(i);
            if (a.getDisabled() != b.getDisabled()
                    || !a.toBuilder().clearDisabled().build().equals(b.toBuilder().clearDisabled().build())) return false;
        }
        return true;
    }
}
