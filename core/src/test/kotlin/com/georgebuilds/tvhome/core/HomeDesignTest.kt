package com.georgebuilds.tvhome.core

import kotlin.test.Test
import kotlin.test.assertEquals
import com.georgebuilds.tvhome.core.HomeDirection.*

class HomeDesignTest {
    @Test fun railStaysReachableAndRemembersTheApp() {
        val grid = HomeNavigation(8, HomeLayout.GRID)
        assertEquals(HomeNavigation.SETTINGS, grid.step(3, 3, LEFT))
        assertEquals(HomeNavigation.ALL_APPS, grid.step(HomeNavigation.SETTINGS, 3, DOWN))
        assertEquals(HomeNavigation.PROFILE, grid.step(HomeNavigation.ALL_APPS, 3, DOWN))
        assertEquals(HomeNavigation.PROFILE, grid.step(HomeNavigation.PROFILE, 3, DOWN))
        assertEquals(HomeNavigation.ALL_APPS, grid.step(HomeNavigation.PROFILE, 3, UP))
        assertEquals(HomeNavigation.SETTINGS, grid.step(HomeNavigation.ALL_APPS, 3, UP))
        assertEquals(HomeNavigation.SETTINGS, grid.step(HomeNavigation.SETTINGS, 3, LEFT))
        assertEquals(HomeNavigation.ALL_APPS, grid.step(HomeNavigation.ALL_APPS, 3, LEFT))
        assertEquals(HomeNavigation.PROFILE, grid.step(HomeNavigation.PROFILE, 3, LEFT))
        assertEquals(0, grid.step(HomeNavigation.PROFILE, -1, RIGHT))
        assertEquals(4, grid.step(HomeNavigation.SETTINGS, 4, RIGHT))
        assertEquals(4, grid.step(HomeNavigation.ALL_APPS, 4, RIGHT))
        assertEquals(7, grid.step(HomeNavigation.PROFILE, 20, RIGHT))
        val empty = HomeNavigation(0, HomeLayout.GRID)
        assertEquals(HomeNavigation.SETTINGS, empty.step(HomeNavigation.SETTINGS, 0, RIGHT))
        assertEquals(HomeNavigation.ALL_APPS, empty.step(HomeNavigation.ALL_APPS, 0, RIGHT))
        assertEquals(HomeNavigation.PROFILE, empty.step(HomeNavigation.PROFILE, 0, RIGHT))
    }

    @Test fun rightRailFollowsActualAppEdges() {
        val grid = HomeNavigation(8, HomeLayout.GRID, RailPosition.RIGHT)
        assertEquals(1, grid.step(0, 0, RIGHT))
        assertEquals(2, grid.step(1, 1, RIGHT))
        assertEquals(HomeNavigation.SETTINGS, grid.step(2, 2, RIGHT))
        assertEquals(HomeNavigation.SETTINGS, grid.step(7, 7, RIGHT))
        assertEquals(HomeNavigation.ALL_APPS, grid.step(HomeNavigation.SETTINGS, 7, DOWN))
        assertEquals(HomeNavigation.PROFILE, grid.step(HomeNavigation.ALL_APPS, 7, DOWN))
        assertEquals(HomeNavigation.ALL_APPS, grid.step(HomeNavigation.PROFILE, 7, UP))
        assertEquals(HomeNavigation.SETTINGS, grid.step(HomeNavigation.ALL_APPS, 7, UP))
        assertEquals(HomeNavigation.ALL_APPS, grid.step(HomeNavigation.ALL_APPS, 7, RIGHT))
        assertEquals(7, grid.step(HomeNavigation.ALL_APPS, 7, LEFT))
        assertEquals(7, grid.step(HomeNavigation.PROFILE, 7, LEFT))
        assertEquals(7, grid.move(7, RIGHT))
        val list = HomeNavigation(4, HomeLayout.LIST, RailPosition.RIGHT)
        assertEquals(HomeNavigation.SETTINGS, list.step(2, 2, RIGHT))
        assertEquals(2, list.step(HomeNavigation.SETTINGS, 2, LEFT))
        assertEquals(2, list.step(HomeNavigation.ALL_APPS, 2, LEFT))
        val emptyRight = HomeNavigation(0, HomeLayout.LIST, RailPosition.RIGHT)
        assertEquals(HomeNavigation.ALL_APPS, emptyRight.step(HomeNavigation.ALL_APPS, 0, LEFT))
    }

