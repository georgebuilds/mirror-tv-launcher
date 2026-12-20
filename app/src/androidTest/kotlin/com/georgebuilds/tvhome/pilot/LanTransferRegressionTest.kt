package com.georgebuilds.tvhome.pilot

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import com.georgebuilds.tvhome.core.AmbientConfig
import com.georgebuilds.tvhome.core.DeviceIdentity
import com.georgebuilds.tvhome.core.DeviceMatch
import com.georgebuilds.tvhome.core.DeviceOverlay
import com.georgebuilds.tvhome.core.EditorEntry
import com.georgebuilds.tvhome.core.EditorEntryKind
import com.georgebuilds.tvhome.core.EditorModel
import com.georgebuilds.tvhome.core.FleetDocument
import com.georgebuilds.tvhome.core.HomeAppearance
import com.georgebuilds.tvhome.core.HomeColorMode
import com.georgebuilds.tvhome.core.HomeLayout
import com.georgebuilds.tvhome.core.HomeProfile
import com.georgebuilds.tvhome.core.HomeTheme
import com.georgebuilds.tvhome.core.ItemConfig
import com.georgebuilds.tvhome.core.LanCredentials
import com.georgebuilds.tvhome.core.LanTransferHttp
import com.georgebuilds.tvhome.core.LanTransferSession
import com.georgebuilds.tvhome.core.PanelPlacement
import com.georgebuilds.tvhome.core.ProfileImport
import com.georgebuilds.tvhome.core.ProfileMeta
import com.georgebuilds.tvhome.core.ProfilePatch
import com.georgebuilds.tvhome.core.QrCode
import com.georgebuilds.tvhome.core.RailPosition
import com.georgebuilds.tvhome.core.profilesync.GitBlob
import com.georgebuilds.tvhome.core.profilesync.GitHubSource
import com.georgebuilds.tvhome.core.profilesync.ProfileSyncReconciler
import com.georgebuilds.tvhome.core.profilesync.ProviderStep
import com.georgebuilds.tvhome.core.profilesync.ReconcileDecision
import com.georgebuilds.tvhome.core.profilesync.SyncHolds
import com.georgebuilds.tvhome.core.profilesync.SyncLedger
import com.georgebuilds.tvhome.core.profilesync.SyncSeal
import com.georgebuilds.tvhome.core.profilesync.Validators
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class LanTransferRegressionTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val creds = LanCredentials(
        token = "k9Xm2vQp8Lz4wR7nJ3cB1A",
        rawCode = "K7M4P9W2",
        formattedCode = "K7M4-P9W2",
    )
    private val storedProfile = HomeProfile(
        order = listOf("example.tv/example.tv.First", "example.tv/example.tv.Second"),
        appearance = HomeAppearance(HomeTheme.LUMEN, HomeColorMode.DARK, HomeLayout.GRID),
        hidden = setOf("example.tv/example.tv.Second"),
    )
    private val webTokens = HomePalette.of(storedProfile.appearance).toWebThemeTokens(storedProfile.appearance)
    private val sampleModel = EditorModel(
        entries = listOf(EditorEntry("example.tv/example.tv.First", "First", "First", EditorEntryKind.APP)),
        baseJson = LayoutProfile.encode(storedProfile).toString(Charsets.UTF_8),
        palettes = mapOf("lumen-dark" to webTokens),
    )

    private class RecordingListener : LanTransferServer.Listener {
        val downloads = AtomicInteger(0)
        val downloadsLatch = CountDownLatch(2)
        val validationError = AtomicReference<String?>(null)
        val received = AtomicReference<ProfileImport?>(null)
        val receivedFromEditor = AtomicReference<Boolean?>(null)
        val receivedLatch = CountDownLatch(1)
        val syncReceived = AtomicReference<PendingProfileSyncSave?>(null)
        val syncReceivedLatch = CountDownLatch(1)
        val lockedLatch = CountDownLatch(1)
        val stoppedLatch = CountDownLatch(1)
        val editors = AtomicInteger(0)

        override fun onEditorsChanged(count: Int) {
            editors.set(count)
        }

        override fun onDownloaded(count: Int) {
            downloads.set(count)
            downloadsLatch.countDown()
        }

        override fun onValidationError(reason: String) {
            validationError.set(reason)
        }

        override fun onProfileReceived(imported: ProfileImport, fromEditor: Boolean) {
            receivedFromEditor.set(fromEditor)
            received.set(imported)
            receivedLatch.countDown()
        }

        override fun onProfileSyncReceived(pending: PendingProfileSyncSave) {
            syncReceived.set(pending)
            syncReceivedLatch.countDown()
        }

        override fun onLocked() {
            lockedLatch.countDown()
        }

        override fun onStopped() {
            stoppedLatch.countDown()
        }
    }

    private fun assertSocketClosed(port: Int, message: String) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
        var refused = false
        while (System.nanoTime() < deadline) {
            try {
                Socket("127.0.0.1", port).close()
                Thread.sleep(50)
            } catch (_: ConnectException) {
                refused = true
                break
            }
        }
        assertTrue(message, refused)
    }

    private fun startLoopbackServer(
        listener: LanTransferServer.Listener,
        ttlMs: Long = LanTransferSession.DEFAULT_TTL_MS,
        editorModel: () -> EditorModel = { sampleModel },
        exportProfile: () -> ByteArray = { LayoutProfile.encode(storedProfile) },
        parseProfile: (ByteArray) -> ProfileImport = { LayoutProfile.read(ByteArrayInputStream(it)) },
    ): LanTransferServer = LanTransferServer(
        bindAddress = LanTransferServer.IPV4_LOOPBACK,
        credentials = creds,
        webTokens = webTokens,
        enableDebugLoopbackBridge = true,
        exportProfile = exportProfile,
        parseProfile = parseProfile,
        editorModel = editorModel,
        listener = listener,
        ttlMs = ttlMs,
    ).apply { start() }

    /** [from] is another loopback address, which the TV counts as another phone. */
    private fun rawExchange(port: Int, rawRequest: String, from: String = "127.0.0.1"): String {
        Socket().use { socket ->
            socket.bind(InetSocketAddress(from, 0))
            socket.connect(InetSocketAddress("127.0.0.1", port), 5_000)
            socket.soTimeout = 5_000
            socket.getOutputStream().write(rawRequest.toByteArray(Charsets.UTF_8))
            socket.getOutputStream().flush()
            val out = ByteArrayOutputStream()
            val buf = ByteArray(4096)
            val input = socket.getInputStream()
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
            }
            return out.toString("UTF-8")
        }
    }

    private fun httpGet(url: String, headers: Map<String, String> = emptyMap()): Pair<Int, Pair<Map<String, List<String>>, String>> {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = false
            connectTimeout = 5_000
            readTimeout = 5_000
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        val code = conn.responseCode
        val stream = if (code < 400) conn.inputStream else conn.errorStream
        val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
        val respHeaders = conn.headerFields.entries
            .filter { it.key != null }
            .associate { it.key.lowercase(Locale.US) to it.value }
        conn.disconnect()
        return code to (respHeaders to body)
    }

    private fun httpPost(
        url: String,
        body: String,
        contentType: String,
        headers: Map<String, String> = emptyMap(),
        readTimeoutMillis: Int = 5_000,
    ): Pair<Int, Pair<Map<String, List<String>>, String>> {
        val payload = body.toByteArray(Charsets.UTF_8)
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            instanceFollowRedirects = false
            connectTimeout = 5_000
            readTimeout = readTimeoutMillis
            setRequestProperty("Content-Type", contentType)
            setFixedLengthStreamingMode(payload.size)
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        conn.outputStream.use { it.write(payload) }
        val code = conn.responseCode
        val stream = if (code < 400) conn.inputStream else conn.errorStream
        val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
        val respHeaders = conn.headerFields.entries
            .filter { it.key != null }
            .associate { it.key.lowercase(Locale.US) to it.value }
        conn.disconnect()
        return code to (respHeaders to text)
    }

    @Test
    fun releaseModeRejectsLoopbackBindAddress() {
        try {
            LanTransferServer(
                bindAddress = LanTransferServer.IPV4_LOOPBACK,
                credentials = creds,
                webTokens = webTokens,
                enableDebugLoopbackBridge = false,
                exportProfile = { LayoutProfile.encode(storedProfile) },
                parseProfile = { LayoutProfile.read(ByteArrayInputStream(it)) },
                editorModel = { sampleModel },
                listener = RecordingListener(),
            ).close()
            fail("Expected release mode to reject loopback binding")
        } catch (_: IllegalArgumentException) {
            // Expected.
        }
    }

    @Test
    fun servesHardenedPagesExportsValidatesAndClosesAfterHandoff() {
        val listener = RecordingListener()
        val server = startLoopbackServer(listener)
        try {
            val base = "http://127.0.0.1:${server.port}"

            // 1. GET / returns hardened HTML with zero profile data.
            val (rootCode, rootPair) = httpGet("$base/")
            val (rootHeaders, rootBody) = rootPair
            assertEquals(200, rootCode)
            assertTrue(rootHeaders["cache-control"]?.contains("no-store") == true)
            assertTrue(rootHeaders["x-frame-options"]?.contains("DENY") == true)
            assertTrue(rootHeaders["content-security-policy"]?.contains(LanTransferHttp.HTML_CSP) == true)
            assertNull(rootHeaders["access-control-allow-origin"])
            assertTrue(rootBody.contains("action=\"/unlock\""))
            assertFalse(rootBody.contains("example.tv.First"))

            // 2. POST /unlock redirects to /t/<token>, and GET /t/<token> serves helper page.
            val (unlockCode, unlockPair) = httpPost(
                "$base/unlock",
                "code=${creds.formattedCode}",
                "application/x-www-form-urlencoded",
            )
            assertEquals(303, unlockCode)
            assertEquals("/t/${creds.token}", unlockPair.first["location"]?.firstOrNull())

            val (helperCode, helperPair) = httpGet("$base/t/${creds.token}")
            assertEquals(200, helperCode)
            assertTrue(helperPair.second.contains("/t/${creds.token}/profile.json"))

            // 3. GET via both token URL and X-Mirror-Code returns exact encoded LayoutProfile JSON.
            val expectedJson = LayoutProfile.encode(storedProfile).toString(Charsets.UTF_8)
            val (dlTokenCode, dlTokenPair) = httpGet("$base/t/${creds.token}/profile.json")
            assertEquals(200, dlTokenCode)
            assertEquals(expectedJson, dlTokenPair.second)
            val (dlCodeStatus, dlCodePair) = httpGet("$base/profile.json", mapOf("X-Mirror-Code" to creds.formattedCode))
            assertEquals(200, dlCodeStatus)
            assertEquals(expectedJson, dlCodePair.second)
            assertTrue(listener.downloadsLatch.await(5, TimeUnit.SECONDS))
            assertEquals(2, listener.downloads.get())

            // 4. Reject bad Host, bad Origin, bad X-Mirror-Code, bad Content-Type, and oversized Content-Length.
            val badHostResp = rawExchange(
                server.port,
                "GET / HTTP/1.1\r\nHost: evil.example:${server.port}\r\n\r\n",
            )
            assertTrue(badHostResp, badHostResp.startsWith("HTTP/1.1 403 Forbidden\r\n"))

            val badOriginResp = rawExchange(
                server.port,
                "POST /profile.json HTTP/1.1\r\n" +
                    "Host: 127.0.0.1:${server.port}\r\n" +
                    "Origin: http://evil.example\r\n" +
                    "X-Mirror-Code: ${creds.formattedCode}\r\n" +
                    "Content-Type: application/json\r\n" +
                    "Content-Length: 2\r\n\r\n{}",
            )
            assertTrue(badOriginResp, badOriginResp.startsWith("HTTP/1.1 403 Forbidden\r\n"))

            val (badCodeStatus, _) = httpGet("$base/profile.json", mapOf("X-Mirror-Code" to "2222-2222"))
            assertEquals(403, badCodeStatus)

            val (badTypeStatus, _) = httpPost(
                "$base/profile.json",
                "{}",
                "text/plain",
                mapOf("X-Mirror-Code" to creds.formattedCode),
            )
            assertEquals(415, badTypeStatus)

            val oversizedResp = rawExchange(
                server.port,
                "POST /profile.json HTTP/1.1\r\n" +
                    "Host: 127.0.0.1:${server.port}\r\n" +
                    "X-Mirror-Code: ${creds.formattedCode}\r\n" +
                    "Content-Type: application/json\r\n" +
                    "Content-Length: ${LanTransferHttp.MAX_PROFILE_BODY_BYTES + 1}\r\n\r\n",
            )
            assertTrue(oversizedResp, oversizedResp.startsWith("HTTP/1.1 413 Payload Too Large\r\n"))

            // 5. Malformed JSON payloads return 400 and keep the session open for retry.
            for (badJson in listOf(
                """{"version":2,"home":{"order":[]}}""",
                """{"version":1,"home":{"order":["example.tv/example.tv.First","example.tv/example.tv.First"]}}""",
                """{"ver\sion":1,"home":{"order":[]}}""",
            )) {
                val (errStatus, errPair) = httpPost(
                    "$base/profile.json",
                    badJson,
                    "application/json",
                    mapOf("X-Mirror-Code" to creds.formattedCode),
                )
                assertEquals(400, errStatus)
                val obj = JSONObject(errPair.second)
                assertFalse(obj.getBoolean("ok"))
                assertTrue(obj.getString("error").isNotBlank())
                assertNotNull(listener.validationError.get())
            }

            // 6. Valid POST triggers handoff (preserving unified v1 home.hidden field) and closes the listening socket immediately.
            val editedJson = """{"version":1,"home":{"order":["example.tv/example.tv.Second","example.tv/example.tv.First"],"hidden":["example.tv/example.tv.First"]},"appearance":{"theme":"hearth","colorMode":"light","layout":"list"}}"""
            val (okStatus, okPair) = httpPost(
                "$base/t/${creds.token}/profile.json",
                editedJson,
                "application/json",
            )
            assertEquals(200, okStatus)
            assertTrue(JSONObject(okPair.second).getBoolean("ok"))
            assertTrue(listener.receivedLatch.await(5, TimeUnit.SECONDS))
            val imported = checkNotNull(listener.received.get())
            assertEquals("A file upload is never a phone edit", false, listener.receivedFromEditor.get())
            assertEquals(HomeTheme.HEARTH, imported.appearance?.theme)
            assertEquals(HomeColorMode.LIGHT, imported.appearance?.colorMode)
            assertEquals(HomeLayout.LIST, imported.appearance?.layout)
            assertEquals(listOf("example.tv/example.tv.Second", "example.tv/example.tv.First"), imported.order)
            assertEquals(listOf("example.tv/example.tv.First"), imported.hidden)

            // Follow-up connect must fail with ConnectException.
            assertSocketClosed(server.port, "Expected ConnectException after valid handoff")
        } finally {
            server.close()
        }
    }

    @Test
    fun concurrentValidUploadsAllowOnlyOneWinnerAndReturn409ToRacer() {
        val listener = RecordingListener()
        val bothParsing = CountDownLatch(2)
        val firstMayFinish = CountDownLatch(1)
        val secondMayFinish = CountDownLatch(1)
        val parseCounter = AtomicInteger(0)

        val server = startLoopbackServer(listener) { bytes ->
            val ticket = parseCounter.incrementAndGet()
            val parsed = LayoutProfile.read(ByteArrayInputStream(bytes))
            bothParsing.countDown()
            assertTrue(bothParsing.await(5, TimeUnit.SECONDS))
            if (ticket == 1) {
                assertTrue(firstMayFinish.await(5, TimeUnit.SECONDS))
            } else {
                assertTrue(secondMayFinish.await(5, TimeUnit.SECONDS))
            }
            parsed
        }
        val pool = Executors.newFixedThreadPool(2)
        try {
            val url = "http://127.0.0.1:${server.port}/t/${creds.token}/profile.json"
            val payload = """{"version":1,"home":{"order":[]},"appearance":{"theme":"glade","colorMode":"dark","layout":"grid"}}"""
            val f1 = pool.submit<Int> { httpPost(url, payload, "application/json").first }
            val f2 = pool.submit<Int> { httpPost(url, payload, "application/json").first }

            assertTrue(bothParsing.await(5, TimeUnit.SECONDS))
            firstMayFinish.countDown()
            assertTrue(listener.receivedLatch.await(5, TimeUnit.SECONDS))
            secondMayFinish.countDown()

            val statuses = setOf(f1.get(5, TimeUnit.SECONDS), f2.get(5, TimeUnit.SECONDS))
            assertEquals(setOf(200, 409), statuses)
        } finally {
            pool.shutdownNow()
            server.close()
        }
    }

    @Test
    fun locksAndClosesSocketAfterFiveInvalidCodeAttempts() {
        val listener = RecordingListener()
        val server = startLoopbackServer(listener)
        try {
            val url = "http://127.0.0.1:${server.port}/profile.json"
            repeat(4) {
                val (status, _) = httpGet(url, mapOf("X-Mirror-Code" to "2222-2222"))
                assertEquals(403, status)
            }
            val (fifthStatus, _) = httpGet(url, mapOf("X-Mirror-Code" to "2222-2222"))
            assertEquals(429, fifthStatus)
            assertTrue(listener.lockedLatch.await(5, TimeUnit.SECONDS))

            assertSocketClosed(server.port, "Expected ConnectException after 5-strike lockout")
        } finally {
            server.close()
        }
    }

    @Test
    fun qrCodeViewRendersWhiteQuietZoneCornersAndBlackFinderModules() {
        val matrix = QrCode.encodeByteModeM("http://192.168.1.42:49152/t/${creds.token}")
        val sizePx = (matrix.size + QrCodeView.QUIET_ZONE_MODULES * 2) * 8 // Exact 8px/module = 328px.
        val view = QrCodeView(context).apply { this.matrix = matrix }
        view.measure(
            View.MeasureSpec.makeMeasureSpec(sizePx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(sizePx, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, sizePx, sizePx)

        for (mode in HomeColorMode.entries) {
            val bg = HomePalette.of(HomeTheme.LUMEN, mode).background
            val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.drawColor(bg)
            view.draw(canvas)

            // 4-module quiet zone interior near all 4 corners must be pure white (#FFFFFF).
            val quietSample = 16
            assertEquals(Color.WHITE, bitmap.getPixel(quietSample, quietSample))
            assertEquals(Color.WHITE, bitmap.getPixel(sizePx - quietSample, quietSample))
            assertEquals(Color.WHITE, bitmap.getPixel(quietSample, sizePx - quietSample))
            assertEquals(Color.WHITE, bitmap.getPixel(sizePx - quietSample, sizePx - quietSample))

            // Module (0, 0) and finder center (3, 3) must be pure black (#000000); (1, 1) white.
            val origin = QrCodeView.QUIET_ZONE_MODULES * 8
            assertEquals(Color.BLACK, bitmap.getPixel(origin + 4, origin + 4))
            assertEquals(Color.BLACK, bitmap.getPixel(origin + 3 * 8 + 4, origin + 3 * 8 + 4))
            assertEquals(Color.WHITE, bitmap.getPixel(origin + 8 + 4, origin + 8 + 4))
            bitmap.recycle()
        }
    }

    @Test
    fun terminalHandoffAndLockoutStillNotifyAndShutDownWhenPeerResetsConnection() {
        val handoffListener = RecordingListener()
        val handoffParsing = CountDownLatch(1)
        val allowHandoffFinish = CountDownLatch(1)
        val handoffServer = startLoopbackServer(handoffListener) { bytes ->
            val parsed = LayoutProfile.read(ByteArrayInputStream(bytes))
            handoffParsing.countDown()
            assertTrue(allowHandoffFinish.await(5, TimeUnit.SECONDS))
            parsed
        }
        try {
            val payload = """{"version":1,"home":{"order":[]},"appearance":{"theme":"hearth","colorMode":"light","layout":"list"}}"""
            val raw = "POST /t/${creds.token}/profile.json HTTP/1.1\r\n" +
                "Host: 127.0.0.1:${handoffServer.port}\r\n" +
                "Content-Type: application/json\r\n" +
                "Content-Length: ${payload.toByteArray(Charsets.UTF_8).size}\r\n\r\n" +
                payload
            Socket("127.0.0.1", handoffServer.port).use { socket ->
                socket.setSoLinger(true, 0)
                socket.getOutputStream().write(raw.toByteArray(Charsets.UTF_8))
                socket.getOutputStream().flush()
                assertTrue(handoffParsing.await(5, TimeUnit.SECONDS))
            }
            allowHandoffFinish.countDown()
            assertTrue("Expected onProfileReceived even after peer TCP reset", handoffListener.receivedLatch.await(5, TimeUnit.SECONDS))
            assertSocketClosed(handoffServer.port, "Expected closed socket after reset handoff")
        } finally {
            handoffServer.close()
        }

        val expiryListener = RecordingListener()
        val expiryServer = LanTransferServer(
            bindAddress = LanTransferServer.IPV4_LOOPBACK,
            credentials = creds,
            webTokens = webTokens,
            enableDebugLoopbackBridge = true,
            exportProfile = { LayoutProfile.encode(storedProfile) },
            parseProfile = { LayoutProfile.read(ByteArrayInputStream(it)) },
            editorModel = { sampleModel },
            listener = expiryListener,
            ttlMs = 150L,
        ).apply { start() }
        try {
            assertTrue("Expected accept-loop expiry to notify onStopped", expiryListener.stoppedLatch.await(5, TimeUnit.SECONDS))
            assertSocketClosed(expiryServer.port, "Expected closed socket after accept-loop expiry")
        } finally {
            expiryServer.close()
        }
    }

    @Test
    fun bindSocketsClosesDiscardedPrimarySocketOnBridgeRetryAndFailure() {
        val lanIp = InetAddress.getByAddress(byteArrayOf(10, 0, 2, 15)) as Inet4Address
        val openedMainSockets = mutableListOf<ServerSocket>()
        var attempts = 0
        val (primary, bridge) = LanTransferServer.bindSockets(
            ipv4 = lanIp,
            isLoopback = false,
            enableDebugLoopbackBridge = true,
        ) { addr, port ->
            if (addr == lanIp) {
                attempts++
                ServerSocket(0).also { openedMainSockets += it }
            } else {
                if (attempts == 1) throw IOException("Simulated bridge port collision on port $port")
                ServerSocket(0)
            }
        }
        try {
            assertEquals(2, openedMainSockets.size)
            assertTrue("First discarded primary socket must be closed", openedMainSockets[0].isClosed)
            assertFalse("Winning primary socket must stay open", primary.isClosed)
            assertNotNull(bridge)
            assertFalse(checkNotNull(bridge).isClosed)
        } finally {
            primary.close()
            bridge?.close()
            openedMainSockets.forEach { runCatching { it.close() } }
        }

        val leakedOnFailure = mutableListOf<ServerSocket>()
        var failAttempts = 0
        try {
            LanTransferServer.bindSockets(
                ipv4 = lanIp,
                isLoopback = false,
                enableDebugLoopbackBridge = true,
            ) { addr, _ ->
                if (addr == lanIp) {
                    failAttempts++
                    if (failAttempts == 1) ServerSocket(0).also { leakedOnFailure += it }
                    else throw IOException("Simulated second bind failure")
                } else {
                    throw IOException("Simulated bridge collision")
                }
            }
            fail("Expected IOException from second primary bind")
        } catch (_: IOException) {
            assertEquals(1, leakedOnFailure.size)
            assertTrue("Primary socket must be closed when retry throws IOException", leakedOnFailure[0].isClosed)
        }
    }

    @Test
    fun abortedDialogStartClosesServerWithoutUsingShutdownActivityExecutor() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val activity = instrumentation.startActivitySync(
            Intent(context, ProfileScreen::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as ProfileScreen
        val exec = Executors.newSingleThreadExecutor()
        val workerFinished = CountDownLatch(1)
        try {
            instrumentation.runOnMainSync {
                val dialog = LanTransferDialog(
                    activity = activity,
                    appearance = storedProfile.appearance,
                    enableDebugLoopbackBridge = true,
                    io = Executor { task ->
                        exec.execute {
                            try {
                                task.run()
                            } finally {
                                workerFinished.countDown()
                            }
                        }
                    },
                    exportProfile = { LayoutProfile.encode(storedProfile) },
                    parseProfile = { LayoutProfile.read(ByteArrayInputStream(it)) },
                    editorModel = { sampleModel },
                    onProfileReceived = { _, _ -> },
                    onClosed = {},
                )
                dialog.show()
                assertTrue("startSession worker did not finish", workerFinished.await(10, TimeUnit.SECONDS))
                dialog.stopAndDismiss()
                exec.shutdown()
            }
            instrumentation.waitForIdleSync()
        } finally {
            exec.shutdownNow()
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun concurrentInvalidUploadRacingWithValidHandoffDoesNotPreemptProfileDelivery() {
        val listener = RecordingListener()
        val bothParsing = CountDownLatch(2)
        val allowInvalidThrow = CountDownLatch(1)

        val server = startLoopbackServer(listener) { bytes ->
            val raw = bytes.toString(Charsets.UTF_8)
            bothParsing.countDown()
            assertTrue(bothParsing.await(5, TimeUnit.SECONDS))
            if ("\"version\":2" in raw) {
                assertTrue(allowInvalidThrow.await(5, TimeUnit.SECONDS))
            }
            LayoutProfile.read(ByteArrayInputStream(bytes))
        }
        val pool = Executors.newFixedThreadPool(2)
        try {
            val url = "http://127.0.0.1:${server.port}/t/${creds.token}/profile.json"
            val validPayload = """{"version":1,"home":{"order":[]},"appearance":{"theme":"glade","colorMode":"dark","layout":"grid"}}"""
            val invalidPayload = """{"version":2,"home":{"order":[]}}"""

            val validFuture = pool.submit<Int> { httpPost(url, validPayload, "application/json").first }
            val invalidFuture = pool.submit<Int> { httpPost(url, invalidPayload, "application/json").first }

            assertTrue(bothParsing.await(5, TimeUnit.SECONDS))
            assertTrue("Valid upload must deliver onProfileReceived", listener.receivedLatch.await(5, TimeUnit.SECONDS))
            allowInvalidThrow.countDown()

            assertEquals(200, validFuture.get(5, TimeUnit.SECONDS))
            assertEquals(409, invalidFuture.get(5, TimeUnit.SECONDS))
            assertNull("Raced invalid upload must not emit onValidationError after HANDOFF", listener.validationError.get())
            assertEquals("Raced invalid upload must not invoke onStopped after HANDOFF", 1L, listener.stoppedLatch.count)
        } finally {
            pool.shutdownNow()
            server.close()
        }
    }

    @Test
    fun servesTheEditorCountsPhonesAndKeepsTheSessionAliveForIt() {
        val listener = RecordingListener()
        // A short first window shows that loading the editor restarts it.
        val server = startLoopbackServer(listener, ttlMs = 2_000L)
        try {
            val base = "http://127.0.0.1:${server.port}/t/${creds.token}"

            // The page inlines the editor sources, which have to load from the APK at run time.
            val (pageStatus, pagePair) = httpGet(base)
            assertEquals(200, pageStatus)
            assertTrue(pagePair.second.contains("MirrorEditorView.start"))
            assertTrue(pagePair.second.contains("root.MirrorEditorModel = factory()"))

            val (modelStatus, modelPair) = httpGet("$base/editor.json")
            assertEquals(200, modelStatus)
            assertNull(modelPair.first["access-control-allow-origin"])
            val model = JSONObject(modelPair.second)
            assertEquals("First", model.getJSONArray("entries").getJSONObject(0).getString("tvName"))
            assertEquals(6, model.getJSONObject("limits").getInt("pageSize"))
            assertTrue(model.isNull("carried"))
            assertEquals(1, model.getJSONObject("session").getInt("devices"))
            assertEquals(1, listener.editors.get())
            val draft = model.getJSONObject("base")
            assertEquals(listOf("example.tv/example.tv.Second"), LayoutProfile.read(ByteArrayInputStream(draft.toString().toByteArray())).hidden)

            SystemClock.sleep(2_500L)
            val (aliveStatus, alivePair) = httpPost("$base/keepalive", "", "text/plain")
            assertEquals(200, aliveStatus)
            val alive = JSONObject(alivePair.second)
            assertTrue(alive.getLong("remainingMs") in 290_000L..300_000L)
            assertTrue(alive.getLong("capMs") in 1_100_000L..1_200_000L)
            assertEquals(1, alive.getInt("devices"))

            // What the editor sends back goes through the unchanged upload route and validator. The
            // Look and Screen rest tabs add the two optional fields only when they leave the default.
            val plain = LayoutProfile.read(ByteArrayInputStream(draft.toString().toByteArray()))
            assertEquals(PanelPlacement.TOP, plain.appearance.panelPlacement)
            assertEquals(AmbientConfig.DEFAULT, plain.screenRest)
            draft.put(
                "appearance",
                JSONObject()
                    .put("theme", "hearth")
                    .put("colorMode", "light")
                    .put("layout", "list")
                    .put("railPosition", "right")
                    .put("panelPlacement", "rail"),
            )
            draft.put("screenRest", JSONObject().put("idleMinutes", 10).put("showClock", true).put("showPanels", false))
            draft.put("items", JSONObject().put("example.tv/example.tv.First", JSONObject().put("label", "Films")))
            val (sendStatus, _) = httpPost(
                "$base/profile.json",
                draft.toString(),
                "application/json",
                mapOf(LanTransferHttp.EDITOR_SEND_HEADER to "1"),
            )
            assertEquals(200, sendStatus)
            assertTrue(listener.receivedLatch.await(5, TimeUnit.SECONDS))
            assertEquals(true, listener.receivedFromEditor.get())
            val received = checkNotNull(listener.received.get())
            assertEquals("Films", received.items["example.tv/example.tv.First"]?.label)
            assertEquals(
                HomeAppearance(HomeTheme.HEARTH, HomeColorMode.LIGHT, HomeLayout.LIST, RailPosition.RIGHT, PanelPlacement.RAIL),
                received.appearance,
            )
            assertEquals(AmbientConfig(idleMinutes = 10, showClock = true, showPanels = false), received.screenRest)
        } finally {
            server.close()
        }
    }

    @Test
    fun countsASecondPhoneAndLetsOnlyTheFirstSendReachTheTv() {
        val listener = RecordingListener()
        val server = startLoopbackServer(listener)
        try {
            val path = "/t/${creds.token}"
            val base = "http://127.0.0.1:${server.port}$path"
            val first = JSONObject(httpGet("$base/editor.json").second.second)
            assertEquals(1, first.getJSONObject("session").getInt("devices"))

            val second = rawExchange(
                server.port,
                "GET $path/editor.json HTTP/1.1\r\nHost: 127.0.0.1:${server.port}\r\n\r\n",
                from = "127.0.0.2",
            )
            assertTrue(second, second.startsWith("HTTP/1.1 200"))
            assertEquals(2, JSONObject(second.substringAfter("\r\n\r\n")).getJSONObject("session").getInt("devices"))
            assertEquals(2, listener.editors.get())
            // The phone that loaded first learns of the second from its next keepalive.
            val (_, alive) = httpPost("$base/keepalive", "", "text/plain")
            assertEquals(2, JSONObject(alive.second).getInt("devices"))

            val (sendStatus, _) = httpPost("$base/profile.json", first.getJSONObject("base").toString(), "application/json")
            assertEquals(200, sendStatus)
            assertTrue(listener.receivedLatch.await(5, TimeUnit.SECONDS))
            assertSocketClosed(server.port, "The first send should close the session for the other phone")
        } finally {
            server.close()
        }
    }

    @Test
    fun aFailureToReadHomeAnswersAnErrorAndKeepsTheSessionOpen() {
        val listener = RecordingListener()
        val server = startLoopbackServer(listener, editorModel = { throw IllegalStateException("No catalog.") })
        try {
            val base = "http://127.0.0.1:${server.port}/t/${creds.token}"
            val (status, _) = httpGet("$base/editor.json")
            assertEquals(500, status)
            assertEquals(0, listener.editors.get())
            assertEquals(200, httpGet("$base/profile.json").first)
        } finally {
            server.close()
        }
    }

    @Test
    fun aFailureToExportHomeAnswersAnErrorWithoutCountingADownload() {
        val listener = RecordingListener()
        val server = startLoopbackServer(listener, exportProfile = { throw IllegalStateException("No storage.") })
        try {
            val base = "http://127.0.0.1:${server.port}"
            // More failures than worker threads, so a lost worker would leave the last request unanswered.
            repeat(3) {
                val (status, pair) = httpGet("$base/t/${creds.token}/profile.json")
                assertEquals(500, status)
                assertTrue(pair.second, pair.second.contains("Could not read Home."))
            }
            assertEquals(500, httpGet("$base/profile.json", mapOf("X-Mirror-Code" to creds.formattedCode)).first)
            assertEquals(0, server.session.downloadedCount())
            assertEquals(0, listener.downloads.get())
            assertEquals(200, httpGet("$base/t/${creds.token}/editor.json").first)
        } finally {
            server.close()
        }
    }

    @Test
    fun cancellingThePreviewOfPhoneEditsKeepsThemAndSaysSo() {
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
            val opening = JourneyTestSupport.openPhoneEditorSession(screen).baseline
            instrumentation.runOnMainSync {
                screen.handleLanProfileReceived(
                    ProfileImport(order = emptyList(), appearance = HomeAppearance(HomeTheme.HEARTH)),
                    fromEditor = true,
                    openingEditor = opening,
                )
            }
            // Back has to reach the dialog, so wait until it has taken focus from the screen behind it.
            waitUi("The phone edits did not open Preview layout") {
                !screen.isBusy && screen.isReviewShowing && !screen.hasWindowFocus()
            }
            instrumentation.waitForIdleSync()
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            waitUi("Back did not cancel Preview layout") { !screen.isReviewShowing }
            waitUi("The status did not say the edits are kept") {
                screen.statusText == context.getString(R.string.profile_phone_edits_kept)
            }
        } finally {
            instrumentation.runOnMainSync { screen.finish() }
        }
    }

    @Test
    fun phoneEditsToAFleetTvKeepTheFleetFileAndACancelledFleetDraftKeepsItsFleetFields() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val officeOverlay = DeviceOverlay("office", DeviceMatch(tvName = "office"), ProfilePatch(theme = HomeTheme.GLADE))
        val denOverlay = DeviceOverlay("den", DeviceMatch(tvName = "den"), ProfilePatch(layout = HomeLayout.LIST))
        val fleetDoc = FleetDocument(
            schemaUrl = "https://georgebuilds.github.io/mirror-tv-launcher/schema/mirror-profile.v4.json",
            meta = ProfileMeta(name = "household", revision = "2026-12-18.1"),
            base = HomeProfile(),
            devices = listOf(officeOverlay, denOverlay),
        )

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

        fun openScreen(): ProfileScreen = (
            instrumentation.startActivitySync(
                Intent(context, ProfileScreen::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            ) as ProfileScreen
        ).also { screen -> waitUi("ProfileScreen did not finish initial load") { !screen.isBusy } }

        JourneyTestSupport.resetAppState()
        try {
            assertTrue(DeviceIdentityPrefs(context).setTvName("office"))
            val store = LayoutStore(context)
            assertEquals(LayoutStore.Result.SAVED, store.applyDocument(store.active(), fleetDoc))
            val shown = store.active()
            assertEquals(HomeTheme.GLADE, shown.appearance.theme)

            // Edit on your phone sends this TV's resolved profile back, here with Light mode.
            val edited = openScreen()
            try {
                val opening = JourneyTestSupport.openPhoneEditorSession(edited).baseline
                instrumentation.runOnMainSync {
                    edited.handleLanProfileReceived(
                        ProfileImport(appearance = shown.appearance.copy(colorMode = HomeColorMode.LIGHT)),
                        fromEditor = true,
                        openingEditor = opening,
                    )
                }
                waitUi("The phone edits did not open Preview layout") { !edited.isBusy && edited.isReviewShowing }
                instrumentation.runOnMainSync {
                    edited.activeReviewDialog!!.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick()
                }
                JourneyTestSupport.waitOffUi("Apply did not save the phone edits") {
                    store.active().appearance.colorMode == HomeColorMode.LIGHT
                }
            } finally {
                instrumentation.runOnMainSync { if (!edited.isFinishing) edited.finish() }
            }
            val saved = store.state().activeSlot.document
            assertEquals(fleetDoc.schemaUrl, saved.schemaUrl)
            assertEquals(fleetDoc.meta, saved.meta)
            assertEquals(listOf("office", "den"), saved.devices.map { it.id })
            assertEquals(denOverlay, saved.devices[1])
            assertNull("A colour-only phone edit must not pin the app order", saved.devices[0].set.order)
            assertEquals(HomeTheme.GLADE, store.active().appearance.theme)

            val stale = openScreen()
            try {
                val nextOpening = JourneyTestSupport.openPhoneEditorSession(stale).baseline
                instrumentation.runOnMainSync {
                    stale.handleLanProfileReceived(
                        ProfileImport(appearance = nextOpening.layout.active.appearance.copy(colorMode = HomeColorMode.DARK)),
                        fromEditor = true,
                        openingEditor = nextOpening,
                    )
                }
                waitUi("The phone edits did not open Preview layout") { !stale.isBusy && stale.isReviewShowing }
                val updated = saved.copy(meta = ProfileMeta(name = "same layout, new fleet revision"))
                assertEquals(LayoutStore.Result.SAVED, store.applyDocument(store.active(), updated))
                instrumentation.runOnMainSync {
                    stale.activeReviewDialog!!.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick()
                }
                waitUi("Apply should ask the phone to start from the updated profile") {
                    !stale.isBusy && !stale.isReviewShowing &&
                        stale.statusText == context.getString(R.string.profile_phone_layout_changed)
                }
                assertEquals(updated, store.state().activeSlot.document)
                assertEquals(nextOpening.layout.active, store.active())
            } finally {
                instrumentation.runOnMainSync { stale.finish() }
            }

            // A fleet file opened in the phone editor and then cancelled is kept whole.
            val cancelled = openScreen()
            try {
                val latestOpening = JourneyTestSupport.openPhoneEditorSession(cancelled).baseline
                instrumentation.runOnMainSync {
                    cancelled.handleLanProfileReceived(
                        ProfileImport(meta = fleetDoc.meta, devices = fleetDoc.devices),
                        fromEditor = true,
                        openingEditor = latestOpening,
                    )
                }
                waitUi("The fleet draft did not open Preview layout") {
                    !cancelled.isBusy && cancelled.isReviewShowing
                }
                instrumentation.runOnMainSync { cancelled.activeReviewDialog!!.cancel() }
                waitUi("Cancel did not keep the phone draft") { cancelled.keptPhoneDraftJson != null }
                var draft = ""
                instrumentation.runOnMainSync { draft = cancelled.keptPhoneDraftJson.orEmpty() }
                val kept = LayoutProfile.read(draft.byteInputStream())
                assertEquals(fleetDoc.meta, kept.meta)
                assertEquals(fleetDoc.devices, kept.devices)
            } finally {
                instrumentation.runOnMainSync { cancelled.finish() }
            }
        } finally {
            JourneyTestSupport.resetAppState()
        }
    }

    @Test
    fun cancelledPhoneDraftBelongsToItsOpeningIdentity() = withPhoneProfile { screen ->
        val store = LayoutStore(context)
        assertEquals(LayoutStore.Result.SAVED, store.applyTvName(store.active(), null, "office"))
        val session = JourneyTestSupport.openPhoneEditorSession(screen)
        val draft = LayoutProfile.read(session.model.baseJson.byteInputStream())
        val editorSend = draft.copy(appearance = draft.appearance.copy(colorMode = HomeColorMode.LIGHT))
        JourneyTestSupport.instrumentation.runOnMainSync {
            screen.handleLanProfileReceived(editorSend, fromEditor = true, openingEditor = session.baseline)
        }
        JourneyTestSupport.waitOnUi("Phone edit did not reach Preview layout") { !screen.isBusy && screen.isReviewShowing }
        JourneyTestSupport.instrumentation.runOnMainSync { screen.activeReviewDialog!!.cancel() }
        JourneyTestSupport.waitOnUi("The TV did not keep the cancelled draft") { screen.keptPhoneDraftJson != null }

        val sameTv = requireNotNull(JourneyTestSupport.openPhoneEditorSession(screen).model.carried)
        assertFalse(sameTv.tvChanged)
        val resumed = LayoutProfile.read(requireNotNull(sameTv.draftJson).byteInputStream())
        assertEquals(HomeColorMode.LIGHT, resumed.appearance.colorMode)

        val original = session.baseline.layout
        assertEquals(LayoutStore.Result.SAVED, store.applyTvName(original.active, "office", "den"))
        val renamed = store.state()
        assertEquals(original.active, renamed.active)
        assertEquals(original.activeSlot, renamed.activeSlot)
        assertEquals("den", renamed.identity.tvName)

        val otherTv = requireNotNull(JourneyTestSupport.openPhoneEditorSession(screen).model.carried)
        assertTrue(otherTv.tvChanged)
        assertNull(otherTv.draftJson)
        JourneyTestSupport.waitOnUi("The previous TV's draft was not dropped") { screen.keptPhoneDraftJson == null }
        assertNull(JourneyTestSupport.openPhoneEditorSession(screen).model.carried)
    }

    @Test
    fun colorOnlyPhoneSendAfterAppInsertionRequiresReloadAndDoesNotPinOrder() = withPhoneProfile { screen ->
        val store = LayoutStore(context)
        val pkg = "com.georgebuilds.tvhome.sideloadfixture"
        val inserted = "$pkg/$pkg.SideloadFixtureScreen"
        val first = JourneyTestSupport.ID_A
        val last = JourneyTestSupport.ID_B
        val fixtureIds = setOf(first, inserted, last)
        val labeled = HomeProfile(
            items = mapOf(
                first to ItemConfig(label = "Catalog test A"),
                inserted to ItemConfig(label = "Catalog test B"),
                last to ItemConfig(label = "Catalog test C"),
            ),
        )
        assertEquals(LayoutStore.Result.SAVED, store.apply(store.active(), labeled))
        val user = JourneyTestSupport.shell("am get-current-user").toInt()
        try {
            val disabled = JourneyTestSupport.shell("pm disable-user --user $user $pkg")
            assertTrue(disabled, "disabled-user" in disabled)
            JourneyTestSupport.waitOffUi("The inserted app should be absent when the editor opens") {
                context.readApps().none { it.key == inserted }
            }
            val opening = JourneyTestSupport.openPhoneEditorSession(screen)
            val original = LayoutProfile.read(opening.model.baseJson.byteInputStream())
            assertEquals(listOf(first, last), original.order.filter { it in fixtureIds })
            val submitted = original.copy(appearance = original.appearance.copy(colorMode = HomeColorMode.LIGHT))

            JourneyTestSupport.shell("pm default-state --user $user $pkg")
            JourneyTestSupport.waitOffUi("The inserted app should be visible before Send") {
                context.readApps().any { it.key == inserted }
            }
            val before = store.state()
            JourneyTestSupport.instrumentation.runOnMainSync {
                screen.handleLanProfileReceived(submitted, fromEditor = true, openingEditor = opening.baseline)
            }
            JourneyTestSupport.waitOnUi("A changed catalog must reject the old phone draft") {
                !screen.isBusy && !screen.isReviewShowing &&
                    screen.statusText == context.getString(R.string.profile_phone_layout_changed)
            }
            assertEquals(before, store.state())

            val fresh = JourneyTestSupport.openPhoneEditorSession(screen)
            val freshDraft = LayoutProfile.read(fresh.model.baseJson.byteInputStream())
            assertEquals(listOf(first, inserted, last), freshDraft.order.filter { it in fixtureIds })
            JourneyTestSupport.instrumentation.runOnMainSync {
                screen.handleLanProfileReceived(
                    freshDraft.copy(appearance = freshDraft.appearance.copy(colorMode = HomeColorMode.LIGHT)),
                    fromEditor = true,
                    openingEditor = fresh.baseline,
                )
            }
            JourneyTestSupport.waitOnUi("A fresh color edit should reach Preview layout") { screen.isReviewShowing }
            JourneyTestSupport.instrumentation.runOnMainSync {
                screen.activeReviewDialog!!.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick()
            }
            JourneyTestSupport.waitOffUi("The fresh edit should apply") {
                store.active().appearance.colorMode == HomeColorMode.LIGHT
            }
            assertTrue(store.active().order.isEmpty())
        } finally {
            JourneyTestSupport.shell("pm default-state --user $user $pkg")
        }
    }

    @Test
    fun phonePreviewCannotApplyAfterDisconnectAndDiscard() = phonePreviewAcrossDisconnect(cleanupFails = false)

    @Test
    fun phonePreviewCannotApplyAfterFailedDisconnectAndFreshEditsSurviveRetry() =
        phonePreviewAcrossDisconnect(cleanupFails = true)

    private fun phonePreviewAcrossDisconnect(cleanupFails: Boolean) = withPhoneProfile { screen ->
        val store = LayoutStore(context)
        val syncConfig = ProfileSyncConfigStore(context)
        val source = GitHubSource("georgebuilds", "home-config", "main", "fleet.json")
        val base = HomeProfile(appearance = HomeAppearance(theme = HomeTheme.LUMEN, colorMode = HomeColorMode.DARK))
        val document = FleetDocument(base = base)
        val bytes = LayoutProfile.encode(document)
        val stagingFile = File(File(context.noBackupFilesDir, ProfileSyncConfigStore.SYNC_DIR), ProfileSyncConfigStore.STAGED_FILE)
        assertTrue(syncConfig.save(ProfileSyncConfig(enabled = true, intervalMinutes = 0, source = source)))
        assertEquals(
            LayoutStore.Result.SAVED,
            store.applyRemote(
                store.state().activeSlot, document, ProfilePatch(theme = HomeTheme.GLADE),
                AppliedRemote(GitBlob.sha1(bytes), System.currentTimeMillis(), source.identity()),
                status = ProfileSyncStatus(state = SyncStatusState.UP_TO_DATE),
            ),
        )
        if (cleanupFails) {
            assertTrue(stagingFile.mkdirs())
            File(stagingFile, "child").writeText("simulates a staged file cleanup failure")
        } else {
            assertTrue(syncConfig.writeStaged(bytes))
        }
        try {
            // The color-only draft still contains Glade from the original sync override.
            sendPhoneAppearance(screen, disconnectStatus = if (cleanupFails) 500 else 200) {
                assertEquals("glade", getString("theme"))
                put("colorMode", "light")
            }
            val disconnected = store.state()
            assertEquals(base, disconnected.active)
            assertEquals(LayoutStore.StoredSlot(document), disconnected.activeSlot)
            assertEquals(cleanupFails, syncConfig.load().isConfigured)
            assertEquals(if (cleanupFails) false else null, syncConfig.load().disconnectKeepChanges)

            applyPhonePreview(screen)
            JourneyTestSupport.waitOnUi("Stale Apply should send the phone back to a fresh editor") {
                !screen.isBusy && !screen.isReviewShowing &&
                    screen.statusText == context.getString(R.string.profile_phone_layout_changed)
            }
            assertEquals(disconnected, store.state())
            if (!cleanupFails) {
                assertFalse(stagingFile.exists())
                assertTrue(JourneyTestSupport.layoutPrefsSnapshot().keys.none { it.startsWith("sync/") })
                return@withPhoneProfile
            }

            // Fresh phone edits are accepted while Retry Disconnect is available.
            sendPhoneAppearance(screen) { put("theme", "hearth") }
            applyPhonePreview(screen)
            JourneyTestSupport.waitOnUi("First fresh phone edit did not apply") { screen.isFinishing }
            withProfileScreen { fresh ->
                sendPhoneAppearance(fresh) { put("colorMode", "light") }
                applyPhonePreview(fresh)
                JourneyTestSupport.waitOnUi("Second fresh phone edit did not apply") { fresh.isFinishing }
            }
            val pending = store.state()
            assertEquals(HomeTheme.HEARTH, pending.active.appearance.theme)
            assertEquals(HomeColorMode.LIGHT, pending.active.appearance.colorMode)
            assertEquals(HomeColorMode.DARK, pending.undo?.appearance?.colorMode)
            assertTrue(stagingFile.deleteRecursively())

            withProfileScreen { retry ->
                JourneyTestSupport.chooseProfileRow(retry, context.getString(R.string.profile_sync_disconnect_retry))
                JourneyTestSupport.waitOnUi("Retry Disconnect did not finish") {
                    !retry.isBusy && retry.statusText == context.getString(R.string.profile_sync_disconnected)
                }
                val state = store.state()
                assertEquals(pending.active, state.active)
                assertEquals(pending.undo, state.undo)
                assertTrue(state.activeSlot.override.isEmpty)
                assertTrue(requireNotNull(state.undoEntry).slot.override.isEmpty)
                assertEquals(ProfileSyncConfig(), syncConfig.load())
                assertTrue(JourneyTestSupport.layoutPrefsSnapshot().keys.none { it.startsWith("sync/") })

                JourneyTestSupport.chooseProfileRow(retry, "Undo last change")
                JourneyTestSupport.waitOnUi("Undo did not finish") { retry.isFinishing }
                assertEquals(pending.undo, store.active())
                assertTrue(store.state().activeSlot.override.isEmpty)
                assertTrue(JourneyTestSupport.layoutPrefsSnapshot().keys.none { it.startsWith("sync/") })
            }
        } finally {
            stagingFile.deleteRecursively()
        }
    }

    @Test fun phoneSyncTestDiffUsesRequestedTvNameAndKeepsLocalOverrides() = withPhoneProfile { screen ->
        val store = LayoutStore(context)
        val active = store.state()
        val edit = active.activeSlot.copy(override = ProfilePatch(colorMode = HomeColorMode.LIGHT))
        assertEquals(LayoutStore.Result.SAVED, store.saveSlot(active.active, edit, null))
        val before = store.state()
        val remote = FleetDocument(
            base = HomeProfile(order = listOf("pkg:com.missing")),
            devices = listOf(DeviceOverlay("office", DeviceMatch(tvName = "office"), ProfilePatch(theme = HomeTheme.GLADE))),
        )

        SyncJourneyInstrumentedTest.LoopbackSyncFeedServer().use { feed ->
            feed.body.set(LayoutProfile.encode(remote).toString(Charsets.UTF_8))
            val (origin, path) = unlockPhoneEditor(screen)
            val payload = JSONObject()
                .put("source", JSONObject().put("kind", "http").put("url", feed.url))
                .put("tvName", "office")
            val (status, response) = httpPost(
                "$origin$path/profile-sync/test", payload.toString(), "application/json",
                mapOf("Origin" to origin, "Sec-Fetch-Site" to "same-origin"),
                // This route completes a live pull before responding.
                readTimeoutMillis = 20_000,
            )
            assertEquals(200, status)
            val result = JSONObject(response.second)
            assertTrue(result.toString(), result.getBoolean("ok"))
            val changes = result.getJSONArray("changes")
            val lines = (0 until changes.length()).map(changes::getString)
            assertEquals(listOf("Theme: Lumen -> Glade", "App order updated"), lines)
            assertEquals(1, result.getInt("unavailable"))
            assertEquals(before, store.state())
            assertFalse(ProfileSyncConfigStore(context).load().enabled)
        }
    }

    private fun unlockPhoneEditor(screen: ProfileScreen): Pair<String, String> {
        JourneyTestSupport.chooseProfileRow(screen, "Edit on your phone")
        var port = -1
        var code = ""
        JourneyTestSupport.waitOnUi("The TV did not open a phone editor session") {
            val dialog = screen.activeLanTransferDialog?.windowDialog ?: return@waitOnUi false
            val address = dialog.findViewById<TextView>(R.id.lan_transfer_address) ?: return@waitOnUi false
            code = dialog.findViewById<TextView>(R.id.lan_transfer_code)?.text?.toString().orEmpty()
            port = URL(address.text.toString()).port
            code.isNotEmpty() && port > 0
        }
        val origin = "http://127.0.0.1:$port"
        val (unlock, unlocked) = httpPost("$origin/unlock", "code=$code", "application/x-www-form-urlencoded")
        assertEquals(303, unlock)
        val path = requireNotNull(unlocked.first["location"]?.single())
        return origin to path
    }

    private fun sendPhoneAppearance(
        screen: ProfileScreen,
        disconnectStatus: Int? = null,
        edit: JSONObject.() -> Unit,
    ) {
        val (origin, path) = unlockPhoneEditor(screen)
        val (model, editor) = httpGet("$origin$path/editor.json")
        assertEquals(200, model)
        val draft = JSONObject(editor.second).getJSONObject("base")
        draft.getJSONObject("appearance").edit()

        fun send() {
            assertEquals(
                200,
                httpPost(
                    "$origin$path/profile.json", draft.toString(), "application/json",
                    mapOf(LanTransferHttp.EDITOR_SEND_HEADER to "1"),
                ).first,
            )
            JourneyTestSupport.waitOnUi("The LAN send did not open Preview layout") {
                !screen.isBusy && screen.isReviewShowing
            }
        }

        if (disconnectStatus == null) {
            send()
        } else {
            val port = URL(origin).port
            // Let Disconnect reach the LAN handler first, then finish the request after Preview opens.
            val body = """{"keepChanges":false}"""
            Socket("127.0.0.1", port).use { socket ->
                socket.soTimeout = 6_000
                val input = socket.getInputStream().bufferedReader(Charsets.UTF_8)
                val output = socket.getOutputStream()
                output.write(
                    ("POST $path/profile-sync/disconnect HTTP/1.1\r\n" +
                        "Host: 127.0.0.1:$port\r\nContent-Type: application/json\r\n" +
                        "Content-Length: ${body.length}\r\nExpect: 100-continue\r\n\r\n").toByteArray(),
                )
                assertEquals("HTTP/1.1 100 Continue", input.readLine())
                assertEquals("", input.readLine())
                send()
                output.write(body.toByteArray())
                val response = input.readLine()
                assertTrue(response, response.startsWith("HTTP/1.1 $disconnectStatus "))
            }
        }
    }

    private fun applyPhonePreview(screen: ProfileScreen) {
        JourneyTestSupport.instrumentation.runOnMainSync {
            screen.activeReviewDialog!!.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        }
    }

    private fun withPhoneProfile(test: (ProfileScreen) -> Unit) {
        JourneyTestSupport.resetAppState()
        try {
            withProfileScreen(test)
        } finally {
            JourneyTestSupport.resetAppState()
        }
    }

    private fun withProfileScreen(test: (ProfileScreen) -> Unit) {
        val instrumentation = JourneyTestSupport.instrumentation
        val screen = instrumentation.startActivitySync(
            Intent(context, ProfileScreen::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as ProfileScreen
        try {
            JourneyTestSupport.waitOnUi("ProfileScreen did not finish initial load") { !screen.isBusy }
            test(screen)
        } finally {
            instrumentation.runOnMainSync { if (!screen.isFinishing) screen.finish() }
        }
    }

    @Test
    fun servesProfileSyncRoutesSealsTokensAndRoundTripsOverlaySnippet() {
        val listener = RecordingListener()
        val sealKey = ByteArray(16) { (it + 3).toByte() }
        val secretSentinel = "github_pat_11ANDROID_TEST_SENTINEL_777"
        val source = GitHubSource("georgebuilds", "home-config", "main", "fleet.json")
        val officeIdentity = DeviceIdentity("office", "lushan")
        val officeOverlay = DeviceOverlay("office", DeviceMatch(tvName = "office"), ProfilePatch(theme = HomeTheme.GLADE))
        val fleetDoc = FleetDocument(
            meta = ProfileMeta(name = "household", revision = "2026-12-18.1"),
            base = HomeProfile(order = listOf("pkg:example.tv")),
            devices = listOf(officeOverlay),
        )
        val overridePatch = ProfilePatch(theme = HomeTheme.HEARTH)
        val remoteBytes = LayoutProfile.encode(
            fleetDoc.copy(devices = listOf(officeOverlay.copy(set = ProfilePatch(theme = HomeTheme.HEARTH)))),
        )
        var unsealedOnTest: String? = null
        val handler = ProfileSyncLanHandler(
            readSnapshot = {
                SyncUiSnapshot(
                    config = ProfileSyncConfig(enabled = true, source = source),
                    status = ProfileSyncStatus(state = SyncStatusState.UP_TO_DATE, fingerprintShort = "3fa2c1d"),
                    staged = null,
                    hasStagedFile = false,
                    invalidReason = null,
                    applied = null,
                )
            },
            readProtection = { SecretBox.ProtectionLevel.HARDWARE },
            readSecret = { SecretBox.ReadResult.Absent },
            readLayoutState = {
                val slot = LayoutStore.StoredSlot(fleetDoc, overridePatch)
                LayoutStore.State(slot.effective(officeIdentity), null, slot, null, officeIdentity)
            },
            fetchRemote = { _, secret ->
                unsealedOnTest = secret?.reveal()
                ProviderStep.Fetched(remoteBytes, Validators(blobId = GitBlob.sha1(remoteBytes)))
            },
            evaluateDiff = { _, _ -> SyncTestDiff(listOf("Theme: Glade -> Hearth"), 0) },
            triggerSyncNow = {
                SyncUiSnapshot(
                    config = ProfileSyncConfig(enabled = true, source = source),
                    status = ProfileSyncStatus(state = SyncStatusState.UP_TO_DATE, fingerprintShort = "3fa2c1d"),
                    staged = null,
                    hasStagedFile = false,
                    invalidReason = null,
                    applied = null,
                )
            },
            performDisconnect = { true },
            hasLocalNetworkPermission = { true },
            allowDebugLoopback = true,
        )

        val server = LanTransferServer(
            bindAddress = LanTransferServer.IPV4_LOOPBACK,
            credentials = creds,
            webTokens = webTokens,
            enableDebugLoopbackBridge = true,
            exportProfile = { LayoutProfile.encode(storedProfile) },
            parseProfile = { LayoutProfile.read(ByteArrayInputStream(it)) },
            editorModel = { sampleModel },
            listener = listener,
            sealKey = sealKey,
            initialTab = "sync",
            profileSyncHandler = handler,
        ).apply { start() }
        try {
            assertTrue(server.qrUrl.endsWith("#tab=sync&k=${SyncSeal.encodeKey(sealKey)}"))
            assertTrue(QrCode.encodeByteModeM(server.qrUrl).size >= 37)

            val base = "http://127.0.0.1:${server.port}"
            val (stateCode, statePair) = httpGet("$base/t/${creds.token}/profile-sync.json")
            assertEquals(200, stateCode)
            assertFalse(statePair.second.contains(secretSentinel))
            val stateObj = JSONObject(statePair.second)
            assertTrue(stateObj.getBoolean("sealing"))
            val snippet = stateObj.getString("overlaySnippet")

            // Round-trip the generated overlay snippet through LayoutProfile.read and ProfileSyncReconciler.
            val updatedFleetJson = JSONObject(LayoutProfile.encode(fleetDoc).toString(Charsets.UTF_8))
                .put("devices", org.json.JSONArray().put(JSONObject(snippet)))
                .toString()
                .toByteArray(Charsets.UTF_8)
            val parsedFleet = LayoutProfile.read(ByteArrayInputStream(updatedFleetJson)).toFleetDocument()
            val decision = ProfileSyncReconciler.decide(
                mode = ProfileSyncMode.AUTO,
                ledger = SyncLedger(GitBlob.sha1("old".toByteArray()), null, source.identity()),
                currentDoc = fleetDoc,
                currentOverride = overridePatch,
                remoteDoc = parsedFleet,
                remoteFingerprint = GitBlob.sha1(updatedFleetJson),
                identity = officeIdentity,
                emptyHome = false,
                panelSourcesChanged = false,
                holds = SyncHolds(),
                sourceIdentity = source.identity(),
            )
            assertTrue(decision is ReconcileDecision.AutoApply)
            assertTrue((decision as ReconcileDecision.AutoApply).prunedOverride.isEmpty)

            val sealed = SyncSeal.sealText(sealKey, SyncSeal.newNonce(), secretSentinel.toByteArray(Charsets.UTF_8))
            val testPayload = JSONObject()
                .put(
                    "source",
                    JSONObject()
                        .put("kind", "github")
                        .put("owner", "georgebuilds")
                        .put("repo", "home-config")
                        .put("ref", "main")
                        .put("path", "fleet.json"),
                )
                .put("credential", JSONObject().put("action", "replace").put("sealed", sealed))
                .put("tvName", "office")
                .toString()
            val (testCode, testPair) = httpPost(
                "$base/t/${creds.token}/profile-sync/test",
                testPayload,
                "application/json",
                mapOf("Origin" to base, "Sec-Fetch-Site" to "same-origin"),
            )
            assertEquals(200, testCode)
            assertEquals(secretSentinel, unsealedOnTest)
            assertFalse(testPair.second.contains(secretSentinel))
            assertTrue(JSONObject(testPair.second).getBoolean("ok"))

            val savePayload = JSONObject()
                .put("enabled", true)
                .put("mode", "auto")
                .put("intervalMinutes", 15)
                .put(
                    "source",
                    JSONObject()
                        .put("kind", "github")
                        .put("owner", "georgebuilds")
                        .put("repo", "home-config")
                        .put("ref", "main")
                        .put("path", "fleet.json"),
                )
                .put("credential", JSONObject().put("action", "replace").put("sealed", sealed))
                .put("tvName", "office")
                .toString()
            val (saveCode, savePair) = httpPost(
                "$base/t/${creds.token}/profile-sync/save",
                savePayload,
                "application/json",
                mapOf("Origin" to base, "Sec-Fetch-Site" to "same-origin"),
            )
            assertEquals(200, saveCode)
            assertFalse(savePair.second.contains(secretSentinel))
            assertTrue(listener.syncReceivedLatch.await(5, TimeUnit.SECONDS))
            val pending = listener.syncReceived.get()
            assertNotNull(pending)
            assertEquals(secretSentinel, pending!!.secret?.reveal())
            pending.wipe()
            assertSocketClosed(server.port, "Server should close immediately after profile-sync/save handoff")
        } finally {
            server.close()
        }
    }
}
