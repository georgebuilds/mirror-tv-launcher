package com.georgebuilds.tvhome.pilot

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.widget.TextView
import com.georgebuilds.tvhome.core.HomeNavigation
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.FIXTURE_PKG
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.PILOT_PKG
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.PROFILE_ROW
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.applyFromReviewDialog
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.chooseProfileRow
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.collectVisibleTexts
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.exportTransferFile
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.finishSafely
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.focusedContentDesc
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.focusedDialogButtonText
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.injectKey
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.instrumentation
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.openFreshHome
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.openPreviewTransfer
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.openProfileFromHome
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.resetAppState
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.seekProfileRow
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.shell
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.surface
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.undoFromProfileToHome
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.waitOnUi
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.writeImportFile
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Full end-to-end instrumentation coverage migrated from scripts/test-tv-ambient.py:
 * OLED-Safe Ambient Glance & Screen Rest timer/display cycling, canonical export, Rest screen now
 * from ProfileScreen in Hearth Light, pure #000000 OLED canvas pixels, Volume key pass-through,
 * OK wake without unintended activity launches, Undo omitting default screenRest, Blackout 2s hint
 * dismissal & full-frame #000000 verification, Back wake, and clean reset.
 *
 * Note: Ambient Glance & Screen Rest lives entirely in app/src/main/ with zero flavor divergence
 * between foss and play (app/src/play/ only stubs HomeButtonService distribution settings).
 */
class AmbientJourneyInstrumentedTest {
    private var home: HomeScreen? = null
    private var profile: ProfileScreen? = null

    @Before fun setUp() {
        resetAppState()
    }

    @After fun tearDown() {
        finishSafely(profile)
        profile = null
        finishSafely(home)
        home = null
        resetAppState()
    }

    private fun activityLaunchEvents(): List<String> {
        val events = shell("logcat -b events -d -v brief")
        val launchRegex = Regex("/(?:wm|am)_(?:create_activity|new_intent)\\(")
        return events.lineSequence()
            .filter { line ->
                launchRegex.containsMatchIn(line) &&
                    (PILOT_PKG in line || FIXTURE_PKG in line || "settings" in line.lowercase())
            }
            .toList()
    }

    private fun assertRgbBlack(pixel: Int, x: Int, y: Int, label: String) {
        val r = Color.red(pixel)
        val g = Color.green(pixel)
        val b = Color.blue(pixel)
        assertEquals("Expected pure #000000 $label at ($x,$y), got ($r,$g,$b)", Triple(0, 0, 0), Triple(r, g, b))
    }

    private fun cornerPoints(bitmap: Bitmap): List<Pair<Int, Int>> {
        val w = bitmap.width
        val h = bitmap.height
        return listOf(10 to 10, (w - 11) to 10, 10 to (h - 11), (w - 11) to (h - 11))
    }

    private fun cornersBlack(bitmap: Bitmap): Boolean =
        cornerPoints(bitmap).all { (x, y) -> bitmap.getPixel(x, y) and 0xFFFFFF == 0 }

