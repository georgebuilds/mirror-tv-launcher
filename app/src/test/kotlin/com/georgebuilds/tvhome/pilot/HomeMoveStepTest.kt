package com.georgebuilds.tvhome.pilot

import com.georgebuilds.tvhome.core.HomePageLayout
import com.georgebuilds.tvhome.core.HomeProfile
import com.georgebuilds.tvhome.core.ProfileReviewOrder
import com.georgebuilds.tvhome.core.HomeSection
import com.georgebuilds.tvhome.core.HomeSections
import com.georgebuilds.tvhome.core.ItemConfig
import com.georgebuilds.tvhome.core.ResolvedKeys
import com.georgebuilds.tvhome.core.ThumbnailSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HomeMoveStepTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun flatModeMoveStepReordersTilesEvenWhenProfileOrderIsNonEmpty() {
        val active = HomeProfile(
            order = listOf("pkg:com.a", "pkg:com.b", "pkg:com.c"),
        )
        val initialApps = listOf("pkg:com.a", "pkg:com.b", "pkg:com.c")
        val initialLayout = HomeSections.buildPages(active, initialApps, { it }, ResolvedKeys.NONE)

        // Move index 0 ("pkg:com.a") to index 1. Previously rebuildPages(active, reordered)
        // invoked active.arrange(), snapping the list right back to ["pkg:com.a", "pkg:com.b", "pkg:com.c"].
        val step1 = applyHomeMoveStep(
            active = active,
            apps = initialLayout.visibleItems,
            pageLayout = initialLayout,
            movingSections = null,
            installedKeys = ResolvedKeys.NONE,
            from = 0,
            to = 1,
            keyOf = { it },
        )
        assertNull(step1.movingSections)
        assertEquals(listOf("pkg:com.b", "pkg:com.a", "pkg:com.c"), step1.pageLayout.visibleItems)
        assertEquals(1, step1.landedIndex)

        // Continue moving "pkg:com.a" from index 1 to index 2.
        val step2 = applyHomeMoveStep(
            active = active,
            apps = step1.pageLayout.visibleItems,
            pageLayout = step1.pageLayout,
            movingSections = null,
            installedKeys = ResolvedKeys.NONE,
            from = 1,
            to = 2,
            keyOf = { it },
        )
        assertEquals(listOf("pkg:com.b", "pkg:com.c", "pkg:com.a"), step2.pageLayout.visibleItems)
        assertEquals(2, step2.landedIndex)
    }

    @Test fun crossSectionMoveStepTracksActualLandedFocusIndex() {
        val sections = listOf(
            HomeSection("watch", "Watch", listOf("pkg:com.a")),
            HomeSection("games", "Games", listOf("pkg:com.b", "pkg:com.c")),
        )
        val active = HomeProfile(sections = sections)
        val apps = listOf("pkg:com.a", "pkg:com.b", "pkg:com.c", "pkg:com.extra")
        val layout = HomeSections.buildPages(active, apps, { it }, ResolvedKeys.NONE)
        // Layout visibleItems: [Watch: pkg:com.a (0)] [Games: pkg:com.b (1), pkg:com.c (2)] [More: pkg:com.extra (3)]
        assertEquals(listOf("pkg:com.a", "pkg:com.b", "pkg:com.c", "pkg:com.extra"), layout.visibleItems)

        // Move "pkg:com.a" (sole item in Watch, index 0) to "pkg:com.c" (index 2 in Games).
        // Watch becomes empty and is skipped; Games now holds [pkg:com.b, pkg:com.a, pkg:com.c] or [pkg:com.b, pkg:com.c, pkg:com.a].
        val step = applyHomeMoveStep(
            active = active,
            apps = layout.visibleItems,
            pageLayout = layout,
            movingSections = sections,
            installedKeys = ResolvedKeys.NONE,
            from = 0,
            to = 2,
            keyOf = { it },
        )
        val actualIndexOfMoved = step.pageLayout.visibleItems.indexOf("pkg:com.a")
        assertTrue(actualIndexOfMoved >= 0)
        assertEquals(actualIndexOfMoved, step.landedIndex)
        // Verify landedIndex matches movedKey even when section collapse shifted indices away from raw `to` (2).
        assertEquals("pkg:com.a", step.pageLayout.visibleItems[step.landedIndex])
    }

    @Test fun hasMissingRemoteThumbnailsRespectsSyncEnabledAndLocalPrefix() {
        val cache = ThumbnailCache(temp.newFolder("home-thumb-check"))
        val syncId = "github|api.github.com|o/r|main|p.json"
        val profile = HomeProfile(
            items = mapOf(
                "pkg:com.repo" to ItemConfig(thumbnail = ThumbnailSpec("assets/r.webp")),
                "pkg:com.local" to ItemConfig(thumbnail = ThumbnailSpec("local:0123456789abcdef")),
            ),
        )
        // When sync is paused, repo-relative assets are not missing/fetchable.
        assertFalse(hasMissingRemoteThumbnails(profile, syncId, syncEnabled = false, cache = cache))
        // When sync is enabled and uncached, reports missing.
        assertTrue(hasMissingRemoteThumbnails(profile, syncId, syncEnabled = true, cache = cache))
        // Once cached on disk, no longer missing.
        cache.putCached(
            cacheKey = ThumbnailCache.cacheKeyFor("assets/r.webp", syncId),
            webpBytes = "RIFFxxxxWEBPVP8 012345".toByteArray(),
        )
        assertFalse(hasMissingRemoteThumbnails(profile, syncId, syncEnabled = true, cache = cache))

        // LAN thumbnail reports missing even when sync is paused until cached.
        val lanProfile = HomeProfile(
            items = mapOf("input:hdmi/1" to ItemConfig(thumbnail = ThumbnailSpec("http://192.168.1.50/a.webp"))),
        )
        assertTrue(hasMissingRemoteThumbnails(lanProfile, null, syncEnabled = false, cache = cache))
        cache.putCached(
            cacheKey = ThumbnailCache.cacheKeyFor("http://192.168.1.50/a.webp", null),
            webpBytes = "RIFFxxxxWEBPVP8 012345".toByteArray(),
        )
        assertFalse(hasMissingRemoteThumbnails(lanProfile, null, syncEnabled = false, cache = cache))
    }

    @Test fun profileHelpersSupportSectionAwareTargetsAndLanThumbnailPermissionCheck() {
        val sectioned = HomeProfile(
            sections = listOf(
                HomeSection("watch", "Watch", listOf("pkg:com.a", "pkg:com.missing")),
                HomeSection("games", "Games", listOf("input:hdmi/1")),
            ),
        )
        assertEquals(listOf("pkg:com.a", "pkg:com.missing", "input:hdmi/1"), ProfileReviewOrder.effective(sectioned).targets)
        assertEquals(listOf("pkg:com.z"), ProfileReviewOrder.effective(HomeProfile(order = listOf("pkg:com.z"))).targets)

        assertFalse(HomeProfile().usesLocalNetwork())
        assertFalse(
            HomeProfile(
                items = mapOf(
                    "pkg:com.a" to ItemConfig(thumbnail = ThumbnailSpec("assets/a.webp")),
                    "pkg:com.b" to ItemConfig(thumbnail = ThumbnailSpec("local:0123456789abcdef")),
                ),
            ).usesLocalNetwork(),
        )
        assertTrue(
            HomeProfile(
                items = mapOf("input:hdmi/1" to ItemConfig(thumbnail = ThumbnailSpec("http://192.168.1.50/a.webp"))),
            ).usesLocalNetwork(),
        )
    }
}
