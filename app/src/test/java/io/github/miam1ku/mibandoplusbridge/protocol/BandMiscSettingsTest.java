// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.protocol;

import java.util.HexFormat;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto;
import org.junit.Test;
import static org.junit.Assert.*;

public class BandMiscSettingsTest {
    private static XiaomiProto.MiscSettingSet band10() throws Exception {
        return XiaomiProto.MiscSettingSet.parseFrom(HexFormat.of().parseHex("0a080801100118012001120208001a020800"));
    }

    @Test public void changingOneSettingPreservesOtherFieldsAndUnknownBytes() throws Exception {
        var before = band10();
        assertArrayEquals(HexFormat.of().parseHex("0a080801100118012001120208001a020801"),
                BandMiscSettings.WEARING.expected(before, 1).toByteArray());
        assertFalse(BandMiscSettings.WEARING.write(1).getSystem().getMiscSettingSet().hasDndSync());
        assertEquals(0, BandMiscSettings.DND_SYNC.value(before).orElseThrow());
        assertFalse(BandMiscSettings.DND_SYNC.canEdit(before));
        assertThrows(IllegalArgumentException.class, () -> BandMiscSettings.DND_SYNC.write(1));
    }

    @Test public void missingAndUnverifiedModesDoNotEnableEditing() throws Exception {
        var before = band10();
        assertFalse(BandMiscSettings.WEARING.canEdit(before.toBuilder().clearWearingMode().build()));
        assertTrue(BandMiscSettings.DND_SYNC.value(before.toBuilder().setDndSync(XiaomiProto.DndSync.getDefaultInstance())
                .build()).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> BandMiscSettings.WEARING.expected(before, 2));
        assertThrows(IllegalArgumentException.class, () -> BandMiscSettings.WEARING.expected(before.toBuilder()
                .setWearingMode(XiaomiProto.WearingMode.newBuilder().setMode(2)).build(), 1));
    }
}
