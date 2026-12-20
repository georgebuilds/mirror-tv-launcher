package com.georgebuilds.tvhome.pilot

import android.app.AlertDialog
import android.view.KeyEvent
import android.view.View
import android.widget.Button
import com.georgebuilds.tvhome.core.HomeNavigation
import com.georgebuilds.tvhome.core.HomeProfile
import com.georgebuilds.tvhome.core.HomeSection
import com.georgebuilds.tvhome.core.NewAppsPolicy
import com.georgebuilds.tvhome.core.NewAppVisibility
import com.georgebuilds.tvhome.core.TargetId
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.FIXTURE_PKG
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.ID_A
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.ID_B
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.LABEL_A
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.LABEL_B
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.SETTINGS_ROW
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.applyFromReviewDialog
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.chooseProfileRow
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.collectVisibleTexts
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.dialogTexts
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.exportTransferFile
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.finishSafely
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.focusedContentDesc
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.focusedDialogButtonText
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.holdCenterUntilMoveMode
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.injectKey
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.instrumentation
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.layoutPrefsSnapshot
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.openFreshHome
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.openPreviewTransfer
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.openProfileFromHome
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.orderInHome
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.resetAppState
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.seekHomeComponent
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.seekProfileRow
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.shell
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
import org.junit.Before
import org.junit.Test

/**
 * Full end-to-end instrumentation coverage migrated from scripts/test-tv-layout.py:
 * Hold-OK reorder/cancel/save/restart/launch, transfer file export/preview/See on Home/apply,
 * malformed profile rejection, live catalog change during review, couch appearance quick settings,
 * diff preview, and Undo.
 */
class LayoutJourneyInstrumentedTest {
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

    private fun countFixtureLaunchEvents(): Int {
        val events = shell("logcat -b events -d -v brief")
        val launchRegex = Regex("/(?:wm|am)_(?:create_activity|new_intent)\\(")
        return events.lineSequence().count { line ->
            launchRegex.containsMatchIn(line) && "$FIXTURE_PKG/.FixtureScreen" in line
        }
    }

    private fun jsonArrayToList(array: JSONArray): List<String> =
        (0 until array.length()).map { array.getString(it) }

    @Test fun holdOkReorderCancelSaveRestartAndShortOkLaunch() {
        shell("logcat -b events -c")
        home = openFreshHome()
        val initialHome = checkNotNull(home)
        profile = openProfileFromHome(initialHome)
        val seedProfile = checkNotNull(profile)

        exportTransferFile(seedProfile)
        val seedJson = JSONObject()
            .put("version", 1)
            .put("home", JSONObject().put("order", JSONArray().put(ID_A).put(ID_B)))
            .toString()
        writeImportFile(seedJson)
        openPreviewTransfer(seedProfile, "legacy order seed") { texts ->
            texts.any { "1. $LABEL_A" in it }
        }
        applyFromReviewDialog(seedProfile, initialHome)
        profile = null

        seekHomeComponent(initialHome, ID_A)
        waitOnUi("Expected A before B with A focused") {
            orderInHome(initialHome, ID_A, ID_B) && focusedContentDesc(initialHome.surface) == LABEL_A
        }

        // Hold OK -> move right -> Back cancels without saving.
        holdCenterUntilMoveMode(initialHome, LABEL_A)
        injectKey(KeyEvent.KEYCODE_DPAD_RIGHT)
        waitOnUi("Move draft did not swap B before A") {
            initialHome.isMovingMode && orderInHome(initialHome, ID_B, ID_A)
        }
        injectKey(KeyEvent.KEYCODE_BACK)
        waitOnUi("Back did not cancel move and restore A before B") {
            !initialHome.isMovingMode &&
                orderInHome(initialHome, ID_A, ID_B) &&
                focusedContentDesc(initialHome.surface) == LABEL_A
        }

        // Hold OK again -> move right -> OK saves move.
        holdCenterUntilMoveMode(initialHome, LABEL_A)
        injectKey(KeyEvent.KEYCODE_DPAD_RIGHT)
        waitOnUi("Second move draft did not swap B before A") {
            initialHome.isMovingMode && orderInHome(initialHome, ID_B, ID_A)
        }
        injectKey(KeyEvent.KEYCODE_DPAD_CENTER)
        waitOnUi("OK did not commit reordered layout") {
            !initialHome.isMovingMode &&
                orderInHome(initialHome, ID_B, ID_A) &&
                focusedContentDesc(initialHome.surface) == LABEL_A
        }

        // Restart HomeScreen and verify order persists.
        home = openFreshHome(previous = initialHome)
        val restartedHome = checkNotNull(home)
        seekHomeComponent(restartedHome, ID_A)
        waitOnUi("Reordered layout did not persist after restart") {
            orderInHome(restartedHome, ID_B, ID_A) && focusedContentDesc(restartedHome.surface) == LABEL_A
        }

        // Zero fixture launches during hold/move/save; short OK launches fixture; Back restores focus.
        assertEquals("Hold/move/save must not launch the focused fixture", 0, countFixtureLaunchEvents())
        var refreshesBeforeLaunch = 0
        instrumentation.runOnMainSync { refreshesBeforeLaunch = restartedHome.completedRefreshCount }
        injectKey(KeyEvent.KEYCODE_DPAD_CENTER)
        waitForExternalWindowFocus(FIXTURE_PKG, listOf("TV Pilot Return Fixture is open"))
        injectKey(KeyEvent.KEYCODE_BACK)
        waitOnUi("Back from fixture did not restore Home with B before A and focus on A") {
            restartedHome.completedRefreshCount > refreshesBeforeLaunch &&
                restartedHome.hasWindowFocus() &&
                orderInHome(restartedHome, ID_B, ID_A) &&
                focusedContentDesc(restartedHome.surface) == LABEL_A
        }
        assertEquals("Short OK must launch fixture exactly once", 1, countFixtureLaunchEvents())
    }

