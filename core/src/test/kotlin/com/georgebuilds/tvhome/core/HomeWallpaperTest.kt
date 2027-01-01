package com.georgebuilds.tvhome.core

import com.georgebuilds.tvhome.core.profilesync.ProfileSyncReconciler
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HomeWallpaperTest {
    private val wallpaper = HomeWallpaper("assets/wallpaper.webp")
    private val other = HomeWallpaper("assets/office.jpeg", 25)
    private val identity = DeviceIdentity("office", "fixture")
    private val home = HomeProfile(appearance = HomeAppearance(wallpaper = wallpaper))

    @Test fun contrastGuidanceUsesTheConfiguredDimmingBand() {
        for ((dimming, opacity) in listOf(0 to 100, 24 to 100, 25 to 90, 54 to 90, 55 to 40, 69 to 40)) {
            val backdrop = wallpaper.copy(dimPercent = dimming)
            assertTrue(backdrop.suggestsHigherCardContrast(opacity - 1), "$dimming / ${opacity - 1}")
            assertFalse(backdrop.suggestsHigherCardContrast(opacity), "$dimming / $opacity")
        }
        assertFalse(wallpaper.suggestsHigherCardContrast(60))
        assertFalse(wallpaper.copy(dimPercent = 70).suggestsHigherCardContrast(0))
        assertFalse(wallpaper.copy(dimPercent = 100).suggestsHigherCardContrast(0))
    }

    @Test fun deviceWallpaperCanInheritReplaceOrClearAndSurvivesExport() {
        val overlay = DeviceOverlay("office", DeviceMatch(tvName = "office"), ProfilePatch.EMPTY)
        val doc = FleetDocument(base = home, devices = listOf(overlay))
        assertEquals(wallpaper, FleetProfile.resolve(doc, identity).appearance.wallpaper)
        for ((choice, expected) in listOf(FieldPatch.Set(other) to other, FieldPatch.Clear to null)) {
            val configured = doc.copy(devices = listOf(overlay.copy(set = ProfilePatch(wallpaper = choice))))
            val parsed = ProfileJsonReader.read(LayoutProfileJson.encode(configured).inputStream()).toFleetDocument()
            assertEquals(configured, parsed)
            assertEquals(expected, FleetProfile.resolve(parsed, identity).appearance.wallpaper)
            assertEquals(wallpaper, FleetProfile.resolve(parsed, DeviceIdentity("other", "fixture")).appearance.wallpaper)
        }
    }

    @Test fun overrideCleanupPreservesOnlyDifferences() {
        val cleared = ProfilePatch(wallpaper = FieldPatch.Clear)
        val changed = ProfilePatch(wallpaper = FieldPatch.Set(other))
        val unchanged = ProfilePatch(wallpaper = FieldPatch.Set(wallpaper))
        assertNull(FleetProfile.apply(home, cleared).appearance.wallpaper)
        assertTrue(FleetProfile.prune(cleared, HomeProfile()).isEmpty)
        assertTrue(FleetProfile.prune(unchanged, home).isEmpty)
        assertEquals(cleared, FleetProfile.prune(cleared, home))
        assertEquals(changed, FleetProfile.prune(changed, home))
        assertEquals(cleared, FleetProfile.merge(changed, cleared))
        assertTrue(ProfileSyncReconciler.dropKeys(changed, setOf(ProfileKey.WALLPAPER)).isEmpty)
        assertContains(ProfileSyncReconciler.overlaySnippetJson(FleetDocument(), identity, changed)!!, "\"source\":\"assets/office.jpeg\"")
        assertContains(ProfileSyncReconciler.overlaySnippetJson(FleetDocument(), identity, cleared)!!, "\"wallpaper\":null")
    }

    @Test fun rejectsDuplicateKeysNonIntegerTokensAndScheduledWallpaper() {
        for (value in listOf(
            """{"source":"assets/a.png","source":"assets/b.png"}""",
            """{"source":"assets/a.png","dimPercent":55.0}""",
            """{"source":"assets/a.png","dimPercent":999999999999999}""",
            """{"source":"assets/a.png","dimPercent":5e1}""",
        )) {
            assertFailsWith<IllegalArgumentException> {
                ProfileJsonReader.read("""{"version":1,"appearance":{"wallpaper":$value}}""".byteInputStream())
            }
        }
        assertFailsWith<IllegalArgumentException> {
            ProfileJsonReader.read(
                """{"version":1,"schedule":[{"id":"night","from":"22:00","to":"23:00","set":{"wallpaper":{"source":"assets/a.png"}}}]}"""
                    .byteInputStream(),
            )
        }
    }
}
