package com.georgebuilds.tvhome.pilot

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import android.view.KeyEvent
import android.view.View
import android.widget.TextView
import com.georgebuilds.tvhome.core.AmbientConfig
import com.georgebuilds.tvhome.core.FleetDocument
import com.georgebuilds.tvhome.core.HomeAppearance
import com.georgebuilds.tvhome.core.HomeColorMode
import com.georgebuilds.tvhome.core.HomeHeader
import com.georgebuilds.tvhome.core.HomeProfile
import com.georgebuilds.tvhome.core.HomeTheme
import com.georgebuilds.tvhome.core.HomeWallpaper
import com.georgebuilds.tvhome.core.NewAppsPolicy
import com.georgebuilds.tvhome.core.NewAppVisibility
import com.georgebuilds.tvhome.core.ProfilePatch
import com.georgebuilds.tvhome.core.profilesync.GitBlob
import com.georgebuilds.tvhome.core.profilesync.HttpSource
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.ID_A
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.ID_B
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.context
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.findVisibleViewByLabel
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.finishSafely
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.injectKey
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.instrumentation
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.openFreshHome
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.resetAppState
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.screenBounds
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.seekHomeComponent
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.store
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.surface
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.waitOffUi
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.waitOnUi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import kotlin.math.pow

class WallpaperJourneyTest {
    private var home: HomeScreen? = null
    private var setupWasHidden = false
    private val coordinator get() = ProfileSyncCoordinator.get(context)
    private val cache get() = WallpaperCache.get(context)

    @Before fun reset() {
        resetAppState()
        val setup = HomeSetupPrefs(context)
        setupWasHidden = setup.isHidden()
        setup.setHidden(true)
    }

    @After fun finish() {
        finishSafely(home)
        HomeSetupPrefs(context).setHidden(setupWasHidden)
        resetAppState()
    }

    @Test fun manualSyncRefreshesSamePathAndHomeRestartsWithRetainedImageOffline() {
        val wallpaper = HomeWallpaper("assets/live.png")
        val profile = fixture(HomeAppearance(wallpaper = wallpaper))
        val doc = FleetDocument(base = profile)
        val bytes = LayoutProfile.encode(doc)
        val source = SyncJourneyInstrumentedTest.LoopbackSyncFeedServer().use { feed ->
            feed.body.set(bytes.decodeToString())
            feed.assets["/assets/live.png"] = imageBytes("bright")
            val source = HttpSource(feed.url)
            configure(source, enabled = false)
            assertEquals(LayoutStore.Result.SAVED, store.applyRemote(
                store.state().activeSlot, doc, ProfilePatch.EMPTY,
                AppliedRemote(GitBlob.sha1(bytes), System.currentTimeMillis(), source.identity()),
            ))
            val live = openFreshHome().also { home = it }
            assertTrue(live.surface.background is HomeBackdrop)
            assertEquals(ProfileSyncCoordinator.PullOutcome.UP_TO_DATE, coordinator.pullOnceBlocking())
            waitOnUi("Manual sync loaded the wallpaper from beside the profile") {
                wallpaperPixel(live) == BRIGHT
            }
            val firstBitmap = (live.surface.background as WallpaperBackdrop).bitmap
            feed.assets["/assets/live.png"] = imageBytes("dark")
            assertEquals(ProfileSyncCoordinator.PullOutcome.UP_TO_DATE, coordinator.pullOnceBlocking())
            waitOnUi("Sync now loaded new bytes at the same path") { wallpaperPixel(live) == DARK }
            assertFalse(firstBitmap === (live.surface.background as WallpaperBackdrop).bitmap)
            assertEquals(2, feed.requests.count { it.first == "/assets/live.png" })
            source
        }
        configure(source, enabled = false)
        val restarted = openFreshHome(home).also { home = it }
        waitOnUi("A fresh Home activity used the disk cache with the server offline") { wallpaperPixel(restarted) == DARK }
        assertEquals(LayoutStore.Result.SAVED, store.applyDocument(store.active(), FleetDocument(
            base = fixture(HomeAppearance()),
        )))
        instrumentation.runOnMainSync { restarted.refresh() }
        waitOnUi("Removing the field brings back the theme") { restarted.surface.background is HomeBackdrop }
    }