    @Test fun reviewKeepsItsPageAndFocusAfterNavigatingHomePreviewSections() {
        home = openFreshHome()
        val screen = openProfileFromHome(checkNotNull(home))
        profile = screen
        val proposal = HomeProfile(
            sections = listOf(
                HomeSection("first", "Fixture One", listOf(ID_A)),
                HomeSection("second", "Fixture Two", listOf(ID_B)),
                HomeSection("absent", "Unavailable apps", (1..7).map { "pkg:com.example.missing$it" }),
            ),
            startFocus = TargetId.sectionRef("first"),
            shown = setOf(ID_A, ID_B),
            newApps = NewAppsPolicy(tv = NewAppVisibility.HIDE),
        )
        val savedPrefs = layoutPrefsSnapshot()
        writeImportFile(LayoutProfile.encode(proposal).toString(Charsets.UTF_8))
        val previewRow = "Preview transfer file"
        seekProfileRow(screen, previewRow)
        lateinit var openingCard: View
        instrumentation.runOnMainSync {
            openingCard = screen.menuRowCards.single { (label, _) -> label == previewRow }.second
        }
        waitOnUi("$previewRow did not have input focus before opening review") {
            screen.hasWindowFocus() && screen.window.currentFocus === openingCard
        }
        val review = openPreviewTransfer(screen, "first review page") { texts ->
            texts.any { it.startsWith("Page 1 of ") && LABEL_A in it }
        }

        fun pressPageButton(label: String) {
            instrumentation.runOnMainSync {
                val matches = arrayListOf<View>()
                checkNotNull(review.window).decorView.findViewsWithText(matches, label, View.FIND_VIEWS_WITH_TEXT)
                val button = matches.filterIsInstance<Button>().single { it.text.toString() == label }
                assertTrue(button.isEnabled && button.requestFocus())
            }
            injectKey(KeyEvent.KEYCODE_DPAD_CENTER)
        }

        pressPageButton("Next page")
        waitOnUi("Review did not advance to its unavailable items") {
            dialogTexts(review).any { it.startsWith("Page 2 of ") && "pkg:com.example.missing7" in it }
        }
        instrumentation.runOnMainSync {
            assertTrue(review.getButton(AlertDialog.BUTTON_NEUTRAL).requestFocus())
        }
        injectKey(KeyEvent.KEYCODE_DPAD_CENTER)
        waitOnUi("Home preview did not start in the first section") {
            val preview = screen.activeHomePreviewDialog ?: return@waitOnUi false
            preview.window?.decorView?.hasWindowFocus() == true && "Fixture One" in dialogTexts(preview)
        }
        injectKey(KeyEvent.KEYCODE_DPAD_DOWN)
        waitOnUi("Down did not move the Home preview to the second section") {
            val preview = screen.activeHomePreviewDialog ?: return@waitOnUi false
            "Fixture Two" in dialogTexts(preview) && LABEL_B in dialogTexts(preview)
        }

        injectKey(KeyEvent.KEYCODE_BACK)
        waitForReturnFromHomePreview(screen, review, "Back did not restore See on Home focus")
        waitOnUi("Returning from Home preview lost the review page") {
            dialogTexts(review).any { it.startsWith("Page 2 of ") }
        }
        pressPageButton("Previous page")
        waitOnUi("Previous page did not return to the first review page") {
            dialogTexts(review).any { it.startsWith("Page 1 of ") }
        }
        instrumentation.runOnMainSync {
            assertTrue(review.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus())
        }
        injectKey(KeyEvent.KEYCODE_DPAD_CENTER)
        waitOnUi("Cancel did not restore Profile window focus and input focus to the $previewRow card") {
            screen.activeReviewDialog == null && screen.hasWindowFocus() && screen.window.currentFocus === openingCard
        }
        assertEquals("Preview navigation and Cancel leave the saved profile and Undo intact", savedPrefs, layoutPrefsSnapshot())
    }

