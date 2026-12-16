// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.protocol;

import java.util.List;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto;
import org.junit.Test;
import static org.junit.Assert.*;

public final class BandWorkoutCatalogTest {
    @Test public void onlyReadsWorkoutTypeGetter() {
        var query = BandWorkoutCatalog.query();
        assertArrayEquals(new byte[]{8, 2, 16, 39, 34, 0}, query.toByteArray());
    }

    @Test public void preservesFirstSeenOrderAndUnsignedCodes() {
        var items = XiaomiProto.WorkoutTypes.newBuilder();
        for (int id : new int[]{8, -1, 8, 2}) items.addWorkoutType(XiaomiProto.WorkoutType.newBuilder().setType(id));
        assertEquals(List.of("8", "4294967295", "2"), BandWorkoutCatalog.codes(reply(items)));
    }

    @Test public void separatesEmptyListFromMissingPayloadAndRejectedResponse() {
        assertTrue(BandWorkoutCatalog.codes(reply(XiaomiProto.WorkoutTypes.newBuilder())).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> BandWorkoutCatalog.codes(BandWorkoutCatalog.query()));
        assertThrows(IllegalArgumentException.class, () -> BandWorkoutCatalog.codes(reply(XiaomiProto.WorkoutTypes.newBuilder())
                .toBuilder().setStatus(3).build()));
        assertThrows(IllegalArgumentException.class, () -> BandWorkoutCatalog.codes(reply(XiaomiProto.WorkoutTypes.newBuilder()
                .addWorkoutType(XiaomiProto.WorkoutType.newBuilder()))));
    }

    private static XiaomiProto.Command reply(XiaomiProto.WorkoutTypes.Builder data) {
        return BandWorkoutCatalog.query().toBuilder().setSystem(XiaomiProto.System.newBuilder().setWorkoutTypes(data)).build();
    }
}