    @Test fun rendersAllWallpapersAndScreenRestRemainsBlack() {
        val source = HttpSource("https://wallpaper.example.test/profiles/fixture.json")
        configure(source, enabled = false)
        val evidence = File(context.filesDir, "theme-evidence").apply { mkdirs() }
        val measurements = mutableListOf("image,theme,mode,title,hint,focus,bitmap_bytes")
        val scenes = listOf("bright", "dark", "busy")
        for (scene in scenes) {
            val spec = HomeWallpaper("assets/$scene.png")
            val image = imageBytes(scene)
            cache.stage(WallpaperCache.key(source.identity(), spec.source), image)
            File(evidence, "wallpaper-source-$scene.png").writeBytes(image)
            var previousBitmap: Bitmap? = null
            for (mode in HomeColorMode.entries) {
                for (theme in HomeTheme.entries) {
                    val style = HomeAppearance(theme, mode, wallpaper = spec)
                    assertEquals(LayoutStore.Result.SAVED, store.applyDocument(
                        store.active(), FleetDocument(base = fixture(style)),
                    ))
                    val live = home ?: openFreshHome().also { home = it }
                    instrumentation.runOnMainSync { live.refresh() }
                    waitOnUi("Wallpaper is rendered for ${theme.value} ${mode.value} $scene") {
                        live.surface.currentAppearance == style &&
                            live.surface.background is WallpaperBackdrop &&
                            (live.surface.background as WallpaperBackdrop).bitmap.getPixel(0, 0) == sceneColor(scene)
                    }
                    seekHomeComponent(live, ID_A)
                    val bitmap = (live.surface.background as WallpaperBackdrop).bitmap
                    previousBitmap?.let { assertSame("A theme change re-decoded the same image", it, bitmap) }
                    previousBitmap = bitmap
                    assertTrue(bitmap.width <= 1920 && bitmap.height <= 1080)
                    measurements += capture(live, scene, style, bitmap.allocationByteCount, evidence)
                }
            }
        }
        File(evidence, "wallpaper-contrast.csv").writeText(measurements.joinToString("\n", postfix = "\n"))

        val live = checkNotNull(home)
        instrumentation.runOnMainSync { assertTrue(live.enterAmbientManual()) }
        waitOnUi("Screen Rest hides the wallpaper") {
            live.isAmbientResting && live.surface.visibility == View.INVISIBLE && live.surface.background is HomeBackdrop
        }
        waitOffUi("Blackout becomes pure black after its wake notice") {
            val shot = screenshot() ?: return@waitOffUi false
            try {
                val row = IntArray(shot.width)
                for (y in 0 until shot.height) {
                    shot.getPixels(row, 0, shot.width, 0, y, shot.width, 1)
                    if (row.any { it != Color.BLACK }) return@waitOffUi false
                }
                save(shot, File(evidence, "wallpaper-screen-rest.png"))
                true
            } finally {
                shot.recycle()
            }
        }
        injectKey(KeyEvent.KEYCODE_DPAD_RIGHT)
        waitOnUi("Wallpaper returns after waking Screen Rest") { wallpaperPixel(live) == BUSY }
    }

    private fun configure(source: HttpSource, enabled: Boolean) {
        assertEquals(true, coordinator.changeConfiguration {
            ProfileSyncConfigStore(context).save(ProfileSyncConfig(enabled = enabled, source = source, intervalMinutes = 0))
        })
    }

    private fun fixture(appearance: HomeAppearance) = HomeProfile(
        order = listOf(ID_A, ID_B),
        startFocus = ID_A,
        newApps = NewAppsPolicy(tv = NewAppVisibility.HIDE),
        shown = setOf(ID_A, ID_B),
        header = HomeHeader(title = TITLE, subtitle = HINT),
        appearance = appearance,
        screenRest = AmbientConfig(showClock = false, showPanels = false),
    )

    private fun wallpaperPixel(home: HomeScreen): Int? =
        (home.surface.background as? WallpaperBackdrop)?.bitmap?.getPixel(0, 0)

