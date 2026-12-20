package com.georgebuilds.tvhome.pilot

import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.georgebuilds.tvhome.core.DeviceMatch
import com.georgebuilds.tvhome.core.DeviceOverlay
import com.georgebuilds.tvhome.core.FleetDocument
import com.georgebuilds.tvhome.core.HomeAppearance
import com.georgebuilds.tvhome.core.HomeColorMode
import com.georgebuilds.tvhome.core.HomeFont
import com.georgebuilds.tvhome.core.HomeHeader
import com.georgebuilds.tvhome.core.HomeLayout
import com.georgebuilds.tvhome.core.HomeProfile
import com.georgebuilds.tvhome.core.HomeSection
import com.georgebuilds.tvhome.core.HomeTheme
import com.georgebuilds.tvhome.core.ItemConfig
import com.georgebuilds.tvhome.core.NewAppsPolicy
import com.georgebuilds.tvhome.core.NewAppVisibility
import com.georgebuilds.tvhome.core.ProfilePatch
import com.georgebuilds.tvhome.core.RailPosition
import com.georgebuilds.tvhome.core.TileAppearance
import com.georgebuilds.tvhome.core.TileCornerRadius
import com.georgebuilds.tvhome.core.TileShadow
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.ID_A
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.ID_B
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.LABEL_B
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.collectVisibleTexts
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.context
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.findVisibleViewByLabel
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.finishSafely
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.focusDialogButton
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.injectKey
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.instrumentation
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.openFreshHome
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.openProfileFromHome
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.resetAppState
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.seekHomeComponent
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.seekProfileRowById
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.shell
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.store
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.surface
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.waitOffUi
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.waitOnUi
import java.io.File
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ThemeAppearanceJourneyTest {
    private var home: HomeScreen? = null
    private var profile: ProfileScreen? = null

    private var setupWasHidden = false

    @Before fun reset() {
        resetAppState()
        val setup = HomeSetupPrefs(context)
        setupWasHidden = setup.isHidden()
        setup.setHidden(true)
    }

    @After fun finish() {
        finishSafely(profile)
        finishSafely(home)
        HomeSetupPrefs(context).setHidden(setupWasHidden)
        resetAppState()
    }

    @Test fun liveHomeSeeOnHomeAndProfileShowAllEightThemeVariants() {
        for (mode in HomeColorMode.entries) {
            for (theme in HomeTheme.entries) {
                val appearance = HomeAppearance(theme, mode)
                val fixture = fixture(appearance)
                assertEquals(LayoutStore.Result.SAVED, store.applyDocument(store.active(), FleetDocument(base = fixture)))
                val live = openFreshHome(home).also { home = it }
                seekHomeComponent(live, ID_A)
                val id = "${theme.value}-${mode.value}"
                waitOnUi("Theme fixture has focus on Home") { live.surface.findFocus()?.contentDescription == LONG_LABEL }
                assertTile(live.surface, appearance, LONG_LABEL)
                capture("$id-home", appearance) { live.surface.findFocus() }
                val backdrop = live.surface.background
                injectKey(KeyEvent.KEYCODE_DPAD_RIGHT)
                waitOnUi("D-pad moves to second tile") { live.surface.findFocus()?.contentDescription == LABEL_B }
                assertSame(backdrop, live.surface.background)
                injectKey(KeyEvent.KEYCODE_DPAD_LEFT)
                waitOnUi("D-pad returns to the long label") { live.surface.findFocus()?.contentDescription == LONG_LABEL }

                val menu = openProfileFromHome(live).also { profile = it }
                assertTrue(collectVisibleTexts(menu.window.decorView).any { it == "Theme default (${appearance.effectiveFont.label})" })
                capture("$id-profile", appearance) { menu.window.currentFocus }
                val review = preview(menu, fixture)
                assertTile(review, appearance, LONG_LABEL)
                capture("$id-see-on-home", appearance) { review.findFocus() }
                finishSafely(menu)
                profile = null
            }
        }
    }

    @Test fun couchResetsDeviceOverridesAndUndoRestoresExplicitValues() {
        DeviceIdentityPrefs(context).setTvName("den")
        val base = fixture(HomeAppearance(
            theme = HomeTheme.HEARTH,
            layout = HomeLayout.LIST,
            railPosition = RailPosition.RIGHT,
            font = HomeFont.SYSTEM,
            tiles = TileAppearance(TileCornerRadius.ROUNDED, TileShadow.NONE, showLabels = false),
        ))
        val doc = FleetDocument(base = base, devices = listOf(DeviceOverlay("den", DeviceMatch(tvName = "den"), ProfilePatch.EMPTY)))
        assertEquals(LayoutStore.Result.SAVED, store.applyDocument(store.active(), doc))
        val live = openFreshHome().also { home = it }
        seekHomeComponent(live, ID_A)
        assertTile(live.surface, base.appearance, LONG_LABEL)
        capture("hearth-dark-list-right", base.appearance) { live.surface.findFocus() }
        val menu = openProfileFromHome(live).also { profile = it }
        for ((row, announcement) in listOf(
            R.id.profile_font to "Font",
            R.id.profile_tile_corners to "Tile corners",
            R.id.profile_tile_shadow to "Tile shadow",
        )) {
            seekProfileRowById(menu, row)
            if (row == R.id.profile_tile_corners) {
                repeat(2) {
                    injectKey(KeyEvent.KEYCODE_DPAD_LEFT)
                    waitOnUi("Corner setting saved") { !menu.isBusy }
                }
            }
            injectKey(KeyEvent.KEYCODE_DPAD_LEFT)
            waitOnUi("$announcement reset saved for the matching TV") {
                !menu.isBusy && menu.statusText.startsWith("$announcement set to Theme default.")
            }
        }
        val stored = LayoutStore(context).state().activeSlot.document
        val patch = stored.devices.single().set
        assertEquals(HomeFont.THEME_DEFAULT, patch.font)
        assertEquals(TileCornerRadius.THEME_DEFAULT, patch.tileRadius)
        assertEquals(TileShadow.THEME_DEFAULT, patch.tileShadow)
        val encoded = JSONObject(LayoutProfile.encode(stored).toString(Charsets.UTF_8))
        val set = encoded.getJSONArray("devices").getJSONObject(0).getJSONObject("set").getJSONObject("appearance")
        assertTrue(set.has("font") && set.isNull("font"))
        assertTrue(set.getJSONObject("tiles").isNull("radius"))
        assertTrue(set.getJSONObject("tiles").isNull("shadow"))
        JourneyTestSupport.undoFromProfileToHome(menu, live)
        profile = null
        assertEquals(base.appearance, LayoutStore(context).active().appearance)
    }

    @Test fun enlargedTextKeepsTheFocusedNameInGridAndList() {
        val originalScale = shell("settings get system font_scale")
        try {
            shell("settings put system font_scale 1.3")
            waitOnUi("The TV applied its font scale") { context.resources.configuration.fontScale > 1f }
            val appearance = HomeAppearance(
                theme = HomeTheme.HEARTH,
                colorMode = HomeColorMode.LIGHT,
                railPosition = RailPosition.RIGHT,
                tiles = TileAppearance(showLabels = false),
            )
            val fixture = fixture(appearance)
            assertEquals(LayoutStore.Result.SAVED, store.applyDocument(store.active(), FleetDocument(base = fixture)))
            val grid = openFreshHome().also { home = it }
            seekHomeComponent(grid, ID_A)
            waitOnUi("Hidden Grid labels have a focused name readout at the larger font scale") {
                grid.resources.configuration.fontScale > 1f &&
                    collectVisibleTexts(grid.surface).any { it.contains(LONG_LABEL) } &&
                    LABEL_B !in collectVisibleTexts(grid.surface)
            }
            capture("hearth-light-grid-hidden-large-text", appearance) { grid.surface.findFocus() }

            val listAppearance = appearance.copy(layout = HomeLayout.LIST)
            assertEquals(LayoutStore.Result.SAVED, store.applyDocument(
                store.active(), FleetDocument(base = fixture.copy(appearance = listAppearance)),
            ))
            val list = openFreshHome(grid).also { home = it }
            seekHomeComponent(list, ID_A)
            assertTile(list.surface, listAppearance, LONG_LABEL)
            waitOnUi("List shows the unfocused app name even with Grid labels hidden") {
                LABEL_B in collectVisibleTexts(list.surface)
            }
            capture("hearth-light-list-right-large-text", listAppearance) { list.surface.findFocus() }
        } finally {
            finishSafely(home)
            home = null
            if (originalScale.toFloatOrNull() == null) shell("settings delete system font_scale")
            else shell("settings put system font_scale $originalScale")
        }
    }

    @Test fun oldCompleteProfilesAdoptDefaultsButKeepExplicitFormerDefaults() {
        val omitted = LayoutProfile.read("""{"version":1,"appearance":{"theme":"hearth"}}""".byteInputStream()).toFleetDocument()
        assertEquals(HomeFont.LITERATA, omitted.base.appearance.effectiveFont)
        val explicit = LayoutProfile.read(
            """{"version":1,"appearance":{"theme":"hearth","font":"system","tiles":{"radius":"rounded","shadow":"none"}}}""".byteInputStream(),
        ).toFleetDocument()
        assertEquals(explicit, LayoutProfile.read(LayoutProfile.encode(explicit).inputStream()).toFleetDocument())
        val localOverride = ProfilePatch(font = HomeFont.THEME_DEFAULT, tileShadow = TileShadow.THEME_DEFAULT)
        val localSlot = LayoutStore.StoredSlot(explicit, localOverride)
        assertEquals(localSlot, LayoutStore.readSlot(LayoutStore.slotJson(localSlot)))
        val migrated = LegacyV3StorageMigrator.migrateV2Root(
            """{"active":{"theme":"warm-paper","font":"system","tiles":{"radius":"rounded","shadow":"none"}}}""",
        ).getJSONObject("active").getJSONObject("document")
        val stored = LayoutProfile.readStoredDocument(migrated).base.appearance
        assertEquals(explicit.base.appearance.copy(colorMode = HomeColorMode.LIGHT), stored)
        assertFalse(LayoutProfile.document(omitted).getJSONObject("appearance").has("font"))
    }

    private fun fixture(appearance: HomeAppearance): HomeProfile = HomeProfile(
        sections = listOf(HomeSection("watch", "Watch", listOf(ID_A, ID_B))),
        startFocus = ID_A,
        newApps = NewAppsPolicy(tv = NewAppVisibility.HIDE),
        shown = setOf(ID_A, ID_B),
        header = HomeHeader(title = "Living room", showSubtitle = false),
        items = mapOf(ID_A to ItemConfig(label = LONG_LABEL)),
        appearance = appearance,
    )

    private fun preview(menu: ProfileScreen, fixture: HomeProfile): HomeView {
        val source = LayoutProfile.read(LayoutProfile.encode(fixture).inputStream())
        val opening = JourneyTestSupport.openPhoneEditorSession(menu).baseline
        instrumentation.runOnMainSync { menu.handleLanProfileReceived(source, fromEditor = true, openingEditor = opening) }
        waitOnUi("Phone draft review") { menu.activeReviewDialog?.window?.decorView?.hasWindowFocus() == true }
        val review = checkNotNull(menu.activeReviewDialog)
        focusDialogButton(review, "See on Home")
        injectKey(KeyEvent.KEYCODE_DPAD_CENTER)
        waitOnUi("See on Home ready") { menu.activeHomePreviewDialog?.window?.decorView?.hasWindowFocus() == true }
        return checkNotNull(menu.activeHomePreviewDialog?.findViewById<ViewGroup>(android.R.id.content)?.getChildAt(0) as? HomeView)
    }

    private fun assertTile(surface: HomeView, appearance: HomeAppearance, label: String) {
        instrumentation.runOnMainSync {
            assertTrue(surface.background is HomeBackdrop)
            assertTrue("Fixture header is visible", "Living room" in collectVisibleTexts(surface))
            val tile = checkNotNull(surface.findFocus())
            val text = checkNotNull(findVisibleViewByLabel(tile as ViewGroup, label)?.let { found ->
                if (found is TextView) found
                else (0 until tile.childCount).firstNotNullOfOrNull {
                    findVisibleViewByLabel(tile.getChildAt(it), label) as? TextView
                }
            })
            val palette = HomePalette.of(appearance)
            assertEquals(palette.accentText, text.currentTextColor)
            assertEquals(palette.focusFill, ((text.parent as ViewGroup).background as GradientDrawable).color?.defaultColor)
            assertSame(HomeTypography.bold(context, appearance.effectiveFont), text.typeface)
            val density = surface.resources.displayMetrics.density
            assertEquals((appearance.effectiveCorners.outerDp * density + .5f).toInt().toFloat(),
                (tile.background as GradientDrawable).cornerRadius)
            assertEquals((appearance.effectiveShadow.focusDp * density + .5f).toInt().toFloat(), tile.elevation)
        }
    }

    private fun capture(name: String, appearance: HomeAppearance, focusedView: () -> View?) {
        val ring = HomePalette.of(appearance).ring
        val target = Rect()
        var captured: Bitmap? = null
        waitOffUi("Expected focus ring was not presented in $name", timeoutMs = 10_000L) {
            instrumentation.runOnMainSync {
                val view = checkNotNull(focusedView())
                val location = IntArray(2)
                view.getLocationOnScreen(location)
                target.set(location[0], location[1], location[0] + view.width, location[1] + view.height)
            }
            val screenshot = instrumentation.uiAutomation.takeScreenshot() ?: return@waitOffUi false
            val readable = if (screenshot.config == Bitmap.Config.HARDWARE) {
                screenshot.copy(Bitmap.Config.ARGB_8888, false).also { screenshot.recycle() }
            } else {
                screenshot
            }
            // The View can have input focus before SurfaceFlinger presents that window.
            val center = target.centerX()
            val span = target.width() / 5
            val top = target.top.coerceAtLeast(0)
            val left = (center - span).coerceAtLeast(0)
            val right = (center + span).coerceAtMost(readable.width)
            val hasRing = (top until (top + 6).coerceAtMost(readable.height)).any { y ->
                (left until right step 2).count { x -> readable.getPixel(x, y) == ring } >= span / 2
            }
            if (hasRing && span > 0) captured = readable else readable.recycle()
            captured != null
        }
        val bitmap = checkNotNull(captured)
        try {
            val dir = File(context.filesDir, "theme-evidence").apply { mkdirs() }
            File(dir, "$name.png").outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            bitmap.recycle()
        }
    }

    private companion object {
        const val LONG_LABEL = "Weekend cinema · 映画とニュース"
    }
}
