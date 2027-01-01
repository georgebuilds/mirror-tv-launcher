package com.georgebuilds.tvhome.pilot

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.georgebuilds.tvhome.core.AmbientConfig
import com.georgebuilds.tvhome.core.FleetDocument
import com.georgebuilds.tvhome.core.HomeAppearance
import com.georgebuilds.tvhome.core.HomeColorMode
import com.georgebuilds.tvhome.core.HomeHeader
import com.georgebuilds.tvhome.core.HomeProfile
import com.georgebuilds.tvhome.core.HomeTheme
import com.georgebuilds.tvhome.core.HomeWallpaper
import com.georgebuilds.tvhome.core.HookPanel
import com.georgebuilds.tvhome.core.NewAppsPolicy
import com.georgebuilds.tvhome.core.NewAppVisibility
import com.georgebuilds.tvhome.core.PanelTemplate
import com.georgebuilds.tvhome.core.ProfilePatch
import com.georgebuilds.tvhome.core.RailPosition
import com.georgebuilds.tvhome.core.TileAppearance
import com.georgebuilds.tvhome.core.TileShadow
import com.georgebuilds.tvhome.core.profilesync.GitBlob
import com.georgebuilds.tvhome.core.profilesync.HttpSource
import com.georgebuilds.tvhome.core.profilesync.ConflictChoice
import com.georgebuilds.tvhome.core.profilesync.Validators
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.ID_A
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.ID_B
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.context
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.findVisibleViewByLabel
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.finishSafely
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.injectKey
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.instrumentation
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.openFreshHome
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.openProfileFromHome
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.resetAppState
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.screenBounds
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.seekHomeComponent
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.seekProfileRowById
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.store
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.surface
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.waitOffUi
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.waitOnUi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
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

    @Test fun aCachedWallpaperWithAnUnreadableHeaderIsReplacedAutomatically() {
        val valid = encodedImage(16, 16, Bitmap.CompressFormat.JPEG) { it.drawColor(Color.BLUE) }
        val damaged = valid.copyOf()
        val frame = (2 until damaged.size - 8).first {
            damaged[it] == 0xff.toByte() && damaged[it + 1] == 0xc0.toByte()
        }
        // Set the frame width to zero without changing segment lengths or the end marker.
        damaged[frame + 7] = 0
        damaged[frame + 8] = 0
        assertTrue("The damaged header is inside a complete container", WallpaperEncoding.inspect(damaged) != null)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(damaged, 0, damaged.size, bounds)
        assertTrue("The platform cannot read dimensions from this header", bounds.outWidth <= 0)

        SyncJourneyInstrumentedTest.LoopbackSyncFeedServer().use { feed ->
            val source = HttpSource(feed.url)
            val spec = HomeWallpaper("assets/damaged-header.jpg")
            val profile = fixture(HomeAppearance(wallpaper = spec))
            val key = cacheKey(source, spec)
            feed.body.set(LayoutProfile.encode(FleetDocument(base = profile)).decodeToString())
            feed.assets["/${spec.source}"] = valid
            val gate = SyncJourneyInstrumentedTest.LoopbackSyncFeedServer.AssetGate()
            feed.holdNextAsset.set(gate)
            configure(source, enabled = true)
            accept(source, profile)
            assertTrue(cache.stage(key, damaged))

            val live = try {
                val screen = openFreshHome().also { home = it }
                assertTrue("Home requested a replacement without Sync now", gate.started.await(15, TimeUnit.SECONDS))
                assertNull("The unreadable entry was removed before the response", cache.image(key))
                screen
            } finally {
                gate.release.countDown()
            }
            waitOnUi("Home displayed the replacement from the existing source") {
                wallpaperPixel(live)?.let { Color.blue(it) > 240 } == true
            }
        }
    }

    @Test fun manualSyncRefreshesSamePathAndHomeRestartsWithRetainedImageOffline() {
        val wallpaper = HomeWallpaper("assets/live.png")
        val profile = fixture(HomeAppearance(wallpaper = wallpaper))
        val doc = FleetDocument(base = profile)
        val bytes = LayoutProfile.encode(doc)
        val source = SyncJourneyInstrumentedTest.LoopbackSyncFeedServer().use { feed ->
            feed.body.set(bytes.decodeToString())
            feed.etag.set("\"wallpaper-profile\"")
            feed.assets["/assets/live.png"] = imageBytes("bright")
            val source = HttpSource(feed.url)
            configure(source, enabled = false)
            assertEquals(LayoutStore.Result.SAVED, store.applyRemote(
                store.state().activeSlot, doc, ProfilePatch.EMPTY,
                AppliedRemote(GitBlob.sha1(bytes), System.currentTimeMillis(), source.identity()),
                wallpaperSourceKey = WallpaperCache.sourceKey(source),
            ))
            val live = openFreshHome().also { home = it }
            assertTrue(live.surface.background is HomeBackdrop)
            assertEquals(ProfileSyncCoordinator.PullOutcome.UP_TO_DATE, coordinator.pullOnceBlocking())
            waitOnUi("Manual sync loaded the wallpaper from beside the profile") {
                wallpaperPixel(live) == BRIGHT
            }
            val firstBitmap = (live.surface.background as WallpaperBackdrop).bitmap
            feed.assets["/assets/live.png"] = imageBytes("dark")
            configure(source, enabled = true)
            assertEquals(ProfileSyncCoordinator.PullOutcome.UP_TO_DATE, coordinator.pullOnceBlocking(manual = false))
            instrumentation.waitForIdleSync()
            live.homeWorkerBarrier().get(15, TimeUnit.SECONDS)
            instrumentation.waitForIdleSync()
            coordinator.wallpaperWorkerBarrier().get(15, TimeUnit.SECONDS)
            assertEquals(1, feed.requests.count { it.first == "/assets/live.png" })
            assertEquals("\"wallpaper-profile\"", feed.requests.last { it.first == "/fleet.json" }.second)
            assertEquals(BRIGHT, wallpaperPixel(live))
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

    @Test fun syncNowQueuesAFreshAssetRequestWhileTheOldResponseIsHeld() {
        SyncJourneyInstrumentedTest.LoopbackSyncFeedServer(concurrent = true).use { feed ->
            val source = HttpSource(feed.url)
            val spec = HomeWallpaper("assets/overlapping.png")
            val profile = fixture(HomeAppearance(wallpaper = spec))
            val path = "/${spec.source}"
            val gate = SyncJourneyInstrumentedTest.LoopbackSyncFeedServer.AssetGate()
            configure(source, enabled = false)
            accept(source, profile)
            feed.body.set(LayoutProfile.encode(FleetDocument(base = profile)).decodeToString())
            feed.assets[path] = imageBytes("bright")
            feed.holdNextAsset.set(gate)
            try {
                assertEquals(ProfileSyncCoordinator.PullOutcome.UP_TO_DATE, coordinator.pullOnceBlocking())
                assertTrue("The first asset response has captured the old bytes", gate.started.await(5, TimeUnit.SECONDS))
                feed.assets[path] = imageBytes("dark")
                assertEquals(ProfileSyncCoordinator.PullOutcome.UP_TO_DATE, coordinator.pullOnceBlocking())
                assertEquals(1, feed.requests.count { it.first == path })
            } finally {
                gate.release.countDown()
            }
            // A marker behind the first request lets its completion schedule any follow-up.
            // The second marker waits for that follow-up before we count the HTTP requests.
            repeat(2) { coordinator.wallpaperWorkerBarrier().get(15, TimeUnit.SECONDS) }
            assertEquals(2, feed.requests.count { it.first == path })
            val live = openFreshHome().also { home = it }
            waitOnUi("The forced follow-up replaces the old bytes on Home") { wallpaperPixel(live) == DARK }
        }
    }

    @Test fun screenOffInvalidatesAnAssetResponseThatHasNotReachedPublication() {
        SyncJourneyInstrumentedTest.LoopbackSyncFeedServer().use { feed ->
            val source = HttpSource(feed.url)
            val spec = HomeWallpaper("assets/screen-off.png")
            val profile = fixture(HomeAppearance(wallpaper = spec))
            val gate = SyncJourneyInstrumentedTest.LoopbackSyncFeedServer.AssetGate()
            configure(source, enabled = false)
            accept(source, profile)
            feed.body.set(LayoutProfile.encode(FleetDocument(base = profile)).decodeToString())
            feed.assets["/${spec.source}"] = imageBytes("bright")
            feed.holdNextAsset.set(gate)
            try {
                assertEquals(ProfileSyncCoordinator.PullOutcome.UP_TO_DATE, coordinator.pullOnceBlocking())
                assertTrue(gate.started.await(5, TimeUnit.SECONDS))
                instrumentation.runOnMainSync { coordinator.onScreenOff() }
            } finally {
                gate.release.countDown()
            }
            coordinator.wallpaperWorkerBarrier().get(15, TimeUnit.SECONDS)
            assertNull(cache.image(cacheKey(source, spec)))
        }
    }

    @Test fun mainProfileThatRejectedAWallpaperUpdateCanFetchAndApproveItAfterUpgrade() {
        SyncJourneyInstrumentedTest.LoopbackSyncFeedServer().use { feed ->
            val source = HttpSource(feed.url)
            val old = FleetDocument(base = fixture(HomeAppearance()))
            val oldFingerprint = GitBlob.sha1(LayoutProfile.encode(old))
            val spec = HomeWallpaper("assets/upgrade.png")
            val updated = old.copy(base = old.base.copy(appearance = HomeAppearance(wallpaper = spec)))
            val updatedBytes = LayoutProfile.encode(updated)
            val updatedFingerprint = GitBlob.sha1(updatedBytes)
            configure(source, enabled = true, mode = ProfileSyncMode.REVIEW)

            // Main stores the last accepted fingerprint and validators. Its strict parser rejects
            // the wallpaper revision and writes INVALID status without accepting its validators.
            assertEquals(LayoutStore.Result.SAVED, store.applyRemote(
                store.state().activeSlot, old, ProfilePatch.EMPTY, AppliedRemote(oldFingerprint, 1, source.identity()),
                status = ProfileSyncStatus(
                    state = SyncStatusState.INVALID,
                    lastSuccessAt = 1,
                    errorCode = SyncErrorCode.INVALID,
                    fingerprintShort = GitBlob.short(updatedFingerprint),
                ),
            ))
            assertTrue(store.saveValidators(source.identity(), Validators(etag = "\"accepted\"", blobId = oldFingerprint)))
            assertNull(store.state().activeSlot.wallpaperSourceKey)
            feed.body.set(updatedBytes.decodeToString())
            feed.etag.set("\"added-wallpaper\"")
            feed.assets["/${spec.source}"] = imageBytes("bright")

            assertEquals(ProfileSyncCoordinator.PullOutcome.STAGED, coordinator.pullOnceBlocking(manual = false))
            assertEquals("/fleet.json" to "\"accepted\"", feed.requests.first())
            val review = checkNotNull(coordinator.readStagedReview())
            assertEquals(updatedFingerprint, review.staged.fingerprint)
            assertNull(store.active().appearance.wallpaper)
            coordinator.wallpaperWorkerBarrier().get(15, TimeUnit.SECONDS)
            assertFalse(feed.requests.any { it.first.startsWith("/assets/") })
            assertEquals(LayoutStore.Result.SAVED, coordinator.applyStagedChoice(
                review.activeSlot, review, review.imported.toFleetDocument(), ConflictChoice.USE_REPO_VERSION,
            ))
            assertEquals(WallpaperCache.sourceKey(source), store.state().activeSlot.wallpaperSourceKey)
            assertNull(store.state().undoEntry?.slot?.wallpaperSourceKey)
            val live = openFreshHome().also { home = it }
            waitOnUi("The accepted wallpaper appears on Home after upgrading from main") { wallpaperPixel(live) == BRIGHT }
        }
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
            cache.stage(cacheKey(source, spec), image)
            File(evidence, "wallpaper-source-$scene.png").writeBytes(image)
            var previousBitmap: Bitmap? = null
            for (mode in HomeColorMode.entries) {
                for (theme in HomeTheme.entries) {
                    val style = HomeAppearance(theme, mode, wallpaper = spec)
                    accept(source, fixture(style))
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
        val translucent = live.surface.currentAppearance.copy(cardOpacityPercent = 5)
        accept(source, fixture(translucent))
        instrumentation.runOnMainSync { live.refresh() }
        waitOnUi("Translucent cards are live before Screen Rest") { live.surface.currentAppearance == translucent }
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

    @Test fun cardOpacitySavesFromTheRemoteAndSurvivesReload() {
        val original = fixture(HomeAppearance(cardOpacityPercent = 70))
        assertEquals(LayoutStore.Result.SAVED, store.apply(store.active(), original))
        val live = openFreshHome().also { home = it }
        val profile = openProfileFromHome(live)
        try {
            seekProfileRowById(profile, R.id.profile_card_opacity)
            injectKey(KeyEvent.KEYCODE_DPAD_LEFT)
            waitOnUi("Card opacity saved and row stayed focused") {
                !profile.isBusy && profile.focusedRowLabel == "Card opacity" &&
                    profile.findViewById<View>(R.id.profile_card_opacity).contentDescription.toString().contains("60%")
            }
            injectKey(KeyEvent.KEYCODE_BACK)
            waitOnUi("Home uses the saved opacity with its theme backdrop") {
                live.surface.currentAppearance.cardOpacityPercent == 60 && live.surface.background is HomeBackdrop
            }
        } finally {
            finishSafely(profile)
        }
        val exported = LayoutProfile.encode(store.activeDocument())
        assertEquals(60, LayoutProfile.read(exported.inputStream()).toFleetDocument().base.appearance.cardOpacityPercent)
        assertEquals(70, store.state().undo?.appearance?.cardOpacityPercent)
        finishSafely(live)
        val reopened = openFreshHome().also { home = it }
        waitOnUi("Fresh Home uses the stored value") { reopened.surface.currentAppearance.cardOpacityPercent == 60 }
    }

    @Test fun cardOpacityHintFitsInTheFocusedTvSetting() {
        val source = HttpSource("https://wallpaper.example.test/contrast/profile.json")
        val spec = HomeWallpaper("assets/bright.png", 25)
        configure(source, enabled = false)
        cache.stage(cacheKey(source, spec), imageBytes("bright"))
        accept(source, fixture(HomeAppearance(wallpaper = spec, cardOpacityPercent = 60)))
        val live = openFreshHome().also { home = it }
        waitOnUi("Bright wallpaper is visible on Home") { wallpaperPixel(live) == BRIGHT }
        val profile = openProfileFromHome(live)
        try {
            seekProfileRowById(profile, R.id.profile_card_opacity)
            val hint = context.getString(R.string.profile_card_opacity_contrast_hint)
            lateinit var hintBounds: Rect
            var hintColor = Color.TRANSPARENT
            waitOnUi("The whole contrast hint fits inside the focused card") {
                val row = profile.findViewById<View>(R.id.profile_card_opacity)
                val note = findVisibleViewByLabel(row, hint) as? TextView ?: return@waitOnUi false
                val visible = Rect()
                if (!row.hasFocus() || !note.getGlobalVisibleRect(visible) || visible.height() != note.height ||
                    note.lineCount !in 1..2 || note.layout.getLineEnd(note.lineCount - 1) != hint.length ||
                    note.layout.getEllipsisCount(note.lineCount - 1) != 0
                ) return@waitOnUi false
                hintBounds = screenBounds(note)
                hintColor = note.currentTextColor
                true
            }
            val evidence = File(context.filesDir, "theme-evidence").apply { mkdirs() }
            waitOffUi("The emulator rendered the contrast hint") {
                val shot = screenshot() ?: return@waitOffUi false
                try {
                    if (!hasInk(shot, hintBounds, hintColor)) return@waitOffUi false
                    save(shot, File(evidence, "card-opacity-hint-tv.png"))
                    true
                } finally {
                    shot.recycle()
                }
            }
            injectKey(KeyEvent.KEYCODE_DPAD_LEFT)
            waitOnUi("The hint does not interfere with saving the new value") {
                val row = profile.findViewById<View>(R.id.profile_card_opacity)
                !profile.isBusy && row.hasFocus() && row.contentDescription.toString().contains("50%")
            }
        } finally {
            finishSafely(profile)
        }
    }

    @Test fun measuresCardContrastWithoutFadingInkOrArtwork() {
        val width = context.resources.displayMetrics.widthPixels
        val height = context.resources.displayMetrics.heightPixels
        val rendered = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val withoutInk = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val measurements = mutableListOf("image,theme,mode,dim,opacity,app,rail,panel,panel_secondary,focused_app,focus_edge")
        val evidence = File(context.filesDir, "theme-evidence").apply { mkdirs() }
        val panel = HookPanel("agenda", "Office agenda", PanelTemplate.AGENDA, "http://192.0.2.1/agenda.json", 60)
        val artwork = Color.MAGENTA
        val apps = listOf("Cinema", "Music").map { Target("fixture/$it", it, Intent(), banner = ColorDrawable(artwork)) }
        val labels = listOf("Music", "Device settings", panel.title, "Confirmed", "Cinema")
        try {
            for (scene in listOf("bright", "dark", "busy")) {
                val image = checkNotNull(WallpaperDecoder.decode(imageBytes(scene)))
                val dimming = if (scene == "busy") listOf(55) else listOf(0, 25, 55, 70)
                try {
                    for (dim in dimming) for (mode in HomeColorMode.entries) for (theme in HomeTheme.entries) {
                        val palette = HomePalette.of(theme, mode)
                        val wallpaper = HomeWallpaper("assets/$scene.png", dim)
                        val opacities = when (dim) {
                            55 -> listOf(100, 60, 50, 40, 30, 20, 5, 0)
                            70 -> listOf(100, 80, 60, 40, 20, 0)
                            else -> listOf(100, 90, 80, 70, 60, 50, 40, 20, 5, 0)
                        }
                        for (percent in opacities) {
                            val name = "card-opacity-$scene-${theme.value}-${mode.value}-$percent"
                            lateinit var ratios: List<Double>
                            instrumentation.runOnMainSync {
                                val surface = HomeView(context)
                                val appearance = HomeAppearance(
                                    theme, mode, railPosition = RailPosition.RIGHT,
                                    wallpaper = wallpaper, cardOpacityPercent = percent,
                                    tiles = TileAppearance(shadow = TileShadow.DEEP),
                                )
                                surface.setWallpaper(image)
                                surface.show(apps, appearance, page = 0, selected = 0, isMoving = false, message = "", panels = listOf(panel))
                                surface.updatePanel(panel, PanelContent(listOf(PanelItem.Agenda("12:00", "Design review", "Confirmed")), 0, false))
                                surface.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                                surface.layout(0, 0, width, height)
                                ratios = measureCardSurface(surface, labels, palette, percent, artwork, rendered, withoutInk)
                            }
                            assertTrue("$name with dim $dim focus edge ${ratios.last()}", ratios.last() >= 3.0)
                            if (!wallpaper.suggestsHigherCardContrast(percent)) {
                                assertTrue("$name with dim $dim card text $ratios", ratios.dropLast(1).all { it >= 4.5 })
                            }
                            if (scene == "busy" && (percent == 60 || theme == HomeTheme.HEARTH && mode == HomeColorMode.DARK && percent == 5)) {
                                save(rendered, File(evidence, "$name.png"))
                            }
                            measurements += listOf(scene, theme.value, mode.value, dim.toString(), percent.toString()).plus(
                                ratios.map { String.format(Locale.US, "%.2f", it) },
                            ).joinToString(",")
                        }
                    }
                } finally {
                    image.bitmap.recycle()
                }
            }
            File(evidence, "card-opacity-contrast.csv").writeText(measurements.joinToString("\n", postfix = "\n"))
        } finally {
            rendered.recycle()
            withoutInk.recycle()
        }
    }

    private fun measureCardSurface(
        surface: HomeView,
        labels: List<String>,
        palette: HomePalette,
        percent: Int,
        artwork: Int,
        rendered: Bitmap,
        withoutInk: Bitmap,
    ): List<Double> {
        val focused = checkNotNull(findVisibleViewByLabel(surface, "Cinema"))
        val restApp = checkNotNull(findVisibleViewByLabel(surface, "Music"))
        val rail = checkNotNull(findVisibleViewByLabel(surface, "Device settings"))
        val panel = checkNotNull(findVisibleViewByLabel(surface, "Office agenda")).parent as View
        val focusBounds = boundsIn(surface, focused)
        surface.draw(Canvas(rendered))
        assertEquals(artwork, rendered.getPixel(focusBounds.centerX(), focusBounds.top + focusBounds.height() / 3))
        val expectedAlpha = (percent * 255 + 50) / 100
        for (card in listOf(restApp, rail, panel)) {
            assertEquals(expectedAlpha, Color.alpha((card.background as GradientDrawable).color!!.defaultColor))
        }
        if (percent < 100) {
            assertEquals(0f, focused.elevation)
            assertEquals(0f, restApp.elevation)
            val layers = focused.background as LayerDrawable
            assertEquals(Color.TRANSPARENT, (layers.getDrawable(0) as GradientDrawable).color!!.defaultColor)
            assertEquals(expectedAlpha, Color.alpha((layers.getDrawable(1) as GradientDrawable).color!!.defaultColor))
        }
        val focusPixels = (0 until 12).map { rendered.getPixel(focusBounds.centerX(), focusBounds.top + it) }
        assertTrue("Rendered focus edge and ring", palette.background in focusPixels && palette.ring in focusPixels)

        val views = textViews(surface).filter { it.text.toString() in labels }.associateBy { it.text.toString() }
        val colors = views.mapValues { (_, view) -> view.currentTextColor }
        views.values.forEach { it.setTextColor(Color.TRANSPARENT) }
        surface.draw(Canvas(withoutInk))
        return labels.map { label ->
            val view = views.getValue(label)
            val color = colors.getValue(label)
            assertEquals(255, Color.alpha(color))
            val bounds = boundsIn(surface, view)
            val ink = IntArray(bounds.width() * bounds.height())
            val backdrop = IntArray(ink.size)
            rendered.getPixels(ink, 0, bounds.width(), bounds.left, bounds.top, bounds.width(), bounds.height())
            withoutInk.getPixels(backdrop, 0, bounds.width(), bounds.left, bounds.top, bounds.width(), bounds.height())
            var minimum = Double.POSITIVE_INFINITY
            for (index in ink.indices) {
                if (ink[index] == color) minimum = minOf(minimum, contrast(color, backdrop[index]))
            }
            assertTrue("Opaque text pixels for $label", minimum.isFinite())
            minimum
        }.plus(contrast(palette.ring, palette.background))
    }

    private fun boundsIn(surface: HomeView, view: View) = Rect(0, 0, view.width, view.height).also {
        surface.offsetDescendantRectToMyCoords(view, it)
    }

    private fun textViews(view: View): Sequence<TextView> = when (view) {
        is TextView -> sequenceOf(view)
        is ViewGroup -> (0 until view.childCount).asSequence().flatMap { textViews(view.getChildAt(it)) }
        else -> emptySequence()
    }

    @Test fun aNewlyConfiguredSourceCannotServeTheOldLayoutOrAnImportedFile() {
        val old = HttpSource("https://wallpaper.example.test/old/profile.json")
        val spec = HomeWallpaper("assets/provenance.png")
        val profile = fixture(HomeAppearance(wallpaper = spec))
        configure(old, enabled = false)
        accept(old, profile)
        cache.stage(cacheKey(old, spec), imageBytes("bright"))
        val live = openFreshHome().also { home = it }
        waitOnUi("Accepted source wallpaper") { wallpaperPixel(live) == BRIGHT }
        val decodes = AtomicInteger()
        instrumentation.runOnMainSync {
            live.decodeWallpaper = { bytes ->
                decodes.incrementAndGet()
                WallpaperDecoder.decode(bytes)
            }
        }
        val next = HttpSource("https://wallpaper.example.test/new/profile.json")
        cache.stage(cacheKey(next, spec), imageBytes("dark"))
        val beforeSwitch = live.completedRefreshCount
        configure(next, enabled = false)
        waitOnUi("An offline source change cannot reuse this layout's relative path") {
            live.completedRefreshCount > beforeSwitch && live.surface.background is HomeBackdrop
        }
        live.homeWorkerBarrier().get(15, TimeUnit.SECONDS)
        assertEquals("An unauthorized cached image was decoded", 0, decodes.get())
        assertEquals(LayoutStore.Result.SAVED, store.applyDocument(store.active(), FleetDocument(base = profile)))
        val before = live.completedRefreshCount
        instrumentation.runOnMainSync { live.refresh() }
        waitOnUi("An imported file preserves the wallpaper path without authorizing a remote origin") {
            live.completedRefreshCount > before && live.surface.background is HomeBackdrop
        }
        live.homeWorkerBarrier().get(15, TimeUnit.SECONDS)
        assertEquals("A local import authorized a decode from the remote source", 0, decodes.get())
        accept(next, profile)
        instrumentation.runOnMainSync { live.refresh() }
        waitOnUi("The approved replacement can use only its own cache entry") { wallpaperPixel(live) == DARK }
        assertEquals(1, decodes.get())
    }

    @Test fun aDecodeCompletingAfterRefreshInvalidationCannotBindTheOldImage() {
        val source = HttpSource("https://wallpaper.example.test/race/profile.json")
        val spec = HomeWallpaper("assets/race.png")
        configure(source, enabled = false)
        val live = openFreshHome().also { home = it }
        accept(source, fixture(HomeAppearance(wallpaper = spec)))
        cache.stage(cacheKey(source, spec), imageBytes("bright"))
        val decoding = CountDownLatch(1)
        val releaseDecode = CountDownLatch(1)
        val refreshing = CountDownLatch(1)
        val releaseRefresh = CountDownLatch(1)
        try {
            instrumentation.runOnMainSync {
                live.decodeWallpaper = { bytes ->
                    decoding.countDown()
                    check(releaseDecode.await(15, TimeUnit.SECONDS))
                    WallpaperDecoder.decode(bytes)
                }
                live.refresh()
            }
            assertTrue(decoding.await(15, TimeUnit.SECONDS))
            assertEquals(LayoutStore.Result.SAVED, store.applyDocument(store.active(), FleetDocument()))
            instrumentation.runOnMainSync {
                val probe = live.homeSnapshotProvider
                live.homeSnapshotProvider = {
                    refreshing.countDown()
                    check(releaseRefresh.await(15, TimeUnit.SECONDS))
                    probe()
                }
                live.refresh()
            }
            releaseDecode.countDown()
            assertTrue(refreshing.await(15, TimeUnit.SECONDS))
            instrumentation.runOnMainSync {
                assertTrue("The stale bitmap bound before the new refresh completed", live.surface.background is HomeBackdrop)
            }
        } finally {
            releaseDecode.countDown()
            releaseRefresh.countDown()
        }
    }

    @Test fun drawUsesCenterCropAndCompositesAtZeroDefaultAndFullDimming() {
        val source = HttpSource("https://wallpaper.example.test/crop/profile.json")
        val spec = HomeWallpaper("assets/crop.png")
        configure(source, enabled = false)
        val green = 0xff138c53.toInt()
        val portrait = encodedImage(960, 1080, Bitmap.CompressFormat.PNG) { canvas ->
            canvas.drawColor(Color.BLUE)
            canvas.drawRect(0f, 250f, 960f, 830f, Paint().apply { color = green })
            canvas.drawRect(0f, 0f, 960f, 250f, Paint().apply { color = Color.RED })
        }
        cache.stage(cacheKey(source, spec), portrait)
        for (dim in listOf(0, 55, 100)) {
            val style = HomeAppearance(wallpaper = spec.copy(dimPercent = dim))
            accept(source, fixture(style))
            val live = home ?: openFreshHome().also { home = it }
            instrumentation.runOnMainSync { live.refresh() }
            waitOnUi("Composited wallpaper at $dim%") {
                (live.surface.background as? WallpaperBackdrop)?.dimPercent == dim
            }
            val base = HomePalette.of(style).background
            val alpha = (255 * dim + 50) / 100
            fun blend(source: Int, backdrop: Int) = (source * (255 - alpha) + backdrop * alpha + 127) / 255
            waitOffUi("Exposed pixel must show the center band and the selected dimming") {
                val shot = screenshot() ?: return@waitOffUi false
                try {
                    val pixel = shot.getPixel(shot.width * 9 / 10, shot.height * 9 / 10)
                    abs(Color.red(pixel) - blend(Color.red(green), Color.red(base))) <= 2 &&
                        abs(Color.green(pixel) - blend(Color.green(green), Color.green(base))) <= 2 &&
                        abs(Color.blue(pixel) - blend(Color.blue(green), Color.blue(base))) <= 2
                } finally {
                    shot.recycle()
                }
            }
        }
    }

    @Test fun sharedHeaderFollowsLayoutDirectionAndHandlesLargeAndMissingLines() {
        val source = HttpSource("https://wallpaper.example.test/header/profile.json")
        val spec = HomeWallpaper("assets/header.png")
        configure(source, enabled = false)
        cache.stage(cacheKey(source, spec), imageBytes("bright"))
        val style = HomeAppearance(wallpaper = spec)
        val base = fixture(style)
        accept(source, base)
        val live = openFreshHome().also { home = it }
        waitOnUi("Header with wallpaper") { live.surface.background is WallpaperBackdrop }
        lateinit var title: TextView
        lateinit var subtitle: TextView
        lateinit var panel: View
        instrumentation.runOnMainSync {
            title = checkNotNull(findVisibleViewByLabel(live.surface, TITLE) as? TextView)
            subtitle = checkNotNull(findVisibleViewByLabel(live.surface, HINT) as? TextView)
            panel = title.parent as View
            assertSame(panel, subtitle.parent)
            title.textSize = 46f
        }
        val applicationInfo = live.applicationInfo
        val originalFlags = applicationInfo.flags
        try {
            instrumentation.runOnMainSync {
                applicationInfo.flags = originalFlags or ApplicationInfo.FLAG_SUPPORTS_RTL
            }
            for (direction in listOf(View.LAYOUT_DIRECTION_LTR, View.LAYOUT_DIRECTION_RTL)) {
                for (gravity in listOf(Gravity.START, Gravity.CENTER_HORIZONTAL, Gravity.END)) {
                    instrumentation.runOnMainSync {
                        live.surface.layoutDirection = direction
                        val params = panel.layoutParams as LinearLayout.LayoutParams
                        params.gravity = gravity
                        panel.layoutParams = params
                    }
                    waitOnUi("Header panel follows alignment and fits both lines") {
                        val start = live.surface.paddingLeft
                        val end = live.surface.width - live.surface.paddingRight
                        val aligned = when (Gravity.getAbsoluteGravity(gravity, direction) and Gravity.HORIZONTAL_GRAVITY_MASK) {
                            Gravity.LEFT -> panel.left == start
                            Gravity.RIGHT -> panel.right == end
                            else -> abs(panel.left + panel.right - start - end) <= 1
                        }
                        panel.layoutDirection == direction && aligned && panel.paddingTop > 0 &&
                            panel.paddingTop == panel.paddingBottom && panel.paddingTop == panel.paddingLeft &&
                            panel.paddingLeft == panel.paddingRight && panel.width < end - start &&
                            title.width == subtitle.width && title.bottom <= subtitle.top
                    }
                }
            }
        } finally {
            instrumentation.runOnMainSync {
                applicationInfo.flags = originalFlags
                live.surface.layoutDirection = View.LAYOUT_DIRECTION_LTR
                val params = panel.layoutParams as LinearLayout.LayoutParams
                params.gravity = Gravity.START
                panel.layoutParams = params
            }
        }
        for ((showTitle, showSubtitle) in listOf(false to true, true to false, false to false)) {
            accept(source, base.copy(header = base.header.copy(showTitle = showTitle, showSubtitle = showSubtitle)))
            instrumentation.runOnMainSync { live.refresh() }
            waitOnUi("Missing header lines collapse within the shared panel") {
                (title.visibility == View.VISIBLE) == showTitle &&
                    (subtitle.visibility == View.VISIBLE) == showSubtitle &&
                    (panel.visibility == View.VISIBLE) == (showTitle || showSubtitle) &&
                    (panel.visibility == View.GONE ||
                        panel.height == panel.paddingTop + panel.paddingBottom +
                        (if (showTitle) title.height else 0) + (if (showSubtitle) subtitle.height else 0))
            }
        }
    }

    @Test fun completeOrientedJpegSurvivesTruncatedReplacementAndLegacySizingStaysBounded() {
        val original = encodedImage(3000, 2000, Bitmap.CompressFormat.JPEG) { canvas ->
            canvas.drawColor(Color.RED)
            canvas.drawRect(0f, 1000f, 3000f, 2000f, Paint().apply { color = Color.BLUE })
        }
        // APP1 EXIF with one big-endian TIFF entry: IFD0 Orientation = rotate 90 clockwise.
        val app1 = byteArrayOf(
            -1, -31, 0, 34, 69, 120, 105, 102, 0, 0, 77, 77, 0, 42, 0, 0, 0, 8,
            0, 1, 1, 18, 0, 3, 0, 0, 0, 1, 0, 6, 0, 0, 0, 0, 0, 0,
        )
        val rotated = original.copyOfRange(0, 2) + app1 + original.copyOfRange(2, original.size)
        val directory = File(context.cacheDir, "wallpaper-decode-${System.nanoTime()}")
        val testCache = WallpaperCache(directory)
        val key = "orientation"
        try {
            assertTrue(testCache.stage(key, rotated))
            fun decoded() = checkNotNull(testCache.load(checkNotNull(testCache.image(key)), decode = WallpaperDecoder::decode))
            assertUpright(decoded())
            testCache.stage(key, rotated.copyOf(rotated.size * 3 / 4))
            assertUpright(decoded())
            assertTrue("Verified bytes must survive a truncated response", testCache.image(key) != null)
            val reopened = WallpaperCache(directory)
            assertUpright(checkNotNull(reopened.load(checkNotNull(reopened.image(key)), decode = WallpaperDecoder::decode)))
        } finally {
            directory.deleteRecursively()
        }
        @Suppress("DEPRECATION")
        val odd = encodedImage(1931, 151, Bitmap.CompressFormat.WEBP) { it.drawColor(Color.GREEN) }
        val decoded = checkNotNull(WallpaperDecoder.decode(odd)).bitmap
        try {
            if (Build.VERSION.SDK_INT >= 28) {
                assertEquals(1920 to 150, decoded.width to decoded.height)
            } else {
                assertTrue(decoded.width in 965..966 && decoded.height in 75..76)
            }
        } finally {
            decoded.recycle()
        }
    }

    private fun assertUpright(image: WallpaperBitmap) {
        val target = Bitmap.createBitmap(40, 60, Bitmap.Config.ARGB_8888)
        try {
            val expected = if (Build.VERSION.SDK_INT >= 28) 1080 to 720 else 750 to 500
            assertEquals(expected, image.bitmap.width to image.bitmap.height)
            WallpaperBackdrop(image, Color.BLACK, 0).apply { setBounds(0, 0, 40, 60) }.draw(Canvas(target))
            assertTrue(Color.blue(target.getPixel(5, 5)) > 220)
            assertTrue(Color.red(target.getPixel(35, 5)) > 220)
        } finally {
            target.recycle()
            image.bitmap.recycle()
        }
    }

    private fun encodedImage(width: Int, height: Int, format: Bitmap.CompressFormat, paint: (Canvas) -> Unit): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        return try {
            paint(Canvas(bitmap))
            ByteArrayOutputStream().also { assertTrue(bitmap.compress(format, 90, it)) }.toByteArray()
        } finally {
            bitmap.recycle()
        }
    }

    private fun accept(source: HttpSource, profile: HomeProfile) {
        val doc = FleetDocument(base = profile)
        assertEquals(LayoutStore.Result.SAVED, store.applyRemote(
            store.state().activeSlot, doc, ProfilePatch.EMPTY,
            AppliedRemote(GitBlob.sha1(LayoutProfile.encode(doc)), System.currentTimeMillis(), source.identity()),
            wallpaperSourceKey = WallpaperCache.sourceKey(source),
        ))
    }

    private fun cacheKey(source: HttpSource, spec: HomeWallpaper) =
        WallpaperCache.key(WallpaperCache.sourceKey(source), spec.source)

    private fun configure(source: HttpSource, enabled: Boolean, mode: ProfileSyncMode = ProfileSyncMode.AUTO) {
        assertEquals(true, coordinator.changeConfiguration {
            ProfileSyncConfigStore(context).save(ProfileSyncConfig(enabled = enabled, source = source, mode = mode, intervalMinutes = 0))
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
        lateinit var panel: Rect
        instrumentation.runOnMainSync {
            val titleView = checkNotNull(findVisibleViewByLabel(home.surface, TITLE) as? TextView)
            val hintView = checkNotNull(findVisibleViewByLabel(home.surface, HINT) as? TextView)
            assertSame(titleView.parent, hintView.parent)
            val header = titleView.parent as View
            assertEquals(
                (style.effectiveCorners.outerDp * header.resources.displayMetrics.density + .5f).toInt().toFloat(),
                (header.background as GradientDrawable).cornerRadius,
            )
            title = screenBounds(titleView)
            hint = screenBounds(hintView)
            panel = screenBounds(header)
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
                val titleBack = shot.getPixel(panel.left + (title.left - panel.left) / 2, title.centerY())
                val hintBack = shot.getPixel(panel.left + (hint.left - panel.left) / 2, hint.centerY())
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
