package com.georgebuilds.tvhome.pilot

import android.app.AlertDialog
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
import com.georgebuilds.tvhome.core.profilesync.HttpSource
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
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

    internal class LoopbackSyncFeedServer : AutoCloseable {
        private val socket = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        private val running = AtomicBoolean(true)
        val body = AtomicReference("{}")
        val etag = AtomicReference<String?>(null)
        val requests = CopyOnWriteArrayList<Pair<String, String?>>()
        val holdResponse = AtomicReference<CountDownLatch?>()
        val firstResponseDone = CountDownLatch(1)

        val url: String get() = "http://127.0.0.1:${socket.localPort}/fleet.json"

        private val thread = Thread {
            while (running.get()) {
                val client = try {
                    socket.accept()
                } catch (_: Exception) {
                    break
                }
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
                        if (currentEtag != null && ifNoneMatch == currentEtag) {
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
                } catch (_: IOException) {
                    // The preview can cancel the connection while the fixture is withholding the response.
                } finally {
                    firstResponseDone.countDown()
                }
            }
        }.apply {
            isDaemon = true
            start()
        }

        override fun close() {
            running.set(false)
            holdResponse.get()?.countDown()
            runCatching { socket.close() }
            thread.join(2_000)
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
