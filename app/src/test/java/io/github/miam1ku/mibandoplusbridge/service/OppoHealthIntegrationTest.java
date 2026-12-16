package io.github.miam1ku.mibandoplusbridge.service;

import org.junit.Test;
import static org.junit.Assert.*;

public class OppoHealthIntegrationTest {
    @Test public void absenceAndExplicitDisableOverridePriorApproval() {
        assertFalse(OppoHealthIntegration.enabled(false, "true", true));
        assertFalse(OppoHealthIntegration.enabled(true, "false", true));
        assertFalse(OppoHealthIntegration.enabled(true, "corrupted", true));
    }

    @Test public void honorsExplicitOptInAndPreservesPreviouslyApprovedSetup() {
        assertTrue(OppoHealthIntegration.enabled(true, "true", false));
        assertTrue(OppoHealthIntegration.enabled(true, "", true));
        assertFalse(OppoHealthIntegration.enabled(true, "", false));
    }
}
