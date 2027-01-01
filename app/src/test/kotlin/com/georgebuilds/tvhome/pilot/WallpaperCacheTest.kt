package com.georgebuilds.tvhome.pilot

import com.georgebuilds.tvhome.core.HomeWallpaper
import com.georgebuilds.tvhome.core.profilesync.HttpReply
import com.georgebuilds.tvhome.core.profilesync.HttpSource
import com.georgebuilds.tvhome.core.profilesync.GitHubSource
import com.georgebuilds.tvhome.core.profilesync.GitLabSource
import com.georgebuilds.tvhome.core.profilesync.SyncAttempt
import com.georgebuilds.tvhome.core.profilesync.SyncHttp
import com.georgebuilds.tvhome.core.profilesync.Validators
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

class WallpaperCacheTest {
    @get:Rule val temp = TemporaryFolder()
    private val source = HttpSource("https://mirror.example.com/den/profile.json")
    private val wallpaper = HomeWallpaper("assets/wallpaper.webp")
    private val key = WallpaperCache.key(WallpaperCache.sourceKey(source), wallpaper.source)
    private val sharedAttempt = SyncAttempt(Validators(), null, 0, "MirrorTV/Test")
    private val good = "RIFFxxxxWEBPVP8 valid data".toByteArray()
    private val replacement = "RIFFxxxxWEBPVP8 replacement data".toByteArray()

    @Test fun fetchFailureAndRejectedDecodePreserveLastGoodAcrossOfflineRestart() {
        val directory = temp.newFolder()
        val cache = WallpaperCache(directory)
        val initial = WallpaperFetcher(cache) { call ->
            assertEquals("https://mirror.example.com/den/assets/wallpaper.webp", call.url)
            HttpReply(200, emptyMap(), good)
        }
        assertTrue(initial.fetch(source, wallpaper, sharedAttempt))
        assertArrayEquals(good, cache.load(checkNotNull(cache.image(key))) { it })
        val cached = cache.image(key)
        assertFalse(initial.fetch(source, wallpaper, sharedAttempt))
        assertFalse(WallpaperFetcher(cache) { error("Offline") }.fetch(source, wallpaper, sharedAttempt))
        assertFalse(WallpaperFetcher(cache) { HttpReply(302, emptyMap(), null) }.fetch(source, wallpaper, sharedAttempt))
        assertEquals(cached, cache.image(key))

        assertTrue(WallpaperFetcher(cache) { HttpReply(200, emptyMap(), replacement) }.fetch(source, wallpaper, sharedAttempt))
        val restarted = WallpaperCache(directory)
        assertArrayEquals(good, restarted.load(checkNotNull(restarted.image(key))) { bytes ->
            bytes.takeUnless { it.contentEquals(replacement) }
        })
        assertArrayEquals(good, WallpaperCache(directory).let { it.load(checkNotNull(it.image(key))) { bytes -> bytes } })
        assertNull(restarted.image(WallpaperCache.key(WallpaperCache.sourceKey(source), "assets/different.webp")))
        assertNull(restarted.image(WallpaperCache.key("other source", wallpaper.source)))
    }

