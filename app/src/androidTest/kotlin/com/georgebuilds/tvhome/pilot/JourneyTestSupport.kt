package com.georgebuilds.tvhome.pilot

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import com.georgebuilds.tvhome.core.HomeNavigation
import com.georgebuilds.tvhome.core.RailPosition
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import java.io.File

internal object JourneyTestSupport {
    const val PILOT_PKG = "com.georgebuilds.tvhome.pilot"
    const val FIXTURE_PKG = "com.georgebuilds.tvhome.fixture"
    const val ID_A = "$FIXTURE_PKG/$FIXTURE_PKG.FixtureScreen"
    const val ID_B = "$FIXTURE_PKG/$FIXTURE_PKG.SecondFixture"
    const val LABEL_A = "TV Pilot Return Fixture"
    const val LABEL_B = "TV Pilot Second Fixture"
    const val SETTINGS_ROW = "Device settings"
    const val ALL_APPS_ROW = "All apps"
    const val PROFILE_ROW = "Layout profile"

    val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    val context: Context get() = instrumentation.targetContext
    val store: LayoutStore get() = LayoutStore(context)

    fun openPhoneEditorSession(profile: ProfileScreen): ProfileScreen.PhoneEditorSession {
        lateinit var session: Lazy<ProfileScreen.PhoneEditorSession>
        instrumentation.runOnMainSync { session = profile.beginPhoneEditorSession() }
        return session.value
    }

    val HomeScreen.surface: HomeView
        get() = findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as HomeView

    fun resetAppState() {
        ProfileSyncCoordinator.get(context).disconnect(keepOverrides = true)
        DeviceIdentityPrefs(context).setTvName(null)
        context.getSharedPreferences("layout", Context.MODE_PRIVATE).edit().clear().commit()
        for (name in listOf(
            "layout-import.json",
            "layout-export.json",
            "import.tmp",
            DebugTvInputFixture.FIXTURE_FILE,
            "debug-tv-inputs.tmp",
            ProfileSyncCoordinator.DEBUG_SEED_FILE,
            "debug-sync-seed.tmp",
        )) {
            File(context.filesDir, name).delete()
        }
    }

    fun layoutPrefsSnapshot(): Map<String, Any?> =
        context.getSharedPreferences("layout", Context.MODE_PRIVATE).all.toMap()

    fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(
            instrumentation.uiAutomation.executeShellCommand(command),
        ).bufferedReader().use { it.readText().trim() }

