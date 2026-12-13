package com.georgebuilds.tvhome.pilot

import android.app.Activity
import android.content.Intent
import android.os.SystemClock
import android.view.KeyEvent
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.ListView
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

    private val HomeScreen.content get() = findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ViewGroup
    private val HomeScreen.list get() = content.getChildAt(1) as ListView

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
        fun hasFixture() = (0 until home.list.count).any {
            (home.list.getItemAtPosition(it) as Target).key.startsWith("$fixture/")
        }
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
            waitOnUi("profile row did not load") { home.list.count >= 2 }
            instrumentation.runOnMainSync { home.list.setSelection(home.list.count - 1) }
            waitOnUi("profile row did not gain focus") { (home.list.selectedItem as? Target)?.key == "profile" }
            instrumentation.runOnMainSync {
                val list = home.list
                list.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER))
                // A catalog refresh constructs fresh Intent objects even for unchanged components.
                val position = list.selectedItemPosition
                val rows = (0 until list.count).map { i ->
                    val target = list.getItemAtPosition(i) as Target
                    target.copy(intent = Intent(target.intent))
                }
                list.adapter = ArrayAdapter(home, android.R.layout.simple_list_item_1, rows)
                list.setSelection(position)
            }
            waitOnUi("same row was not restored") { (home.list.selectedItem as? Target)?.key == "profile" }
            instrumentation.runOnMainSync {
                home.list.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER))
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
}
