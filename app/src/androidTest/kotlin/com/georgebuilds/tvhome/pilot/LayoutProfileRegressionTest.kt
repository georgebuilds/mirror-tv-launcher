package com.georgebuilds.tvhome.pilot

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.SystemClock
import android.view.View
import androidx.test.platform.app.InstrumentationRegistry
import com.georgebuilds.tvhome.core.AmbientConfig
import com.georgebuilds.tvhome.core.AppKind
import com.georgebuilds.tvhome.core.CANONICAL_PROFILE_VERSION
import com.georgebuilds.tvhome.core.DeviceIdentity
import com.georgebuilds.tvhome.core.DeviceMatch
import com.georgebuilds.tvhome.core.DeviceOverlay
import com.georgebuilds.tvhome.core.FieldPatch
import com.georgebuilds.tvhome.core.FleetDocument
import com.georgebuilds.tvhome.core.FleetProfile
import com.georgebuilds.tvhome.core.HiddenAppsDiff
import com.georgebuilds.tvhome.core.HomeAppearance
import com.georgebuilds.tvhome.core.HomeColorMode
import com.georgebuilds.tvhome.core.HomeFont
import com.georgebuilds.tvhome.core.HomeHeader
import com.georgebuilds.tvhome.core.HomeHeaderPatch
import com.georgebuilds.tvhome.core.HomeLayout
import com.georgebuilds.tvhome.core.HomeNavigation
import com.georgebuilds.tvhome.core.HomeProfile
import com.georgebuilds.tvhome.core.HomeSection
import com.georgebuilds.tvhome.core.HomeTheme
import com.georgebuilds.tvhome.core.HookPanel
import com.georgebuilds.tvhome.core.ItemConfig
import com.georgebuilds.tvhome.core.LabelsDiff
import com.georgebuilds.tvhome.core.NewAppPosition
import com.georgebuilds.tvhome.core.NewAppVisibility
import com.georgebuilds.tvhome.core.NewAppsPolicy
import com.georgebuilds.tvhome.core.PanelPlacement
import com.georgebuilds.tvhome.core.PanelTemplate
import com.georgebuilds.tvhome.core.ProfileImport
import com.georgebuilds.tvhome.core.ProfileMeta
import com.georgebuilds.tvhome.core.ProfilePatch
import com.georgebuilds.tvhome.core.RailPosition
import com.georgebuilds.tvhome.core.ScreenRestPatch
import com.georgebuilds.tvhome.core.ShownAppsDiff
import com.georgebuilds.tvhome.core.ThumbnailFit
import com.georgebuilds.tvhome.core.ThumbnailSpec
import com.georgebuilds.tvhome.core.TileAppearance
import com.georgebuilds.tvhome.core.TileCornerRadius
import com.georgebuilds.tvhome.core.TileShadow
import com.georgebuilds.tvhome.core.TvInputPort
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.util.UUID
import kotlin.math.pow

class LayoutProfileRegressionTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val a = "example.tv/example.tv.First"
    private val b = "example.tv/example.tv.Second"
    private val daylight = HomeAppearance(HomeTheme.HEARTH, HomeColorMode.LIGHT, HomeLayout.LIST)

    private fun target(
        key: String,
        label: String,
        kind: AppKind = AppKind.LEANBACK,
        appInfoPackageName: String? = key.substringBefore('/'),
        banner: Drawable? = null,
        icon: Drawable? = null,
    ) = Target(
        key = key,
        label = label,
        intent = Intent(),
        banner = banner,
        icon = icon,
        kind = TargetKind.APP,
        appKind = kind,
        owningPackageName = appInfoPackageName,
    )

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

    @Test fun allShippedThemesAndModesResolveExactTokensAndContrast() {
        val expected = mapOf(
            (HomeTheme.LUMEN to HomeColorMode.DARK) to HomePalette(
                background = 0xFF0B0F1A.toInt(),
                surface = 0xFF141A2A.toInt(),
                art = 0xFF1F2640.toInt(),
                surface3 = 0xFF2A334A.toInt(),
                border = 0xFF1F2640.toInt(),
                text = 0xFFE4E8F2.toInt(),
                secondaryText = 0xFF8A93A8.toInt(),
                tertiaryText = 0xFF5A6478.toInt(),
                ring = 0xFF9DB2DC.toInt(),
                accentDeep = 0xFFB5C5E5.toInt(),
                accentText = 0xFF0B0F1A.toInt(),
                success = 0xFF88B595.toInt(),
                warning = 0xFFDCB073.toInt(),
                danger = 0xFFD17869.toInt(),
            ),
            (HomeTheme.LUMEN to HomeColorMode.LIGHT) to HomePalette(
                background = 0xFFF2F4F8.toInt(),
                surface = 0xFFE6EBF2.toInt(),
                art = 0xFFFFFFFF.toInt(),
                surface3 = 0xFFD8DEE8.toInt(),
                border = 0xFFD8DEE8.toInt(),
                text = 0xFF0E1422.toInt(),
                secondaryText = 0xFF5A6478.toInt(),
                tertiaryText = 0xFF8A93A8.toInt(),
                ring = 0xFF5B72A8.toInt(),
                accentDeep = 0xFF2C3E66.toInt(),
                accentText = 0xFFF2F4F8.toInt(),
                success = 0xFF5A8A6F.toInt(),
                warning = 0xFFB89055.toInt(),
                danger = 0xFFA85547.toInt(),
            ),
            (HomeTheme.HEARTH to HomeColorMode.DARK) to HomePalette(
                background = 0xFF131110.toInt(),
                surface = 0xFF1B1815.toInt(),
                art = 0xFF221E1A.toInt(),
                surface3 = 0xFF2A2520.toInt(),
                border = 0xFF2D2722.toInt(),
                text = 0xFFF2EBE0.toInt(),
                secondaryText = 0xFFB8AFA1.toInt(),
                tertiaryText = 0xFF6F665B.toInt(),
                ring = 0xFFE8956F.toInt(),
                accentDeep = 0xFFC77750.toInt(),
                accentText = 0xFF1F1A14.toInt(),
                success = 0xFF92C47A.toInt(),
                warning = 0xFFE5B86E.toInt(),
                danger = 0xFFD67869.toInt(),
            ),
            (HomeTheme.HEARTH to HomeColorMode.LIGHT) to HomePalette(
                background = 0xFFFAF6EF.toInt(),
                surface = 0xFFF2ECE0.toInt(),
                art = 0xFFFFFFFF.toInt(),
                surface3 = 0xFFE9E1D2.toInt(),
                border = 0xFFE0D6C5.toInt(),
                text = 0xFF1F1A14.toInt(),
                secondaryText = 0xFF5C5246.toInt(),
                tertiaryText = 0xFF9A8E7E.toInt(),
                ring = 0xFFC26241.toInt(),
                accentDeep = 0xFFA24E32.toInt(),
                accentText = 0xFFFAF6EF.toInt(),
                success = 0xFF6F9A56.toInt(),
                warning = 0xFFC09244.toInt(),
                danger = 0xFFB85947.toInt(),
            ),
            (HomeTheme.GLADE to HomeColorMode.DARK) to HomePalette(
                background = 0xFF0F1612.toInt(),
                surface = 0xFF18211B.toInt(),
                art = 0xFF243029.toInt(),
                surface3 = 0xFF2F3D34.toInt(),
                border = 0xFF243029.toInt(),
                text = 0xFFE0E8DC.toInt(),
                secondaryText = 0xFF92A292.toInt(),
                tertiaryText = 0xFF6A776A.toInt(),
                ring = 0xFF88AC8E.toInt(),
                accentDeep = 0xFF6F9676.toInt(),
                accentText = 0xFF0F1612.toInt(),
                success = 0xFF88AC8E.toInt(),
                warning = 0xFFC58455.toInt(),
                danger = 0xFFD17869.toInt(),
            ),
            (HomeTheme.GLADE to HomeColorMode.LIGHT) to HomePalette(
                background = 0xFFF4F2EC.toInt(),
                surface = 0xFFEAE8DD.toInt(),
                art = 0xFFFBFAF6.toInt(),
                surface3 = 0xFFDDDCC9.toInt(),
                border = 0xFFD5DCC8.toInt(),
                text = 0xFF1A2418.toInt(),
                secondaryText = 0xFF5A6A56.toInt(),
                tertiaryText = 0xFF88947D.toInt(),
                ring = 0xFF4A6B4F.toInt(),
                accentDeep = 0xFF355238.toInt(),
                accentText = 0xFFF4F2EC.toInt(),
                success = 0xFF4A6B4F.toInt(),
                warning = 0xFFA06840.toInt(),
                danger = 0xFFA85547.toInt(),
            ),
            (HomeTheme.FILAMENT to HomeColorMode.DARK) to HomePalette(
                background = 0xFF07070A.toInt(),
                surface = 0xFF0E0E14.toInt(),
                art = 0xFF1E1E2A.toInt(),
                surface3 = 0xFF2A2A38.toInt(),
                border = 0xFF1E1E2A.toInt(),
                text = 0xFFF4F4F6.toInt(),
                secondaryText = 0xFF8A8A98.toInt(),
                tertiaryText = 0xFF5A5A68.toInt(),
                ring = 0xFFFF3D8B.toInt(),
                accentDeep = 0xFFE02575.toInt(),
                accentText = 0xFF07070A.toInt(),
                success = 0xFF00E5A5.toInt(),
                warning = 0xFFFFB800.toInt(),
                danger = 0xFFFF4565.toInt(),
            ),
            (HomeTheme.FILAMENT to HomeColorMode.LIGHT) to HomePalette(
                background = 0xFFF4F4F6.toInt(),
                surface = 0xFFE8E8EC.toInt(),
                art = 0xFFFFFFFF.toInt(),
                surface3 = 0xFFD8D8E0.toInt(),
                border = 0xFFD8D8E0.toInt(),
                text = 0xFF0A0A0F.toInt(),
                secondaryText = 0xFF5C5C68.toInt(),
                tertiaryText = 0xFF9090A0.toInt(),
                ring = 0xFFC8175E.toInt(),
                accentDeep = 0xFF9A124A.toInt(),
                accentText = 0xFFF4F4F6.toInt(),
                success = 0xFF007F8C.toInt(),
                warning = 0xFFC8851A.toInt(),
                danger = 0xFFD43545.toInt(),
            ),
        )
        assertEquals(8, expected.size)
        for (theme in HomeTheme.entries) {
            for (mode in HomeColorMode.entries) {
                val palette = HomePalette.of(theme, mode)
                assertEquals("$theme/$mode", expected[theme to mode], palette)
                assertEquals(palette.art, palette.surfaceElevated)
                assertEquals(palette.ring, palette.accent)
                assertEquals(palette.warning, palette.attention)
                val tag = "${theme.value}/${mode.value}"
                assertTrue("$tag text/background", contrastRatio(palette.text, palette.background) >= 7.0)
                assertTrue("$tag text/surface", contrastRatio(palette.text, palette.surface) >= 7.0)
                assertTrue("$tag text/art", contrastRatio(palette.text, palette.art) >= 7.0)
                assertTrue("$tag text/surface3", contrastRatio(palette.text, palette.surface3) >= 7.0)
                assertTrue("$tag secondaryText/background", contrastRatio(palette.secondaryText, palette.background) >= 4.5)
                assertTrue("$tag secondaryText/surface", contrastRatio(palette.secondaryText, palette.surface) >= 4.5)
                assertTrue("$tag secondaryText/art", contrastRatio(palette.secondaryText, palette.art) >= 4.5)
                assertTrue("$tag accentText/ring", contrastRatio(palette.accentText, palette.ring) >= 3.0)
                // The phone editor puts small text on the ring when dark and on the deeper accent when light.
                val button = if (mode == HomeColorMode.DARK) palette.ring else palette.accentDeep
                assertTrue("$tag accentText/phone button", contrastRatio(palette.accentText, button) >= 4.5)
                assertTrue("$tag ring/background", contrastRatio(palette.ring, palette.background) >= 3.0)
                assertTrue("$tag ring/surface", contrastRatio(palette.ring, palette.surface) >= 3.0)
            }
        }
    }

    @Test fun allAmbientPalettesUsePureBlackAndPassWcagContrast() {
        val expected = mapOf(
            HomeTheme.LUMEN to AmbientPalette(
                background = Color.BLACK,
                clock = 0xFF9AA4BA.toInt(),
                date = 0xFF7B859C.toInt(),
                panelText = 0xFF8D97AE.toInt(),
                meta = 0xFF768096.toInt(),
                accent = 0xFF6F83AA.toInt(),
                border = 0xFF1D2436.toInt(),
                good = 0xFF668C72.toInt(),
                warning = 0xFFB08B58.toInt(),
            ),
            HomeTheme.HEARTH to AmbientPalette(
                background = Color.BLACK,
                clock = 0xFFB5AA9C.toInt(),
                date = 0xFF8F8578.toInt(),
                panelText = 0xFFA3998C.toInt(),
                meta = 0xFF877D71.toInt(),
                accent = 0xFFB87456.toInt(),
                border = 0xFF2A241E.toInt(),
                good = 0xFF6E965C.toInt(),
                warning = 0xFFB89154.toInt(),
            ),
            HomeTheme.GLADE to AmbientPalette(
                background = Color.BLACK,
                clock = 0xFF99AA9B.toInt(),
                date = 0xFF7A8C7D.toInt(),
                panelText = 0xFF8B9C8E.toInt(),
                meta = 0xFF748577.toInt(),
                accent = 0xFF688A6E.toInt(),
                border = 0xFF1E2922.toInt(),
                good = 0xFF688A6E.toInt(),
                warning = 0xFFA8724B.toInt(),
            ),
            HomeTheme.FILAMENT to AmbientPalette(
                background = Color.BLACK,
                clock = 0xFFA6A6B4.toInt(),
                date = 0xFF848494.toInt(),
                panelText = 0xFF9696A6.toInt(),
                meta = 0xFF7B7B8C.toInt(),
                accent = 0xFFCC5588.toInt(),
                border = 0xFF23202E.toInt(),
                good = 0xFF3C9E82.toInt(),
                warning = 0xFFB88C30.toInt(),
            ),
        )
        assertEquals(4, expected.size)
        for (theme in HomeTheme.entries) {
            val palette = HomePalette.ambientOf(theme)
            assertEquals(theme.value, expected[theme], palette)
            assertEquals(Color.BLACK, palette.background)
            val tag = theme.value
            assertTrue("$tag clock/black", contrastRatio(palette.clock, palette.background) >= 7.0)
            assertTrue("$tag panelText/black", contrastRatio(palette.panelText, palette.background) >= 7.0)
            assertTrue("$tag date/black", contrastRatio(palette.date, palette.background) >= 4.5)
            assertTrue("$tag meta/black", contrastRatio(palette.meta, palette.background) >= 4.5)
            assertTrue("$tag accent/black", contrastRatio(palette.accent, palette.background) >= 4.5)
            assertTrue("$tag good/black", contrastRatio(palette.good, palette.background) >= 4.5)
            assertTrue("$tag warning/black", contrastRatio(palette.warning, palette.background) >= 4.5)
        }
    }

    @Test fun ambientSchemaValidationRoundTripDiffsAndSessionUndoWorkEndToEnd() = withStore { store, _, _ ->
        val versionRejected = listOf(
            """{"version":1,"order":[],"ambient":{"idleMinutes":10}}""",
            """{"version":2,"order":[],"ambient":{"idleMinutes":10}}""",
        )
        for (json in versionRejected) {
            val error = runCatching { LayoutProfile.read(json.byteInputStream()) }.exceptionOrNull()
            assertTrue(json, error != null)
            assertEquals("Ambient rest requires v3.", error?.message)
        }

        val malformedAmbient = listOf(
            """{"version":3,"order":[],"ambient":null}""",
            """{"version":3,"order":[],"ambient":[]}""",
            """{"version":3,"order":[],"ambient":10}""",
            """{"version":3,"order":[],"ambient":"off"}""",
            """{"version":3,"order":[],"ambient":{},"ambient":{}}""",
            """{"version":3,"order":[],"ambient":{"unknown":true}}""",
            """{"version":3,"order":[],"ambient":{"idleMinutes":5,"idleMinutes":10}}""",
            """{"version":3,"order":[],"ambient":{"idleMinutes":7}}""",
            """{"version":3,"order":[],"ambient":{"idleMinutes":-5}}""",
            """{"version":3,"order":[],"ambient":{"idleMinutes":10.0}}""",
            """{"version":3,"order":[],"ambient":{"idleMinutes":1e1}}""",
            """{"version":3,"order":[],"ambient":{"idleMinutes":"10"}}""",
            """{"version":3,"order":[],"ambient":{"idleMinutes":null}}""",
            """{"version":3,"order":[],"ambient":{"showClock":"true"}}""",
            """{"version":3,"order":[],"ambient":{"showClock":1}}""",
            """{"version":3,"order":[],"ambient":{"showClock":null}}""",
            """{"version":3,"order":[],"ambient":{"showPanels":"false"}}""",
            """{"version":3,"order":[],"ambient":{"showPanels":0}}""",
            """{"version":3,"order":[],"ambient":{"showPanels":null}}""",
        )
        for (json in malformedAmbient) {
            assertTrue(json, runCatching { LayoutProfile.read(json.byteInputStream()) }.isFailure)
        }

        // Empty and partial screenRest objects resolve defaults cleanly.
        assertEquals(
            AmbientConfig.DEFAULT,
            LayoutProfile.read("""{"version":1,"screenRest":{}}""".byteInputStream()).screenRest,
        )
        assertEquals(
            AmbientConfig(idleMinutes = 10, showClock = true, showPanels = true),
            LayoutProfile.read("""{"version":1,"screenRest":{"idleMinutes":10}}""".byteInputStream()).screenRest,
        )

        // Canonical export omits "screenRest" when at default, and emits all three fields when non-default.
        val defaultJson = JSONObject(LayoutProfile.encode(HomeProfile()).toString(Charsets.UTF_8))
        assertFalse(defaultJson.has("screenRest"))

        val blackoutOff = HomeProfile(
            order = listOf(a, b),
            screenRest = AmbientConfig(idleMinutes = 0, showClock = false, showPanels = false),
        )
        val blackoutJson = JSONObject(LayoutProfile.encode(blackoutOff).toString(Charsets.UTF_8))
        assertTrue(blackoutJson.has("screenRest"))
        val blackoutObj = blackoutJson.getJSONObject("screenRest")
        assertEquals(0, blackoutObj.getInt("idleMinutes"))
        assertFalse(blackoutObj.getBoolean("showClock"))
        assertFalse(blackoutObj.getBoolean("showPanels"))
        assertEquals(blackoutOff, LayoutProfile.readStored(LayoutProfile.document(blackoutOff)))
        assertEquals(blackoutOff, LayoutProfile.read(LayoutProfile.encode(blackoutOff).inputStream()).propose(HomeProfile(), listOf(a, b)))

        val timedClockOnly = HomeProfile(
            order = listOf(a, b),
            screenRest = AmbientConfig(idleMinutes = 15, showClock = true, showPanels = false),
        )
        assertEquals(timedClockOnly, LayoutProfile.readStored(LayoutProfile.document(timedClockOnly)))
        assertEquals(
            timedClockOnly,
            LayoutProfile.read(LayoutProfile.encode(timedClockOnly).inputStream()).propose(HomeProfile(), listOf(a, b)),
        )

        // Stored prefs with an unsupported idleMinutes falls back safely to 0.
        val badStored = LayoutProfile.document(timedClockOnly).apply {
            getJSONObject("screenRest").put("idleMinutes", 99)
        }
        assertEquals(AmbientConfig(idleMinutes = 0, showClock = true, showPanels = false), LayoutProfile.readStored(badStored).screenRest)

        // Proposal.description(): screenRest-only diff, reset-to-default diff, and unchanged suffix.
        val first = target(a, "First App")
        val second = target(b, "Second App")
        val base = HomeProfile(order = listOf(a, b))
        val ambientOnlyText = ProfileScreen.Proposal(base, timedClockOnly, listOf(first, second), listOf(first, second), emptyList()).description(0)
        assertTrue(ambientOnlyText, ambientOnlyText.contains("• Screen rest: Off -> 15 min (Clock only)"))
        assertTrue(ambientOnlyText, ambientOnlyText.contains("Unchanged: Theme (Lumen), Mode (Dark), Layout (Grid), Rail (Left), Panels (Top)"))

        val resetToDefaultText = ProfileScreen.Proposal(timedClockOnly, base, listOf(first, second), listOf(first, second), emptyList()).description(0)
        assertTrue(resetToDefaultText, resetToDefaultText.contains("• Screen rest: 15 min (Clock only) -> Off"))

        // saveAmbient: optimistic concurrency, SessionUndo collapsing, revision rotation + cache invalidation.
        val panel = HookPanel("demo", "Demo", PanelTemplate.CHIPS, "http://10.0.2.2/chips", 30)
        val priorImport = HomeProfile(order = listOf(a), screenRest = AmbientConfig(idleMinutes = 5))
        val start = HomeProfile(order = listOf(a, b), panels = listOf(panel))
        assertEquals(LayoutStore.Result.SAVED, store.apply(HomeProfile(), priorImport))
        assertEquals(LayoutStore.Result.SAVED, store.apply(priorImport, start))
        assertEquals(priorImport, store.undoSnapshot())

        val initialScope = store.panelScope()
        val feed = LayoutStore.CachedFeed(123L, """{"items":[]}""")
        store.cache(initialScope, "demo", feed)
        assertEquals(feed, store.cached(initialScope, "demo"))

        val sessionStart = store.active()
        val sessionUndo = store.undoSnapshot()
        val tenMin = AmbientConfig(idleMinutes = 10)
        assertEquals(LayoutStore.Result.SAVED, store.saveAmbient(sessionStart, tenMin, sessionStart))
        val afterFirst = store.active()
        assertEquals(tenMin, afterFirst.screenRest)
        assertEquals(sessionStart, store.undoSnapshot())
        assertNotEquals(initialScope.revision, store.panelScope().revision)
        assertNull(store.cached(initialScope, "demo"))

        assertEquals(LayoutStore.Result.CHANGED, store.saveAmbient(sessionStart, AmbientConfig(idleMinutes = 15), sessionStart))
        assertEquals(afterFirst, store.active())

        val blackoutTimed = AmbientConfig(idleMinutes = 10, showClock = false, showPanels = false)
        assertEquals(LayoutStore.Result.SAVED, store.saveAmbient(afterFirst, blackoutTimed, sessionStart))
        val afterSecond = store.active()
        assertEquals(blackoutTimed, afterSecond.screenRest)
        assertEquals(sessionStart, store.undoSnapshot())

        assertEquals(LayoutStore.Result.SAVED, store.saveAmbient(afterSecond, AmbientConfig.DEFAULT, sessionUndo))
        assertEquals(sessionStart, store.active())
        assertEquals(priorImport, store.undoSnapshot())
    }

    @Test fun legacyThemesAndOfficeTvProfileUpgradeInPlace() = withStore { store, prefs, _ ->
        val officePanel = HookPanel(
            id = "office-agenda",
            title = "Office agenda",
            template = PanelTemplate.AGENDA,
            source = "http://192.168.50.20:8080/agenda.json",
            refreshSeconds = 30,
        )
        val officeJson = """
            {
              "version": 3,
              "order": ["$a", "$b"],
              "theme": "spruce-night",
              "layout": "grid",
              "railPosition": "right",
              "panelPlacement": "rail",
              "panels": [
                {
                  "id": "office-agenda",
                  "title": "Office agenda",
                  "template": "agenda",
                  "source": "http://192.168.50.20:8080/agenda.json",
                  "refreshSeconds": 30
                }
              ]
            }
        """.trimIndent()
        val warmStored = """{"version":3,"order":["$b","$a"],"theme":"warm-paper","layout":"list","railPosition":"left","panels":[]}"""
        val storedSnapshot = JSONObject()
            .put("active", JSONObject(officeJson))
            .put("undo", JSONObject(warmStored))
        assertTrue(prefs.edit().putString("profiles_v2", storedSnapshot.toString()).commit())

        val active = store.active()
        assertEquals(listOf(a, b), active.order)
        assertEquals(emptySet<String>(), active.hidden)
        assertEquals(HomeTheme.GLADE, active.appearance.theme)
        assertEquals(HomeColorMode.DARK, active.appearance.colorMode)
        assertEquals(HomeLayout.GRID, active.appearance.layout)
        assertEquals(RailPosition.RIGHT, active.appearance.railPosition)
        assertEquals(PanelPlacement.RAIL, active.appearance.panelPlacement)
        assertEquals(listOf(officePanel), active.panels)

        val undo = checkNotNull(store.undoSnapshot())
        assertEquals(listOf(b, a), undo.order)
        assertEquals(HomeTheme.HEARTH, undo.appearance.theme)
        assertEquals(HomeColorMode.LIGHT, undo.appearance.colorMode)
        assertEquals(HomeLayout.LIST, undo.appearance.layout)

        val importedOffice = LayoutProfile.read(officeJson.byteInputStream()).propose(HomeProfile(), listOf(a, b))
        assertEquals(active, importedOffice)

        val exportedOffice = JSONObject(LayoutProfile.encode(importedOffice).toString(Charsets.UTF_8))
        assertEquals("glade", exportedOffice.getString("theme"))
        assertEquals("dark", exportedOffice.getString("colorMode"))
        assertEquals("right", exportedOffice.getString("railPosition"))
        assertEquals("rail", exportedOffice.getString("panelPlacement"))
        assertEquals(0, exportedOffice.getJSONArray("hidden").length())

        val warmV2 = LayoutProfile.read("""{"version":2,"order":[],"theme":"warm-paper"}""".byteInputStream())
        assertEquals(HomeTheme.HEARTH, warmV2.appearance?.theme)
        assertEquals(HomeColorMode.LIGHT, warmV2.appearance?.colorMode)

        val warmExplicitDark = LayoutProfile.read("""{"version":3,"order":[],"theme":"warm-paper","colorMode":"dark"}""".byteInputStream())
        assertEquals(HomeTheme.HEARTH, warmExplicitDark.appearance?.theme)
        assertEquals(HomeColorMode.DARK, warmExplicitDark.appearance?.colorMode)

        val spruceExplicitLight = LayoutProfile.read("""{"version":3,"order":[],"theme":"spruce-night","colorMode":"light"}""".byteInputStream())
        assertEquals(HomeTheme.GLADE, spruceExplicitLight.appearance?.theme)
        assertEquals(HomeColorMode.LIGHT, spruceExplicitLight.appearance?.colorMode)

        val omitted = LayoutProfile.read("""{"version":3,"order":[]}""".byteInputStream())
        assertEquals(HomeTheme.LUMEN, omitted.appearance?.theme)
        assertEquals(HomeColorMode.DARK, omitted.appearance?.colorMode)

        val omittedThemeLight = LayoutProfile.read("""{"version":2,"order":[],"colorMode":"light"}""".byteInputStream())
        assertEquals(HomeTheme.LUMEN, omittedThemeLight.appearance?.theme)
        assertEquals(HomeColorMode.LIGHT, omittedThemeLight.appearance?.colorMode)
    }

    @Test fun saveAppearanceUsesSessionAwareUndoAndRotatesRevision() = withStore { store, _, _ ->
        val panel = HookPanel("demo", "Demo", PanelTemplate.CHIPS, "http://10.0.2.2/chips", 30)
        val priorImport = HomeProfile(
            order = listOf(a),
            appearance = HomeAppearance(HomeTheme.GLADE, HomeColorMode.DARK),
        )
        val current = HomeProfile(
            order = listOf(a, b),
            appearance = HomeAppearance(HomeTheme.LUMEN, HomeColorMode.DARK),
            panels = listOf(panel),
        )
        assertEquals(LayoutStore.Result.SAVED, store.apply(HomeProfile(), priorImport))
        assertEquals(LayoutStore.Result.SAVED, store.apply(priorImport, current))
        assertEquals(priorImport, store.undoSnapshot())

        val initialScope = store.panelScope()
        val feed = LayoutStore.CachedFeed(123L, """{"items":[]}""")
        store.cache(initialScope, "demo", feed)
        assertEquals(feed, store.cached(initialScope, "demo"))

        val sessionStart = store.active()
        val sessionUndo = store.undoSnapshot()
        val hearthDark = sessionStart.appearance.copy(theme = HomeTheme.HEARTH)
        assertEquals(LayoutStore.Result.SAVED, store.saveAppearance(sessionStart, hearthDark, sessionStart))

        val afterFirst = store.active()
        assertEquals(hearthDark, afterFirst.appearance)
        assertEquals(sessionStart, store.undoSnapshot())
        val nextScope = store.panelScope()
        assertNotEquals(initialScope.revision, nextScope.revision)
        assertNull(store.cached(initialScope, "demo"))
        assertNull(store.cached(nextScope, "demo"))

        // Stale expected snapshot must be rejected without mutating state.
        assertEquals(
            LayoutStore.Result.CHANGED,
            store.saveAppearance(sessionStart, hearthDark.copy(colorMode = HomeColorMode.LIGHT), sessionStart),
        )
        assertEquals(afterFirst, store.active())

        // Exploratory second edit keeps sessionStart as undo target.
        val hearthLight = hearthDark.copy(colorMode = HomeColorMode.LIGHT)
        assertEquals(LayoutStore.Result.SAVED, store.saveAppearance(afterFirst, hearthLight, sessionStart))
        val afterSecond = store.active()
        assertEquals(hearthLight, afterSecond.appearance)
        assertEquals(sessionStart, store.undoSnapshot())

        // Cycling back to sessionStart restores prior import undo.
        assertEquals(LayoutStore.Result.SAVED, store.saveAppearance(afterSecond, sessionStart.appearance, sessionUndo))
        assertEquals(sessionStart, store.active())
        assertEquals(priorImport, store.undoSnapshot())

        // Applying a real menu visit and running undo restores sessionStart.
        val filamentDark = sessionStart.appearance.copy(theme = HomeTheme.FILAMENT)
        assertEquals(LayoutStore.Result.SAVED, store.saveAppearance(sessionStart, filamentDark, sessionStart))
        assertTrue(store.undo())
        assertEquals(sessionStart, store.active())
        assertNull(store.undoSnapshot())
    }

    @Test fun aPhoneSendThatMovesNothingDoesNotReportAnOrderChange() {
        val installed = listOf(a, b)
        val targets = listOf(target(a, "First App"), target(b, "Second App"))
        // The saved order is shorter than the installed apps, and the phone starts from the complete one.
        for (stored in listOf(HomeProfile(), HomeProfile(listOf(a)))) {
            fun preview(sent: HomeProfile): String {
                val imported = LayoutProfile.read(ByteArrayInputStream(LayoutProfile.encode(sent)))
                val proposed = imported.propose(stored, installed)
                return ProfileScreen.Proposal(stored, proposed, targets, targets, emptyList()).description(0)
            }
            val base = stored.copy(order = stored.effectiveOrder(installed))

            val restyled = preview(base.copy(appearance = HomeAppearance(HomeTheme.HEARTH)))
            assertTrue(restyled, restyled.contains("• Theme: Lumen -> Hearth"))
            assertFalse(restyled, restyled.contains("App order updated"))
            assertTrue(restyled, restyled.contains("Panels (Top), App order, "))

            val untouched = preview(base)
            assertTrue(untouched, untouched.contains("This file matches the current TV layout."))

            val moved = preview(base.copy(order = listOf(b, a)))
            assertTrue(moved, moved.contains("• App order updated"))
        }
    }

    @Test fun proposalDescriptionFormatsDiffsPanelsAndIdenticalLayouts() {
        val first = target(a, "First App")
        val second = target(b, "Second App")
        val agenda = HookPanel("office-agenda", "Office agenda", PanelTemplate.AGENDA, "http://192.168.50.20:8080/agenda.json", 30)
        val agendaV2 = agenda.copy(source = "http://192.168.50.20:8080/v2/agenda.json", refreshSeconds = 45)
        val status = HookPanel("office-status", "Office status", PanelTemplate.CHIPS, "http://192.168.50.20:8080/chips.json", 60)

        // Single-field diff
        val gladeProfile = HomeProfile(order = listOf(a, b), appearance = HomeAppearance(HomeTheme.GLADE, HomeColorMode.DARK))
        val lumenProfile = gladeProfile.copy(appearance = gladeProfile.appearance.copy(theme = HomeTheme.LUMEN))
        val singleDiff = ProfileScreen.Proposal(gladeProfile, lumenProfile, listOf(first, second), listOf(first, second), emptyList()).description(0)
        assertTrue(singleDiff, singleDiff.contains("Changes from current TV layout:"))
        assertTrue(singleDiff, singleDiff.contains("• Theme: Glade -> Lumen"))
        assertTrue(singleDiff, singleDiff.contains("Unchanged: Mode (Dark), Layout (Grid), Rail (Left), Panels (Top)"))
        assertFalse(singleDiff, singleDiff.contains("• Mode:"))

        // Multi-field diff with reordered apps and unavailable ID
        val multiBefore = HomeProfile(order = listOf(a, b), appearance = HomeAppearance())
        val multiAfter = HomeProfile(
            order = listOf(b, a, "com.example.absent/com.example.absent.Entry"),
            appearance = HomeAppearance(HomeTheme.HEARTH, HomeColorMode.LIGHT, HomeLayout.LIST, RailPosition.RIGHT, PanelPlacement.RAIL),
        )
        val multiDiff = ProfileScreen.Proposal(
            multiBefore, multiAfter, listOf(first, second), listOf(second, first), listOf("com.example.absent/com.example.absent.Entry"),
        ).description(0)
        assertTrue(multiDiff, multiDiff.contains("• Theme: Lumen -> Hearth"))
        assertTrue(multiDiff, multiDiff.contains("• Mode: Dark -> Light"))
        assertTrue(multiDiff, multiDiff.contains("• Layout: Grid -> List"))
        assertTrue(multiDiff, multiDiff.contains("• Rail: Left -> Right"))
        assertTrue(multiDiff, multiDiff.contains("• Panels: Top -> In rail"))
        assertTrue(multiDiff, multiDiff.contains("• App order updated"))
        assertTrue(multiDiff, multiDiff.contains("1. Second App  (was 2)"))
        assertTrue(multiDiff, multiDiff.contains("Unavailable:"))

        // Identical profile
        val identical = ProfileScreen.Proposal(lumenProfile, lumenProfile, listOf(first, second), listOf(first, second), emptyList()).description(0)
        assertTrue(identical, identical.contains("This file matches the current TV layout."))
        assertFalse(identical, identical.contains("Changes from current TV layout:"))

        // Added, updated, unchanged, and removed panels
        val addedPanel = ProfileScreen.Proposal(
            lumenProfile,
            lumenProfile.copy(panels = listOf(agenda)),
            listOf(first, second),
            listOf(first, second),
            emptyList(),
        ).description(0)
        assertTrue(addedPanel, addedPanel.contains("• Office agenda · agenda · GET every 30s (added)"))
        assertTrue(addedPanel, addedPanel.contains("http://192.168.50.20:8080/agenda.json"))

        val updatedAndRemoved = ProfileScreen.Proposal(
            lumenProfile.copy(panels = listOf(agenda, status)),
            lumenProfile.copy(panels = listOf(agendaV2)),
            listOf(first, second),
            listOf(first, second),
            emptyList(),
        ).description(0)
        assertTrue(updatedAndRemoved, updatedAndRemoved.contains("• Office agenda · agenda · GET every 45s (updated)"))
        assertTrue(updatedAndRemoved, updatedAndRemoved.contains("http://192.168.50.20:8080/v2/agenda.json"))
        assertTrue(updatedAndRemoved, updatedAndRemoved.contains("• Office status · chips · GET every 60s (removed)"))
        assertTrue(updatedAndRemoved, updatedAndRemoved.contains("http://192.168.50.20:8080/chips.json"))

        val removedAll = ProfileScreen.Proposal(
            lumenProfile.copy(panels = listOf(agenda)),
            lumenProfile,
            listOf(first, second),
            listOf(first, second),
            emptyList(),
        ).description(0)
        assertTrue(removedAll, removedAll.contains("• Remove LAN panels"))
        assertTrue(removedAll, removedAll.contains("• Office agenda · agenda · GET every 30s (removed)"))

        // Hidden-only diff: hide installed + hide unavailable + show installed + stop hiding unavailable
        val c = "example.tv/example.tv.Third"
        val third = target(c, "Third App")
        val missingOld = "com.vendor/com.vendor.Old"
        val missingNew = "com.vendor/com.vendor.Shop"
        val installedThree = listOf(first, second, third)
        val hiddenBefore = HomeProfile(order = listOf(a, b, c), hidden = setOf(a, missingOld))
        val hiddenAfter = HomeProfile(order = listOf(a, b, c), hidden = setOf(b, c, missingNew))
        val hiddenOnly = ProfileScreen.Proposal(
            current = hiddenBefore,
            proposed = hiddenAfter,
            before = listOf(second, third),
            after = listOf(first),
            unavailable = emptyList(),
            installed = installedThree,
            hiddenDiff = HiddenAppsDiff.compute(
                currentHidden = hiddenBefore.hidden,
                proposedHidden = hiddenAfter.hidden,
                installedIds = setOf(a, b, c),
                importedHiddenOrder = listOf(c, b, missingNew),
            ),
        )
        val hiddenOnlyText = hiddenOnly.description(0)
        assertTrue(hiddenOnlyText, hiddenOnlyText.contains("• Hidden apps: 2 -> 3"))
        assertTrue(hiddenOnlyText, hiddenOnlyText.contains("  Hide on Home: Second App, Third App"))
        assertTrue(hiddenOnlyText, hiddenOnlyText.contains("  Hide (not installed): $missingNew"))
        assertTrue(hiddenOnlyText, hiddenOnlyText.contains("  Show on Home: First App"))
        assertTrue(hiddenOnlyText, hiddenOnlyText.contains("  Stop hiding (not installed): $missingOld"))
        assertTrue(hiddenOnlyText, hiddenOnlyText.contains("Unchanged: Theme (Lumen), Mode (Dark), Layout (Grid), Rail (Left), Panels (Top), App order"))
        assertTrue(hiddenOnlyText, hiddenOnlyText.contains("1. First App  (was hidden)"))
        assertTrue(hiddenOnlyText, hiddenOnlyText.contains("Unavailable hidden:\n$missingNew"))
        assertFalse(hiddenOnlyText, hiddenOnlyText.contains("\nUnavailable:\n"))

        // Identical profile with hidden apps in different JSON array order
        val sameHiddenA = HomeProfile(order = listOf(a, b), hidden = linkedSetOf(a, b))
        val sameHiddenB = HomeProfile(order = listOf(a, b), hidden = linkedSetOf(b, a))
        val identicalHidden = ProfileScreen.Proposal(
            current = sameHiddenA,
            proposed = sameHiddenB,
            before = emptyList(),
            after = emptyList(),
            unavailable = emptyList(),
            installed = listOf(first, second),
        ).description(0)
        assertTrue(identicalHidden, identicalHidden.contains("This file matches the current TV layout."))
        assertTrue(identicalHidden, identicalHidden.contains("All 2 installed apps will be hidden from Home."))

        // Reset diff from hidden state
        val resetProposal = ProfileScreen.Proposal(
            current = HomeProfile(order = listOf(a, b), appearance = daylight, hidden = setOf(a)),
            proposed = HomeProfile(),
            before = listOf(second),
            after = listOf(first, second),
            unavailable = emptyList(),
            installed = listOf(first, second),
        ).description(0)
        assertTrue(resetProposal, resetProposal.contains("• Hidden apps: 1 -> 0"))
        assertTrue(resetProposal, resetProposal.contains("  Show on Home: First App"))
        assertTrue(resetProposal, resetProposal.contains("1. First App  (was hidden)"))

        // Proposal.matches detects unavailableHidden changes
        val withDifferentMissing = hiddenOnly.copy(
            hiddenDiff = hiddenOnly.hiddenDiff.copy(unavailableHidden = listOf("com.vendor/com.vendor.Other")),
        )
        assertFalse(hiddenOnly.matches(withDifferentMissing))

        // Shown-only diff: promote installed standard app + unavailable standard app, and stop showing old ones
        val stdKey = "com.tailscale.ipn/com.tailscale.ipn.MainActivity"
        val stdApp = target(stdKey, "Tailscale", kind = AppKind.STANDARD)
        val stdMissingOld = "org.syncthing.android/org.syncthing.android.MainActivity"
        val stdMissingNew = "org.fdroid.fdroid/org.fdroid.fdroid.MainActivity"
        val shownBefore = HomeProfile(order = listOf(a, b, stdKey), shown = setOf(stdMissingOld))
        val shownAfter = HomeProfile(order = listOf(a, b, stdKey), shown = setOf(stdKey, stdMissingNew))
        val shownProposal = ProfileScreen.Proposal(
            current = shownBefore,
            proposed = shownAfter,
            before = listOf(first, second),
            after = listOf(first, second, stdApp),
            unavailable = emptyList(),
            installed = listOf(first, second, stdApp),
            shownDiff = ShownAppsDiff.compute(
                currentShown = shownBefore.shown,
                proposedShown = shownAfter.shown,
                installedIds = setOf(a, b, stdKey),
                importedShownOrder = listOf(stdKey, stdMissingNew),
            ),
        )
        val shownText = shownProposal.description(0)
        assertTrue(shownText, shownText.contains("• Shown apps: 1 -> 2"))
        assertTrue(shownText, shownText.contains("  Show on Home: Tailscale"))
        assertTrue(shownText, shownText.contains("  Show (not installed): $stdMissingNew"))
        assertTrue(shownText, shownText.contains("  Stop showing (not installed): $stdMissingOld"))
        assertTrue(shownText, shownText.contains("3. Tailscale  (standard app)"))
        assertTrue(shownText, shownText.contains("Unavailable shown:\n$stdMissingNew"))

        // Unchanged non-empty shown appears in Unchanged line when another field changes
        val unchangedShown = ProfileScreen.Proposal(
            current = HomeProfile(order = listOf(a, stdKey), shown = setOf(stdKey)),
            proposed = HomeProfile(order = listOf(a, stdKey), appearance = HomeAppearance(HomeTheme.HEARTH), shown = setOf(stdKey)),
            before = listOf(first, stdApp),
            after = listOf(first, stdApp),
            unavailable = emptyList(),
            installed = listOf(first, stdApp),
        ).description(0)
        assertTrue(unchangedShown, unchangedShown.contains("Shown apps (1)"))

        // Removing an installed promoted standard app reports Hide on Home
        val unpromoteText = ProfileScreen.Proposal(
            current = HomeProfile(order = listOf(a, stdKey), shown = setOf(stdKey)),
            proposed = HomeProfile(order = listOf(a, stdKey)),
            before = listOf(first, stdApp),
            after = listOf(first),
            unavailable = emptyList(),
            installed = listOf(first, stdApp),
        ).description(0)
        assertTrue(unpromoteText, unpromoteText.contains("• Shown apps: 1 -> 0"))
        assertTrue(unpromoteText, unpromoteText.contains("  Hide on Home: Tailscale"))

        // Proposal.matches detects unavailableShown changes
        val withDifferentMissingShown = shownProposal.copy(
            shownDiff = shownProposal.shownDiff.copy(unavailableShown = listOf("org.other/org.other.Main")),
        )
        assertFalse(shownProposal.matches(withDifferentMissingShown))
    }

    @Test fun shownSchemaValidationRoundTripAndSaveVisibilityWorkEndToEnd() = withStore { store, _, _ ->
        val malformedShown = listOf(
            """{"version":1,"order":["$a"],"shown":["$b"]}""" to "Shown apps require v3.",
            """{"version":2,"order":["$a"],"shown":["$b"]}""" to "Shown apps require v3.",
            """{"version":3,"order":[],"shown":null}""" to null,
            """{"version":3,"order":[],"shown":123}""" to null,
            """{"version":3,"order":[],"shown":[123]}""" to null,
            """{"version":3,"order":[],"shown":["bad"]}""" to null,
            """{"version":3,"order":[],"shown":["$a","$a"]}""" to null,
            """{"version":3,"order":[],"shown":["$a"],"shown":["$b"]}""" to null,
            """{"version":3,"order":[],"hidden":["$a"],"shown":["$a"]}""" to "A component ID cannot appear in both hidden and shown.",
        )
        for ((json, expectedMessage) in malformedShown) {
            val error = runCatching { LayoutProfile.read(json.byteInputStream()) }.exceptionOrNull()
            assertTrue(json, error != null)
            if (expectedMessage != null) {
                assertEquals(json, expectedMessage, error?.message)
            }
        }

        // Canonical export omits "shown" when empty
        val emptyShownJson = JSONObject(LayoutProfile.encode(HomeProfile(order = listOf(a))).toString(Charsets.UTF_8))
        assertFalse("Empty shown must be omitted from canonical export", emptyShownJson.has("shown"))

        // Non-empty shown exports lexicographically sorted and round-trips cleanly
        val missing = "com.example.absent/com.example.absent.Std"
        val profile = HomeProfile(order = listOf(a, b), hidden = setOf(a), shown = linkedSetOf(b, missing))
        val encodedJson = JSONObject(LayoutProfile.encode(profile).toString(Charsets.UTF_8))
        assertTrue(encodedJson.has("shown"))
        val shownArray = encodedJson.getJSONArray("shown")
        assertEquals(listOf(missing, b), List(shownArray.length(), shownArray::getString))
        val decoded = LayoutProfile.read(LayoutProfile.encode(profile).inputStream())
        assertEquals(profile, decoded.propose(HomeProfile(), listOf(a, b)))

        // Omitting shown in v1, v2, v3 clears shown on propose
        for (version in 1..3) {
            val omitted = LayoutProfile.read("""{"version":$version,"order":["$a","$b"]}""".byteInputStream())
            assertEquals(emptySet<String>(), omitted.propose(profile, listOf(a, b)).shown)
        }

        // saveVisibility: optimistic concurrency, mixed hide+promote SessionUndo, revision rotation
        val panel = HookPanel("demo", "Demo", PanelTemplate.CHIPS, "http://10.0.2.2/chips", 30)
        val priorImport = HomeProfile(order = listOf(a), shown = setOf(b))
        val start = HomeProfile(order = listOf(a, b), panels = listOf(panel))
        assertEquals(LayoutStore.Result.SAVED, store.apply(HomeProfile(), priorImport))
        assertEquals(LayoutStore.Result.SAVED, store.apply(priorImport, start))

        val initialScope = store.panelScope()
        val feed = LayoutStore.CachedFeed(456L, """{"items":[]}""")
        store.cache(initialScope, "demo", feed)
        assertEquals(feed, store.cached(initialScope, "demo"))

        val sessionStart = store.active()
        val sessionUndo = store.undoSnapshot()
        assertEquals(LayoutStore.Result.SAVED, store.saveVisibility(sessionStart, setOf(a), setOf(b), sessionStart))
        val afterMixed = store.active()
        assertEquals(setOf(a), afterMixed.hidden)
        assertEquals(setOf(b), afterMixed.shown)
        assertEquals(sessionStart, store.undoSnapshot())
        assertNotEquals(initialScope.revision, store.panelScope().revision)
        assertNull(store.cached(initialScope, "demo"))

        // Stale expected snapshot rejected
        assertEquals(LayoutStore.Result.CHANGED, store.saveVisibility(sessionStart, emptySet(), setOf(b), sessionStart))
        assertEquals(afterMixed, store.active())

        // Reverting back to sessionStart restores priorImport Undo
        assertEquals(LayoutStore.Result.SAVED, store.saveVisibility(afterMixed, emptySet(), emptySet(), sessionUndo))
        assertEquals(sessionStart, store.active())
        assertEquals(priorImport, store.undoSnapshot())
    }

    @Test fun homeViewRendersIconPlateAcrossAllEightPalettesInGridAndList() {
        val bannerTarget = target(a, "Banner App", banner = ColorDrawable(Color.BLUE))
        val iconTarget = target(b, "Sideload App", kind = AppKind.STANDARD, icon = ColorDrawable(Color.GREEN))
        val initialsTarget = target("example.tv/example.tv.Plain", "Plain App")
        val widthSpec = View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY)

        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val view = HomeView(context)
            for (theme in HomeTheme.entries) {
                for (mode in HomeColorMode.entries) {
                    for (layout in HomeLayout.entries) {
                        view.show(
                            apps = listOf(bannerTarget, iconTarget, initialsTarget),
                            appearance = HomeAppearance(theme = theme, colorMode = mode, layout = layout),
                            page = 0,
                            selected = 1,
                            isMoving = false,
                            message = context.getString(R.string.home_remote_hint),
                            installedCount = 3,
                            hiddenInstalledCount = 0,
                        )
                        view.measure(widthSpec, heightSpec)
                        view.layout(0, 0, 1920, 1080)
                        val plate = view.findViewById<View>(R.id.home_icon_plate)
                        assertNotNull("$theme/$mode/$layout missing icon plate", plate)
                        assertEquals(View.VISIBLE, plate.visibility)
                        assertTrue("$theme/$mode/$layout plate width", plate.width > 0)
                        assertTrue("$theme/$mode/$layout plate height", plate.height > 0)
                    }
                }
            }
        }
    }

    @Test fun hiddenSchemaValidationRoundTripAndSessionUndoWorkEndToEnd() = withStore { store, _, _ ->
        val malformedHidden = listOf(
            """{"version":1,"order":["$a"],"hidden":["$b"]}""",
            """{"version":2,"order":["$a"],"hidden":["$b"]}""",
            """{"version":3,"order":[],"hidden":null}""",
            """{"version":3,"order":[],"hidden":123}""",
            """{"version":3,"order":[],"hidden":[123]}""",
            """{"version":3,"order":[],"hidden":["bad"]}""",
            """{"version":3,"order":[],"hidden":["$a","$a"]}""",
            """{"version":3,"order":[],"hidden":["$a"],"hidden":["$b"]}""",
        )
        for (json in malformedHidden) {
            val error = runCatching { LayoutProfile.read(json.byteInputStream()) }.exceptionOrNull()
            assertTrue(json, error != null)
            if (json.contains(""""version":1""") || json.contains(""""version":2""")) {
                assertEquals("Hidden apps, panels, placement and rail position require v3.", error?.message)
            }
        }

        // Round-trip encode -> read -> propose with deterministic sorted hidden output and overlap with order
        val missing = "com.example.absent/com.example.absent.Entry"
        val profile = HomeProfile(order = listOf(b, a), hidden = linkedSetOf(b, missing, a))
        val encodedJson = JSONObject(LayoutProfile.encode(profile).toString(Charsets.UTF_8))
        val hiddenArray = encodedJson.getJSONArray("hidden")
        assertEquals(listOf(missing, a, b), List(hiddenArray.length(), hiddenArray::getString))
        val decoded = LayoutProfile.read(LayoutProfile.encode(profile).inputStream())
        val proposed = decoded.propose(HomeProfile(), listOf(a, b))
        assertEquals(profile, proposed)

        // Omitting hidden in v1, v2, v3 clears hidden on propose
        for (version in 1..3) {
            val omitted = LayoutProfile.read("""{"version":$version,"order":["$a","$b"]}""".byteInputStream())
            assertEquals(emptySet<String>(), omitted.propose(profile, listOf(a, b)).hidden)
        }

        // saveHidden: session-aware Undo, optimistic concurrency, revision rotation + panel cache invalidation
        val panel = HookPanel("demo", "Demo", PanelTemplate.CHIPS, "http://10.0.2.2/chips", 30)
        val priorImport = HomeProfile(order = listOf(a), hidden = setOf(a))
        val start = HomeProfile(order = listOf(a, b), panels = listOf(panel))
        assertEquals(LayoutStore.Result.SAVED, store.apply(HomeProfile(), priorImport))
        assertEquals(LayoutStore.Result.SAVED, store.apply(priorImport, start))
        assertEquals(priorImport, store.undoSnapshot())

        val initialScope = store.panelScope()
        val feed = LayoutStore.CachedFeed(123L, """{"items":[]}""")
        store.cache(initialScope, "demo", feed)
        assertEquals(feed, store.cached(initialScope, "demo"))

        val sessionStart = store.active()
        val sessionUndo = store.undoSnapshot()
        assertEquals(LayoutStore.Result.SAVED, store.saveHidden(sessionStart, setOf(a), sessionStart))
        val afterFirst = store.active()
        assertEquals(setOf(a), afterFirst.hidden)
        assertEquals(sessionStart, store.undoSnapshot())
        assertNotEquals(initialScope.revision, store.panelScope().revision)
        assertNull(store.cached(initialScope, "demo"))

        // Stale expected snapshot must be rejected
        assertEquals(LayoutStore.Result.CHANGED, store.saveHidden(sessionStart, setOf(a, b), sessionStart))
        assertEquals(afterFirst, store.active())

        // Second toggle in same session preserves sessionStart in Undo
        assertEquals(LayoutStore.Result.SAVED, store.saveHidden(afterFirst, setOf(a, b), sessionStart))
        val afterSecond = store.active()
        assertEquals(setOf(a, b), afterSecond.hidden)
        assertEquals(sessionStart, store.undoSnapshot())

        // Toggling back to sessionStart restores prior Undo snapshot untouched
        assertEquals(LayoutStore.Result.SAVED, store.saveHidden(afterSecond, emptySet(), sessionUndo))
        assertEquals(sessionStart, store.active())
        assertEquals(priorImport, store.undoSnapshot())
    }

    @Test fun cacheAgeUsesReceiptTimeAndRejectsClockRollback() {
        val now = 2 * HomePanels.MAX_AGE_MS
        assertTrue(HomePanels.usable(now, now))
        assertTrue(HomePanels.usable(now - HomePanels.MAX_AGE_MS + 1, now))
        assertFalse(HomePanels.usable(now - HomePanels.MAX_AGE_MS, now))
        assertFalse(HomePanels.usable(now + 1, now))
    }

    @Test fun restrictsLanAuthorityAndPanelPayloads() {
        for (url in listOf("http://10.0.2.2/a", "https://172.31.255.1:8443/a/b", "http://192.168.2.1/")) {
            assertEquals(url, PanelJson.source(url))
        }
        for (authority in listOf("8.8.8.8", "127.0.0.1", "169.254.1.1", "172.32.1.1",
            "10.0.0.01", "server.local", "user@10.0.2.2", "[::1]", "10.0.2.2:65536")) {
            assertTrue(runCatching { PanelJson.source("http://$authority/test") }.isFailure)
        }
        for (path in listOf("/?secret=hidden", "/#token", "/../admin", "/%2f")) {
            assertTrue(runCatching { PanelJson.source("http://10.0.2.2$path") }.isFailure)
        }
        val template = PanelTemplate.CHIPS
        val chip = """{"label":"Sample","value":"Ready"}"""
        for (items in listOf("[$chip,$chip,$chip,$chip]",
            """[{"label":"a","value":"b","tone":"remote"}]""",
            """[{"label":"a","value":"b","headers":{}}]""",
            """[{"label":"a","label":"b","value":"c"}]""",
            """[{"label":"a","value":"bad\u0001"}]""")) {
            assertTrue(runCatching { PanelJson.feed(template, """{"items":$items}""".toByteArray()) }.isFailure)
        }
    }

    @Test fun unsupportedRailPositionAndPanelTemplateExplainTheProblem() {
        val panel = """{"id":"demo","title":"Demo","template":"ticker","source":"http://10.0.2.2/chips","refreshSeconds":30}"""
        val cases = listOf(
            """{"version":3,"order":[],"railPosition":"top"}""" to "Unknown rail position.",
            """{"version":3,"order":[],"railPosition":1}""" to "Expected a rail position name.",
            """{"version":3,"order":[],"panels":[$panel]}""" to "Unknown panel template.",
        )
        for ((json, expectedMessage) in cases) {
            val error = runCatching { LayoutProfile.read(json.byteInputStream()) }.exceptionOrNull()
            assertTrue(json, error is IllegalArgumentException)
            assertEquals(json, expectedMessage, error?.message)
        }
    }

    @Test fun cacheIsScopedToCommittedRevisionEvenAfterUndo() = withStore { store, _, _ ->
        val doc = """{"version":3,"railPosition":"right","order":[],"panels":[{"id":"demo","title":"Demo","template":"chips","source":"http://10.0.2.2/chips","refreshSeconds":30}]}"""
        val active = LayoutProfile.read(doc.byteInputStream()).propose(HomeProfile(), emptyList())
        assertEquals(LayoutStore.Result.SAVED, store.apply(HomeProfile(), active))
        val first = store.panelScope()
        val feed = LayoutStore.CachedFeed(123, """{"items":[]}""")
        store.cache(first, "demo", feed)
        assertEquals(feed, store.cached(first, "demo"))
        val changed = active.copy(order = listOf(a))
        assertEquals(LayoutStore.Result.SAVED, store.apply(active, changed))
        assertNull(store.cached(store.panelScope(), "demo"))
        assertTrue(store.undo())
        store.cache(first, "demo", feed)
        assertNull(store.cached(store.panelScope(), "demo"))
        val legacy = LayoutProfile.read("""{"version":1,"order":[]}""".byteInputStream()).propose(active, emptyList())
        assertEquals(HomeProfile(), legacy)
    }

    @Test fun placementDefaultsAndOptInSurviveStorageAndExport() {
        val top = """{"version":3,"order":[],"theme":"spruce-night","layout":"grid"}"""
        val rail = HomeProfile(appearance = HomeAppearance(panelPlacement = PanelPlacement.RAIL))
        assertEquals(PanelPlacement.TOP, LayoutProfile.readStored(JSONObject(top)).appearance.panelPlacement)
        for (version in 1..3) {
            val imported = LayoutProfile.read("""{"order":[],"version":$version}""".byteInputStream())
            assertEquals(PanelPlacement.TOP, imported.propose(rail, emptyList()).appearance.panelPlacement)
        }
        val explicit = LayoutProfile.read("""{"order":[],"panelPlacement":"top","version":3}""".byteInputStream())
        assertEquals(PanelPlacement.TOP, explicit.appearance?.panelPlacement)
        assertEquals(rail, LayoutProfile.readStored(LayoutProfile.document(rail)))
        val exported = LayoutProfile.read(LayoutProfile.encode(rail).inputStream())
        assertEquals(rail, exported.propose(HomeProfile(), emptyList()))
    }

    @Test fun malformedProfileDoesNotReachPreview() {
        val malformed = listOf(
            """{"version":1,"order":[],"panelPlacement":"rail"}""",
            """{"version":2,"order":[],"panelPlacement":"rail"}""",
            """{"version":3,"order":[],"panelPlacement":"side"}""",
            """{"version":3,"order":[],"panelPlacement":null}""",
            """{"version":3,"order":[],"panelPlacement":"rail","panelPlacement":"top"}""",
            """{"version":1,"order":["com.example/3Player"]}""",
            """{"version":1,"order":["com.example/Activity\u0001Name"]}""",
            """{"version":5,"order":[]}""",
            """{"version":2,"order":[],"theme":"unexpected"}""",
            """{"version":2,"order":[],"theme":"warm-paper","theme":"spruce-night"}""",
            """{"version":1,"order":[],"colorMode":"light"}""",
            """{"version":2,"order":[],"colorMode":"sepia"}""",
            """{"version":2,"order":[],"colorMode":null}""",
            """{"version":3,"order":[],"colorMode":"dark","colorMode":"light"}""",
            """{"version":2,"order":["$a","$a"]}""",
            """{"version":2,"order":[],"layout":false}""",
            """{"version":1,"order":[],"layout":"list"}""",
        )
        malformed.forEach { json -> assertTrue(json, runCatching { LayoutProfile.read(json.byteInputStream()) }.isFailure) }
        val valid = "com.example/com.example.Écran\$Entry"
        val v1 = LayoutProfile.read("""{"version":1,"home":{"order":["$valid"]}}""".byteInputStream())
        assertEquals(listOf(valid), v1.order)
        assertEquals(HomeAppearance(), v1.appearance)
        val v2 = HomeProfile(order = listOf(a, b), appearance = daylight)
        val decoded = LayoutProfile.read(LayoutProfile.encode(v2).inputStream())
        assertEquals(v2, HomeProfile(order = decoded.order, appearance = decoded.appearance))
    }

    private fun withStore(test: (LayoutStore, android.content.SharedPreferences, File) -> Unit) {
        val name = "test-layout-" + UUID.randomUUID()
        val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        val scoped = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(key: String, mode: Int) = prefs
        }
        val file = File(context.applicationInfo.dataDir, "shared_prefs/$name.xml")
        try {
            test(LayoutStore(scoped), prefs, file)
        } finally {
            file.deleteRecursively()
            File(file.path + ".bak").deleteRecursively()
            context.deleteSharedPreferences(name)
        }
    }

    @Test fun legacyStateAndUndoMigrateAndNoOpKeepsUndo() = withStore { store, prefs, _ ->
        assertTrue(prefs.edit().putString("order", """["$a","$b"]""").putString("undo", """["$b","$a"]""").commit())
        val previous = HomeProfile(listOf(a, b))
        assertEquals(previous, store.active())
        assertTrue(store.canUndo())
        assertEquals(LayoutStore.Result.SAVED, store.apply(previous, previous))
        assertTrue(store.canUndo())
        assertTrue(store.undo())
        assertEquals(HomeProfile(listOf(b, a)), store.active())
        assertFalse(store.canUndo())
    }

    @Test fun failedWritesPreserveTheFullProfileAndUndo() = withStore { store, prefs, file ->
        val original = HomeProfile(order = listOf(a, b))
        val applied = HomeProfile(order = listOf(b, a), appearance = daylight)
        assertEquals(LayoutStore.Result.SAVED, store.saveOrder(HomeProfile(), original.order))
        assertEquals(LayoutStore.Result.SAVED, store.apply(original, applied))
        assertEquals(LayoutStore.Result.CHANGED, store.apply(original, HomeProfile()))
        val expected = prefs.all.toMap()
        assertTrue(file.delete())
        for (path in listOf(file, File(file.path + ".bak"))) {
            assertTrue(path.mkdir())
            File(path, "occupied").writeText("test")
        }
        val writes = listOf(
            { store.saveOrder(applied, original.order) == LayoutStore.Result.SAVED },
            { store.saveAppearance(applied, HomeAppearance(HomeTheme.FILAMENT, HomeColorMode.DARK), applied) == LayoutStore.Result.SAVED },
            { store.saveHidden(applied, setOf(a), applied) == LayoutStore.Result.SAVED },
            { store.saveVisibility(applied, setOf(a), setOf(b), applied) == LayoutStore.Result.SAVED },
            { store.saveAmbient(applied, AmbientConfig(idleMinutes = 10), applied) == LayoutStore.Result.SAVED },
            { store.apply(applied, original) == LayoutStore.Result.SAVED },
            { store.undo() },
        )
        for (write in writes) {
            assertFalse(write())
            assertEquals(expected, prefs.all)
            assertEquals(applied, store.active())
            assertTrue(store.canUndo())
        }
    }

    @Test fun relabelForReSortsAppsForResetPreviewAndKeepsInputsAfterApps() {
        val zebraKey = "example.tv/example.tv.Zebra"
        val betaKey = "example.tv/example.tv.Beta"
        val hdmiKey = "input:com.oem/.Hdmi1/HW1"
        val zebraRenamed = Target(
            key = zebraKey,
            label = "AAA",
            intent = Intent(),
            kind = TargetKind.APP,
            defaultLabel = "Zebra",
            owningPackageName = "example.tv",
        )
        val beta = Target(
            key = betaKey,
            label = "Beta",
            intent = Intent(),
            kind = TargetKind.APP,
            defaultLabel = "Beta",
            owningPackageName = "example.tv",
        )
        val hdmiRenamed = Target(
            key = hdmiKey,
            label = "AAA Console",
            intent = Intent(),
            kind = TargetKind.TV_INPUT,
            defaultLabel = "HDMI 1",
            inputBadge = TvInputPort.badgeFor(TvInputPort.TYPE_HDMI, "HDMI 1"),
        )
        val resetCatalog = listOf(zebraRenamed, beta, hdmiRenamed)
            .relabelFor(HomeProfile())
            .orderedBy(HomeProfile())
        assertEquals(listOf(betaKey, zebraKey, hdmiKey), resetCatalog.map { it.key })
        assertEquals(listOf("Beta", "Zebra", "HDMI 1"), resetCatalog.map { it.label })
    }

    @Test fun profileScreenPreservesNonContentUriErrorAcrossResumeAndDrainsQueuedLanImport() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val screen = instrumentation.startActivitySync(
            Intent(context, ProfileScreen::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as ProfileScreen

        fun waitUi(label: String, predicate: () -> Boolean) {
            val deadline = SystemClock.elapsedRealtime() + 15_000L
            while (SystemClock.elapsedRealtime() < deadline) {
                var ok = false
                instrumentation.runOnMainSync { ok = predicate() }
                if (ok) return
                SystemClock.sleep(50)
            }
            fail(label)
        }

        try {
            waitUi("ProfileScreen did not finish initial load") { !screen.isBusy }
            instrumentation.runOnMainSync {
                screen.handlePickerResult(2, Activity.RESULT_OK, Intent().setData(Uri.parse("file:///tmp/bad.json")))
                instrumentation.callActivityOnResume(screen)
            }
            waitUi("Non-content URI error was overwritten on resume") {
                !screen.isBusy && screen.statusText == "Select a document from a local file provider."
            }

            // Simulate a LAN profile handoff arriving while onResume's runIo is in flight (busy == true).
            instrumentation.runOnMainSync {
                instrumentation.callActivityOnResume(screen)
                assertTrue("Expected onResume to enter busy state", screen.isBusy)
                screen.handleLanProfileReceived(ProfileImport(order = emptyList(), appearance = HomeAppearance(HomeTheme.HEARTH)))
            }
            waitUi("Queued LAN profile handoff did not open Preview layout") {
                !screen.isBusy && screen.isReviewShowing
            }
        } finally {
            instrumentation.runOnMainSync { screen.finish() }
        }
    }

    @Test fun v4PackageTargetsAndNewAppsAcceptExportAndStoreRoundTrip() = withStore { store, _, _ ->
        val hdmi1 = "input:com.oem/.Hdmi1/HW1"
        val hdmi2 = "input:com.oem/.Hdmi2/HW2"
        val fullV1 = """
            {
              "version": 1,
              "home": {
                "order": ["pkg:com.netflix.ninja", "$a", "$hdmi1", "pkg:gone.app"],
                "hidden": ["pkg:com.hidden.tv", "$hdmi2"],
                "shown": ["pkg:com.allowed.tv", "$b"],
                "header": {
                  "title": "Living Room",
                  "showTitle": true,
                  "subtitle": "Press OK to open",
                  "showSubtitle": false
                },
                "newApps": {
                  "tv": "hide",
                  "standard": "show",
                  "position": "start"
                }
              },
              "items": {
                "pkg:com.netflix.ninja": { "label": "Movies", "thumbnail": "assets/netflix.webp" },
                "$a": { "label": "First", "showLabel": false },
                "$hdmi1": { "label": "PS5" }
              },
              "appearance": {
                "theme": "hearth",
                "colorMode": "light",
                "layout": "list",
                "railPosition": "right",
                "panelPlacement": "rail",
                "font": "atkinson",
                "tiles": {
                  "radius": "soft",
                  "shadow": "subtle",
                  "showLabels": false
                }
              }
            }
        """.trimIndent()
        val imported = LayoutProfile.read(fullV1.byteInputStream())
        val expectedPolicy = NewAppsPolicy(
            tv = NewAppVisibility.HIDE,
            standard = NewAppVisibility.SHOW,
            position = NewAppPosition.START,
        )
        assertEquals(listOf("pkg:com.netflix.ninja", a, hdmi1, "pkg:gone.app"), imported.order)
        assertEquals(listOf("pkg:com.hidden.tv", hdmi2), imported.hidden)
        assertEquals(listOf("pkg:com.allowed.tv", b), imported.shown)
        assertEquals(mapOf("pkg:com.netflix.ninja" to "Movies", a to "First", hdmi1 to "PS5"), imported.items.mapValues { it.value.label }.filterValues { it != null })
        assertEquals(HomeHeader(title = "Living Room", showTitle = true, subtitle = "Press OK to open", showSubtitle = false), imported.header)
        assertEquals(expectedPolicy, imported.newApps)

        val proposed = imported.propose(HomeProfile(), emptyList())
        val doc = LayoutProfile.document(proposed)
        assertEquals(CANONICAL_PROFILE_VERSION, doc.getInt("version"))
        assertNotNull(doc.getJSONObject("home").optJSONObject("newApps"))
        assertEquals(proposed, LayoutProfile.readStored(doc))

        // Canonical encode -> read -> propose -> encode is byte-identical.
        val encoded = LayoutProfile.encode(proposed)
        val roundTripped = LayoutProfile.read(encoded.inputStream()).propose(HomeProfile(), emptyList())
        assertEquals(proposed, roundTripped)
        assertArrayEquals(encoded, LayoutProfile.encode(roundTripped))

        // Stored round-trip through LayoutStore and Undo.
        assertEquals(LayoutStore.Result.SAVED, store.apply(HomeProfile(), proposed))
        assertEquals(proposed, store.active())
        assertTrue(store.undo())
        assertEquals(HomeProfile(), store.active())

        // Partial newApps fills omitted keys with defaults; pkg:-only v1 omits default newApps.
        val partialTv = LayoutProfile.read("""{"version":1,"home":{"newApps":{"tv":"hide"}}}""".byteInputStream())
        assertEquals(NewAppsPolicy(tv = NewAppVisibility.HIDE), partialTv.newApps)
        val partialStd = LayoutProfile.read("""{"version":1,"home":{"newApps":{"standard":"show"}}}""".byteInputStream())
        assertEquals(NewAppsPolicy(standard = NewAppVisibility.SHOW), partialStd.newApps)
        val partialPos = LayoutProfile.read("""{"version":1,"home":{"newApps":{"position":"start"}}}""".byteInputStream())
        assertEquals(NewAppsPolicy(position = NewAppPosition.START), partialPos.newApps)
        val emptyPolicy = LayoutProfile.read("""{"version":1,"home":{"order":["pkg:com.netflix.ninja"],"newApps":{}}}""".byteInputStream())
        assertEquals(NewAppsPolicy(), emptyPolicy.newApps)
        val pkgOnly = emptyPolicy.propose(HomeProfile(), emptyList())
        val pkgOnlyDoc = LayoutProfile.document(pkgOnly)
        assertEquals(CANONICAL_PROFILE_VERSION, pkgOnlyDoc.getInt("version"))
        assertFalse(pkgOnlyDoc.getJSONObject("home").has("newApps"))

        // Malformed stored newApps falls back to defaults cleanly.
        val badStored = LayoutProfile.document(proposed).apply {
            getJSONObject("home").put(
                "newApps",
                JSONObject().put("tv", "bogus").put("standard", 42).put("position", "middle"),
            )
        }
        assertEquals(NewAppsPolicy(), LayoutProfile.readStored(badStored).newApps)

        // End-to-end catalog ordering, relabeling, visibility, and diffs with pkg: targets and newApps.
        val netflixMain = "com.netflix.ninja/com.netflix.ninja.MainActivity"
        val allowedTv = "com.allowed.tv/com.allowed.tv.Main"
        val hiddenTv = "com.hidden.tv/com.hidden.tv.Main"
        val unnamedTv = "com.unnamed.tv/com.unnamed.tv.Main"
        val unnamedStd = "com.unnamed.std/com.unnamed.std.Main"
        val catalog = listOf(
            target(netflixMain, "Netflix", AppKind.LEANBACK),
            target(allowedTv, "Allowed TV", AppKind.LEANBACK),
            target(hiddenTv, "Hidden TV", AppKind.LEANBACK),
            target(unnamedTv, "Unnamed TV", AppKind.LEANBACK),
            target(unnamedStd, "Unnamed Std", AppKind.STANDARD),
        )
        val v4Profile = HomeProfile(
            order = listOf("pkg:com.netflix.ninja", "pkg:com.allowed.tv"),
            hidden = setOf("pkg:com.hidden.tv"),
            shown = setOf("pkg:com.allowed.tv"),
            items = mapOf("pkg:com.netflix.ninja" to ItemConfig(label = "Movies")),
            newApps = NewAppsPolicy(
                tv = NewAppVisibility.HIDE,
                standard = NewAppVisibility.SHOW,
                position = NewAppPosition.START,
            ),
        )
        val keys = v4Profile.resolvedKeys(catalog)
        val relabeled = catalog.relabelFor(v4Profile, keys)
        assertEquals("Movies", relabeled.first { it.key == netflixMain }.label)
        val ordered = relabeled.orderedBy(v4Profile, keys)
        val visible = ordered.filter { v4Profile.isOnHome(it, keys) }
        // Unnamed standard app shows (standard=SHOW) and comes first (position=START);
        // unnamed TV app is hidden (tv=HIDE); allowedTv is allowlisted via shown; hiddenTv is hidden.
        assertEquals(listOf(unnamedStd, allowedTv), visible.map { it.key })

        // Restyling component <-> pkg: for the same installed app reports zero diff.
        val installedIds = catalog.mapTo(hashSetOf()) { it.key }
        assertFalse(HiddenAppsDiff.compute(setOf(hiddenTv), setOf("pkg:com.hidden.tv"), installedIds, keys = keys).changed)
        assertFalse(ShownAppsDiff.compute(setOf(allowedTv), setOf("pkg:com.allowed.tv"), installedIds, keys = keys).changed)
        assertFalse(LabelsDiff.compute(mapOf(netflixMain to "Movies"), mapOf("pkg:com.netflix.ninja" to "Movies"), installedIds, keys).changed)
    }

    @Test fun v4PackageTargetsAndNewAppsRejectInvalidAndLowerVersions() {
        val requireV4 = "Package targets and newApps require v4."
        val lowerVersionCases = listOf(
            """{"version":1,"order":["pkg:com.netflix.ninja"]}""",
            """{"version":2,"order":["pkg:com.netflix.ninja"]}""",
            """{"version":3,"order":["pkg:com.netflix.ninja"]}""",
            """{"version":3,"order":[],"hidden":["pkg:com.netflix.ninja"]}""",
            """{"version":3,"order":[],"shown":["pkg:com.netflix.ninja"]}""",
            """{"version":3,"order":[],"labels":{"pkg:com.netflix.ninja":"Movies"}}""",
            """{"version":1,"order":[],"newApps":{}}""",
            """{"version":2,"order":[],"newApps":{"tv":"show"}}""",
            """{"version":3,"order":[],"newApps":{"tv":"show","standard":"hide","position":"end"}}""",
            """{"version":3,"order":[],"newApps":{"tv":"hide"}}""",
        )
        for (json in lowerVersionCases) {
            val error = runCatching { LayoutProfile.read(json.byteInputStream()) }.exceptionOrNull()
            assertTrue(json, error is IllegalArgumentException)
            assertEquals(json, requireV4, error?.message)
        }

        val badVersions = listOf(
            """{"version":0,"order":[]}""",
            """{"version":5,"order":[]}""",
            """{"version":"4","order":[]}""",
            """{"version":4.5,"order":[]}""",
        )
        for (json in badVersions) {
            val error = runCatching { LayoutProfile.read(json.byteInputStream()) }.exceptionOrNull()
            assertTrue(json, error is IllegalArgumentException)
            assertEquals(json, "Expected profile version 1, 2, 3 or 4.", error?.message)
        }

        val tooLongPkg = "pkg:" + "a".repeat(252)
        val invalidV4 = listOf(
            // Malformed pkg: targets across all four fields.
            """{"version":4,"order":["pkg:"]}""",
            """{"version":4,"order":["pkg:com..bad"]}""",
            """{"version":4,"order":["pkg:1bad"]}""",
            """{"version":4,"order":["pkg:com/Act"]}""",
            """{"version":4,"order":["$tooLongPkg"]}""",
            """{"version":4,"order":[],"hidden":["pkg:"]}""",
            """{"version":4,"order":[],"shown":["pkg:com..bad"]}""",
            """{"version":4,"order":[],"shown":["input:com.oem/.Hdmi1/HW1"]}""",
            """{"version":4,"order":[],"labels":{"pkg:1bad":"Bad"}}""",
            // Duplicate pkg: entries in the same list or labels object.
            """{"version":4,"order":["pkg:com.a","pkg:com.a"]}""",
            """{"version":4,"order":[],"hidden":["pkg:com.a","pkg:com.a"]}""",
            """{"version":4,"order":[],"shown":["pkg:com.a","pkg:com.a"]}""",
            """{"version":4,"order":[],"labels":{"pkg:com.a":"A","pkg:com.a":"B"}}""",
            // Contradictory hidden/shown conflicts involving pkg: targets.
            """{"version":4,"order":[],"hidden":["pkg:com.a"],"shown":["pkg:com.a"]}""",
            """{"version":4,"order":[],"hidden":["pkg:com.a"],"shown":["com.a/com.a.Main"]}""",
            """{"version":4,"order":[],"hidden":["com.a/com.a.Main"],"shown":["pkg:com.a"]}""",
            // Malformed newApps objects, unknown or duplicate keys, and bad enum values.
            """{"version":4,"order":[],"newApps":null}""",
            """{"version":4,"order":[],"newApps":[]}""",
            """{"version":4,"order":[],"newApps":"hide"}""",
            """{"version":4,"order":[],"newApps":{"unknown":"show"}}""",
            """{"version":4,"order":[],"newApps":{"tv":"show","tv":"hide"}}""",
            """{"version":4,"order":[],"newApps":{"tv":"yes"}}""",
            """{"version":4,"order":[],"newApps":{"tv":true}}""",
            """{"version":4,"order":[],"newApps":{"standard":"always"}}""",
            """{"version":4,"order":[],"newApps":{"standard":1}}""",
            """{"version":4,"order":[],"newApps":{"position":"top"}}""",
            """{"version":4,"order":[],"newApps":{"position":null}}""",
            """{"version":4,"order":[],"unexpected":true}""",
        )
        for (json in invalidV4) {
            assertTrue(json, runCatching { LayoutProfile.read(json.byteInputStream()) }.isFailure)
        }

        // Non-contradictory exact + pkg: in the same list (exact wins; review notes shadow) and
        // distinct exact components of the same package across hidden/shown remain valid in v4.
        val shadowed = LayoutProfile.read(
            """{"version":4,"order":["pkg:example.tv","$a"],"hidden":["pkg:com.x","com.x/com.x.A"],"shown":["com.y/com.y.B"],"labels":{"pkg:example.tv":"Pkg","$a":"Exact"}}""".byteInputStream(),
        )
        assertEquals(listOf("pkg:example.tv", a), shadowed.order)
        val distinctExact = LayoutProfile.read(
            """{"version":4,"order":[],"hidden":["$a"],"shown":["$b"]}""".byteInputStream(),
        )
        assertEquals(listOf(a), distinctExact.hidden)
        assertEquals(listOf(b), distinctExact.shown)
    }

    @Test fun unifiedV1ProfilesAndFixturesRoundTripByteIdentically() {
        val fixtureBytes = InstrumentationRegistry.getInstrumentation().context.assets
            .open("fixtures/valid/v1-tailored-single-tv.json").use { it.readBytes() }
        val fixtureProfile = LayoutProfile.read(fixtureBytes.inputStream()).propose(HomeProfile(), emptyList())
        val fixtureExport = LayoutProfile.encode(fixtureProfile)
        val fixtureJson = JSONObject(fixtureExport.toString(Charsets.UTF_8))
        assertEquals(CANONICAL_PROFILE_VERSION, fixtureJson.getInt("version"))
        assertArrayEquals(
            fixtureExport,
            LayoutProfile.encode(LayoutProfile.read(fixtureExport.inputStream()).propose(HomeProfile(), emptyList())),
        )

        val hdmi1 = "input:com.oem/.Hdmi1/HW1"
        val panel = HookPanel(
            id = "office-agenda",
            title = "Office agenda",
            template = PanelTemplate.AGENDA,
            source = "http://192.168.50.20:8080/agenda.json",
            refreshSeconds = 30,
        )
        val fullV1 = HomeProfile(
            sections = listOf(HomeSection("watch", "Watch", listOf(a, hdmi1, b), showLabels = false)),
            startFocus = "section:watch",
            header = HomeHeader(title = "Office", showTitle = true, subtitle = "Quick launch", showSubtitle = false),
            appearance = HomeAppearance(
                theme = HomeTheme.GLADE,
                colorMode = HomeColorMode.LIGHT,
                layout = HomeLayout.LIST,
                railPosition = RailPosition.RIGHT,
                panelPlacement = PanelPlacement.RAIL,
                font = HomeFont.ATKINSON,
                tiles = TileAppearance(TileCornerRadius.SOFT, TileShadow.SUBTLE, showLabels = false),
            ),
            panels = listOf(panel),
            hidden = setOf(b, hdmi1),
            shown = setOf(a),
            items = mapOf(
                hdmi1 to ItemConfig(label = "Console"),
                a to ItemConfig(
                    label = "Alpha",
                    thumbnail = ThumbnailSpec("assets/alpha.webp", ThumbnailFit.CONTAIN, "#1F2640"),
                    showLabel = true,
                ),
            ),
            screenRest = AmbientConfig(idleMinutes = 10, showClock = true, showPanels = false),
        )
        for (profile in listOf(HomeProfile(), HomeProfile(order = listOf(a, b), appearance = daylight), fullV1, fixtureProfile)) {
            val firstBytes = LayoutProfile.encode(profile)
            val parsedJson = JSONObject(firstBytes.toString(Charsets.UTF_8))
            assertEquals(CANONICAL_PROFILE_VERSION, parsedJson.getInt("version"))
            val reparsed = LayoutProfile.read(firstBytes.inputStream()).propose(HomeProfile(), emptyList())
            assertEquals(profile, reparsed)
            assertArrayEquals(firstBytes, LayoutProfile.encode(reparsed))
        }
    }

    private fun withIsolatedFleetStore(
        codename: String = "lushan",
        test: (LayoutStore, DeviceIdentityPrefs, android.content.SharedPreferences, android.content.SharedPreferences) -> Unit,
    ) {
        val layoutName = "test-layout-" + UUID.randomUUID()
        val setupName = "test-setup-" + UUID.randomUUID()
        val layoutPrefs = context.getSharedPreferences(layoutName, Context.MODE_PRIVATE)
        val setupPrefs = context.getSharedPreferences(setupName, Context.MODE_PRIVATE)
        val scoped = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(key: String, mode: Int) =
                if (key == HomeSetupPrefs.FILE_NAME) setupPrefs else layoutPrefs
        }
        try {
            val identityPrefs = DeviceIdentityPrefs(scoped) { codename }
            test(LayoutStore(scoped, identityPrefs), identityPrefs, layoutPrefs, setupPrefs)
        } finally {
            context.deleteSharedPreferences(layoutName)
            context.deleteSharedPreferences(setupName)
        }
    }

    @Test fun fleetParserRejectsCredentialsLowerVersionsAndInvalidFields() {
        val requireV4 = "Schema, meta and device overlays require v4."
        val lowerVersionCases = listOf(
            """{"version":1,"order":[],"${'$'}schema":"https://example.com/s.json"}""",
            """{"version":2,"order":[],"meta":{"name":"home"}}""",
            """{"version":3,"order":[],"${'$'}schema":"https://example.com/s.json"}""",
            """{"version":3,"order":[],"meta":{"name":"home"}}""",
            """{"version":3,"order":[],"meta":{}}""",
            """{"version":3,"order":[],"devices":[]}""",
        )
        for (json in lowerVersionCases) {
            val error = runCatching { LayoutProfile.read(json.byteInputStream()) }.exceptionOrNull()
            assertTrue(json, error is IllegalArgumentException)
            assertEquals(json, requireV4, error?.message)
        }

        val credMsg = "Credential fields are not allowed in profile files."
        val credentialCases = listOf(
            """{"version":4,"order":[],"token":"ghp_abc"}""",
            """{"version":3,"order":[],"PAT":"secret"}""",
            """{"version":4,"order":[],"meta":{"Secret":"x"}}""",
            """{"version":4,"order":[],"ambient":{"password":"x"}}""",
            """{"version":4,"order":[],"newApps":{"apiKey":"x"}}""",
            """{"version":4,"order":[],"panels":[{"id":"a","title":"A","template":"chips","source":"http://10.0.0.1/c","refreshSeconds":30,"API_KEY":"x"}]}""",
            """{"version":4,"order":[],"devices":[{"id":"office","match":{"tvName":"office"},"set":{},"Authorization":"x"}]}""",
            """{"version":4,"order":[],"devices":[{"id":"office","match":{"tvName":"office","Bearer":"x"},"set":{}}]}""",
            """{"version":4,"order":[],"devices":[{"id":"office","match":{"tvName":"office"},"set":{"token":"x"}}]}""",
        )
        for (json in credentialCases) {
            val error = runCatching { LayoutProfile.read(json.byteInputStream()) }.exceptionOrNull()
            assertTrue(json, error is IllegalArgumentException)
            assertEquals(json, credMsg, error?.message)
        }

        val nineOverlays = (1..9).joinToString(",") { i ->
            """{"id":"tv-$i","match":{"tvName":"tv-$i"},"set":{}}"""
        }
        val invalidFleetCases = listOf(
            """{"version":4,"order":[],"${'$'}schema":"http://example.com/s.json"}""",
            """{"version":4,"order":[],"${'$'}schema":"https://user:pass@example.com/s.json"}""",
            """{"version":4,"order":[],"${'$'}schema":123}""",
            """{"version":4,"order":[],"meta":null}""",
            """{"version":4,"order":[],"meta":{"unknown":"x"}}""",
            """{"version":4,"order":[],"meta":{"name":"a","name":"b"}}""",
            """{"version":4,"order":[],"meta":{"name":""}}""",
            """{"version":4,"order":[],"meta":{"source":"https://user:pass@github.com/o/r"}}""",
            """{"version":4,"order":[],"devices":null}""",
            """{"version":4,"order":[],"devices":[$nineOverlays]}""",
            """{"version":4,"order":[],"devices":[{"id":"office","match":{"tvName":"office"}}]}""",
            """{"version":4,"order":[],"devices":[{"id":"Bad_Id","match":{"tvName":"office"},"set":{}}]}""",
            """{"version":4,"order":[],"devices":[{"id":"office","match":{"tvName":"office"},"set":{}},{"id":"office","match":{"deviceCodename":"lushan"},"set":{}}]}""",
            """{"version":4,"order":[],"devices":[{"id":"office","match":{},"set":{}}]}""",
            """{"version":4,"order":[],"devices":[{"id":"office","match":{"tvName":"Bad_Name"},"set":{}}]}""",
            """{"version":4,"order":[],"devices":[{"id":"office","match":{"deviceCodename":"  "},"set":{}}]}""",
            """{"version":4,"order":[],"devices":[{"id":"office","match":{"tvName":"office"},"set":{"version":4}}]}""",
            """{"version":4,"order":[],"devices":[{"id":"office","match":{"tvName":"office"},"set":{"theme":"spruce-night"}}]}""",
            """{"version":4,"order":[],"devices":[{"id":"office","match":{"tvName":"office"},"set":{"hidden":["pkg:com.a"],"shown":["com.a/com.a.Main"]}}]}""",
        )
        for (json in invalidFleetCases) {
            assertTrue(json, runCatching { LayoutProfile.read(json.byteInputStream()) }.isFailure)
        }
    }

    @Test fun profilesV2MigratesToV3AndMirrorsResolvedV2ForRollback() = withIsolatedFleetStore("lushan") { store, _, layoutPrefs, _ ->
        val activeV2 = HomeProfile(order = listOf(a, b), appearance = daylight)
        val undoV2 = HomeProfile(order = listOf(b, a), appearance = HomeAppearance(HomeTheme.GLADE))
        val seededV2 = JSONObject()
            .put("active", LayoutProfile.document(activeV2))
            .put("undo", LayoutProfile.document(undoV2))
        assertTrue(layoutPrefs.edit().putString("profiles_v2", seededV2.toString()).commit())
        assertFalse(layoutPrefs.contains("profiles_v3"))

        // First read migrates profiles_v2 -> profiles_v3 one-way with empty overrides.
        val state = store.state()
        assertEquals(activeV2, state.active)
        assertEquals(undoV2, state.undo)
        assertEquals(ProfilePatch.EMPTY, state.activeSlot.override)
        assertEquals(ProfilePatch.EMPTY, state.undoEntry?.slot?.override)
        assertTrue(layoutPrefs.contains("profiles_v3"))

        val v3Stored = JSONObject(requireNotNull(layoutPrefs.getString("profiles_v3", null)))
        assertEquals(0, v3Stored.getJSONObject("active").getJSONObject("override").length())
        assertEquals(0, v3Stored.getJSONObject("undo").getJSONObject("override").length())

        // Undo restores the migrated undo snapshot and keeps mirroring profiles_v2.
        assertTrue(store.undo())
        assertEquals(undoV2, store.active())
        assertFalse(store.canUndo())
        val mirroredV2 = JSONObject(requireNotNull(layoutPrefs.getString("profiles_v2", null)))
        assertEquals(undoV2, LayoutProfile.readStored(mirroredV2.getJSONObject("active")))
        assertFalse(mirroredV2.has("undo"))
    }

    @Test fun fleetOverlaysEagerFoldExportUndoAndTvNameLifecycleWorkEndToEnd() = withIsolatedFleetStore("lushan") { store, identityPrefs, layoutPrefs, setupPrefs ->
        val hdmi1 = "input:com.oem/.Hdmi1/HW1"
        val hdmi2 = "input:com.oem/.Hdmi2/HW2"
        val schema = "https://georgebuilds.github.io/mirror-tv-launcher/schema/mirror-profile.v4.json"
        val fleetJson = """
            {
              "${'$'}schema": "$schema",
              "version": 4,
              "meta": {
                "name": "fernandez-household",
                "revision": "2026-12-18.1",
                "source": "https://github.com/georgebuilds/home-config"
              },
              "order": ["pkg:com.netflix.ninja", "$a", "$hdmi1"],
              "labels": {
                "$hdmi1": "Console",
                "$hdmi2": "Switch"
              },
              "theme": "lumen",
              "colorMode": "dark",
              "layout": "grid",
              "railPosition": "left",
              "panels": [],
              "devices": [
                {
                  "id": "office",
                  "match": {
                    "tvName": "office",
                    "deviceCodename": "lushan"
                  },
                  "set": {
                    "theme": "hearth",
                    "layout": "list",
                    "labels": {
                      "$hdmi1": "Office HDMI"
                    },
                    "panelPlacement": "top",
                    "shown": []
                  }
                },
                {
                  "id": "jamie",
                  "match": {
                    "deviceCodename": "keoneae"
                  },
                  "set": {
                    "theme": "glade",
                    "ambient": {
                      "idleMinutes": 10,
                      "showClock": true,
                      "showPanels": false
                    }
                  }
                }
              ]
            }
        """.trimIndent()

        val imported = LayoutProfile.read(fleetJson.byteInputStream())
        assertEquals(schema, imported.schemaUrl)
        assertEquals(ProfileMeta("fernandez-household", "2026-12-18.1", "https://github.com/georgebuilds/home-config"), imported.meta)
        assertEquals(2, imported.devices.size)

        // Apply fleet document with tvName unset -> falls back to base profile.
        val fleetDoc = imported.proposeDocument(HomeProfile(), listOf(a, b))
        assertEquals(LayoutStore.Result.SAVED, store.applyDocument(HomeProfile(), fleetDoc))
        assertEquals(HomeTheme.LUMEN, store.active().appearance.theme)
        assertEquals(mapOf(hdmi1 to "Console", hdmi2 to "Switch"), store.active().labels)

        // Changing tvName to "office" via applyTvName matches the office overlay (name + codename),
        // stores tvName only in home_setup prefs, mirrors effective profile to profiles_v2, and arms Undo.
        assertEquals(LayoutStore.Result.SAVED, store.applyTvName(store.active(), null, "office"))
        assertEquals("office", identityPrefs.tvName())
        assertEquals("office", setupPrefs.getString(DeviceIdentityPrefs.KEY_TV_NAME, null))
        assertEquals(HomeTheme.HEARTH, store.active().appearance.theme)
        assertEquals(HomeLayout.LIST, store.active().appearance.layout)
        assertEquals(mapOf(hdmi1 to "Office HDMI", hdmi2 to "Switch"), store.active().labels)
        val mirroredOfficeV2 = LayoutProfile.readStored(
            JSONObject(requireNotNull(layoutPrefs.getString("profiles_v2", null))).getJSONObject("active"),
        )
        assertEquals(store.active(), mirroredOfficeV2)

        // Undo after tvName change restores previous tvName (null) and previous effective layout.
        assertTrue(store.undo())
        assertNull(identityPrefs.tvName())
        assertFalse(setupPrefs.contains(DeviceIdentityPrefs.KEY_TV_NAME))
        assertEquals(HomeTheme.LUMEN, store.active().appearance.theme)

        // Set tvName again to "office", then make a couch edit (mode -> light).
        // With Profile Sync off, the edit folds eagerly into the matched office overlay's `set`
        // without mutating base or jamie's overlay, and Undo restores the prior fleet document while keeping tvName.
        assertEquals(LayoutStore.Result.SAVED, store.applyTvName(store.active(), null, "office"))
        val beforeCouchEdit = store.active()
        assertEquals(
            LayoutStore.Result.SAVED,
            store.saveAppearance(beforeCouchEdit, beforeCouchEdit.appearance.copy(colorMode = HomeColorMode.LIGHT), beforeCouchEdit),
        )
        assertEquals(HomeColorMode.LIGHT, store.active().appearance.colorMode)
        val exportedDoc = store.activeDocument()
        assertEquals(HomeColorMode.DARK, exportedDoc.base.appearance.colorMode)
        assertEquals(HomeColorMode.LIGHT, exportedDoc.devices[0].set.colorMode)
        assertNull(exportedDoc.devices[1].set.colorMode)
        assertEquals(ProfilePatch.EMPTY, store.state().activeSlot.override)

        // Lossless export preserves $schema, meta, base, all overlays, explicit empty shown/top placement,
        // and never leaks device-local tvName as an exported identity key outside the file's match clauses.
        val exportedBytes = LayoutProfile.encode(exportedDoc)
        val reparsedDoc = LayoutProfile.read(exportedBytes.inputStream()).toFleetDocument()
        assertEquals(exportedDoc, reparsedDoc)
        assertArrayEquals(exportedBytes, LayoutProfile.encode(reparsedDoc))

        // Normal Undo after couch edit restores the prior profile AND preserves tvName ("office").
        assertTrue(store.undo())
        assertEquals("office", identityPrefs.tvName())
        assertEquals(HomeColorMode.DARK, store.active().appearance.colorMode)

        // Importing a new profile and running Undo preserves tvName ("office") throughout.
        val plainV3 = HomeProfile(order = listOf(b, a), appearance = HomeAppearance(HomeTheme.FILAMENT))
        assertEquals(LayoutStore.Result.SAVED, store.apply(store.active(), plainV3))
        assertEquals("office", identityPrefs.tvName())
        assertEquals(plainV3, store.active())
        assertTrue(store.undo())
        assertEquals("office", identityPrefs.tvName())
        assertEquals(HomeTheme.HEARTH, store.active().appearance.theme)

        // Persisting a non-empty override in profiles_v4 resolves through apply() and Undo restores {document, override}.
        val activeSlot = store.state().activeSlot
        val overriddenSlot = activeSlot.copy(override = ProfilePatch(screenRest = ScreenRestPatch(idleMinutes = 15)))
        assertEquals(LayoutStore.Result.SAVED, store.saveSlot(store.active(), overriddenSlot, LayoutStore.UndoEntry(activeSlot)))
        assertEquals(15, store.active().screenRest.idleMinutes)
        assertEquals(ProfilePatch(screenRest = ScreenRestPatch(idleMinutes = 15)), store.state().activeSlot.override)
        // activeDocument() folds the pending override on export.
        assertEquals(15, store.activeDocument().devices[0].set.screenRest?.idleMinutes)
        assertTrue(store.undo())
        assertEquals(0, store.active().screenRest.idleMinutes)
        assertEquals(ProfilePatch.EMPTY, store.state().activeSlot.override)

        // Fleet review header renders provenance lines cleanly in Proposal.description().
        val nextDoc = fleetDoc.copy(meta = fleetDoc.meta?.copy(revision = "2026-12-18.2"))
        val header = FleetProfile.reviewHeader(fleetDoc, nextDoc, DeviceIdentity("office", "lushan"))
        val proposalText = ProfileScreen.Proposal(
            current = HomeProfile(),
            proposed = FleetProfile.resolve(nextDoc, DeviceIdentity("office", "lushan")),
            before = emptyList(),
            after = emptyList(),
            unavailable = emptyList(),
            fleetHeader = header,
            proposedDocument = nextDoc,
        ).description(0)
        assertTrue(proposalText, proposalText.contains("Profile: fernandez-household, revision 2026-12-18.1 -> 2026-12-18.2"))
        assertTrue(proposalText, proposalText.contains("This TV: office (matched by name and codename)"))
        assertTrue(proposalText, proposalText.contains("Other TVs in this file: jamie"))
        assertTrue(proposalText, proposalText.contains("Saved to: office overlay"))
    }

    @Test fun v4ReviewLinesFormatPackageMappingsShadowsNewAppsAndKeyPreservingReorder() = withStore { store, _, _ ->
        val netflix = "com.netflix.ninja/com.netflix.ninja.MainActivity"
        val stdKey = "com.tailscale.ipn/com.tailscale.ipn.MainActivity"
        val first = target(a, "First App")
        val second = target(b, "Second App")
        val netflixApp = target(netflix, "Netflix")
        val stdApp = target(stdKey, "Tailscale", kind = AppKind.STANDARD)
        val installed = listOf(first, second, netflixApp, stdApp)

        // Package mappings + shadowed pkg: entry + newApps show -> hide impact count.
        val current = HomeProfile(order = listOf(a, b, netflix))
        val proposed = HomeProfile(
            order = listOf("pkg:com.netflix.ninja", "pkg:example.tv", a),
            shown = setOf("pkg:com.netflix.ninja"),
            newApps = NewAppsPolicy(
                tv = NewAppVisibility.HIDE,
                standard = NewAppVisibility.SHOW,
                position = NewAppPosition.START,
            ),
        )
        val keys = proposed.resolvedKeys(installed)
        val reviewText = ProfileScreen.Proposal(
            current = current,
            proposed = proposed,
            before = listOf(first, second, netflixApp),
            after = listOf(stdApp, netflixApp),
            unavailable = emptyList(),
            installed = installed,
            keys = keys,
        ).description(0)
        assertTrue(
            reviewText,
            reviewText.contains("• New apps: show -> hide (TV apps), removes 2 from Home; hide -> show (standard apps), adds 1 to Home; position end -> start"),
        )
        assertTrue(reviewText, reviewText.contains("Matched by package: 1 app"))
        assertTrue(reviewText, reviewText.contains("  pkg:com.netflix.ninja -> $netflix"))
        assertTrue(reviewText, reviewText.contains("Shadowed by exact key:"))
        assertTrue(reviewText, reviewText.contains("  pkg:example.tv -> $a (exact key takes precedence)"))

        // Reversing tv: hide -> show reports adds count and marks promoted TV apps as (new app).
        val reverseText = ProfileScreen.Proposal(
            current = proposed,
            proposed = current,
            before = listOf(stdApp, netflixApp),
            after = listOf(first, second, netflixApp),
            unavailable = emptyList(),
            installed = installed,
            keys = current.resolvedKeys(installed),
        ).description(0)
        assertTrue(reverseText, reverseText.contains("• New apps: hide -> show (TV apps), adds 2 to Home"))
        assertTrue(reverseText, reverseText.contains("1. First App  (new app)"))

        // Unchanged non-default newApps appears in Unchanged line when another field changes.
        val themeOnlyOnV4 = ProfileScreen.Proposal(
            current = proposed,
            proposed = proposed.copy(appearance = HomeAppearance(HomeTheme.HEARTH)),
            before = listOf(stdApp, netflixApp),
            after = listOf(stdApp, netflixApp),
            unavailable = emptyList(),
            installed = installed,
            keys = keys,
        ).description(0)
        assertTrue(themeOnlyOnV4, themeOnlyOnV4.contains("New apps (TV hide, standard show, start)"))

        // TvNameChange unchanged summary message replaces generic file-match copy.
        val tvNameUnchanged = ProfileScreen.Proposal(
            current = current,
            proposed = current,
            before = listOf(first, second, netflixApp),
            after = listOf(first, second, netflixApp),
            unavailable = emptyList(),
            installed = installed,
            unchangedSummary = "This TV name change does not alter the current TV layout.",
        ).description(0)
        assertTrue(tvNameUnchanged, tvNameUnchanged.contains("This TV name change does not alter the current TV layout."))
        assertFalse(tvNameUnchanged, tvNameUnchanged.contains("This file matches the current TV layout."))

        // Key-style-preserving reorder saves pkg: keys back into LayoutStore without clobbering them.
        val pkgOrderProfile = HomeProfile(order = listOf("pkg:com.netflix.ninja", b))
        assertEquals(LayoutStore.Result.SAVED, store.apply(HomeProfile(), pkgOrderProfile))
        val scope = store.panelScope()
        val pkgKeys = scope.profile.resolvedKeys(installed)
        val reordered = scope.profile.reorderVisible(listOf(b, netflix, a), pkgKeys)
        assertEquals(listOf(b, "pkg:com.netflix.ninja", "pkg:example.tv"), reordered)
        assertEquals(LayoutStore.Result.SAVED, store.saveOrder(scope.profile, reordered))
        assertEquals(listOf(b, "pkg:com.netflix.ninja", "pkg:example.tv"), store.active().order)
    }
}