    private fun imageBytes(scene: String): ByteArray {
        val width = 1920
        val height = 1080
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            paint.shader = LinearGradient(0f, 0f, width.toFloat(), height.toFloat(), sceneColor(scene), when (scene) {
                "bright" -> 0xFFFFDDB0.toInt()
                "dark" -> 0xFF17385D.toInt()
                else -> 0xFF325E81.toInt()
            }, Shader.TileMode.CLAMP)
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
            paint.shader = null
            if (scene == "busy") {
                val colors = intArrayOf(0xFFFAE250.toInt(), 0xFF2B1546.toInt(), 0xFFFF698F.toInt(), 0xFF78E1CB.toInt())
                for (row in 0..11) for (column in 0..20) {
                    if (row == 0 && column == 0) continue
                    paint.color = colors[(row + column * 3) % colors.size]
                    canvas.drawCircle(column * 96f + 48f, row * 96f + 48f, 43f, paint)
                }
            } else {
                paint.color = if (scene == "bright") 0xFFF8C2A8.toInt() else 0xFF20486B.toInt()
                canvas.drawCircle(1500f, 825f, 275f, paint)
            }
            // Mark the exact source pixel so the test can distinguish newly presented images.
            bitmap.setPixel(0, 0, sceneColor(scene))
            return ByteArrayOutputStream().also { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                .toByteArray()
        } finally {
            bitmap.recycle()
        }
    }

    private fun capture(
        home: HomeScreen,
        scene: String,
        style: HomeAppearance,
        bitmapBytes: Int,
        directory: File,
    ): String {
        val name = "wallpaper-$scene-${style.theme.value}-${style.colorMode.value}"
        val palette = HomePalette.of(style)
        lateinit var title: Rect
        lateinit var hint: Rect
        lateinit var focused: Rect
        instrumentation.runOnMainSync {
            title = screenBounds(checkNotNull(findVisibleViewByLabel(home.surface, TITLE) as? TextView))
            hint = screenBounds(checkNotNull(findVisibleViewByLabel(home.surface, HINT) as? TextView))
            focused = screenBounds(checkNotNull(home.surface.findFocus()))
        }
        var ratios = listOf<Double>()
        waitOffUi("Rendered wallpaper text and focus colors were missing in $name") {
            val shot = screenshot() ?: return@waitOffUi false
            try {
                val ringX = focused.centerX()
                val edge = shot.getPixel(ringX, focused.top)
                val ring = (focused.top until focused.top + 12).map { shot.getPixel(ringX, it) }
                    .firstOrNull { it == palette.ring } ?: return@waitOffUi false
                val titleBack = shot.getPixel(title.left + 4, title.centerY())
                val hintBack = shot.getPixel(hint.left + 4, hint.centerY())
                if (edge != palette.background || titleBack != palette.background || hintBack != palette.background ||
                    !hasInk(shot, title, palette.text) || !hasInk(shot, hint, palette.secondaryText)
                ) return@waitOffUi false
                ratios = listOf(contrast(palette.text, titleBack), contrast(palette.secondaryText, hintBack), contrast(ring, edge))
                save(shot, File(directory, "$name.png"))
                true
            } finally {
                shot.recycle()
            }
        }
        assertTrue("$name title and subtitle $ratios", ratios.take(2).all { it >= 4.5 })
        assertTrue("$name focus indicator $ratios", ratios[2] >= 3.0)
        return listOf(scene, style.theme.value, style.colorMode.value).plus(
            ratios.map { String.format(Locale.US, "%.2f", it) },
        ).plus(bitmapBytes.toString()).joinToString(",")
    }

    private fun hasInk(shot: Bitmap, rect: Rect, color: Int): Boolean {
        for (y in rect.top until rect.bottom) for (x in rect.left until rect.right) {
            if (shot.getPixel(x, y) == color) return true
        }
        return false
    }

    private fun screenshot(): Bitmap? {
        val bitmap = instrumentation.uiAutomation.takeScreenshot() ?: return null
        return if (bitmap.config == Bitmap.Config.HARDWARE) {
            bitmap.copy(Bitmap.Config.ARGB_8888, false).also { bitmap.recycle() }
        } else bitmap
    }

    private fun save(bitmap: Bitmap, file: File) {
        file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }

    private fun contrast(a: Int, b: Int): Double {
        fun linear(channel: Int): Double {
            val c = channel / 255.0
            return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }
        fun luminance(color: Int) = 0.2126 * linear(Color.red(color)) +
            0.7152 * linear(Color.green(color)) + 0.0722 * linear(Color.blue(color))
        val first = luminance(a)
        val second = luminance(b)
        return (maxOf(first, second) + 0.05) / (minOf(first, second) + 0.05)
    }

    private fun sceneColor(scene: String): Int = when (scene) {
        "bright" -> BRIGHT
        "dark" -> DARK
        else -> BUSY
    }

    private companion object {
        const val TITLE = "Living room"
        const val HINT = "Choose something to watch"
        const val BRIGHT = 0xFFFFF8E5.toInt()
        const val DARK = 0xFF0A1528.toInt()
        const val BUSY = 0xFFB7E4D3.toInt()
    }
}
