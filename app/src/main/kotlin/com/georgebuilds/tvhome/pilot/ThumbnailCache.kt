package com.georgebuilds.tvhome.pilot

import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import com.georgebuilds.tvhome.core.ThumbnailRules
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * Disk-backed and memory-cached storage for normalized WebP custom tile thumbnails.
 *
 * - Remote (repo-relative + RFC 1918 LAN) thumbnails live in `noBackupFilesDir/thumbnails/cache/`
 *   under a 12 MiB / 128-file LRU cap, pinning keys referenced by the active and undo profiles.
 * - Offline phone-editor uploads live in `noBackupFilesDir/thumbnails/local/<sha256>.webp` and
 *   are addressed via `local:<sha256>`.
 * - In-memory decoded Bitmaps live in an [LruCache] sized to 6 MiB on `lowram` devices or 10 MiB
 *   on standard devices, cleared on [onTrimMemory].
 */
internal class ThumbnailCache internal constructor(
    private val rootDir: File,
    maxMemoryBytes: Int = STANDARD_MEM_BYTES,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val bitmapDecoder: (ByteArray) -> Bitmap? = ThumbnailDecoder::decodeCachedWebp,
) {
    data class CacheEntryMeta(
        val fileName: String,
        val sizeBytes: Int,
        val lastUsedMs: Long,
        val etag: String? = null,
        val blobId: String? = null,
    )

    private val cacheDir = File(rootDir, "cache")
    private val localDir = File(rootDir, "local")
    private val indexFile = File(rootDir, "index.json")
    private val ioLock = Any()
    private val index = linkedMapOf<String, CacheEntryMeta>()
    private var indexLoaded = false

    private val decodeExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "mirror-thumb-decode").apply { isDaemon = true }
    }

    private val memoryCache: LruCache<String, Bitmap>? = runCatching {
        object : LruCache<String, Bitmap>(maxMemoryBytes.coerceAtLeast(1024)) {
            override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount.coerceAtLeast(1)
        }.also { it.evictAll() }
    }.getOrNull()

    fun getMemoryBitmap(cacheKey: String): Bitmap? = memoryCache?.get(cacheKey)

    fun putMemoryBitmap(cacheKey: String, bitmap: Bitmap) {
        memoryCache?.put(cacheKey, bitmap)
    }

    fun onTrimMemory(level: Int) {
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN
        ) {
            memoryCache?.evictAll()
        }
    }

    fun clearMemory() {
        memoryCache?.evictAll()
    }

    /** Loads a thumbnail asynchronously on `mirror-thumb-decode` and delivers it on the main looper. */
    fun loadAsync(cacheKey: String, onLoaded: (Bitmap?) -> Unit) {
        val mem = getMemoryBitmap(cacheKey)
        if (mem != null && !mem.isRecycled) {
            onLoaded(mem)
            return
        }
        val mainHandler = Handler(Looper.getMainLooper())
        decodeExecutor.execute {
            val bytes = readBytes(cacheKey)
            val bitmap = bytes?.let(bitmapDecoder)
            if (bitmap != null) {
                putMemoryBitmap(cacheKey, bitmap)
            }
            mainHandler.post { onLoaded(bitmap) }
        }
    }

    /** Saves an already-normalized WebP thumbnail uploaded by the phone editor and returns its `<sha256>` ID. */
    fun putLocal(webpBytes: ByteArray, pinnedLocalIds: Set<String> = emptySet()): String {
        val id = sha256Hex(webpBytes)
        synchronized(ioLock) {
            localDir.mkdirs()
            val file = File(localDir, "$id.webp")
            writeAtomically(file, webpBytes)
            pruneLocalLocked(pinnedLocalIds + id)
        }
        memoryCache?.remove("local:$id")
        return id
    }

    fun readLocal(id: String): ByteArray? {
        if (!LOCAL_ID_REGEX.matches(id)) return null
        val file = File(localDir, "$id.webp")
        return synchronized(ioLock) {
            if (file.isFile) runCatching { file.readBytes() }.getOrNull() else null
        }
    }

    /** Writes a normalized remote/LAN WebP asset into the disk LRU cache and enforces caps. */
    fun putCached(
        cacheKey: String,
        webpBytes: ByteArray,
        etag: String? = null,
        blobId: String? = null,
        pinnedKeys: Set<String> = emptySet(),
    ) {
        synchronized(ioLock) {
            ensureIndexLoadedLocked()
            cacheDir.mkdirs()
            val fileName = "${sha256Hex(cacheKey.toByteArray(Charsets.UTF_8))}.webp"
            writeAtomically(File(cacheDir, fileName), webpBytes)
            index[cacheKey] = CacheEntryMeta(
                fileName = fileName,
                sizeBytes = webpBytes.size,
                lastUsedMs = nowMs(),
                etag = etag,
                blobId = blobId,
            )
            evictLocked(pinnedKeys + cacheKey)
            saveIndexLocked()
        }
        memoryCache?.remove(cacheKey)
    }

    fun metaFor(cacheKey: String): CacheEntryMeta? = synchronized(ioLock) {
        ensureIndexLoadedLocked()
        index[cacheKey]
    }

    fun hasCachedFile(cacheKey: String): Boolean {
        if (cacheKey.startsWith(ThumbnailRules.LOCAL_PREFIX)) {
            val id = cacheKey.substring(ThumbnailRules.LOCAL_PREFIX.length)
            if (!LOCAL_ID_REGEX.matches(id)) return false
            val file = File(localDir, "$id.webp")
            return synchronized(ioLock) { file.isFile }
        }
        return synchronized(ioLock) {
            ensureIndexLoadedLocked()
            val meta = index[cacheKey] ?: return@synchronized false
            if (File(cacheDir, meta.fileName).isFile) {
                true
            } else {
                index.remove(cacheKey)
                saveIndexLocked()
                false
            }
        }
    }

    fun readBytes(cacheKey: String): ByteArray? {
        if (cacheKey.startsWith(ThumbnailRules.LOCAL_PREFIX)) {
            return readLocal(cacheKey.substring(ThumbnailRules.LOCAL_PREFIX.length))
        }
        return synchronized(ioLock) {
            ensureIndexLoadedLocked()
            val meta = index[cacheKey] ?: return@synchronized null
            val file = File(cacheDir, meta.fileName)
            if (!file.isFile) {
                index.remove(cacheKey)
                saveIndexLocked()
                return@synchronized null
            }
            index[cacheKey] = meta.copy(lastUsedMs = nowMs())
            saveIndexLocked()
            runCatching { file.readBytes() }.getOrNull()
        }
    }

    fun prune(pinnedCacheKeys: Set<String>, pinnedLocalIds: Set<String>) {
        synchronized(ioLock) {
            ensureIndexLoadedLocked()
            evictLocked(pinnedCacheKeys)
            saveIndexLocked()
            pruneLocalLocked(pinnedLocalIds)
        }
    }

    fun cacheFileCount(): Int = synchronized(ioLock) {
        ensureIndexLoadedLocked()
        index.size
    }

    fun cacheTotalBytes(): Long = synchronized(ioLock) {
        ensureIndexLoadedLocked()
        index.values.sumOf { it.sizeBytes.toLong() }
    }

    private fun evictLocked(pinnedKeys: Set<String>) {
        var totalBytes = index.values.sumOf { it.sizeBytes.toLong() }
        if (totalBytes <= MAX_DISK_BYTES && index.size <= MAX_DISK_FILES) return
        val candidates = index.entries
            .filter { it.key !in pinnedKeys }
            .sortedBy { it.value.lastUsedMs }
        for ((key, meta) in candidates) {
            if (totalBytes <= MAX_DISK_BYTES && index.size <= MAX_DISK_FILES) break
            File(cacheDir, meta.fileName).delete()
            index.remove(key)
            totalBytes -= meta.sizeBytes.toLong()
        }
    }

    private fun pruneLocalLocked(pinnedIds: Set<String>) {
        val files = localDir.listFiles()?.filter { it.isFile && it.name.endsWith(".webp") } ?: return
        if (files.size <= MAX_LOCAL_FILES) return
        val removable = files
            .filter { it.name.removeSuffix(".webp") !in pinnedIds }
            .sortedBy { it.lastModified() }
        var remaining = files.size
        for (file in removable) {
            if (remaining <= MAX_LOCAL_FILES) break
            if (file.delete()) remaining--
        }
    }

    private fun ensureIndexLoadedLocked() {
        if (indexLoaded) return
        indexLoaded = true
        if (!indexFile.isFile) return
        val text = runCatching { indexFile.readText(Charsets.UTF_8) }.getOrNull() ?: return
        val obj = runCatching { JSONObject(text) }.getOrNull() ?: return
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val entry = obj.optJSONObject(key) ?: continue
            val fileName = entry.optString("file", "")
            val size = entry.optInt("size", 0)
            val used = entry.optLong("used", 0L)
            if (fileName.isNotEmpty() && File(cacheDir, fileName).isFile) {
                index[key] = CacheEntryMeta(
                    fileName = fileName,
                    sizeBytes = size,
                    lastUsedMs = used,
                    etag = entry.optString("etag", "").takeIf { it.isNotEmpty() },
                    blobId = entry.optString("blobId", "").takeIf { it.isNotEmpty() },
                )
            }
        }
    }

    private fun saveIndexLocked() {
        rootDir.mkdirs()
        val obj = JSONObject()
        for ((key, meta) in index) {
            val entry = JSONObject()
                .put("file", meta.fileName)
                .put("size", meta.sizeBytes)
                .put("used", meta.lastUsedMs)
            meta.etag?.let { entry.put("etag", it) }
            meta.blobId?.let { entry.put("blobId", it) }
            obj.put(key, entry)
        }
        writeAtomically(indexFile, obj.toString().toByteArray(Charsets.UTF_8))
    }

    private fun writeAtomically(target: File, bytes: ByteArray) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${target.name}.tmp")
        FileOutputStream(tmp).use { fos ->
            fos.write(bytes)
            fos.flush()
            runCatching { fos.fd.sync() }
        }
        if (!tmp.renameTo(target)) {
            target.delete()
            check(tmp.renameTo(target)) { "Failed to persist ${target.name}." }
        }
    }

    companion object {
        const val MAX_DISK_BYTES = 12L * 1024L * 1024L
        const val MAX_DISK_FILES = 128
        const val MAX_LOCAL_FILES = 64
        const val LOW_RAM_MEM_BYTES = 6 * 1024 * 1024
        const val STANDARD_MEM_BYTES = 10 * 1024 * 1024
        private val LOCAL_ID_REGEX = Regex("[0-9a-f]{16,64}")

        @Volatile private var instance: ThumbnailCache? = null

        fun get(context: Context): ThumbnailCache = instance ?: synchronized(this) {
            instance ?: create(context.applicationContext).also { instance = it }
        }

        private fun create(appContext: Context): ThumbnailCache {
            val am = appContext.getSystemService(ActivityManager::class.java)
            val lowRam = am?.isLowRamDevice == true
            val memBytes = if (lowRam) LOW_RAM_MEM_BYTES else STANDARD_MEM_BYTES
            return ThumbnailCache(
                rootDir = File(appContext.noBackupFilesDir, "thumbnails"),
                maxMemoryBytes = memBytes,
            )
        }

        fun cacheKeyFor(source: String, syncSourceIdentity: String?): String = when {
            source.startsWith(ThumbnailRules.LOCAL_PREFIX) -> source
            ThumbnailRules.isLanThumbnailUrl(source) -> "lan|$source"
            else -> "repo|${syncSourceIdentity.orEmpty()}|$source"
        }

        internal fun sha256Hex(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            val sb = StringBuilder(digest.size * 2)
            for (b in digest) {
                sb.append(Character.forDigit((b.toInt() ushr 4) and 0xF, 16))
                sb.append(Character.forDigit(b.toInt() and 0xF, 16))
            }
            return sb.toString()
        }
    }
}
