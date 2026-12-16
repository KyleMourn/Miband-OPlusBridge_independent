// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.protocol;

import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto;
import org.junit.Test;
import static org.junit.Assert.*;

public final class BandCameraQueryTest {
    @Test public void distinguishesDisabledFromMissingAndError() {
        var query = BandSystemSettingsCommand.cameraQuery();
        assertArrayEquals(new byte[]{8, 2, 16, 7}, query.toByteArray());
        assertThrows(IllegalArgumentException.class, () -> BandSystemSettingsCommand.cameraEnabled(query));
        var off = query.toBuilder().setSystem(XiaomiProto.System.newBuilder()
                .setCamera(XiaomiProto.Camera.newBuilder().setEnabled(false))).build();
        assertFalse(BandSystemSettingsCommand.cameraEnabled(off));
        assertTrue(BandSystemSettingsCommand.cameraEnabled(off.toBuilder().setSystem(off.getSystem().toBuilder()
                .setCamera(XiaomiProto.Camera.newBuilder().setEnabled(true))).build()));
        assertThrows(IllegalArgumentException.class,
                () -> BandSystemSettingsCommand.cameraEnabled(off.toBuilder().setStatus(1).build()));
    }
}
