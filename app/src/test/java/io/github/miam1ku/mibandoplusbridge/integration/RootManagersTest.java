// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.integration;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import java.util.List;
import org.junit.Test;

public class RootManagersTest {
    @Test public void resolvesOnlyKnownDefaultPackages() {
        var all = RootManagers.available(packageName -> packageName);
        assertEquals(List.of("me.weishu.kernelsu", "com.rifsxd.ksunext",
                "com.topjohnwu.magisk", "me.bmax.apatch",
                "com.sukisu.ultra", "com.sukisu.nova", "com.resukisu.resukisu",
                "org.bakasu.bakasu", "com.kowx712.supermanager", "io.github.huskydg.magisk"),
                all.stream().map(RootManagers.Candidate::launch).toList());
    }

    @Test public void distinguishesUltraAndNovaWhenBothAreLaunchable() {
        var both = RootManagers.available(packageName -> switch (packageName) {
            case "com.sukisu.ultra" -> "ultra";
            case "com.sukisu.nova" -> "nova";
            default -> null;
        });
        assertEquals(List.of("SukiSU Ultra", "SukiSU Nova"),
                both.stream().map(candidate -> candidate.manager().name()).toList());
        assertEquals(List.of("ultra", "nova"), both.stream().map(RootManagers.Candidate::launch).toList());
    }

    @Test public void onlyLooksUpExactPackageIdsForRenamedProjects() {
        var official = RootManagers.available(packageName ->
                packageName.equals("org.bakasu.bakasu") ? packageName : null);
        assertEquals(List.of("BakaSU"),
                official.stream().map(candidate -> candidate.manager().name()).toList());
        assertTrue(RootManagers.available(packageName ->
                packageName.equals("com.sukisu.nova.custom") ? packageName : null).isEmpty());
    }

    @Test public void leavesAllLaunchableChoicesWhenMultipleManagersExist() {
        var available = RootManagers.available(packageName -> switch (packageName) {
            case "com.topjohnwu.magisk" -> 11;
            case "me.bmax.apatch" -> 22;
            default -> null;
        });
        assertEquals(List.of("Magisk", "APatch"),
                available.stream().map(candidate -> candidate.manager().name()).toList());
        assertEquals(List.of(11, 22), available.stream().map(RootManagers.Candidate::launch).toList());
    }

    @Test public void supportsSingleManagerAndManualFallback() {
        var nextOnly = RootManagers.available(packageName ->
                packageName.equals("com.rifsxd.ksunext") ? packageName : null);
        assertEquals(1, nextOnly.size());
        assertEquals("KernelSU Next", nextOnly.get(0).manager().name());
        assertTrue(RootManagers.available(packageName -> null).isEmpty());
    }
}
