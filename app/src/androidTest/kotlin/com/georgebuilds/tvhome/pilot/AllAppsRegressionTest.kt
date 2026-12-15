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
import com.georgebuilds.tvhome.core.HomeAppearance
import com.georgebuilds.tvhome.core.HomeColorMode
import com.georgebuilds.tvhome.core.HomeLayout
import com.georgebuilds.tvhome.core.HomeNavigation
import com.georgebuilds.tvhome.core.HomeProfile
import com.georgebuilds.tvhome.core.HomeTheme
import com.georgebuilds.tvhome.core.RailPosition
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
                if (focused.column != AllAppsColumn.APP) {
                    pressKey(screen, KeyEvent.KEYCODE_DPAD_LEFT)
                    waitOnUi("Could not step back to APP column") {
                        screen.currentFocus == AllAppsFocus(targetIndex, AllAppsColumn.APP)
                    }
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
            assertTrue(fixtureA in store.active().hidden)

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
}
