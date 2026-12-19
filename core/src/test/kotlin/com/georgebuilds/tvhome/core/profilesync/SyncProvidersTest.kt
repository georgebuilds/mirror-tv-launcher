package com.georgebuilds.tvhome.core.profilesync

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SyncProvidersTest {
    private val now = 1_734_567_890_000L
    private val ua = SyncHttp.userAgent("1.2")
    private val body = """{"version":3,"order":[]}""".toByteArray()
    private val blob = GitBlob.sha1(body)

    private fun attempt(validators: Validators = Validators(), secret: String? = null, loopback: Boolean = false) =
        SyncAttempt(validators, secret?.let { SyncSecret(it.toCharArray()) }, now, ua, loopback)

    private fun reply(code: Int, headers: Map<String, String> = emptyMap(), bytes: ByteArray? = null) = HttpReply(code, headers, bytes)

    private fun request(step: ProviderStep): HttpCall = assertIs<ProviderStep.Request>(step).call

    private fun failed(step: ProviderStep): SyncError = assertIs<ProviderStep.Failed>(step).error

    @Test
    fun userAgentAndEncoding() {
        assertEquals("MirrorTV/1.2 (+https://georgebuilds.github.io/mirror-tv-launcher/)", ua)
        assertEquals("a-._~Z9%2F%20%25%C3%A9%2B", SyncHttp.encodeComponent("a-._~Z9/ %é+"))
        assertEquals("tvs/my%20tv.json", SyncHttp.encodePath("tvs/my tv.json"))
    }

    @Test
    fun validatorsAreEchoedOnlyWhenPrintableAndShort() {
        assertEquals("W/\"abc\"", SyncHttp.validator("W/\"abc\""))
        assertEquals("Tue, 17 Dec 2026 10:00:00 GMT", SyncHttp.validator("Tue, 17 Dec 2026 10:00:00 GMT"))
        for (bad in listOf(null, "", " a", "a ", "a\r\nb", "é", "a".repeat(257))) assertNull(SyncHttp.validator(bad), bad)
        assertEquals("a".repeat(256), SyncHttp.validator("a".repeat(256)))
    }

    @Test
    fun statusMappingIsSharedByEveryProvider() {
        for (code in listOf(301, 302, 303, 307, 308)) assertEquals(SyncError.Redirected(code), SyncHttp.error(reply(code), now))
        assertEquals(SyncError.Auth(401), SyncHttp.error(reply(401), now))
        assertEquals(SyncError.Auth(403), SyncHttp.error(reply(403), now))
        assertEquals(SyncError.Auth(403), SyncHttp.error(reply(403, mapOf("x-ratelimit-remaining" to "12")), now))
        assertEquals(SyncError.NotFound, SyncHttp.error(reply(404), now))
        assertEquals(SyncError.NotFound, SyncHttp.error(reply(410), now))
        for (code in listOf(500, 502, 503, 400, 418, 206)) assertEquals(SyncError.Server(code), SyncHttp.error(reply(code), now))
        assertEquals(SyncError.RateLimited(now + 60_000), SyncHttp.error(reply(429), now))
    }

    @Test
    fun rateLimitSignals() {
        fun until(code: Int, vararg headers: Pair<String, String>) = SyncHttp.rateLimitUntil(reply(code, mapOf(*headers)), now)
        assertEquals(now + 30_000, until(403, "retry-after" to " 30 "))
        assertEquals(now, until(429, "retry-after" to "0"))
        assertEquals(now + SyncHttp.MAX_RATE_LIMIT_WAIT_MS, until(429, "retry-after" to "999999999999999"))
        assertNull(until(403, "retry-after" to "-5"))
        assertNull(until(403, "retry-after" to "Wed, 21 Oct 2026 07:28:00 GMT"))
        assertEquals(now + 600_000, until(403, "x-ratelimit-remaining" to "0", "x-ratelimit-reset" to "${now / 1000 + 600}"))
        assertEquals(now + 120_000, until(429, "ratelimit-remaining" to "0", "ratelimit-reset" to "${now / 1000 + 120}"))
        assertEquals(now + 60_000, until(403, "x-ratelimit-remaining" to "0"))
        assertEquals(now, until(403, "x-ratelimit-remaining" to "0", "x-ratelimit-reset" to "5"))
        assertEquals(now, until(403, "x-ratelimit-remaining" to "0", "x-ratelimit-reset" to "-5"))
        assertEquals(now + SyncHttp.MAX_RATE_LIMIT_WAIT_MS,
            until(403, "x-ratelimit-remaining" to "0", "x-ratelimit-reset" to "${Long.MAX_VALUE}"))
        assertEquals(now + 60_000, until(429, "x-ratelimit-reset" to "soon"))
        assertNull(until(403, "x-ratelimit-reset" to "5"))
    }

    @Test
    fun githubBuildsTheContentsRequest() {
        val source = GitHubSource("georgebuilds", "home-config", "feature/tv-sync", "tvs/my office.json")
        val call = request(GitHubProvider.start(source, attempt(Validators(etag = "\"e1\""), secret = "github_pat_x")))
        assertEquals("GET", call.method)
        assertEquals(
            "https://api.github.com/repos/georgebuilds/home-config/contents/tvs/my%20office.json?ref=feature%2Ftv-sync",
            call.url,
        )
        assertEquals(
            listOf(
                "User-Agent" to ua,
                "Accept" to "application/vnd.github.raw+json",
                "X-GitHub-Api-Version" to "2022-11-28",
                "Authorization" to "Bearer github_pat_x",
                "If-None-Match" to "\"e1\"",
            ),
            call.headers,
        )
        assertEquals("Bearer github_pat_x", call.header("authorization"))
        assertNull(call.header("PRIVATE-TOKEN"))
        assertFalse(call.toString().contains("github_pat_x"))
        assertEquals(SyncSourceKind.GITHUB, GitHubProvider.kind)

        val anonymous = request(GitHubProvider.start(source, attempt(Validators(etag = "bad\nvalue"))))
        assertEquals(listOf("User-Agent", "Accept", "X-GitHub-Api-Version"), anonymous.headers.map { it.first })
    }

    @Test
    fun githubInterpretsReplies() {
        val source = GitHubSource("o", "r", "main", "tv.json")
        val validators = Validators(etag = "\"old\"", blobId = "x")
        val call = request(GitHubProvider.start(source, attempt(validators)))
        val fetched = assertIs<ProviderStep.Fetched>(
            GitHubProvider.next(source, call, reply(200, mapOf("etag" to "\"new\"", "last-modified" to "Tue"), body), attempt(validators)),
        )
        assertContentEquals(body, fetched.bytes)
        assertEquals(Validators("\"new\"", "Tue", blob), fetched.validators)
        assertEquals("Fetched(${body.size} bytes, blob ${GitBlob.short(blob)})", fetched.toString())

        assertEquals(ProviderStep.NotModified(validators), GitHubProvider.next(source, call, reply(304), attempt(validators)))
        assertEquals(
            ProviderStep.NotModified(validators.copy(etag = "\"newer\"")),
            GitHubProvider.next(source, call, reply(304, mapOf("etag" to "\"newer\"")), attempt(validators)),
        )
        assertEquals(SyncError.Redirected(301), failed(GitHubProvider.next(source, call, reply(301), attempt())))
        assertEquals(SyncError.Auth(401), failed(GitHubProvider.next(source, call, reply(401), attempt())))
        assertEquals(SyncError.NotFound, failed(GitHubProvider.next(source, call, reply(404), attempt())))
        assertEquals(
            SyncError.RateLimited(now + 5_000),
            failed(GitHubProvider.next(source, call, reply(403, mapOf("retry-after" to "5")), attempt())),
        )
        assertEquals(SyncError.Server(503), failed(GitHubProvider.next(source, call, reply(503), attempt())))
    }

    @Test
    fun fetchedBodiesAreCappedAndMayBeEmpty() {
        val source = GitHubSource("o", "r", "main", "tv.json")
        val call = request(GitHubProvider.start(source, attempt()))
        assertEquals(
            SyncError.TooLarge,
            failed(GitHubProvider.next(source, call, reply(200, bytes = ByteArray(SyncHttp.MAX_BYTES + 1)), attempt())),
        )
        val full = assertIs<ProviderStep.Fetched>(GitHubProvider.next(source, call, reply(200, bytes = ByteArray(SyncHttp.MAX_BYTES)), attempt()))
        assertEquals(SyncHttp.MAX_BYTES, full.bytes.size)
        val empty = assertIs<ProviderStep.Fetched>(GitHubProvider.next(source, call, reply(200), attempt()))
        assertEquals(Validators(blobId = "e69de29bb2d1d6434b8b29ae775ad8c2e48c5391"), empty.validators)
    }

    @Test
    fun providersRejectInvalidSourcesAndUnusableTokens() {
        assertEquals(
            SyncError.Invalid("Check the GitHub owner."),
            failed(GitHubProvider.start(GitHubSource("-", "r", "main", "tv.json"), attempt())),
        )
        assertEquals(
            SyncError.NeedsCredential,
            failed(GitHubProvider.start(GitHubSource("o", "r", "main", "tv.json"), attempt(secret = "has space"))),
        )
        assertEquals(
            SyncError.Invalid("Tokens are sent only over https://."),
            failed(GitLabProvider.start(GitLabSource("http://10.0.0.5", "g/p", "main", "tv.json"), attempt(secret = "glpat-x"))),
        )
    }

    @Test
    fun gitlabChecksWithHeadThenFetchesRaw() {
        val source = GitLabSource(project = "fernandez/home", ref = "main", path = "tvs/office.json")
        val validators = Validators(etag = "\"g1\"", blobId = blob)
        val head = request(GitLabProvider.start(source, attempt(validators, secret = "glpat-x")))
        assertEquals("HEAD", head.method)
        assertEquals("https://gitlab.com/api/v4/projects/fernandez%2Fhome/repository/files/tvs%2Foffice.json?ref=main", head.url)
        assertEquals(listOf("User-Agent" to ua, "PRIVATE-TOKEN" to "glpat-x", "If-None-Match" to "\"g1\""), head.headers)
        assertEquals(SyncSourceKind.GITLAB, GitLabProvider.kind)

        assertEquals(ProviderStep.NotModified(validators), GitLabProvider.next(source, head, reply(304), attempt(validators)))
        assertEquals(
            ProviderStep.NotModified(validators),
            GitLabProvider.next(source, head, reply(200, mapOf("x-gitlab-blob-id" to blob)), attempt(validators)),
        )
        for (headers in listOf(mapOf("x-gitlab-blob-id" to "other"), emptyMap())) {
            val get = request(GitLabProvider.next(source, head, reply(200, headers), attempt(validators, secret = "glpat-x")))
            assertEquals("GET", get.method)
            assertEquals("https://gitlab.com/api/v4/projects/fernandez%2Fhome/repository/files/tvs%2Foffice.json/raw?ref=main", get.url)
            assertEquals(listOf("User-Agent" to ua, "PRIVATE-TOKEN" to "glpat-x"), get.headers)
            val fetched = assertIs<ProviderStep.Fetched>(
                GitLabProvider.next(source, get, reply(200, mapOf("etag" to "\"g2\""), body), attempt(validators)),
            )
            assertEquals(Validators("\"g2\"", null, blob), fetched.validators)
            assertEquals(SyncError.NotFound, failed(GitLabProvider.next(source, get, reply(404), attempt(validators))))
        }
        assertEquals(SyncError.Auth(401), failed(GitLabProvider.next(source, head, reply(401), attempt())))
        assertEquals(
            SyncError.RateLimited(now + 9_000),
            failed(GitLabProvider.next(source, head, reply(429, mapOf("ratelimit-reset" to "${now / 1000 + 9}")), attempt())),
        )
        val anonymous = request(GitLabProvider.start(source.copy(project = "42"), attempt()))
        assertEquals("https://gitlab.com/api/v4/projects/42/repository/files/tvs%2Foffice.json?ref=main", anonymous.url)
        assertEquals(listOf("User-Agent" to ua), anonymous.headers)
    }

    @Test
    fun httpProviderSendsConditionalHeadersAndAuth() {
        val validators = Validators(etag = "\"h1\"", lastModified = "Tue, 17 Dec 2026 10:00:00 GMT")
        val lan = HttpSource("http://192.168.0.201:8789/office.json")
        val call = request(HttpProvider.start(lan, attempt(validators, secret = "ignored")))
        assertEquals(HttpCall("GET", lan.url, listOf(
            "User-Agent" to ua,
            "If-None-Match" to "\"h1\"",
            "If-Modified-Since" to "Tue, 17 Dec 2026 10:00:00 GMT",
        )), call)
        assertEquals(SyncSourceKind.HTTP, HttpProvider.kind)

        val bearer = HttpSource("https://example.com/tv.json?sig=abc", HttpAuth.Bearer)
        val bearerCall = request(HttpProvider.start(bearer, attempt(secret = "t0ken")))
        assertEquals(listOf("User-Agent" to ua, "Authorization" to "Bearer t0ken"), bearerCall.headers)
        assertEquals("HttpCall(GET https://example.com/tv.json?sig=***)", bearerCall.toString())

        val header = HttpSource("https://example.com/tv.json", HttpAuth.Header("X-Api-Key"))
        assertEquals(listOf("User-Agent" to ua, "X-Api-Key" to "t0ken"), request(HttpProvider.start(header, attempt(secret = "t0ken"))).headers)

        assertEquals(SyncError.NeedsCredential, failed(HttpProvider.start(bearer, attempt())))
        assertEquals(SyncError.NeedsCredential, failed(HttpProvider.start(header, attempt(secret = ""))))
        assertEquals(
            SyncError.Invalid("Tokens are sent only over https://."),
            failed(HttpProvider.start(lan.copy(auth = HttpAuth.Bearer), attempt(secret = "t0ken"))),
        )
        assertEquals(
            SyncError.Invalid("Loopback addresses are not allowed."),
            failed(HttpProvider.start(HttpSource("http://127.0.0.1:8080/a.json"), attempt())),
        )
        request(HttpProvider.start(HttpSource("http://127.0.0.1:8080/a.json", HttpAuth.Bearer), attempt(secret = "t", loopback = true)))
    }

    @Test
    fun httpProviderInterpretsReplies() {
        val source = HttpSource("https://example.com/tv.json")
        val validators = Validators(etag = "\"h1\"")
        val call = request(HttpProvider.start(source, attempt(validators)))
        val fetched = assertIs<ProviderStep.Fetched>(
            HttpProvider.next(source, call, reply(200, mapOf("last-modified" to "Wed"), body), attempt(validators)),
        )
        assertEquals(Validators(null, "Wed", blob), fetched.validators)
        assertEquals(ProviderStep.NotModified(validators), HttpProvider.next(source, call, reply(304), attempt(validators)))
        assertEquals(SyncError.Redirected(308), failed(HttpProvider.next(source, call, reply(308), attempt())))
    }

    @Test
    fun registryDispatchesEveryKind() {
        val sources = listOf(
            GitHubSource("o", "r", "main", "tv.json"),
            GitLabSource(project = "g/p", ref = "main", path = "tv.json"),
            HttpSource("https://example.com/tv.json"),
        )
        for (source in sources) {
            val call = request(SyncProviders.start(source, attempt()))
            assertIs<ProviderStep.NotModified>(SyncProviders.next(source, call, reply(304), attempt()))
        }
    }

    @Test
    fun engineRunsProvidersToATerminalStep() {
        val source = GitLabSource(project = "g/p", ref = "main", path = "tv.json")
        val seen = mutableListOf<String>()
        val result = SyncEngine.run(source, Validators(blobId = "old"), SyncSecret("glpat-x".toCharArray()), { call ->
            seen += call.method
            if (call.method == "HEAD") reply(200, mapOf("x-gitlab-blob-id" to blob)) else reply(200, emptyMap(), body)
        }, now)
        assertIs<ProviderStep.Fetched>(result)
        assertEquals(listOf("HEAD", "GET"), seen)
        assertEquals(blob, result.validators.blobId)

        val defaultUa = SyncEngine.run(HttpSource("https://example.com/a.json"), Validators(), null, { call ->
            assertEquals(SyncHttp.userAgent("dev"), call.header("user-agent"))
            reply(304)
        }, now)
        assertIs<ProviderStep.NotModified>(defaultUa)

        val loopback = SyncEngine.run(HttpSource("http://127.0.0.1:1/a.json"), Validators(), null, { reply(200, emptyMap(), body) },
            now, ua, allowDebugLoopback = true)
        assertIs<ProviderStep.Fetched>(loopback)

        val invalid = SyncEngine.run(GitHubSource("-", "r", "main", "tv.json"), Validators(), null, { error("not called") }, now)
        assertEquals(SyncError.Invalid("Check the GitHub owner."), failed(invalid))

        val offline = SyncEngine.run(source, Validators(), null, { throw SyncTransportFailure(SyncError.Offline) }, now)
        assertEquals(SyncError.Offline, failed(offline))
        assertNull(SyncTransportFailure(SyncError.Timeout).message)
        assertTrue(SyncTransportFailure(SyncError.Timeout).stackTrace.isEmpty())
    }

    @Test
    fun engineStopsAfterThreeRequests() {
        var calls = 0
        val call = HttpCall("GET", "https://example.com/a.json", emptyList())
        val result = SyncEngine.drive(ProviderStep.Request(call), { calls++; reply(200) }) { _, _ -> ProviderStep.Request(call) }
        assertEquals(SyncError.Invalid("Too many requests."), failed(result))
        assertEquals(SyncEngine.MAX_REQUESTS, calls)
    }

    @Test
    fun modelsPrintWithoutSecrets() {
        assertEquals("HttpReply(200)", reply(200).toString())
        assertNull(reply(200).header("ETag"))
        assertEquals("v", HttpReply(200, mapOf("etag" to "v"), null).header("ETag"))
        val secretAttempt = attempt(Validators(etag = "e"), secret = "ghp_secret")
        assertEquals("SyncAttempt(Validators(etag=e, lastModified=null, blobId=null), secret=true)", secretAttempt.toString())
        assertEquals("SyncAttempt(Validators(etag=null, lastModified=null, blobId=null), secret=false)", attempt().toString())
        assertFalse(SyncAttempt(Validators(), null, now, ua).allowDebugLoopback)
        assertEquals("Fetched(0 bytes, blob null)", ProviderStep.Fetched(ByteArray(0), Validators()).toString())
        assertEquals(ua, secretAttempt.userAgent)
        assertFalse(secretAttempt.allowDebugLoopback)
    }
}
