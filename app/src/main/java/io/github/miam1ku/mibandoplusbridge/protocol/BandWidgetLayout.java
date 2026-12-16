// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.protocol;

import java.util.ArrayList;
import java.util.List;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto;

/** Keeps the band’s protobuf fields intact; only screen position IDs are derived. */
public final class BandWidgetLayout {
    public static final int TALL = 512;
    private BandWidgetLayout() {}

    public static List<Integer> v3Ids(XiaomiProto.WidgetV3Layout layout) {
        return layout.getItemList().stream().map(XiaomiProto.WidgetV3Item::getId).toList();
    }

    public static boolean validV3Order(List<Integer> ids) {
        return !ids.isEmpty() && ids.stream().noneMatch(id -> id == null || id == 0)
                && new java.util.HashSet<>(ids).size() == ids.size();
    }

    public static boolean isV3Reorder(List<Integer> baseline, List<Integer> wanted) {
        return baseline.size() == wanted.size() && validV3Order(baseline) && validV3Order(wanted)
                && new java.util.HashSet<>(baseline).equals(new java.util.HashSet<>(wanted));
    }

    public static boolean fitsV3(XiaomiProto.WidgetV3Layout live, List<Integer> wanted) {
        if (!validV3Order(v3Ids(live)) || !validV3Order(wanted)) return false;
        if (wanted.size() == live.getItemCount()) return true;
        return live.hasMinCount() && live.hasMaxCount() && live.getMinCount() >= 0
                && live.getMaxCount() >= live.getItemCount() && live.getMinCount() <= live.getItemCount()
                && wanted.size() >= live.getMinCount() && wanted.size() <= live.getMaxCount();
    }

    public static List<XiaomiProto.WidgetV3Item> v3Candidates(XiaomiProto.WidgetV3Catalog catalog,
                                                           List<Integer> active) {
        if (catalog == null) return List.of();
        var seen = new java.util.HashSet<>(active);
        var items = new ArrayList<XiaomiProto.WidgetV3Item>();
        for (var group : catalog.getGroupList()) {
            for (var item : group.getItemList()) {
                if (item.getId() != 0 && seen.add(item.getId())) items.add(item);
            }
        }
        return List.copyOf(items);
    }

    public static boolean editable(XiaomiProto.WidgetScreens layout) {
        if (layout.getIsFullList() != 1) return false;
        for (int i = 0; i < layout.getWidgetScreenCount(); i++) {
            var screen = layout.getWidgetScreen(i);
            if (screen.getId() != i + 1 || !screen.hasLayout() || screen.getWidgetPartCount() == 0) return false;
        }
        return true;
    }

    public static int minScreens(XiaomiProto.WidgetScreens layout) {
        var caps = layout.getWidgetsCapabilities();
        return caps.hasMinWidgets() && caps.getMinWidgets() >= 0 ? caps.getMinWidgets() : 1;
    }

    public static List<XiaomiProto.WidgetPart> addable(XiaomiProto.WidgetScreens layout, XiaomiProto.WidgetParts catalog) {
        var caps = layout.getWidgetsCapabilities();
        if (!editable(layout) || caps.getMaxWidgets() <= layout.getWidgetScreenCount()
                || (caps.getSupportedLayoutStyles() & TALL) == 0) return List.of();
        var parts = new ArrayList<XiaomiProto.WidgetPart>();
        var used = new ArrayList<XiaomiProto.WidgetPart>();
        for (var screen : layout.getWidgetScreenList()) used.addAll(screen.getWidgetPartList());
        for (var part : catalog.getWidgetPartList()) {
            if (part.getType() != 3 || !part.hasFunction() || !part.hasId()) continue;
            if (used.stream().anyMatch(existing -> samePart(part, existing))) continue;
            parts.add(part);
            used.add(part);
        }
        return List.copyOf(parts);
    }

    public static List<XiaomiProto.WidgetScreen> positioned(List<XiaomiProto.WidgetScreen> source) {
        var positioned = new ArrayList<XiaomiProto.WidgetScreen>(source.size());
        for (var screen : source) positioned.add(screen.toBuilder().setId(positioned.size() + 1).build());
        return List.copyOf(positioned);
    }

    public static boolean matches(List<XiaomiProto.WidgetScreen> expected, List<XiaomiProto.WidgetScreen> actual) {
        if (expected.size() != actual.size()) return false;
        for (int i = 0; i < expected.size(); i++) {
            var left = expected.get(i);
            var right = actual.get(i);
            if (left.getId() != right.getId() || left.getLayout() != right.getLayout()
                    || left.getWidgetPartCount() != right.getWidgetPartCount()) return false;
            for (int j = 0; j < left.getWidgetPartCount(); j++) {
                if (!samePart(left.getWidgetPart(j), right.getWidgetPart(j))) return false;
            }
        }
        return true;
    }

    private static boolean samePart(XiaomiProto.WidgetPart a, XiaomiProto.WidgetPart b) {
        // The device may regenerate titles and omit optional defaults in a reply.
        return a.getType() == b.getType() && a.getFunction() == b.getFunction()
                && a.getId() == b.getId() && a.getSubType() == b.getSubType() && a.getAppId().equals(b.getAppId());
    }
}
