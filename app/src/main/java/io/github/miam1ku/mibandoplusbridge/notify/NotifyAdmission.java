// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.notify;

import android.content.SharedPreferences;
import java.util.HashSet;
import java.util.Set;

/** Package and screen rules shared by the listener and the health cache. */
public final class NotifyAdmission {
    private NotifyAdmission() {}

    /** An empty selection means every package. A non-empty selection is a real allowlist. */
    public static boolean packageAllowed(Set<String> packages, String packageName) {
        if (packageName == null || packageName.isBlank()) return false;
        return packages == null || packages.isEmpty() || packages.contains(packageName);
    }

    /** An empty allow-only selection is distinct from the default of allowing all. */
    public record Packages(boolean allowOnly, Set<String> entries) {
        public Packages { entries = Set.copyOf(entries); }

        public static Packages legacy(Set<String> entries) {
            var saved = entries == null ? Set.<String>of() : entries;
            return new Packages(!saved.isEmpty(), saved);
        }

        public boolean allows(String name) {
            return name != null && !name.isBlank() && (allowOnly == entries.contains(name));
        }

        public Packages with(String name, boolean allowed) {
            if (name == null || name.isBlank() || allows(name) == allowed) return this;
            var updated = new HashSet<>(entries);
            if (allowed == allowOnly) updated.add(name); else updated.remove(name);
            return new Packages(allowOnly, updated);
        }

        public static Packages read(SharedPreferences prefs) {
            var snapshot = prefs.getAll();
            var legacy = stringSet(snapshot.get("packages"));
            if (!(snapshot.get("packagesAllowOnly") instanceof Boolean mode)) return legacy(legacy);
            return new Packages(mode, mode ? legacy : stringSet(snapshot.get("packagesBlocked")));
        }

        public boolean save(SharedPreferences prefs) {
            return prefs.edit().putBoolean("packagesAllowOnly", allowOnly)
                    .putStringSet("packages", allowOnly ? entries : Set.of())
                    .putStringSet("packagesBlocked", allowOnly ? Set.of() : entries).commit();
        }

        private static Set<String> stringSet(Object value) {
            var strings = new HashSet<String>();
            if (value instanceof Set<?> elements) {
                for (Object element : elements) if (element instanceof String name) strings.add(name);
            }
            return strings;
        }
    }

    /** {@code screen_on_push} false blocks only while the screen is on and unlocked. */
    public static boolean screenBlocks(boolean screenOnPush, boolean interactive, boolean locked) {
        return !screenOnPush && interactive && !locked;
    }
}
