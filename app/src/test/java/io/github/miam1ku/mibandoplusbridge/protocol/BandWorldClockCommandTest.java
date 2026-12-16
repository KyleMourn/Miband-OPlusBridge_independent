// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.protocol;

import org.junit.Test;
import static org.junit.Assert.*;

public class BandWorldClockCommandTest {
    @Test public void queryCarriesNoScheduleMutation() {
        assertArrayEquals(new byte[]{8, 17, 16, 10}, BandWorldClockCommand.query().toByteArray());
        assertFalse(BandWorldClockCommand.query().hasSchedule());
    }

    @Test public void displayPreservesCodesAndRemovesControlCharacters() {
        assertEquals("SHA", BandWorldClockCommand.displayCode("SHA"));
        assertEquals("SHA HKG", BandWorldClockCommand.displayCode("SHA" + (char) 0x202e + "HKG"));
        assertEquals("编号待确认", BandWorldClockCommand.displayCode(" "));
        assertEquals("甲".repeat(96) + "…", BandWorldClockCommand.displayCode("甲".repeat(100)));
    }
}