    fun waitOnUi(label: String, timeoutMs: Long = 25_000L, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            var ready = false
            instrumentation.runOnMainSync { ready = condition() }
            if (ready) return
            SystemClock.sleep(50)
        }
        fail(label)
    }

    fun waitOffUi(label: String, timeoutMs: Long = 25_000L, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(50)
        }
        fail(label)
    }

    fun injectKey(keyCode: Int) {
        val source = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_CENTER,
            -> InputDevice.SOURCE_DPAD
            else -> InputDevice.SOURCE_KEYBOARD
        }
        val downTime = SystemClock.uptimeMillis()
        val down = KeyEvent(
            downTime,
            downTime,
            KeyEvent.ACTION_DOWN,
            keyCode,
            0,
            0,
            KeyCharacterMap.VIRTUAL_KEYBOARD,
            0,
            0,
            source,
        )
        val up = KeyEvent(
            downTime,
            downTime + 20L,
            KeyEvent.ACTION_UP,
            keyCode,
            0,
            0,
            KeyCharacterMap.VIRTUAL_KEYBOARD,
            0,
            0,
            source,
        )
        assertTrue("Failed to inject DOWN for key $keyCode", instrumentation.uiAutomation.injectInputEvent(down, true))
        assertTrue("Failed to inject UP for key $keyCode", instrumentation.uiAutomation.injectInputEvent(up, true))
        instrumentation.waitForIdleSync()
    }

    fun pressKeyOnActivity(activity: Activity, keyCode: Int) {
        instrumentation.runOnMainSync {
            activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        }
    }

    fun holdCenterUntilMoveMode(home: HomeScreen, expectedLabel: String) {
        waitOnUi("Home window must have focus before long-press") { home.hasWindowFocus() }
        val downTime = SystemClock.uptimeMillis()
        val down = KeyEvent(
            downTime,
            downTime,
            KeyEvent.ACTION_DOWN,
            KeyEvent.KEYCODE_DPAD_CENTER,
            0,
            0,
            KeyCharacterMap.VIRTUAL_KEYBOARD,
            0,
            0,
            InputDevice.SOURCE_DPAD,
        )
        assertTrue("Failed to inject hold DOWN", instrumentation.uiAutomation.injectInputEvent(down, true))
        try {
            waitOnUi("Move mode did not start for $expectedLabel") {
                home.isMovingMode &&
                    collectVisibleTexts(home.surface).any { it.startsWith("Moving $expectedLabel") } &&
                    focusedContentDesc(home.surface) == expectedLabel
            }
        } finally {
            val up = KeyEvent(
                downTime,
                SystemClock.uptimeMillis(),
                KeyEvent.ACTION_UP,
                KeyEvent.KEYCODE_DPAD_CENTER,
                0,
                0,
                KeyCharacterMap.VIRTUAL_KEYBOARD,
                0,
                0,
                InputDevice.SOURCE_DPAD,
            )
            instrumentation.uiAutomation.injectInputEvent(up, true)
            instrumentation.waitForIdleSync()
        }
        waitOnUi("Move mode should stay active after releasing OK") {
            home.isMovingMode &&
                collectVisibleTexts(home.surface).any { it.startsWith("Moving $expectedLabel") } &&
                focusedContentDesc(home.surface) == expectedLabel
        }
    }

    fun finishSafely(activity: Activity?) {
        if (activity == null) return
        instrumentation.runOnMainSync {
            if (!activity.isFinishing && !activity.isDestroyed) {
                activity.finish()
            }
        }
        val deadline = SystemClock.elapsedRealtime() + 10_000L
        while (SystemClock.elapsedRealtime() < deadline) {
            var destroyed = false
            instrumentation.runOnMainSync { destroyed = activity.isDestroyed }
            if (destroyed) return
            SystemClock.sleep(50)
        }
    }

    fun openFreshHome(previous: HomeScreen? = null): HomeScreen {
        if (previous != null) {
            finishSafely(previous)
        }
        val home = instrumentation.startActivitySync(
            Intent(context, HomeScreen::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        ) as HomeScreen
        if (previous != null) {
            assertTrue("Expected a fresh HomeScreen instance on restart", home !== previous)
        }
        waitOnUi("HomeScreen did not finish initial refresh with window focus") {
            home.completedRefreshCount > 0 && home.hasWindowFocus()
        }
        return home
    }

    fun collectVisibleTexts(root: View): List<String> {
        val out = mutableListOf<String>()
        fun walk(v: View) {
            if (v.visibility != View.VISIBLE) return
            if (v is TextView) {
                val text = v.text?.toString().orEmpty()
                if (text.isNotEmpty()) out += text
            }
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
        }
        walk(root)
        return out
    }

    fun collectVisibleLabels(root: View): List<String> {
        val out = mutableListOf<String>()
        fun walk(v: View) {
            if (v.visibility != View.VISIBLE) return
            val label = (v as? TextView)?.text?.toString()?.takeIf { it.isNotEmpty() }
                ?: v.contentDescription?.toString()?.takeIf { it.isNotEmpty() }
            if (label != null) out += label
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
        }
        walk(root)
        return out
    }

    fun collectVisibleContentDescs(root: View): List<String> {
        val out = mutableListOf<String>()
        fun walk(v: View) {
            if (v.visibility != View.VISIBLE) return
            val desc = v.contentDescription?.toString().orEmpty()
            if (desc.isNotEmpty()) out += desc
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
        }
        walk(root)
        return out
    }

    fun focusedContentDesc(root: View): String? =
        root.findFocus()?.contentDescription?.toString()

    fun findVisibleViewByLabel(root: View, label: String): View? {
        if (root.visibility != View.VISIBLE) return null
        val text = (root as? TextView)?.text?.toString()
        val desc = root.contentDescription?.toString()
        if (text == label || desc == label) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                val found = findVisibleViewByLabel(root.getChildAt(i), label)
                if (found != null) return found
            }
        }
        return null
    }

    fun screenBounds(view: View): Rect {
        val loc = IntArray(2)
        view.getLocationOnScreen(loc)
        return Rect(loc[0], loc[1], loc[0] + view.width, loc[1] + view.height)
    }

    fun orderInHome(home: HomeScreen, firstKey: String, secondKey: String): Boolean {
        val ids = home.visibleComponentIds
        val first = ids.indexOf(firstKey)
        val second = ids.indexOf(secondKey)
        return first >= 0 && second >= 0 && first < second
    }

    /** Navigates HomeScreen using real D-pad keys to a rail control or visible component key. */
    fun seekHomeControl(home: HomeScreen, targetIndex: Int) {
        assertTrue(targetIndex in setOf(HomeNavigation.SETTINGS, HomeNavigation.ALL_APPS, HomeNavigation.PROFILE))
        waitOnUi("HomeScreen window focus before rail seek") { home.hasWindowFocus() }
        val railOrder = listOf(HomeNavigation.SETTINGS, HomeNavigation.ALL_APPS, HomeNavigation.PROFILE)
        val railPos = store.active().appearance.railPosition
        val toRailKey = if (railPos == RailPosition.LEFT) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
        for (attempt in 0 until 40) {
            var current = HomeNavigation.SETTINGS
            instrumentation.runOnMainSync { current = home.surface.focusedIndex }
            if (current == targetIndex) return
            val key = when {
                current in railOrder -> {
                    val curIdx = railOrder.indexOf(current)
                    val wantIdx = railOrder.indexOf(targetIndex)
                    if (wantIdx > curIdx) KeyEvent.KEYCODE_DPAD_DOWN else KeyEvent.KEYCODE_DPAD_UP
                }
                current == HomeNavigation.SETUP_PRIMARY || current == HomeNavigation.SETUP_SKIP ->
                    KeyEvent.KEYCODE_DPAD_DOWN
                else -> toRailKey
            }
            injectKey(key)
        }
        fail("Could not reach Home rail control $targetIndex; focused=${home.surface.focusedIndex}")
    }

    fun seekHomeComponent(home: HomeScreen, componentKey: String) {
        waitOnUi("Component $componentKey not visible on Home") {
            home.hasWindowFocus() && componentKey in home.visibleComponentIds
        }
        var targetIndex = -1
        instrumentation.runOnMainSync { targetIndex = home.visibleComponentIds.indexOf(componentKey) }
        assertTrue("Expected $componentKey visible on Home", targetIndex >= 0)
        val appearance = store.active().appearance
        val columns = appearance.layout.columns
        val toAppsKey = if (appearance.railPosition == RailPosition.LEFT) {
            KeyEvent.KEYCODE_DPAD_RIGHT
        } else {
            KeyEvent.KEYCODE_DPAD_LEFT
        }
        // Step into app area if currently on rail or setup card.
        for (attempt in 0 until 10) {
            var current = HomeNavigation.SETTINGS
            instrumentation.runOnMainSync { current = home.surface.focusedIndex }
            if (current >= 0) break
            val key = if (current == HomeNavigation.SETUP_PRIMARY || current == HomeNavigation.SETUP_SKIP) {
                KeyEvent.KEYCODE_DPAD_DOWN
            } else {
                toAppsKey
            }
            injectKey(key)
        }
        for (attempt in 0 until 120) {
            var current = -1
            instrumentation.runOnMainSync { current = home.surface.focusedIndex }
            if (current == targetIndex) return
            assertTrue("Expected focus in apps grid while seeking $componentKey, got $current", current >= 0)
            val currentRow = current / columns
            val targetRow = targetIndex / columns
            val currentCol = current % columns
            val targetCol = targetIndex % columns
            val key = when {
                currentRow < targetRow -> KeyEvent.KEYCODE_DPAD_DOWN
                currentRow > targetRow -> KeyEvent.KEYCODE_DPAD_UP
                currentCol < targetCol -> KeyEvent.KEYCODE_DPAD_RIGHT
                else -> KeyEvent.KEYCODE_DPAD_LEFT
            }
            injectKey(key)
        }
        fail("Could not reach Home component $componentKey (index=$targetIndex, focused=${home.surface.focusedIndex})")
    }

    fun openProfileFromHome(home: HomeScreen): ProfileScreen {
        seekHomeControl(home, HomeNavigation.PROFILE)
        val monitor = instrumentation.addMonitor(ProfileScreen::class.java.name, null, false)
        return try {
            injectKey(KeyEvent.KEYCODE_DPAD_CENTER)
            val profile = monitor.waitForActivityWithTimeout(15_000L) as? ProfileScreen
            assertNotNull("Expected ProfileScreen to open from Layout profile tile", profile)
            val screen = checkNotNull(profile)
            waitOnUi("ProfileScreen did not finish loading with Theme focused") {
                !screen.isBusy && screen.hasWindowFocus() && screen.focusedRowLabel == "Theme"
            }
            screen
        } finally {
            instrumentation.removeMonitor(monitor)
        }
    }

    fun openAllAppsFromHome(home: HomeScreen): AllAppsScreen {
        seekHomeControl(home, HomeNavigation.ALL_APPS)
        val monitor = instrumentation.addMonitor(AllAppsScreen::class.java.name, null, false)
        return try {
            injectKey(KeyEvent.KEYCODE_DPAD_CENTER)
            val allApps = monitor.waitForActivityWithTimeout(15_000L) as? AllAppsScreen
            assertNotNull("Expected AllAppsScreen to open from All apps tile", allApps)
            val screen = checkNotNull(allApps)
            waitOnUi("AllAppsScreen did not finish loading with window focus") {
                !screen.isBusy && screen.completedRefreshCount > 0 && screen.hasWindowFocus() && screen.currentFocus != null
            }
            screen
        } finally {
            instrumentation.removeMonitor(monitor)
        }
    }

    fun seekProfileRow(profile: ProfileScreen, label: String) {
        waitOnUi("ProfileScreen ready before seeking $label") {
            !profile.isBusy && profile.hasWindowFocus() && profile.menuRowLabels.contains(label)
        }
        for (attempt in 0 until 60) {
            var labels = emptyList<String>()
            var focused: String? = null
            instrumentation.runOnMainSync {
                labels = profile.menuRowLabels
                focused = profile.focusedRowLabel
            }
            if (focused == label) return
            val targetIdx = labels.indexOf(label)
            val currentIdx = labels.indexOf(focused)
            assertTrue("Row '$label' missing from ProfileScreen: $labels", targetIdx >= 0)
            val key = if (currentIdx < 0 || targetIdx > currentIdx) {
                KeyEvent.KEYCODE_DPAD_DOWN
            } else {
                KeyEvent.KEYCODE_DPAD_UP
            }
            injectKey(key)
        }
        fail("Could not focus ProfileScreen row '$label'; focused=${profile.focusedRowLabel}")
    }

    fun seekProfileRowById(profile: ProfileScreen, viewId: Int) {
        waitOnUi("ProfileScreen ready before seeking row id $viewId") {
            !profile.isBusy && profile.hasWindowFocus() && profile.findViewById<View>(viewId) != null
        }
        for (attempt in 0 until 60) {
            var cards = emptyList<Pair<String, View>>()
            var focusedLabel: String? = null
            instrumentation.runOnMainSync {
                cards = profile.menuRowCards
                focusedLabel = profile.focusedRowLabel
            }
            val targetIdx = cards.indexOfFirst { it.second.id == viewId }
            assertTrue("Row id $viewId not found in ProfileScreen", targetIdx >= 0)
            if (cards[targetIdx].first == focusedLabel && cards[targetIdx].second.isFocused) return
            val currentIdx = cards.indexOfFirst { it.first == focusedLabel }
            val key = if (currentIdx < 0 || targetIdx > currentIdx) {
                KeyEvent.KEYCODE_DPAD_DOWN
            } else {
                KeyEvent.KEYCODE_DPAD_UP
            }
            injectKey(key)
        }
        fail("Could not focus ProfileScreen row id $viewId; focused=${profile.focusedRowLabel}")
    }

    fun chooseProfileRow(profile: ProfileScreen, label: String) {
        seekProfileRow(profile, label)
        injectKey(KeyEvent.KEYCODE_DPAD_CENTER)
    }

    fun writeImportFile(json: String) {
        val tmp = File(context.filesDir, "import.tmp")
        val target = File(context.filesDir, "layout-import.json")
        tmp.writeText(json, Charsets.UTF_8)
        assertTrue("Failed to atomically move layout-import.json", tmp.renameTo(target))
    }

    fun exportTransferFile(profile: ProfileScreen): JSONObject {
        chooseProfileRow(profile, "Export transfer file")
        waitOnUi("Export transfer file did not complete") {
            !profile.isBusy && profile.statusText == "Exported layout-export.json"
        }
        val exportedFile = File(context.filesDir, "layout-export.json")
        assertTrue("Expected layout-export.json to exist", exportedFile.exists())
        return JSONObject(exportedFile.readText(Charsets.UTF_8))
    }

    fun dialogTexts(dialog: Dialog): List<String> {
        val decor = dialog.window?.decorView ?: return emptyList()
        return collectVisibleTexts(decor)
    }

    fun focusedDialogButtonText(dialog: AlertDialog): String? {
        val focused = dialog.window?.currentFocus as? Button ?: return null
        return focused.text?.toString()
    }

    fun openPreviewTransfer(
        profile: ProfileScreen,
        description: String = "Preview transfer file dialog",
        predicate: (List<String>) -> Boolean = { true },
    ): AlertDialog {
        chooseProfileRow(profile, "Preview transfer file")
        waitOnUi("$description did not open with Cancel focused") {
            val dlg = profile.activeReviewDialog
            dlg != null &&
                dlg.isShowing &&
                dlg.window?.decorView?.hasWindowFocus() == true &&
                focusedDialogButtonText(dlg).equals("Cancel", ignoreCase = true) &&
                predicate(dialogTexts(dlg))
        }
        return checkNotNull(profile.activeReviewDialog)
    }

    fun waitForReturnFromHomePreview(
        profile: ProfileScreen,
        reviewDialog: AlertDialog,
        label: String,
    ) {
        waitOnUi(label) {
            profile.activeHomePreviewDialog == null &&
                reviewDialog.isShowing &&
                reviewDialog.window?.decorView?.hasWindowFocus() == true &&
                focusedDialogButtonText(reviewDialog).equals("See on Home", ignoreCase = true)
        }
    }

    fun applyFromReviewDialog(profile: ProfileScreen, home: HomeScreen) {
        var dlg: AlertDialog? = null
        var refreshesBefore = 0
        instrumentation.runOnMainSync {
            dlg = profile.activeReviewDialog
            refreshesBefore = home.completedRefreshCount
        }
        focusDialogButton(checkNotNull(dlg), "Apply")
        injectKey(KeyEvent.KEYCODE_DPAD_CENTER)
        waitOnUi("ProfileScreen did not finish and return to Home after Apply") {
            profile.isFinishing || profile.isDestroyed
        }
        waitOnUi("HomeScreen did not refresh and regain window focus after Apply") {
            home.completedRefreshCount > refreshesBefore && home.hasWindowFocus()
        }
    }

    /** Moves focus inside an AlertDialog using real D-pad keys until the target button has focus. */
    fun focusDialogButton(dialog: AlertDialog, label: String) {
        waitOnUi("Dialog window focus before seeking '$label'") {
            dialog.isShowing && dialog.window?.decorView?.hasWindowFocus() == true
        }
        var currentFocused: String? = null
        instrumentation.runOnMainSync { currentFocused = focusedDialogButtonText(dialog) }
        if (currentFocused.equals(label, ignoreCase = true)) return

        for (key in listOf(
            KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN,
        )) {
            for (step in 0 until 5) {
                injectKey(key)
                instrumentation.runOnMainSync { currentFocused = focusedDialogButtonText(dialog) }
                if (currentFocused.equals(label, ignoreCase = true)) return
            }
        }
        var buttons = emptyList<String>()
        instrumentation.runOnMainSync {
            buttons = listOf(
                AlertDialog.BUTTON_NEGATIVE,
                AlertDialog.BUTTON_NEUTRAL,
                AlertDialog.BUTTON_POSITIVE,
            ).mapNotNull { dialog.getButton(it)?.takeIf { b -> b.visibility == View.VISIBLE }?.text?.toString() }
        }
        fail("Could not focus dialog button '$label'; visible buttons=$buttons, focused=$currentFocused")
    }

    fun undoFromProfileToHome(profile: ProfileScreen, home: HomeScreen) {
        var refreshesBefore = 0
        instrumentation.runOnMainSync { refreshesBefore = home.completedRefreshCount }
        chooseProfileRow(profile, "Undo last change")
        waitOnUi("ProfileScreen did not finish after Undo") {
            profile.isFinishing || profile.isDestroyed
        }
        waitOnUi("HomeScreen did not refresh after Undo") {
            home.completedRefreshCount > refreshesBefore && home.hasWindowFocus()
        }
    }

    fun waitForExternalWindowFocus(packageName: String, expectedTexts: List<String> = emptyList()) {
        waitOffUi("External window $packageName did not gain input focus with $expectedTexts") {
            val dump = shell("dumpsys window")
            val hasFocus = dump.lineSequence().any { "mCurrentFocus=" in it && "$packageName/" in it }
            if (!hasFocus) return@waitOffUi false
            if (expectedTexts.isEmpty()) return@waitOffUi true
            val root = instrumentation.uiAutomation.rootInActiveWindow ?: return@waitOffUi false
            val texts = collectAccessibilityTexts(root)
            val joined = texts.joinToString("\n")
            expectedTexts.all { it in joined }
        }
    }

    private fun collectAccessibilityTexts(node: AccessibilityNodeInfo): List<String> {
        val out = mutableListOf<String>()
        fun walk(current: AccessibilityNodeInfo?) {
            if (current == null) return
            current.text?.toString()?.takeIf { it.isNotEmpty() }?.let { out += it }
            current.contentDescription?.toString()?.takeIf { it.isNotEmpty() }?.let { out += it }
            for (i in 0 until current.childCount) {
                walk(current.getChild(i))
            }
        }
        walk(node)
        return out
    }

    fun assertOrder(list: List<String>, first: String, second: String) {
        val a = list.indexOf(first)
        val b = list.indexOf(second)
        assertTrue("Expected '$first' before '$second' in $list (indices $a, $b)", a >= 0 && b >= 0 && a < b)
    }

    fun assertHomeFocusedIndex(home: HomeScreen, expectedIndex: Int) {
        var actual = Int.MIN_VALUE
        instrumentation.runOnMainSync { actual = home.surface.focusedIndex }
        assertEquals(expectedIndex, actual)
    }

    fun waitLongPressTimeoutElapsed() {
        SystemClock.sleep(ViewConfiguration.getLongPressTimeout().toLong() + 200L)
    }
}
