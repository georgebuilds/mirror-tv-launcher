package com.georgebuilds.tvhome.pilot

import com.georgebuilds.tvhome.core.profilesync.GitBlob
import com.georgebuilds.tvhome.core.profilesync.GitHubSource
import com.georgebuilds.tvhome.core.profilesync.GitLabSource
import com.georgebuilds.tvhome.core.profilesync.HttpAuth
import com.georgebuilds.tvhome.core.profilesync.HttpCall
import com.georgebuilds.tvhome.core.profilesync.HttpSource
import com.georgebuilds.tvhome.core.profilesync.ProviderStep
import com.georgebuilds.tvhome.core.profilesync.SyncEngine
import com.georgebuilds.tvhome.core.profilesync.SyncError
import com.georgebuilds.tvhome.core.profilesync.SyncHttp
import com.georgebuilds.tvhome.core.profilesync.SyncSecret
import com.georgebuilds.tvhome.core.profilesync.Validators
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.ServerSocket
import java.net.SocketAddress
import java.net.URI
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.GZIPOutputStream

class OkHttpSyncTransportTest {
    private lateinit var server: MockWebServer
    private lateinit var transport: OkHttpSyncTransport

    @Before fun setUp() {
        server = MockWebServer()
        server.start()
        transport = OkHttpSyncTransport()
    }

    @After fun tearDown() {
        transport.cancelAll()
        server.close()
    }

    private fun serverBaseUrl(): String = server.url("").toString().trimEnd('/')

    private fun githubTransport(
        instance: OkHttpSyncTransport = transport,
        cancellation: OkHttpSyncTransport.CancellationHandle? = null,
    ): (HttpCall) -> com.georgebuilds.tvhome.core.profilesync.HttpReply = { call ->
        assertTrue("Expected api.github.com URL, got ${call.url}", call.url.startsWith("https://api.github.com/"))
        val rewritten = call.copy(url = serverBaseUrl() + call.url.removePrefix("https://api.github.com"))
        instance.execute(rewritten, cancellation)
    }