    @Test fun oledAmbientGlanceBlackoutVolumePassthroughWakeAndUndoJourney() {
        home = openFreshHome()
        var currentHome = checkNotNull(home)

        // 1. Seed Hearth Light with default ambient (Off) so Undo starts clean.
        profile = openProfileFromHome(currentHome)
        var currentProfile = checkNotNull(profile)
        exportTransferFile(currentProfile)
        val hearthLight = JSONObject()
            .put("version", 1)
            .put("home", JSONObject().put("order", JSONArray()))
            .put(
                "appearance",
                JSONObject()
                    .put("theme", "hearth")
                    .put("colorMode", "light")
                    .put("layout", "grid")
                    .put("railPosition", "left"),
            )
            .put("panels", JSONArray())
        writeImportFile(hearthLight.toString(2))
        openPreviewTransfer(currentProfile, "seed Hearth Light")
        applyFromReviewDialog(currentProfile, currentHome)
        profile = null

        // 2. Open Layout profile, configure Ambient timer = 10 min and cycle Ambient display.
        profile = openProfileFromHome(currentHome)
        currentProfile = checkNotNull(profile)
        seekProfileRow(currentProfile, "Ambient timer")
        injectKey(KeyEvent.KEYCODE_DPAD_CENTER)
        waitOnUi("Ambient timer did not step to 5 min") {
            !currentProfile.isBusy &&
                currentProfile.statusText == "Ambient timer set to 5 min." &&
                "5 min" in collectVisibleTexts(currentProfile.findViewById(android.R.id.content)) &&
                "Undo last change" in currentProfile.menuRowLabels
        }
        seekProfileRow(currentProfile, "Ambient timer")
        injectKey(KeyEvent.KEYCODE_DPAD_RIGHT)
        waitOnUi("Ambient timer did not step to 10 min") {
            !currentProfile.isBusy &&
                currentProfile.statusText == "Ambient timer set to 10 min." &&
                "10 min" in collectVisibleTexts(currentProfile.findViewById(android.R.id.content))
        }

        seekProfileRow(currentProfile, "Ambient display")
        injectKey(KeyEvent.KEYCODE_DPAD_CENTER)
        waitOnUi("Ambient display did not step to Clock only") {
            !currentProfile.isBusy &&
                currentProfile.statusText == "Ambient display set to Clock only." &&
                "Clock only" in collectVisibleTexts(currentProfile.findViewById(android.R.id.content))
        }
        injectKey(KeyEvent.KEYCODE_DPAD_CENTER)
        waitOnUi("Ambient display did not step to Blackout") {
            !currentProfile.isBusy &&
                currentProfile.statusText == "Ambient display set to Blackout." &&
                "Blackout" in collectVisibleTexts(currentProfile.findViewById(android.R.id.content))
        }
        injectKey(KeyEvent.KEYCODE_DPAD_CENTER)
        waitOnUi("Ambient display did not step to Clock & panels") {
            !currentProfile.isBusy &&
                currentProfile.statusText == "Ambient display set to Clock & panels." &&
                "Clock & panels" in collectVisibleTexts(currentProfile.findViewById(android.R.id.content))
        }

        val exported = exportTransferFile(currentProfile)
        val restJson = exported.getJSONObject("screenRest")
        assertEquals(10, restJson.getInt("idleMinutes"))
        assertTrue(restJson.getBoolean("showClock"))
        assertTrue(restJson.getBoolean("showPanels"))
        assertEquals("hearth", exported.getJSONObject("appearance").getString("theme"))
        assertEquals("light", exported.getJSONObject("appearance").getString("colorMode"))

        // 3. Activate Rest screen now -> OLED #000000 canvas in Hearth Light with visible clock.
        chooseProfileRow(currentProfile, "Rest screen now")
        waitOnUi("ProfileScreen did not finish for Rest screen now") {
            currentProfile.isFinishing || currentProfile.isDestroyed
        }
        profile = null
        waitOnUi("HomeScreen did not enter Ambient Glance with visible clock") {
            currentHome.hasWindowFocus() &&
                currentHome.isAmbientResting &&
                currentHome.ambientOverlay.visibility == View.VISIBLE &&
                currentHome.surface.visibility == View.INVISIBLE &&
                currentHome.ambientOverlay.findViewById<TextView>(R.id.ambient_clock).text.toString().isNotEmpty()
        }
        instrumentation.runOnMainSync {
            assertEquals(Color.BLACK, (currentHome.ambientOverlay.background as ColorDrawable).color)
        }
        // View state can lead the composited frame while ProfileScreen's exit transition is still on
        // screen (slow on API 26), so capture until the corners settle and assert on the last capture.
        var glanceBitmap = instrumentation.uiAutomation.takeScreenshot()
        val glanceDeadline = SystemClock.elapsedRealtime() + 5_000L
        while (glanceBitmap != null && !cornersBlack(glanceBitmap) && SystemClock.elapsedRealtime() < glanceDeadline) {
            glanceBitmap.recycle()
            SystemClock.sleep(100L)
            glanceBitmap = instrumentation.uiAutomation.takeScreenshot()
        }
        if (glanceBitmap != null) {
            try {
                for ((cx, cy) in cornerPoints(glanceBitmap)) {
                    assertRgbBlack(glanceBitmap.getPixel(cx, cy), cx, cy, "OLED corner in Hearth Light")
                }
            } finally {
                glanceBitmap.recycle()
            }
        }

        // 4. Volume key passes through without waking.
        injectKey(KeyEvent.KEYCODE_VOLUME_UP)
        SystemClock.sleep(400L)
        waitOnUi("Ambient overlay must stay visible after Volume Up") {
            currentHome.isAmbientResting && currentHome.ambientOverlay.visibility == View.VISIBLE
        }

        // 5. Wake with DPAD_CENTER -> overlay hides, Layout profile regains focus, zero unintended launches.
        shell("logcat -b events -c")
        injectKey(KeyEvent.KEYCODE_DPAD_CENTER)
        waitOnUi("OK wake did not hide ambient overlay and restore Layout profile focus") {
            !currentHome.isAmbientResting &&
                currentHome.ambientOverlay.visibility == View.GONE &&
                currentHome.surface.visibility == View.VISIBLE &&
                currentHome.surface.focusedIndex == HomeNavigation.PROFILE &&
                focusedContentDesc(currentHome.surface) == PROFILE_ROW
        }
        SystemClock.sleep(500L)
        assertFalse("HomeScreen must stay alive after OK wake", currentHome.isFinishing)
        val launches = activityLaunchEvents()
        assertTrue("Unexpected activity launches on OK wake: $launches", launches.isEmpty())

        // 6. Undo last change reverts timer back to default (screenRest omitted on export).
        profile = openProfileFromHome(currentHome)
        currentProfile = checkNotNull(profile)
        undoFromProfileToHome(currentProfile, currentHome)
        profile = null
        profile = openProfileFromHome(currentHome)
        currentProfile = checkNotNull(profile)
        val undoneExport = exportTransferFile(currentProfile)
        assertFalse("Expected default screenRest omitted after Undo: $undoneExport", undoneExport.has("screenRest"))

        // 7. Switch Ambient display to Blackout, activate Rest screen now, wait 2.5s for hint dismissal, verify pure #000000 & Back wake.
        seekProfileRow(currentProfile, "Ambient display")
        injectKey(KeyEvent.KEYCODE_DPAD_LEFT)
        waitOnUi("DPAD_LEFT on Ambient display did not select Blackout") {
            !currentProfile.isBusy &&
                currentProfile.statusText == "Ambient display set to Blackout." &&
                "Blackout" in collectVisibleTexts(currentProfile.findViewById(android.R.id.content))
        }
        chooseProfileRow(currentProfile, "Rest screen now")
        waitOnUi("ProfileScreen did not finish for Blackout") {
            currentProfile.isFinishing || currentProfile.isDestroyed
        }
        profile = null
        waitOnUi("Blackout overlay did not become visible") {
            currentHome.hasWindowFocus() &&
                currentHome.isAmbientResting &&
                currentHome.ambientOverlay.visibility == View.VISIBLE
        }
        SystemClock.sleep(2_500L)
        waitOnUi("Blackout 2s hint did not dismiss cleanly") {
            currentHome.isAmbientResting &&
                currentHome.ambientOverlay.visibility == View.VISIBLE &&
                currentHome.ambientOverlay.findViewById<View>(R.id.ambient_blackout_hint).visibility == View.GONE &&
                currentHome.ambientOverlay.findViewById<View>(R.id.ambient_stage).visibility == View.GONE
        }
        val blackoutBitmap = instrumentation.uiAutomation.takeScreenshot()
        if (blackoutBitmap != null) {
            try {
                val bw = blackoutBitmap.width
                val bh = blackoutBitmap.height
                for (yFrac in listOf(0.05, 0.25, 0.5, 0.75, 0.92)) {
                    for (xFrac in listOf(0.05, 0.25, 0.5, 0.75, 0.95)) {
                        val px = (bw * xFrac).toInt()
                        val py = (bh * yFrac).toInt()
                        assertRgbBlack(blackoutBitmap.getPixel(px, py), px, py, "Blackout pixel")
                    }
                }
            } finally {
                blackoutBitmap.recycle()
            }
        }

        injectKey(KeyEvent.KEYCODE_BACK)
        waitOnUi("Back wake did not dismiss Blackout and restore Layout profile focus") {
            !currentHome.isAmbientResting &&
                currentHome.ambientOverlay.visibility == View.GONE &&
                currentHome.surface.focusedIndex == HomeNavigation.PROFILE &&
                focusedContentDesc(currentHome.surface) == PROFILE_ROW &&
                !currentHome.isFinishing
        }

        // 8. Undo Blackout -> screenRest omitted on export -> Reset to default layout -> restart.
        profile = openProfileFromHome(currentHome)
        currentProfile = checkNotNull(profile)
        undoFromProfileToHome(currentProfile, currentHome)
        profile = null
        profile = openProfileFromHome(currentHome)
        currentProfile = checkNotNull(profile)
        val restoredExport = exportTransferFile(currentProfile)
        assertFalse("Expected screenRest omitted after Blackout Undo: $restoredExport", restoredExport.has("screenRest"))

        chooseProfileRow(currentProfile, "Reset to default layout")
        waitOnUi("Reset preview did not open with Cancel focused") {
            val dlg = currentProfile.activeReviewDialog
            dlg != null &&
                dlg.isShowing &&
                dlg.window?.decorView?.hasWindowFocus() == true &&
                focusedDialogButtonText(dlg).equals("Cancel", ignoreCase = true)
        }
        applyFromReviewDialog(currentProfile, currentHome)
        profile = null
        home = openFreshHome(previous = currentHome)
    }
}
