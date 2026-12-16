package io.github.miam1ku.mibandoplusbridge.protocol;

import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public final class WorldClockWriteTest {
    @Test public void sendsOnlyTheAddedOrDeletedCityAndPreservesOpaqueEntries() {
        var original = List.of("C999");
        var edited = List.of("C999", "C173");
        var command = BandWorldClockCommand.replace(original, edited);
        assertEquals(17, command.getType());
        assertEquals(11, command.getSubtype());
        assertEquals(List.of("C173"), command.getSchedule().getWorldClocks().getWorldClockList());
        var deletion = BandWorldClockCommand.replace(List.of("C173"), List.of());
        assertEquals(13, deletion.getSubtype());
        assertEquals(List.of("C173"), deletion.getSchedule().getWorldClocks().getWorldClockList());
        assertThrows(IllegalArgumentException.class, () -> BandWorldClockCommand.replace(edited, List.of("C173", "C999")));
    }

    @Test public void rejectsUnknownNewAndDuplicateCodes() {
        assertThrows(IllegalArgumentException.class, () -> BandWorldClockCommand.replace(List.of(), List.of("C999")));
        assertThrows(IllegalArgumentException.class, () -> BandWorldClockCommand.replace(List.of("C999"), List.of()));
        assertThrows(IllegalArgumentException.class, () -> BandWorldClockCommand.replace(List.of(), List.of("C151", "C151")));
    }

    @Test public void everyBleCitySendsOnlyItsIdAndKeepsNonBleBaselineEntries() {
        var before = List.of("C295", "C999");
        for (var city : BandWorldClockCities.search("", before)) {
            var wanted = List.of("C295", "C999", city.code());
            var added = BandWorldClockCommand.replace(before, wanted);
            assertEquals(11, added.getSubtype());
            assertEquals(List.of(city.code()), added.getSchedule().getWorldClocks().getWorldClockList());
            var removed = BandWorldClockCommand.replace(wanted, before);
            assertEquals(13, removed.getSubtype());
            assertEquals(List.of(city.code()), removed.getSchedule().getWorldClocks().getWorldClockList());
        }
        assertThrows(IllegalArgumentException.class, () -> BandWorldClockCommand.replace(List.of(), List.of("C295")));
        assertThrows(IllegalArgumentException.class, () -> BandWorldClockCommand.replace(before, List.of("C999")));
    }
}
