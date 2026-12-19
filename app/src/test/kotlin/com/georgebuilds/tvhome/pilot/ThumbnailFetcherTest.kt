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
}
