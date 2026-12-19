package com.georgebuilds.tvhome.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CatalogResolverTest {
    private val selfPkg = "com.georgebuilds.tvhome.pilot"

    @Test fun resolvesLeanbackPreferenceHybridSuppressionAndStandardDiscovery() {
        assertFalse(HomeProfile().defaultHidden(AppKind.LEANBACK))
        assertTrue(HomeProfile().defaultHidden(AppKind.STANDARD))

        val leanback = listOf(
            // Self package excluded
            CatalogCandidate("$selfPkg/$selfPkg.HomeScreen", selfPkg, exported = true, enabled = true),
            // Non-exported excluded
            CatalogCandidate("pkg.hidden/pkg.hidden.Tv", "pkg.hidden", exported = false, enabled = true),
            // Disabled excluded (must NOT suppress an enabled launcher activity in the same package)
            CatalogCandidate("pkg.fallback/pkg.fallback.Tv", "pkg.fallback", exported = true, enabled = false),
            // Multi-activity TV package keeps all distinct eligible activities
            CatalogCandidate("pkg.tv/pkg.tv.First", "pkg.tv", exported = true, enabled = true),
            CatalogCandidate("pkg.tv/pkg.tv.Second", "pkg.tv", exported = true, enabled = true),
            // Duplicate Leanback component key deduplicated
            CatalogCandidate("pkg.tv/pkg.tv.First", "pkg.tv", exported = true, enabled = true),
            // Hybrid package with TV entrypoint
            CatalogCandidate("pkg.hybrid/pkg.hybrid.TvMain", "pkg.hybrid", exported = true, enabled = true),
        )

        val launcher = listOf(
            // Self package excluded
            CatalogCandidate("$selfPkg/$selfPkg.HomeScreen", selfPkg, exported = true, enabled = true),
            // Non-exported excluded
            CatalogCandidate("pkg.std/pkg.std.Private", "pkg.std", exported = false, enabled = true),
            // Disabled excluded
            CatalogCandidate("pkg.std/pkg.std.Disabled", "pkg.std", exported = true, enabled = false),
            // Hybrid same-component and distinct-activity both suppressed by package-level Leanback preference
            CatalogCandidate("pkg.hybrid/pkg.hybrid.TvMain", "pkg.hybrid", exported = true, enabled = true),
            CatalogCandidate("pkg.hybrid/pkg.hybrid.PhoneMain", "pkg.hybrid", exported = true, enabled = true),
            // Disabled Leanback does not suppress enabled Launcher in same package
            CatalogCandidate("pkg.fallback/pkg.fallback.Phone", "pkg.fallback", exported = true, enabled = true),
            // Non-exported Leanback does not suppress enabled Launcher in same package
            CatalogCandidate("pkg.hidden/pkg.hidden.Phone", "pkg.hidden", exported = true, enabled = true),
            // Pure standard multi-activity app keeps distinct activities and deduplicates repeats
            CatalogCandidate("pkg.std/pkg.std.Main", "pkg.std", exported = true, enabled = true),
            CatalogCandidate("pkg.std/pkg.std.Secondary", "pkg.std", exported = true, enabled = true),
            CatalogCandidate("pkg.std/pkg.std.Main", "pkg.std", exported = true, enabled = true),
        )

        val resolved = CatalogResolver.resolve(selfPkg, leanback, launcher)
        assertEquals(
            listOf(
                ResolvedCatalogEntry("pkg.tv/pkg.tv.First", AppKind.LEANBACK),
                ResolvedCatalogEntry("pkg.tv/pkg.tv.Second", AppKind.LEANBACK),
                ResolvedCatalogEntry("pkg.hybrid/pkg.hybrid.TvMain", AppKind.LEANBACK),
                ResolvedCatalogEntry("pkg.fallback/pkg.fallback.Phone", AppKind.STANDARD),
                ResolvedCatalogEntry("pkg.hidden/pkg.hidden.Phone", AppKind.STANDARD),
                ResolvedCatalogEntry("pkg.std/pkg.std.Main", AppKind.STANDARD),
                ResolvedCatalogEntry("pkg.std/pkg.std.Secondary", AppKind.STANDARD),
            ),
            resolved,
        )
    }
}
