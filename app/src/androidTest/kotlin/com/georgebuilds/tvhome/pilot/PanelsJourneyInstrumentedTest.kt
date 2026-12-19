package com.georgebuilds.tvhome.pilot

import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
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
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.collectVisibleTexts
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.dialogTexts
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.exportTransferFile
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.findVisibleViewByLabel
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.finishSafely
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.focusedContentDesc
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.focusedDialogButtonText
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.injectKey
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.instrumentation
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.openFreshHome
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.openPreviewTransfer
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.openProfileFromHome
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.resetAppState
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.screenBounds
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.seekHomeControl
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.surface
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.undoFromProfileToHome
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.waitForExternalWindowFocus
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.waitOffUi
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.waitOnUi
import com.georgebuilds.tvhome.pilot.JourneyTestSupport.writeImportFile
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Full end-to-end instrumentation coverage migrated from scripts/test-tv-panels.py:
 * LAN panel file review, See on Home geometry & non-focusable assertions (right/left rail and top),
 * live GET fetches with zero Authorization headers, overflow "+N more" counting, pause-stops-polling,
 * cached fallback on malformed/oversized feeds, slow trickle 5s callTimeout enforcement, panel removal
 * & cache invalidation across Undo, and omitted panelPlacement defaulting to Top.
 */
class PanelsJourneyInstrumentedTest {
    private var home: HomeScreen? = null
    private var profile: ProfileScreen? = null
    private var feedServer: LocalLanFeedServer? = null

