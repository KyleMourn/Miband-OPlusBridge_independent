// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.protocol;

import java.util.LinkedHashSet;
import java.util.List;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto;

/** Read-only device capability list. These IDs are not workout records or menu positions. */
public final class BandWorkoutCatalog {
    private BandWorkoutCatalog() {}

    public static XiaomiProto.Command query() {
        return XiaomiProto.Command.newBuilder().setType(2).setSubtype(39)
                .setSystem(XiaomiProto.System.newBuilder()).build();
    }

    public static List<String> codes(XiaomiProto.Command response) {
        if (response.getType() != 2 || response.getSubtype() != 39 || response.getStatus() != 0
                || !response.getSystem().hasWorkoutTypes()) {
            throw new IllegalArgumentException("WORKOUT_TYPES_UNAVAILABLE");
        }
        var codes = new LinkedHashSet<String>();
        for (var item : response.getSystem().getWorkoutTypes().getWorkoutTypeList()) {
            if (item.hasType()) codes.add(Integer.toUnsignedString(item.getType()));
        }
        if (codes.isEmpty() && response.getSystem().getWorkoutTypes().getWorkoutTypeCount() != 0) {
            throw new IllegalArgumentException("WORKOUT_TYPES_UNAVAILABLE");
        }
        return List.copyOf(codes);
    }
}
