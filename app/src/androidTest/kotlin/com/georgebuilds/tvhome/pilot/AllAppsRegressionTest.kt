package com.georgebuilds.tvhome.pilot

import android.app.Activity
import android.content.Intent
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import com.georgebuilds.tvhome.core.AllAppsColumn
import com.georgebuilds.tvhome.core.AllAppsFocus
import com.georgebuilds.tvhome.core.AppKind
import com.georgebuilds.tvhome.core.HomeAppearance
import com.georgebuilds.tvhome.core.HomeColorMode
import com.georgebuilds.tvhome.core.HomeLayout
import com.georgebuilds.tvhome.core.HomeNavigation
import com.georgebuilds.tvhome.core.HomeProfile
import com.georgebuilds.tvhome.core.HomeTheme
import com.georgebuilds.tvhome.core.NewAppVisibility
import com.georgebuilds.tvhome.core.NewAppsPolicy
import com.georgebuilds.tvhome.core.RailPosition
import com.georgebuilds.tvhome.core.TargetResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class AllAppsRegressionTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val store get() = LayoutStore(context)
    private val fixtureA = "com.georgebuilds.tvhome.fixture/com.georgebuilds.tvhome.fixture.FixtureScreen"
    private val fixtureB = "com.georgebuilds.tvhome.fixture/com.georgebuilds.tvhome.fixture.SecondFixture"
    private val fixturePkg = "pkg:com.georgebuilds.tvhome.fixture"
    private val hybridAlias = "com.georgebuilds.tvhome.fixture/com.georgebuilds.tvhome.fixture.HybridLauncherFixture"
    private val sideloadFixture = "com.georgebuilds.tvhome.sideloadfixture/com.georgebuilds.tvhome.sideloadfixture.SideloadFixtureScreen"
    private val sideloadPkg = "pkg:com.georgebuilds.tvhome.sideloadfixture"

    private fun openHome(): HomeScreen = instrumentation.startActivitySync(
        Intent(context, HomeScreen::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    ) as HomeScreen

    private fun openAllApps(): AllAppsScreen = instrumentation.startActivitySync(
        Intent(context, AllAppsScreen::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    ) as AllAppsScreen

    private val HomeScreen.surface get() = findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as HomeView

    private fun waitOnUi(label: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 25000
        while (SystemClock.elapsedRealtime() < deadline) {
            var ready = false
            instrumentation.runOnMainSync { ready = condition() }
            if (ready) return
            SystemClock.sleep(50)
        }
        fail(label)
    }

    private fun waitOffUi(label: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 25000
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(50)
        }
        fail(label)
    }

    private fun pressKey(activity: Activity, keyCode: Int) {
        instrumentation.runOnMainSync {
            activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        }
    }

    private fun shell(command: String): String =
        android.os.ParcelFileDescriptor.AutoCloseInputStream(
            instrumentation.uiAutomation.executeShellCommand(command),
        ).bufferedReader().use { it.readText().trim() }

    private fun resetStore(profile: HomeProfile = HomeProfile()) {
        val current = store.active()
        if (current != profile) {
            assertEquals(LayoutStore.Result.SAVED, store.apply(current, profile))
        }
        // Clear any leftover undo snapshot by applying cleanly if needed.
        if (store.undoSnapshot() != null) {
            val active = store.active()
            assertEquals(LayoutStore.Result.SAVED, store.saveHidden(active, active.hidden, null))
        }
    }

    private fun seekAllAppsKey(screen: AllAppsScreen, componentKey: String): Int {
        waitOnUi("All apps did not load $componentKey") {
            !screen.isBusy && componentKey in screen.displayedComponentIds && screen.currentFocus != null
        }
        var targetIndex = -1
        instrumentation.runOnMainSync {
            targetIndex = screen.displayedComponentIds.indexOf(componentKey)
        }
        assertTrue("Expected $componentKey in All apps", targetIndex >= 0)
        for (attempt in 0..120) {
            var current: AllAppsFocus? = null
            instrumentation.runOnMainSync { current = screen.currentFocus }
            val focused = checkNotNull(current)
            if (focused.index == targetIndex) {
                var col = focused.column
                while (col != AllAppsColumn.APP) {
                    val prevCol = col
                    pressKey(screen, KeyEvent.KEYCODE_DPAD_LEFT)
                    waitOnUi("Could not step left from $prevCol") {
                        screen.currentFocus != null &&
                            screen.currentFocus?.index == targetIndex &&
                            screen.currentFocus?.column != prevCol
                    }
                    instrumentation.runOnMainSync { col = checkNotNull(screen.currentFocus).column }
                }
                return targetIndex
            }
            val key = if (focused.index < targetIndex) KeyEvent.KEYCODE_DPAD_DOWN else KeyEvent.KEYCODE_DPAD_UP
            pressKey(screen, key)
            val expectedIndex = if (focused.index < targetIndex) focused.index + 1 else focused.index - 1
            waitOnUi("All apps focus did not move to $expectedIndex") {
                screen.currentFocus?.index == expectedIndex
            }
        }
        fail("Could not reach $componentKey in All apps")
        return -1
    }

    @Test fun hideToggleUpdatesHomeVisibilityAndPreservesInstalledCatalog() {
        resetStore()
        val home = openHome()
        val monitor = instrumentation.addMonitor(AllAppsScreen::class.java.name, null, false)
        var allApps: AllAppsScreen? = null
        try {
            waitOnUi("Home did not load fixture") {
                fixtureA in home.installedComponentIds && fixtureA in home.visibleComponentIds
            }
            pressKey(home, KeyEvent.KEYCODE_DPAD_DOWN)
            waitOnUi("All apps rail button did not gain focus") {
                home.surface.focusedIndex == HomeNavigation.ALL_APPS
            }
            pressKey(home, KeyEvent.KEYCODE_DPAD_CENTER)
            allApps = monitor.waitForActivityWithTimeout(15000) as? AllAppsScreen
            assertNotNull("OK on All apps must open AllAppsScreen", allApps)
            val screen = checkNotNull(allApps)

            val index = seekAllAppsKey(screen, fixtureA)
            pressKey(screen, KeyEvent.KEYCODE_DPAD_RIGHT)
            waitOnUi("Visibility column did not gain focus") {
                screen.currentFocus == AllAppsFocus(index, AllAppsColumn.VISIBILITY)
            }
            pressKey(screen, KeyEvent.KEYCODE_DPAD_CENTER)
            waitOnUi("Hide announcement did not appear") {
                screen.findViewById<TextView>(R.id.all_apps_status).text.toString().contains("hidden from Home.")
            }
            assertTrue(fixturePkg in store.active().hidden)
            assertFalse(fixtureA in store.active().hidden)

            var refreshesBeforeReturn = 0
            instrumentation.runOnMainSync {
                refreshesBeforeReturn = home.completedRefreshCount
                screen.finish()
            }
            waitOnUi("Home did not refresh after hiding fixture") {
                home.completedRefreshCount > refreshesBeforeReturn &&
                    fixtureA !in home.visibleComponentIds &&
                    fixtureA in home.installedComponentIds &&
                    home.surface.focusedIndex == HomeNavigation.ALL_APPS
            }
        } finally {
            instrumentation.removeMonitor(monitor)
            instrumentation.runOnMainSync {
                allApps?.finish()
                home.finish()
            }
            resetStore()
        }
    }

    @Test fun launchHiddenFixtureFromAllAppsAndBackRestoresExactRowInAppColumn() {
        resetStore(HomeProfile(hidden = setOf(fixtureA)))
        val screen = openAllApps()
        try {
            val index = seekAllAppsKey(screen, fixtureA)
            pressKey(screen, KeyEvent.KEYCODE_DPAD_CENTER)
            val deadline = SystemClock.elapsedRealtime() + 20000
            while (SystemClock.elapsedRealtime() < deadline) {
                val windowDump = shell("dumpsys window")
                if (windowDump.contains("mCurrentFocus=") && windowDump.contains("com.georgebuilds.tvhome.fixture/")) {
                    break
                }
                SystemClock.sleep(150)
            }
            assertTrue(
                "Expected fixture window to gain focus",
                shell("dumpsys window").contains("com.georgebuilds.tvhome.fixture/"),
            )

            var refreshesBeforeBack = 0
            instrumentation.runOnMainSync { refreshesBeforeBack = screen.completedRefreshCount }
            shell("input keyevent KEYCODE_BACK")
            waitOnUi("Back from hidden fixture did not restore exact row in All apps APP column") {
                screen.completedRefreshCount > refreshesBeforeBack &&
                    screen.currentFocus == AllAppsFocus(index, AllAppsColumn.APP) &&
                    screen.displayedComponentIds.getOrNull(index) == fixtureA
            }
        } finally {
            instrumentation.runOnMainSync { screen.finish() }
            resetStore()
        }
    }

    @Test fun hidingAllInstalledAppsShowsCalmEmptyHomeCardAndKeepsRailFocus() {
        val installedIds = context.readApps().map { it.key }
        assertTrue("Expected installed TV apps for all-hidden test", installedIds.isNotEmpty())
        resetStore(HomeProfile(order = installedIds, hidden = installedIds.toSet()))

        // Verify HomeView renders empty-hidden card cleanly across all 4 themes x Dark/Light.
        val widthSpec = View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY)
        instrumentation.runOnMainSync {
            val view = HomeView(context)
            for (theme in HomeTheme.entries) {
                for (mode in HomeColorMode.entries) {
                    view.show(
                        apps = emptyList(),
                        appearance = HomeAppearance(
                            theme = theme,
                            colorMode = mode,
                            layout = if (mode == HomeColorMode.DARK) HomeLayout.GRID else HomeLayout.LIST,
                            railPosition = if (theme.ordinal % 2 == 0) RailPosition.LEFT else RailPosition.RIGHT,
                        ),
                        page = 0,
                        selected = HomeNavigation.ALL_APPS,
                        isMoving = false,
                        message = context.getString(R.string.home_all_hidden_hint),
                        installedCount = installedIds.size,
                        hiddenInstalledCount = installedIds.size,
                    )
                    view.measure(widthSpec, heightSpec)
                    view.layout(0, 0, 1920, 1080)
                    val card = view.findViewById<View>(R.id.home_all_hidden_card)
                    assertNotNull("$theme/$mode missing empty-hidden card", card)
                    assertEquals(View.VISIBLE, card.visibility)
                    assertFalse(card.isFocusable)
                }
            }
        }

        val home = openHome()
        try {
            waitOnUi("Home did not render all-hidden card") {
                home.visibleComponentIds.isEmpty() &&
                    home.installedComponentIds.isNotEmpty() &&
                    home.surface.findViewById<View>(R.id.home_all_hidden_card)?.visibility == View.VISIBLE
            }
            waitOnUi("Initial focus should stay on Device settings") {
                home.surface.focusedIndex == HomeNavigation.SETTINGS
            }
            // Pressing away from rail when zero apps are visible must stay in rail.
            pressKey(home, KeyEvent.KEYCODE_DPAD_RIGHT)
            waitOnUi("Right from Settings with empty Home must stay on Settings") {
                home.surface.focusedIndex == HomeNavigation.SETTINGS
            }
            pressKey(home, KeyEvent.KEYCODE_DPAD_DOWN)
            waitOnUi("Down from Settings must reach All apps") {
                home.surface.focusedIndex == HomeNavigation.ALL_APPS
            }
            pressKey(home, KeyEvent.KEYCODE_DPAD_RIGHT)
            waitOnUi("Right from All apps with empty Home must stay on All apps") {
                home.surface.focusedIndex == HomeNavigation.ALL_APPS
            }
        } finally {
            instrumentation.runOnMainSync { home.finish() }
            resetStore()
        }
    }

    @Test fun multiToggleSessionCollapsesUndoAndReturningToStartPreservesPriorUndo() {
        val priorImport = HomeProfile(order = listOf(fixtureA), appearance = HomeAppearance(HomeTheme.HEARTH))
        val sessionStart = HomeProfile(order = listOf(fixtureA, fixtureB))
        resetStore()
        assertEquals(LayoutStore.Result.SAVED, store.apply(HomeProfile(), priorImport))
        assertEquals(LayoutStore.Result.SAVED, store.apply(priorImport, sessionStart))
        assertEquals(priorImport, store.undoSnapshot())

        val screen = openAllApps()
        try {
            val indexA = seekAllAppsKey(screen, fixtureA)
            pressKey(screen, KeyEvent.KEYCODE_DPAD_RIGHT)
            waitOnUi("Focus did not enter Visibility on A") {
                screen.currentFocus == AllAppsFocus(indexA, AllAppsColumn.VISIBILITY)
            }
            pressKey(screen, KeyEvent.KEYCODE_DPAD_CENTER)
            waitOffUi("Fixture A was not hidden") { fixtureA in store.active().hidden }
            waitOnUi("All apps still busy after hiding A") { !screen.isBusy }
            assertEquals(sessionStart, store.undoSnapshot())

            val indexB = seekAllAppsKey(screen, fixtureB)
            pressKey(screen, KeyEvent.KEYCODE_DPAD_RIGHT)
            waitOnUi("Focus did not enter Visibility on B") {
                screen.currentFocus == AllAppsFocus(indexB, AllAppsColumn.VISIBILITY)
            }
            pressKey(screen, KeyEvent.KEYCODE_DPAD_CENTER)
            waitOffUi("Fixture B was not hidden") { setOf(fixtureA, fixtureB) == store.active().hidden }
            waitOnUi("All apps still busy after hiding B") { !screen.isBusy }
            assertEquals(sessionStart, store.undoSnapshot())

            // Toggle B back to On Home, then toggle A back to On Home -> restores priorImport Undo!
            pressKey(screen, KeyEvent.KEYCODE_DPAD_CENTER)
            waitOffUi("Fixture B was not shown again") { setOf(fixtureA) == store.active().hidden }
            waitOnUi("All apps still busy after showing B") { !screen.isBusy }
            assertEquals(sessionStart, store.undoSnapshot())

            val indexAAgain = seekAllAppsKey(screen, fixtureA)
            pressKey(screen, KeyEvent.KEYCODE_DPAD_RIGHT)
            waitOnUi("Focus did not enter Visibility on A again") {
                screen.currentFocus == AllAppsFocus(indexAAgain, AllAppsColumn.VISIBILITY)
            }
            pressKey(screen, KeyEvent.KEYCODE_DPAD_CENTER)
            waitOffUi("Returning to start did not restore prior Undo") {
                store.active() == sessionStart && store.undoSnapshot() == priorImport
            }
            waitOnUi("All apps still busy after showing A") { !screen.isBusy }

            // Now hide A again and verify one Undo restores sessionStart.
            pressKey(screen, KeyEvent.KEYCODE_DPAD_CENTER)
            waitOffUi("Fixture A was not re-hidden") { setOf(fixtureA) == store.active().hidden }
            waitOnUi("All apps still busy after re-hiding A") { !screen.isBusy }
            assertEquals(sessionStart, store.undoSnapshot())
            assertTrue(store.undo())
            assertEquals(sessionStart, store.active())
            assertEquals(null, store.undoSnapshot())
        } finally {
            instrumentation.runOnMainSync { screen.finish() }
            resetStore()
        }
    }

    @Test fun sideloadDiscoverySuppressesHybridAliasPromotesToHomeAndCollapsesUndo() {
        val catalog = context.readApps()
        val sideloadEntry = catalog.firstOrNull { it.key == sideloadFixture }
        assertNotNull("Expected sideload fixture in readApps()", sideloadEntry)
        assertEquals(AppKind.STANDARD, checkNotNull(sideloadEntry).appKind)
        assertEquals("com.georgebuilds.tvhome.sideloadfixture", sideloadEntry.appInfoPackageName)
        assertFalse("Hybrid phone alias must be suppressed when package has Leanback activity", catalog.any { it.key == hybridAlias })

        val sessionStart = HomeProfile(order = listOf(fixtureA, fixtureB))
        resetStore(sessionStart)

        val home = openHome()
        var screen: AllAppsScreen? = null
        try {
            waitOnUi("Home should exclude unpromoted standard app while keeping it installed") {
                fixtureA in home.visibleComponentIds &&
                    sideloadFixture in home.installedComponentIds &&
                    sideloadFixture !in home.visibleComponentIds &&
                    hybridAlias !in home.installedComponentIds
            }

            screen = openAllApps()
            val allApps = checkNotNull(screen)
            val index = seekAllAppsKey(allApps, sideloadFixture)

            // 3-column horizontal step: APP -> VISIBILITY -> APP_INFO
            pressKey(allApps, KeyEvent.KEYCODE_DPAD_RIGHT)
            waitOnUi("Did not step to VISIBILITY") {
                allApps.currentFocus == AllAppsFocus(index, AllAppsColumn.VISIBILITY)
            }
            pressKey(allApps, KeyEvent.KEYCODE_DPAD_RIGHT)
            waitOnUi("Did not step to APP_INFO") {
                allApps.currentFocus == AllAppsFocus(index, AllAppsColumn.APP_INFO)
            }

            // Vertical stickiness in APP_INFO column
            val adjacentKey = if (index > 0) KeyEvent.KEYCODE_DPAD_UP else KeyEvent.KEYCODE_DPAD_DOWN
            val adjacentIndex = if (index > 0) index - 1 else index + 1
            pressKey(allApps, adjacentKey)
            waitOnUi("APP_INFO column did not stay sticky vertically") {
                allApps.currentFocus == AllAppsFocus(adjacentIndex, AllAppsColumn.APP_INFO)
            }
            pressKey(allApps, if (index > 0) KeyEvent.KEYCODE_DPAD_DOWN else KeyEvent.KEYCODE_DPAD_UP)
            waitOnUi("Did not return to sideload row in APP_INFO") {
                allApps.currentFocus == AllAppsFocus(index, AllAppsColumn.APP_INFO)
            }

            // Step LEFT to VISIBILITY and promote sideloadFixture to Home
            pressKey(allApps, KeyEvent.KEYCODE_DPAD_LEFT)
            waitOnUi("Did not step back to VISIBILITY") {
                allApps.currentFocus == AllAppsFocus(index, AllAppsColumn.VISIBILITY)
            }
            pressKey(allApps, KeyEvent.KEYCODE_DPAD_CENTER)
            waitOffUi("Sideload fixture was not promoted into shown") {
                sideloadPkg in store.active().shown && sideloadFixture !in store.active().shown
            }
            waitOnUi("Shown announcement did not appear") {
                !allApps.isBusy && allApps.findViewById<TextView>(R.id.all_apps_status).text.toString().contains("shown on Home.")
            }

            // Also hide native TV fixtureA in the same visit; both collapse into one Undo snapshot
            val indexA = seekAllAppsKey(allApps, fixtureA)
            pressKey(allApps, KeyEvent.KEYCODE_DPAD_RIGHT)
            waitOnUi("Focus did not enter VISIBILITY on fixtureA") {
                allApps.currentFocus == AllAppsFocus(indexA, AllAppsColumn.VISIBILITY)
            }
            pressKey(allApps, KeyEvent.KEYCODE_DPAD_CENTER)
            waitOffUi("Fixture A was not hidden in same visit") {
                fixtureA in store.active().hidden && sideloadPkg in store.active().shown
            }
            waitOnUi("All apps still busy after hiding fixtureA") { !allApps.isBusy }
            assertEquals(sessionStart, store.undoSnapshot())

            var refreshesBeforeReturn = 0
            instrumentation.runOnMainSync {
                refreshesBeforeReturn = home.completedRefreshCount
                allApps.finish()
            }
            screen = null
            waitOnUi("Home did not show promoted standard app and hide fixtureA") {
                home.completedRefreshCount > refreshesBeforeReturn &&
                    sideloadFixture in home.visibleComponentIds &&
                    fixtureA !in home.visibleComponentIds
            }

            // Single Undo reverts both TV hide and Standard promote
            assertTrue(store.undo())
            assertEquals(sessionStart, store.active())
            assertEquals(null, store.undoSnapshot())
        } finally {
            instrumentation.runOnMainSync {
                screen?.finish()
                home.finish()
            }
            resetStore()
        }
    }

    @Test fun appInfoColumnAndMenuKeyOpenSystemAppInfoAndRestoreExactFocus() {
        resetStore(HomeProfile(order = listOf(fixtureA, sideloadFixture), shown = setOf(sideloadFixture)))

        fun waitForExternalAppInfo(label: String) {
            val deadline = SystemClock.elapsedRealtime() + 20000
            while (SystemClock.elapsedRealtime() < deadline) {
                val windowDump = shell("dumpsys window")
                val focusLine = windowDump.lineSequence().firstOrNull { "mCurrentFocus=" in it }.orEmpty()
                if (focusLine.isNotEmpty() &&
                    !focusLine.contains("com.georgebuilds.tvhome.pilot/") &&
                    !focusLine.contains("null")
                ) {
                    return
                }
                SystemClock.sleep(150)
            }
            fail(label)
        }

        val screen = openAllApps()
        var home: HomeScreen? = null
        try {
            val index = seekAllAppsKey(screen, sideloadFixture)
            pressKey(screen, KeyEvent.KEYCODE_DPAD_RIGHT)
            pressKey(screen, KeyEvent.KEYCODE_DPAD_RIGHT)
            waitOnUi("Did not focus APP_INFO column on sideload fixture") {
                screen.currentFocus == AllAppsFocus(index, AllAppsColumn.APP_INFO)
            }
            var refreshes = 0
            instrumentation.runOnMainSync { refreshes = screen.completedRefreshCount }
            pressKey(screen, KeyEvent.KEYCODE_DPAD_CENTER)
            waitForExternalAppInfo("Expected system App info to open from APP_INFO column")

            shell("input keyevent KEYCODE_BACK")
            waitOnUi("Back from App info did not restore exact APP_INFO focus") {
                screen.completedRefreshCount > refreshes &&
                    screen.currentFocus == AllAppsFocus(index, AllAppsColumn.APP_INFO) &&
                    screen.displayedComponentIds.getOrNull(index) == sideloadFixture
            }

            // Step to APP column and trigger KEYCODE_MENU; Back must restore APP column on the same row
            seekAllAppsKey(screen, sideloadFixture)
            instrumentation.runOnMainSync { refreshes = screen.completedRefreshCount }
            pressKey(screen, KeyEvent.KEYCODE_MENU)
            waitForExternalAppInfo("Expected system App info to open from All apps KEYCODE_MENU")

            shell("input keyevent KEYCODE_BACK")
            waitOnUi("Back from KEYCODE_MENU App info did not restore exact APP column focus") {
                screen.completedRefreshCount > refreshes &&
                    screen.currentFocus == AllAppsFocus(index, AllAppsColumn.APP) &&
                    screen.displayedComponentIds.getOrNull(index) == sideloadFixture
            }

            instrumentation.runOnMainSync { screen.finish() }

            // Also test KEYCODE_MENU from HomeScreen focused on sideloadFixture
            home = openHome()
            val homeActivity = checkNotNull(home)
            waitOnUi("Home did not load promoted sideload fixture") {
                sideloadFixture in homeActivity.visibleComponentIds
            }
            val targetIdx = homeActivity.visibleComponentIds.indexOf(sideloadFixture)
            instrumentation.runOnMainSync {
                homeActivity.surface.select(targetIdx)
            }
            waitOnUi("Home did not focus sideload fixture") {
                homeActivity.surface.focusedIndex == targetIdx
            }
            var homeRefreshes = 0
            instrumentation.runOnMainSync { homeRefreshes = homeActivity.completedRefreshCount }
            pressKey(homeActivity, KeyEvent.KEYCODE_MENU)
            waitForExternalAppInfo("Expected system App info to open from Home KEYCODE_MENU")

            shell("input keyevent KEYCODE_BACK")
            waitOnUi("Back from Home App info did not restore exact Home focus") {
                homeActivity.completedRefreshCount > homeRefreshes &&
                    homeActivity.surface.focusedIndex == targetIdx &&
                    homeActivity.visibleComponentIds.getOrNull(targetIdx) == sideloadFixture
            }
        } finally {
            instrumentation.runOnMainSync {
                screen.finish()
                home?.finish()
            }
            resetStore()
        }
    }

    @Test fun policyHiddenNewBadgeOnePressPromoteAndDeterministicPkgResolutionWorkEndToEnd() {
        val catalog = context.readApps()
        val entryA = catalog.firstOrNull { it.key == fixtureA }
        val entryB = catalog.firstOrNull { it.key == fixtureB }
        assertNotNull("Expected FixtureScreen in readApps()", entryA)
        assertNotNull("Expected SecondFixture in readApps()", entryB)
        assertEquals(AppKind.LEANBACK, checkNotNull(entryA).appKind)
        assertEquals(AppKind.LEANBACK, checkNotNull(entryB).appKind)
        assertEquals("com.georgebuilds.tvhome.fixture", entryA.owningPackageName)
        assertEquals("com.georgebuilds.tvhome.fixture", entryB.owningPackageName)

        // Deterministic alphabetical resolution against the dual-activity fixture package.
        val resolved = HomeProfile(order = listOf(fixturePkg)).resolvedKeys(catalog)
        assertEquals(fixtureA, resolved.canonical(fixturePkg))
        assertEquals(fixturePkg, TargetResolver.preferredKey(fixtureA, resolved))
        assertEquals(fixtureB, TargetResolver.preferredKey(fixtureB, resolved))

        val newAppsHideTv = HomeProfile(
            order = listOf(fixtureB),
            hidden = setOf(fixtureB),
            newApps = NewAppsPolicy(tv = NewAppVisibility.HIDE),
        )
        resetStore(newAppsHideTv)

        val home = openHome()
        var screen: AllAppsScreen? = null
        try {
            waitOnUi("Home should hide unpromoted TV apps when newApps.tv is hide") {
                fixtureA in home.installedComponentIds &&
                    fixtureA !in home.visibleComponentIds &&
                    fixtureB !in home.visibleComponentIds
            }

            screen = openAllApps()
            val allApps = checkNotNull(screen)

            // Must be called on the UI thread.
            fun rowCardDesc(componentKey: String): String {
                val idx = allApps.displayedComponentIds.indexOf(componentKey)
                val list = allApps.findViewById<ViewGroup>(R.id.all_apps_list)
                val rows = (0 until list.childCount).map { list.getChildAt(it) }.filterIsInstance<ViewGroup>()
                return rows[idx].getChildAt(0).contentDescription?.toString().orEmpty()
            }

            // fixtureA is hidden solely by newApps policy -> shows "New" badge/description;
            // fixtureB is explicitly in hidden -> does not show "New".
            val indexA = seekAllAppsKey(allApps, fixtureA)
            var descA = ""
            var descB = ""
            instrumentation.runOnMainSync {
                descA = rowCardDesc(fixtureA)
                descB = rowCardDesc(fixtureB)
            }
            assertEquals("${entryA.label} · New app", descA)
            assertEquals(entryB.label, descB)

            // One-press promote in VISIBILITY writes pkg: key in v4 and clears the New badge immediately.
            pressKey(allApps, KeyEvent.KEYCODE_DPAD_RIGHT)
            waitOnUi("Did not step to VISIBILITY on fixtureA") {
                allApps.currentFocus == AllAppsFocus(indexA, AllAppsColumn.VISIBILITY)
            }
            pressKey(allApps, KeyEvent.KEYCODE_DPAD_CENTER)
            waitOffUi("Promoting fixtureA in v4 did not write pkg: target into shown") {
                fixturePkg in store.active().shown && fixtureA !in store.active().shown
            }
            waitOnUi("New badge did not clear after promoting fixtureA") {
                !allApps.isBusy && rowCardDesc(fixtureA) == entryA.label
            }

            // Promoting fixtureB (second Leanback activity in same package) writes exact component key.
            val indexB = seekAllAppsKey(allApps, fixtureB)
            pressKey(allApps, KeyEvent.KEYCODE_DPAD_RIGHT)
            waitOnUi("Did not step to VISIBILITY on fixtureB") {
                allApps.currentFocus == AllAppsFocus(indexB, AllAppsColumn.VISIBILITY)
            }
            pressKey(allApps, KeyEvent.KEYCODE_DPAD_CENTER)
            waitOffUi("Promoting second activity fixtureB did not write exact key") {
                fixtureB in store.active().shown && fixtureB !in store.active().hidden
            }
            waitOnUi("All apps still busy after promoting fixtureB") { !allApps.isBusy }

            var refreshesBeforeReturn = 0
            instrumentation.runOnMainSync {
                refreshesBeforeReturn = home.completedRefreshCount
                allApps.finish()
            }
            screen = null
            waitOnUi("Home did not show promoted fixtureA and fixtureB") {
                home.completedRefreshCount > refreshesBeforeReturn &&
                    fixtureA in home.visibleComponentIds &&
                    fixtureB in home.visibleComponentIds
            }

            // Key-style preservation when hiding a pkg:-ordered app in All apps.
            resetStore(HomeProfile(order = listOf(fixturePkg, fixtureB)))
            screen = openAllApps()
            val allAppsPkg = checkNotNull(screen)
            val pkgIdx = seekAllAppsKey(allAppsPkg, fixtureA)
            pressKey(allAppsPkg, KeyEvent.KEYCODE_DPAD_RIGHT)
            waitOnUi("Did not step to VISIBILITY on pkg-ordered fixtureA") {
                allAppsPkg.currentFocus == AllAppsFocus(pkgIdx, AllAppsColumn.VISIBILITY)
            }
            pressKey(allAppsPkg, KeyEvent.KEYCODE_DPAD_CENTER)
            waitOffUi("Hiding pkg-ordered fixtureA did not preserve pkg: key") {
                fixturePkg in store.active().hidden && fixtureA !in store.active().hidden
            }
        } finally {
            instrumentation.runOnMainSync {
                screen?.finish()
                home.finish()
            }
            resetStore()
        }
    }
}