    @Test fun gridChangesPagesAndClampsShortRows() {
        val grid = HomeNavigation(8, HomeLayout.GRID)
        assertEquals(1, grid.step(2, 2, LEFT))
        assertEquals(0, grid.move(0, LEFT))
        assertEquals(1, grid.move(0, RIGHT))
        assertEquals(2, grid.move(2, RIGHT))
        assertEquals(7, grid.move(7, RIGHT))
        assertEquals(0, grid.move(0, UP))
        assertEquals(3, grid.move(6, UP))
        assertEquals(6, grid.move(3, DOWN))
        assertEquals(7, grid.move(5, DOWN))
        assertEquals(7, grid.move(7, DOWN))
        assertEquals(-1, grid.move(-1, DOWN))
        assertEquals(8, grid.move(8, UP))
    }

    @Test fun listUsesTheSameRailWithoutWrapping() {
        val list = HomeNavigation(9, HomeLayout.LIST)
        assertEquals(6, list.step(5, 5, DOWN))
        assertEquals(HomeNavigation.SETTINGS, list.step(5, 5, LEFT))
        assertEquals(5, list.step(5, 5, RIGHT))
        assertEquals(5, list.move(6, UP))
    }

    @Test fun v3CarriesPanelContractAndLegacyImportClearsIt() {
        val panel = HookPanel("office", "Office", PanelTemplate.AGENDA, "http://10.1.2.3/agenda", 90)
        val appearance = HomeAppearance(railPosition = RailPosition.RIGHT)
        val proposed = ProfileImport(emptyList(), appearance, listOf(panel)).propose(HomeProfile(), listOf("app"))
        val stored = proposed.panels.single()
        assertEquals("right", proposed.appearance.railPosition.value)
        assertEquals("office", stored.id)
        assertEquals("Office", stored.title)
        assertEquals("agenda", stored.template.value)
        assertEquals("http://10.1.2.3/agenda", stored.source)
        assertEquals(90, stored.refreshSeconds)
        assertEquals("chips", PanelTemplate.CHIPS.value)
        val legacy = ProfileImport(emptyList(), null).propose(proposed, listOf("app"))
        assertEquals("left", legacy.appearance.railPosition.value)
        assertEquals(emptyList(), legacy.panels)
    }

    @Test fun versionOneReordersWithoutChangingAppearanceOrAddingUnavailableIds() {
        val appearance = HomeAppearance(HomeTheme.HEARTH, HomeColorMode.LIGHT, HomeLayout.LIST)
        val active = HomeProfile(listOf("a", "temporarily-unavailable", "b"), appearance)
        val result = ProfileImport(listOf("missing", "b"), null).propose(active, listOf("a", "b", "new"))
        assertEquals(HomeProfile(listOf("b", "temporarily-unavailable", "a", "new"), appearance), result)
    }

    @Test fun versionTwoChangesAppearanceAndKeepsRequestedUnavailableIds() {
        val active = HomeProfile(listOf("a", "dormant", "restore"))
        val result = ProfileImport(listOf("restore", "future", "b"), HomeAppearance(HomeTheme.HEARTH, HomeColorMode.LIGHT))
            .propose(active, listOf("a", "b", "c"))
        assertEquals(listOf("restore", "dormant", "future", "b", "a", "c"), result.order)
        assertEquals("hearth", result.appearance.theme.value)
        assertEquals("light", result.appearance.colorMode.value)
        assertEquals("grid", result.appearance.layout.value)
        assertEquals("lumen", active.appearance.theme.value)
        assertEquals("dark", active.appearance.colorMode.value)
        assertEquals("list", HomeLayout.LIST.value)
    }

    @Test fun shippedThemesCycleInBothDirectionsAndModesToggle() {
        assertEquals(HomeTheme.HEARTH, HomeTheme.LUMEN.step(1))
        assertEquals(HomeTheme.GLADE, HomeTheme.HEARTH.step(1))
        assertEquals(HomeTheme.FILAMENT, HomeTheme.GLADE.step(1))
        assertEquals(HomeTheme.LUMEN, HomeTheme.FILAMENT.step(1))
        assertEquals(HomeTheme.FILAMENT, HomeTheme.LUMEN.step(-1))
        assertEquals(HomeTheme.GLADE, HomeTheme.FILAMENT.step(-1))
        assertEquals(HomeColorMode.LIGHT, HomeColorMode.DARK.toggled())
        assertEquals(HomeColorMode.DARK, HomeColorMode.LIGHT.toggled())
    }

