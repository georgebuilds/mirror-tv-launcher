package com.georgebuilds.tvhome.core.profilesync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SyncAssetResolverTest {
    private val ua = "MirrorTV/1.0"
    private val secret = SyncSecret("ghp_secret123".toCharArray())

    @Test fun resolvesRepoPathsAndSameOriginUrlsAndRejectsEscapes() {
        assertEquals("tvs/assets/jf.webp", SyncAssetResolver.resolveRepoPath("tvs/household.json", "assets/jf.webp"))
        assertEquals("assets/jf.webp", SyncAssetResolver.resolveRepoPath("household.json", "assets/jf.webp"))
        assertNull(SyncAssetResolver.resolveRepoPath("tvs/household.json", "../escape.webp"))
        assertNull(SyncAssetResolver.resolveRepoPath("tvs/household.json", "http://192.168.1.1/a.webp"))
        assertNull(SyncAssetResolver.resolveRepoPath("a/".repeat(250) + "m.json", "assets/too-long.webp"))
        assertNull(SyncAssetResolver.resolveRepoPath("bad//manifest.json", "assets/jf.webp"))
        assertNull(SyncAssetResolver.resolveRepoPath("./manifest.json", "assets/jf.webp"))
        assertNull(SyncAssetResolver.resolveRepoPath("../manifest.json", "assets/jf.webp"))

        assertEquals(
            "https://home.example.com/tvs/assets/jf.webp",
            SyncAssetResolver.resolveSameOriginUrl("https://home.example.com/tvs/household.json?sig=1", "assets/jf.webp"),
        )
        assertEquals(
            "https://home.example.com/assets/jf.webp",
            SyncAssetResolver.resolveSameOriginUrl("https://home.example.com", "assets/jf.webp"),
        )
        assertEquals(
            "https://home.example.com:8443/assets/jf.webp",
            SyncAssetResolver.resolveSameOriginUrl("https://home.example.com:8443/household.json", "assets/jf.webp"),
        )
        assertNull(SyncAssetResolver.resolveSameOriginUrl("https://home.example.com/tvs/household.json", "../escape.webp"))
        assertNull(SyncAssetResolver.resolveSameOriginUrl("not a uri://[", "assets/jf.webp"))
        assertNull(SyncAssetResolver.resolveSameOriginUrl("/relative/only.json", "assets/jf.webp"))
        assertNull(SyncAssetResolver.resolveSameOriginUrl("https:///no-host.json", "assets/jf.webp"))
        assertNull(SyncAssetResolver.resolveSameOriginUrl("https://home.example.com/" + "a".repeat(2040) + "/m.json", "a.webp"))
    }

    @Test fun githubAssetUsesContentsRawWithBearerAndConditionalEtag() {
        val source = GitHubSource("georgebuilds", "home-config", "main", "tvs/household.json")
        val attempt = SyncAttempt(Validators(etag = "\"e1\""), secret, 1_000L, ua)
        val req = assertIs<ProviderStep.Request>(SyncAssetResolver.startRepoAsset(source, "assets/jf.webp", attempt))
        assertEquals("GET", req.call.method)
        assertEquals(
            "https://api.github.com/repos/georgebuilds/home-config/contents/tvs/assets/jf.webp?ref=main",
            req.call.url,
        )
        assertEquals("application/vnd.github.raw+json", req.call.header("Accept"))
        assertEquals("Bearer ghp_secret123", req.call.header("Authorization"))
        assertEquals("\"e1\"", req.call.header("If-None-Match"))

        val fetched = assertIs<ProviderStep.Fetched>(
            SyncAssetResolver.nextRepoAsset(source, "assets/jf.webp", req.call, HttpReply(200, mapOf("etag" to "\"e2\""), byteArrayOf(1, 2)), attempt),
        )
        assertEquals("\"e2\"", fetched.validators.etag)
        assertIs<ProviderStep.NotModified>(
            SyncAssetResolver.nextRepoAsset(source, "assets/jf.webp", req.call, HttpReply(304, emptyMap(), null), attempt),
        )
        assertIs<ProviderStep.Failed>(
            SyncAssetResolver.nextRepoAsset(source, "assets/jf.webp", req.call, HttpReply(404, emptyMap(), null), attempt),
        )

        // Unauthenticated GitHub asset request omits Authorization.
        val anonGh = assertIs<ProviderStep.Request>(
            SyncAssetResolver.startRepoAsset(source, "assets/jf.webp", SyncAttempt(Validators(), null, 1L, ua)),
        )
        assertNull(anonGh.call.header("Authorization"))

        // Rejects invalid path, unsafe secret, or invalid source.
        assertIs<ProviderStep.Failed>(SyncAssetResolver.startRepoAsset(source, "../bad.webp", attempt))
        assertIs<ProviderStep.Failed>(
            SyncAssetResolver.startRepoAsset(source, "assets/jf.webp", SyncAttempt(Validators(), SyncSecret("bad\ntoken".toCharArray()), 1L, ua)),
        )
        assertIs<ProviderStep.Failed>(
            SyncAssetResolver.startRepoAsset(source.copy(owner = "-bad"), "assets/jf.webp", SyncAttempt(Validators(), null, 1L, ua)),
        )
        assertIs<ProviderStep.Failed>(
            SyncAssetResolver.startRepoAsset(source.copy(path = "a/".repeat(250) + "m.json"), "assets/jf.webp", SyncAttempt(Validators(), null, 1L, ua)),
        )
    }

    @Test fun gitlabAssetDoesHeadBlobCheckThenRawGetWithPrivateToken() {
        val source = GitLabSource("https://gitlab.com", "grp/home", "main", "tvs/household.json")
        val attempt = SyncAttempt(Validators(etag = "\"g1\"", blobId = "blob-old"), secret, 1_000L, ua)
        val head = assertIs<ProviderStep.Request>(SyncAssetResolver.startRepoAsset(source, "assets/jf.webp", attempt))
        assertEquals("HEAD", head.call.method)
        assertEquals("ghp_secret123", head.call.header("PRIVATE-TOKEN"))
        assertTrue(head.call.url.contains("tvs%2Fassets%2Fjf.webp?ref=main"))

        // Same blob ID -> NotModified without GET.
        assertIs<ProviderStep.NotModified>(
            SyncAssetResolver.nextRepoAsset(source, "assets/jf.webp", head.call, HttpReply(200, mapOf("x-gitlab-blob-id" to "blob-old"), null), attempt),
        )
        assertIs<ProviderStep.NotModified>(
            SyncAssetResolver.nextRepoAsset(source, "assets/jf.webp", head.call, HttpReply(304, emptyMap(), null), attempt),
        )
        assertIs<ProviderStep.Failed>(
            SyncAssetResolver.nextRepoAsset(source, "assets/jf.webp", head.call, HttpReply(500, emptyMap(), null), attempt),
        )

        // Changed or absent blob ID -> raw GET.
        val getStepNoHeader = assertIs<ProviderStep.Request>(
            SyncAssetResolver.nextRepoAsset(source, "assets/jf.webp", head.call, HttpReply(200, emptyMap(), null), attempt),
        )
        assertEquals("GET", getStepNoHeader.call.method)
        val getStep = assertIs<ProviderStep.Request>(
            SyncAssetResolver.nextRepoAsset(source, "assets/jf.webp", head.call, HttpReply(200, mapOf("x-gitlab-blob-id" to "blob-new"), null), attempt),
        )
        assertEquals("GET", getStep.call.method)
        assertTrue(getStep.call.url.contains("/raw?ref=main"))
        // Unauthenticated GitLab asset request omits PRIVATE-TOKEN.
        val anonGl = assertIs<ProviderStep.Request>(
            SyncAssetResolver.startRepoAsset(source, "assets/jf.webp", SyncAttempt(Validators(), null, 1L, ua)),
        )
        assertNull(anonGl.call.header("PRIVATE-TOKEN"))
        assertIs<ProviderStep.Fetched>(
            SyncAssetResolver.nextRepoAsset(source, "assets/jf.webp", getStep.call, HttpReply(200, emptyMap(), byteArrayOf(9)), attempt),
        )
        assertIs<ProviderStep.Failed>(
            SyncAssetResolver.nextRepoAsset(source, "assets/jf.webp", getStep.call, HttpReply(404, emptyMap(), null), attempt),
        )

        // Error branches.
        assertIs<ProviderStep.Failed>(
            SyncAssetResolver.startRepoAsset(source, "assets/jf.webp", SyncAttempt(Validators(), SyncSecret("bad\ntoken".toCharArray()), 1L, ua)),
        )
        assertIs<ProviderStep.Failed>(
            SyncAssetResolver.startRepoAsset(source.copy(project = "bad"), "assets/jf.webp", SyncAttempt(Validators(), null, 1L, ua)),
        )
        assertIs<ProviderStep.Failed>(
            SyncAssetResolver.startRepoAsset(source.copy(path = "a/".repeat(250) + "m.json"), "assets/jf.webp", SyncAttempt(Validators(), null, 1L, ua)),
        )
    }

    @Test fun httpAssetEnforcesSameOriginAndAuthRules() {
        val bearerSrc = HttpSource("https://cfg.example.com/tvs/manifest.json", HttpAuth.Bearer)
        val attempt = SyncAttempt(Validators(etag = "\"h1\"", lastModified = "Mon, 01 Jan 2026 00:00:00 GMT"), secret, 1_000L, ua)
        val req = assertIs<ProviderStep.Request>(SyncAssetResolver.startRepoAsset(bearerSrc, "assets/jf.webp", attempt))
        assertEquals("https://cfg.example.com/tvs/assets/jf.webp", req.call.url)
        assertEquals("Bearer ghp_secret123", req.call.header("Authorization"))
        assertEquals("\"h1\"", req.call.header("If-None-Match"))
        assertEquals("Mon, 01 Jan 2026 00:00:00 GMT", req.call.header("If-Modified-Since"))

        val headerSrc = HttpSource("https://cfg.example.com/tvs/manifest.json", HttpAuth.Header("X-Token"))
        val headerReq = assertIs<ProviderStep.Request>(SyncAssetResolver.startRepoAsset(headerSrc, "assets/jf.webp", attempt))
        assertEquals("ghp_secret123", headerReq.call.header("X-Token"))

        val noneSrc = HttpSource("http://192.168.50.20:8080/tvs/manifest.json", HttpAuth.None)
        val noneReq = assertIs<ProviderStep.Request>(
            SyncAssetResolver.startRepoAsset(noneSrc, "assets/jf.webp", SyncAttempt(Validators(), null, 1_000L, ua)),
        )
        assertNull(noneReq.call.header("Authorization"))
        assertNull(noneReq.call.header("If-Modified-Since"))
        assertIs<ProviderStep.Fetched>(
            SyncAssetResolver.nextRepoAsset(noneSrc, "assets/jf.webp", noneReq.call, HttpReply(200, emptyMap(), byteArrayOf(7)), attempt),
        )

        // Missing or unsafe secret when auth is required, or HTTP with auth.
        assertEquals(
            ProviderStep.Failed(SyncError.NeedsCredential),
            SyncAssetResolver.startRepoAsset(bearerSrc, "assets/jf.webp", SyncAttempt(Validators(), null, 1L, ua)),
        )
        assertEquals(
            ProviderStep.Failed(SyncError.NeedsCredential),
            SyncAssetResolver.startRepoAsset(bearerSrc, "assets/jf.webp", SyncAttempt(Validators(), SyncSecret("bad\ntoken".toCharArray()), 1L, ua)),
        )
        assertIs<ProviderStep.Failed>(
            SyncAssetResolver.startRepoAsset(HttpSource("http://192.168.50.20/m.json", HttpAuth.Bearer), "assets/jf.webp", attempt),
        )
        assertIs<ProviderStep.Failed>(
            SyncAssetResolver.startRepoAsset(HttpSource("not a url", HttpAuth.None), "assets/jf.webp", attempt),
        )
    }

    @Test fun lanThumbnailIsStrictlyUnauthenticatedAndRejectsPublicUrls() {
        val lanUrl = "http://192.168.50.20:8080/thumbs/jf.webp"
        val req = assertIs<ProviderStep.Request>(
            SyncAssetResolver.startLanThumbnail(lanUrl, Validators(etag = "\"l1\"", lastModified = "Tue, 02 Jan 2026 00:00:00 GMT"), ua),
        )
        assertEquals("GET", req.call.method)
        assertEquals(lanUrl, req.call.url)
        assertNull(req.call.header("Authorization"))
        assertNull(req.call.header("PRIVATE-TOKEN"))
        assertEquals("\"l1\"", req.call.header("If-None-Match"))
        assertEquals("Tue, 02 Jan 2026 00:00:00 GMT", req.call.header("If-Modified-Since"))

        assertIs<ProviderStep.Fetched>(SyncAssetResolver.nextLanThumbnail(HttpReply(200, emptyMap(), byteArrayOf(5)), Validators(), 100L))
        assertIs<ProviderStep.NotModified>(SyncAssetResolver.nextLanThumbnail(HttpReply(304, emptyMap(), null), Validators(), 100L))
        assertIs<ProviderStep.Failed>(SyncAssetResolver.nextLanThumbnail(HttpReply(302, emptyMap(), null), Validators(), 100L))

        // Public HTTPS and non-LAN URLs are rejected.
        assertIs<ProviderStep.Failed>(SyncAssetResolver.startLanThumbnail("https://cdn.example.com/jf.webp", Validators(), ua))
        assertIs<ProviderStep.Failed>(SyncAssetResolver.startLanThumbnail("http://127.0.0.1:8080/jf.webp", Validators(), ua, allowDebugLoopback = false))

        // Debug loopback allowed only when flag is true and valid image extension.
        assertIs<ProviderStep.Request>(SyncAssetResolver.startLanThumbnail("http://127.0.0.1:8080/jf.webp", Validators(), ua, allowDebugLoopback = true))
        assertIs<ProviderStep.Request>(SyncAssetResolver.startLanThumbnail("http://localhost:8080/jf.png", Validators(), ua, allowDebugLoopback = true))
        assertIs<ProviderStep.Request>(SyncAssetResolver.startLanThumbnail("http://127.0.0.1:8080/jf.jpg", Validators(), ua, allowDebugLoopback = true))
        assertIs<ProviderStep.Request>(SyncAssetResolver.startLanThumbnail("http://127.0.0.1:8080/jf.jpeg", Validators(), ua, allowDebugLoopback = true))
        assertIs<ProviderStep.Failed>(SyncAssetResolver.startLanThumbnail("http://127.0.0.1:8080/jf.gif", Validators(), ua, allowDebugLoopback = true))
        assertIs<ProviderStep.Failed>(SyncAssetResolver.startLanThumbnail("http://127.0.0.1:8080/jf.webp?q=1", Validators(), ua, allowDebugLoopback = true))
        assertIs<ProviderStep.Failed>(SyncAssetResolver.startLanThumbnail("https://public.example.com/jf.webp", Validators(), ua, allowDebugLoopback = true))
    }
}
