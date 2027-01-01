package com.georgebuilds.tvhome.pilot

import com.georgebuilds.tvhome.core.HomeWallpaper
import com.georgebuilds.tvhome.core.profilesync.HttpReply
import com.georgebuilds.tvhome.core.profilesync.HttpSource
import com.georgebuilds.tvhome.core.profilesync.SyncAttempt
import com.georgebuilds.tvhome.core.profilesync.SyncHttp
import com.georgebuilds.tvhome.core.profilesync.Validators
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WallpaperCacheTest {
    @get:Rule val temp = TemporaryFolder()
    private val source = HttpSource("https://mirror.example.com/den/profile.json")
    private val wallpaper = HomeWallpaper("assets/wallpaper.webp")
    private val key = WallpaperCache.key(source.identity(), wallpaper.source)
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
        assertNull(restarted.image(WallpaperCache.key(source.identity(), "assets/different.webp")))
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
}
