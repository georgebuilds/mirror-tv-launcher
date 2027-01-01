package com.georgebuilds.tvhome.pilot

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.ID_A
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.ID_B
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.applyFromReviewDialog
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.chooseProfileRow
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.collectVisibleTexts
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.context
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.dialogTexts
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.finishSafely
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.focusDialogButton
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.focusedDialogButtonText
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.injectKey
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.instrumentation
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.openFreshHome
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.openProfileFromHome
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.orderInHome
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.resetAppState
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.seekProfileRow
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.seekProfileRowById
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.surface
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.waitOnUi
import com.georgebuilds.tvhome.core.FleetDocument
import com.georgebuilds.tvhome.core.HomeTheme
import com.georgebuilds.tvhome.core.ProfileMeta
import com.georgebuilds.tvhome.core.ProfilePatch
import com.georgebuilds.tvhome.core.profilesync.GitBlob
import com.georgebuilds.tvhome.core.profilesync.HttpSource
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStreamReader
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Full end-to-end instrumentation coverage migrated from scripts/test-tv-sync.py:
 * pull-based Profile Sync across two TV identities (tvName="office" matching fleet overlay, and
 * tvName unset falling back to base profile), Home "Update waiting" rail hint, Review update dialog,
 * Sync now auto-apply, couch edit creating unsynced override + "Unsynced changes on this TV" row,
 * conflicting remote 3-choice resolution ("Use the repo version"), clean Disconnect + cleared Sync
 * source row, and Reset to default layout.
 */
class SyncJourneyInstrumentedTest {
    private var home: HomeScreen? = null
    private var profile: ProfileScreen? = null
    private var server: LoopbackSyncFeedServer? = null

    internal class LoopbackSyncFeedServer(private val concurrent: Boolean = false) : AutoCloseable {
        private val socket = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        private val running = AtomicBoolean(true)
        val body = AtomicReference("{}")
        val etag = AtomicReference<String?>(null)
        val requests = CopyOnWriteArrayList<Pair<String, String?>>()
        val assets = ConcurrentHashMap<String, ByteArray>()
        val holdResponse = AtomicReference<CountDownLatch?>()
        val firstResponseDone = CountDownLatch(1)
        class AssetGate {
            val started = CountDownLatch(1)
            val release = CountDownLatch(1)
        }
        val holdNextAsset = AtomicReference<AssetGate?>()
        private val responses by lazy { Executors.newFixedThreadPool(2) }

        val url: String get() = "http://127.0.0.1:${socket.localPort}/fleet.json"

        private val thread = Thread {
            while (running.get()) {
                val client = try {
                    socket.accept()
                } catch (_: Exception) {
                    break
                }
                if (concurrent) responses.execute { serve(client) } else serve(client)
            }
        }.apply {
            isDaemon = true
            start()
        }

        private fun serve(client: Socket) {
            try {
                client.use { conn ->
                    conn.soTimeout = 5_000
                    val reader = BufferedReader(InputStreamReader(conn.getInputStream(), Charsets.ISO_8859_1))
                    val requestLine = reader.readLine() ?: return@use
                    val path = requestLine.split(' ').getOrNull(1).orEmpty()
                    var ifNoneMatch: String? = null
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                        if (line.startsWith("If-None-Match:", ignoreCase = true)) {
                            ifNoneMatch = line.substringAfter(':').trim()
                        }
                    }
                    requests += path to ifNoneMatch
                    holdResponse.get()?.await(20, TimeUnit.SECONDS)
                    val currentEtag = etag.get()
                    val out = conn.getOutputStream()
                    if (path.startsWith("/assets/")) {
                        val image = assets[path]
                        holdNextAsset.getAndSet(null)?.let { gate ->
                            gate.started.countDown()
                            gate.release.await(15, TimeUnit.SECONDS)
                        }
                        val status = if (image != null) "200 OK" else "404 Not Found"
                        out.write("HTTP/1.1 $status\r\nContent-Length: ${image?.size ?: 0}\r\nConnection: close\r\n\r\n".toByteArray())
                        image?.let(out::write)
                    } else if (currentEtag != null && ifNoneMatch == currentEtag) {
                        val head = "HTTP/1.1 304 Not Modified\r\nETag: $currentEtag\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                        out.write(head.toByteArray(Charsets.ISO_8859_1))
                    } else {
                        val bytes = body.get().toByteArray(Charsets.UTF_8)
                        val headers = buildString {
                            append("HTTP/1.1 200 OK\r\n")
                            append("Content-Type: application/json\r\n")
                            if (currentEtag != null) append("ETag: $currentEtag\r\n")
                            append("Content-Length: ${bytes.size}\r\n")
                            append("Connection: close\r\n\r\n")
                        }
                        out.write(headers.toByteArray(Charsets.ISO_8859_1))
                        out.write(bytes)
                    }
                    out.flush()
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (_: IOException) {
                // The preview can cancel the connection while the fixture is withholding the response.
            } finally {
                firstResponseDone.countDown()
            }
        }

        override fun close() {
            running.set(false)
            holdResponse.get()?.countDown()
            runCatching { socket.close() }
            thread.join(2_000)
            if (concurrent) responses.shutdownNow()
        }
    }

    @Before fun setUp() {
        resetAppState()
        server = LoopbackSyncFeedServer()
    }

    @After fun tearDown() {
        finishSafely(profile)
        profile = null
        finishSafely(home)
        home = null
        server?.close()
        server = null
        resetAppState()
    }

