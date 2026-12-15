package com.georgebuilds.tvhome.pilot

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import com.georgebuilds.tvhome.core.HomeAppearance
import com.georgebuilds.tvhome.core.HomeColorMode
import com.georgebuilds.tvhome.core.HomeLayout
import com.georgebuilds.tvhome.core.HomeNavigation
import com.georgebuilds.tvhome.core.HomeProfile
import com.georgebuilds.tvhome.core.HomeResolution
import com.georgebuilds.tvhome.core.HomeRoleState
import com.georgebuilds.tvhome.core.HomeSetupCard
import com.georgebuilds.tvhome.core.HomeTheme
import com.georgebuilds.tvhome.core.HookPanel
import com.georgebuilds.tvhome.core.PanelPlacement
import com.georgebuilds.tvhome.core.PanelTemplate
import com.georgebuilds.tvhome.core.RailPosition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class HomeSetupRegressionTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    private fun openHome(): HomeScreen = instrumentation.startActivitySync(
        Intent(context, HomeScreen::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    ) as HomeScreen

    private val HomeScreen.surface get() = findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as HomeView

    private fun waitOnUi(label: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 20000
        while (SystemClock.elapsedRealtime() < deadline) {
            var ready = false
            instrumentation.runOnMainSync { ready = condition() }
            if (ready) return
            SystemClock.sleep(50)
        }
        fail(label)
    }

    private fun pressKey(home: HomeScreen, keyCode: Int) {
        instrumentation.runOnMainSync {
            home.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            home.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        }
    }

    @Test fun hideHomeSetupPrefIsIsolatedFromLayoutStoreAndExports() {
        val layoutName = "test-layout-" + UUID.randomUUID()
        val setupName = "test-setup-" + UUID.randomUUID()
        val layoutPrefs = context.getSharedPreferences(layoutName, Context.MODE_PRIVATE)
        val setupPrefsRaw = context.getSharedPreferences(setupName, Context.MODE_PRIVATE)
        val scoped = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(key: String, mode: Int) =
                if (key == HomeSetupPrefs.FILE_NAME) setupPrefsRaw else layoutPrefs
        }
        try {
            val setupPrefs = HomeSetupPrefs(scoped)
            val store = LayoutStore(scoped)
            assertFalse(setupPrefs.isHidden())
            setupPrefs.setHidden(true)
            assertTrue(setupPrefs.isHidden())

            val a = "example.tv/example.tv.First"
            val b = "example.tv/example.tv.Second"
            val next = HomeProfile(
                order = listOf(a, b),
                appearance = HomeAppearance(HomeTheme.HEARTH, HomeColorMode.LIGHT, HomeLayout.LIST),
            )
            assertEquals(LayoutStore.Result.SAVED, store.apply(HomeProfile(), next))
            assertEquals(LayoutStore.Result.SAVED, store.saveOrder(next, listOf(b, a)))
            val exported = LayoutProfile.encode(store.active()).toString(Charsets.UTF_8)
            assertFalse(exported.contains("hideHomeSetup"))
            assertFalse(exported.contains("homeButton"))
            assertTrue(setupPrefs.isHidden())

            assertEquals(LayoutStore.Result.SAVED, store.apply(store.active(), HomeProfile()))
            assertTrue(store.undo())
            assertTrue(setupPrefs.isHidden())
        } finally {
            for (name in listOf(layoutName, setupName)) {
                val file = File(context.applicationInfo.dataDir, "shared_prefs/$name.xml")
                file.deleteRecursively()
                File(file.path + ".bak").deleteRecursively()
                context.deleteSharedPreferences(name)
            }
        }
    }

    @Test fun homeViewRendersCardAcrossAllPalettesAndDefersForTwoTopPanels() {
        val sampleApps = (1..6).map { i -> Target("example.tv/example.tv.App$i", "App $i", Intent()) }
        val cardContent = HomeSetupCardContent(
            title = context.getString(R.string.home_setup_native_title),
            lines = listOf(context.getString(R.string.home_setup_native_body)),
            primaryLabel = context.getString(R.string.home_setup_native_action),
            skipLabel = context.getString(R.string.home_setup_skip),
        )
        val panels = listOf(
            HookPanel("p1", "Office agenda", PanelTemplate.AGENDA, "http://10.0.2.2/a", 60),
            HookPanel("p2", "Office status", PanelTemplate.CHIPS, "http://10.0.2.2/b", 60),
        )
        val widthSpec = View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY)

        instrumentation.runOnMainSync {
            val view = HomeView(context)
            for (theme in HomeTheme.entries) {
                for (mode in HomeColorMode.entries) {
                    val appearance = HomeAppearance(
                        theme = theme,
                        colorMode = mode,
                        layout = if (mode == HomeColorMode.DARK) HomeLayout.GRID else HomeLayout.LIST,
                        railPosition = if (theme.ordinal % 2 == 0) RailPosition.LEFT else RailPosition.RIGHT,
                    )
                    view.show(
                        apps = sampleApps,
                        appearance = appearance,
                        page = 0,
                        selected = HomeNavigation.SETUP_PRIMARY,
                        isMoving = false,
                        message = "Hint",
                        setupContent = cardContent,
                        setupDeferrable = true,
                    )
                    view.measure(widthSpec, heightSpec)
                    view.layout(0, 0, 1920, 1080)
                    assertEquals(View.VISIBLE, view.findViewById<View>(R.id.home_setup_card).visibility)
                    assertNotNull(view.findViewById<View>(R.id.home_setup_primary))
                    assertNotNull(view.findViewById<View>(R.id.home_setup_skip))
                    assertTrue(view.isSetupCardVisible)
                }
            }

            // Hidden in preview and reorder mode.
            view.show(sampleApps, HomeAppearance(), 0, 0, isMoving = true, message = "Moving", setupContent = cardContent)
            assertEquals(View.GONE, view.findViewById<View>(R.id.home_setup_card).visibility)
            view.show(sampleApps, HomeAppearance(), 0, 0, isMoving = false, message = "Preview", preview = true, setupContent = cardContent)
            assertEquals(View.GONE, view.findViewById<View>(R.id.home_setup_card).visibility)

            // Deferred automatically for two panels (both top-row and rail-stacked) without repeat requestLayout loops.
            for (placement in listOf(PanelPlacement.TOP, PanelPlacement.RAIL)) {
                view.show(
                    apps = sampleApps,
                    appearance = HomeAppearance(panelPlacement = placement),
                    page = 0,
                    selected = HomeNavigation.SETTINGS,
                    isMoving = false,
                    message = "Hint",
                    panels = panels,
                    setupContent = cardContent,
                    setupDeferrable = true,
                )
                view.measure(widthSpec, heightSpec)
                view.layout(0, 0, 1920, 1080)
                val card = view.findViewById<View>(R.id.home_setup_card)
                assertEquals(View.GONE, card.visibility)
                assertFalse(view.isSetupCardVisible)
                assertFalse(view.isLayoutRequested)
                // Re-measuring while deferred must keep GONE and never trigger another requestLayout pass.
                view.measure(widthSpec, heightSpec)
                assertEquals(View.GONE, card.visibility)
                assertFalse(view.isLayoutRequested)
            }

            // Tight vertical height also defers without flipping visibility or re-requesting layout on subsequent passes.
            val tightHeightSpec = View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY)
            view.show(
                apps = sampleApps,
                appearance = HomeAppearance(),
                page = 0,
                selected = HomeNavigation.SETTINGS,
                isMoving = false,
                message = "Hint",
                panels = emptyList(),
                setupContent = cardContent,
                setupDeferrable = true,
            )
            view.measure(widthSpec, tightHeightSpec)
            view.layout(0, 0, 1920, 320)
            val tightCard = view.findViewById<View>(R.id.home_setup_card)
            assertEquals(View.GONE, tightCard.visibility)
            assertFalse(view.isSetupCardVisible)
            assertFalse(view.isLayoutRequested)
            view.measure(widthSpec, tightHeightSpec)
            assertEquals(View.GONE, tightCard.visibility)
            assertFalse(view.isLayoutRequested)

            // One rail panel leaves full vertical room for the setup card.
            view.show(
                apps = sampleApps,
                appearance = HomeAppearance(panelPlacement = PanelPlacement.RAIL),
                page = 0,
                selected = HomeNavigation.SETTINGS,
                isMoving = false,
                message = "Hint",
                panels = panels.take(1),
                setupContent = cardContent,
                setupDeferrable = true,
            )
            view.measure(widthSpec, heightSpec)
            assertEquals(View.VISIBLE, view.findViewById<View>(R.id.home_setup_card).visibility)
            assertTrue(view.isSetupCardVisible)
        }
    }

    @Test fun homeScreenDpadNavigatesSetupCardBackDismissesAndSkipPersists() {
        val prefs = HomeSetupPrefs(context)
        prefs.setHidden(false)
        val competing = HomeSnapshot(
            resolution = HomeResolution.Other("com.example.stock/.Home", "TV Home", higherPriorityThanMirror = false),
            roleState = HomeRoleState.UNHELD,
            homeSettingsAvailable = true,
        )
        var home = openHome()
        try {
            instrumentation.runOnMainSync {
                home.homeSnapshotProvider = { competing }
                home.alternateSnapshotProvider = { AlternateRouteSnapshot() }
                home.refresh()
            }
            waitOnUi("setup card did not appear") {
                home.activeSetupCard is HomeSetupCard.NativeSelection &&
                    home.surface.findViewById<View>(R.id.home_setup_card).visibility == View.VISIBLE
            }
            // Initial focus stays on Device settings.
            waitOnUi("initial focus left Device settings") {
                home.surface.focusedIndex == HomeNavigation.SETTINGS
            }

            // Up -> Primary, Right -> Skip, Left -> Primary, Down -> Device settings.
            pressKey(home, KeyEvent.KEYCODE_DPAD_UP)
            waitOnUi("Up did not enter setup primary") { home.surface.focusedIndex == HomeNavigation.SETUP_PRIMARY }
            pressKey(home, KeyEvent.KEYCODE_DPAD_RIGHT)
            waitOnUi("Right did not enter Skip") { home.surface.focusedIndex == HomeNavigation.SETUP_SKIP }
            pressKey(home, KeyEvent.KEYCODE_DPAD_LEFT)
            waitOnUi("Left did not return to primary") { home.surface.focusedIndex == HomeNavigation.SETUP_PRIMARY }
            pressKey(home, KeyEvent.KEYCODE_DPAD_DOWN)
            waitOnUi("Down did not restore Device settings") { home.surface.focusedIndex == HomeNavigation.SETTINGS }

            // Back from card hides for this visit only (does not persist hideHomeSetup).
            pressKey(home, KeyEvent.KEYCODE_DPAD_UP)
            waitOnUi("Up did not re-enter primary") { home.surface.focusedIndex == HomeNavigation.SETUP_PRIMARY }
            instrumentation.runOnMainSync {
                @Suppress("DEPRECATION")
                home.onBackPressed()
            }
            waitOnUi("Back did not dismiss card and restore Device settings") {
                home.activeSetupCard == HomeSetupCard.None &&
                    home.surface.focusedIndex == HomeNavigation.SETTINGS
            }
            assertFalse(prefs.isHidden())

            // Relaunch shows card again; Skip persists hideHomeSetup and survives restart.
            instrumentation.runOnMainSync { home.finish() }
            home = openHome()
            instrumentation.runOnMainSync {
                home.homeSnapshotProvider = { competing }
                home.alternateSnapshotProvider = { AlternateRouteSnapshot() }
                home.refresh()
            }
            waitOnUi("setup card did not return on fresh visit") {
                home.activeSetupCard is HomeSetupCard.NativeSelection
            }
            pressKey(home, KeyEvent.KEYCODE_DPAD_UP)
            pressKey(home, KeyEvent.KEYCODE_DPAD_RIGHT)
            waitOnUi("Skip did not receive focus") { home.surface.focusedIndex == HomeNavigation.SETUP_SKIP }
            pressKey(home, KeyEvent.KEYCODE_DPAD_CENTER)
            waitOnUi("Skip did not hide card and restore Device settings") {
                home.activeSetupCard == HomeSetupCard.None &&
                    home.surface.focusedIndex == HomeNavigation.SETTINGS &&
                    prefs.isHidden()
            }

            // Restart honors persisted Skip.
            instrumentation.runOnMainSync { home.finish() }
            home = openHome()
            var beforeRefresh = 0
            instrumentation.runOnMainSync {
                beforeRefresh = home.completedRefreshCount
                home.homeSnapshotProvider = { competing }
                home.alternateSnapshotProvider = { AlternateRouteSnapshot() }
                home.refresh()
            }
            waitOnUi("persisted Skip refresh did not finish") {
                home.completedRefreshCount > beforeRefresh
            }
            waitOnUi("persisted Skip did not stay hidden") {
                home.activeSetupCard == HomeSetupCard.None &&
                    home.surface.focusedIndex == HomeNavigation.SETTINGS
            }

            // Mirror winner produces zero card even when hideHomeSetup is false.
            prefs.setHidden(false)
            instrumentation.runOnMainSync {
                beforeRefresh = home.completedRefreshCount
                home.homeSnapshotProvider = {
                    HomeSnapshot(HomeResolution.Mirror, HomeRoleState.UNAVAILABLE, homeSettingsAvailable = true)
                }
                home.refresh()
            }
            waitOnUi("Mirror winner refresh did not finish") {
                home.completedRefreshCount > beforeRefresh
            }
            waitOnUi("Mirror winner must not show setup card") {
                home.activeSetupCard == HomeSetupCard.None &&
                    home.surface.focusedIndex == HomeNavigation.SETTINGS
            }
        } finally {
            prefs.setHidden(false)
            instrumentation.runOnMainSync { home.finish() }
        }
    }

    @Test fun inFlightRefreshDoesNotOverwriteNewerSkipOrLiveBinding() {
        val prefs = HomeSetupPrefs(context)
        prefs.setHidden(false)
        val competing = HomeSnapshot(
            resolution = HomeResolution.Other("com.example.oem/.Home", "TV Home", higherPriorityThanMirror = true),
            roleState = HomeRoleState.UNHELD,
            homeSettingsAvailable = true,
        )
        val home = openHome()
        try {
            // Part 1: Live binding event arriving during an in-flight refresh must not revert to AlternateWaiting.
            val waitingEntered = CountDownLatch(1)
            val releaseWaiting = CountDownLatch(1)
            var beforeRefresh = 0
            instrumentation.runOnMainSync {
                beforeRefresh = home.completedRefreshCount
                home.homeSnapshotProvider = { competing }
                home.alternateSnapshotProvider = {
                    waitingEntered.countDown()
                    releaseWaiting.await(10, TimeUnit.SECONDS)
                    AlternateRouteSnapshot(supported = true, previouslyBound = false, enabled = true, bound = false)
                }
                home.refresh()
            }
            assertTrue("waiting refresh did not enter background probe", waitingEntered.await(10, TimeUnit.SECONDS))
            instrumentation.runOnMainSync {
                home.onAlternateRouteBindingChanged(bound = true)
            }
            releaseWaiting.countDown()
            waitOnUi("in-flight binding refresh did not complete") {
                home.completedRefreshCount > beforeRefresh
            }
            instrumentation.runOnMainSync {
                assertEquals(HomeSetupCard.None, home.activeSetupCard)
            }

            // Part 2: Explicit Skip arriving during an in-flight refresh must not be overwritten by stale hideHomeSetup=false.
            val skipEntered = CountDownLatch(1)
            val releaseSkip = CountDownLatch(1)
            instrumentation.runOnMainSync {
                home.homeSnapshotProvider = { competing }
                home.alternateSnapshotProvider = { AlternateRouteSnapshot() }
                home.refresh()
            }
            waitOnUi("card did not appear before Skip race test") {
                home.activeSetupCard is HomeSetupCard.NativeSelection
            }
            instrumentation.runOnMainSync {
                beforeRefresh = home.completedRefreshCount
                home.homeSnapshotProvider = {
                    skipEntered.countDown()
                    releaseSkip.await(10, TimeUnit.SECONDS)
                    competing
                }
                home.refresh()
            }
            assertTrue("skip refresh did not enter background probe", skipEntered.await(10, TimeUnit.SECONDS))
            pressKey(home, KeyEvent.KEYCODE_DPAD_UP)
            pressKey(home, KeyEvent.KEYCODE_DPAD_RIGHT)
            waitOnUi("Skip did not gain focus during in-flight refresh") {
                home.surface.focusedIndex == HomeNavigation.SETUP_SKIP
            }
            pressKey(home, KeyEvent.KEYCODE_DPAD_CENTER)
            waitOnUi("Skip did not persist before releasing refresh") { prefs.isHidden() }
            releaseSkip.countDown()
            waitOnUi("in-flight skip refresh did not complete") {
                home.completedRefreshCount > beforeRefresh
            }
            instrumentation.runOnMainSync {
                assertEquals(HomeSetupCard.None, home.activeSetupCard)
                assertTrue(prefs.isHidden())
            }
        } finally {
            prefs.setHidden(false)
            instrumentation.runOnMainSync { home.finish() }
        }
    }

    @Test fun readOnlyProbeRunsSafelyOnCurrentApiLevel() {
        val snapshot = context.probeHomeSnapshot()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            assertEquals(HomeRoleState.UNAVAILABLE, snapshot.roleState)
        }
        assertNotNull(snapshot.resolution)
    }
}
