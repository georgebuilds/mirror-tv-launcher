package com.georgebuilds.tvhome.pilot

import android.content.Context
import com.georgebuilds.tvhome.core.profilesync.GitHubSource
import com.georgebuilds.tvhome.core.profilesync.GitLabSource
import com.georgebuilds.tvhome.core.profilesync.HttpSource
import com.georgebuilds.tvhome.core.profilesync.SyncSource
import java.io.File
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/** Encoded wallpaper storage. A replacement becomes last good only after a successful display decode. */
internal class WallpaperCache(
    private val directory: File,
    private val readBytes: (File) -> ByteArray = File::readBytes,
) {
    data class Image(val key: String, val revision: Long)

    private val revisions = mutableMapOf<String, Long>()
    private var nextRevision = 0L
    private val cleanTemporaryFiles by lazy {
        directory.listFiles().orEmpty().filter { it.name.startsWith("wallpaper-") && it.extension == "tmp" }
            .forEach { it.delete() }
    }

    @Synchronized
    fun image(key: String): Image? =
        if (pending(key).isFile || good(key).isFile) Image(key, revisions[key] ?: 0L) else null

    /** Returns true only when the image available to Home changed. Called off the UI thread. */
    fun stage(key: String, bytes: ByteArray, publish: (() -> Boolean) -> Boolean = { it() }): Boolean {
        require(bytes.size in 1..WallpaperDecoder.MAX_BYTES)
        cleanTemporaryFiles
        directory.mkdirs()
        val temporary = File.createTempFile("wallpaper-", ".tmp", directory)
        try {
            temporary.outputStream().use {
                it.write(bytes)
                it.fd.sync()
            }
            return install(key, temporary, bytes, publish)
        } finally {
            temporary.delete()
        }
    }

    @Synchronized
    private fun install(key: String, temporary: File, bytes: ByteArray, publish: (() -> Boolean) -> Boolean): Boolean {
        val pending = pending(key)
        val latest = if (pending.isFile) pending else good(key)
        if (latest.length() == bytes.size.toLong() && readBytes(latest).contentEquals(bytes)) return false
        val published = publish {
            replace(temporary, pending)
            revisions[key] = ++nextRevision
            true
        }
        if (published) prune(key)
        return published
    }

    /** A null decode means known damage. A failed read or decode keeps the file for a later attempt. */
    fun <T : Any> load(image: Image, discard: (T) -> Unit = {}, decode: (ByteArray) -> T?): T? {
        val pending = pending(image.key)
        val good = good(image.key)
        val candidate = synchronized(this) {
            if (image(image.key) != image) return null
            runCatching { read(pending) }
        }
        val candidateResult = candidate.mapCatching { it?.let(decode) }
        val decoded = candidateResult.getOrNull()
        val lastGood = synchronized(this) {
            if (image(image.key) != image) {
                decoded?.let(discard)
                return null
            }
            if (decoded != null) {
                if (runCatching { replace(pending, good) }.isSuccess) good.setLastModified(System.currentTimeMillis())
                return decoded
            }
            if (candidateResult.isSuccess) pending.delete()
            runCatching { read(good) }
        }
        val fallbackResult = lastGood.mapCatching { it?.let(decode) }
        val fallback = fallbackResult.getOrNull()
        return synchronized(this) {
            if (image(image.key) != image) {
                fallback?.let(discard)
                return null
            }
            if (fallback != null) good.setLastModified(System.currentTimeMillis())
            else if (fallbackResult.isSuccess) good.delete()
            fallback
        }
    }

    private fun read(file: File): ByteArray? {
        val size = try {
            Files.size(file.toPath())
        } catch (_: NoSuchFileException) {
            return null
        }
        if (size !in 1L..WallpaperDecoder.MAX_BYTES.toLong()) return null
        return readBytes(file)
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

        fun sourceKey(source: SyncSource): String = when (source) {
            is GitHubSource -> digest("github", source.owner.lowercase(), source.repo.lowercase(), source.ref, source.path)
            is GitLabSource -> digest("gitlab", source.baseUrl, source.project, source.ref, source.path)
            is HttpSource -> digest("http", source.url, source.auth.scope)
        }

        fun key(sourceKey: String, path: String): String = digest("wallpaper", sourceKey, path)

        private fun digest(vararg fields: String): String =
            ThumbnailCache.sha256Hex(fields.joinToString("") { "${it.length}:$it" }.toByteArray(Charsets.UTF_8))
    }
}
