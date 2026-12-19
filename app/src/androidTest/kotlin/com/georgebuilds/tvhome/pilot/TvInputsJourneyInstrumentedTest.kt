package com.georgebuilds.tvhome.pilot

import android.view.KeyEvent
import android.view.View
import android.widget.TextView
import com.georgebuilds.tvhome.core.AllAppsColumn
import com.georgebuilds.tvhome.core.AllAppsFocus
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.ALL_APPS_ROW
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.FIXTURE_PKG
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.ID_A
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.ID_B
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.LABEL_A
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.SETTINGS_ROW
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.applyFromReviewDialog
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.chooseProfileRow
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.collectVisibleContentDescs
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.collectVisibleTexts
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.context
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.dialogTexts
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.exportTransferFile
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.finishSafely
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.focusedContentDesc
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.focusedDialogButtonText
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.holdCenterUntilMoveMode
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.injectKey
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.instrumentation
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.openAllAppsFromHome
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.openFreshHome
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.openPreviewTransfer
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.openProfileFromHome
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.orderInHome
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.resetAppState
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.seekHomeComponent
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.surface
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.undoFromProfileToHome
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.waitForExternalWindowFocus
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.waitForReturnFromHomePreview
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.waitOnUi
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.writeImportFile
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

/**
 * Full end-to-end instrumentation coverage migrated from scripts/test-tv-inputs.py:
 * 0-input baseline, debug-tv-inputs.json discovery on Home & All apps, Hold-OK reorder/cancel/save/restart,
 * ACTION_VIEW launch & Back focus restoration for passthrough HDMI & tuner inputs, All apps Hide/Show +
 * hidden input launch + Undo, custom labels diff preview + See on Home + LAN transfer round-trip +
 * restart persistence + Undo + empty items omission on export.
 */
class TvInputsJourneyInstrumentedTest {
    private val rawHdmi1 = "$FIXTURE_PKG/.Hdmi1/HW1"
    private val rawHdmi2 = "$FIXTURE_PKG/.Hdmi2/HW2"
    private val rawTuner = "$FIXTURE_PKG/.Tuner/T0"
    private val idHdmi1 = "input:$rawHdmi1"
    private val idHdmi2 = "input:$rawHdmi2"
    private val idTuner = "input:$rawTuner"
    private val idAbsentInput = "input:com.oem/.Hdmi4/HW8"

    private var home: HomeScreen? = null
    private var profile: ProfileScreen? = null
    private var allApps: AllAppsScreen? = null

    @Before fun setUp() {
        resetAppState()
    }

    @After fun tearDown() {
        finishSafely(allApps)
        allApps = null
        finishSafely(profile)
        profile = null
        finishSafely(home)
        home = null
        resetAppState()
    }

    private fun writeDebugInputsFixture() {
        val payload = JSONArray()
            .put(JSONObject().put("id", rawHdmi1).put("type", "hdmi").put("label", "HDMI 1").put("passthrough", true))
            .put(JSONObject().put("id", rawHdmi2).put("type", "hdmi").put("label", "HDMI 2").put("passthrough", true))
            .put(JSONObject().put("id", rawTuner).put("type", "tuner").put("label", "TV Tuner").put("passthrough", false))
        val tmp = File(context.filesDir, "debug-tv-inputs.tmp")
        val target = File(context.filesDir, DebugTvInputFixture.FIXTURE_FILE)
        tmp.writeText(payload.toString(2), Charsets.UTF_8)
        assertTrue("Failed to write debug-tv-inputs.json", tmp.renameTo(target))
    }

    private fun parseHiddenCount(summary: String): Int =
        if ("All on Home" in summary) 0
        else Regex("(\\d+) hidden from Home").find(summary)?.groupValues?.get(1)?.toInt() ?: 0