    @Test fun rejectsUnusableContentAndAcceptsWallpaperLimitsWithoutChangingThumbnailLimits() {
        val cache = WallpaperCache(temp.newFolder())
        fun fetch(bytes: ByteArray) =
            WallpaperFetcher(cache) { HttpReply(200, emptyMap(), bytes) }.fetch(source, wallpaper, sharedAttempt)

        assertFalse(fetch("<svg></svg>".toByteArray()))
        val animated = "RIFFxxxxWEBPVP8Xxxxx".toByteArray() + byteArrayOf(2)
        assertFalse(fetch(animated))
        assertFalse(fetch(good.copyOf(WallpaperDecoder.MAX_BYTES + 1)))
        assertNull(cache.image(key))
        val allowed = good.copyOf(WallpaperDecoder.MAX_BYTES)
        assertTrue(fetch(allowed))
        assertArrayEquals(allowed, cache.load(checkNotNull(cache.image(key))) { it })
        assertNull(ThumbnailDecoder.detectFormat(good.copyOf(SyncHttp.MAX_BYTES + 1)))

        assertTrue(WallpaperDecoder.acceptsDimensions(3840, 2160))
        assertFalse(WallpaperDecoder.acceptsDimensions(3841, 2160))
        assertFalse(WallpaperDecoder.acceptsDimensions(3840, 2161))
        assertFalse(WallpaperDecoder.acceptsDimensions(0, 1))
        assertEquals(1920 to 1080, WallpaperDecoder.targetSize(3840, 2160))
        assertEquals(1920 to 720, WallpaperDecoder.targetSize(3840, 1440))
        assertEquals(1000 to 1080, WallpaperDecoder.targetSize(2000, 2160))
        assertEquals(800 to 600, WallpaperDecoder.targetSize(800, 600))
    }

    @Test fun wallpaperKeysDistinguishCollidingLegacyIdentities() {
        val tuples = listOf(
            GitHubSource("owner", "repo", "main|living", "profile.json") to
                GitHubSource("owner", "repo", "main", "living|profile.json"),
            GitLabSource(project = "org/repo", ref = "main|living", path = "profile.json") to
                GitLabSource(project = "org/repo", ref = "main", path = "living|profile.json"),
        )
        for ((a, b) in tuples) {
            assertEquals(a.identity(), b.identity())
            assertNotEquals(WallpaperCache.key(WallpaperCache.sourceKey(a), wallpaper.source),
                WallpaperCache.key(WallpaperCache.sourceKey(b), wallpaper.source))
        }
    }

    @Test fun obsoletePublicationLeavesCacheAloneAndRetiresAbandonedTemporaryFiles() {
        val dir = temp.newFolder()
        val abandoned = dir.resolve("wallpaper-abandoned.tmp").apply { writeBytes(good) }
        val cache = WallpaperCache(dir)
        val fetcher = WallpaperFetcher(cache) { HttpReply(200, emptyMap(), good) }
        assertFalse(fetcher.fetch(source, wallpaper, sharedAttempt, publish = { false }))
        assertNull(cache.image(key))
        assertFalse(abandoned.exists())
        assertTrue(dir.listFiles().orEmpty().isEmpty())
    }

    @Test fun corruptGoodEntryBecomesMissingAndCanBeRepopulated() {
        val dir = temp.newFolder()
        val cache = WallpaperCache(dir)
        cache.stage(key, good)
        cache.load(checkNotNull(cache.image(key))) { it }
        dir.resolve("$key.good").writeBytes(byteArrayOf(1))
        assertNull(cache.load(checkNotNull(cache.image(key))) { it.takeIf { it.contentEquals(good) } })
        assertNull(cache.image(key))
        assertTrue(cache.stage(key, good))
        assertArrayEquals(good, cache.load(checkNotNull(cache.image(key))) { it })
    }

    @Test fun allocationFailureLeavesTheGoodFileForTheNextDecode() {
        val dir = temp.newFolder()
        val cache = WallpaperCache(dir)
        cache.stage(key, good)
        cache.load(checkNotNull(cache.image(key))) { it }
        assertNull(cache.load<ByteArray>(checkNotNull(cache.image(key))) { throw OutOfMemoryError("test") })
        val reopened = WallpaperCache(dir)
        assertArrayEquals(good, reopened.load(checkNotNull(reopened.image(key))) { it })
    }

    @Test fun readFailureLeavesTheGoodFileForTheNextDecode() {
        val dir = temp.newFolder()
        val cache = WallpaperCache(dir)
        cache.stage(key, good)
        cache.load(checkNotNull(cache.image(key))) { it }
        val unavailable = WallpaperCache(dir, readBytes = { throw IOException("test") })
        assertNull(unavailable.load(checkNotNull(unavailable.image(key))) { it })
        assertArrayEquals(good, cache.load(checkNotNull(cache.image(key))) { it })
    }
}