    private fun writeSyncSeed(url: String, tvName: String?) {
        val payload = JSONObject()
            .put("enabled", true)
            .put("mode", "auto")
            .put("intervalMinutes", 15)
            .put("clearLedger", true)
            .put("tvName", tvName ?: JSONObject.NULL)
            .put("source", JSONObject().put("kind", "http").put("url", url))
            .put("pullNow", true)
        val tmp = File(context.filesDir, "debug-sync-seed.tmp")
        val target = File(context.filesDir, ProfileSyncCoordinator.DEBUG_SEED_FILE)
        tmp.writeText(payload.toString(), Charsets.UTF_8)
        assertTrue("Failed to move debug-sync-seed.json", tmp.renameTo(target))
    }

    private fun fleetDoc(revision: String, officeOrder: List<String>, officeTheme: String = "hearth"): String =
        JSONObject()
            .put("version", 1)
            .put("meta", JSONObject().put("name", "household").put("revision", revision))
            .put(
                "home",
                JSONObject()
                    .put("order", JSONArray().put(ID_A).put(ID_B))
                    .put("hidden", JSONArray()),
            )
            .put(
                "appearance",
                JSONObject()
                    .put("theme", "lumen")
                    .put("colorMode", "dark")
                    .put("layout", "grid")
                    .put("railPosition", "left"),
            )
            .put("panels", JSONArray())
            .put(
                "devices",
                JSONArray().put(
                    JSONObject()
                        .put("id", "office")
                        .put("match", JSONObject().put("tvName", "office"))
                        .put(
                            "set",
                            JSONObject()
                                .put("home", JSONObject().put("order", JSONArray(officeOrder)))
                                .put(
                                    "appearance",
                                    JSONObject()
                                        .put("theme", officeTheme)
                                        .put("layout", "list"),
                                ),
                        ),
                ),
            )
            .toString(2)

    private fun pressSyncNow(currentProfile: ProfileScreen, feed: LoopbackSyncFeedServer) {
        seekProfileRowById(currentProfile, R.id.profile_sync_now)
        val before = feed.requests.size
        // Sync now enforces a 10s manual pull floor; retry if pressed inside that window.
        for (attempt in 0 until 3) {
            injectKey(KeyEvent.KEYCODE_DPAD_CENTER)
            val deadline = SystemClock.elapsedRealtime() + 12_000L
            while (SystemClock.elapsedRealtime() < deadline) {
                if (feed.requests.size > before) return
                SystemClock.sleep(200L)
            }
        }
        fail("Sync now did not reach loopback feed; requests=${feed.requests}")
    }

    private fun sendConnect(screen: ProfileScreen, url: String) {
        instrumentation.runOnMainSync {
            screen.handleLanProfileSyncReceived(
                PendingProfileSyncSave(
                    enabled = true,
                    mode = ProfileSyncMode.REVIEW,
                    intervalMinutes = 0,
                    source = HttpSource(url),
                    credentialAction = LanCredentialAction.CLEAR,
                    secret = null,
                    hasTvName = true,
                    tvName = "office",
                ),
            )
        }
    }

    private fun waitForConnectReview(screen: ProfileScreen, revision: String): AlertDialog {
        lateinit var review: AlertDialog
        waitOnUi("Connect review did not open for revision $revision with Cancel focused") {
            val dialog = screen.activeReviewDialog ?: return@waitOnUi false
            if (dialog.window?.decorView?.hasWindowFocus() != true ||
                focusedDialogButtonText(dialog) != "Cancel" ||
                dialogTexts(dialog).none { revision in it }
            ) return@waitOnUi false
            review = dialog
            true
        }
        return review
    }

    @Test fun syncConnectCancelKeepsSettingsAndApplyPersistsThePreviewedProfileAndUndo() {
        val feed = checkNotNull(server)
        feed.body.set(fleetDoc("connect-preview", listOf(ID_B, ID_A)))
        val openingHome = openFreshHome().also { home = it }
        val screen = openProfileFromHome(openingHome).also { profile = it }
        seekProfileRowById(screen, R.id.profile_sync_source)
        val store = LayoutStore(context)
        val configStore = ProfileSyncConfigStore(context)
        val before = store.state()
        val beforeConfig = configStore.load()

        sendConnect(screen, feed.url)
        waitForConnectReview(screen, "connect-preview")
        assertEquals(before, store.state())
        assertEquals(beforeConfig, configStore.load())
        injectKey(KeyEvent.KEYCODE_DPAD_CENTER)
        waitOnUi("Cancel did not return to Sync source with window focus") {
            screen.activeReviewDialog == null && screen.hasWindowFocus() &&
                screen.window.currentFocus?.id == R.id.profile_sync_source
        }
        assertEquals(before, store.state())
        assertEquals(beforeConfig, configStore.load())
        assertEquals(null, store.appliedRemote())

        sendConnect(screen, feed.url)
        waitForConnectReview(screen, "connect-preview")
        applyFromReviewDialog(screen, openingHome)
        profile = null
        assertEquals(HttpSource(feed.url), configStore.load().source)
        val applied = store.state()
        assertEquals("office", applied.identity.tvName)
        assertEquals("connect-preview", applied.activeSlot.document.meta?.revision)
        assertEquals(before.active, applied.undo)
        assertEquals(HttpSource(feed.url).identity(), store.appliedRemote()?.sourceIdentity)
        waitOnUi("Home did not show the reviewed office overlay") { orderInHome(openingHome, ID_B, ID_A) }
    }

