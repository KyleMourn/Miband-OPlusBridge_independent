// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.service;

import org.junit.Test;
import android.content.pm.PackageManager;
import static org.junit.Assert.assertEquals;

public final class OwnershipShellQuoteTest {
    @Test public void installedAppReturnsOnlyPausedOwnershipOrBlock() {
        assertEquals(OwnershipController.NativeAdmission.OFFICIAL_PAUSED, OwnershipController.installedAdmission(3, true));
        assertEquals(OwnershipController.NativeAdmission.BLOCKED, OwnershipController.installedAdmission(3, false));
        assertEquals(OwnershipController.NativeAdmission.BLOCKED, OwnershipController.installedAdmission(1, true));
    }

    @Test public void onlyConfirmedAbsencePermitsRegisteredStandaloneConnection() {
        org.junit.Assert.assertTrue(OwnershipController.readyWithoutOfficial("OFFICIAL_APP_MISSING", true, false, true));
        org.junit.Assert.assertFalse(OwnershipController.readyWithoutOfficial("OFFICIAL_STATE_UNAVAILABLE", true, false, true));
        org.junit.Assert.assertFalse(OwnershipController.readyWithoutOfficial("OFFICIAL_APP_MISSING", false, false, true));
        org.junit.Assert.assertFalse(OwnershipController.readyWithoutOfficial("OFFICIAL_APP_MISSING", true, true, true));
        org.junit.Assert.assertFalse(OwnershipController.readyWithoutOfficial("OFFICIAL_APP_MISSING", true, false, false));
    }

    @Test public void nativeSessionRequiresOfficialAppPausedByUserState() {
        org.junit.Assert.assertTrue(OwnershipController.officialPausedForNative(
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER));
        for (int state : new int[] { PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED }) {
            org.junit.Assert.assertFalse(OwnershipController.officialPausedForNative(state));
        }
    }

    @Test public void takeoverRequiresAnEnabledOfficialAppAndAStableOwnershipRecord() {
        org.junit.Assert.assertTrue(OwnershipController.canTakeOver(false, false, false, 0));
        org.junit.Assert.assertTrue(OwnershipController.canTakeOver(false, true, true, 1));
        org.junit.Assert.assertFalse(OwnershipController.canTakeOver(false, true, false, 1));
        org.junit.Assert.assertFalse(OwnershipController.canTakeOver(true, false, false, 1));
        org.junit.Assert.assertFalse(OwnershipController.canTakeOver(false, false, false, 3));
    }

    @Test public void quotesRedirectsForSuDashC() {
        assertEquals("'pm disable-user --user 0 com.mi.health'",
                OwnershipController.shellQuote("pm disable-user --user 0 com.mi.health"));
    }

    @Test public void wrapsPlainCommands() {
        assertEquals("'id -u'", OwnershipController.shellQuote("id -u"));
    }

    @Test public void zenCommandUsesTheNotificationService() {
        assertEquals("cmd notification set_dnd off", OwnershipController.zenCommand(false));
        assertEquals("cmd notification set_dnd priority", OwnershipController.zenCommand(true));
        assertEquals("cmd notification allow_dnd " + io.github.miam1ku.mibandoplusbridge.BuildConfig.APPLICATION_ID,
                OwnershipController.allowDndCommand());
    }

    @Test public void legacyDozeStateCannotClaimTheRenamedPackage() {
        org.junit.Assert.assertTrue(OwnershipController.ownsDozeEntry(io.github.miam1ku.mibandoplusbridge.BuildConfig.APPLICATION_ID));
        org.junit.Assert.assertFalse(OwnershipController.ownsDozeEntry(""));
        org.junit.Assert.assertFalse(OwnershipController.ownsDozeEntry("io.github.miam1ku.mibandoplusbridge"));
    }
}
