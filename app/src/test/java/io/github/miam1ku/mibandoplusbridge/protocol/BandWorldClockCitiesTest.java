// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.protocol;

import java.util.List;
import java.util.stream.IntStream;
import org.junit.Test;
import static org.junit.Assert.*;

public final class BandWorldClockCitiesTest {
    @Test public void catalogHasEveryBleEntryInPickerOrderWithAnUnambiguousLabel() {
        var cities = BandWorldClockCities.search("", List.of());
        assertEquals(125, cities.size());
        assertEquals(125, cities.stream().map(BandWorldClockCities.City::code).distinct().count());
        assertEquals(125, cities.stream().map(BandWorldClockCities.City::displayLabel).distinct().count());
        assertEquals("檀香山 · C205", cities.get(0).displayLabel());
        assertEquals("里斯本 · C173", cities.get(31).displayLabel());
        assertEquals("台北 · C316", cities.get(102).displayLabel());
        assertEquals("悉尼 · C151", cities.get(113).displayLabel());
        assertEquals("马加丹 · C321", cities.get(115).displayLabel());
        assertEquals("迪拜", cities.get(124).label());
    }

    @Test public void filtersByChineseNameEnglishNameZoneAndCaseInsensitiveId() {
        var lisbon = BandWorldClockCities.search("里斯本", List.of());
        assertEquals(1, lisbon.size());
        assertEquals(lisbon, BandWorldClockCities.search("  c173 ", List.of()));
        assertEquals(lisbon, BandWorldClockCities.search("LISBON", List.of()));
        assertEquals(lisbon, BandWorldClockCities.search("Europe/Lisbon", List.of()));
        assertEquals(List.of("C173", "C144"), BandWorldClockCities.search("里斯", List.of()).stream()
                .map(BandWorldClockCities.City::code).toList());
        assertTrue(BandWorldClockCities.search("里斯本", List.of("C173")).isEmpty());
        assertTrue(BandWorldClockCities.search("华中", List.of()).isEmpty());
        assertEquals(BandWorldClockCities.search("", List.of()), BandWorldClockCities.search("  ", List.of()));
    }

    @Test public void preservesNonBleCodesAndOffersNoAdditionAtWireLimit() {
        // C295 (Hawaii) is defined for the Huami picker, not the non-Huami BLE picker.
        assertFalse(BandWorldClockCommand.knownCode("C295"));
        assertEquals("C295", BandWorldClockCommand.displayCode("C295"));
        assertTrue(BandWorldClockCities.search("c295", List.of()).isEmpty());
        assertEquals(124, BandWorldClockCities.search("", List.of("C295", "C173")).size());
        var full = IntStream.range(0, 32).mapToObj(i -> "unknown-" + i).toList();
        assertTrue(BandWorldClockCities.search("", full).isEmpty());
        assertFalse(BandWorldClockCities.search("", full.subList(0, 31)).isEmpty());
    }
}
