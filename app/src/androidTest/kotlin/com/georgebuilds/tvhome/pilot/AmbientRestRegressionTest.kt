package com.georgebuilds.tvhome.pilot

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import com.georgebuilds.tvhome.core.AmbientConfig
import com.georgebuilds.tvhome.core.AmbientController
import com.georgebuilds.tvhome.core.AmbientDrift
import com.georgebuilds.tvhome.core.AmbientState
import com.georgebuilds.tvhome.core.HomeAppearance
import com.georgebuilds.tvhome.core.HomeColorMode
import com.georgebuilds.tvhome.core.HomeFont
import com.georgebuilds.tvhome.core.HomeProfile
import com.georgebuilds.tvhome.core.HomeResolution
import com.georgebuilds.tvhome.core.HomeRoleState
import com.georgebuilds.tvhome.core.HomeTheme
import com.georgebuilds.tvhome.core.HookPanel
import com.georgebuilds.tvhome.core.PanelTemplate
import com.georgebuilds.tvhome.core.SchedulePatch
import com.georgebuilds.tvhome.core.ScheduleWindow
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import kotlin.math.abs

class AmbientRestRegressionTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val store get() = LayoutStore(context)
    private val fixtureKey = "com.georgebuilds.tvhome.fixture/com.georgebuilds.tvhome.fixture.FixtureScreen"
    private val fixtureActivity = "com.georgebuilds.tvhome.fixture.FixtureScreen"

    private class FakeClock(
        var elapsedMs: Long = 10_000L,
        var wallMs: Long = 1_765_800_000_000L, // exact minute boundary
    ) : HomeScreen.AmbientClock {
        override fun elapsedRealtimeMs(): Long = elapsedMs
        override fun currentTimeMillis(): Long = wallMs
    }

    private class FakeScheduler : HomeScreen.AmbientScheduler {
        val pending = linkedMapOf<Runnable, Long>()

        override fun postDelayed(runnable: Runnable, delayMs: Long) {
            pending[runnable] = delayMs
        }

        override fun removeCallbacks(runnable: Runnable) {
            pending.remove(runnable)
        }

        fun runNextWithDelay(expectedDelayMs: Long): Boolean {
            val entry = pending.entries.firstOrNull { it.value == expectedDelayMs } ?: return false
            pending.remove(entry.key)
            entry.key.run()
            return true
        }

        fun runFirst(): Runnable? {
            val entry = pending.entries.firstOrNull() ?: return null
            pending.remove(entry.key)
            entry.key.run()
            return entry.key
        }
    }

    private fun openHome(): HomeScreen = instrumentation.startActivitySync(
        Intent(context, HomeScreen::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    ) as HomeScreen

    private val HomeScreen.surface get() = findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as HomeView

    private fun waitOnUi(label: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 25_000
        while (SystemClock.elapsedRealtime() < deadline) {
            var ready = false
            instrumentation.runOnMainSync { ready = condition() }
            if (ready) return
            SystemClock.sleep(50)
        }
        fail(label)
    }

    private fun resetStore(profile: HomeProfile = HomeProfile()) {
        val current = store.active()
        if (current != profile) {
            assertEquals(LayoutStore.Result.SAVED, store.apply(current, profile))
        }
        if (store.undoSnapshot() != null) {
            val active = store.active()
            assertEquals(LayoutStore.Result.SAVED, store.saveAmbient(active, active.screenRest, null))
        }
    }

    private fun collectTexts(root: View): List<String> {
        val out = mutableListOf<String>()
        if (root is TextView && root.visibility == View.VISIBLE) {
            val text = root.text?.toString().orEmpty()
            if (text.isNotEmpty()) out += text
        }
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                out += collectTexts(root.getChildAt(i))
            }
        }
        return out
    }

    @Test fun scheduledThemeChangesTheRestTypefaceAndRebuildsHomeOnWake() {
        val boundary = ZonedDateTime.now().plusMinutes(3).withSecond(0).withNano(0)
        val from = boundary.hour * 60 + boundary.minute
        val profile = HomeProfile(
            order = listOf(fixtureKey),
            screenRest = AmbientConfig(showPanels = false),
            schedule = listOf(ScheduleWindow(
                "day", fromMinutes = from, toMinutes = (from + 60) % 1440,
                set = SchedulePatch(theme = HomeTheme.HEARTH, colorMode = HomeColorMode.LIGHT),
            )),
        )
        val imported = LayoutProfile.read(LayoutProfile.encode(profile).inputStream())
        resetStore(imported.toFleetDocument().base)
        val screen = openHome()
        try {
            waitOnUi("Home ready before the scheduled transition") { screen.completedRefreshCount > 0 }
            val clock = FakeClock(wallMs = boundary.minusMinutes(1).toInstant().toEpochMilli())
            val scheduler = FakeScheduler()
            instrumentation.runOnMainSync {
                assertEquals(HomeTheme.LUMEN, screen.surface.currentAppearance.theme)
                screen.ambientClock = clock
                screen.ambientScheduler = scheduler
                assertTrue(screen.enterAmbientManual())
                val restClock = screen.ambientOverlay.findViewById<TextView>(R.id.ambient_clock)
                assertSame(HomeTypography.regular(context, HomeFont.INTER), restClock.typeface)
                clock.wallMs += 60_000L
                clock.elapsedMs += 60_000L
                assertTrue(scheduler.runNextWithDelay(60_000L))
                assertEquals(Color.BLACK, (screen.ambientOverlay.background as ColorDrawable).color)
                assertSame(HomeTypography.regular(context, HomeFont.LITERATA), restClock.typeface)
                screen.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT))
                screen.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_RIGHT))
                assertFalse(screen.isAmbientResting)
                assertEquals(HomeTheme.HEARTH, screen.surface.currentAppearance.theme)
                assertEquals(HomeColorMode.LIGHT, screen.surface.currentAppearance.colorMode)
                assertEquals(HomeFont.LITERATA, screen.surface.currentAppearance.effectiveFont)
            }
        } finally {
            instrumentation.runOnMainSync { screen.finish() }
            resetStore()
        }
    }

    @Test fun manualRestSwallowsOkGestureRestoresFocusAndBlocksLaunchAndReorder() {
        resetStore(HomeProfile(order = listOf(fixtureKey)))
        val setupPrefs = HomeSetupPrefs(context)
        val priorHidden = setupPrefs.isHidden()
        setupPrefs.setHidden(false)
        val monitor = instrumentation.addMonitor(fixtureActivity, null, false)
        var home: HomeScreen? = null
        try {
            home = openHome()
            val screen = home
            instrumentation.runOnMainSync {
                screen.homeSnapshotProvider = {
                    HomeSnapshot(
                        resolution = HomeResolution.Other(
                            component = "com.example.stock/.Home",
                            label = "Stock Home",
                            higherPriorityThanMirror = false,
                        ),
                        roleState = HomeRoleState.UNHELD,
                        homeSettingsAvailable = true,
                    )
                }
                screen.refresh()
            }
            waitOnUi("fixture tile not loaded at slot 0 with setup card visible") {
                screen.completedRefreshCount > 0 &&
                    screen.visibleComponentIds.firstOrNull() == fixtureKey &&
                    screen.surface.isSetupCardVisible
            }
            instrumentation.runOnMainSync {
                screen.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT))
                screen.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_RIGHT))
            }
            waitOnUi("fixture tile did not gain focus") { screen.surface.focusedIndex == 0 }

            instrumentation.runOnMainSync {
                assertTrue(screen.enterAmbientManual())
                val content = screen.findViewById<ViewGroup>(android.R.id.content)
                assertTrue("child 0 must remain HomeView", content.getChildAt(0) is HomeView)
                assertTrue("child 1 must be AmbientGlanceView", content.getChildAt(1) is AmbientGlanceView)
                assertEquals(View.VISIBLE, screen.ambientOverlay.visibility)
                assertEquals(Color.BLACK, (screen.ambientOverlay.background as ColorDrawable).color)
                assertEquals(View.INVISIBLE, screen.surface.visibility)
                assertTrue((screen.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) != 0)
            }

            // Send full long-press style OK gesture (DOWN, repeat, UP) to wake.
            val now = SystemClock.uptimeMillis()
            instrumentation.runOnMainSync {
                assertTrue(screen.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER, 0)))
                assertTrue(screen.dispatchKeyEvent(KeyEvent(now, now + 400, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER, 1)))
                assertTrue(screen.dispatchKeyEvent(KeyEvent(now, now + 600, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER, 0)))
            }

            waitOnUi("ambient overlay did not hide on wake") {
                !screen.isAmbientResting && screen.ambientOverlay.visibility == View.GONE && screen.surface.visibility == View.VISIBLE
            }
            instrumentation.runOnMainSync {
                assertEquals(0, screen.surface.focusedIndex)
                assertTrue("Focused tile must hold actual View focus after wake", screen.currentFocus?.contentDescription == "TV Pilot Return Fixture")
                assertEquals(0, screen.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                val texts = collectTexts(screen.surface)
                assertFalse("Hold-OK move mode must not trigger on wake", texts.any { it.startsWith("Moving ") })
            }
            assertNull("Waking with OK must not launch the focused app", monitor.waitForActivityWithTimeout(800))
        } finally {
            instrumentation.removeMonitor(monitor)
            home?.let { instrumentation.runOnMainSync { it.finish() } }
            setupPrefs.setHidden(priorHidden)
            resetStore()
        }
    }

    @Test fun backKeyVolumePassThroughAndNewIntentWakeBehaveSafely() {
        resetStore(HomeProfile(order = listOf(fixtureKey)))
        var home: HomeScreen? = null
        try {
            home = openHome()
            val screen = home
            waitOnUi("home did not refresh") { screen.completedRefreshCount > 0 }
            instrumentation.runOnMainSync {
                screen.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT))
                screen.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_RIGHT))
            }
            waitOnUi("slot 0 focused") { screen.surface.focusedIndex == 0 }

            // Volume keys pass through without waking.
            instrumentation.runOnMainSync {
                assertTrue(screen.enterAmbientManual())
                screen.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP))
                screen.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_VOLUME_UP))
                screen.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_DOWN))
                screen.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_VOLUME_DOWN))
                assertTrue(screen.isAmbientResting)
                assertEquals(View.VISIBLE, screen.ambientOverlay.visibility)
            }

            // Back key wakes cleanly without finishing HomeScreen.
            instrumentation.runOnMainSync {
                assertTrue(screen.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)))
                assertTrue(screen.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK)))
            }
            waitOnUi("Back wake did not restore Home") {
                !screen.isAmbientResting && screen.ambientOverlay.visibility == View.GONE
            }
            instrumentation.runOnMainSync {
                assertFalse("Back wake must not finish HomeScreen", screen.isFinishing)
                assertEquals(0, screen.surface.focusedIndex)
            }

            // Physical Home (onNewIntent) wakes cleanly and preserves focus.
            instrumentation.runOnMainSync {
                assertTrue(screen.enterAmbientManual())
                assertTrue(screen.isAmbientResting)
                instrumentation.callActivityOnNewIntent(
                    screen,
                    Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
                )
            }
            waitOnUi("onNewIntent did not wake Home") {
                !screen.isAmbientResting && screen.ambientOverlay.visibility == View.GONE
            }
            instrumentation.runOnMainSync {
                assertEquals(0, screen.surface.focusedIndex)
            }
        } finally {
            home?.let { instrumentation.runOnMainSync { it.finish() } }
            resetStore()
        }
    }

    @Test fun idleTimeoutMoveModeGuardAndPauseLifecycleUseFakeClockAndScheduler() {
        resetStore(HomeProfile(order = listOf(fixtureKey), screenRest = AmbientConfig(idleMinutes = 5)))
        val profileMonitor = instrumentation.addMonitor(ProfileScreen::class.java.name, null, false)
        var openedProfile: Activity? = null
        var home: HomeScreen? = null
        try {
            home = openHome()
            val screen = home
            waitOnUi("home did not refresh with 5m ambient") {
                screen.completedRefreshCount > 0 && screen.visibleComponentIds.firstOrNull() == fixtureKey
            }
            val clock = FakeClock()
            val scheduler = FakeScheduler()
            instrumentation.runOnMainSync {
                screen.ambientClock = clock
                screen.ambientScheduler = scheduler
                screen.syncAmbientIdleTimer()
                assertEquals(listOf(300_000L), scheduler.pending.values.toList())
                assertTrue(scheduler.runNextWithDelay(300_000L))
                assertTrue(screen.isAmbientResting)
                assertTrue((screen.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) != 0)
            }

            // Wake and enter Hold-OK move mode: idle timer must be cancelled and blocked.
            instrumentation.runOnMainSync {
                screen.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT))
                screen.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_RIGHT))
                // Now awake on Device settings; move right to fixture at index 0.
                screen.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT))
                screen.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_RIGHT))
            }
            waitOnUi("focus on slot 0") { screen.surface.focusedIndex == 0 }
            instrumentation.runOnMainSync {
                assertEquals(listOf(300_000L), scheduler.pending.values.toList())
                screen.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER))
            }
            SystemClock.sleep(ViewConfiguration.getLongPressTimeout().toLong() + 200L)
            waitOnUi("move mode did not start and cancel idle timer") {
                scheduler.pending.isEmpty() && collectTexts(screen.surface).any { it.startsWith("Moving ") }
            }
            instrumentation.runOnMainSync {
                screen.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER))
                // Cancel move mode -> idle timer re-arms.
                @Suppress("DEPRECATION")
                screen.onBackPressed()
            }
            waitOnUi("idle timer did not re-arm after canceling move") {
                scheduler.pending.values.toList() == listOf(300_000L)
            }

            // Enter rest, then pause HomeScreen by launching ProfileScreen -> must exit rest and clear FLAG_KEEP_SCREEN_ON.
            instrumentation.runOnMainSync {
                assertTrue(scheduler.runNextWithDelay(300_000L))
                assertTrue(screen.isAmbientResting)
                screen.startActivity(Intent(screen, ProfileScreen::class.java))
            }
            openedProfile = profileMonitor.waitForActivityWithTimeout(10_000)
            assertTrue("ProfileScreen did not open to pause HomeScreen", openedProfile != null)
            waitOnUi("onPause must exit rest and clear FLAG_KEEP_SCREEN_ON") {
                !screen.isAmbientResting &&
                    (screen.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) == 0 &&
                    scheduler.pending.isEmpty()
            }
        } finally {
            instrumentation.removeMonitor(profileMonitor)
            instrumentation.runOnMainSync {
                openedProfile?.finish()
                home?.finish()
            }
            resetStore()
        }
    }

    @Test fun minuteDriftAndSixtyMinuteKeepScreenOnCeilingAndLightModeBlackCanvas() {
        resetStore(
            HomeProfile(
                order = listOf(fixtureKey),
                appearance = HomeAppearance(theme = HomeTheme.HEARTH, colorMode = HomeColorMode.LIGHT),
                screenRest = AmbientConfig(idleMinutes = 5, showClock = true, showPanels = false),
            ),
        )
        var home: HomeScreen? = null
        try {
            home = openHome()
            val screen = home
            waitOnUi("home did not refresh with Hearth Light") { screen.completedRefreshCount > 0 }
            val clock = FakeClock(elapsedMs = 1_000L, wallMs = 1_765_800_000_000L)
            val scheduler = FakeScheduler()
            instrumentation.runOnMainSync {
                screen.ambientClock = clock
                screen.ambientScheduler = scheduler
                assertTrue(screen.enterAmbientManual())
                assertEquals(Color.BLACK, (screen.ambientOverlay.background as ColorDrawable).color)
                val stage = screen.ambientOverlay.findViewById<View>(R.id.ambient_stage)
                val clockText = screen.ambientOverlay.findViewById<TextView>(R.id.ambient_clock).text.toString()
                assertEquals(0f, stage.translationX, 0.01f)
                assertEquals(0f, stage.translationY, 0.01f)
                assertEquals(listOf(60_000L), scheduler.pending.values.toList())

                // Advance 1 minute -> drift shifts within +-16dp and clock text updates.
                clock.elapsedMs += 60_000L
                clock.wallMs += 60_000L
                assertTrue(scheduler.runNextWithDelay(60_000L))
                val maxPx = AmbientDrift.MAX_OFFSET_DP * screen.resources.displayMetrics.density + 0.5f
                assertTrue(abs(stage.translationX) <= maxPx)
                assertTrue(abs(stage.translationY) <= maxPx)
                assertTrue(stage.translationX != 0f || stage.translationY != 0f)
                val nextClockText = screen.ambientOverlay.findViewById<TextView>(R.id.ambient_clock).text.toString()
                assertNotEquals(clockText, nextClockText)
                assertTrue((screen.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) != 0)

                // Advance to +60 minutes -> FLAG_KEEP_SCREEN_ON clears while overlay remains visible.
                clock.elapsedMs = 1_000L + AmbientController.MAX_KEEP_SCREEN_ON_MS
                clock.wallMs += AmbientController.MAX_KEEP_SCREEN_ON_MS
                assertTrue(scheduler.runNextWithDelay(60_000L))
                assertTrue(screen.isAmbientResting)
                assertEquals(View.VISIBLE, screen.ambientOverlay.visibility)
                assertEquals(0, screen.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        } finally {
            home?.let { instrumentation.runOnMainSync { it.finish() } }
            resetStore()
        }
    }

    @Test fun glanceRendersDimmedPanelsAndBlackoutHidesTwoSecondHint() {
        val agendaPanel = HookPanel("office-agenda", "Office agenda", PanelTemplate.AGENDA, "http://10.0.2.2/agenda", 60)
        val chipsPanel = HookPanel("office-status", "Office status", PanelTemplate.CHIPS, "http://10.0.2.2/chips", 60)

        // Direct AmbientGlanceView rendering verification for Agenda, Chips, Cached, and Unavailable.
        instrumentation.runOnMainSync {
            val view = AmbientGlanceView(context)
            val now = 1_765_800_000_000L
            val agendaContent = PanelContent(
                items = listOf(PanelItem.Agenda("09:30", "Design review", "Room 2")),
                saved = now - 60_000L,
                stale = true,
            )
            val chipsContent = PanelContent(
                items = listOf(
                    PanelItem.Chip("Living room", "21C", "good"),
                    PanelItem.Chip("NAS", "Alert", "attention"),
                ),
                saved = now,
                stale = false,
            )
            view.render(
                theme = HomeTheme.GLADE,
                config = AmbientConfig(idleMinutes = 10, showClock = true, showPanels = true),
                state = AmbientState(isResting = true, keepScreenOn = true),
                nowWallMs = now,
                panels = listOf(agendaPanel, chipsPanel),
                panelContents = mapOf(agendaPanel.id to agendaContent, chipsPanel.id to chipsContent),
            )
            val texts = collectTexts(view)
            assertTrue(texts.toString(), texts.contains("Office agenda"))
            assertTrue(texts.toString(), texts.any { it.startsWith("Cached ·") })
            assertTrue(texts.toString(), texts.contains("Design review"))
            assertTrue(texts.toString(), texts.contains("Office status"))
            assertTrue(texts.toString(), texts.contains("Living room"))
            assertTrue(texts.toString(), texts.contains("✓"))
            assertTrue(texts.toString(), texts.contains("!"))

            // Update panel to Unavailable (null).
            view.updatePanel(chipsPanel, null)
            val afterNull = collectTexts(view)
            assertTrue(afterNull.toString(), afterNull.contains("Unavailable"))
        }

        // Manual Blackout entry on HomeScreen shows 2s hint then hides it via single-shot callback,
        // and schedules zero minute ticks (only 60m keep-screen-on expiry + 2s hint).
        resetStore(
            HomeProfile(
                order = listOf(fixtureKey),
                screenRest = AmbientConfig(idleMinutes = 0, showClock = false, showPanels = false),
            ),
        )
        var home: HomeScreen? = null
        try {
            home = openHome()
            val screen = home
            waitOnUi("home did not refresh with Blackout") { screen.completedRefreshCount > 0 }
            val clock = FakeClock(elapsedMs = 5_000L)
            val scheduler = FakeScheduler()
            instrumentation.runOnMainSync {
                screen.ambientClock = clock
                screen.ambientScheduler = scheduler
                assertTrue(screen.enterAmbientManual())
                val hint = screen.ambientOverlay.findViewById<View>(R.id.ambient_blackout_hint)
                val stage = screen.ambientOverlay.findViewById<View>(R.id.ambient_stage)
                assertEquals(View.GONE, stage.visibility)
                assertEquals(View.VISIBLE, hint.visibility)
                assertEquals(
                    setOf(AmbientController.MAX_KEEP_SCREEN_ON_MS, AmbientController.BLACKOUT_HINT_MS),
                    scheduler.pending.values.toSet(),
                )

                assertTrue(scheduler.runNextWithDelay(AmbientController.BLACKOUT_HINT_MS))
                assertEquals(View.GONE, hint.visibility)
                assertFalse(screen.ambientState.showBlackoutHint)

                clock.elapsedMs = 5_000L + AmbientController.MAX_KEEP_SCREEN_ON_MS
                assertTrue(scheduler.runNextWithDelay(AmbientController.MAX_KEEP_SCREEN_ON_MS))
                assertEquals(0, screen.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                assertTrue(screen.isAmbientResting)
            }
        } finally {
            home?.let { instrumentation.runOnMainSync { it.finish() } }
            resetStore()
        }
    }
}
