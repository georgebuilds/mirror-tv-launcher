package com.georgebuilds.tvhome.pilot

import android.app.Activity
import android.content.Intent
import android.os.SystemClock
import android.view.KeyEvent
import android.view.ViewGroup
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class LauncherRegressionTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    private fun openHome(): HomeScreen = instrumentation.startActivitySync(
        Intent(context, HomeScreen::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    ) as HomeScreen

    private val HomeScreen.surface get() = findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as HomeView

    private fun waitOnUi(label: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 45000
        while (SystemClock.elapsedRealtime() < deadline) {
            var ready = false
            instrumentation.runOnMainSync { ready = condition() }
            if (ready) return
            SystemClock.sleep(50)
        }
        fail(label)
    }

    @Test fun foregroundHomeReflectsPackageRemovalAndReturn() {
        val fixture = "com.georgebuilds.tvhome.fixture"
        val home = openHome()
        fun hasFixture() = home.installedComponentIds.any { it.startsWith("$fixture/") }
        fun shell(command: String) =
            android.os.ParcelFileDescriptor.AutoCloseInputStream(
                instrumentation.uiAutomation.executeShellCommand(command)
            ).bufferedReader().use { it.readText().trim() }
        val userId = shell("am get-current-user").toInt()
        fun changeState(command: String) = shell("pm $command --user $userId $fixture")
        try {
            waitOnUi("install the test fixture first") { hasFixture() }
            val result = changeState("disable-user")
            assertTrue(result, result.contains("disabled-user"))
            waitOnUi("removed app still listed on foreground Home") { !hasFixture() }
            val restored = changeState("default-state")
            assertTrue(restored, restored.contains("default"))
            waitOnUi("re-enabled app missing on foreground Home") { hasFixture() }
            assertTrue(home.hasWindowFocus())
        } finally {
            changeState("default-state")
            instrumentation.runOnMainSync { home.finish() }
        }
    }

    @Test fun refreshKeepsShortOkOnTheSameComponent() {
        val home = openHome()
        val monitor = instrumentation.addMonitor(ProfileScreen::class.java.name, null, false)
        var opened: Activity? = null
        try {
            instrumentation.runOnMainSync {
                home.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN))
                home.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_DOWN))
            }
            waitOnUi("All apps control did not gain focus") {
                home.surface.focusedIndex == com.georgebuilds.tvhome.core.HomeNavigation.ALL_APPS
            }
            instrumentation.runOnMainSync {
                home.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN))
                home.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_DOWN))
            }
            waitOnUi("profile control did not gain focus") {
                home.surface.focusedIndex == com.georgebuilds.tvhome.core.HomeNavigation.PROFILE
            }
            instrumentation.runOnMainSync {
                home.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER))
                home.refresh()
            }
            SystemClock.sleep(250)
            waitOnUi("profile focus was not restored") {
                home.surface.focusedIndex == com.georgebuilds.tvhome.core.HomeNavigation.PROFILE
            }
            instrumentation.runOnMainSync {
                home.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER))
            }
            opened = monitor.waitForActivityWithTimeout(10000)
            assertNotNull("a short OK must still open the same selected row", opened)
        } finally {
            instrumentation.removeMonitor(monitor)
            instrumentation.runOnMainSync {
                opened?.finish()
                home.finish()
            }
        }
    }

    @Test fun refreshKeepsShortOkOnAllAppsControl() {
        val home = openHome()
        val monitor = instrumentation.addMonitor(AllAppsScreen::class.java.name, null, false)
        var opened: Activity? = null
        try {
            instrumentation.runOnMainSync {
                home.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN))
                home.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_DOWN))
            }
            waitOnUi("All apps control did not gain focus") {
                home.surface.focusedIndex == com.georgebuilds.tvhome.core.HomeNavigation.ALL_APPS
            }
            instrumentation.runOnMainSync {
                home.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER))
                home.refresh()
            }
            SystemClock.sleep(250)
            waitOnUi("All apps focus was not restored") {
                home.surface.focusedIndex == com.georgebuilds.tvhome.core.HomeNavigation.ALL_APPS
            }
            instrumentation.runOnMainSync {
                home.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER))
            }
            opened = monitor.waitForActivityWithTimeout(10000)
            assertNotNull("a short OK must still open All apps across a refresh", opened)
        } finally {
            instrumentation.removeMonitor(monitor)
            instrumentation.runOnMainSync {
                opened?.finish()
                home.finish()
            }
        }
    }
}