    private fun gzip(bytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(bytes) }
        return out.toByteArray()
    }

    @Test fun defaultClientEnforcesSecurityAndTimeoutPolicy() {
        val client = OkHttpSyncTransport.baseClientBuilder().build()
        assertFalse(client.followRedirects)
        assertFalse(client.followSslRedirects)
        assertFalse(client.retryOnConnectionFailure)
        assertEquals(5_000, client.connectTimeoutMillis)
        assertEquals(10_000, client.readTimeoutMillis)
        assertEquals(15_000, client.callTimeoutMillis)
        assertNull(client.cache)
        assertTrue(client.interceptors.isEmpty())
        assertTrue(client.networkInterceptors.isEmpty())
    }

    @Test fun proxySelectorUsesSystemProxyForPublicHostsAndNoProxyForLan() {
        val corpProxy = Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved("proxy.corp.example", 8080))
        val fakeSystem = object : ProxySelector() {
            override fun select(uri: URI?): List<Proxy> = listOf(corpProxy)
            override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) = Unit
        }
        val selector = OkHttpSyncTransport.SyncProxySelector { fakeSystem }

        assertEquals(listOf(corpProxy), selector.select(URI("https://api.github.com/repos/a/b/contents/p.json")))
        assertEquals(listOf(corpProxy), selector.select(URI("https://gitlab.example.com/api/v4/projects")))
        assertEquals(listOf(Proxy.NO_PROXY), selector.select(URI("http://192.168.0.201:8789/profile.json")))
        assertEquals(listOf(Proxy.NO_PROXY), selector.select(URI("http://10.0.0.5/profile.json")))
        assertEquals(listOf(Proxy.NO_PROXY), selector.select(URI("http://172.16.1.2/profile.json")))
        assertEquals(listOf(Proxy.NO_PROXY), selector.select(URI("http://127.0.0.1:8080/profile.json")))
        assertEquals(listOf(Proxy.NO_PROXY), selector.select(URI("http://localhost:8080/profile.json")))

        val fallbackSelector = OkHttpSyncTransport.SyncProxySelector { null }
        assertEquals(listOf(Proxy.NO_PROXY), fallbackSelector.select(URI("https://api.github.com/")))
    }

    @Test fun githubContentsApiHandles200And304AndErrorMappings() {
        val source = GitHubSource("georgebuilds", "home-config", "main", "tvs/office.json")
        val payload = """{"version":3,"order":[]}""".toByteArray(Charsets.UTF_8)
        val secret = SyncSecret("github_pat_testtoken123".toCharArray())

        // 200 OK
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .addHeader("ETag", "\"etag-gh-1\"")
                .body(payload.toString(Charsets.UTF_8))
                .build(),
        )
        val step200 = SyncEngine.run(
            source = source,
            validators = Validators(etag = "\"etag-prev\""),
            secret = secret,
            transport = githubTransport(),
            nowMs = 1_000_000L,
            userAgent = SyncHttp.userAgent("0.1-dev"),
        )
        assertTrue(step200 is ProviderStep.Fetched)
        val fetched = step200 as ProviderStep.Fetched
        assertArrayEquals(payload, fetched.bytes)
        assertEquals("\"etag-gh-1\"", fetched.validators.etag)
        assertEquals(GitBlob.sha1(payload), fetched.validators.blobId)
        val req200 = server.takeRequest()
        assertEquals("GET", req200.method)
        assertEquals("/repos/georgebuilds/home-config/contents/tvs/office.json?ref=main", req200.target)
        assertEquals("application/vnd.github.raw+json", req200.headers["Accept"])
        assertEquals("2022-11-28", req200.headers["X-GitHub-Api-Version"])
        assertEquals("Bearer github_pat_testtoken123", req200.headers["Authorization"])
        assertEquals("\"etag-prev\"", req200.headers["If-None-Match"])
        assertEquals(SyncHttp.userAgent("0.1-dev"), req200.headers["User-Agent"])

        // 304 Not Modified
        server.enqueue(MockResponse.Builder().code(304).addHeader("ETag", "\"etag-gh-1\"").build())
        val step304 = SyncEngine.run(source, fetched.validators, secret, githubTransport(), 2_000_000L)
        assertEquals(ProviderStep.NotModified(fetched.validators), step304)
        server.takeRequest()

        // 401 Unauthorized (raw server body must not leak)
        server.enqueue(MockResponse.Builder().code(401).body("Bad credentials echoing github_pat_testtoken123").build())
        val step401 = SyncEngine.run(source, Validators(), secret, githubTransport(), 2_000_000L)
        assertEquals(ProviderStep.Failed(SyncError.Auth(401)), step401)
        server.takeRequest()

        // 403 Auth (no rate-limit header)
        server.enqueue(MockResponse.Builder().code(403).body("Resource not accessible by personal access token").build())
        val step403Auth = SyncEngine.run(source, Validators(), secret, githubTransport(), 2_000_000L)
        assertEquals(ProviderStep.Failed(SyncError.Auth(403)), step403Auth)
        server.takeRequest()

        // 403 Rate-limited
        val nowMs = 1_700_000_000_000L
        val resetEpochSec = (nowMs / 1000L) + 120L
        server.enqueue(
            MockResponse.Builder()
                .code(403)
                .addHeader("X-RateLimit-Remaining", "0")
                .addHeader("X-RateLimit-Reset", resetEpochSec.toString())
                .body("API rate limit exceeded")
                .build(),
        )
        val step403Rate = SyncEngine.run(source, Validators(), secret, githubTransport(), nowMs)
        assertEquals(ProviderStep.Failed(SyncError.RateLimited(resetEpochSec * 1000L)), step403Rate)
        server.takeRequest()

        // 404 Not Found
        server.enqueue(MockResponse.Builder().code(404).body("Not Found").build())
        val step404 = SyncEngine.run(source, Validators(), secret, githubTransport(), nowMs)
        assertEquals(ProviderStep.Failed(SyncError.NotFound), step404)
        server.takeRequest()

        // 302 Redirect must NOT be followed
        val requestsBeforeRedirect = server.requestCount
        server.enqueue(
            MockResponse.Builder()
                .code(302)
                .addHeader("Location", "${serverBaseUrl()}/redirected-target")
                .build(),
        )
        val step302 = SyncEngine.run(source, Validators(), secret, githubTransport(), nowMs)
        assertEquals(ProviderStep.Failed(SyncError.Redirected(302)), step302)
        assertEquals(requestsBeforeRedirect + 1, server.requestCount)
        server.takeRequest()

        // 500 Server Error (even with huge body > 512 KiB, error body is ignored so Server(500) is returned)
        val hugeErrorBody = "x".repeat(SyncHttp.MAX_BYTES + 4096)
        server.enqueue(MockResponse.Builder().code(500).body(hugeErrorBody).build())
        val step500 = SyncEngine.run(source, Validators(), secret, githubTransport(), nowMs)
        assertEquals(ProviderStep.Failed(SyncError.Server(500)), step500)
        server.takeRequest()

        secret.wipe()
    }

    @Test fun gitlabTwoStepHeadAndRawGetHandlesShortCircuitFetchAnd429() {
        val source = GitLabSource(
            baseUrl = serverBaseUrl(),
            project = "home/tv-config",
            ref = "main",
            path = "tvs/office.json",
        )
        val secret = SyncSecret("glpat-testtoken999".toCharArray())
        val body = """{"version":3,"order":["a/b"]}""".toByteArray(Charsets.UTF_8)
        val blobId = GitBlob.sha1(body)

        // 1) HEAD short-circuit when X-Gitlab-Blob-Id matches stored validator
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .addHeader("X-Gitlab-Blob-Id", blobId)
                .addHeader("ETag", "\"gl-etag-1\"")
                .build(),
        )
        val shortCircuit = SyncEngine.run(
            source = source,
            validators = Validators(etag = "\"gl-etag-0\"", blobId = blobId),
            secret = secret,
            transport = transport.asTransport(),
            nowMs = 1_000_000L,
            allowDebugLoopback = true,
        )
        assertTrue(shortCircuit is ProviderStep.NotModified)
        assertEquals(1, server.requestCount)
        val headReq = server.takeRequest()
        assertEquals("HEAD", headReq.method)
        assertEquals("/api/v4/projects/home%2Ftv-config/repository/files/tvs%2Foffice.json?ref=main", headReq.target)
        assertEquals("glpat-testtoken999", headReq.headers["PRIVATE-TOKEN"])
        assertEquals("\"gl-etag-0\"", headReq.headers["If-None-Match"])

        // 2) HEAD reports new blobId -> Step 2 GET .../raw fetches bytes
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .addHeader("X-Gitlab-Blob-Id", blobId)
                .build(),
        )
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .addHeader("ETag", "\"gl-etag-2\"")
                .body(body.toString(Charsets.UTF_8))
                .build(),
        )
        val fetchedStep = SyncEngine.run(
            source = source,
            validators = Validators(blobId = "0000000000000000000000000000000000000000"),
            secret = secret,
            transport = transport.asTransport(),
            nowMs = 2_000_000L,
            allowDebugLoopback = true,
        )
        assertTrue(fetchedStep is ProviderStep.Fetched)
        val fetched = fetchedStep as ProviderStep.Fetched
        assertArrayEquals(body, fetched.bytes)
        assertEquals(blobId, fetched.validators.blobId)
        assertEquals("\"gl-etag-2\"", fetched.validators.etag)
        val headReq2 = server.takeRequest()
        val getReq2 = server.takeRequest()
        assertEquals("HEAD", headReq2.method)
        assertEquals("GET", getReq2.method)
        assertEquals("/api/v4/projects/home%2Ftv-config/repository/files/tvs%2Foffice.json/raw?ref=main", getReq2.target)
        assertEquals("glpat-testtoken999", getReq2.headers["PRIVATE-TOKEN"])

        // 3) 429 Too Many Requests with Retry-After
        server.enqueue(
            MockResponse.Builder()
                .code(429)
                .addHeader("Retry-After", "45")
                .build(),
        )
        val rateLimited = SyncEngine.run(
            source = source,
            validators = Validators(),
            secret = secret,
            transport = transport.asTransport(),
            nowMs = 3_000_000L,
            allowDebugLoopback = true,
        )
        assertEquals(ProviderStep.Failed(SyncError.RateLimited(3_045_000L)), rateLimited)
        server.takeRequest()

        // 4) 401 and 404 map cleanly
        server.enqueue(MockResponse.Builder().code(401).build())
        assertEquals(
            ProviderStep.Failed(SyncError.Auth(401)),
            SyncEngine.run(source, Validators(), secret, transport.asTransport(), 3_000_000L, allowDebugLoopback = true),
        )
        server.takeRequest()

        server.enqueue(MockResponse.Builder().code(404).build())
        assertEquals(
            ProviderStep.Failed(SyncError.NotFound),
            SyncEngine.run(source, Validators(), secret, transport.asTransport(), 3_000_000L, allowDebugLoopback = true),
        )
        server.takeRequest()

        secret.wipe()
    }

    @Test fun genericHttpSupportsBearerCustomHeaderAndUnauthenticatedLan() {
        val body = """{"version":3,"order":[]}""".toByteArray(Charsets.UTF_8)
        val url = "${serverBaseUrl()}/mirror-v3.json"

        // Bearer auth
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .addHeader("ETag", "\"http-1\"")
                .addHeader("Last-Modified", "Fri, 18 Dec 2026 12:00:00 GMT")
                .body(body.toString(Charsets.UTF_8))
                .build(),
        )
        val bearerSecret = SyncSecret("my-bearer-secret".toCharArray())
        val bearerStep = SyncEngine.run(
            source = HttpSource(url, HttpAuth.Bearer),
            validators = Validators(),
            secret = bearerSecret,
            transport = transport.asTransport(),
            nowMs = 1_000L,
            allowDebugLoopback = true,
        )
        assertTrue(bearerStep is ProviderStep.Fetched)
        assertArrayEquals(body, (bearerStep as ProviderStep.Fetched).bytes)
        val bearerReq = server.takeRequest()
        assertEquals("Bearer my-bearer-secret", bearerReq.headers["Authorization"])
        bearerSecret.wipe()

        // Custom header auth
        server.enqueue(MockResponse.Builder().code(200).body(body.toString(Charsets.UTF_8)).build())
        val customSecret = SyncSecret("custom-api-key-value".toCharArray())
        val customStep = SyncEngine.run(
            source = HttpSource(url, HttpAuth.Header("X-Mirror-Key")),
            validators = Validators(),
            secret = customSecret,
            transport = transport.asTransport(),
            nowMs = 1_000L,
            allowDebugLoopback = true,
        )
        assertTrue(customStep is ProviderStep.Fetched)
        val customReq = server.takeRequest()
        assertEquals("custom-api-key-value", customReq.headers["X-Mirror-Key"])
        assertNull(customReq.headers["Authorization"])
        customSecret.wipe()

        // Unauthenticated LAN with validators -> 304
        server.enqueue(MockResponse.Builder().code(304).build())
        val lanStep = SyncEngine.run(
            source = HttpSource(url, HttpAuth.None),
            validators = Validators(etag = "\"http-1\"", lastModified = "Fri, 18 Dec 2026 12:00:00 GMT"),
            secret = null,
            transport = transport.asTransport(),
            nowMs = 2_000L,
            allowDebugLoopback = true,
        )
        assertTrue(lanStep is ProviderStep.NotModified)
        val lanReq = server.takeRequest()
        assertNull(lanReq.headers["Authorization"])
        assertEquals("\"http-1\"", lanReq.headers["If-None-Match"])
        assertEquals("Fri, 18 Dec 2026 12:00:00 GMT", lanReq.headers["If-Modified-Since"])
    }

    @Test fun enforces512KiBBodyCapForContentLengthChunkedAndGzipBodies() {
        val url = "${serverBaseUrl()}/profile.json"
        val source = HttpSource(url, HttpAuth.None)

        // Exact 512 KiB succeeds
        val exactCap = ByteArray(SyncHttp.MAX_BYTES) { 'a'.code.toByte() }
        server.enqueue(MockResponse.Builder().code(200).body(Buffer().write(exactCap)).build())
        val okStep = SyncEngine.run(source, Validators(), null, transport.asTransport(), 1_000L, allowDebugLoopback = true)
        assertTrue(okStep is ProviderStep.Fetched)
        assertEquals(SyncHttp.MAX_BYTES, (okStep as ProviderStep.Fetched).bytes.size)
        server.takeRequest()

        // 512 KiB + 1 with explicit Content-Length -> TooLarge
        val overCap = ByteArray(SyncHttp.MAX_BYTES + 1) { 'b'.code.toByte() }
        server.enqueue(MockResponse.Builder().code(200).body(Buffer().write(overCap)).build())
        val tooLargeLength = SyncEngine.run(source, Validators(), null, transport.asTransport(), 1_000L, allowDebugLoopback = true)
        assertEquals(ProviderStep.Failed(SyncError.TooLarge), tooLargeLength)
        server.takeRequest()

        // 512 KiB + 1 chunked (no Content-Length) -> TooLarge via streaming cap
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .chunkedBody(Buffer().write(overCap), 16 * 1024)
                .build(),
        )
        val tooLargeChunked = SyncEngine.run(source, Validators(), null, transport.asTransport(), 1_000L, allowDebugLoopback = true)
        assertEquals(ProviderStep.Failed(SyncError.TooLarge), tooLargeChunked)
        server.takeRequest()

        // Valid gzipped body under cap decompresses transparently
        val smallJson = """{"version":3,"order":["a/b"]}""".toByteArray(Charsets.UTF_8)
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .addHeader("Content-Encoding", "gzip")
                .body(Buffer().write(gzip(smallJson)))
                .build(),
        )
        val okGzip = SyncEngine.run(source, Validators(), null, transport.asTransport(), 1_000L, allowDebugLoopback = true)
        assertTrue(okGzip is ProviderStep.Fetched)
        assertArrayEquals(smallJson, (okGzip as ProviderStep.Fetched).bytes)
        server.takeRequest()

        // Gzipped bomb: tiny compressed payload (< 2 KiB), decompressed size 512 KiB + 1 -> TooLarge!
        val gzipOverCap = gzip(overCap)
        assertTrue("Expected compressed gzip to be much smaller than cap", gzipOverCap.size < 4096)
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .addHeader("Content-Encoding", "gzip")
                .body(Buffer().write(gzipOverCap))
                .build(),
        )
        val tooLargeGzip = SyncEngine.run(source, Validators(), null, transport.asTransport(), 1_000L, allowDebugLoopback = true)
        assertEquals(ProviderStep.Failed(SyncError.TooLarge), tooLargeGzip)
        server.takeRequest()
    }

    @Test fun mapsTimeoutsOfflineAndImmediateCancellationCleanly() {
        val url = "${serverBaseUrl()}/slow.json"
        val source = HttpSource(url, HttpAuth.None)

        // Timeout maps to SyncError.Timeout
        val fastTimeoutClient = OkHttpSyncTransport.baseClientBuilder()
            .readTimeout(200, TimeUnit.MILLISECONDS)
            .callTimeout(300, TimeUnit.MILLISECONDS)
            .build()
        val fastTransport = OkHttpSyncTransport(fastTimeoutClient)
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .headersDelay(1_500, TimeUnit.MILLISECONDS)
                .body("{}")
                .build(),
        )
        val timeoutStep = SyncEngine.run(source, Validators(), null, fastTransport.asTransport(), 1_000L, allowDebugLoopback = true)
        assertEquals(ProviderStep.Failed(SyncError.Timeout), timeoutStep)

        // Pre-cancelled handle fails immediately without sending a request
        val preCancelled = OkHttpSyncTransport.CancellationHandle()
        preCancelled.cancel()
        assertTrue(preCancelled.isCancelled)
        val countBefore = server.requestCount
        val preCancelledStep = SyncEngine.run(
            source = source,
            validators = Validators(),
            secret = null,
            transport = transport.asTransport(preCancelled),
            nowMs = 1_000L,
            allowDebugLoopback = true,
        )
        assertEquals(ProviderStep.Failed(SyncError.Offline), preCancelledStep)
        assertEquals(countBefore, server.requestCount)

        // In-flight cancellation aborts a stalled request immediately
        val cancelServer = MockWebServer()
        cancelServer.start()
        try {
            cancelServer.enqueue(
                MockResponse.Builder()
                    .code(200)
                    .headersDelay(10, TimeUnit.SECONDS)
                    .body("{}")
                    .build(),
            )
            val cancelSource = HttpSource(cancelServer.url("/stalled.json").toString(), HttpAuth.None)
            val handle = OkHttpSyncTransport.CancellationHandle()
            val done = CountDownLatch(1)
            val resultRef = AtomicReference<ProviderStep>()
            val executor = Executors.newSingleThreadExecutor()
            try {
                executor.execute {
                    resultRef.set(
                        SyncEngine.run(
                            source = cancelSource,
                            validators = Validators(),
                            secret = null,
                            transport = transport.asTransport(handle),
                            nowMs = 1_000L,
                            allowDebugLoopback = true,
                        ),
                    )
                    done.countDown()
                }
                // Wait until the server actually receives the request, then cancel it.
                assertNotNull(cancelServer.takeRequest(3, TimeUnit.SECONDS))
                handle.cancel()
                assertTrue("Cancelled call did not terminate promptly", done.await(3, TimeUnit.SECONDS))
                assertTrue(handle.isCancelled)
                assertEquals(ProviderStep.Failed(SyncError.Offline), resultRef.get())
            } finally {
                executor.shutdownNow()
            }
        } finally {
            cancelServer.close()
        }

        // Unreachable port maps to SyncError.Offline
        val unusedPort = ServerSocket(0).use { it.localPort }
        val offlineSource = HttpSource("http://127.0.0.1:$unusedPort/profile.json", HttpAuth.None)
        val offlineStep = SyncEngine.run(offlineSource, Validators(), null, transport.asTransport(), 1_000L, allowDebugLoopback = true)
        assertEquals(ProviderStep.Failed(SyncError.Offline), offlineStep)

        // cancelAll() aborts an in-flight request without a CancellationHandle
        val cancelAllServer = MockWebServer()
        cancelAllServer.start()
        try {
            cancelAllServer.enqueue(
                MockResponse.Builder()
                    .code(200)
                    .headersDelay(10, TimeUnit.SECONDS)
                    .body("{}")
                    .build(),
            )
            val allSource = HttpSource(cancelAllServer.url("/cancel-all.json").toString(), HttpAuth.None)
            val done = CountDownLatch(1)
            val resultRef = AtomicReference<ProviderStep>()
            val executor = Executors.newSingleThreadExecutor()
            try {
                executor.execute {
                    resultRef.set(
                        SyncEngine.run(
                            source = allSource,
                            validators = Validators(),
                            secret = null,
                            transport = transport.asTransport(),
                            nowMs = 1_000L,
                            allowDebugLoopback = true,
                        ),
                    )
                    done.countDown()
                }
                assertNotNull(cancelAllServer.takeRequest(3, TimeUnit.SECONDS))
                transport.cancelAll()
                assertTrue("cancelAll() did not abort in-flight call", done.await(3, TimeUnit.SECONDS))
                assertEquals(ProviderStep.Failed(SyncError.Offline), resultRef.get())
            } finally {
                executor.shutdownNow()
            }
        } finally {
            cancelAllServer.close()
        }
    }
}