    @Test fun setupCardNavigationEntersAndRestoresOriginAcrossLayouts() {
        val grid = HomeNavigation(8, HomeLayout.GRID)
        // Up from Device settings or top app row enters SETUP_PRIMARY only when card is visible.
        assertEquals(HomeNavigation.SETUP_PRIMARY, grid.step(HomeNavigation.SETTINGS, 0, UP, hasSetupCard = true))
        assertEquals(HomeNavigation.SETTINGS, grid.step(HomeNavigation.ALL_APPS, 0, UP, hasSetupCard = true))
        assertEquals(HomeNavigation.ALL_APPS, grid.step(HomeNavigation.PROFILE, 0, UP, hasSetupCard = true))
        assertEquals(HomeNavigation.SETUP_PRIMARY, grid.step(0, 0, UP, hasSetupCard = true))
        assertEquals(HomeNavigation.SETUP_PRIMARY, grid.step(2, 2, UP, hasSetupCard = true))
        // Second row and page 2 still move up within apps instead of jumping to card.
        assertEquals(0, grid.step(3, 3, UP, hasSetupCard = true))
        assertEquals(3, grid.step(6, 6, UP, hasSetupCard = true))
        // Without a setup card, Settings and top app row stay put on Up.
        assertEquals(HomeNavigation.SETTINGS, grid.step(HomeNavigation.SETTINGS, 0, UP, hasSetupCard = false))
        assertEquals(0, grid.step(0, 0, UP, hasSetupCard = false))
        // Within the setup card: Right -> Skip, Left -> Primary, Up stays put.
        assertEquals(HomeNavigation.SETUP_SKIP, grid.step(HomeNavigation.SETUP_PRIMARY, 0, RIGHT, hasSetupCard = true))
        assertEquals(HomeNavigation.SETUP_PRIMARY, grid.step(HomeNavigation.SETUP_PRIMARY, 0, LEFT, hasSetupCard = true))
        assertEquals(HomeNavigation.SETUP_PRIMARY, grid.step(HomeNavigation.SETUP_PRIMARY, 0, UP, hasSetupCard = true))
        assertEquals(HomeNavigation.SETUP_PRIMARY, grid.step(HomeNavigation.SETUP_SKIP, 0, LEFT, hasSetupCard = true))
        assertEquals(HomeNavigation.SETUP_SKIP, grid.step(HomeNavigation.SETUP_SKIP, 0, RIGHT, hasSetupCard = true))
        assertEquals(HomeNavigation.SETUP_SKIP, grid.step(HomeNavigation.SETUP_SKIP, 0, UP, hasSetupCard = true))
        // Down restores originating anchor or falls back to Device settings if app vanished.
        assertEquals(2, grid.step(HomeNavigation.SETUP_PRIMARY, 0, DOWN, hasSetupCard = true, cardOrigin = 2))
        assertEquals(2, grid.step(HomeNavigation.SETUP_SKIP, 0, DOWN, hasSetupCard = true, cardOrigin = 2))
        assertEquals(HomeNavigation.ALL_APPS, grid.step(HomeNavigation.SETUP_PRIMARY, 0, DOWN, hasSetupCard = true, cardOrigin = HomeNavigation.ALL_APPS))
        assertEquals(HomeNavigation.PROFILE, grid.step(HomeNavigation.SETUP_PRIMARY, 0, DOWN, hasSetupCard = true, cardOrigin = HomeNavigation.PROFILE))
        assertEquals(HomeNavigation.SETTINGS, grid.step(HomeNavigation.SETUP_PRIMARY, 0, DOWN, hasSetupCard = true, cardOrigin = HomeNavigation.SETTINGS))
        assertEquals(HomeNavigation.SETTINGS, grid.step(HomeNavigation.SETUP_SKIP, 0, DOWN, hasSetupCard = true, cardOrigin = 99))
        assertEquals(HomeNavigation.SETTINGS, grid.step(HomeNavigation.SETUP_PRIMARY, 0, DOWN, hasSetupCard = true, cardOrigin = -10))
    }

