package com.georgebuilds.tvhome.pilot

import android.view.KeyEvent
import android.view.View
import android.widget.TextView
import com.georgebuilds.tvhome.core.AllAppsColumn
import com.georgebuilds.tvhome.core.AllAppsFocus
import com.georgebuilds.tvhome.core.HomeNavigation
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.ALL_APPS_ROW
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.FIXTURE_PKG
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.ID_A
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.ID_B
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.LABEL_A
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.LABEL_B
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.PROFILE_ROW
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.SETTINGS_ROW
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.applyFromReviewDialog
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.chooseProfileRow
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.collectVisibleContentDescs
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.collectVisibleTexts
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.dialogTexts
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.exportTransferFile
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.finishSafely
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.focusedContentDesc
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.focusedDialogButtonText
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.injectKey
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.instrumentation
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.openAllAppsFromHome
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.openFreshHome
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.openPreviewTransfer
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.openProfileFromHome
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.orderInHome
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.resetAppState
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/**
 * Full end-to-end instrumentation coverage migrated from scripts/test-tv-hidden-apps.py:
 * All apps Hide/Show toggle, launch hidden app & Back focus restoration, original slot restoration,
 * hidden-apps diff preview + See on Home + persistence across restart + Undo, all-apps-hidden calm
 * empty-Home card + non-focusable rail guard + All apps reachability, and v4 pkg: target +
 * newApps.tv=hide review lines, New badge, one-press promote, export key preservation, and Reset.
 */
class HiddenAppsJourneyInstrumentedTest {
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

    private fun parseHiddenCount(summary: String): Int? {
        if ("All on Home" in summary) return 0
        val match = Regex("(\\d+) hidden from Home").find(summary) ?: return null
        return match.groupValues[1].toInt()
    }

    private fun allAppsStatus(screen: AllAppsScreen): String =
        screen.findViewById<TextView>(R.id.all_apps_status).text.toString()

    private fun allAppsSummary(screen: AllAppsScreen): String =
        screen.findViewById<TextView>(R.id.all_apps_summary).text.toString()

    private fun allAppsCounter(screen: AllAppsScreen): String =
        screen.findViewById<TextView>(R.id.all_apps_counter).text.toString()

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

