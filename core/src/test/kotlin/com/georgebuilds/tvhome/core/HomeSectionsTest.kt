package com.georgebuilds.tvhome.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HomeSectionsTest {
    private val appA = "com.a/com.a.Main"
    private val appB = "com.b/com.b.Main"
    private val appC = "com.c/com.c.Main"
    private val appD = "com.d/com.d.Main"
    private val appE = "com.e/com.e.Main"
    private val appF = "com.f/com.f.Main"
    private val appG = "com.g/com.g.Main"
    private val hdmi1 = "input:com.oem/.Hdmi1/HW1"
    private val catalog = listOf(appA, appB, appC, appD, appE, appF, appG).map {
        ResolvedCatalogEntry(it, AppKind.LEANBACK)
    }
    private val keys = TargetResolver.resolve(emptyList(), catalog)

    @Test fun validatesSectionIdsTitlesDuplicatesAndStartFocus() {
        assertTrue(HomeSections.isValidSectionId("watch"))
        assertTrue(HomeSections.isValidSectionId("a1-b2"))
        assertFalse(HomeSections.isValidSectionId("Watch"))
        assertFalse(HomeSections.isValidSectionId(""))
        assertFalse(HomeSections.isValidSectionId("a" + "b".repeat(32)))

        assertEquals("Watch", HomeSections.sanitizeTitle("  Watch  "))
        assertNull(HomeSections.sanitizeTitle("   "))
        assertNull(HomeSections.sanitizeTitle("a".repeat(25)))
        assertNull(HomeSections.sanitizeTitle("bad\u0007title"))

        assertFailsWith<IllegalArgumentException> { HomeSection("Bad", "Watch", emptyList()) }
        assertFailsWith<IllegalArgumentException> { HomeSection("watch", "  Watch ", emptyList()) }
        assertFailsWith<IllegalArgumentException> { HomeSection("watch", "Watch", listOf(appA, appA)) }

        val sections = listOf(HomeSection("watch", "Watch", listOf("pkg:com.a")))
        assertTrue(HomeSections.isValidStartFocus("pkg:com.a", sections))
        assertTrue(HomeSections.isValidStartFocus("section:watch", sections))
        assertFalse(HomeSections.isValidStartFocus("section:missing", sections))
        assertFalse(HomeSections.isValidStartFocus("not-a-target", sections))
    }

    @Test fun buildsFlatAndSectionedPagesSkippingEmptySectionsAndPlacingMore() {
        assertEquals(emptyList(), HomeSections.flatPages(0))
        val flatProfile = HomeProfile(order = listOf(appB, appA))
        val flatLayout = HomeSections.buildPages(flatProfile, listOf(appA, appB, appC), { it }, keys)
        assertEquals(listOf(appB, appA, appC), flatLayout.visibleItems)
        assertEquals(1, flatLayout.pages.size)
        assertNull(flatLayout.pages[0].headerText)

        // Sectioned: 7 items in Watch -> 2 pages ("Watch 1/2", "Watch 2/2"), Empty section skipped,
        // exact key wins over pkg: key across sections, unnamed item placed in More at end or start.
        val watch = HomeSection(
            "watch",
            "Watch",
            listOf("pkg:com.a", "pkg:com.b", "pkg:com.c", "pkg:com.d", "pkg:com.e", "pkg:com.f", "pkg:com.g"),
            showLabels = false,
        )
        val empty = HomeSection("empty", "Empty", listOf("pkg:com.missing"))
        val exactWins = HomeSection("inputs", "Inputs", listOf(appA, hdmi1), showLabels = true)

        val profileEnd = HomeProfile(sections = listOf(watch, empty, exactWins))
        val all = listOf(appA, appB, appC, appD, appE, appF, appG, hdmi1, "com.extra/com.extra.Main")
        val layoutEnd = HomeSections.buildPages(profileEnd, all, { it }, keys)

        // appA claimed by exactWins (exact key wins over pkg:com.a in watch), so watch has b..g (6 items -> 1 page).
        assertEquals("Watch", layoutEnd.pages[0].headerText)
        assertEquals(6, layoutEnd.pages[0].itemCount)
        assertEquals(false, layoutEnd.pages[0].sectionShowLabels)
        assertEquals("Inputs", layoutEnd.pages[1].headerText)
        assertEquals(2, layoutEnd.pages[1].itemCount)
        assertEquals(true, layoutEnd.pages[1].sectionShowLabels)
        assertEquals("More", layoutEnd.pages[2].headerText)
        assertEquals(1, layoutEnd.pages[2].itemCount)
        assertNull(layoutEnd.pages[2].sectionId)

        // Multi-page section formatting and More at START.
        val bigWatch = HomeSection("watch", "Watch", listOf(appA, appB, appC, appD, appE, appF, appG))
        val profileStart = HomeProfile(
            sections = listOf(bigWatch),
            newApps = NewAppsPolicy(position = NewAppPosition.START),
        )
        val layoutStart = HomeSections.buildPages(profileStart, all, { it }, keys)
        assertEquals("More", layoutStart.pages[0].headerText)
        assertEquals("Watch 1/2", layoutStart.pages[1].headerText)
        assertEquals("Watch 2/2", layoutStart.pages[2].headerText)
        assertEquals(0, HomeSections.pageIndexOf(layoutStart.pages, 0))
        assertEquals(1, HomeSections.pageIndexOf(layoutStart.pages, 2))
        assertEquals(2, HomeSections.pageIndexOf(layoutStart.pages, 8))
        assertEquals(0, HomeSections.pageIndexOf(layoutStart.pages, -1))
        assertEquals(0, HomeSections.pageIndexOf(layoutStart.pages, 999))

        // Default keys parameter path.
        val defaultKeysLayout = HomeSections.buildPages(HomeProfile(sections = listOf(bigWatch)), listOf(appA, appB), { it })
        assertEquals(listOf(appA, appB), defaultKeysLayout.visibleItems)
        assertEquals(0, HomeSections.resolveStartFocus("section:watch", defaultKeysLayout.visibleItems, defaultKeysLayout.pages))
        assertEquals(listOf(HomeSection("watch", "Watch", listOf(appB, appA, appC, appD, appE, appF, appG))), HomeSections.moveVisibleItem(listOf(bigWatch), defaultKeysLayout.visibleItems, defaultKeysLayout.pages, 0, 1))

        // No unnamed items -> no More page.
        val noExtra = HomeSections.buildPages(profileStart, listOf(appA, appB), { it }, keys)
        assertEquals(1, noExtra.pages.size)
        assertEquals("Watch", noExtra.pages[0].headerText)

        // changesOrder detects section changes.
        assertTrue(profileStart.changesOrder(profileEnd, all, keys))
        assertFalse(profileStart.changesOrder(profileStart, all, keys))
        assertTrue(flatProfile.changesOrder(profileStart, all, keys))
    }

    @Test fun resolvesStartFocusForSectionsTargetsAndFallbacks() {
        val watch = HomeSection("watch", "Watch", listOf("pkg:com.a", "pkg:com.b"))
        val inputs = HomeSection("inputs", "Inputs", listOf(hdmi1))
        val profile = HomeProfile(sections = listOf(watch, inputs))
        val layout = HomeSections.buildPages(profile, listOf(appA, appB, hdmi1), { it }, keys)

        assertNull(HomeSections.resolveStartFocus(null, layout.visibleItems, layout.pages, keys))
        assertNull(HomeSections.resolveStartFocus("section:watch", emptyList(), emptyList(), keys))
        assertEquals(0, HomeSections.resolveStartFocus("section:watch", layout.visibleItems, layout.pages, keys))
        assertEquals(2, HomeSections.resolveStartFocus("section:inputs", layout.visibleItems, layout.pages, keys))
        assertNull(HomeSections.resolveStartFocus("section:missing", layout.visibleItems, layout.pages, keys))
        assertEquals(1, HomeSections.resolveStartFocus(appB, layout.visibleItems, layout.pages, keys))
        assertEquals(1, HomeSections.resolveStartFocus("pkg:com.b", layout.visibleItems, layout.pages, keys))
        assertNull(HomeSections.resolveStartFocus("pkg:com.missing", layout.visibleItems, layout.pages, keys))
    }

    @Test fun moveVisibleItemReordersWithinAndAcrossSectionsPreservingHiddenSlots() {
        val watch = HomeSection("watch", "Watch", listOf("pkg:com.missing", "pkg:com.a", "pkg:com.b", appB))
        val inputs = HomeSection("inputs", "Inputs", listOf(hdmi1))
        val profile = HomeProfile(sections = listOf(watch, inputs))
        val all = listOf(appA, appB, hdmi1, appC)
        val layout = HomeSections.buildPages(profile, all, { it }, keys)
        // Visible order: [appA, appB] (watch), [hdmi1] (inputs), [appC] (More)
        assertEquals(listOf(appA, appB, hdmi1, appC), layout.visibleItems)

        // No-op out of bounds or same index.
        assertEquals(profile.sections, HomeSections.moveVisibleItem(profile.sections, layout.visibleItems, layout.pages, -1, 0, keys))
        assertEquals(profile.sections, HomeSections.moveVisibleItem(profile.sections, layout.visibleItems, layout.pages, 99, 0, keys))
        assertEquals(profile.sections, HomeSections.moveVisibleItem(profile.sections, layout.visibleItems, layout.pages, 0, -1, keys))
        assertEquals(profile.sections, HomeSections.moveVisibleItem(profile.sections, layout.visibleItems, layout.pages, 0, 99, keys))
        assertEquals(profile.sections, HomeSections.moveVisibleItem(profile.sections, layout.visibleItems, layout.pages, 1, 1, keys))

        // Section with no visible items stays untouched during a move.
        val withEmptySection = listOf(watch, HomeSection("ghost", "Ghost", listOf("pkg:com.absent")), inputs)
        val movedWithGhost = HomeSections.moveVisibleItem(withEmptySection, layout.visibleItems, layout.pages, 0, 1, keys)
        assertEquals(listOf("pkg:com.absent"), movedWithGhost[1].items)

        // Within same section: swap appA and appB, keeping pkg:com.missing in place.
        val swapped = HomeSections.moveVisibleItem(profile.sections, layout.visibleItems, layout.pages, 0, 1, keys)
        assertEquals(listOf("pkg:com.missing", "pkg:com.b", "pkg:com.a"), swapped[0].items)

        // Cross-section: move appA from watch into inputs (index 2).
        val crossed = HomeSections.moveVisibleItem(profile.sections, layout.visibleItems, layout.pages, 0, 2, keys)
        assertEquals(listOf("pkg:com.missing", "pkg:com.b"), crossed[0].items)
        assertEquals(listOf("pkg:com.a", hdmi1), crossed[1].items)

        // Move from watch into More (index 3) removes from watch.
        val toMore = HomeSections.moveVisibleItem(profile.sections, layout.visibleItems, layout.pages, 0, 3, keys)
        assertEquals(listOf("pkg:com.missing", "pkg:com.b"), toMore[0].items)

        // Move from More (index 3) into multi-page section (also exercises multi-page offset loop).
        val bigWatch = HomeSection("watch", "Watch", listOf(appA, appB, appC, appD, appE, appF, appG))
        val bigLayout = HomeSections.buildPages(HomeProfile(sections = listOf(bigWatch)), listOf(appA, appB, appC, appD, appE, appF, appG, hdmi1), { it }, keys)
        val movedToPage2 = HomeSections.moveVisibleItem(listOf(bigWatch), bigLayout.visibleItems, bigLayout.pages, 7, 6, keys)
        assertTrue(hdmi1 in movedToPage2[0].items)
    }
}