    private class LocalLanFeedServer(
        bindIp: String,
        private val agendaFixture: String,
        private val chipsFixture: String,
    ) : AutoCloseable {
        private val serverSocket = ServerSocket(0, 16, InetAddress.getByName(bindIp))
        private val running = AtomicBoolean(true)
        private val pool = Executors.newCachedThreadPool()
        val host: String = bindIp
        val port: Int = serverSocket.localPort
        val requests = CopyOnWriteArrayList<String>()
        val authHeadersSeen = CopyOnWriteArrayList<String>()
        @Volatile var mode: String = "live"
        val closedAfterMs = AtomicLong(-1L)

        fun url(path: String): String = "http://$host:$port$path"

        private val acceptThread = Thread {
            while (running.get()) {
                val socket = try {
                    serverSocket.accept()
                } catch (_: Exception) {
                    break
                }
                pool.execute { handle(socket) }
            }
        }.apply {
            isDaemon = true
            start()
        }

        private fun handle(socket: Socket) {
            socket.use { conn ->
                conn.soTimeout = 15_000
                val reader = BufferedReader(InputStreamReader(conn.getInputStream(), Charsets.ISO_8859_1))
                val requestLine = reader.readLine() ?: return
                val path = requestLine.split(' ').getOrNull(1).orEmpty()
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) break
                    if (line.startsWith("Authorization:", ignoreCase = true)) {
                        authHeadersSeen += line
                    }
                }
                requests += path
                val out = conn.getOutputStream()
                val currentMode = mode
                if (currentMode == "slow" && path == "/agenda.json") {
                    val startNs = System.nanoTime()
                    val head = "HTTP/1.1 200 OK\r\nConnection: close\r\n\r\n"
                    out.write(head.toByteArray(Charsets.ISO_8859_1))
                    out.flush()
                    try {
                        for (i in 0 until 120) {
                            out.write(' '.code)
                            out.flush()
                            Thread.sleep(100)
                        }
                    } catch (_: Exception) {
                        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
                        closedAfterMs.compareAndSet(-1L, elapsedMs)
                    }
                    return
                }
                val bodyBytes = when {
                    currentMode == "invalid" && path == "/agenda.json" -> "[".toByteArray(Charsets.UTF_8)
                    currentMode == "invalid" && path == "/chips.json" -> " ".repeat(16_385).toByteArray(Charsets.UTF_8)
                    path == "/agenda.json" && currentMode == "live" -> {
                        val agenda = JSONObject(agendaFixture)
                        val items = agenda.getJSONArray("items")
                        val template = items.getJSONObject(0)
                        for (extraTitle in listOf("Sample project review", "Sample team update")) {
                            items.put(JSONObject(template.toString()).put("title", extraTitle))
                        }
                        agenda.toString().toByteArray(Charsets.UTF_8)
                    }
                    path == "/agenda.json" -> agendaFixture.toByteArray(Charsets.UTF_8)
                    path == "/chips.json" -> chipsFixture.toByteArray(Charsets.UTF_8)
                    else -> "{}".toByteArray(Charsets.UTF_8)
                }
                val statusLine = if (currentMode == "offline") "HTTP/1.1 503 Service Unavailable" else "HTTP/1.1 200 OK"
                val headers = "$statusLine\r\nContent-Type: application/json\r\nContent-Length: ${bodyBytes.size}\r\nConnection: close\r\n\r\n"
                out.write(headers.toByteArray(Charsets.ISO_8859_1))
                out.write(bodyBytes)
                out.flush()
            }
        }

        override fun close() {
            running.set(false)
            runCatching { serverSocket.close() }
            pool.shutdownNow()
            acceptThread.join(2_000)
        }
    }

    @Before fun setUp() {
        resetAppState()
        val lanIp = LanInterfaces.discover().firstOrNull()?.ipv4
        assertNotNull("Expected an RFC 1918 interface on the emulator for LAN panel tests", lanIp)
        val assets = instrumentation.context.assets
        val agendaJson = assets.open("agenda.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
        val chipsJson = assets.open("chips.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
        feedServer = LocalLanFeedServer(checkNotNull(lanIp), agendaJson, chipsJson)
    }

    @After fun tearDown() {
        finishSafely(profile)
        profile = null
        finishSafely(home)
        home = null
        feedServer?.close()
        feedServer = null
        resetAppState()
    }

    private fun buildPanelProfile(
        server: LocalLanFeedServer,
        railPosition: String = "right",
        layout: String = "grid",
        panelPlacement: String? = "rail",
    ): JSONObject {
        val appearance = JSONObject()
            .put("theme", "glade")
            .put("colorMode", "dark")
            .put("layout", layout)
            .put("railPosition", railPosition)
        if (panelPlacement != null) {
            appearance.put("panelPlacement", panelPlacement)
        }
        val panels = JSONArray()
            .put(
                JSONObject()
                    .put("id", "office-agenda")
                    .put("title", "Office agenda")
                    .put("template", "agenda")
                    .put("source", server.url("/agenda.json"))
                    .put("refreshSeconds", 30),
            )
            .put(
                JSONObject()
                    .put("id", "office-status")
                    .put("title", "Office status")
                    .put("template", "chips")
                    .put("source", server.url("/chips.json"))
                    .put("refreshSeconds", 30),
            )
        return JSONObject()
            .put("version", 1)
            .put("home", JSONObject().put("order", JSONArray().put(ID_A).put(ID_B)))
            .put("appearance", appearance)
            .put("panels", panels)
    }

    private fun assertPlacement(root: View, side: String, placement: String = "rail") {
        instrumentation.runOnMainSync {
            val settingsView = checkNotNull(findVisibleViewByLabel(root, SETTINGS_ROW)) { "Missing $SETTINGS_ROW" }
            val allAppsView = checkNotNull(findVisibleViewByLabel(root, ALL_APPS_ROW)) { "Missing $ALL_APPS_ROW" }
            val profileView = checkNotNull(findVisibleViewByLabel(root, PROFILE_ROW)) { "Missing $PROFILE_ROW" }
            val appBView = checkNotNull(findVisibleViewByLabel(root, LABEL_B)) { "Missing $LABEL_B" }
            val agendaView = checkNotNull(findVisibleViewByLabel(root, "Office agenda")) { "Missing Office agenda" }
            val chipsView = checkNotNull(findVisibleViewByLabel(root, "Office status")) { "Missing Office status" }

            val settings = screenBounds(settingsView)
            val allApps = screenBounds(allAppsView)
            val control = screenBounds(profileView)
            val app = screenBounds(appBView)
            val agenda = screenBounds(agendaView)
            val chips = screenBounds(chipsView)

            assertTrue(
                "Control rail order invalid: settings=$settings allApps=$allApps control=$control",
                settings.bottom <= allApps.top && allApps.top < allApps.bottom && allApps.bottom <= control.top,
            )
            if (side == "left") {
                assertTrue("Expected left rail ($control) left of app ($app)", control.right <= app.left)
            } else {
                assertTrue("Expected right rail ($control) right of app ($app)", control.left >= app.right)
            }
            if (placement == "rail") {
                assertTrue(
                    "Expected panels stacked under rail: control=$control agenda=$agenda chips=$chips",
                    control.bottom <= agenda.top && agenda.top < agenda.bottom && agenda.bottom <= chips.top,
                )
                for (panel in listOf(agenda, chips)) {
                    assertTrue(
                        "Expected panel ($panel) horizontally within rail ($control)",
                        control.left <= panel.left && panel.left < panel.right && panel.right <= control.right,
                    )
                }
                // No focusable views in the rail column below Layout profile.
                fun checkNoFocusableInRailPanels(v: View) {
                    if (v.visibility != View.VISIBLE) return
                    if (v.isFocusable) {
                        val b = screenBounds(v)
                        assertFalse(
                            "Unexpected focusable view in rail panel region: $v bounds=$b rail=$control",
                            b.left in control.left until control.right && b.top >= control.bottom,
                        )
                    }
                    if (v is ViewGroup) {
                        for (i in 0 until v.childCount) checkNoFocusableInRailPanels(v.getChildAt(i))
                    }
                }
                checkNoFocusableInRailPanels(root)
            } else {
                assertTrue(
                    "Expected top panels above settings: agenda=$agenda chips=$chips settings=$settings",
                    maxOf(agenda.bottom, chips.bottom) <= settings.top,
                )
            }
            assertFalse("Office agenda label must not be focusable", agendaView.isFocusable)
            assertFalse("Office status label must not be focusable", chipsView.isFocusable)
        }
    }

    @Test fun lanPanelsPreviewLiveFetchCacheFallbackTrickleTimeoutRemovalUndoAndPlacements() {
        val server = checkNotNull(feedServer)
        val panelProfile = buildPanelProfile(server, railPosition = "right", layout = "grid", panelPlacement = "rail")

        home = openFreshHome()
        var currentHome = checkNotNull(home)
        profile = openProfileFromHome(currentHome)
        var currentProfile = checkNotNull(profile)

        // 1. Review shows panel sources; See on Home verifies right-rail geometry & focus; Cancel sends 0 HTTP requests.
        writeImportFile(panelProfile.toString(2))
        val reviewDlg = openPreviewTransfer(currentProfile, "panel sources preview") { texts ->
            texts.any { server.url("/chips.json") in it }
        }
        injectKey(KeyEvent.KEYCODE_DPAD_LEFT)
        waitOnUi("See on Home not focused") {
            focusedDialogButtonText(reviewDlg).equals("See on Home", ignoreCase = true)
        }
        injectKey(KeyEvent.KEYCODE_DPAD_CENTER)
        waitOnUi("See on Home preview did not open with A focused") {
            val previewDlg = currentProfile.activeHomePreviewDialog
            previewDlg != null &&
                previewDlg.isShowing &&
                previewDlg.window?.decorView?.hasWindowFocus() == true &&
                focusedContentDesc(previewDlg.window!!.decorView) == LABEL_A
        }
        val previewDlg = checkNotNull(currentProfile.activeHomePreviewDialog)
        injectKey(KeyEvent.KEYCODE_DPAD_RIGHT)
        waitOnUi("DPAD_RIGHT in right-rail grid preview did not move focus to B") {
            focusedContentDesc(previewDlg.window!!.decorView) == LABEL_B
        }
        assertPlacement(previewDlg.window!!.decorView, side = "right", placement = "rail")

        injectKey(KeyEvent.KEYCODE_BACK)
        waitOnUi("Back from preview did not focus See on Home") {
            currentProfile.activeHomePreviewDialog == null &&
                reviewDlg.isShowing &&
                focusedDialogButtonText(reviewDlg).equals("See on Home", ignoreCase = true)
        }
        injectKey(KeyEvent.KEYCODE_DPAD_RIGHT)
        waitOnUi("DPAD_RIGHT did not focus Cancel") {
            focusedDialogButtonText(reviewDlg).equals("Cancel", ignoreCase = true)
        }
        injectKey(KeyEvent.KEYCODE_DPAD_CENTER)
        waitOnUi("Cancel did not dismiss panel preview") {
            currentProfile.activeReviewDialog == null && currentProfile.hasWindowFocus()
        }
        assertTrue("Preview/Cancel must not send LAN panel requests: ${server.requests}", server.requests.isEmpty())

        // 2. Apply panel profile -> live fetches render both panels, overflow count sums to 3, right-rail D-pad nav works.
        openPreviewTransfer(currentProfile, "panel apply review") { texts ->
            texts.any { server.url("/agenda.json") in it }
        }
        applyFromReviewDialog(currentProfile, currentHome)
        profile = null

        waitOnUi("Live panels did not render on HomeScreen") {
            val texts = collectVisibleTexts(currentHome.surface)
            focusedContentDesc(currentHome.surface) == PROFILE_ROW &&
                texts.any { "Sample planning session" in it } &&
                texts.any { "Demo sensor" in it }
        }
        assertEquals(setOf("/agenda.json", "/chips.json"), server.requests.toSet())
        assertTrue("Panel GETs must not send Authorization headers", server.authHeadersSeen.isEmpty())
        assertPlacement(currentHome.surface, side = "right", placement = "rail")

        var liveTexts = emptyList<String>()
        instrumentation.runOnMainSync { liveTexts = collectVisibleTexts(currentHome.surface) }
        val moreRegex = Regex("\\+(\\d+) more")
        val remaining = liveTexts.sumOf { label -> moreRegex.matchEntire(label)?.groupValues?.get(1)?.toInt() ?: 0 }
        val visibleTitles = listOf("Sample planning session", "Sample project review", "Sample team update")
            .count { it in liveTexts }
        assertEquals("Visible agenda items + overflow count must equal 3: $liveTexts", 3, remaining + visibleTitles)

        // Right-rail D-pad nav: DOWN stays on Layout profile, UP -> All apps, UP -> Device settings, LEFT -> A.
        injectKey(KeyEvent.KEYCODE_DPAD_DOWN)
        waitOnUi("DOWN at bottom of right rail must stay on Layout profile") {
            focusedContentDesc(currentHome.surface) == PROFILE_ROW
        }
        injectKey(KeyEvent.KEYCODE_DPAD_UP)
        waitOnUi("UP from Layout profile did not focus All apps") {
            focusedContentDesc(currentHome.surface) == ALL_APPS_ROW
        }
        injectKey(KeyEvent.KEYCODE_DPAD_UP)
        waitOnUi("UP from All apps did not focus Device settings") {
            focusedContentDesc(currentHome.surface) == SETTINGS_ROW
        }
        injectKey(KeyEvent.KEYCODE_DPAD_LEFT)
        waitOnUi("LEFT from right rail did not focus A") {
            focusedContentDesc(currentHome.surface) == LABEL_A
        }

        // 3. Launch FixtureScreen -> HomeScreen pauses and stops HomePanels immediately (no polling while paused).
        var requestsBeforePause = 0
        injectKey(KeyEvent.KEYCODE_DPAD_CENTER)
        waitForExternalWindowFocus(FIXTURE_PKG, listOf("TV Pilot Return Fixture is open"))
        waitOnUi("HomeScreen did not close HomePanels on pause") { !currentHome.hasActivePanelSession }
        requestsBeforePause = server.requests.size
        SystemClock.sleep(1_500L)
        assertEquals("Paused HomeScreen must not poll LAN panels", requestsBeforePause, server.requests.size)

        // 4. Switch feed server to invalid JSON + oversized (>16 KB) -> Back to Home shows Cached fallback after refresh.
        server.mode = "invalid"
        injectKey(KeyEvent.KEYCODE_BACK)
        waitOnUi("Resumed Home did not restore A focus with 2 Cached panel badges") {
            currentHome.hasWindowFocus() &&
                focusedContentDesc(currentHome.surface) == LABEL_A &&
                collectVisibleTexts(currentHome.surface).count { "Cached" in it } == 2
        }
        waitOffUi("Both invalid feeds were not fetched after resume") {
            server.requests.drop(requestsBeforePause).toSet() == setOf("/agenda.json", "/chips.json")
        }
        waitOnUi("Cached content was not preserved after invalid feed refresh") {
            val texts = collectVisibleTexts(currentHome.surface)
            focusedContentDesc(currentHome.surface) == LABEL_A &&
                texts.count { "Cached" in it } == 2 &&
                "Sample planning session" in texts &&
                texts.any { "Demo sensor" in it }
        }

        // 5. Slow trickle feed must hit OkHttp 5s callTimeout deadline (3s..9s) upon resume.
        injectKey(KeyEvent.KEYCODE_DPAD_CENTER)
        waitForExternalWindowFocus(FIXTURE_PKG, listOf("TV Pilot Return Fixture is open"))
        waitOnUi("HomeScreen did not pause before slow-feed test") { !currentHome.hasActivePanelSession }
        server.closedAfterMs.set(-1L)
        server.mode = "slow"
        injectKey(KeyEvent.KEYCODE_BACK)
        waitOnUi("HomeScreen did not resume for slow-feed test") {
            currentHome.hasWindowFocus() && focusedContentDesc(currentHome.surface) == LABEL_A
        }
        waitOffUi("Trickle feed did not time out and close within deadline", timeoutMs = 15_000L) {
            server.closedAfterMs.get() >= 0L
        }
        val closedAfter = server.closedAfterMs.get() / 1_000.0
        assertTrue("Expected trickle timeout in [3.0, 9.0)s, got $closedAfter", closedAfter in 3.0..9.0)

        // 6. Remove LAN panels -> restart stops polling & hides panel text -> export confirms empty panels & left rail.
        profile = openProfileFromHome(currentHome)
        currentProfile = checkNotNull(profile)
        writeImportFile("""{"version":1,"home":{"order":[]}}""")
        openPreviewTransfer(currentProfile, "remove panels review") { texts ->
            texts.any { "Remove LAN panels" in it }
        }
        applyFromReviewDialog(currentProfile, currentHome)
        profile = null

        home = openFreshHome(previous = currentHome)
        currentHome = checkNotNull(home)
        val requestsAfterRemoval = server.requests.size
        assertFalse("Removed panels must not start HomePanels session", currentHome.hasActivePanelSession)
        SystemClock.sleep(1_500L)
        assertEquals("Removed panels must not issue requests", requestsAfterRemoval, server.requests.size)
        var afterRemovalTexts = emptyList<String>()
        instrumentation.runOnMainSync { afterRemovalTexts = collectVisibleTexts(currentHome.surface) }
        assertFalse("Sample planning session must not remain after panel removal", "Sample planning session" in afterRemovalTexts)

        profile = openProfileFromHome(currentHome)
        currentProfile = checkNotNull(profile)
        val exportedAfterRemoval = exportTransferFile(currentProfile)
        assertEquals(0, exportedAfterRemoval.optJSONArray("panels")?.length() ?: 0)
        assertEquals("left", exportedAfterRemoval.getJSONObject("appearance").getString("railPosition"))

        // 7. Undo while server is offline (503) -> old cache was cleared, both panels show Unavailable, right rail restored.
        server.mode = "offline"
        undoFromProfileToHome(currentProfile, currentHome)
        profile = null
        waitOnUi("Undo with offline server must show 2 Unavailable panels without stale cache") {
            val texts = collectVisibleTexts(currentHome.surface)
            texts.count { it == "Unavailable" } == 2 && texts.none { "Sample planning session" in it }
        }
        assertPlacement(currentHome.surface, side = "right", placement = "rail")

        // 8. Left-rail + List + panelPlacement=rail -> Apply -> Restart -> live panels + left-rail D-pad nav.
        profile = openProfileFromHome(currentHome)
        currentProfile = checkNotNull(profile)
        val leftList = buildPanelProfile(server, railPosition = "left", layout = "list", panelPlacement = "rail")
        writeImportFile(leftList.toString(2))
        openPreviewTransfer(currentProfile, "left list panel review") { texts ->
            texts.any { server.url("/agenda.json") in it }
        }
        server.mode = "live"
        applyFromReviewDialog(currentProfile, currentHome)
        profile = null

        waitOnUi("Left-list live panels did not render") {
            "Sample planning session" in collectVisibleTexts(currentHome.surface)
        }
        home = openFreshHome(previous = currentHome)
        currentHome = checkNotNull(home)
        waitOnUi("Left-list live panels did not render after restart") {
            "Sample planning session" in collectVisibleTexts(currentHome.surface)
        }
        assertPlacement(currentHome.surface, side = "left", placement = "rail")

        // Left-rail list D-pad navigation check.
        injectKey(KeyEvent.KEYCODE_DPAD_RIGHT)
        waitOnUi("RIGHT from left rail did not focus A") { focusedContentDesc(currentHome.surface) == LABEL_A }
        injectKey(KeyEvent.KEYCODE_DPAD_DOWN)
        waitOnUi("DOWN from A did not focus B") { focusedContentDesc(currentHome.surface) == LABEL_B }
        injectKey(KeyEvent.KEYCODE_DPAD_LEFT)
        waitOnUi("LEFT from list did not focus Device settings") { focusedContentDesc(currentHome.surface) == SETTINGS_ROW }
        injectKey(KeyEvent.KEYCODE_DPAD_DOWN)
        waitOnUi("DOWN did not focus All apps") { focusedContentDesc(currentHome.surface) == ALL_APPS_ROW }
        injectKey(KeyEvent.KEYCODE_DPAD_DOWN)
        waitOnUi("DOWN did not focus Layout profile") { focusedContentDesc(currentHome.surface) == PROFILE_ROW }
        injectKey(KeyEvent.KEYCODE_DPAD_DOWN)
        waitOnUi("DOWN at bottom of left rail must stay on Layout profile") {
            focusedContentDesc(currentHome.surface) == PROFILE_ROW
        }
        injectKey(KeyEvent.KEYCODE_DPAD_RIGHT)
        waitOnUi("RIGHT from Layout profile must restore last focused app B") {
            focusedContentDesc(currentHome.surface) == LABEL_B
        }
        injectKey(KeyEvent.KEYCODE_DPAD_UP)
        waitOnUi("UP from B did not focus A") { focusedContentDesc(currentHome.surface) == LABEL_A }

        // 9. Export confirms panelPlacement=rail; omitting panelPlacement previews "Panels: In rail -> Top" with Top geometry.
        profile = openProfileFromHome(currentHome)
        currentProfile = checkNotNull(profile)
        assertEquals("rail", exportTransferFile(currentProfile).getJSONObject("appearance").getString("panelPlacement"))

        val omittedPlacement = buildPanelProfile(server, railPosition = "left", layout = "list", panelPlacement = null)
        writeImportFile(omittedPlacement.toString(2))
        val topReviewDlg = openPreviewTransfer(currentProfile, "omitted placement defaults to Top") { texts ->
            texts.any { "Panels: In rail -> Top" in it }
        }
        injectKey(KeyEvent.KEYCODE_DPAD_LEFT)
        waitOnUi("See on Home not focused for Top placement") {
            focusedDialogButtonText(topReviewDlg).equals("See on Home", ignoreCase = true)
        }
        injectKey(KeyEvent.KEYCODE_DPAD_CENTER)
        waitOnUi("Top placement See on Home preview did not open with A focused") {
            val dlg = currentProfile.activeHomePreviewDialog
            dlg != null &&
                dlg.isShowing &&
                dlg.window?.decorView?.hasWindowFocus() == true &&
                focusedContentDesc(dlg.window!!.decorView) == LABEL_A
        }
        val topPreviewDlg = checkNotNull(currentProfile.activeHomePreviewDialog)
        assertPlacement(topPreviewDlg.window!!.decorView, side = "left", placement = "top")

        injectKey(KeyEvent.KEYCODE_BACK)
        waitOnUi("Back from Top preview did not return to review") {
            currentProfile.activeHomePreviewDialog == null &&
                topReviewDlg.isShowing &&
                focusedDialogButtonText(topReviewDlg).equals("See on Home", ignoreCase = true)
        }
        injectKey(KeyEvent.KEYCODE_DPAD_RIGHT)
        waitOnUi("RIGHT did not focus Cancel") {
            focusedDialogButtonText(topReviewDlg).equals("Cancel", ignoreCase = true)
        }
        injectKey(KeyEvent.KEYCODE_DPAD_CENTER)
        waitOnUi("Cancel did not return to ProfileScreen") {
            currentProfile.activeReviewDialog == null && currentProfile.hasWindowFocus()
        }
        injectKey(KeyEvent.KEYCODE_BACK)
        waitOnUi("Back from ProfileScreen did not return to Home with Layout profile focused") {
            (currentProfile.isFinishing || currentProfile.isDestroyed) &&
                currentHome.hasWindowFocus() &&
                focusedContentDesc(currentHome.surface) == PROFILE_ROW
        }
        profile = null
        assertTrue("Panel requests must only target agenda/chips", server.requests.all { it == "/agenda.json" || it == "/chips.json" })
    }
}