    @Test fun profileExportPreviewSeeOnHomeApplyInvalidFilesCatalogChangeUndoAndQuickSettings() {
        // Seed [ID_B, ID_A] so exported order starts with B before A (mirroring post-reorder state).
        home = openFreshHome()
        var currentHome = checkNotNull(home)
        profile = openProfileFromHome(currentHome)
        var currentProfile = checkNotNull(profile)
        writeImportFile(
            JSONObject()
                .put("version", 1)
                .put("home", JSONObject().put("order", JSONArray().put(ID_B).put(ID_A)))
                .toString(),
        )
        openPreviewTransfer(currentProfile, "seed B before A") { texts ->
            texts.any { "1. $LABEL_B" in it && "2. $LABEL_A" in it }
        }
        applyFromReviewDialog(currentProfile, currentHome)
        profile = null

        // Restart and open ProfileScreen to begin the full profile journey.
        home = openFreshHome(previous = currentHome)
        currentHome = checkNotNull(home)
        profile = openProfileFromHome(currentHome)
        currentProfile = checkNotNull(profile)

        val before = exportTransferFile(currentProfile)
        val savedPrefs = layoutPrefsSnapshot()
        val beforeIds = jsonArrayToList(before.getJSONObject("home").getJSONArray("order"))
        assertTrue(beforeIds.indexOf(ID_B) < beforeIds.indexOf(ID_A))

        val missing = "com.example.absent/com.example.absent.Entry"
        val edited = JSONObject()
            .put("version", 1)
            .put("home", JSONObject().put("order", JSONArray().put(ID_A).put(ID_B).put(missing)))
            .put(
                "appearance",
                JSONObject()
                    .put("theme", "hearth")
                    .put("colorMode", "light")
                    .put("layout", "list")
                    .put("railPosition", "right"),
            )
        val editedContent = edited.toString(2)
        writeImportFile(editedContent)

        val fullPreviewCheck: (List<String>) -> Boolean = { texts ->
            texts.any { text ->
                "1. $LABEL_A" in text &&
                    "2. $LABEL_B" in text &&
                    "Theme: Lumen -> Hearth" in text &&
                    "Mode: Dark -> Light" in text &&
                    "Layout: Grid -> List" in text &&
                    "Rail: Left -> Right" in text
            }
        }

        val reviewDlg = openPreviewTransfer(currentProfile, "full hearth light list preview", fullPreviewCheck)
        assertEquals("Preview must not write prefs", savedPrefs, layoutPrefsSnapshot())

        // DPAD_LEFT -> See on Home -> open read-only Home preview -> OK blocks launch -> Back returns to See on Home.
        injectKey(KeyEvent.KEYCODE_DPAD_LEFT)
        waitOnUi("DPAD_LEFT from Cancel must focus See on Home") {
            focusedDialogButtonText(reviewDlg).equals("See on Home", ignoreCase = true)
        }
        injectKey(KeyEvent.KEYCODE_DPAD_CENTER)
        waitOnUi("See on Home dialog did not open with Preview only banner") {
            val previewDlg = currentProfile.activeHomePreviewDialog
            previewDlg != null &&
                previewDlg.isShowing &&
                previewDlg.window?.decorView?.hasWindowFocus() == true &&
                dialogTexts(previewDlg).any { "Preview only." in it }
        }
        injectKey(KeyEvent.KEYCODE_DPAD_CENTER)
        waitOnUi("OK inside See on Home must not launch app or dismiss preview") {
            val previewDlg = currentProfile.activeHomePreviewDialog
            previewDlg != null &&
                previewDlg.isShowing &&
                previewDlg.window?.decorView?.hasWindowFocus() == true &&
                dialogTexts(previewDlg).any { "Preview only." in it }
        }
        assertEquals("See on Home must not write prefs", savedPrefs, layoutPrefsSnapshot())

        injectKey(KeyEvent.KEYCODE_BACK)
        waitForReturnFromHomePreview(
            currentProfile,
            reviewDlg,
            "Back from See on Home must return to review with See on Home focused",
        )
        injectKey(KeyEvent.KEYCODE_DPAD_RIGHT)
        waitOnUi("DPAD_RIGHT from See on Home must focus Cancel") {
            focusedDialogButtonText(reviewDlg).equals("Cancel", ignoreCase = true)
        }
        injectKey(KeyEvent.KEYCODE_DPAD_CENTER)
        waitOnUi("Cancel must dismiss review dialog and return focus to ProfileScreen") {
            currentProfile.activeReviewDialog == null &&
                currentProfile.hasWindowFocus() &&
                currentProfile.focusedRowLabel != null
        }
        assertEquals("Cancel must leave prefs untouched", savedPrefs, layoutPrefsSnapshot())

        // Preview again and Apply -> restart -> verify Hearth Light List on Home.
        openPreviewTransfer(currentProfile, "before apply", fullPreviewCheck)
        applyFromReviewDialog(currentProfile, currentHome)
        profile = null

        home = openFreshHome(previous = currentHome)
        currentHome = checkNotNull(home)
        seekHomeComponent(currentHome, ID_B)
        waitOnUi("Applied Hearth Light List did not persist A before B") {
            orderInHome(currentHome, ID_A, ID_B) && focusedContentDesc(currentHome.surface) == LABEL_B
        }

        profile = openProfileFromHome(currentHome)
        currentProfile = checkNotNull(profile)
        val after = exportTransferFile(currentProfile)
        val expectedOrder = listOf(ID_A, ID_B, missing) + beforeIds.filter { it != ID_A && it != ID_B }
        assertEquals(expectedOrder, jsonArrayToList(after.getJSONObject("home").getJSONArray("order")))
        val appAfter = after.getJSONObject("appearance")
        assertEquals(1, after.getInt("version"))
        assertEquals("hearth", appAfter.getString("theme"))
        assertEquals("light", appAfter.getString("colorMode"))
        assertEquals("list", appAfter.getString("layout"))
        assertEquals("right", appAfter.getString("railPosition"))

        // Malformed files must show Profile error without modifying prefs.
        val appliedPrefs = layoutPrefsSnapshot()
        val malformedPayloads = listOf(
            "truncated" to """{"version":1,"home":{"order":[""",
            "version" to """{"version":5,"home":{"order":[]}}""",
            "bad-escape" to """{"ver\sion":1,"home":{"order":[]}}""",
            "duplicate" to JSONObject()
                .put("version", 1)
                .put("home", JSONObject().put("order", JSONArray().put(ID_A).put(ID_A)))
                .toString(),
        )
        for ((name, badJson) in malformedPayloads) {
            writeImportFile(badJson)
            chooseProfileRow(currentProfile, "Preview transfer file")
            waitOnUi("Malformed payload '$name' did not display Profile error") {
                !currentProfile.isBusy &&
                    currentProfile.activeReviewDialog == null &&
                    currentProfile.statusText.startsWith("Profile error:")
            }
            assertEquals("Malformed payload '$name' modified prefs", appliedPrefs, layoutPrefsSnapshot())
        }

        // Catalog change while review dialog is open must refresh review with Cancel focused and leave prefs intact.
        writeImportFile(editedContent)
        val catalogReviewDlg = openPreviewTransfer(currentProfile, "before catalog change") { texts ->
            texts.any { "1. $LABEL_A" in it && "2. $LABEL_B" in it }
        }
        val userId = shell("am get-current-user").toInt()
        try {
            val disabled = shell("pm disable-user --user $userId $FIXTURE_PKG")
            assertTrue("Expected fixture disable-user to succeed: $disabled", "disabled-user" in disabled)
            injectKey(KeyEvent.KEYCODE_DPAD_RIGHT)
            waitOnUi("Apply button should gain focus before stale apply") {
                focusedDialogButtonText(catalogReviewDlg).equals("Apply", ignoreCase = true)
            }
            injectKey(KeyEvent.KEYCODE_DPAD_CENTER)
            waitOnUi("Stale apply did not reopen refreshed review dialog") {
                val refreshed = currentProfile.activeReviewDialog
                if (refreshed == null || !refreshed.isShowing || refreshed === catalogReviewDlg) return@waitOnUi false
                if (refreshed.window?.decorView?.hasWindowFocus() != true) return@waitOnUi false
                val texts = dialogTexts(refreshed)
                texts.contains("Apps or profile changed. Review again.") &&
                    focusedDialogButtonText(refreshed).equals("Cancel", ignoreCase = true) &&
                    texts.any { ID_A in it && ID_B in it } &&
                    texts.none { LABEL_A in it || LABEL_B in it }
            }
            injectKey(KeyEvent.KEYCODE_BACK)
            waitOnUi("Back did not dismiss refreshed review dialog") {
                currentProfile.activeReviewDialog == null && currentProfile.hasWindowFocus()
            }
            assertEquals("Stale apply must not modify prefs", appliedPrefs, layoutPrefsSnapshot())
        } finally {
            shell("pm default-state --user $userId $FIXTURE_PKG")
        }

        // Wait for package re-enable to be visible to PackageManager before Undo + restart.
        waitOnUi("Fixture package did not reappear after default-state") {
            JourneyTestSupport.context.readApps().any { it.key == ID_A }
        }

        // Undo restores B before A and clears Undo row.
        finishSafely(currentProfile)
        profile = null
        home = openFreshHome(previous = currentHome)
        currentHome = checkNotNull(home)
        profile = openProfileFromHome(currentHome)
        currentProfile = checkNotNull(profile)
        undoFromProfileToHome(currentProfile, currentHome)
        profile = null

        home = openFreshHome(previous = currentHome)
        currentHome = checkNotNull(home)
        seekHomeComponent(currentHome, ID_A)
        waitOnUi("Undo did not persist B before A across restart") {
            orderInHome(currentHome, ID_B, ID_A) && focusedContentDesc(currentHome.surface) == LABEL_A
        }

        profile = openProfileFromHome(currentHome)
        currentProfile = checkNotNull(profile)
        assertEquals(before.toString(), exportTransferFile(currentProfile).toString())
        assertFalse("Undo last change must be hidden after Undo", "Undo last change" in currentProfile.menuRowLabels)

        // Couch quick-settings journey: Theme/Mode toggles, session-start Undo collapse, wrap-around, Export, Diff Preview, Apply, Undo.
        seekProfileRow(currentProfile, "Theme")
        injectKey(KeyEvent.KEYCODE_DPAD_CENTER)
        waitOnUi("Theme toggle to Hearth failed") {
            !currentProfile.isBusy &&
                currentProfile.statusText == "Theme set to Hearth." &&
                "Undo last change" in currentProfile.menuRowLabels
        }
        seekProfileRow(currentProfile, "Theme")
        injectKey(KeyEvent.KEYCODE_DPAD_LEFT)
        waitOnUi("Returning Theme to session start Lumen must clear Undo") {
            !currentProfile.isBusy &&
                currentProfile.statusText == "Theme set to Lumen." &&
                "Undo last change" !in currentProfile.menuRowLabels
        }
        injectKey(KeyEvent.KEYCODE_DPAD_LEFT)
        waitOnUi("DPAD_LEFT from Lumen must wrap to Filament") {
            !currentProfile.isBusy && currentProfile.statusText == "Theme set to Filament."
        }
        injectKey(KeyEvent.KEYCODE_DPAD_RIGHT)
        waitOnUi("DPAD_RIGHT from Filament must wrap to Lumen") {
            !currentProfile.isBusy && currentProfile.statusText == "Theme set to Lumen."
        }
        injectKey(KeyEvent.KEYCODE_DPAD_RIGHT)
        waitOnUi("DPAD_RIGHT from Lumen must select Hearth") {
            !currentProfile.isBusy && currentProfile.statusText == "Theme set to Hearth."
        }
        seekProfileRow(currentProfile, "Mode")
        injectKey(KeyEvent.KEYCODE_DPAD_CENTER)
        waitOnUi("Mode toggle to Light failed") {
            !currentProfile.isBusy && currentProfile.statusText == "Mode set to Light."
        }
        val quickExported = exportTransferFile(currentProfile)
        assertEquals("hearth", quickExported.getJSONObject("appearance").getString("theme"))
        assertEquals("light", quickExported.getJSONObject("appearance").getString("colorMode"))

        val gladeDark = JSONObject(quickExported.toString())
        gladeDark.getJSONObject("appearance").put("theme", "glade").put("colorMode", "dark")
        writeImportFile(gladeDark.toString(2))
        openPreviewTransfer(currentProfile, "diff preview Hearth Light -> Glade Dark") { texts ->
            texts.any {
                "Theme: Hearth -> Glade" in it &&
                    "Mode: Light -> Dark" in it &&
                    "Unchanged:" in it
            }
        }
        applyFromReviewDialog(currentProfile, currentHome)
        profile = null

        profile = openProfileFromHome(currentHome)
        currentProfile = checkNotNull(profile)
        waitOnUi("Glade Dark values not shown in ProfileScreen") {
            val texts = collectVisibleTexts(currentProfile.findViewById(android.R.id.content))
            "Glade" in texts && "Dark" in texts
        }
        undoFromProfileToHome(currentProfile, currentHome)
        profile = null

        profile = openProfileFromHome(currentHome)
        currentProfile = checkNotNull(profile)
        val restoredQuick = exportTransferFile(currentProfile)
        assertEquals("hearth", restoredQuick.getJSONObject("appearance").getString("theme"))
        assertEquals("light", restoredQuick.getJSONObject("appearance").getString("colorMode"))
        assertFalse("Undo must be absent after undoing Glade Dark", "Undo last change" in currentProfile.menuRowLabels)

        // Restore Lumen Dark via D-pad Left/Right -> Back -> restart -> Device settings focused.
        seekProfileRow(currentProfile, "Theme")
        injectKey(KeyEvent.KEYCODE_DPAD_LEFT)
        waitOnUi("Restore Theme Lumen failed") {
            !currentProfile.isBusy && currentProfile.statusText == "Theme set to Lumen."
        }
        seekProfileRow(currentProfile, "Mode")
        injectKey(KeyEvent.KEYCODE_DPAD_RIGHT)
        waitOnUi("Restore Mode Dark failed") {
            !currentProfile.isBusy && currentProfile.statusText == "Mode set to Dark."
        }
        injectKey(KeyEvent.KEYCODE_BACK)
        waitOnUi("Back did not return to HomeScreen") {
            currentProfile.isFinishing || currentProfile.isDestroyed
        }
        profile = null

        home = openFreshHome(previous = currentHome)
        currentHome = checkNotNull(home)
        waitOnUi("Device settings not focused on restart") {
            currentHome.surface.focusedIndex == HomeNavigation.SETTINGS &&
                focusedContentDesc(currentHome.surface) == SETTINGS_ROW
        }
    }
}
