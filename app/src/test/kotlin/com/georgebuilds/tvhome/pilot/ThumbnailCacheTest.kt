package com.georgebuilds.tvhome.pilot

import android.content.ComponentCallbacks2
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ThumbnailCacheTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun storesReadsPersistsAndEvictsRespectingActiveAndUndoPins() {
        var now = 1_000L
        val root = temp.newFolder("thumbs")
        val cache = ThumbnailCache(rootDir = root, nowMs = { now })

        // Local uploads round-trip and reject malformed IDs.
        val localBytes = "webp-local-bytes".toByteArray()
        val localId = cache.putLocal(localBytes)
        assertArrayEquals(localBytes, cache.readLocal(localId))
        assertArrayEquals(localBytes, cache.readBytes("local:$localId"))
        assertNull(cache.readLocal("../escape"))
        assertNull(cache.readLocal("short"))

        // Cached entries persist metadata (etag, blobId) across restarts.
        val activeKey = ThumbnailCache.cacheKeyFor("assets/active.webp", "gh:1")
        val undoKey = ThumbnailCache.cacheKeyFor("assets/undo.webp", "gh:1")
        cache.putCached(activeKey, ByteArray(100) { 1 }, etag = "\"e1\"", pinnedKeys = setOf(activeKey))
        now += 100
        cache.putCached(undoKey, ByteArray(100) { 2 }, blobId = "blob2", pinnedKeys = setOf(activeKey, undoKey))

        // Insert 130 unpinned entries so total exceeds MAX_DISK_FILES (128).
        for (i in 0 until 130) {
            now += 10
            val k = ThumbnailCache.cacheKeyFor("assets/item$i.webp", "gh:1")
            cache.putCached(k, ByteArray(128) { i.toByte() }, pinnedKeys = setOf(activeKey, undoKey))
        }
        assertTrue(cache.cacheFileCount() <= ThumbnailCache.MAX_DISK_FILES)
        assertNotNull(cache.readBytes(activeKey))
        assertNotNull(cache.readBytes(undoKey))

        // Reloading from disk preserves index and pinned files.
        val reloaded = ThumbnailCache(rootDir = root, nowMs = { now })
        assertEquals("\"e1\"", reloaded.metaFor(activeKey)?.etag)
        assertEquals("blob2", reloaded.metaFor(undoKey)?.blobId)
        assertNotNull(reloaded.readBytes(activeKey))

        // onTrimMemory runs safely without throwing on JVM.
        reloaded.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        reloaded.clearMemory()
    }

    @Test fun evictsOldestUnpinnedEntriesWhenByteBudgetExceeded() {
        var now = 1_000L
        val root = temp.newFolder("thumbs-bytes")
        val cache = ThumbnailCache(rootDir = root, nowMs = { now })
        val chunk = ByteArray(500 * 1024) { 7 } // 500 KiB each; 26 * 500 KiB = 13 MiB > 12 MiB cap
        val pinned = ThumbnailCache.cacheKeyFor("assets/pin.webp", "gh:1")
        cache.putCached(pinned, chunk, pinnedKeys = setOf(pinned))
        for (i in 0 until 26) {
            now += 10
            cache.putCached(
                ThumbnailCache.cacheKeyFor("assets/big$i.webp", "gh:1"),
                chunk,
                pinnedKeys = setOf(pinned),
            )
        }
        assertTrue(cache.cacheTotalBytes() <= ThumbnailCache.MAX_DISK_BYTES)
        assertNotNull(cache.readBytes(pinned))
        assertNull(cache.readBytes(ThumbnailCache.cacheKeyFor("assets/big0.webp", "gh:1")))
    }
}
