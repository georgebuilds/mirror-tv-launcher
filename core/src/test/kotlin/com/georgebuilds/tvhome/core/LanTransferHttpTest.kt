package com.georgebuilds.tvhome.core

import java.io.ByteArrayInputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class LanTransferHttpTest {
    private val host = "192.168.1.42:49152"
    private val creds = LanCredentials(
        token = "k9Xm2vQp8Lz4wR7nJ3cB1A",
        rawCode = "K7M4P9W2",
        formattedCode = "K7M4-P9W2",
    )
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
    )

    private fun newSession() = LanTransferSession(creds, "192.168.1.42", 49152, 300_000L)

    private fun parse(raw: String): HeadParseResult =
        LanTransferHttp.readRequestHead(ByteArrayInputStream(raw.toByteArray(Charsets.ISO_8859_1)))

    @Test
    fun parsesValidHttp11AndHttp10HeadsAndRejectsMalformedOrOversized() {
        val ok11 = assertIs<HeadParseResult.Ok>(
            parse("GET / HTTP/1.1\r\nHost: $host\r\nX-Custom:\t value \r\nX-Custom: second\r\n\r\n"),
        )
        assertEquals("GET", ok11.head.method)
        assertEquals("/", ok11.head.target)
        assertEquals("HTTP/1.1", ok11.head.version)
        assertEquals(host, ok11.head.headers["host"])
        assertEquals("second", ok11.head.headers["x-custom"])

        val ok10 = assertIs<HeadParseResult.Ok>(parse("GET / HTTP/1.0\r\nHost: $host\r\n\r\n"))
        assertEquals("HTTP/1.0", ok10.head.version)

        // Malformed request lines.
        assertEquals(400, assertIs<HeadParseResult.Error>(parse("")).response.status)
        assertEquals(400, assertIs<HeadParseResult.Error>(parse("GET / HTTP/1.1\rX")).response.status)
        assertEquals(400, assertIs<HeadParseResult.Error>(parse("GET / HTTP/1.1\n\n")).response.status)
        assertEquals(400, assertIs<HeadParseResult.Error>(parse("GET /\tHTTP/1.1\r\n\r\n")).response.status)
        assertEquals(400, assertIs<HeadParseResult.Error>(parse("GET /\u007f HTTP/1.1\r\n\r\n")).response.status)
        assertEquals(400, assertIs<HeadParseResult.Error>(parse("GET /\r\n\r\n")).response.status)
        assertEquals(400, assertIs<HeadParseResult.Error>(parse(" / HTTP/1.1\r\n\r\n")).response.status)
        assertEquals(400, assertIs<HeadParseResult.Error>(parse("get / HTTP/1.1\r\n\r\n")).response.status)
        assertEquals(400, assertIs<HeadParseResult.Error>(parse("1ET / HTTP/1.1\r\n\r\n")).response.status)
        assertEquals(400, assertIs<HeadParseResult.Error>(parse("GET nope HTTP/1.1\r\n\r\n")).response.status)
        assertEquals(400, assertIs<HeadParseResult.Error>(parse("GET / HTTP/2.0\r\n\r\n")).response.status)

        // Oversized request line -> 414.
        val longTarget = "/" + "a".repeat(LanTransferHttp.MAX_REQUEST_LINE_BYTES)
        assertEquals(414, assertIs<HeadParseResult.Error>(parse("GET $longTarget HTTP/1.1\r\n\r\n")).response.status)

        // Malformed headers: obs-fold, missing colon, bad name, control char, truncated EOF, duplicates, smuggling.
        assertEquals(400, assertIs<HeadParseResult.Error>(parse("GET / HTTP/1.1\r\nHost: $host\r\n folded\r\n\r\n")).response.status)
        assertEquals(400, assertIs<HeadParseResult.Error>(parse("GET / HTTP/1.1\r\n\tfolded\r\n\r\n")).response.status)
        assertEquals(400, assertIs<HeadParseResult.Error>(parse("GET / HTTP/1.1\r\nNoColon\r\n\r\n")).response.status)
        assertEquals(400, assertIs<HeadParseResult.Error>(parse("GET / HTTP/1.1\r\n:empty\r\n\r\n")).response.status)
        assertEquals(400, assertIs<HeadParseResult.Error>(parse("GET / HTTP/1.1\r\nBad Name: 1\r\n\r\n")).response.status)
        assertEquals(400, assertIs<HeadParseResult.Error>(parse("GET / HTTP/1.1\r\nHost: bad\u0001\r\n\r\n")).response.status)
        assertEquals(400, assertIs<HeadParseResult.Error>(parse("GET / HTTP/1.1\r\nHost: $host")).response.status)
        assertEquals(400, assertIs<HeadParseResult.Error>(parse("GET / HTTP/1.1\r\nHost: $host\r\nHost: $host\r\n\r\n")).response.status)
        assertEquals(
            400,
            assertIs<HeadParseResult.Error>(
                parse("POST /profile.json HTTP/1.1\r\nHost: $host\r\nContent-Length: 2\r\nTransfer-Encoding: chunked\r\n\r\n"),
            ).response.status,
        )

        // Valid token symbols in header name and Content-Length without Transfer-Encoding.
        assertIs<HeadParseResult.Ok>(
            parse("POST /profile.json HTTP/1.1\r\nHost: $host\r\nContent-Length: 2\r\nX-!#\$%&'*+-.^_`|~09azAZ: ok\r\n\r\n"),
        )

        // Header count cap -> 431.
        val manyHeaders = buildString {
            append("GET / HTTP/1.1\r\n")
            for (i in 0..LanTransferHttp.MAX_HEADER_COUNT) {
                append("X-H-$i: v\r\n")
            }
            append("\r\n")
        }
        assertEquals(431, assertIs<HeadParseResult.Error>(parse(manyHeaders)).response.status)

        // Header block byte cap -> 431 (exceeded mid-line and exact CRLF boundary).
        val bigHeader = "GET / HTTP/1.1\r\nHost: $host\r\nX-Big: " + "a".repeat(LanTransferHttp.MAX_HEADER_BLOCK_BYTES) + "\r\n\r\n"
        assertEquals(431, assertIs<HeadParseResult.Error>(parse(bigHeader)).response.status)

        val exactOverOnCrlf = buildString {
            append("GET / HTTP/1.1\r\n")
            // Fill to MAX_HEADER_BLOCK_BYTES - 1 bytes before the trailing \r\n (2 bytes) of header line.
            append("X-Pad: ")
            append("b".repeat(LanTransferHttp.MAX_HEADER_BLOCK_BYTES - 8))
            append("\r\n\r\n")
        }
        assertEquals(431, assertIs<HeadParseResult.Error>(parse(exactOverOnCrlf)).response.status)
    }

    @Test
    fun enforcesStrictHostCsrfContentTypeAndMethodRules() {
        val session = newSession()

        // DNS rebinding / missing Host -> 403.
        val badHost = LanTransferHttp.evaluateHead(
            HttpRequestHead("GET", "/", "HTTP/1.1", mapOf("host" to "evil.example:49152")),
            host,
            session,
            tokens,
            1_000L,
        )
        assertEquals(403, assertIs<RouteAction.Respond>(badHost).response.status)

        // POST Origin mismatch and Sec-Fetch-Site mismatch -> 403.
        val badOrigin = LanTransferHttp.evaluateHead(
            HttpRequestHead("POST", "/profile.json", "HTTP/1.1", mapOf("host" to host, "origin" to "http://evil.example")),
            host,
            session,
            tokens,
            1_000L,
        )
        assertEquals(403, assertIs<RouteAction.Respond>(badOrigin).response.status)

        val badFetchSite = LanTransferHttp.evaluateHead(
            HttpRequestHead(
                "POST",
                "/profile.json",
                "HTTP/1.1",
                mapOf("host" to host, "origin" to "http://$host", "sec-fetch-site" to "cross-site"),
            ),
            host,
            session,
            tokens,
            1_000L,
        )
        assertEquals(403, assertIs<RouteAction.Respond>(badFetchSite).response.status)

        // Same-origin and none Sec-Fetch-Site pass CSRF check.
        val sameOriginUnlock = LanTransferHttp.evaluateHead(
            HttpRequestHead(
                "POST",
                "/unlock",
                "HTTP/1.1",
                mapOf(
                    "host" to host,
                    "origin" to "http://$host",
                    "sec-fetch-site" to "same-origin",
                    "content-type" to "application/x-www-form-urlencoded; charset=utf-8",
                    "content-length" to "14",
                ),
            ),
            host,
            session,
            tokens,
            1_000L,
        )
        assertIs<RouteAction.ReadUnlockBody>(sameOriginUnlock)

        val noneFetchSiteUnlock = LanTransferHttp.evaluateHead(
            HttpRequestHead(
                "POST",
                "/unlock",
                "HTTP/1.1",
                mapOf(
                    "host" to host,
                    "sec-fetch-site" to "none",
                    "content-type" to "text/plain",
                    "content-length" to "9",
                    "expect" to "100-continue",
                ),
            ),
            host,
            session,
            tokens,
            1_000L,
        )
        val unlockRead = assertIs<RouteAction.ReadUnlockBody>(noneFetchSiteUnlock)
        assertEquals(BodyFraming.CONTENT_LENGTH, unlockRead.framing)
        assertEquals(9, unlockRead.contentLength)
        assertTrue(unlockRead.expectContinue)

        // Method not allowed and 404.
        assertEquals(
            405,
            assertIs<RouteAction.Respond>(
                LanTransferHttp.evaluateHead(HttpRequestHead("POST", "/", "HTTP/1.1", mapOf("host" to host)), host, session, tokens, 1_000L),
            ).response.status,
        )
        assertEquals(
            405,
            assertIs<RouteAction.Respond>(
                LanTransferHttp.evaluateHead(HttpRequestHead("GET", "/unlock", "HTTP/1.1", mapOf("host" to host)), host, session, tokens, 1_000L),
            ).response.status,
        )
        assertEquals(
            405,
            assertIs<RouteAction.Respond>(
                LanTransferHttp.evaluateHead(HttpRequestHead("DELETE", "/profile.json", "HTTP/1.1", mapOf("host" to host)), host, session, tokens, 1_000L),
            ).response.status,
        )
        assertEquals(
            405,
            assertIs<RouteAction.Respond>(
                LanTransferHttp.evaluateHead(HttpRequestHead("POST", "/t/${creds.token}", "HTTP/1.1", mapOf("host" to host)), host, session, tokens, 1_000L),
            ).response.status,
        )
        assertEquals(
            405,
            assertIs<RouteAction.Respond>(
                LanTransferHttp.evaluateHead(HttpRequestHead("PUT", "/t/${creds.token}/profile.json", "HTTP/1.1", mapOf("host" to host)), host, session, tokens, 1_000L),
            ).response.status,
        )
        assertEquals(
            404,
            assertIs<RouteAction.Respond>(
                LanTransferHttp.evaluateHead(HttpRequestHead("GET", "/favicon.ico", "HTTP/1.1", mapOf("host" to host)), host, session, tokens, 1_000L),
            ).response.status,
        )

        // Content-Type enforcement (415) including missing header.
        assertEquals(
            415,
            assertIs<RouteAction.Respond>(
                LanTransferHttp.evaluateHead(
                    HttpRequestHead("POST", "/unlock", "HTTP/1.1", mapOf("host" to host)),
                    host,
                    session,
                    tokens,
                    1_000L,
                ),
            ).response.status,
        )
        assertEquals(
            415,
            assertIs<RouteAction.Respond>(
                LanTransferHttp.evaluateHead(
                    HttpRequestHead("POST", "/profile.json", "HTTP/1.1", mapOf("host" to host, "content-type" to "text/plain")),
                    host,
                    session,
                    tokens,
                    1_000L,
                ),
            ).response.status,
        )
        assertEquals(
            415,
            assertIs<RouteAction.Respond>(
                LanTransferHttp.evaluateHead(
                    HttpRequestHead("POST", "/t/${creds.token}/profile.json", "HTTP/1.1", mapOf("host" to host, "content-type" to "multipart/form-data")),
                    host,
                    session,
                    tokens,
                    1_000L,
                ),
            ).response.status,
        )
    }

    @Test
    fun evaluatesRoutesFramingAuthAndLockout() {
        val session = newSession()

        // GET / -> 200 HTML unlock page.
        val rootResp = assertIs<RouteAction.Respond>(
            LanTransferHttp.evaluateHead(HttpRequestHead("GET", "/", "HTTP/1.1", mapOf("host" to host)), host, session, tokens, 1_000L),
        )
        assertEquals(200, rootResp.response.status)
        assertFalse(rootResp.shouldCloseServer)

        // GET /t/<token> -> 200 HTML helper page.
        val tokenPage = assertIs<RouteAction.Respond>(
            LanTransferHttp.evaluateHead(
                HttpRequestHead("GET", "/t/${creds.token}", "HTTP/1.1", mapOf("host" to host)),
                host,
                session,
                tokens,
                1_000L,
            ),
        )
        assertEquals(200, tokenPage.response.status)

        // GET /t/<token>/profile.json and GET /profile.json with X-Mirror-Code -> ExportProfile.
        assertEquals(
            RouteAction.ExportProfile,
            LanTransferHttp.evaluateHead(
                HttpRequestHead("GET", "/t/${creds.token}/profile.json", "HTTP/1.1", mapOf("host" to host)),
                host,
                session,
                tokens,
                1_000L,
            ),
        )
        assertEquals(
            RouteAction.ExportProfile,
            LanTransferHttp.evaluateHead(
                HttpRequestHead("GET", "/profile.json", "HTTP/1.1", mapOf("host" to host, "x-mirror-code" to creds.formattedCode)),
                host,
                session,
                tokens,
                1_000L,
            ),
        )

        // POST /profile.json with chunked and Expect: 100-continue, plus Content-Length errors.
        val postCodeOk = assertIs<RouteAction.ReadProfileBody>(
            LanTransferHttp.evaluateHead(
                HttpRequestHead(
                    "POST",
                    "/profile.json",
                    "HTTP/1.1",
                    mapOf(
                        "host" to host,
                        "x-mirror-code" to creds.formattedCode,
                        "content-type" to "application/json; charset=utf-8",
                        "transfer-encoding" to "Chunked",
                        "expect" to "100-continue",
                    ),
                ),
                host,
                session,
                tokens,
                1_000L,
            ),
        )
        assertEquals(BodyFraming.CHUNKED, postCodeOk.framing)
        assertTrue(postCodeOk.expectContinue)

        val postTokenOk = assertIs<RouteAction.ReadProfileBody>(
            LanTransferHttp.evaluateHead(
                HttpRequestHead(
                    "POST",
                    "/t/${creds.token}/profile.json",
                    "HTTP/1.1",
                    mapOf(
                        "host" to host,
                        "content-type" to "application/json",
                        "content-length" to "25",
                        "expect" to "other",
                    ),
                ),
                host,
                session,
                tokens,
                1_000L,
            ),
        )
        assertEquals(BodyFraming.CONTENT_LENGTH, postTokenOk.framing)
        assertEquals(25, postTokenOk.contentLength)
        assertFalse(postTokenOk.expectContinue)
        // Only the editor's own send is an edit of this TV; files and curl replace the profile.
        assertFalse(postTokenOk.fromEditor)
        assertFalse(postCodeOk.fromEditor)
        fun profilePost(target: String, extra: Map<String, String>) = assertIs<RouteAction.ReadProfileBody>(
            LanTransferHttp.evaluateHead(
                HttpRequestHead(
                    "POST",
                    target,
                    "HTTP/1.1",
                    mapOf("host" to host, "content-type" to "application/json", "content-length" to "25") + extra,
                ),
                host,
                session,
                tokens,
                1_000L,
            ),
        )
        assertTrue(profilePost("/t/${creds.token}/profile.json", mapOf("x-mirror-editor" to "1")).fromEditor)
        assertFalse(profilePost("/t/${creds.token}/profile.json", mapOf("x-mirror-editor" to "yes")).fromEditor)
        assertFalse(
            profilePost(
                "/profile.json",
                mapOf("x-mirror-code" to creds.formattedCode, "x-mirror-editor" to "1"),
            ).fromEditor,
        )

        // Framing errors: invalid Content-Length, negative, oversized (413), bad Transfer-Encoding, missing both (411).
        val baseHeaders = mapOf(
            "host" to host,
            "x-mirror-code" to creds.formattedCode,
            "content-type" to "application/json",
        )
        assertEquals(
            400,
            assertIs<RouteAction.Respond>(
                LanTransferHttp.evaluateHead(HttpRequestHead("POST", "/profile.json", "HTTP/1.1", baseHeaders + ("content-length" to "abc")), host, session, tokens, 1_000L),
            ).response.status,
        )
        assertEquals(
            400,
            assertIs<RouteAction.Respond>(
                LanTransferHttp.evaluateHead(HttpRequestHead("POST", "/profile.json", "HTTP/1.1", baseHeaders + ("content-length" to "-1")), host, session, tokens, 1_000L),
            ).response.status,
        )
        assertEquals(
            413,
            assertIs<RouteAction.Respond>(
                LanTransferHttp.evaluateHead(
                    HttpRequestHead("POST", "/profile.json", "HTTP/1.1", baseHeaders + ("content-length" to (LanTransferHttp.MAX_PROFILE_BODY_BYTES + 1).toString())),
                    host,
                    session,
                    tokens,
                    1_000L,
                ),
            ).response.status,
        )
        assertEquals(
            400,
            assertIs<RouteAction.Respond>(
                LanTransferHttp.evaluateHead(HttpRequestHead("POST", "/profile.json", "HTTP/1.1", baseHeaders + ("transfer-encoding" to "gzip")), host, session, tokens, 1_000L),
            ).response.status,
        )
        assertEquals(
            411,
            assertIs<RouteAction.Respond>(
                LanTransferHttp.evaluateHead(HttpRequestHead("POST", "/profile.json", "HTTP/1.1", baseHeaders), host, session, tokens, 1_000L),
            ).response.status,
        )

        // Mixed auth failures across unknown /t subpaths, query/fragment, wrong token, missing code -> 5th strike locks.
        assertEquals(
            403,
            assertIs<RouteAction.Respond>(
                LanTransferHttp.evaluateHead(HttpRequestHead("GET", "/t/${creds.token}?q=1", "HTTP/1.1", mapOf("host" to host)), host, session, tokens, 1_000L),
            ).response.status,
        )
        assertEquals(
            403,
            assertIs<RouteAction.Respond>(
                LanTransferHttp.evaluateHead(HttpRequestHead("GET", "/t/${creds.token}#frag", "HTTP/1.1", mapOf("host" to host)), host, session, tokens, 1_000L),
            ).response.status,
        )
        assertEquals(
            403,
            assertIs<RouteAction.Respond>(
                LanTransferHttp.evaluateHead(HttpRequestHead("GET", "/t/", "HTTP/1.1", mapOf("host" to host)), host, session, tokens, 1_000L),
            ).response.status,
        )
        assertEquals(
            403,
            assertIs<RouteAction.Respond>(
                LanTransferHttp.evaluateHead(HttpRequestHead("GET", "/t/wrong/profile.json", "HTTP/1.1", mapOf("host" to host)), host, session, tokens, 1_000L),
            ).response.status,
        )
        val fifth = assertIs<RouteAction.Respond>(
            LanTransferHttp.evaluateHead(HttpRequestHead("GET", "/t/wrong/other", "HTTP/1.1", mapOf("host" to host)), host, session, tokens, 1_000L),
        )
        assertEquals(429, fifth.response.status)
        assertTrue(fifth.shouldCloseServer)

        // Subsequent requests when locked return 429 UNAVAILABLE.
        assertEquals(
            429,
            assertIs<RouteAction.Respond>(
                LanTransferHttp.evaluateHead(HttpRequestHead("GET", "/", "HTTP/1.1", mapOf("host" to host)), host, session, tokens, 1_000L),
            ).response.status,
        )
        assertEquals(
            429,
            assertIs<RouteAction.Respond>(
                LanTransferHttp.evaluateHead(HttpRequestHead("POST", "/unlock", "HTTP/1.1", mapOf("host" to host)), host, session, tokens, 1_000L),
            ).response.status,
        )
        assertEquals(
            429,
            assertIs<RouteAction.Respond>(
                LanTransferHttp.evaluateHead(HttpRequestHead("GET", "/t/${creds.token}", "HTTP/1.1", mapOf("host" to host)), host, session, tokens, 1_000L),
            ).response.status,
        )

        // Test remaining /t/ edge shapes (leading slash after /t/, wrong token on /t/<bad>, missing X-Mirror-Code) on fresh session.
        val s2 = newSession()
        assertEquals(
            403,
            assertIs<RouteAction.Respond>(
                LanTransferHttp.evaluateHead(HttpRequestHead("GET", "/t//profile.json", "HTTP/1.1", mapOf("host" to host)), host, s2, tokens, 1_000L),
            ).response.status,
        )
        assertEquals(
            403,
            assertIs<RouteAction.Respond>(
                LanTransferHttp.evaluateHead(HttpRequestHead("GET", "/t/badtoken", "HTTP/1.1", mapOf("host" to host)), host, s2, tokens, 1_000L),
            ).response.status,
        )
        assertEquals(
            403,
            assertIs<RouteAction.Respond>(
                LanTransferHttp.evaluateHead(HttpRequestHead("GET", "/profile.json", "HTTP/1.1", mapOf("host" to host)), host, s2, tokens, 1_000L),
            ).response.status,
        )

        // Unavailable phases: HANDOFF -> 409, EXPIRED/CLOSED -> 410.
        assertEquals(409, LanTransferHttp.unavailableResponse(TransferPhase.HANDOFF).status)
        assertEquals(429, LanTransferHttp.unavailableResponse(TransferPhase.LOCKED).status)
        assertEquals(410, LanTransferHttp.unavailableResponse(TransferPhase.EXPIRED).status)
        assertEquals(410, LanTransferHttp.unavailableResponse(TransferPhase.CLOSED).status)
    }

    @Test
    fun readsFixedAndChunkedBodiesAndHandlesUnlockForms() {
        val fixed = assertIs<BodyReadResult.Ok>(
            LanTransferHttp.readBody(ByteArrayInputStream("hello".toByteArray()), BodyFraming.CONTENT_LENGTH, 5, 16),
        )
        assertContentEquals("hello".toByteArray(), fixed.bytes)

        val fixedTrunc = assertIs<BodyReadResult.Error>(
            LanTransferHttp.readBody(ByteArrayInputStream("hi".toByteArray()), BodyFraming.CONTENT_LENGTH, 5, 16),
        )
        assertEquals(400, fixedTrunc.response.status)

        // Chunked valid.
        val chunkedOk = assertIs<BodyReadResult.Ok>(
            LanTransferHttp.readBody(
                ByteArrayInputStream("5\r\nhello\r\n6\r\n world\r\n0\r\n\r\n".toByteArray()),
                BodyFraming.CHUNKED,
                0,
                32,
            ),
        )
        assertEquals("hello world", chunkedOk.bytes.toString(Charsets.UTF_8))

        // Chunked errors: malformed header, empty/non-hex/extension, hex overflow, oversized, premature EOF, missing CRLF, bad trailer.
        val badChunked = listOf(
            "" to 400,
            ("f".repeat(40) + "\r\n") to 400,
            "\r\n" to 400,
            "5;ext=1\r\nhello\r\n0\r\n\r\n" to 400,
            "ffffffffffffffff\r\n" to 400,
            "21\r\n" + "a".repeat(33) + "\r\n0\r\n\r\n" to 413,
            "5\r\nhi" to 400,
            "5\r\nhelloXX0\r\n\r\n" to 400,
            "5\r\nhello\rX0\r\n\r\n" to 400,
            "0\r\nTrailer: nope\r\n\r\n" to 400,
            "0\r\n" to 400,
        )
        for ((payload, expectedStatus) in badChunked) {
            val res = assertIs<BodyReadResult.Error>(
                LanTransferHttp.readBody(ByteArrayInputStream(payload.toByteArray()), BodyFraming.CHUNKED, 0, 32),
                "Expected error for chunked payload: $payload",
            )
            assertEquals(expectedStatus, res.response.status, "Unexpected status for: $payload")
        }

        // Form unlock extraction and decoding.
        assertEquals("K7M4-P9W2", LanTransferHttp.extractUnlockCode("other=1&code=K7M4-P9W2&x=2"))
        assertEquals("K7M4 P9W2", LanTransferHttp.extractUnlockCode("code=K7M4+P9W2"))
        assertEquals("K7M4-P9W2", LanTransferHttp.extractUnlockCode("code=K7M4%2dP9W2"))
        assertEquals("K7M4-P9W2", LanTransferHttp.extractUnlockCode("code=K7M4%2DP9W2"))
        assertEquals("A%ZZB%1", LanTransferHttp.extractUnlockCode("code=A%ZZB%1"))
        assertEquals("A%1GB%--%gg", LanTransferHttp.extractUnlockCode("code=A%1GB%--%gg"))
        assertEquals("K7M4-P9W2", LanTransferHttp.extractUnlockCode("  K7M4-P9W2  "))
        assertEquals("=noname", LanTransferHttp.extractUnlockCode("=noname"))

        val session = newSession()
        val okUnlock = LanTransferHttp.handleUnlockBody("code=k7m4-p9w2".toByteArray(), host, session, tokens, 1_000L)
        assertEquals(303, okUnlock.response.status)
        assertEquals("/t/${creds.token}", okUnlock.response.extraHeaders["Location"])

        repeat(4) {
            val fail = LanTransferHttp.handleUnlockBody("code=BAD".toByteArray(), host, session, tokens, 1_000L)
            assertEquals(403, fail.response.status)
            assertFalse(fail.shouldCloseServer)
        }
        val locked = LanTransferHttp.handleUnlockBody("code=BAD".toByteArray(), host, session, tokens, 1_000L)
        assertEquals(429, locked.response.status)
        assertTrue(locked.shouldCloseServer)

        val afterLock = LanTransferHttp.handleUnlockBody("code=k7m4-p9w2".toByteArray(), host, session, tokens, 1_000L)
        assertEquals(429, afterLock.response.status)
    }

    @Test
    fun serializesHardenedResponsesWithoutCorsAndWithEscapedJson() {
        assertEquals("HTTP/1.1 100 Continue\r\n\r\n", LanTransferHttp.CONTINUE_100_BYTES.toString(Charsets.US_ASCII))

        val htmlBytes = LanTransferHttp.serializeResponse(LanTransferHttp.htmlResponse(200, "OK", "<p>ok</p>"))
        val htmlText = htmlBytes.toString(Charsets.UTF_8)
        assertTrue(htmlText.startsWith("HTTP/1.1 200 OK\r\n"))
        assertTrue(htmlText.contains("Cache-Control: no-store\r\n"))
        assertTrue(htmlText.contains("Pragma: no-cache\r\n"))
        assertTrue(htmlText.contains("X-Content-Type-Options: nosniff\r\n"))
        assertTrue(htmlText.contains("X-Frame-Options: DENY\r\n"))
        assertTrue(htmlText.contains("Referrer-Policy: no-referrer\r\n"))
        assertTrue(htmlText.contains("Connection: close\r\n"))
        assertTrue(htmlText.contains("Content-Security-Policy: ${LanTransferHttp.HTML_CSP}\r\n"))
        assertFalse(htmlText.contains("Access-Control-Allow-Origin"))

        val dlBytes = LanTransferHttp.serializeResponse(LanTransferHttp.profileDownloadResponse("{}".toByteArray()))
        val dlText = dlBytes.toString(Charsets.UTF_8)
        assertTrue(dlText.contains("Content-Disposition: attachment; filename=\"mirror-layout.json\"\r\n"))

        val okJson = LanTransferHttp.jsonOk("""Sent "ok" \ done.""")
        assertEquals("""{"ok":true,"message":"Sent \"ok\" \\ done."}""", okJson.body.toString(Charsets.UTF_8))

        val errJson = LanTransferHttp.jsonError(400, "Bad Request", """Bad "field" \ here""")
        assertEquals("""{"ok":false,"error":"Bad \"field\" \\ here"}""", errJson.body.toString(Charsets.UTF_8))
    }
}