    @Test fun hiddenMaskFiltersVisibleAppsTogglesAndMergesAcrossVersions() {
        val profile = HomeProfile(
            order = listOf("a", "b", "c", "absent"),
            hidden = setOf("b", "absent"),
        )
        assertEquals(listOf("a", "c"), profile.visibleIds(listOf("a", "b", "c")))
        assertEquals(setOf("b", "absent", "c"), profile.toggleHidden("c"))
        assertEquals(setOf("absent"), profile.toggleHidden("b"))

        // Reordering visible Home apps via mergeOrder preserves hidden and unavailable slots in order.
        val reordered = ProfileImport(listOf("c", "a"), null).mergeOrder(profile, listOf("c", "a"))
        assertEquals(listOf("c", "b", "a", "absent"), reordered)

        // v1 import clears hidden even if caller passed a non-empty hidden list.
        val v1 = ProfileImport(listOf("c", "a"), null, hidden = listOf("a")).propose(profile, listOf("a", "b", "c"))
        assertEquals(emptySet(), v1.hidden)

        // v2 import clears hidden (v2 has no hidden entries).
        val v2 = ProfileImport(listOf("a", "b"), HomeAppearance(HomeTheme.HEARTH)).propose(profile, listOf("a", "b", "c"))
        assertEquals(emptySet(), v2.hidden)

        // v3 without hidden clears hidden; v3 with hidden overlapping order and unavailable IDs preserves both.
        val v3NoHidden = ProfileImport(listOf("a", "b", "c"), HomeAppearance()).propose(profile, listOf("a", "b", "c"))
        assertEquals(emptySet(), v3NoHidden.hidden)

        val v3WithHidden = ProfileImport(
            order = listOf("a", "b", "c"),
            appearance = HomeAppearance(),
            hidden = listOf("b", "missing"),
        ).propose(HomeProfile(), listOf("a", "b", "c"))
        assertEquals(listOf("a", "b", "c"), v3WithHidden.order)
        assertEquals(setOf("b", "missing"), v3WithHidden.hidden)
        assertEquals(listOf("a", "c"), v3WithHidden.visibleIds(listOf("a", "b", "c")))

        // Empty-Home state distinction.
        assertEquals(HomeEmptyState.NO_APPS_INSTALLED, HomeEmptyState.of(installedCount = 0, visibleCount = 0))
        assertEquals(HomeEmptyState.ALL_APPS_HIDDEN, HomeEmptyState.of(installedCount = 3, visibleCount = 0))
        assertEquals(HomeEmptyState.NONE, HomeEmptyState.of(installedCount = 3, visibleCount = 2))
    }