    @Test fun hideShowHiddenLaunchDiffPreviewEmptyHomeAndV4NewAppsJourney() {
        // Seed deterministic [ID_A, ID_B] order with zero hidden apps.
        home = openFreshHome()
        var currentHome = checkNotNull(home)
        profile = openProfileFromHome(currentHome)
        var currentProfile = checkNotNull(profile)
        exportTransferFile(currentProfile)
        writeImportFile(
            JSONObject()
                .put("version", 1)
                .put(
                    "home",
                    JSONObject()
                        .put("order", JSONArray().put(ID_A).put(ID_B))
                        .put("hidden", JSONArray()),
                )
                .toString(),
        )
        openPreviewTransfer(currentProfile, "hidden seed preview") { texts ->
            texts.any { "1. $LABEL_A" in it && "2. $LABEL_B" in it }
        }
        applyFromReviewDialog(currentProfile, currentHome)
        profile = null

        home = openFreshHome(previous = currentHome)
        currentHome = checkNotNull(home)
        waitOnUi("Seeded Home did not show A before B with Device settings focused") {
            orderInHome(currentHome, ID_A, ID_B) && focusedContentDesc(currentHome.surface) == SETTINGS_ROW
        }

        // 1. Open All apps via DPAD_DOWN + DPAD_CENTER.
        allApps = openAllAppsFromHome(currentHome)
        var currentAllApps = checkNotNull(allApps)
        var baselineHidden = -1
        waitOnUi("All apps counter/summary not ready") {
            val counterOk = Regex("\\d+ of \\d+").matches(allAppsCounter(currentAllApps))
            val count = parseHiddenCount(allAppsSummary(currentAllApps))
            if (counterOk && count != null) {
                baselineHidden = count
                true
            } else {
                false
            }
        }

        // 2. Navigate to fixture A -> step Right into Visibility -> press OK to hide.
        seekAllAppsComponent(currentAllApps, ID_A)
        injectKey(KeyEvent.KEYCODE_DPAD_RIGHT)
        waitOnUi("Visibility toggle not focused for A") {
            focusedContentDesc(currentAllApps.findViewById(android.R.id.content)) == "$LABEL_A: ✓ On Home"
        }
        injectKey(KeyEvent.KEYCODE_DPAD_CENTER)
        waitOnUi("Fixture A did not toggle to Hidden") {
            !currentAllApps.isBusy &&
                focusedContentDesc(currentAllApps.findViewById(android.R.id.content)) == "$LABEL_A: ○ Hidden" &&
                allAppsStatus(currentAllApps) == "$LABEL_A hidden from Home." &&
                parseHiddenCount(allAppsSummary(currentAllApps)) == baselineHidden + 1
        }

        // Return to Home: A gone, B present, footer shows "· 1 hidden", focus stays on All apps.
        var homeRefreshes = 0
        instrumentation.runOnMainSync { homeRefreshes = currentHome.completedRefreshCount }
        injectKey(KeyEvent.KEYCODE_BACK)
        waitOnUi("Home did not show 1 hidden after Back from All apps") {
            currentHome.completedRefreshCount > homeRefreshes &&
                currentHome.hasWindowFocus() &&
                focusedContentDesc(currentHome.surface) == ALL_APPS_ROW &&
                ID_A !in currentHome.visibleComponentIds &&
                ID_B in currentHome.visibleComponentIds &&
                collectVisibleTexts(currentHome.surface).any { "· 1 hidden" in it }
        }
        allApps = null

        // 3. Reopen All apps -> verify A still listed as hidden -> launch from APP col -> Back restores exact row.
        allApps = openAllAppsFromHome(currentHome)
        currentAllApps = checkNotNull(allApps)
        seekAllAppsComponent(currentAllApps, ID_A)
        waitOnUi("Fixture A must still be marked Hidden") {
            "$LABEL_A: ○ Hidden" in collectVisibleContentDescs(currentAllApps.findViewById(android.R.id.content))
        }
        var allAppsRefreshes = 0
        instrumentation.runOnMainSync { allAppsRefreshes = currentAllApps.completedRefreshCount }
        injectKey(KeyEvent.KEYCODE_DPAD_CENTER)
        waitForExternalWindowFocus(FIXTURE_PKG, listOf("TV Pilot Return Fixture is open"))
        injectKey(KeyEvent.KEYCODE_BACK)
        waitOnUi("Back from hidden fixture did not restore exact row A in All apps") {
            currentAllApps.completedRefreshCount > allAppsRefreshes &&
                currentAllApps.hasWindowFocus() &&
                focusedContentDesc(currentAllApps.findViewById(android.R.id.content)) == LABEL_A
        }

        // 4. Re-show fixture A and verify original Home slot (before B) is restored.
        injectKey(KeyEvent.KEYCODE_DPAD_RIGHT)
        waitOnUi("Visibility toggle not focused for hidden A") {
            focusedContentDesc(currentAllApps.findViewById(android.R.id.content)) == "$LABEL_A: ○ Hidden"
        }
        injectKey(KeyEvent.KEYCODE_DPAD_CENTER)
        waitOnUi("Fixture A did not toggle back to On Home") {
            !currentAllApps.isBusy &&
                focusedContentDesc(currentAllApps.findViewById(android.R.id.content)) == "$LABEL_A: ✓ On Home" &&
                allAppsStatus(currentAllApps) == "$LABEL_A shown on Home." &&
                parseHiddenCount(allAppsSummary(currentAllApps)) == baselineHidden
        }
        instrumentation.runOnMainSync { homeRefreshes = currentHome.completedRefreshCount }
        injectKey(KeyEvent.KEYCODE_BACK)
        waitOnUi("Re-shown fixture A did not return to original slot before B") {
            currentHome.completedRefreshCount > homeRefreshes &&
                currentHome.hasWindowFocus() &&
                focusedContentDesc(currentHome.surface) == ALL_APPS_ROW &&
                orderInHome(currentHome, ID_A, ID_B) &&
                collectVisibleTexts(currentHome.surface).none { "hidden" in it }
        }
        allApps = null

        // 5. Export -> import hiding A + unavailable ID -> diff preview + See on Home -> Apply -> Restart -> Undo.
        profile = openProfileFromHome(currentHome)
        currentProfile = checkNotNull(profile)
        val exported = exportTransferFile(currentProfile)
        assertEquals(0, exported.getJSONObject("home").optJSONArray("hidden")?.length() ?: 0)
        val missing = "com.vendor.absent/com.vendor.absent.Promo"
        val edited = JSONObject(exported.toString())
        edited.getJSONObject("home").put("hidden", JSONArray().put(ID_A).put(missing))
        writeImportFile(edited.toString(2))
        val hiddenReviewDlg = openPreviewTransfer(currentProfile, "hidden apps diff preview") { texts ->
            texts.any {
                "• Hidden apps: 0 -> 2" in it &&
                    "Hide on Home: $LABEL_A" in it &&
                    "Hide (not installed): $missing" in it
            }
        }
        injectKey(KeyEvent.KEYCODE_DPAD_LEFT)
        waitOnUi("See on Home not focused for hidden diff") {
            focusedDialogButtonText(hiddenReviewDlg).equals("See on Home", ignoreCase = true)
        }
        injectKey(KeyEvent.KEYCODE_DPAD_CENTER)
        waitOnUi("See on Home hidden preview did not render 1 hidden without A") {
            val previewDlg = currentProfile.activeHomePreviewDialog
            if (previewDlg == null || !previewDlg.isShowing || previewDlg.window?.decorView?.hasWindowFocus() != true) {
                return@waitOnUi false
            }
            val texts = dialogTexts(previewDlg)
            texts.any { "Preview only." in it } &&
                LABEL_A !in texts &&
                LABEL_B in texts &&
                texts.any { "· 1 hidden" in it }
        }
        injectKey(KeyEvent.KEYCODE_BACK)
        waitForReturnFromHomePreview(
            currentProfile,
            hiddenReviewDlg,
            "Back from hidden See on Home did not focus See on Home",
        )
        injectKey(KeyEvent.KEYCODE_DPAD_RIGHT)
        waitOnUi("RIGHT did not focus Cancel") {
            focusedDialogButtonText(hiddenReviewDlg).equals("Cancel", ignoreCase = true)
        }
        applyFromReviewDialog(currentProfile, currentHome)
        profile = null

        home = openFreshHome(previous = currentHome)
        currentHome = checkNotNull(home)
        waitOnUi("Hidden profile did not persist across restart") {
            focusedContentDesc(currentHome.surface) == SETTINGS_ROW &&
                ID_A !in currentHome.visibleComponentIds &&
                ID_B in currentHome.visibleComponentIds &&
                collectVisibleTexts(currentHome.surface).any { "· 1 hidden" in it }
        }
        profile = openProfileFromHome(currentHome)
        currentProfile = checkNotNull(profile)
        undoFromProfileToHome(currentProfile, currentHome)
        profile = null
        waitOnUi("Undo did not restore A before B without hidden count") {
            orderInHome(currentHome, ID_A, ID_B) &&
                collectVisibleTexts(currentHome.surface).none { "hidden" in it }
        }

        // 6. All apps hidden: calm empty-Home card, Unavailable hidden, non-focusable card, rail guard, All apps reachability, Undo.
        profile = openProfileFromHome(currentHome)
        currentProfile = checkNotNull(profile)
        val fullExport = exportTransferFile(currentProfile)
        val allHidden = JSONObject(fullExport.toString())
        val allOrder = fullExport.getJSONObject("home").getJSONArray("order")
        val allHiddenList = JSONArray()
        for (i in 0 until allOrder.length()) allHiddenList.put(allOrder.getString(i))
        allHiddenList.put(missing)
        allHidden.getJSONObject("home").put("hidden", allHiddenList)
        writeImportFile(allHidden.toString(2))

        val allHiddenReview = openPreviewTransfer(currentProfile, "all-apps-hidden review") { texts ->
            texts.any {
                "will be hidden from Home." in it &&
                    "Unavailable hidden:" in it &&
                    missing in it
            }
        }
        injectKey(KeyEvent.KEYCODE_DPAD_LEFT)
        waitOnUi("See on Home not focused for all-hidden") {
            focusedDialogButtonText(allHiddenReview).equals("See on Home", ignoreCase = true)
        }
        injectKey(KeyEvent.KEYCODE_DPAD_CENTER)
        waitOnUi("All-hidden See on Home did not show empty-Home card") {
            val previewDlg = currentProfile.activeHomePreviewDialog
            previewDlg != null &&
                previewDlg.isShowing &&
                previewDlg.window?.decorView?.hasWindowFocus() == true &&
                dialogTexts(previewDlg).any { "All apps hidden from Home" in it }
        }
        injectKey(KeyEvent.KEYCODE_BACK)
        waitForReturnFromHomePreview(
            currentProfile,
            allHiddenReview,
            "Back from all-hidden preview did not focus See on Home",
        )
        injectKey(KeyEvent.KEYCODE_DPAD_RIGHT)
        waitOnUi("RIGHT did not focus Cancel for all-hidden") {
            focusedDialogButtonText(allHiddenReview).equals("Cancel", ignoreCase = true)
        }
        applyFromReviewDialog(currentProfile, currentHome)
        profile = null

        waitOnUi("All-hidden Home did not render calm empty card") {
            val texts = collectVisibleTexts(currentHome.surface)
            focusedContentDesc(currentHome.surface) == PROFILE_ROW &&
                "All apps hidden from Home" in texts &&
                ID_A !in currentHome.visibleComponentIds &&
                ID_B !in currentHome.visibleComponentIds
        }
        instrumentation.runOnMainSync {
            val card = currentHome.surface.findViewById<View>(R.id.home_all_hidden_card)
            assertNotNull("Expected home_all_hidden_card", card)
            assertEquals(View.VISIBLE, card.visibility)
            assertFalse("Empty-hidden card must be non-focusable", card.isFocusable)
        }
        injectKey(KeyEvent.KEYCODE_DPAD_RIGHT)
        waitOnUi("RIGHT on empty Home must stay on Layout profile") {
            focusedContentDesc(currentHome.surface) == PROFILE_ROW
        }
        injectKey(KeyEvent.KEYCODE_DPAD_UP)
        waitOnUi("UP from Layout profile must reach All apps") {
            focusedContentDesc(currentHome.surface) == ALL_APPS_ROW
        }
        injectKey(KeyEvent.KEYCODE_DPAD_RIGHT)
        waitOnUi("RIGHT on All apps with empty Home must stay on All apps") {
            focusedContentDesc(currentHome.surface) == ALL_APPS_ROW
        }

        // Open All apps from empty Home -> installed apps remain reachable -> Back returns to All apps.
        allApps = openAllAppsFromHome(currentHome)
        currentAllApps = checkNotNull(allApps)
        seekAllAppsComponent(currentAllApps, ID_A)
        injectKey(KeyEvent.KEYCODE_BACK)
        waitOnUi("Back from All apps on empty Home did not return to All apps tile") {
            currentHome.hasWindowFocus() && focusedContentDesc(currentHome.surface) == ALL_APPS_ROW
        }
        allApps = null

        // Undo restores clean visible state across restart.
        profile = openProfileFromHome(currentHome)
        currentProfile = checkNotNull(profile)
        undoFromProfileToHome(currentProfile, currentHome)
        profile = null
        home = openFreshHome(previous = currentHome)
        currentHome = checkNotNull(home)
        waitOnUi("Undo from all-hidden did not restore clean Home") {
            focusedContentDesc(currentHome.surface) == SETTINGS_ROW && orderInHome(currentHome, ID_A, ID_B)
        }

        // 7. v4 pkg: target + newApps.tv=hide: review lines, New badge, one-press promote, key-style preservation, Reset.
        profile = openProfileFromHome(currentHome)
        currentProfile = checkNotNull(profile)
        val v4Pkg = "pkg:$FIXTURE_PKG"
        val v4Profile = JSONObject()
            .put("version", 1)
            .put(
                "home",
                JSONObject()
                    .put("order", JSONArray().put(v4Pkg).put(ID_B))
                    .put("hidden", JSONArray())
                    .put("shown", JSONArray().put(v4Pkg))
                    .put(
                        "newApps",
                        JSONObject()
                            .put("tv", "hide")
                            .put("standard", "hide")
                            .put("position", "end"),
                    ),
            )
        writeImportFile(v4Profile.toString(2))
        openPreviewTransfer(currentProfile, "v4 newApps + pkg: preview") { texts ->
            texts.any {
                "• New apps: show -> hide (TV apps)" in it &&
                    "Matched by package: 1 app" in it &&
                    "$v4Pkg -> $ID_A" in it
            }
        }
        applyFromReviewDialog(currentProfile, currentHome)
        profile = null

        waitOnUi("v4 newApps.tv=hide should show A and hide B on Home") {
            ID_A in currentHome.visibleComponentIds && ID_B !in currentHome.visibleComponentIds
        }

        allApps = openAllAppsFromHome(currentHome)
        currentAllApps = checkNotNull(allApps)
        seekAllAppsComponent(currentAllApps, ID_B)
        instrumentation.runOnMainSync {
            val content = currentAllApps.findViewById<View>(android.R.id.content)
            assertEquals("$LABEL_B · New app", focusedContentDesc(content))
            assertTrue("Expected New badge text", "New" in collectVisibleTexts(content))
            assertTrue("Expected hidden pill desc", "$LABEL_B: ○ Hidden" in collectVisibleContentDescs(content))
        }
        injectKey(KeyEvent.KEYCODE_DPAD_RIGHT)
        waitOnUi("Visibility column not focused on New app B") {
            focusedContentDesc(currentAllApps.findViewById(android.R.id.content)) == "$LABEL_B: ○ Hidden"
        }
        injectKey(KeyEvent.KEYCODE_DPAD_CENTER)
        waitOnUi("One-press promote did not promote B and clear New badge") {
            val content = currentAllApps.findViewById<View>(android.R.id.content)
            !currentAllApps.isBusy &&
                focusedContentDesc(content) == "$LABEL_B: ✓ On Home" &&
                allAppsStatus(currentAllApps) == "$LABEL_B shown on Home." &&
                "$LABEL_B · New app" !in collectVisibleContentDescs(content)
        }
        instrumentation.runOnMainSync { homeRefreshes = currentHome.completedRefreshCount }
        injectKey(KeyEvent.KEYCODE_BACK)
        waitOnUi("Promoted B did not appear after A on Home") {
            currentHome.completedRefreshCount > homeRefreshes &&
                currentHome.hasWindowFocus() &&
                orderInHome(currentHome, ID_A, ID_B)
        }
        allApps = null

        profile = openProfileFromHome(currentHome)
        currentProfile = checkNotNull(profile)
        val exportedV4 = exportTransferFile(currentProfile)
        assertEquals(1, exportedV4.getInt("version"))
        val orderArr = exportedV4.getJSONObject("home").getJSONArray("order")
        val shownArr = exportedV4.getJSONObject("home").getJSONArray("shown")
        val exportedOrder = (0 until orderArr.length()).map { orderArr.getString(it) }
        val exportedShown = (0 until shownArr.length()).map { shownArr.getString(it) }
        assertTrue("Expected $v4Pkg preserved in order: $exportedOrder", v4Pkg in exportedOrder)
        assertTrue("Expected $v4Pkg and $ID_B in shown: $exportedShown", v4Pkg in exportedShown && ID_B in exportedShown)

        // Reset to default layout -> review dialog Cancel focused -> Apply -> restart -> clean state.
        chooseProfileRow(currentProfile, "Reset to default layout")
        waitOnUi("Reset review dialog did not open with Cancel focused") {
            val dlg = currentProfile.activeReviewDialog
            dlg != null &&
                dlg.isShowing &&
                dlg.window?.decorView?.hasWindowFocus() == true &&
                focusedDialogButtonText(dlg).equals("Cancel", ignoreCase = true)
        }
        applyFromReviewDialog(currentProfile, currentHome)
        profile = null

        home = openFreshHome(previous = currentHome)
        currentHome = checkNotNull(home)
        waitOnUi("Clean reset did not restore default Home") {
            currentHome.surface.focusedIndex == HomeNavigation.SETTINGS && orderInHome(currentHome, ID_A, ID_B)
        }
    }
}
