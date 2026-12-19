package com.georgebuilds.tvhome.pilot

import com.georgebuilds.tvhome.core.HomeProfile
import com.georgebuilds.tvhome.core.ItemConfig
import com.georgebuilds.tvhome.core.ThumbnailSpec
import com.georgebuilds.tvhome.core.profilesync.GitBlob
import com.georgebuilds.tvhome.core.profilesync.GitHubSource
import com.georgebuilds.tvhome.core.profilesync.GitLabSource
import com.georgebuilds.tvhome.core.profilesync.HttpCall
import com.georgebuilds.tvhome.core.profilesync.HttpReply
import com.georgebuilds.tvhome.core.profilesync.SyncSecret
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ThumbnailFetcherTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun isolatesCredentialsToSyncSourceAndNeverSendsAuthToLanThumbnails() {
        val cache = ThumbnailCache(temp.newFolder("fetch-cache"))
        val recorded = mutableListOf<HttpCall>()
        val fakeWebp = "RIFFxxxxWEBPVP8 0123456789".toByteArray()
        val fetcher = ThumbnailFetcher(
            cache = cache,
            transport = { call ->
                synchronized(recorded) { recorded += call }
                when {
                    call.url.contains("api.github.com") -> HttpReply(200, mapOf("etag" to "\"gh1\""), fakeWebp)
                    call.url.startsWith("http://192.168.1.50/") -> HttpReply(200, mapOf("etag" to "\"lan1\""), fakeWebp)
                    else -> HttpReply(404, emptyMap(), null)
                }
            },
            normalizer = { it },
        )

        val profile = HomeProfile(
            items = mapOf(
                "pkg:org.jellyfin.androidtv" to ItemConfig(thumbnail = ThumbnailSpec("assets/jf.webp")),
                "input:hdmi/1" to ItemConfig(thumbnail = ThumbnailSpec("http://192.168.1.50/thumbs/ps5.webp")),
                "pkg:com.local.app" to ItemConfig(thumbnail = ThumbnailSpec("local:0123456789abcdef")),
            ),
        )
        val gh = GitHubSource("georgebuilds", "home-config", "main", "tvs/office.json")
        val secret = SyncSecret("ghp_top_secret_token".toCharArray())
        val summary = fetcher.fetchBlocking(profile, null, gh, secret)
        assertEquals(2, summary.fetched)
        assertEquals(1, summary.skipped) // local: never touches network
        assertEquals(0, summary.failed)

        val ghCall = recorded.first { it.url.contains("api.github.com") }
        val lanCall = recorded.first { it.url.startsWith("http://192.168.1.50/") }
        val ghAuth = ghCall.headers.firstOrNull { it.first.equals("Authorization", ignoreCase = true) }?.second
        assertTrue(ghAuth?.contains("ghp_top_secret_token") == true)
        assertFalse(lanCall.headers.any { (k, _) -> k.equals("Authorization", ignoreCase = true) || k.equals("PRIVATE-TOKEN", ignoreCase = true) })
        assertArrayEquals(fakeWebp, cache.readBytes(ThumbnailCache.cacheKeyFor("assets/jf.webp", gh.identity())))
        assertArrayEquals(fakeWebp, cache.readBytes(ThumbnailCache.cacheKeyFor("http://192.168.1.50/thumbs/ps5.webp", gh.identity())))
    }

    @Test fun usesGitLabHeadBlobCheckAndRejectsRedirects() {
        val cache = ThumbnailCache(temp.newFolder("fetch-gl"))
        val fakeWebp = "RIFFxxxxWEBPVP8 0123456789".toByteArray()
        val calls = mutableListOf<HttpCall>()
        val gl = GitLabSource(project = "team/home", ref = "main", path = "fleet.json")
        val profile = HomeProfile(
            items = mapOf(
                "pkg:org.jellyfin.androidtv" to ItemConfig(thumbnail = ThumbnailSpec("assets/jf.webp")),
                "input:hdmi/1" to ItemConfig(thumbnail = ThumbnailSpec("http://10.0.0.5/redir.webp")),
            ),
        )
        val glBlobId = GitBlob.sha1(fakeWebp)
        val fetcher = ThumbnailFetcher(
            cache = cache,
            transport = { call ->
                synchronized(calls) { calls += call }
                when {
                    call.url.startsWith("http://10.0.0.5/") -> HttpReply(302, mapOf("location" to "https://evil.example/x"), null)
                    call.method == "HEAD" -> HttpReply(200, mapOf("x-gitlab-blob-id" to glBlobId), null)
                    else -> HttpReply(200, mapOf("x-gitlab-blob-id" to glBlobId), fakeWebp)
                }
            },
            normalizer = { it },
        )

        val first = fetcher.fetchBlocking(profile, null, gl, null)
        assertEquals(1, first.fetched)
        assertEquals(1, first.failed) // 302 redirect rejected!
        assertNull(cache.readBytes(ThumbnailCache.cacheKeyFor("http://10.0.0.5/redir.webp", gl.identity())))

        calls.clear()
        val second = fetcher.fetchBlocking(profile, null, gl, null)
        assertEquals(0, second.fetched)
        assertEquals(1, second.notModified) // HEAD matched x-gitlab-blob-id -> skipped GET!
        assertTrue(calls.filter { it.url.contains("gitlab.com") }.all { it.method == "HEAD" })
    }

    @Test fun overlappingPrefetchAsyncCallsCompleteWithoutDeadlockAndWipeSecrets() {
        val cache = ThumbnailCache(temp.newFolder("fetch-overlap"))
        val fakeWebp = "RIFFxxxxWEBPVP8 0123456789".toByteArray()
        val completedCallbacks = java.util.concurrent.CountDownLatch(2)
        val gh = GitHubSource("georgebuilds", "home-config", "main", "tvs/office.json")
        val fetcher = ThumbnailFetcher(
            cache = cache,
            transport = { call ->
                Thread.sleep(25)
                HttpReply(200, mapOf("etag" to "\"${call.url.hashCode()}\""), fakeWebp)
            },
            normalizer = { it },
        )
        val profileA = HomeProfile(
            items = mapOf(
                "pkg:com.a1" to ItemConfig(thumbnail = ThumbnailSpec("assets/a1.webp")),
                "pkg:com.a2" to ItemConfig(thumbnail = ThumbnailSpec("assets/a2.webp")),
                "pkg:com.a3" to ItemConfig(thumbnail = ThumbnailSpec("assets/a3.webp")),
            ),
        )
        val profileB = HomeProfile(
            items = mapOf(
                "pkg:com.b1" to ItemConfig(thumbnail = ThumbnailSpec("assets/b1.webp")),
                "pkg:com.b2" to ItemConfig(thumbnail = ThumbnailSpec("assets/b2.webp")),
                "pkg:com.b3" to ItemConfig(thumbnail = ThumbnailSpec("assets/b3.webp")),
            ),
        )
        val secretA = SyncSecret("ghp_overlap_secret_A".toCharArray())
        val secretB = SyncSecret("ghp_overlap_secret_B".toCharArray())

        // Previously two overlapping prefetchAsync calls starved the 2-thread pool forever.
        fetcher.prefetchAsync(profileA, null, gh, secretA) { completedCallbacks.countDown() }
        fetcher.prefetchAsync(profileB, null, gh, secretB) { completedCallbacks.countDown() }

        assertTrue(
            "Overlapping prefetchAsync calls deadlocked",
            completedCallbacks.await(5, java.util.concurrent.TimeUnit.SECONDS),
        )
        assertTrue(cache.hasCachedFile(ThumbnailCache.cacheKeyFor("assets/b3.webp", gh.identity())))
        // Give coordinator finally block a brief moment to finish wiping secretB after onAnyUpdated.
        val deadline = System.currentTimeMillis() + 1_000L
        while ((!secretA.reveal().all { it == '\u0000' } || !secretB.reveal().all { it == '\u0000' }) &&
            System.currentTimeMillis() < deadline
        ) {
            Thread.sleep(10)
        }
        assertTrue("secretA should be wiped after prefetchAsync", secretA.reveal().all { it == '\u0000' })
        assertTrue("secretB should be wiped after prefetchAsync", secretB.reveal().all { it == '\u0000' })
    }

    @Test fun manualRevalidationUsesIfNoneMatchAndHasCachedFileDetectsDeletedFiles() {
        val root = temp.newFolder("fetch-reval")
        val cache = ThumbnailCache(root)
        val fakeWebp = "RIFFxxxxWEBPVP8 0123456789".toByteArray()
        val seenIfNoneMatch = mutableListOf<String?>()
        val gh = GitHubSource("georgebuilds", "home-config", "main", "tvs/office.json")
        val profile = HomeProfile(
            items = mapOf("pkg:com.a" to ItemConfig(thumbnail = ThumbnailSpec("assets/a.webp"))),
        )
        val fetcher = ThumbnailFetcher(
            cache = cache,
            transport = { call ->
                val inm = call.headers.firstOrNull { it.first.equals("If-None-Match", ignoreCase = true) }?.second
                synchronized(seenIfNoneMatch) { seenIfNoneMatch += inm }
                if (inm == "\"v1\"") HttpReply(304, mapOf("etag" to "\"v1\""), null)
                else HttpReply(200, mapOf("etag" to "\"v1\""), fakeWebp)
            },
            normalizer = { it },
        )

        assertEquals(1, fetcher.fetchBlocking(profile, null, gh, null).fetched)
        val key = ThumbnailCache.cacheKeyFor("assets/a.webp", gh.identity())
        assertTrue(cache.hasCachedFile(key))

        val reval = fetcher.fetchBlocking(profile, null, gh, null)
        assertEquals(0, reval.fetched)
        assertEquals(1, reval.notModified)
        assertEquals("\"v1\"", seenIfNoneMatch.last())

        // Delete cached webp file on disk: hasCachedFile must detect absence and drop stale index metadata.
        val meta = cache.metaFor(key)!!
        assertTrue(java.io.File(java.io.File(root, "cache"), meta.fileName).delete())
        assertFalse(cache.hasCachedFile(key))
        assertNull(cache.metaFor(key))
    }
}