    private fun seekAllAppsComponent(screen: AllAppsScreen, componentKey: String): Int {
        waitOnUi("All apps did not load $componentKey") {
            !screen.isBusy && componentKey in screen.displayedComponentIds && screen.currentFocus != null && screen.hasWindowFocus()
        }
        var targetIndex = -1
        instrumentation.runOnMainSync { targetIndex = screen.displayedComponentIds.indexOf(componentKey) }
        assertTrue("Expected $componentKey in All apps", targetIndex >= 0)
        for (attempt in 0..120) {
            var current: AllAppsFocus? = null
            instrumentation.runOnMainSync { current = screen.currentFocus }
            val focused = checkNotNull(current)
            if (focused.index == targetIndex) {
                var col = focused.column
                while (col != AllAppsColumn.APP) {
                    val prev = col
                    injectKey(KeyEvent.KEYCODE_DPAD_LEFT)
                    waitOnUi("Did not step left from $prev") {
                        screen.currentFocus?.index == targetIndex && screen.currentFocus?.column != prev
                    }
                    instrumentation.runOnMainSync { col = checkNotNull(screen.currentFocus).column }
                }
                return targetIndex
            }
            val key = if (focused.index < targetIndex) KeyEvent.KEYCODE_DPAD_DOWN else KeyEvent.KEYCODE_DPAD_UP
            val expected = if (focused.index < targetIndex) focused.index + 1 else focused.index - 1
            injectKey(key)
            waitOnUi("All apps focus did not reach $expected") { screen.currentFocus?.index == expected }
        }
        fail("Could not reach $componentKey in All apps")
        return -1
    }

