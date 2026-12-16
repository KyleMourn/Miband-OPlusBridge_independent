// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.oplus;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class OplusLineChartTest {
    @Test public void hourlyOrCloserSamplesAreConnected() {
        assertTrue(OplusLineChart.connects(100f, 100f));
        assertTrue(OplusLineChart.connects(100f, 105f));
        assertTrue(OplusLineChart.connects(100f, 160f));
    }

    @Test public void longGapsOrBackwardTimesAreNotConnected() {
        assertFalse(OplusLineChart.connects(100f, 160.5f));
        assertFalse(OplusLineChart.connects(160f, 100f));
    }
}
