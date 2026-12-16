// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.protocol;

import java.util.OptionalInt;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto;

/** The display settings read from the Band 10 ceramic system channel. */
public enum BandMiscSettings {
    WEARING, DND_SYNC;

    public OptionalInt value(XiaomiProto.MiscSettingSet settings) {
        return switch (this) {
            case WEARING -> settings.getWearingMode().hasMode()
                    ? OptionalInt.of(settings.getWearingMode().getMode()) : OptionalInt.empty();
            case DND_SYNC -> settings.getDndSync().hasEnabled()
                    ? OptionalInt.of(settings.getDndSync().getEnabled()) : OptionalInt.empty();
        };
    }

    public boolean canEdit(XiaomiProto.MiscSettingSet settings) {
        int current = value(settings).orElse(-1);
        return this == WEARING && (current == 0 || current == 1);
    }

    public XiaomiProto.MiscSettingSet expected(XiaomiProto.MiscSettingSet baseline, int wanted) {
        if (!canEdit(baseline) || (wanted != 0 && wanted != 1)) {
            throw new IllegalArgumentException("MISC_SETTING_UNVERIFIED");
        }
        return baseline.toBuilder().setWearingMode(baseline.getWearingMode().toBuilder().setMode(wanted)).build();
    }

    public XiaomiProto.Command write(int wanted) {
        if (this != WEARING || (wanted != 0 && wanted != 1)) throw new IllegalArgumentException("MISC_SETTING_UNVERIFIED");
        return BandSystemSettingsCommand.wearingMode(wanted);
    }
}