    private fun httpRequest(
        baseUrl: String,
        method: String,
        path: String,
        code: String,
        body: String? = null,
    ): Pair<Int, String> {
        val conn = (URL("$baseUrl$path").openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 5_000
            readTimeout = 5_000
            setRequestProperty("X-Mirror-Code", code)
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
        }
        return try {
            if (body != null) {
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val status = conn.responseCode
            val stream = if (status in 200..399) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            status to text
        } finally {
            conn.disconnect()
        }
    }

    private fun assertSocketClosed(baseUrl: String) {
        val uri = URI(baseUrl)
        try {
            val conn = (URL("http://${uri.host}:${uri.port}/").openConnection() as HttpURLConnection).apply {
                connectTimeout = 2_000
                readTimeout = 2_000
            }
            try {
                val code = conn.responseCode
                fail("Expected LAN transfer socket to close after valid upload, got HTTP $code")
            } finally {
                conn.disconnect()
            }
        } catch (_: IOException) {
            // Expected once LanTransferServer shuts down.
        }
    }

    @Test fun hardwareTvInputsDiscoveryReorderLaunchHideCustomLabelsLanRoundTripAndUndo() {
        // 1. Clean 0-input baseline omits TV INPUTS/APPS headers and uses baseline Home hint.
        home = openFreshHome()
        var currentHome = checkNotNull(home)
        waitOnUi("0-input Home baseline hint missing") {
            focusedContentDesc(currentHome.surface) == SETTINGS_ROW &&
                "OK opens an app. Hold OK to move it. Menu opens App info." in collectVisibleTexts(currentHome.surface)
        }
        allApps = openAllAppsFromHome(currentHome)
        var currentAllApps = checkNotNull(allApps)
        instrumentation.runOnMainSync {
            val texts = collectVisibleTexts(currentAllApps.findViewById(android.R.id.content))
            val summary = currentAllApps.findViewById<TextView>(R.id.all_apps_summary).text.toString()
            assertFalse("Zero inputs must omit TV INPUTS header: $texts", "TV INPUTS" in texts)
            assertFalse("Zero inputs must omit APPS header: $texts", "APPS" in texts)
            assertFalse("Zero inputs must omit inputs count in summary: $summary", "inputs" in summary)
        }
        injectKey(KeyEvent.KEYCODE_BACK)
        waitOnUi("Back from 0-input All apps did not return to Home") { currentHome.hasWindowFocus() }
        allApps = null

        // 2. Push debug-tv-inputs.json -> verify discovery on Home & All apps sections.
        writeDebugInputsFixture()
        home = openFreshHome(previous = currentHome)
        currentHome = checkNotNull(home)
        waitOnUi("Discovered inputs Home hint missing") {
            focusedContentDesc(currentHome.surface) == SETTINGS_ROW &&
                "OK opens an app or input. Hold OK to move it. Menu opens App info." in collectVisibleTexts(currentHome.surface)
        }
        allApps = openAllAppsFromHome(currentHome)
        currentAllApps = checkNotNull(allApps)
        waitOnUi("All apps did not show TV INPUTS and APPS sections with 3 inputs") {
            val content = currentAllApps.findViewById<View>(android.R.id.content)
            val texts = collectVisibleTexts(content)
            val descs = collectVisibleContentDescs(content)
            val summary = currentAllApps.findViewById<TextView>(R.id.all_apps_summary).text.toString()
            "TV INPUTS" in texts &&
                "APPS" in texts &&
                "3 inputs" in summary &&
                "HDMI 1" in descs &&
                "HDMI 2" in descs &&
                "TV Tuner" in descs
        }
        injectKey(KeyEvent.KEYCODE_BACK)
        waitOnUi("Back from populated All apps did not return to Home") { currentHome.hasWindowFocus() }
        allApps = null

        // Seed deterministic [A, HDMI 1, HDMI 2, TV Tuner, B].
        profile = openProfileFromHome(currentHome)
        var currentProfile = checkNotNull(profile)
        exportTransferFile(currentProfile)
        val seed = JSONObject()
            .put("version", 1)
            .put(
                "home",
                JSONObject()
                    .put("order", JSONArray().put(ID_A).put(idHdmi1).put(idHdmi2).put(idTuner).put(ID_B))
                    .put("hidden", JSONArray()),
            )
        writeImportFile(seed.toString())
        openPreviewTransfer(currentProfile, "inputs seed preview") { texts ->
            texts.any { "1. $LABEL_A" in it && "2. HDMI 1" in it && "3. HDMI 2" in it }
        }
        applyFromReviewDialog(currentProfile, currentHome)
        profile = null

        home = openFreshHome(previous = currentHome)
        currentHome = checkNotNull(home)
        waitOnUi("Seeded inputs order not visible on Home") {
            orderInHome(currentHome, ID_A, idHdmi1) &&
                orderInHome(currentHome, idHdmi1, idHdmi2) &&
                orderInHome(currentHome, idHdmi2, idTuner)
        }

        // 3. Hold-OK reorder HDMI 1 left before A -> Back cancels -> Hold-OK -> Move -> Save -> Restart persists.
        seekHomeComponent(currentHome, idHdmi1)
        holdCenterUntilMoveMode(currentHome, "HDMI 1")
        injectKey(KeyEvent.KEYCODE_DPAD_LEFT)
        waitOnUi("HDMI 1 move draft did not swap before A") {
            currentHome.isMovingMode && orderInHome(currentHome, idHdmi1, ID_A)
        }
        injectKey(KeyEvent.KEYCODE_BACK)
        waitOnUi("Back did not cancel HDMI 1 move") {
            !currentHome.isMovingMode &&
                orderInHome(currentHome, ID_A, idHdmi1) &&
                focusedContentDesc(currentHome.surface) == "HDMI 1"
        }

        holdCenterUntilMoveMode(currentHome, "HDMI 1")
        injectKey(KeyEvent.KEYCODE_DPAD_LEFT)
        waitOnUi("Second HDMI 1 move draft did not swap before A") {
            currentHome.isMovingMode && orderInHome(currentHome, idHdmi1, ID_A)
        }
        injectKey(KeyEvent.KEYCODE_DPAD_CENTER)
        waitOnUi("OK did not save HDMI 1 move") {
            !currentHome.isMovingMode &&
                orderInHome(currentHome, idHdmi1, ID_A) &&
                focusedContentDesc(currentHome.surface) == "HDMI 1"
        }

        home = openFreshHome(previous = currentHome)
        currentHome = checkNotNull(home)
        waitOnUi("Reordered HDMI 1 did not persist after restart") {
            orderInHome(currentHome, idHdmi1, ID_A)
        }

        // 4. Launch HDMI 1 (passthrough URI) & TV Tuner (Channels.CONTENT_URI + EXTRA_INPUT_ID), Back restores focus.
        for ((key, label, expected) in listOf(
            Triple(idHdmi1, "HDMI 1", listOf("TV Input Fixture open", "content://android.media.tv/passthrough/")),
            Triple(idTuner, "TV Tuner", listOf("TV Input Fixture open", "content://android.media.tv/channel", rawTuner)),
        )) {
            seekHomeComponent(currentHome, key)
            var refreshesBefore = 0
            instrumentation.runOnMainSync { refreshesBefore = currentHome.completedRefreshCount }
            injectKey(KeyEvent.KEYCODE_DPAD_CENTER)
            waitForExternalWindowFocus(FIXTURE_PKG, expected)
            injectKey(KeyEvent.KEYCODE_BACK)
            waitOnUi("Back from $label did not restore Home focus") {
                currentHome.completedRefreshCount > refreshesBefore &&
                    currentHome.hasWindowFocus() &&
                    focusedContentDesc(currentHome.surface) == label
            }
        }

        // 5. All apps Hide HDMI 2 -> Home footer "· 1 hidden" -> launch hidden HDMI 2 -> Back restores row -> Undo restores slot.
        allApps = openAllAppsFromHome(currentHome)
        currentAllApps = checkNotNull(allApps)
        var baselineHidden = 0
        instrumentation.runOnMainSync {
            baselineHidden = parseHiddenCount(currentAllApps.findViewById<TextView>(R.id.all_apps_summary).text.toString())
        }
        seekAllAppsComponent(currentAllApps, idHdmi2)
        injectKey(KeyEvent.KEYCODE_DPAD_RIGHT)
        waitOnUi("HDMI 2 visibility toggle not focused") {
            focusedContentDesc(currentAllApps.findViewById(android.R.id.content)) == "HDMI 2: ✓ On Home"
        }
        injectKey(KeyEvent.KEYCODE_DPAD_CENTER)
        waitOnUi("HDMI 2 did not hide") {
            !currentAllApps.isBusy &&
                focusedContentDesc(currentAllApps.findViewById(android.R.id.content)) == "HDMI 2: ○ Hidden" &&
                currentAllApps.findViewById<TextView>(R.id.all_apps_status).text.toString() == "HDMI 2 hidden from Home." &&
                parseHiddenCount(currentAllApps.findViewById<TextView>(R.id.all_apps_summary).text.toString()) == baselineHidden + 1
        }
        var homeRefreshes = 0
        instrumentation.runOnMainSync { homeRefreshes = currentHome.completedRefreshCount }
        injectKey(KeyEvent.KEYCODE_BACK)
        waitOnUi("Home did not hide HDMI 2 with 1 hidden footer") {
            currentHome.completedRefreshCount > homeRefreshes &&
                currentHome.hasWindowFocus() &&
                focusedContentDesc(currentHome.surface) == ALL_APPS_ROW &&
                idHdmi2 !in currentHome.visibleComponentIds &&
                idHdmi1 in currentHome.visibleComponentIds &&
                collectVisibleTexts(currentHome.surface).any { "· 1 hidden" in it }
        }
        allApps = null

        allApps = openAllAppsFromHome(currentHome)
        currentAllApps = checkNotNull(allApps)
        seekAllAppsComponent(currentAllApps, idHdmi2)
        waitOnUi("Hidden HDMI 2 marker missing in All apps") {
            "HDMI 2: ○ Hidden" in collectVisibleContentDescs(currentAllApps.findViewById(android.R.id.content))
        }
        var allAppsRefreshes = 0
        instrumentation.runOnMainSync { allAppsRefreshes = currentAllApps.completedRefreshCount }
        injectKey(KeyEvent.KEYCODE_DPAD_CENTER)
        waitForExternalWindowFocus(FIXTURE_PKG, listOf("TV Input Fixture open", "content://android.media.tv/passthrough/"))
        injectKey(KeyEvent.KEYCODE_BACK)
        waitOnUi("Back from hidden HDMI 2 did not restore HDMI 2 row in All apps") {
            currentAllApps.completedRefreshCount > allAppsRefreshes &&
                currentAllApps.hasWindowFocus() &&
                focusedContentDesc(currentAllApps.findViewById(android.R.id.content)) == "HDMI 2"
        }
        injectKey(KeyEvent.KEYCODE_BACK)
        waitOnUi("Back from All apps did not return to Home") { currentHome.hasWindowFocus() }
        allApps = null

        profile = openProfileFromHome(currentHome)
        currentProfile = checkNotNull(profile)
        undoFromProfileToHome(currentProfile, currentHome)
        profile = null
        waitOnUi("Undo did not restore HDMI 2 after HDMI 1") {
            orderInHome(currentHome, idHdmi1, idHdmi2) &&
                collectVisibleTexts(currentHome.surface).none { "hidden" in it }
        }

        // 6. Export omits empty items -> import custom labels via file (Preview + See on Home + Cancel) ->
        //    LAN transfer round-trip -> Apply -> Restart -> Undo -> re-export omits items.
        profile = openProfileFromHome(currentHome)
        currentProfile = checkNotNull(profile)
        val exported = exportTransferFile(currentProfile)
        assertFalse("Empty items must be omitted on export: $exported", exported.has("items"))
        val exportedOrderArr = exported.getJSONObject("home").getJSONArray("order")
        val exportedOrder = (0 until exportedOrderArr.length()).map { exportedOrderArr.getString(it) }
        assertTrue("Expected HDMI 1 and Tuner in exported order: $exportedOrder", idHdmi1 in exportedOrder && idTuner in exportedOrder)

        val customItems = JSONObject()
            .put(idHdmi1, JSONObject().put("label", "PS5"))
            .put(idTuner, JSONObject().put("label", "Antenna TV"))
            .put(idAbsentInput, JSONObject().put("label", "Retro"))
        val editedWithLabels = JSONObject(exported.toString()).put("items", customItems)
        writeImportFile(editedWithLabels.toString(2))
        val labelsReview = openPreviewTransfer(currentProfile, "custom labels diff preview") { texts ->
            texts.any {
                "• Custom labels: 0 -> 3" in it &&
                    "Set label: HDMI 1 -> PS5" in it &&
                    "Set label: TV Tuner -> Antenna TV" in it &&
                    "Set label (unavailable): $idAbsentInput -> Retro" in it &&
                    "1. PS5 · HDMI 1" in it
            }
        }
        injectKey(KeyEvent.KEYCODE_DPAD_LEFT)
        waitOnUi("See on Home not focused for custom labels") {
            focusedDialogButtonText(labelsReview).equals("See on Home", ignoreCase = true)
        }
        injectKey(KeyEvent.KEYCODE_DPAD_CENTER)
        waitOnUi("See on Home did not render custom labels and subtitles") {
            val previewDlg = currentProfile.activeHomePreviewDialog
            if (previewDlg == null || !previewDlg.isShowing || previewDlg.window?.decorView?.hasWindowFocus() != true) {
                return@waitOnUi false
            }
            val texts = dialogTexts(previewDlg)
            texts.any { "Preview only." in it } &&
                "PS5" in texts &&
                "HDMI 1" in texts &&
                "Antenna TV" in texts &&
                "TV Tuner" in texts
        }
        injectKey(KeyEvent.KEYCODE_BACK)
        waitForReturnFromHomePreview(
            currentProfile,
            labelsReview,
            "Back from labels preview did not focus See on Home",
        )
        injectKey(KeyEvent.KEYCODE_DPAD_RIGHT)
        waitOnUi("RIGHT did not focus Cancel") {
            focusedDialogButtonText(labelsReview).equals("Cancel", ignoreCase = true)
        }
        injectKey(KeyEvent.KEYCODE_DPAD_CENTER)
        waitOnUi("Cancel did not dismiss custom labels review") {
            currentProfile.activeReviewDialog == null && currentProfile.hasWindowFocus()
        }

        // Round-trip custom labels through live Edit on your phone (LanTransferDialog) HTTP session.
        chooseProfileRow(currentProfile, "Edit on your phone")
        var lanAddr = ""
        var lanCode = ""
        val addrRegex = Regex("http://\\d+\\.\\d+\\.\\d+\\.\\d+:\\d+")
        val codeRegex = Regex("[2-9A-HJ-NP-Z]{4}-[2-9A-HJ-NP-Z]{4}")
        waitOnUi("LAN transfer dialog did not start listening") {
            val lanDlg = currentProfile.activeLanTransferDialog?.windowDialog ?: return@waitOnUi false
            if (!lanDlg.isShowing) return@waitOnUi false
            val addrText = lanDlg.findViewById<TextView>(R.id.lan_transfer_address)?.text?.toString().orEmpty()
            val codeText = lanDlg.findViewById<TextView>(R.id.lan_transfer_code)?.text?.toString().orEmpty()
            if (addrRegex.matches(addrText) && codeRegex.matches(codeText)) {
                lanAddr = addrText
                lanCode = codeText
                true
            } else {
                false
            }
        }

        val (getStatus, getBody) = httpRequest(lanAddr, "GET", "/profile.json", lanCode)
        assertEquals("Expected HTTP 200 for LAN GET /profile.json", 200, getStatus)
        val lanExported = JSONObject(getBody)
        assertFalse("LAN export must omit empty items", lanExported.has("items"))

        val lanPayload = JSONObject(lanExported.toString()).put("items", customItems)
        val (postStatus, postBody) = httpRequest(lanAddr, "POST", "/profile.json", lanCode, lanPayload.toString())
        assertEquals("Expected HTTP 200 for LAN POST /profile.json: $postBody", 200, postStatus)
        assertTrue("Expected ok=true in LAN POST response: $postBody", JSONObject(postBody).optBoolean("ok"))
        assertSocketClosed(lanAddr)

        waitOnUi("LAN labels preview dialog did not open with Cancel focused") {
            val dlg = currentProfile.activeReviewDialog
            dlg != null &&
                dlg.isShowing &&
                dlg.window?.decorView?.hasWindowFocus() == true &&
                focusedDialogButtonText(dlg).equals("Cancel", ignoreCase = true) &&
                dialogTexts(dlg).any { "• Custom labels: 0 -> 3" in it && "Set label: HDMI 1 -> PS5" in it }
        }
        applyFromReviewDialog(currentProfile, currentHome)
        profile = null

        home = openFreshHome(previous = currentHome)
        currentHome = checkNotNull(home)
        waitOnUi("Custom labels did not persist across restart") {
            val texts = collectVisibleTexts(currentHome.surface)
            "PS5" in texts && "HDMI 1" in texts && "Antenna TV" in texts && "TV Tuner" in texts
        }

        // Undo restores default labels and omits items on subsequent export.
        profile = openProfileFromHome(currentHome)
        currentProfile = checkNotNull(profile)
        undoFromProfileToHome(currentProfile, currentHome)
        profile = null
        waitOnUi("Undo did not restore default input labels") {
            val texts = collectVisibleTexts(currentHome.surface)
            "HDMI 1" in texts && "TV Tuner" in texts && "PS5" !in texts
        }
        profile = openProfileFromHome(currentHome)
        currentProfile = checkNotNull(profile)
        val afterUndoExport = exportTransferFile(currentProfile)
        assertFalse("Export after Undo must omit items: $afterUndoExport", afterUndoExport.has("items"))
        injectKey(KeyEvent.KEYCODE_BACK)
        waitOnUi("Back did not return to Home after Undo export") {
            (currentProfile.isFinishing || currentProfile.isDestroyed) && currentHome.hasWindowFocus()
        }
        profile = null
    }
}
