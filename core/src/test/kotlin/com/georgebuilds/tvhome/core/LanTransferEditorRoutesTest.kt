package com.georgebuilds.tvhome.core

import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class LanTransferEditorRoutesTest {
    private val host = "192.168.1.42:49152"
    private val creds = LanCredentials("k9Xm2vQp8Lz4wR7nJ3cB1A", "K7M4P9W2", "K7M4-P9W2")
    private val tokens = WebThemeTokens(
        isDark = true,
        bg = "#0B0F1A",
        surface = "#141A2A",
        art = "#1F2640",
        border = "#1F2640",
        text = "#E4E8F2",
        secondary = "#8A93A8",
        ring = "#9DB2DC",
        accentDeep = "#B5C5E5",
        accentText = "#0B0F1A",
        success = "#88B595",
        danger = "#D17869",
        warning = "#DCB073",
    )
    private val model = EditorModel(
        entries = listOf(EditorEntry("a.b/.C", "Movies", "Movies", EditorEntryKind.APP)),
        baseJson = """{"version":3,"order":["a.b/.C"]}""",
        palettes = mapOf("lumen-dark" to tokens),
    )

    private fun newSession(expiresAtMs: Long = 300_000L) =
        LanTransferSession(creds, "192.168.1.42", 49152, expiresAtMs)

    private fun route(
        session: LanTransferSession,
        method: String,
        target: String,
        nowMs: Long = 1_000L,
        headers: Map<String, String> = emptyMap(),
        assets: EditorAssets? = EditorAssets.bundled,
    ): RouteAction = LanTransferHttp.evaluateHead(
        HttpRequestHead(method, target, "HTTP/1.1", mapOf("host" to host) + headers),
        host,
        session,
        tokens,
        nowMs,
        assets,
    )

    private fun respond(action: RouteAction): RouteAction.Respond = assertIs<RouteAction.Respond>(action)

    private fun text(response: HttpResponse) = response.body.toString(Charsets.UTF_8)

    @Test
    fun onlyTheCodePageLetsItsFormNameItsOrigin() {
        val session = newSession()
        assertEquals("same-origin", respond(route(session, "GET", "/")).response.referrerPolicy)
        val wrong = LanTransferHttp.handleUnlockBody("code=AAAAAAAA".toByteArray(), host, session, tokens, 1_000L)
        assertEquals("same-origin", wrong.response.referrerPolicy)
        assertEquals("no-referrer", respond(route(session, "GET", "/t/${creds.token}")).response.referrerPolicy)

        // The check itself is unchanged: a form that sends no usable origin is still refused.
        val form = mapOf("origin" to "null", "content-type" to "application/x-www-form-urlencoded")
        assertEquals(403, respond(route(session, "POST", "/unlock", headers = form)).response.status)
    }

    @Test
    fun editorModelNeedsTheTokenAndGet() {
        val session = newSession()
        assertEquals(RouteAction.SendEditorModel, route(session, "GET", "/t/${creds.token}/editor.json"))
        assertEquals(405, respond(route(session, "POST", "/t/${creds.token}/editor.json")).response.status)
        assertEquals(403, respond(route(session, "GET", "/t/wrong/editor.json")).response.status)
        assertEquals(1, session.authFailures())
        // Naming the model does not extend the session; answering it does.
        assertEquals(300_000L, session.expiresAtMs)
        assertEquals(410, respond(route(session, "GET", "/t/${creds.token}/editor.json", nowMs = 300_000L)).response.status)
    }

    @Test
    fun keepaliveExtendsTheSessionAndReportsTheTimeLeft() {
        val session = newSession()
        session.recordEditor("192.168.1.20")
        val alive = respond(route(session, "POST", "/t/${creds.token}/keepalive", nowMs = 240_000L))
        assertEquals(200, alive.response.status)
        assertEquals("""{"remainingMs":300000,"capMs":960000,"devices":1}""", text(alive.response))
        assertEquals(540_000L, session.expiresAtMs)

        assertEquals(405, respond(route(session, "GET", "/t/${creds.token}/keepalive")).response.status)
        assertEquals(403, respond(route(session, "POST", "/t/wrong/keepalive")).response.status)
        assertEquals(
            403,
            respond(
                route(session, "POST", "/t/${creds.token}/keepalive", headers = mapOf("sec-fetch-site" to "cross-site")),
            ).response.status,
        )
        assertEquals(410, respond(route(session, "POST", "/t/${creds.token}/keepalive", nowMs = 900_000L)).response.status)
    }

    @Test
    fun keepaliveDoesNotReportSuccessForASessionThatEndedMidRequest() {
        // A keepalive at 1s restarts the window past the initial 300s deadline, so a 200 must
        // leave the deadline moved. The other worker sends the profile at the same moment.
        val pool = Executors.newFixedThreadPool(2)
        try {
            repeat(20_000) {
                val session = newSession()
                val barrier = CyclicBarrier(2)
                val keepalive = pool.submit<Int> {
                    barrier.await()
                    respond(route(session, "POST", "/t/${creds.token}/keepalive")).response.status
                }
                pool.submit {
                    barrier.await()
                    session.tryClaimHandoff(1_000L)
                }.get()
                val status = keepalive.get()
                if (status == 200) {
                    assertEquals(301_000L, session.expiresAtMs, "200 keepalive without restarting the window")
                } else {
                    assertEquals(409, status)
                }
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun otherPathsUnderTheTokenStillCountAsStrikes() {
        val session = newSession()
        assertEquals(403, respond(route(session, "GET", "/t/${creds.token}/editor")).response.status)
        assertEquals(1, session.authFailures())
    }

    @Test
    fun loadingTheModelCountsThePhoneAndRestartsTheWindow() {
        val session = newSession()
        val first = LanTransferHttp.editorModelResponse(model, "192.168.1.20", session, 200_000L)
        assertEquals(200, first.response.status)
        assertTrue(first.devicesChanged)
        assertTrue(text(first.response).contains("\"session\":{\"remainingMs\":300000,\"capMs\":1000000,\"devices\":1}"))
        assertEquals(500_000L, session.expiresAtMs)

        val again = LanTransferHttp.editorModelResponse(model, "192.168.1.20", session, 200_000L)
        assertFalse(again.devicesChanged)

        val late = LanTransferHttp.editorModelResponse(model, "192.168.1.21", session, 500_000L)
        assertEquals(410, late.response.status)
        assertFalse(late.devicesChanged)
        assertEquals(1, session.editorCount())
    }

    @Test
    fun editorPageIsServedWithOrWithoutItsSources() {
        val page = respond(route(newSession(), "GET", "/t/${creds.token}"))
        assertEquals(200, page.response.status)
        assertEquals(LanTransferHttp.HTML_CSP, page.response.extraHeaders["Content-Security-Policy"])
        assertTrue(text(page.response).contains("MirrorEditorView.start"))

        val fallback = respond(route(newSession(), "GET", "/t/${creds.token}", assets = null))
        assertEquals(200, fallback.response.status)
        assertTrue(text(fallback.response).contains("The editor could not be loaded."))
        assertEquals(405, respond(route(newSession(), "POST", "/t/${creds.token}")).response.status)
    }

    @Test
    fun browserPagesExplainAnEndedOrClosedSession() {
        val expired = newSession(expiresAtMs = 500L)
        for ((method, target) in listOf("GET" to "/", "POST" to "/unlock", "GET" to "/t/${creds.token}")) {
            val response = respond(route(expired, method, target)).response
            assertEquals(410, response.status, target)
            assertTrue(text(response).contains("This session has ended."), target)
        }
        val unlockLate = LanTransferHttp.handleUnlockBody("code=K7M4P9W2".toByteArray(), host, expired, tokens, 1_000L)
        assertEquals(410, unlockLate.response.status)
        assertTrue(text(unlockLate.response).contains("<h2>Session ended</h2>"))

        val handedOff = newSession()
        assertTrue(handedOff.tryClaimHandoff(1L))
        assertEquals(409, respond(route(handedOff, "GET", "/t/${creds.token}")).response.status)

        val locking = newSession()
        repeat(4) { locking.recordAuthFailure(1L) }
        val fifth = respond(route(locking, "GET", "/t/wrong"))
        assertEquals(429, fifth.response.status)
        assertTrue(fifth.shouldCloseServer)
        assertTrue(text(fifth.response).contains("Too many tries. The TV closed this session."))
        assertTrue(text(respond(route(locking, "GET", "/")).response).contains("<h2>Session closed</h2>"))
    }

    @Test
    fun wrongCodeSaysHowManyTriesAreLeft() {
        val session = newSession()
        fun attempt() = LanTransferHttp.handleUnlockBody("code=22222222".toByteArray(), host, session, tokens, 1_000L)
        assertTrue(
            text(attempt().response).contains("That code doesn&#39;t match. 4 tries left before the TV closes this session."),
        )
        attempt()
        attempt()
        assertTrue(text(attempt().response).contains("1 try left before the TV closes this session."))
        assertTrue(text(attempt().response).contains("<h2>Session closed</h2>"))
    }

    @Test
    fun profileSyncRoutesEnforceAuthCsrfContentTypeFramingAnd8KiBCap() {
        val session = newSession()

        // GET /t/<token>/profile-sync.json extends idle window and rejects wrong method/token/expired.
        assertEquals(
            RouteAction.SendProfileSyncState,
            route(session, "GET", "/t/${creds.token}/profile-sync.json", nowMs = 100_000L),
        )
        assertEquals(400_000L, session.expiresAtMs)
        assertEquals(405, respond(route(session, "POST", "/t/${creds.token}/profile-sync.json")).response.status)
        assertEquals(403, respond(route(session, "GET", "/t/wrong/profile-sync.json")).response.status)
        assertEquals(410, respond(route(session, "GET", "/t/${creds.token}/profile-sync.json", nowMs = 400_000L)).response.status)

        val postCases = listOf(
            "profile-sync/test" to ProfileSyncPostAction.TEST,
            "profile-sync/save" to ProfileSyncPostAction.SAVE,
            "profile-sync/now" to ProfileSyncPostAction.NOW,
            "profile-sync/disconnect" to ProfileSyncPostAction.DISCONNECT,
        )
        val fresh = newSession()
        val jsonHeaders = mapOf(
            "origin" to "http://$host",
            "sec-fetch-site" to "same-origin",
            "content-type" to "application/json; charset=utf-8",
            "content-length" to "128",
        )
        for ((subpath, expectedAction) in postCases) {
            val path = "/t/${creds.token}/$subpath"
            val read = assertIs<RouteAction.ReadProfileSyncBody>(
                route(fresh, "POST", path, nowMs = 50_000L, headers = jsonHeaders),
                subpath,
            )
            assertEquals(expectedAction, read.action)
            assertEquals(BodyFraming.CONTENT_LENGTH, read.framing)
            assertEquals(128, read.contentLength)
            assertFalse(read.expectContinue)
            assertEquals(350_000L, fresh.expiresAtMs)

            // Wrong method -> 405, missing/bad Content-Type -> 415, oversized > 8 KiB -> 413, cross-origin -> 403.
            assertEquals(405, respond(route(fresh, "GET", path)).response.status, subpath)
            assertEquals(415, respond(route(fresh, "POST", path, headers = mapOf("content-type" to "text/plain"))).response.status, subpath)
            assertEquals(
                413,
                respond(
                    route(
                        fresh,
                        "POST",
                        path,
                        headers = jsonHeaders + ("content-length" to (LanTransferHttp.MAX_PROFILE_SYNC_BODY_BYTES + 1).toString()),
                    ),
                ).response.status,
                subpath,
            )
            assertEquals(
                403,
                respond(route(fresh, "POST", path, headers = jsonHeaders + ("origin" to "http://evil.example"))).response.status,
                subpath,
            )
            assertEquals(
                403,
                respond(route(fresh, "POST", path, headers = jsonHeaders + ("sec-fetch-site" to "cross-site"))).response.status,
                subpath,
            )
        }

        // Wrong token and expired session on profile-sync POST routes.
        assertEquals(403, respond(route(fresh, "POST", "/t/wrong/profile-sync/save", headers = jsonHeaders)).response.status)
        assertEquals(410, respond(route(fresh, "POST", "/t/${creds.token}/profile-sync/save", nowMs = 350_000L, headers = jsonHeaders)).response.status)
    }

    @Test
    fun profileSyncHttpResponsesNeverEchoSubmittedSecretSentinel() {
        val secretSentinel = "github_pat_SENTINEL_NEVER_ECHO_987654321"
        val session = newSession()
        val headers = mapOf(
            "origin" to "http://$host",
            "sec-fetch-site" to "same-origin",
            "content-type" to "application/json",
            "content-length" to "100",
            "x-mirror-code" to secretSentinel,
        )
        val responses = listOf(
            respond(route(session, "POST", "/t/$secretSentinel/profile-sync/test", headers = headers)).response,
            respond(route(session, "POST", "/t/${creds.token}/profile-sync/save", headers = headers + ("content-type" to "text/plain"))).response,
            respond(
                route(
                    session,
                    "POST",
                    "/t/${creds.token}/profile-sync/test",
                    headers = headers + ("content-length" to (LanTransferHttp.MAX_PROFILE_SYNC_BODY_BYTES + 1).toString()),
                ),
            ).response,
            LanTransferHttp.jsonOk("Sent to TV for approval."),
            LanTransferHttp.jsonError(400, "Bad Request", "Could not unseal token."),
            LanTransferHttp.jsonResponse("""{"ok":true,"state":"disabled"}""", 200, "OK"),
            LanTransferHttp.unavailableResponse(TransferPhase.HANDOFF),
        )
        for (response in responses) {
            val serialized = LanTransferHttp.serializeResponse(response).toString(Charsets.UTF_8)
            assertFalse(serialized.contains(secretSentinel), "Response leaked secret sentinel: $serialized")
        }
    }

    @Test
    fun thumbnailRoutesEnforceAuthMethodContentTypeSizeAndHexId() {
        val session = newSession()
        val imgHeaders = mapOf(
            "origin" to "http://$host",
            "sec-fetch-site" to "same-origin",
            "content-type" to "image/webp",
            "content-length" to "1024",
        )
        val read = assertIs<RouteAction.ReadThumbnailBody>(
            route(session, "POST", "/t/${creds.token}/thumbnail", nowMs = 50_000L, headers = imgHeaders),
        )
        assertEquals(BodyFraming.CONTENT_LENGTH, read.framing)
        assertEquals(1024, read.contentLength)
        assertFalse(read.expectContinue)
        assertEquals(350_000L, session.expiresAtMs)

        // Accepts image/png and image/jpeg too; rejects others, wrong methods, oversized, bad token.
        assertIs<RouteAction.ReadThumbnailBody>(
            route(session, "POST", "/t/${creds.token}/thumbnail", headers = imgHeaders + ("content-type" to "image/png")),
        )
        assertIs<RouteAction.ReadThumbnailBody>(
            route(session, "POST", "/t/${creds.token}/thumbnail", headers = imgHeaders + ("content-type" to "image/jpeg")),
        )
        assertEquals(405, respond(route(session, "GET", "/t/${creds.token}/thumbnail")).response.status)
        assertEquals(415, respond(route(session, "POST", "/t/${creds.token}/thumbnail", headers = imgHeaders + ("content-type" to "image/gif"))).response.status)
        assertEquals(
            413,
            respond(route(session, "POST", "/t/${creds.token}/thumbnail", headers = imgHeaders + ("content-length" to (LanTransferHttp.MAX_THUMBNAIL_BODY_BYTES + 1).toString()))).response.status,
        )
        assertEquals(403, respond(route(session, "POST", "/t/wrong/thumbnail", headers = imgHeaders)).response.status)

        val validId = "0123456789abcdef0123456789abcdef"
        assertEquals(RouteAction.SendThumbnail(validId), route(session, "GET", "/t/${creds.token}/thumbnail/$validId"))
        assertEquals(405, respond(route(session, "POST", "/t/${creds.token}/thumbnail/$validId")).response.status)
        assertEquals(403, respond(route(session, "GET", "/t/wrong/thumbnail/$validId")).response.status)
        // Invalid IDs fail as unknown token subpath (strike).
        assertEquals(403, respond(route(session, "GET", "/t/${creds.token}/thumbnail/short")).response.status)
        assertEquals(403, respond(route(session, "GET", "/t/${creds.token}/thumbnail/ZZZZZZZZZZZZZZZZ")).response.status)

        val thumbResp = LanTransferHttp.thumbnailResponse(byteArrayOf(1, 2, 3))
        assertEquals(200, thumbResp.status)
        assertEquals("image/webp", thumbResp.contentType)
        assertEquals(3, thumbResp.body.size)
    }
}
