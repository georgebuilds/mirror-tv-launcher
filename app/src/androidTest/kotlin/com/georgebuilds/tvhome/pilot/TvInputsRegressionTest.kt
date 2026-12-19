package com.georgebuilds.tvhome.pilot

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Color
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import com.georgebuilds.tvhome.core.HomeAppearance
import com.georgebuilds.tvhome.core.HomeColorMode
import com.georgebuilds.tvhome.core.HomeLayout
import com.georgebuilds.tvhome.core.HomeProfile
import com.georgebuilds.tvhome.core.HomeTheme
import com.georgebuilds.tvhome.core.ItemConfig
import com.georgebuilds.tvhome.core.TvInputPort
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.util.UUID
import kotlin.math.pow

class TvInputsRegressionTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val store get() = LayoutStore(context)

    private val appA = "example.tv/example.tv.First"
    private val hdmi1Raw = "com.georgebuilds.tvhome.fixture/.Hdmi1/HW1"
    private val hdmi2Raw = "com.georgebuilds.tvhome.fixture/.Hdmi2/HW2"
    private val tunerRaw = "com.georgebuilds.tvhome.fixture/.Tuner/T0"
    private val hdmi1Key = "input:$hdmi1Raw"
    private val hdmi2Key = "input:$hdmi2Raw"
    private val tunerKey = "input:$tunerRaw"
    private val absentInputKey = "input:com.oem/.Hdmi4/HW8"

    private class MutableInputSource(initial: List<DiscoveredTvInput> = emptyList()) : TvInputDataSource {
        @Volatile var inputs: List<DiscoveredTvInput> = initial
        private val listeners = mutableListOf<() -> Unit>()

        override fun readInputs(context: Context): List<DiscoveredTvInput> = inputs

        override fun observe(context: Context, onChanged: () -> Unit): () -> Unit {
            synchronized(listeners) { listeners += onChanged }
            return { synchronized(listeners) { listeners -= onChanged } }
        }

        fun update(next: List<DiscoveredTvInput>) {
            inputs = next
            val snapshot = synchronized(listeners) { listeners.toList() }
            snapshot.forEach { it() }
        }
    }

    private fun fixtureInput(rawId: String, typeCode: Int, label: String, passthrough: Boolean): DiscoveredTvInput =
        DiscoveredTvInput(
            rawId = rawId,
            typeCode = typeCode,
            rawLabel = label,
            intent = PlatformTvInputDataSource.buildLaunchIntent(rawId, passthrough)
                .setPackage(DebugTvInputFixture.FIXTURE_PACKAGE),
            owningPackageName = DebugTvInputFixture.FIXTURE_PACKAGE,
        )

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

    private fun pressKey(activity: Activity, keyCode: Int) {
        instrumentation.runOnMainSync {
            activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        }
    }

    private fun collectTexts(root: View): List<String> {
        val out = mutableListOf<String>()
        fun walk(v: View) {
            if (v is TextView && v.visibility == View.VISIBLE && v.text.isNotEmpty()) {
                out += v.text.toString()
            }
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
        }
        walk(root)
        return out
    }

    private fun resetStore(profile: HomeProfile = HomeProfile()) {
        val current = store.active()
        if (current != profile) {
            assertEquals(LayoutStore.Result.SAVED, store.apply(current, profile))
        }
        if (store.undoSnapshot() != null) {
            val active = store.active()
            assertEquals(LayoutStore.Result.SAVED, store.saveHidden(active, active.hidden, null))
        }
    }

    private fun relativeLuminance(color: Int): Double {
        fun channel(value: Int): Double {
            val srgb = value / 255.0
            return if (srgb <= 0.03928) srgb / 12.92 else ((srgb + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(Color.red(color)) +
            0.7152 * channel(Color.green(color)) +
            0.0722 * channel(Color.blue(color))
    }

    private fun contrastRatio(first: Int, second: Int): Double {
        val l1 = relativeLuminance(first)
        val l2 = relativeLuminance(second)
        return (maxOf(l1, l2) + 0.05) / (minOf(l1, l2) + 0.05)
    }

    private fun withIsolatedStore(test: (LayoutStore) -> Unit) {
        val name = "test-tv-inputs-" + UUID.randomUUID()
        val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        val scoped = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(key: String, mode: Int) = prefs
        }
        val file = File(context.applicationInfo.dataDir, "shared_prefs/$name.xml")
        try {
            test(LayoutStore(scoped))
        } finally {
            file.deleteRecursively()
            File(file.path + ".bak").deleteRecursively()
            context.deleteSharedPreferences(name)
        }
    }

    @Test fun zeroInputDefaultOmitsInputChromeOnHomeAndAllApps() {
        File(context.filesDir, DebugTvInputFixture.FIXTURE_FILE).delete()
        resetStore()
        val allApps = openAllApps()
        try {
            waitOnUi("All apps did not load cleanly") {
                !allApps.isBusy && allApps.completedRefreshCount > 0
            }
            var texts = emptyList<String>()
            instrumentation.runOnMainSync {
                texts = collectTexts(allApps.findViewById(android.R.id.content))
            }
            assertFalse("Zero inputs must omit TV INPUTS header: $texts", "TV INPUTS" in texts)
            assertFalse("Zero inputs must omit APPS header: $texts", "APPS" in texts)
        } finally {
            instrumentation.runOnMainSync { allApps.finish() }
        }
    }

    @Test fun layoutProfileValidatesV1ItemLabelsAndInputIdsAndOmitsEmptyItems() = withIsolatedStore { isolated ->
        // Non-1 versions and retired flat top-level labels are rejected in unified v1.
        val versionRejects = listOf(
            """{"version":2,"home":{"order":["$hdmi1Key"]}}""",
            """{"version":3,"home":{"order":["$hdmi1Key"]}}""",
        )
        for (json in versionRejects) {
            val err = runCatching { LayoutProfile.read(json.byteInputStream()) }.exceptionOrNull()
            assertEquals(json, "Expected profile version 1.", err?.message)
        }
        assertTrue(runCatching { LayoutProfile.read("""{"version":1,"labels":{"$appA":"X"}}""".byteInputStream()) }.isFailure)

        // Malformed v1 items labels and input IDs
        val malformed = listOf(
            """{"version":1,"items":null}""",
            """{"version":1,"items":[]}""",
            """{"version":1,"items":{"bad":{"label":"PS5"}}}""",
            """{"version":1,"items":{"input:":{"label":"PS5"}}}""",
            """{"version":1,"items":{"input:bad space":{"label":"PS5"}}}""",
            """{"version":1,"items":{"$hdmi1Key":{"label":"   "}}}""",
            """{"version":1,"items":{"$hdmi1Key":{"label":"${"A".repeat(33)}"}}}""",
            """{"version":1,"items":{"$hdmi1Key":{"label":"PS5\nX"}}}""",
            """{"version":1,"items":{"$hdmi1Key":{"label":"A"},"$hdmi1Key":{"label":"B"}}}""",
            """{"version":1,"items":{"$hdmi1Key":{"label":123}}}""",
            """{"version":1,"items":{"$hdmi1Key":{"label":"A"}},"items":{"$hdmi2Key":{"label":"B"}}}""",
        )
        for (json in malformed) {
            assertTrue(json, runCatching { LayoutProfile.read(json.byteInputStream()) }.isFailure)
        }

        // Trim canonicalization & empty items omission on export
        val trimmed = LayoutProfile.read(
            """{"version":1,"home":{"order":["$hdmi1Key"]},"items":{"$hdmi1Key":{"label":"  PS5  "},"$absentInputKey":{"label":"Retro"}}}""".byteInputStream(),
        )
        val proposed = trimmed.propose(HomeProfile(), listOf(hdmi1Key, appA))
        assertEquals(mapOf(hdmi1Key to "PS5", absentInputKey to "Retro"), proposed.labels)
        assertEquals(LayoutStore.Result.SAVED, isolated.apply(HomeProfile(), proposed))
        assertEquals(proposed, isolated.active())

        val exportedWithItems = JSONObject(LayoutProfile.encode(proposed).toString(Charsets.UTF_8))
        assertTrue(exportedWithItems.has("items"))
        assertEquals("PS5", exportedWithItems.getJSONObject("items").getJSONObject(hdmi1Key).getString("label"))
        assertEquals("Retro", exportedWithItems.getJSONObject("items").getJSONObject(absentInputKey).getString("label"))

        val emptyItems = LayoutProfile.read("""{"version":1,"home":{"order":[]},"items":{}}""".byteInputStream())
            .propose(proposed, listOf(hdmi1Key, appA))
        assertEquals(emptyMap<String, String>(), emptyItems.labels)
        val exportedEmpty = JSONObject(LayoutProfile.encode(emptyItems).toString(Charsets.UTF_8))
        assertFalse("Empty items must be omitted on canonical export", exportedEmpty.has("items"))
    }

    @Test fun proposalDescriptionFormatsCustomLabelDiffsAndUnavailableInputs() {
        val hdmi1Default = Target(
            key = hdmi1Key,
            label = "HDMI 1",
            intent = Intent(),
            kind = TargetKind.TV_INPUT,
            defaultLabel = "HDMI 1",
            inputBadge = TvInputPort.badgeFor(TvInputPort.TYPE_HDMI, "HDMI 1"),
        )
        val hdmi1Ps5 = hdmi1Default.copy(label = "PS5")
        val tunerDefault = Target(
            key = tunerKey,
            label = "TV Tuner",
            intent = Intent(),
            kind = TargetKind.TV_INPUT,
            defaultLabel = "TV Tuner",
            inputBadge = TvInputPort.badgeFor(TvInputPort.TYPE_TUNER, "TV Tuner"),
        )
        val tunerAntenna = tunerDefault.copy(label = "Antenna TV")
        val appTarget = Target(appA, "First App", Intent())

        val current = HomeProfile(
            order = listOf(appA, hdmi1Key, tunerKey),
            hidden = setOf(absentInputKey),
            items = mapOf(
                tunerKey to ItemConfig(label = "Old Tuner"),
                "input:com.oem/.Old/HW9" to ItemConfig(label = "Gone"),
            ),
        )
        val proposed = HomeProfile(
            order = listOf(hdmi1Key, tunerKey, appA),
            hidden = setOf("input:com.oem/.NewHidden/HW7"),
            items = mapOf(
                hdmi1Key to ItemConfig(label = "PS5"),
                tunerKey to ItemConfig(label = "Antenna TV"),
                absentInputKey to ItemConfig(label = "Retro"),
            ),
        )
        val proposal = ProfileScreen.Proposal(
            current = current,
            proposed = proposed,
            before = listOf(appTarget, hdmi1Default, tunerDefault.copy(label = "Old Tuner")),
            after = listOf(hdmi1Ps5, tunerAntenna, appTarget),
            unavailable = emptyList(),
            installed = listOf(appTarget, hdmi1Default, tunerDefault.copy(label = "Old Tuner")),
        )
        val text = proposal.description(0)
        assertTrue(text, text.contains("• Custom labels: 2 -> 3"))
        assertTrue(text, text.contains("  Set label: HDMI 1 -> PS5"))
        assertTrue(text, text.contains("  Set label (unavailable): $absentInputKey -> Retro"))
        assertTrue(text, text.contains("  Rename: TV Tuner: Old Tuner -> Antenna TV"))
        assertTrue(text, text.contains("  Remove label (unavailable): input:com.oem/.Old/HW9 (Gone)"))
        assertTrue(text, text.contains("  Hide (unavailable input): input:com.oem/.NewHidden/HW7"))
        assertTrue(text, text.contains("  Stop hiding (unavailable input): $absentInputKey"))
        assertTrue(text, text.contains("1. PS5 · HDMI 1  (was 2)"))
        assertTrue(text, text.contains("2. Antenna TV · TV Tuner  (was 3)"))
        assertTrue(text, text.contains("Unavailable labels:\n$absentInputKey -> Retro"))

        // Unchanged custom labels shown only when non-empty
        val sameLabelsProposal = ProfileScreen.Proposal(
            current = proposed,
            proposed = proposed.copy(appearance = proposed.appearance.copy(theme = HomeTheme.HEARTH)),
            before = listOf(hdmi1Ps5, tunerAntenna, appTarget),
            after = listOf(hdmi1Ps5, tunerAntenna, appTarget),
            unavailable = emptyList(),
            installed = listOf(hdmi1Ps5, tunerAntenna, appTarget),
        )
        assertTrue(sameLabelsProposal.description(0).contains("Custom labels (3)"))

        // matches() catches unavailable label changes
        val changedUnavailable = proposal.copy(
            labelsDiff = proposal.labelsDiff.copy(unavailableLabels = listOf("input:com.oem/.Other/HW1")),
        )
        assertFalse(proposal.matches(changedUnavailable))
    }

    @Test fun liveInputCallbackUpdatesForegroundHomeAndClampsFocusOnRemoval() {
        val hdmi1 = fixtureInput(hdmi1Raw, TvInputPort.TYPE_HDMI, "HDMI 1", passthrough = true)
        val hdmi2 = fixtureInput(hdmi2Raw, TvInputPort.TYPE_HDMI, "HDMI 2", passthrough = true)
        val source = MutableInputSource(listOf(hdmi1, hdmi2))

        resetStore(HomeProfile(order = listOf(hdmi1Key, hdmi2Key), items = mapOf(hdmi1Key to ItemConfig(label = "PS5"))))
        val home = openHome()
        try {
            var refreshBefore = 0
            instrumentation.runOnMainSync {
                refreshBefore = home.completedRefreshCount
                home.tvInputDataSource = source
                home.refresh()
            }
            waitOnUi("Home did not load injected hardware inputs") {
                home.completedRefreshCount > refreshBefore &&
                    hdmi1Key in home.visibleComponentIds &&
                    hdmi2Key in home.visibleComponentIds
            }
            // Focus HDMI 1 (slot 0) via DPAD_RIGHT from Device settings.
            pressKey(home, KeyEvent.KEYCODE_DPAD_RIGHT)
            waitOnUi("Focus did not enter slot 0 (HDMI 1)") {
                home.surface.focusedIndex == 0 && home.visibleComponentIds.firstOrNull() == hdmi1Key
            }

            // Simulate live removal of HDMI 1 via TvInputCallback.
            instrumentation.runOnMainSync {
                refreshBefore = home.completedRefreshCount
                source.update(listOf(hdmi2))
            }
            waitOnUi("Home did not update when HDMI 1 was removed") {
                home.completedRefreshCount > refreshBefore &&
                    hdmi1Key !in home.visibleComponentIds &&
                    hdmi2Key in home.visibleComponentIds &&
                    home.surface.focusedIndex == 0
            }
            assertEquals(hdmi2Key, home.visibleComponentIds.first())
        } finally {
            instrumentation.runOnMainSync { home.finish() }
            resetStore()
        }
    }

    @Test fun allEightPalettesRenderInputBadgesAndSubtitlesWithWcagContrastAndGridParity() {
        val hdmi1 = Target(
            key = hdmi1Key,
            label = "PS5",
            intent = Intent(),
            kind = TargetKind.TV_INPUT,
            defaultLabel = "HDMI 1",
            inputBadge = TvInputPort.badgeFor(TvInputPort.TYPE_HDMI, "HDMI 1"),
        )
        val hdmi2 = Target(
            key = hdmi2Key,
            label = "HDMI 2",
            intent = Intent(),
            kind = TargetKind.TV_INPUT,
            defaultLabel = "HDMI 2",
            inputBadge = TvInputPort.badgeFor(TvInputPort.TYPE_HDMI, "HDMI 2"),
        )
        val app = Target(appA, "Jellyfin", Intent())
        val items = listOf(hdmi1, hdmi2, app)

        for (theme in HomeTheme.entries) {
            for (mode in HomeColorMode.entries) {
                val palette = HomePalette.of(theme, mode)
                val tag = "${theme.value}/${mode.value}"
                // Focused subtitle pill: text on surface (>= 4.5:1)
                assertTrue("$tag focused subtitle pill", contrastRatio(palette.text, palette.surface) >= 4.5)
                // Unfocused subtitle: secondaryText on surface (>= 4.5:1)
                assertTrue("$tag unfocused subtitle", contrastRatio(palette.secondaryText, palette.surface) >= 4.5)
                // Port icon: ring on art (focused) & text on art (unfocused) (>= 3.0:1 graphical)
                assertTrue("$tag focused port icon", contrastRatio(palette.ring, palette.art) >= 3.0)
                assertTrue("$tag unfocused port icon", contrastRatio(palette.text, palette.art) >= 3.0)

                for (layout in HomeLayout.entries) {
                    instrumentation.runOnMainSync {
                        val view = HomeView(context)
                        view.show(
                            apps = items,
                            appearance = HomeAppearance(theme = theme, colorMode = mode, layout = layout),
                            page = 0,
                            selected = 0,
                            isMoving = false,
                            message = "OK opens an app or input. Hold OK to move it.",
                        )
                        val wSpec = View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY)
                        val hSpec = View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY)
                        view.measure(wSpec, hSpec)
                        view.layout(0, 0, 1920, 1080)
                        val texts = collectTexts(view)
                        assertTrue("$tag/$layout missing PS5", "PS5" in texts)
                        assertTrue("$tag/$layout missing HDMI 1 subtitle", "HDMI 1" in texts)
                        assertTrue("$tag/$layout missing HDMI 2", "HDMI 2" in texts)
                        assertTrue("$tag/$layout missing Jellyfin", "Jellyfin" in texts)
                    }
                }
            }
        }
    }

    @Test fun unresolvableInputLaunchShowsErrorWithoutCrashing() {
        val broken = DiscoveredTvInput(
            rawId = "com.nonexistent.tv/.Broken/HW99",
            typeCode = TvInputPort.TYPE_HDMI,
            rawLabel = "HDMI 9",
            intent = Intent("com.georgebuilds.tvhome.NONEXISTENT_ACTION")
                .setPackage("com.nonexistent.tv.package.missing"),
            owningPackageName = "com.nonexistent.tv.package.missing",
        )
        val source = MutableInputSource(listOf(broken))
        resetStore(HomeProfile(order = listOf(broken.key)))
        val home = openHome()
        try {
            var refreshBefore = 0
            instrumentation.runOnMainSync {
                refreshBefore = home.completedRefreshCount
                home.tvInputDataSource = source
                home.refresh()
            }
            waitOnUi("Home did not load broken input") {
                home.completedRefreshCount > refreshBefore && broken.key in home.visibleComponentIds
            }
            pressKey(home, KeyEvent.KEYCODE_DPAD_RIGHT)
            waitOnUi("Broken input tile did not gain focus") { home.surface.focusedIndex == 0 }
            val refreshesBeforeClick = home.completedRefreshCount
            pressKey(home, KeyEvent.KEYCODE_DPAD_CENTER)
            waitOnUi("Failed input launch did not recover and refresh") {
                home.completedRefreshCount > refreshesBeforeClick && !home.isFinishing
            }
            assertNotNull(home.surface)
        } finally {
            instrumentation.runOnMainSync { home.finish() }
            resetStore()
        }
    }

    @Test fun resolveDefaultActivityEnforcesCategoryDefaultForImplicitTvInputIntents() {
        val pm = context.packageManager
        val validInputIntent = PlatformTvInputDataSource.buildLaunchIntent(hdmi1Raw, passthrough = true)
            .setPackage(DebugTvInputFixture.FIXTURE_PACKAGE)
        assertNotNull("Expected TvInputFixtureScreen with CATEGORY_DEFAULT to resolve", resolveDefaultActivity(pm, validInputIntent))

        // FixtureScreen declares MAIN/LEANBACK_LAUNCHER without CATEGORY_DEFAULT.
        val noDefaultCategoryIntent = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
            .setPackage(DebugTvInputFixture.FIXTURE_PACKAGE)
        @Suppress("DEPRECATION")
        assertNotNull("Expected flag 0 resolution to match non-DEFAULT activity", pm.resolveActivity(noDefaultCategoryIntent, 0))
        assertNull("Expected MATCH_DEFAULT_ONLY to reject activity missing CATEGORY_DEFAULT", resolveDefaultActivity(pm, noDefaultCategoryIntent))
    }
}