    @Test fun shownPromotionsAsymmetricDefaultsToggleAndMergeAcrossVersions() {
        // isVisible covers all 6 combinations (including default argument and defensive hidden precedence over shown)
        val mixed = HomeProfile(
            order = listOf("tvA", "tvB", "stdA", "stdB", "overlap", "absent"),
            hidden = setOf("tvB", "overlap"),
            shown = setOf("stdA", "overlap"),
        )
        assertEquals(true, mixed.isVisible("tvA"))
        assertEquals(false, mixed.isVisible("tvB"))
        assertEquals(false, mixed.isVisible("overlap", defaultHidden = false))
        assertEquals(false, mixed.isVisible("overlap", defaultHidden = true))
        assertEquals(true, mixed.isVisible("stdA", defaultHidden = true))
        assertEquals(false, mixed.isVisible("stdB", defaultHidden = true))

        // visibleIds with defaultHiddenIds
        assertEquals(
            listOf("tvA", "stdA"),
            mixed.visibleIds(
                orderedInstalledIds = listOf("tvA", "tvB", "stdA", "stdB", "overlap"),
                defaultHiddenIds = setOf("stdA", "stdB", "overlap"),
            ),
        )

        // toggleVisibility for standard apps adds/removes from shown and cleans hidden
        val promoted = mixed.toggleVisibility("stdB", defaultHidden = true)
        assertEquals(setOf("stdA", "overlap", "stdB"), promoted.shown)
        assertEquals(mixed.hidden, promoted.hidden)

        val unpromoted = promoted.toggleVisibility("stdA", defaultHidden = true)
        assertEquals(setOf("overlap", "stdB"), unpromoted.shown)
        assertEquals(mixed.hidden, unpromoted.hidden)

        // Toggling an overlapped standard entry promotes cleanly and clears hidden
        val fixedOverlapStd = mixed.toggleVisibility("overlap", defaultHidden = true)
        assertEquals(setOf("tvB"), fixedOverlapStd.hidden)
        assertEquals(setOf("stdA", "overlap"), fixedOverlapStd.shown)

        // toggleVisibility for native TV apps adds/removes from hidden and cleans shown
        val hiddenTv = mixed.toggleVisibility("tvA", defaultHidden = false)
        assertEquals(setOf("tvB", "overlap", "tvA"), hiddenTv.hidden)
        assertEquals(mixed.shown, hiddenTv.shown)

        val shownTv = hiddenTv.toggleVisibility("tvB", defaultHidden = false)
        assertEquals(setOf("overlap", "tvA"), shownTv.hidden)
        assertEquals(mixed.shown, shownTv.shown)

        val fixedOverlapTv = mixed.toggleVisibility("overlap", defaultHidden = false)
        assertEquals(setOf("tvB"), fixedOverlapTv.hidden)
        assertEquals(setOf("stdA"), fixedOverlapTv.shown)

        // Hold-OK mergeOrder preserves promoted standard app, hidden TV app, and unavailable slots
        val reordered = ProfileImport(listOf("stdA", "tvA"), null).mergeOrder(mixed, listOf("stdA", "tvA"))
        assertEquals(listOf("stdA", "tvB", "tvA", "stdB", "overlap", "absent"), reordered)

        // v1 import clears shown even if caller passed a non-empty shown list
        val v1 = ProfileImport(listOf("tvA", "stdA"), null, shown = listOf("stdA")).propose(mixed, listOf("tvA", "stdA"))
        assertEquals(emptySet(), v1.shown)

        // v2 import clears shown
        val v2 = ProfileImport(listOf("tvA", "stdA"), HomeAppearance(HomeTheme.HEARTH)).propose(mixed, listOf("tvA", "stdA"))
        assertEquals(emptySet(), v2.shown)

        // v3 with shown preserves both installed and unavailable promoted IDs
        val v3WithShown = ProfileImport(
            order = listOf("tvA", "stdA"),
            appearance = HomeAppearance(),
            shown = listOf("stdA", "missingStd"),
        ).propose(HomeProfile(), listOf("tvA", "stdA"))
        assertEquals(setOf("stdA", "missingStd"), v3WithShown.shown)
        assertEquals(listOf("tvA", "stdA"), v3WithShown.visibleIds(listOf("tvA", "stdA"), defaultHiddenIds = setOf("stdA")))
    }

    @Test fun labelsResolveDisplayNamesAndRespectVersionedImportsAndSessionUndo() {
        val hdmi1 = "input:com.oem/.Hdmi1/HW1"
        val hdmi2 = "input:com.oem/.Hdmi2/HW2"
        val absent = "input:com.oem/.Hdmi4/HW4"
        val labeled = HomeProfile(
            order = listOf(hdmi1, hdmi2),
            labels = mapOf(hdmi1 to "PS5", absent to "Retro"),
        )
        assertEquals("PS5", labeled.displayLabel(hdmi1, "HDMI 1"))
        assertEquals("HDMI 2", labeled.displayLabel(hdmi2, "HDMI 2"))

        // v1 import clears labels even if non-empty labels were supplied.
        val v1 = ProfileImport(
            order = listOf(hdmi2, hdmi1),
            appearance = null,
            labels = mapOf(hdmi1 to "ShouldClear"),
        ).propose(labeled, listOf(hdmi1, hdmi2))
        assertEquals(emptyMap(), v1.labels)

        // v3 import preserves available and unavailable labels.
        val v3 = ProfileImport(
            order = listOf(hdmi1, hdmi2),
            appearance = HomeAppearance(),
            labels = mapOf(hdmi1 to "PS5", absent to "Retro"),
        ).propose(HomeProfile(), listOf(hdmi1, hdmi2))
        assertEquals(mapOf(hdmi1 to "PS5", absent to "Retro"), v3.labels)

        // SessionUndo equality includes labels.
        val modified = labeled.copy(labels = mapOf(hdmi1 to "Console", absent to "Retro"))
        assertEquals(labeled, SessionUndo.undoTarget(labeled, null, modified))
        assertEquals(null, SessionUndo.undoTarget(labeled, null, labeled))
    }
}
