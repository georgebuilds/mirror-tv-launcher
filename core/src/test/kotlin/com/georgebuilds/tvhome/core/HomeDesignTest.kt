package com.georgebuilds.tvhome.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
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

        // Crosses section page boundaries cleanly when a page has fewer than 6 items.
        val pages = listOf(
            HomePage("watch", "Watch", 0, 1, startIndex = 0, itemCount = 2),
            HomePage("inputs", "Inputs", 0, 1, startIndex = 2, itemCount = 4),
        )
        val sectioned = HomeNavigation(pages, HomeLayout.GRID)
        assertEquals(3, sectioned.move(1, DOWN))
        assertEquals(1, sectioned.move(4, UP))
        assertEquals(2, sectioned.move(5, UP))
        assertEquals(5, sectioned.move(2, DOWN))
        assertEquals(5, sectioned.move(4, DOWN))
        assertEquals(0, sectioned.move(2, UP))
    }

    @Test fun listUsesTheSameRailWithoutWrapping() {
        val list = HomeNavigation(9, HomeLayout.LIST)
        assertEquals(6, list.step(5, 5, DOWN))
        assertEquals(HomeNavigation.SETTINGS, list.step(5, 5, LEFT))
        assertEquals(5, list.step(5, 5, RIGHT))
        assertEquals(5, list.move(6, UP))
    }

    @Test fun importCarriesPanelsAppearanceAndRejectsCombinedOrderAndSections() {
        val panel = HookPanel("office", "Office", PanelTemplate.AGENDA, "http://10.1.2.3/agenda", 90)
        val appearance = HomeAppearance(railPosition = RailPosition.RIGHT)
        val proposed = ProfileImport(appearance = appearance, panels = listOf(panel)).propose(HomeProfile(), listOf("app"))
        val stored = proposed.panels.single()
        assertEquals("right", proposed.appearance.railPosition.value)
        assertEquals("office", stored.id)
        assertEquals("Office", stored.title)
        assertEquals("agenda", stored.template.value)
        assertEquals("http://10.1.2.3/agenda", stored.source)
        assertEquals(90, stored.refreshSeconds)
        assertEquals("chips", PanelTemplate.CHIPS.value)
        val cleared = ProfileImport().propose(proposed, listOf("app"))
        assertEquals("left", cleared.appearance.railPosition.value)
        assertEquals(emptyList(), cleared.panels)

        assertFailsWith<IllegalArgumentException> {
            HomeProfile(
                order = listOf("a/A"),
                sections = listOf(HomeSection("watch", "Watch", listOf("a/A"))),
            )
        }
    }

    @Test fun importChangesAppearanceAndKeepsRequestedUnavailableIds() {
        val active = HomeProfile(listOf("a", "dormant", "restore"))
        val result = ProfileImport(
            order = listOf("restore", "future", "b"),
            appearance = HomeAppearance(HomeTheme.HEARTH, HomeColorMode.LIGHT),
        ).propose(active, listOf("a", "b", "c"))
        assertEquals(listOf("restore", "dormant", "future", "b", "a", "c"), result.order)
        assertEquals("hearth", result.appearance.theme.value)
        assertEquals("light", result.appearance.colorMode.value)
        assertEquals("grid", result.appearance.layout.value)
        assertEquals("lumen", active.appearance.theme.value)
        assertEquals("dark", active.appearance.colorMode.value)
        assertEquals("list", HomeLayout.LIST.value)
        assertEquals(true, HomeAppearance.DEFAULT.isDefault)
        assertEquals(false, result.appearance.isDefault)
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
        assertEquals(HomeNavigation.SETUP_PRIMARY, grid.step(HomeNavigation.SETTINGS, 0, UP, hasSetupCard = true))
        assertEquals(HomeNavigation.SETTINGS, grid.step(HomeNavigation.ALL_APPS, 0, UP, hasSetupCard = true))
        assertEquals(HomeNavigation.ALL_APPS, grid.step(HomeNavigation.PROFILE, 0, UP, hasSetupCard = true))
        assertEquals(HomeNavigation.SETUP_PRIMARY, grid.step(0, 0, UP, hasSetupCard = true))
        assertEquals(HomeNavigation.SETUP_PRIMARY, grid.step(2, 2, UP, hasSetupCard = true))
        assertEquals(0, grid.step(3, 3, UP, hasSetupCard = true))
        assertEquals(3, grid.step(6, 6, UP, hasSetupCard = true))
        assertEquals(HomeNavigation.SETTINGS, grid.step(HomeNavigation.SETTINGS, 0, UP, hasSetupCard = false))
        assertEquals(0, grid.step(0, 0, UP, hasSetupCard = false))
        assertEquals(HomeNavigation.SETUP_SKIP, grid.step(HomeNavigation.SETUP_PRIMARY, 0, RIGHT, hasSetupCard = true))
        assertEquals(HomeNavigation.SETUP_PRIMARY, grid.step(HomeNavigation.SETUP_PRIMARY, 0, LEFT, hasSetupCard = true))
        assertEquals(HomeNavigation.SETUP_PRIMARY, grid.step(HomeNavigation.SETUP_PRIMARY, 0, UP, hasSetupCard = true))
        assertEquals(HomeNavigation.SETUP_PRIMARY, grid.step(HomeNavigation.SETUP_SKIP, 0, LEFT, hasSetupCard = true))
        assertEquals(HomeNavigation.SETUP_SKIP, grid.step(HomeNavigation.SETUP_SKIP, 0, RIGHT, hasSetupCard = true))
        assertEquals(HomeNavigation.SETUP_SKIP, grid.step(HomeNavigation.SETUP_SKIP, 0, UP, hasSetupCard = true))
        assertEquals(2, grid.step(HomeNavigation.SETUP_PRIMARY, 0, DOWN, hasSetupCard = true, cardOrigin = 2))
        assertEquals(2, grid.step(HomeNavigation.SETUP_SKIP, 0, DOWN, hasSetupCard = true, cardOrigin = 2))
        assertEquals(HomeNavigation.ALL_APPS, grid.step(HomeNavigation.SETUP_PRIMARY, 0, DOWN, hasSetupCard = true, cardOrigin = HomeNavigation.ALL_APPS))
        assertEquals(HomeNavigation.PROFILE, grid.step(HomeNavigation.SETUP_PRIMARY, 0, DOWN, hasSetupCard = true, cardOrigin = HomeNavigation.PROFILE))
        assertEquals(HomeNavigation.SETTINGS, grid.step(HomeNavigation.SETUP_PRIMARY, 0, DOWN, hasSetupCard = true, cardOrigin = HomeNavigation.SETTINGS))
        assertEquals(HomeNavigation.SETTINGS, grid.step(HomeNavigation.SETUP_SKIP, 0, DOWN, hasSetupCard = true, cardOrigin = 99))
        assertEquals(HomeNavigation.SETTINGS, grid.step(HomeNavigation.SETUP_PRIMARY, 0, DOWN, hasSetupCard = true, cardOrigin = -10))
    }

    @Test fun hiddenMaskFiltersVisibleAppsTogglesAndMerges() {
        val profile = HomeProfile(
            order = listOf("a", "b", "c", "absent"),
            hidden = setOf("b", "absent"),
        )
        assertEquals(listOf("a", "c"), profile.visibleIds(listOf("a", "b", "c")))
        assertEquals(setOf("b", "absent", "c"), profile.toggleHidden("c"))
        assertEquals(setOf("absent"), profile.toggleHidden("b"))

        val reordered = ProfileImport(order = listOf("c", "a")).mergeOrder(profile, listOf("c", "a"))
        assertEquals(listOf("c", "b", "a", "absent"), reordered)

        val noHidden = ProfileImport(order = listOf("a", "b", "c")).propose(profile, listOf("a", "b", "c"))
        assertEquals(emptySet(), noHidden.hidden)

        val withHidden = ProfileImport(
            order = listOf("a", "b", "c"),
            hidden = listOf("b", "missing"),
        ).propose(HomeProfile(), listOf("a", "b", "c"))
        assertEquals(listOf("a", "b", "c"), withHidden.order)
        assertEquals(setOf("b", "missing"), withHidden.hidden)
        assertEquals(listOf("a", "c"), withHidden.visibleIds(listOf("a", "b", "c")))

        assertEquals(HomeEmptyState.NO_APPS_INSTALLED, HomeEmptyState.of(installedCount = 0, visibleCount = 0))
        assertEquals(HomeEmptyState.ALL_APPS_HIDDEN, HomeEmptyState.of(installedCount = 3, visibleCount = 0))
        assertEquals(HomeEmptyState.NONE, HomeEmptyState.of(installedCount = 3, visibleCount = 2))
    }

    @Test fun shownPromotionsAsymmetricDefaultsToggleAndMerge() {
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

        assertEquals(
            listOf("tvA", "stdA"),
            mixed.visibleIds(
                orderedInstalledIds = listOf("tvA", "tvB", "stdA", "stdB", "overlap"),
                defaultHiddenIds = setOf("stdA", "stdB", "overlap"),
            ),
        )

        val promoted = mixed.toggleVisibility("stdB", defaultHidden = true)
        assertEquals(setOf("stdA", "overlap", "stdB"), promoted.shown)
        assertEquals(mixed.hidden, promoted.hidden)

        val unpromoted = promoted.toggleVisibility("stdA", defaultHidden = true)
        assertEquals(setOf("overlap", "stdB"), unpromoted.shown)
        assertEquals(mixed.hidden, unpromoted.hidden)

        val fixedOverlapStd = mixed.toggleVisibility("overlap", defaultHidden = true)
        assertEquals(setOf("tvB"), fixedOverlapStd.hidden)
        assertEquals(setOf("stdA", "overlap"), fixedOverlapStd.shown)

        val hiddenTv = mixed.toggleVisibility("tvA", defaultHidden = false)
        assertEquals(setOf("tvB", "overlap", "tvA"), hiddenTv.hidden)
        assertEquals(mixed.shown, hiddenTv.shown)

        val shownTv = hiddenTv.toggleVisibility("tvB", defaultHidden = false)
        assertEquals(setOf("overlap", "tvA"), shownTv.hidden)
        assertEquals(mixed.shown, shownTv.shown)

        val fixedOverlapTv = mixed.toggleVisibility("overlap", defaultHidden = false)
        assertEquals(setOf("tvB"), fixedOverlapTv.hidden)
        assertEquals(setOf("stdA"), fixedOverlapTv.shown)

        val reordered = ProfileImport(order = listOf("stdA", "tvA")).mergeOrder(mixed, listOf("stdA", "tvA"))
        assertEquals(listOf("stdA", "tvB", "tvA", "stdB", "overlap", "absent"), reordered)

        val withShown = ProfileImport(
            order = listOf("tvA", "stdA"),
            shown = listOf("stdA", "missingStd"),
        ).propose(HomeProfile(), listOf("tvA", "stdA"))
        assertEquals(setOf("stdA", "missingStd"), withShown.shown)
        assertEquals(listOf("tvA", "stdA"), withShown.visibleIds(listOf("tvA", "stdA"), defaultHiddenIds = setOf("stdA")))
    }

    @Test fun itemsResolveDisplayNamesAndRespectSessionUndo() {
        val hdmi1 = "input:com.oem/.Hdmi1/HW1"
        val hdmi2 = "input:com.oem/.Hdmi2/HW2"
        val absent = "input:com.oem/.Hdmi4/HW4"
        val labeled = HomeProfile(
            order = listOf(hdmi1, hdmi2),
            items = mapOf(hdmi1 to ItemConfig(label = "PS5"), absent to ItemConfig(label = "Retro")),
        )
        assertEquals("PS5", labeled.displayLabel(hdmi1, "HDMI 1"))
        assertEquals("HDMI 2", labeled.displayLabel(hdmi2, "HDMI 2"))

        val imported = ProfileImport(
            order = listOf(hdmi1, hdmi2),
            items = mapOf(hdmi1 to ItemConfig(label = "PS5"), absent to ItemConfig(label = "Retro")),
        ).propose(HomeProfile(), listOf(hdmi1, hdmi2))
        assertEquals(mapOf(hdmi1 to "PS5", absent to "Retro"), imported.labels)

        val modified = labeled.copy(items = mapOf(hdmi1 to ItemConfig(label = "Console"), absent to ItemConfig(label = "Retro")))
        assertEquals(labeled, SessionUndo.undoTarget(labeled, null, modified))
        assertEquals(null, SessionUndo.undoTarget(labeled, null, labeled))
    }
}
