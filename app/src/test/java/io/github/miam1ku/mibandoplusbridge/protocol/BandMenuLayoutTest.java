// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.protocol;

import java.util.List;
import java.util.Map;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.DisplayItem;
import nodomain.freeyourgadget.gadgetbridge.proto.xiaomi.XiaomiProto.DisplayItems;
import org.junit.Test;
import static org.junit.Assert.*;

public class BandMenuLayoutTest {
    private static DisplayItem item(String code) {
        return DisplayItem.newBuilder().setCode(code).setName(code).setUnknown5(1).build();
    }

    @Test public void writesWholeListAndPreservesSettingsFields() {
        var pressure = item("pressure");
        var settings = item("settings").toBuilder().setIsSettings(1).build();
        var hidden = item("hidden").toBuilder().setDisabled(true).setInMoreSection(true).build();
        var original = DisplayItems.newBuilder().addAllDisplayItem(List.of(pressure, settings, hidden)).build();
        var changed = BandMenuLayout.withVisibility(original, "pressure", false);
        var pressureOff = pressure.toBuilder().setDisabled(true).build();
        assertEquals(List.of(settings, pressureOff, hidden), changed);
        assertEquals(30, BandSystemSettingsCommand.displayItemsSet(changed).getSubtype());
        assertThrows(IllegalArgumentException.class, () -> BandMenuLayout.withVisibility(original, "settings", false));
        assertThrows(IllegalArgumentException.class, () -> BandMenuLayout.withVisibility(original, "absent", true));
        assertFalse(BandMenuLayout.valid(original.toBuilder().addDisplayItem(pressure).build()));
    }

    @Test public void readbackRejectsUnrelatedFieldOrderAndVisibilityChanges() {
        var a = item("a");
        var b = item("b");
        var expected = List.of(a, b);
        var actual = DisplayItems.newBuilder().addDisplayItem(a.toBuilder().setDisabled(false)).addDisplayItem(b);
        assertTrue(BandMenuLayout.matches(expected, actual.build()));
        assertFalse(BandMenuLayout.matches(expected, actual.clone().setDisplayItem(1, b.toBuilder().setUnknown5(2)).build()));
        assertFalse(BandMenuLayout.matches(expected, actual.clone().setDisplayItem(0, a.toBuilder().setDisabled(true)).build()));
        assertFalse(BandMenuLayout.matches(expected, DisplayItems.newBuilder().addDisplayItem(b).addDisplayItem(a).build()));
    }

    @Test public void reorderingChangesOnlyMovableMainMenuSlots() {
        var a = item("a").toBuilder().setDisabled(false).build();
        var b = item("b").toBuilder().setName("计时器").setUnknown5(7).build();
        var c = item("c");
        var settings = item("com.xiaomi.miwear.settings");
        var anotherSystemItem = item("system").toBuilder().setIsSettings(1).build();
        var more = item("more-item").toBuilder().setInMoreSection(true).build();
        var hidden = item("hidden").toBuilder().setDisabled(true).setInMoreSection(true).build();
        var baseline = DisplayItems.newBuilder().addAllDisplayItem(
                List.of(a, settings, b, anotherSystemItem, c, more, hidden)).build();
        assertEquals(List.of("a", "b", "c"), BandMenuLayout.reorderableCodes(baseline));
        var wanted = BandMenuLayout.withOrder(baseline, List.of("c", "a", "b"));
        assertEquals(List.of(c, settings, a.toBuilder().clearDisabled().build(), anotherSystemItem, b, more, hidden), wanted);
        var cmd = BandSystemSettingsCommand.displayItemsSet(baseline.toBuilder().clearDisplayItem().addAllDisplayItem(wanted).build());
        assertEquals(2, cmd.getType());
        assertEquals(30, cmd.getSubtype());
        assertEquals(wanted, cmd.getSystem().getDisplayItems().getDisplayItemList());
        assertTrue(BandMenuLayout.matches(wanted, cmd.getSystem().getDisplayItems()));
        assertFalse(BandMenuLayout.matches(wanted, baseline));
    }

    @Test public void reorderRejectsStaleOrMalformedSelections() {
        var a = item("a");
        var b = item("b");
        var h = item("hidden").toBuilder().setDisabled(true).build();
        var baseline = DisplayItems.newBuilder().addAllDisplayItem(List.of(a, b, h)).build();
        for (List<String> bad : List.of(List.of("a"), List.of("a", "a"), List.of("b", "hidden"), List.of("a", "b"))) {
            assertThrows(IllegalArgumentException.class, () -> BandMenuLayout.withOrder(baseline, bad));
        }
        var interleaved = DisplayItems.newBuilder().addAllDisplayItem(List.of(a, h, b)).build();
        var duplicate = baseline.toBuilder().addDisplayItem(a).build();
        assertTrue(BandMenuLayout.reorderableCodes(interleaved).isEmpty());
        assertTrue(BandMenuLayout.reorderableCodes(duplicate).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> BandMenuLayout.withOrder(interleaved, List.of("b", "a")));
        assertThrows(IllegalArgumentException.class, () -> BandMenuLayout.withOrder(duplicate, List.of("b", "a")));
    }

    @Test public void dragMovesIntoSlotAndShiftsInterveningItemsOnly() {
        var fixed = item("settings").toBuilder().setIsSettings(1).build();
        var hidden = item("hidden").toBuilder().setDisabled(true).build();
        var baseline = DisplayItems.newBuilder().addAllDisplayItem(
                List.of(item("a"), fixed, item("b"), item("c"), hidden)).build();
        var moved = BandMenuLayout.move(baseline, "a", "c");
        assertEquals(List.of("b", "c", "a"), moved);
        assertEquals(List.of(item("b"), fixed, item("c"), item("a"), hidden), BandMenuLayout.withOrder(baseline, moved));
        assertEquals(List.of("c", "a", "b"), BandMenuLayout.move(baseline, "c", "a"));
        assertTrue(BandMenuLayout.move(baseline, "a", "hidden").isEmpty());
        assertTrue(BandMenuLayout.move(baseline, "settings", "b").isEmpty());
        assertTrue(BandMenuLayout.move(baseline, "a", "a").isEmpty());
    }

    @Test public void queuedVisibilityChangesAreValidatedTogether() {
        var a = item("a");
        var settings = item("settings").toBuilder().setIsSettings(1).build();
        var b = item("b").toBuilder().setInMoreSection(true).setDisabled(true).build();
        var history = DisplayItems.newBuilder().addAllDisplayItem(List.of(a, settings, b)).build();
        var changed = BandMenuLayout.withVisibility(history, Map.of("a", false, "b", true));
        assertEquals(List.of(settings, b.toBuilder().clearDisabled().build(), a.toBuilder().setDisabled(true).build()), changed);
        assertThrows(IllegalArgumentException.class, () -> BandMenuLayout.withVisibility(history, Map.of("a", false, "settings", false)));
        assertThrows(IllegalArgumentException.class, () -> BandMenuLayout.withVisibility(history, Map.of("a", false, "missing", true)));
    }
}
