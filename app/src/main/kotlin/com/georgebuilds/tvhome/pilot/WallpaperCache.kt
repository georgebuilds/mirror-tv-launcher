package com.georgebuilds.tvhome.pilot

import android.content.Context
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/** Encoded wallpaper storage. A replacement becomes last good only after a successful display decode. */
internal class WallpaperCache(private val directory: File) {
    data class Image(val key: String, val revision: Long)

    private val revisions = mutableMapOf<String, Long>()
    private var nextRevision = 0L

    @Synchronized
    fun image(key: String): Image? =
        if (pending(key).isFile || good(key).isFile) Image(key, revisions[key] ?: 0L) else null

    /** Returns true only when the image available to Home changed. Called off the UI thread. */
    @Synchronized
    fun stage(key: String, bytes: ByteArray): Boolean {
        require(bytes.size in 1..WallpaperDecoder.MAX_BYTES)
        val pending = pending(key)
        val latest = if (pending.isFile) pending else good(key)
        if (latest.length() == bytes.size.toLong() && latest.readBytes().contentEquals(bytes)) return false

        directory.mkdirs()
        val temporary = File.createTempFile("wallpaper-", ".tmp", directory)
        try {
            temporary.outputStream().use {
                it.write(bytes)
                it.fd.sync()
            }
            replace(temporary, pending)
        } finally {
            temporary.delete()
        }
        revisions[key] = ++nextRevision
        prune(key)
        return true
    }

    /** If the candidate is unreadable, keep the prior decoded image for this key on disk. */
    @Synchronized
    fun <T : Any> load(image: Image, decode: (ByteArray) -> T?): T? {
        if (image(image.key) != image) return null
        val pending = pending(image.key)
        val good = good(image.key)
        if (pending.isFile) {
            val decoded = decodeFile(pending, decode)
            if (decoded != null) {
                runCatching { replace(pending, good) }
                return decoded
            }
            pending.delete()
        }
        return decodeFile(good, decode)?.also { good.setLastModified(System.currentTimeMillis()) }
    }

    private fun <T : Any> decodeFile(file: File, decode: (ByteArray) -> T?): T? {
        if (file.length() !in 1L..WallpaperDecoder.MAX_BYTES.toLong()) return null
        return runCatching { decode(file.readBytes()) }.getOrNull()
    }

    private fun prune(keep: String) {
        val groups = directory.listFiles().orEmpty().filter { it.extension in CACHE_EXTENSIONS }
            .groupBy { it.nameWithoutExtension }
        groups.filterKeys { it != keep }.entries
            .sortedByDescending { entry -> entry.value.maxOf { it.lastModified() } }
            .drop(MAX_IMAGES - 1)
            .forEach { (key, files) ->
                files.forEach { it.delete() }
                revisions.remove(key)
            }
    }

    private fun pending(key: String) = File(directory, "$key.pending")
    private fun good(key: String) = File(directory, "$key.good")
    private fun replace(from: File, to: File) {
        Files.move(from.toPath(), to.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
    }

    companion object {
        private const val MAX_IMAGES = 4
        private val CACHE_EXTENSIONS = setOf("pending", "good")
        @Volatile private var instance: WallpaperCache? = null

        fun get(context: Context): WallpaperCache = instance ?: synchronized(this) {
            instance ?: WallpaperCache(File(context.noBackupFilesDir, "wallpaper")).also { instance = it }
        }

        fun key(sourceIdentity: String, path: String): String =
            ThumbnailCache.sha256Hex("$sourceIdentity\n$path".toByteArray(Charsets.UTF_8))
    }
}
