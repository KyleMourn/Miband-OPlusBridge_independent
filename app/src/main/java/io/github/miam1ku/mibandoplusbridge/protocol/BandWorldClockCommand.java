// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.protocol;

import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto;
import java.util.List;

public final class BandWorldClockCommand {
    private static final int MAX_WIRE_ITEMS = 32;
    private BandWorldClockCommand() {}

    public static XiaomiProto.Command query() {
        return XiaomiProto.Command.newBuilder().setType(17).setSubtype(10).build();
    }

    public static XiaomiProto.Command replace(List<String> baseline, List<String> wanted) {
        if (!valid(baseline) || !valid(wanted)) throw new IllegalArgumentException("WORLD_CLOCK_LIST_INVALID");
        var added = wanted.stream().filter(code -> !baseline.contains(code)).toList();
        var removed = baseline.stream().filter(code -> !wanted.contains(code)).toList();
        int subtype;
        String code;
        if (added.size() == 1 && removed.isEmpty()) {
            var anticipated = new java.util.ArrayList<>(baseline);
            anticipated.add(added.get(0));
            if (!anticipated.equals(wanted)) throw new IllegalArgumentException("WORLD_CLOCK_ORDER_CHANGED");
            subtype = 11;
            code = added.get(0);
        } else if (removed.size() == 1 && added.isEmpty()) {
            if (!baseline.stream().filter(id -> !id.equals(removed.get(0))).toList().equals(wanted)) {
                throw new IllegalArgumentException("WORLD_CLOCK_ORDER_CHANGED");
            }
            subtype = 13;
            code = removed.get(0);
        } else throw new IllegalArgumentException("WORLD_CLOCK_SINGLE_CHANGE_REQUIRED");
        if (!knownCode(code)) throw new IllegalArgumentException("WORLD_CLOCK_CODE_UNKNOWN");
        return XiaomiProto.Command.newBuilder().setType(17).setSubtype(subtype)
                .setSchedule(XiaomiProto.Schedule.newBuilder().setWorldClocks(
                        XiaomiProto.WorldClocks.newBuilder().addWorldClock(code))).build();
    }

    private static boolean valid(List<String> ids) {
        return ids != null && ids.size() <= MAX_WIRE_ITEMS
                && ids.stream().allMatch(id -> id != null && id.matches("[A-Za-z0-9:_-]{1,64}"))
                && new java.util.HashSet<>(ids).size() == ids.size();
    }

    public static boolean knownCode(String code) {
        return BandWorldClockCities.find(code) != null;
    }

    public static boolean canAdd(List<String> ids) {
        return valid(ids) && ids.size() < MAX_WIRE_ITEMS;
    }

    public static String displayCode(String code) {
        var city = BandWorldClockCities.find(code);
        if (city != null) return city.displayLabel();
        String clean = code.replaceAll("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]", " ").strip();
        if (clean.isEmpty()) return "编号待确认";
        return clean.codePointCount(0, clean.length()) > 96
                ? clean.substring(0, clean.offsetByCodePoints(0, 96)) + "…" : clean;
    }
}