    @Test fun reconnectingAndAcceptingIdenticalBytesRestoresTheCachedWallpaper() {
        val feed = checkNotNull(server)
        val revision = "wallpaper-reconnect"
        val document = JSONObject(fleetDoc(revision, listOf(ID_A, ID_B)))
        document.getJSONObject("appearance").put("wallpaper", JSONObject().put("source", "assets/reconnect.png"))
        feed.body.set(document.toString())
        feed.etag.set("\"reconnect\"")
        val image = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        try {
            image.eraseColor(Color.BLUE)
            val bytes = ByteArrayOutputStream()
            assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, bytes))
            feed.assets["/assets/reconnect.png"] = bytes.toByteArray()
        } finally {
            image.recycle()
        }
        val live = openFreshHome().also { home = it }
        val coordinator = ProfileSyncCoordinator.get(context)
        val store = LayoutStore(context)
        fun connect() {
            val screen = openProfileFromHome(live).also { profile = it }
            seekProfileRowById(screen, R.id.profile_sync_source)
            sendConnect(screen, feed.url)
            waitForConnectReview(screen, revision)
            applyFromReviewDialog(screen, live)
            profile = null
        }
        connect()
        waitOnUi("The accepted profile displays its fetched wallpaper") { live.surface.background is WallpaperBackdrop }
        val fingerprint = store.appliedRemote()?.fingerprint
        assertEquals(GitBlob.sha1(feed.body.get().toByteArray()), fingerprint)
        assertTrue(coordinator.disconnect(keepOverrides = true))
        waitOnUi("Disconnect clears wallpaper provenance and shows the theme") {
            live.surface.background is HomeBackdrop && store.state().activeSlot.wallpaperSourceKey == null
        }
        feed.assets.clear()
        val requestsBefore = feed.requests.size
        connect()
        waitOnUi("Accepting the unchanged file reauthorizes the cached image") { live.surface.background is WallpaperBackdrop }
        assertEquals(fingerprint, store.appliedRemote()?.fingerprint)
        assertEquals(WallpaperCache.sourceKey(HttpSource(feed.url)), store.state().activeSlot.wallpaperSourceKey)
        assertTrue(feed.requests.drop(requestsBefore).any { it.first == "/fleet.json" && it.second == null })
    }

    @Test fun slowConnectLeavesLocalEditsAvailableAndCannotReplaceALaterReview() {
        val slowFeed = checkNotNull(server)
        slowFeed.body.set(fleetDoc("superseded-preview", listOf(ID_A, ID_B)))
        val release = CountDownLatch(1)
        slowFeed.holdResponse.set(release)
        val openingHome = openFreshHome().also { home = it }
        val screen = openProfileFromHome(openingHome).also { profile = it }
        val store = LayoutStore(context)
        val configStore = ProfileSyncConfigStore(context)
        val before = store.state()
        val beforeConfig = configStore.load()

        sendConnect(screen, slowFeed.url)
        waitOnUi("Slow loopback request did not start") { slowFeed.requests.isNotEmpty() }
        seekProfileRow(screen, "Theme")
        injectKey(KeyEvent.KEYCODE_DPAD_RIGHT)
        waitOnUi("A slow Connect blocked the local theme edit") {
            !screen.isBusy && screen.activeReviewDialog == null && screen.statusText.startsWith("Theme set to ")
        }
        assertEquals(1L, release.count)
        val edited = store.state()
        assertNotEquals(before.active.appearance.theme, edited.active.appearance.theme)
        assertEquals(before.active, edited.undo)

        LoopbackSyncFeedServer().use { replacement ->
            replacement.body.set(fleetDoc("replacement-preview", listOf(ID_B, ID_A)))
            sendConnect(screen, replacement.url)
            val review = waitForConnectReview(screen, "replacement-preview")
            // This dialog must appear while the old server is still withholding its response.
            assertEquals(1L, release.count)
            release.countDown()
            assertTrue("Superseded fixture did not finish responding", slowFeed.firstResponseDone.await(5, TimeUnit.SECONDS))
            instrumentation.runOnMainSync { review.dismiss() }
            waitOnUi("Dismissing the replacement did not settle back in Profile") {
                screen.activeReviewDialog == null && screen.hasWindowFocus() &&
                    screen.statusText == context.getString(R.string.profile_sync_connect_cancelled)
            }
            assertFalse(replacement.requests.isEmpty())
        }
        assertEquals(beforeConfig, configStore.load())
        assertEquals(edited, store.state())
        assertEquals(null, store.appliedRemote())
    }

    @Test fun aConnectionChangeDismissesReviewAndAnOldApplyCannotCommit() {
        val feed = checkNotNull(server)
        feed.body.set(fleetDoc("stale-preview", listOf(ID_B, ID_A)))
        val openingHome = openFreshHome().also { home = it }
        val screen = openProfileFromHome(openingHome).also { profile = it }
        val store = LayoutStore(context)
        val before = store.state()
        val configStore = ProfileSyncConfigStore(context)
        val changedConfig = ProfileSyncConfig(enabled = false, source = HttpSource(feed.url + "?changed=1"))

        sendConnect(screen, feed.url)
        val review = waitForConnectReview(screen, "stale-preview")
        assertEquals(true, ProfileSyncCoordinator.get(context).changeConfiguration { configStore.save(changedConfig) })
        waitOnUi("A stale Connect review still owned input focus") {
            screen.activeReviewDialog == null && screen.hasWindowFocus()
        }
        instrumentation.runOnMainSync { review.getButton(AlertDialog.BUTTON_POSITIVE).performClick() }
        instrumentation.waitForIdleSync()
        assertEquals(changedConfig, configStore.load())
        assertEquals(before, store.state())
        assertEquals(null, store.appliedRemote())
        waitOnUi("A stale Connect action reopened a review") {
            screen.activeReviewDialog == null && !screen.isBusy
        }
    }

    private class ApplyGate {
        val arrived = CountDownLatch(1)
        val release = CountDownLatch(1)

        fun hold() {
            arrived.countDown()
            check(release.await(60, TimeUnit.SECONDS)) { "Connect Apply gate did not release" }
        }
    }

    private fun pressConnectApply(review: AlertDialog, gate: ApplyGate) {
        focusDialogButton(review, "Apply")
        injectKey(KeyEvent.KEYCODE_DPAD_CENTER)
        assertTrue("Connect Apply did not reach its gate", gate.arrived.await(25, TimeUnit.SECONDS))
    }

    private fun pauseAndResumeProfile(screen: ProfileScreen) {
        val monitor = instrumentation.addMonitor(AllAppsScreen::class.java.name, null, false)
        try {
            instrumentation.runOnMainSync { screen.startActivity(Intent(screen, AllAppsScreen::class.java)) }
            val overlay = checkNotNull(monitor.waitForActivityWithTimeout(20_000L)) {
                "All apps did not open over Layout profile"
            }
            try {
                waitOnUi("Layout profile did not lose Activity window focus") {
                    overlay.hasWindowFocus() && !screen.hasWindowFocus()
                }
            } finally {
                finishSafely(overlay)
            }
        } finally {
            instrumentation.removeMonitor(monitor)
        }
        waitOnUi("The same Layout profile did not resume while Apply was held") {
            screen.isBusy && screen.hasWindowFocus() && !screen.isFinishing
        }
    }

    @Test fun connectRechecksTheStoredSlotEvenWhenAnInterveningPullLeavesHomeEqual() {
        val previous = checkNotNull(server)
        val screen = openProfileFromHome(openFreshHome().also { home = it }).also { profile = it }
        val store = LayoutStore(context)
        val coordinator = ProfileSyncCoordinator.get(context)
        val configStore = ProfileSyncConfigStore(context)
        val oldSource = HttpSource(previous.url)
        val oldConfig = ProfileSyncConfig(enabled = true, source = oldSource, intervalMinutes = 0)
        val start = store.state()
        val hearth = start.active.copy(
            order = context.readCatalog(start.active, artwork = false).all.map { it.key },
            appearance = start.active.appearance.copy(theme = HomeTheme.HEARTH),
        )
        val base = FleetDocument(base = hearth)
        val oldBlob = GitBlob.sha1(LayoutProfile.encode(base))
        val initial = AppliedRemote(oldBlob, System.currentTimeMillis(), oldSource.identity())
        assertEquals(true, coordinator.changeConfiguration { configStore.save(oldConfig) })
        assertEquals(
            LayoutStore.Result.SAVED,
            store.applyRemote(start.activeSlot, base, ProfilePatch(theme = HomeTheme.GLADE), initial),
        )
        val beforePull = store.state()
        val converged = base.copy(base = hearth.copy(appearance = hearth.appearance.copy(theme = HomeTheme.GLADE)))
        previous.body.set(LayoutProfile.encode(converged).decodeToString())

        LoopbackSyncFeedServer().use { next ->
            next.body.set(fleetDoc("slot-race", listOf(ID_B, ID_A), officeTheme = "lumen"))
            sendConnect(screen, next.url)
            val review = waitForConnectReview(screen, "slot-race")
            val gate = ApplyGate()
            instrumentation.runOnMainSync { screen.beforeSyncConnectClaim = gate::hold }
            val pulled: LayoutStore.State
            try {
                pressConnectApply(review, gate)
                waitOnUi("Connect did not release its visible review hold") { screen.activeReviewDialog == null }
                assertEquals(ProfileSyncCoordinator.PullOutcome.AUTO_APPLIED, coordinator.pullOnceBlocking())
                pulled = store.state()
                assertEquals(beforePull.active, pulled.active)
                assertNotEquals(beforePull.activeSlot, pulled.activeSlot)
                assertTrue("The intervening pull must prune the override", pulled.activeSlot.override.isEmpty)
            } finally {
                instrumentation.runOnMainSync { screen.beforeSyncConnectClaim = null }
                gate.release.countDown()
            }
            val freshReview = waitForConnectReview(screen, "slot-race")
            assertNotSame(review, freshReview)
            assertEquals(oldConfig, configStore.load())
            assertEquals(pulled, store.state())

            val storageGate = ApplyGate()
            instrumentation.runOnMainSync { screen.afterSyncConnectClaim = storageGate::hold }
            val replacement = pulled.activeSlot.copy(document = pulled.activeSlot.document.copy(meta = ProfileMeta(name = "local edit")))
            val changed: LayoutStore.State
            try {
                pressConnectApply(freshReview, storageGate)
                assertEquals(LayoutStore.Result.SAVED, store.saveSlot(pulled.active, replacement, pulled.undoEntry))
                changed = store.state()
                assertEquals(pulled.active, changed.active)
                assertNotEquals(pulled.activeSlot, changed.activeSlot)
            } finally {
                instrumentation.runOnMainSync { screen.afterSyncConnectClaim = null }
                storageGate.release.countDown()
            }
            assertNotSame(freshReview, waitForConnectReview(screen, "slot-race"))
            assertEquals(oldConfig, configStore.load())
            assertEquals(changed, store.state())
        }
    }

    private fun replaceWithEqualEffectiveSlot(store: LayoutStore): LayoutStore.State {
        val before = store.state()
        val otherSlot = before.activeSlot.copy(override = ProfilePatch(theme = before.active.appearance.theme))
        assertEquals(LayoutStore.Result.SAVED, store.saveSlot(before.active, otherSlot, before.undoEntry))
        return store.state().also {
            assertEquals(before.active, it.active)
            assertNotEquals(before.activeSlot, it.activeSlot)
        }
    }

    @Test fun connectReopensAReviewWhenItsAlreadyShownSlotChangedBeforeApply() {
        val feed = checkNotNull(server)
        feed.body.set(fleetDoc("before-apply", listOf(ID_B, ID_A), officeTheme = "lumen"))
        val openingHome = openFreshHome().also { home = it }
        val screen = openProfileFromHome(openingHome).also { profile = it }
        val store = LayoutStore(context)
        val configStore = ProfileSyncConfigStore(context)
        val beforeConfig = configStore.load()
        assertEquals(HomeTheme.LUMEN, store.state().active.appearance.theme)

        sendConnect(screen, feed.url)
        val oldReview = waitForConnectReview(screen, "before-apply")
        val intervening = replaceWithEqualEffectiveSlot(store)
        focusDialogButton(oldReview, "Apply")
        injectKey(KeyEvent.KEYCODE_DPAD_CENTER)

        val currentReview = waitForConnectReview(screen, "before-apply")
        assertNotSame(oldReview, currentReview)
        assertEquals(beforeConfig, configStore.load())
        assertEquals(intervening, store.state())

        applyFromReviewDialog(screen, openingHome)
        profile = null
        assertEquals(intervening.activeSlot, store.state().undoEntry?.slot)
    }

    @Test fun leavingDuringAConnectRetryRebuildSettlesItsProgress() {
        val feed = checkNotNull(server)
        feed.body.set(fleetDoc("retry-rebuild", listOf(ID_B, ID_A)))
        val screen = openProfileFromHome(openFreshHome().also { home = it }).also { profile = it }
        val store = LayoutStore(context)
        val configStore = ProfileSyncConfigStore(context)
        val beforeConfig = configStore.load()
        sendConnect(screen, feed.url)
        val review = waitForConnectReview(screen, "retry-rebuild")
        val intervening = replaceWithEqualEffectiveSlot(store)

        val gate = ApplyGate()
        instrumentation.runOnMainSync { screen.beforeSyncConnectReviewBuild = gate::hold }
        try {
            pressConnectApply(review, gate)
            waitOnUi("Connect did not show the retry progress") {
                screen.statusText == context.getString(R.string.profile_sync_connect_refreshing)
            }
            pauseAndResumeProfile(screen)
        } finally {
            instrumentation.runOnMainSync { screen.beforeSyncConnectReviewBuild = null }
            gate.release.countDown()
        }
        waitOnUi("The withdrawn retry left progress or reopened an old review") {
            !screen.isBusy && screen.hasWindowFocus() && screen.activeReviewDialog == null &&
                screen.statusText == context.getString(R.string.profile_idle_hint)
        }
        assertEquals(beforeConfig, configStore.load())
        assertEquals(intervening, store.state())
    }

    @Test fun aNewConnectKeepsItsProgressAndReviewWhenAnInitialBuildIsWithdrawn() {
        val first = checkNotNull(server)
        first.body.set(fleetDoc("withdrawn-initial", listOf(ID_B, ID_A)))
        val screen = openProfileFromHome(openFreshHome().also { home = it }).also { profile = it }
        seekProfileRowById(screen, R.id.profile_sync_source)
        val store = LayoutStore(context)
        val configStore = ProfileSyncConfigStore(context)
        val before = store.state()
        val beforeConfig = configStore.load()
        val gate = ApplyGate()
        instrumentation.runOnMainSync { screen.beforeSyncConnectReviewBuild = gate::hold }

        LoopbackSyncFeedServer().use { next ->
            next.body.set(fleetDoc("new-initial", listOf(ID_A, ID_B)))
            val releaseFeed = CountDownLatch(1)
            next.holdResponse.set(releaseFeed)
            try {
                sendConnect(screen, first.url)
                assertTrue("The first Connect did not begin building its review", gate.arrived.await(25, TimeUnit.SECONDS))
                waitOnUi("Connect did not show the initial preparation progress") {
                    screen.statusText == context.getString(R.string.profile_sync_connect_preparing)
                }
                pauseAndResumeProfile(screen)
                sendConnect(screen, next.url)
            } finally {
                instrumentation.runOnMainSync { screen.beforeSyncConnectReviewBuild = null }
                gate.release.countDown()
            }
            waitOnUi("The withdrawn Connect took over the newer status or review") {
                !screen.isBusy && screen.hasWindowFocus() && screen.activeReviewDialog == null &&
                    screen.statusText == context.getString(R.string.profile_sync_connect_checking)
            }
            releaseFeed.countDown()
            waitForConnectReview(screen, "new-initial")
            injectKey(KeyEvent.KEYCODE_DPAD_CENTER)
            waitOnUi("Cancel did not return to Sync source") {
                screen.activeReviewDialog == null && screen.hasWindowFocus() &&
                    screen.window.currentFocus?.id == R.id.profile_sync_source
            }
        }
        assertEquals(beforeConfig, configStore.load())
        assertEquals(before, store.state())
    }

    @Test fun connectResumesBeforeClaimAndClearsProgressWithoutSaving() {
        val feed = checkNotNull(server)
        feed.body.set(fleetDoc("pause-before-claim", listOf(ID_B, ID_A)))
        val screen = openProfileFromHome(openFreshHome().also { home = it }).also { profile = it }
        val store = LayoutStore(context)
        val configStore = ProfileSyncConfigStore(context)
        val before = store.state()
        val beforeConfig = configStore.load()
        sendConnect(screen, feed.url)
        val review = waitForConnectReview(screen, "pause-before-claim")
        val gate = ApplyGate()
        instrumentation.runOnMainSync { screen.beforeSyncConnectClaim = gate::hold }
        try {
            pressConnectApply(review, gate)
            pauseAndResumeProfile(screen)
        } finally {
            gate.release.countDown()
        }
        waitOnUi("Abandoned Apply did not settle in the resumed Profile menu") {
            !screen.isBusy && screen.hasWindowFocus() && screen.activeReviewDialog == null &&
                screen.statusText == context.getString(R.string.profile_sync_connect_cancelled)
        }
        assertEquals(beforeConfig, configStore.load())
        assertEquals(before, store.state())
    }

    @Test fun connectResumesAfterClaimAndShowsSavedStateWhileANewerRequestWaits() {
        val feed = checkNotNull(server)
        feed.body.set(fleetDoc("pause-after-claim", listOf(ID_B, ID_A)))
        val screen = openProfileFromHome(openFreshHome().also { home = it }).also { profile = it }
        val store = LayoutStore(context)
        val configStore = ProfileSyncConfigStore(context)
        val before = store.state()
        seekProfileRowById(screen, R.id.profile_sync_source)
        sendConnect(screen, feed.url)
        val review = waitForConnectReview(screen, "pause-after-claim")
        val gate = ApplyGate()
        instrumentation.runOnMainSync { screen.afterSyncConnectClaim = gate::hold }
        LoopbackSyncFeedServer().use { next ->
            next.body.set(fleetDoc("newer-request", listOf(ID_A, ID_B)))
            val releaseFeed = CountDownLatch(1)
            next.holdResponse.set(releaseFeed)
            try {
                pressConnectApply(review, gate)
                pauseAndResumeProfile(screen)
                sendConnect(screen, next.url)
            } finally {
                gate.release.countDown()
            }

            waitOnUi("Resumed Profile did not reflect saved Connect state and preserve newer progress") {
                !screen.isBusy && screen.hasWindowFocus() && screen.activeReviewDialog == null &&
                    screen.currentTvName == "office" && "Undo last change" in screen.menuRowLabels &&
                    HttpSource(feed.url).label() in collectVisibleTexts(screen.findViewById(R.id.profile_sync_source)) &&
                    screen.statusText == context.getString(R.string.profile_sync_connect_checking) &&
                    screen.window.currentFocus?.id == R.id.profile_sync_source
            }
            val applied = store.state()
            assertEquals("pause-after-claim", applied.activeSlot.document.meta?.revision)
            assertEquals(before.active, applied.undo)
            assertEquals(HttpSource(feed.url), configStore.load().source)

            releaseFeed.countDown()
            waitForConnectReview(screen, "newer-request")
            injectKey(KeyEvent.KEYCODE_DPAD_CENTER)
            waitOnUi("Cancel did not return to the resumed Profile screen") {
                screen.activeReviewDialog == null && screen.hasWindowFocus()
            }
            assertEquals(applied, store.state())
        }
    }

    private fun saveUnreadableCredential(source: HttpSource): ProfileSyncConfig {
        val config = ProfileSyncConfig(
            enabled = true, source = source, intervalMinutes = 0,
            credential = StoredCredentialMeta(state = StoredCredentialState.STORED),
        )
        val credentialRecord = File(context.noBackupFilesDir, "${SecretBox.SYNC_DIR}/${SecretBox.CREDENTIAL_FILE}")
        assertTrue(credentialRecord.parentFile?.let { it.isDirectory || it.mkdirs() } == true)
        assertTrue("Create an empty credential record", credentialRecord.createNewFile())
        val coordinator = ProfileSyncCoordinator.get(context)
        assertEquals(true, coordinator.changeConfiguration { ProfileSyncConfigStore(context).save(config) })
        return config
    }

    @Test fun unreadableCredentialRefreshesSyncStatusAfterInitialReviewPreparationSettles() {
        unreadableCredentialDuringPreparation(retry = false)
    }

    @Test fun unreadableCredentialRefreshesSyncStatusAfterAFailedRetryBuild() {
        unreadableCredentialDuringPreparation(retry = true)
    }

    private fun unreadableCredentialDuringPreparation(retry: Boolean) {
        val feed = checkNotNull(server)
        feed.body.set(fleetDoc("reentry-during-preparation", listOf(ID_B, ID_A)))
        val screen = openProfileFromHome(openFreshHome().also { home = it }).also { profile = it }
        val coordinator = ProfileSyncCoordinator.get(context)
        val store = LayoutStore(context)
        val source = HttpSource(feed.url)
        val config = saveUnreadableCredential(source)
        seekProfileRowById(screen, R.id.profile_sync_source)

        val review = if (retry) {
            sendConnect(screen, feed.url)
            waitForConnectReview(screen, "reentry-during-preparation").also { replaceWithEqualEffectiveSlot(store) }
        } else {
            null
        }
        val beforePull = store.state()
        val gate = ApplyGate()
        instrumentation.runOnMainSync {
            screen.beforeSyncConnectReviewBuild = {
                gate.hold()
                if (retry) error("Simulated failure rebuilding a retired review")
            }
        }
        val reentryStatus = context.getString(R.string.profile_sync_status_needs_credential)
        val retryStatus = context.getString(R.string.profile_sync_settings_retry)
        val progress = if (retry) R.string.profile_sync_connect_refreshing else R.string.profile_sync_connect_preparing
        try {
            if (review == null) {
                sendConnect(screen, feed.url)
                assertTrue("Connect did not begin preparation", gate.arrived.await(25, TimeUnit.SECONDS))
            } else {
                pressConnectApply(review, gate)
            }
            waitOnUi("Connect did not start preparing without a dialog") {
                screen.isBusy && screen.activeReviewDialog == null &&
                    screen.statusText == context.getString(progress) && reentryStatus !in screen.syncStatusText
            }
            assertEquals(ProfileSyncCoordinator.PullOutcome.NEEDS_ACTION, coordinator.pullOnceBlocking())
            waitOnUi("Credential reentry did not retire the Connect request during preparation") {
                screen.isBusy && screen.activeReviewDialog == null && screen.statusText == retryStatus
            }
            if (retry) pauseAndResumeProfile(screen)
        } finally {
            instrumentation.runOnMainSync { screen.beforeSyncConnectReviewBuild = null }
            gate.release.countDown()
        }

        waitOnUi("The retired build settled without refreshing the Sync status row") {
            !screen.isBusy && screen.activeReviewDialog == null && screen.hasWindowFocus() &&
                screen.statusText == retryStatus && reentryStatus in screen.syncStatusText &&
                screen.window.currentFocus?.id == R.id.profile_sync_source
        }
        assertEquals(
            config.copy(credential = StoredCredentialMeta.needsReentry(config.credential)),
            ProfileSyncConfigStore(context).load(),
        )
        assertEquals(beforePull, store.state())
    }

    @Test fun unreadableCredentialMetadataRetiresAReviewWithoutChangingLayoutOrSource() {
        val feed = checkNotNull(server)
        feed.body.set(fleetDoc("credential-reentry", listOf(ID_B, ID_A)))
        val openingHome = openFreshHome().also { home = it }
        val screen = openProfileFromHome(openingHome).also { profile = it }
        val coordinator = ProfileSyncCoordinator.get(context)
        val configStore = ProfileSyncConfigStore(context)
        val store = LayoutStore(context)
        val before = store.state()
        val source = HttpSource(feed.url)
        val config = saveUnreadableCredential(source)

        seekProfileRowById(screen, R.id.profile_sync_source)
        sendConnect(screen, feed.url)
        waitForConnectReview(screen, "credential-reentry")
        val reentryStatus = context.getString(R.string.profile_sync_status_needs_credential)
        instrumentation.runOnMainSync {
            assertFalse("The token reentry message should appear only after the pull", reentryStatus in screen.syncStatusText)
        }
        assertEquals(ProfileSyncCoordinator.PullOutcome.NEEDS_ACTION, coordinator.pullOnceBlocking())
        waitOnUi("Credential reentry did not refresh the Sync status row after dismissing the review") {
            screen.activeReviewDialog == null && screen.hasWindowFocus() &&
                screen.statusText == context.getString(R.string.profile_sync_settings_retry) &&
                reentryStatus in screen.syncStatusText &&
                screen.window.currentFocus?.id == R.id.profile_sync_source
        }
        assertEquals(config.copy(credential = StoredCredentialMeta.needsReentry(config.credential)), configStore.load())
        assertEquals(before, store.state())

        sendConnect(screen, feed.url)
        waitForConnectReview(screen, "credential-reentry")
        applyFromReviewDialog(screen, openingHome)
        profile = null
        assertEquals(source, configStore.load().source)
        assertEquals(StoredCredentialState.NONE, configStore.load().credential.state)
        assertEquals("credential-reentry", store.state().activeSlot.document.meta?.revision)
    }

    @Test fun profileSyncOfficeOverlayAutoApplyConflictResolutionBaseFallbackAndDisconnect() {
        val feed = checkNotNull(server)

        // 1. Identity 1: tvName="office" matches the office overlay (B before A, list layout, hearth theme).
        feed.body.set(fleetDoc("2026-12-18.1", listOf(ID_B, ID_A), officeTheme = "hearth"))
        feed.etag.set("\"rev-1\"")
        writeSyncSeed(feed.url, tvName = "office")

        home = openFreshHome()
        var currentHome = checkNotNull(home)
        waitOnUi("Home did not show Update waiting rail hint for staged first sync") {
            collectVisibleTexts(currentHome.surface).any { "Update waiting" in it }
        }

        profile = openProfileFromHome(currentHome)
        var currentProfile = checkNotNull(profile)
        seekProfileRowById(currentProfile, R.id.profile_sync_review)
        injectKey(KeyEvent.KEYCODE_DPAD_CENTER)
        waitOnUi("First sync review dialog did not show household profile and office TV name") {
            val dlg = currentProfile.activeReviewDialog
            if (dlg == null || !dlg.isShowing) return@waitOnUi false
            val texts = dialogTexts(dlg)
            texts.any { "Profile: household" in it } && texts.any { "This TV: office" in it }
        }
        applyFromReviewDialog(currentProfile, currentHome)
        profile = null
        waitOnUi("Office overlay did not apply B before A on Home") {
            orderInHome(currentHome, ID_B, ID_A)
        }

        // 2. Clean commit 2 auto-applies without staging and swaps office order to A before B.
        feed.body.set(fleetDoc("2026-12-18.2", listOf(ID_A, ID_B), officeTheme = "hearth"))
        feed.etag.set("\"rev-2\"")
        profile = openProfileFromHome(currentHome)
        currentProfile = checkNotNull(profile)
        pressSyncNow(currentProfile, feed)
        waitOnUi("Clean commit 2 did not auto-apply without staging") {
            !currentProfile.isBusy &&
                "2026-12-18.2" in currentProfile.syncStatusText &&
                "Review update" !in currentProfile.menuRowLabels
        }

        // 3. Couch edit while Profile Sync is On creates unsynced override; conflicting remote stages 3 choices.
        seekProfileRow(currentProfile, "Theme")
        injectKey(KeyEvent.KEYCODE_DPAD_RIGHT)
        waitOnUi("Couch edit while Profile Sync is On did not announce unsynced save") {
            !currentProfile.isBusy &&
                currentProfile.statusText == "Theme set to Glade. Saved on this TV (unsynced)."
        }
        seekProfileRowById(currentProfile, R.id.profile_sync_unsynced)
        var rowLabels = emptyList<String>()
        instrumentation.runOnMainSync { rowLabels = currentProfile.menuRowLabels }
        assertTrue(
            "Expected Unsynced changes on this TV row",
            "Unsynced changes on this TV" in rowLabels,
        )

        // Remote theme differs from both applied Hearth and local Glade -> stages conflict.
        feed.body.set(fleetDoc("2026-12-18.3", listOf(ID_A, ID_B), officeTheme = "filament"))
        feed.etag.set("\"rev-3\"")
        pressSyncNow(currentProfile, feed)
        waitOnUi("Conflicting remote did not stage Review update row") {
            !currentProfile.isBusy && currentProfile.findViewById<View>(R.id.profile_sync_review) != null
        }
        seekProfileRowById(currentProfile, R.id.profile_sync_review)
        injectKey(KeyEvent.KEYCODE_DPAD_CENTER)
        waitOnUi("Conflict review dialog did not show all 3 resolution choices") {
            val dlg = currentProfile.activeReviewDialog
            if (dlg == null || !dlg.isShowing) return@waitOnUi false
            val lowered = dialogTexts(dlg).map { it.lowercase() }.toSet()
            setOf("use the repo version", "keep my changes on top", "not now").all { it in lowered }
        }
        val conflictDlg = checkNotNull(currentProfile.activeReviewDialog)
        var homeRefreshes = 0
        instrumentation.runOnMainSync { homeRefreshes = currentHome.completedRefreshCount }
        focusDialogButton(conflictDlg, "Use the repo version")
        injectKey(KeyEvent.KEYCODE_DPAD_CENTER)
        waitOnUi("Conflict resolution did not apply and return to Home with A before B") {
            (currentProfile.isFinishing || currentProfile.isDestroyed) &&
                currentHome.completedRefreshCount > homeRefreshes &&
                currentHome.hasWindowFocus() &&
                orderInHome(currentHome, ID_A, ID_B)
        }
        profile = null

        // 4. Identity 2: tvName unset falls back to the base profile (grid layout, lumen theme).
        writeSyncSeed(feed.url, tvName = null)
        home = openFreshHome(previous = currentHome)
        currentHome = checkNotNull(home)
        waitOnUi("Unset TV name did not stage Update waiting hint on Home") {
            collectVisibleTexts(currentHome.surface).any { "Update waiting" in it }
        }
        profile = openProfileFromHome(currentHome)
        currentProfile = checkNotNull(profile)
        seekProfileRowById(currentProfile, R.id.profile_sync_review)
        injectKey(KeyEvent.KEYCODE_DPAD_CENTER)
        waitOnUi("Unset TV name review did not show base profile fallback") {
            val dlg = currentProfile.activeReviewDialog
            dlg != null && dlg.isShowing && dialogTexts(dlg).any { "This TV: base profile" in it }
        }
        applyFromReviewDialog(currentProfile, currentHome)
        profile = null
        waitOnUi("Base profile did not apply A before B on Home") {
            orderInHome(currentHome, ID_A, ID_B)
        }

        // 5. Disconnect cleanly, verify cleared Sync source row, and Reset to default layout.
        profile = openProfileFromHome(currentHome)
        currentProfile = checkNotNull(profile)
        seekProfileRowById(currentProfile, R.id.profile_sync_disconnect)
        injectKey(KeyEvent.KEYCODE_DPAD_CENTER)
        waitOnUi("Disconnect confirmation dialog did not open") {
            val dlg = currentProfile.activeSyncActionDialog
            dlg != null && dlg.isShowing && dlg.window?.decorView?.hasWindowFocus() == true
        }
        val disconnectDlg = checkNotNull(currentProfile.activeSyncActionDialog)
        focusDialogButton(disconnectDlg, "Disconnect")
        injectKey(KeyEvent.KEYCODE_DPAD_CENTER)
        waitOnUi("Profile Sync disconnect did not complete") {
            !currentProfile.isBusy &&
                currentProfile.activeSyncActionDialog == null &&
                currentProfile.statusText == "Profile Sync disconnected. Home layout unchanged."
        }
        seekProfileRowById(currentProfile, R.id.profile_sync_source)
        instrumentation.runOnMainSync {
            val sourceRow = currentProfile.findViewById<View>(R.id.profile_sync_source)
            assertEquals("Sync source: Not set", sourceRow.contentDescription?.toString())
        }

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
        assertTrue("Expected loopback requests to /fleet.json", feed.requests.isNotEmpty() && feed.requests.all { it.first == "/fleet.json" })
    }
}
