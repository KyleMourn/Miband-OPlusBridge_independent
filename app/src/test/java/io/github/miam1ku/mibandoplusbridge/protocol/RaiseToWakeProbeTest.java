package io.github.miam1ku.mibandoplusbridge.protocol;

import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto;
import org.junit.Test;
import static org.junit.Assert.*;

public final class RaiseToWakeProbeTest {
    @Test public void probeUsesBareReadAndRequiresExplicitMode() {
        var read = BandSystemSettingsCommand.raiseToWakeBareQuery();
        assertArrayEquals(new byte[]{8, 2, 16, 24}, read.toByteArray());
        var reply = read.toBuilder().setSystem(XiaomiProto.System.newBuilder()
                .setRaiseToWake(XiaomiProto.RaiseToWake.getDefaultInstance()));
        assertThrows(IllegalArgumentException.class, () -> BandSystemSettingsCommand.raiseToWakeValue(reply.build()));
        reply.setSystem(XiaomiProto.System.newBuilder().setRaiseToWake(XiaomiProto.RaiseToWake.newBuilder().setMode(0)));
        assertEquals(0, BandSystemSettingsCommand.raiseToWakeValue(reply.build()).getMode());
        reply.setSystem(XiaomiProto.System.newBuilder().setRaiseToWake(XiaomiProto.RaiseToWake.newBuilder().setMode(1)));
        assertThrows(IllegalArgumentException.class, () -> BandSystemSettingsCommand.raiseToWakeValue(reply.build()));
    }
}
