package com.georgebuilds.tvhome.pilot

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import com.georgebuilds.tvhome.core.ThumbnailRules
import java.io.ByteArrayOutputStream
import java.io.InputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Hardened decoder and normalizer for custom tile thumbnails.
 *
 * Enforces:
 * - Strict 512 KiB stream cap
 * - Magic-byte allowlist: static PNG (rejects APNG `acTL`), JPEG, static WebP (rejects `VP8X` anim bit `0x02`)
 * - Rejects GIF, SVG, BMP, HEIF/AVIF, and arbitrary bytes
 * - Pre-decode bounds check (`<= 1920x1080`) before allocating pixel memory
 * - Power-of-2 `inSampleSize` + `RGB_565` (opaque) / `ARGB_8888` (alpha)
 * - Aspect-preserving scale to `<= 480x270` and WebP q85 normalization
 */
internal object ThumbnailDecoder {
    enum class ImageFormat(val supportsAlpha: Boolean) {
        PNG(supportsAlpha = true),
        JPEG(supportsAlpha = false),
        WEBP(supportsAlpha = true),
    }

    data class Dimensions(val width: Int, val height: Int)

    private val PNG_MAGIC = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
    )

    fun readCappedBytes(stream: InputStream, maxBytes: Int = ThumbnailRules.MAX_BYTES): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (true) {
            val n = stream.read(buf)
            if (n < 0) break
            require(out.size() + n <= maxBytes) { "Thumbnail exceeds 512 KiB." }
            out.write(buf, 0, n)
        }
        require(out.size() > 0) { "Thumbnail is empty." }
        return out.toByteArray()
    }

    /**
     * Sniffs magic bytes and rejects animated PNG (`acTL`), animated WebP (`VP8X` bit 1),
     * GIF, SVG, BMP, HEIF/AVIF, and unrecognized formats.
     */
    fun detectFormat(bytes: ByteArray, maxBytes: Int = ThumbnailRules.MAX_BYTES): ImageFormat? {
        if (bytes.size < 12 || bytes.size > maxBytes) return null

        // PNG: 8-byte signature + chunk walk checking for APNG acTL before IDAT.
        if (matchesPrefix(bytes, PNG_MAGIC)) {
            if (hasPngActlChunk(bytes)) return null
            return ImageFormat.PNG
        }

        // JPEG: FF D8 FF
        if (bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()) {
            return ImageFormat.JPEG
        }

        // WebP: RIFF <4 bytes> WEBP
        if (bytes[0] == 'R'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == 'F'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() &&
            bytes[9] == 'E'.code.toByte() &&
            bytes[10] == 'B'.code.toByte() &&
            bytes[11] == 'P'.code.toByte()
        ) {
            if (isAnimatedWebp(bytes)) return null
            return ImageFormat.WEBP
        }

        return null
    }

    /** Returns true when a PNG image declares an alpha-capable color type (4, 6) or a `tRNS` chunk. */
    fun pngMayHaveAlpha(bytes: ByteArray): Boolean {
        if (bytes.size < 33 || !matchesPrefix(bytes, PNG_MAGIC)) return true
        // IHDR starts at offset 8: length(4), "IHDR"(4), width(4), height(4), bitDepth(1), colorType(1)
        val colorType = bytes[25].toInt() and 0xFF
        if (colorType == 4 || colorType == 6) return true
        var offset = 8
        while (offset + 12 <= bytes.size) {
            val len = readIntBE(bytes, offset)
            if (len < 0 || offset + 12L + len.toLong() > bytes.size.toLong()) break
            if (chunkTypeEquals(bytes, offset + 4, 't', 'R', 'N', 'S')) return true
            if (chunkTypeEquals(bytes, offset + 4, 'I', 'D', 'A', 'T')) return false
            offset += 12 + len
        }
        return false
    }

    /** Returns true when a WebP image carries alpha (VP8L lossless or VP8X alpha bit `0x10`). */
    fun webpMayHaveAlpha(bytes: ByteArray): Boolean {
        if (bytes.size < 21) return false
        if (chunkTypeEquals(bytes, 12, 'V', 'P', '8', 'L')) return true
        if (chunkTypeEquals(bytes, 12, 'V', 'P', '8', 'X')) {
            val flags = bytes[20].toInt() and 0xFF
            return (flags and 0x10) != 0
        }
        return false
    }

    fun prefersRgb565(bytes: ByteArray, format: ImageFormat): Boolean = when (format) {
        ImageFormat.JPEG -> true
        ImageFormat.PNG -> !pngMayHaveAlpha(bytes)
        ImageFormat.WEBP -> !webpMayHaveAlpha(bytes)
    }

    fun validatePreDecodeBounds(width: Int, height: Int): Boolean =
        width > 0 && height > 0 &&
            width <= ThumbnailRules.MAX_SOURCE_WIDTH &&
            height <= ThumbnailRules.MAX_SOURCE_HEIGHT

    fun computeSampleSize(srcWidth: Int, srcHeight: Int): Int {
        var sample = 1
        while (srcWidth / (sample * 2) >= ThumbnailRules.TARGET_WIDTH &&
            srcHeight / (sample * 2) >= ThumbnailRules.TARGET_HEIGHT
        ) {
            sample *= 2
        }
        return sample
    }

    fun computeTargetDimensions(srcWidth: Int, srcHeight: Int): Dimensions {
        if (srcWidth <= ThumbnailRules.TARGET_WIDTH && srcHeight <= ThumbnailRules.TARGET_HEIGHT) {
            return Dimensions(srcWidth, srcHeight)
        }
        val scale = min(
            ThumbnailRules.TARGET_WIDTH.toDouble() / srcWidth.toDouble(),
            ThumbnailRules.TARGET_HEIGHT.toDouble() / srcHeight.toDouble(),
        )
        return Dimensions(
            width = max(1, (srcWidth * scale).roundToInt()),
            height = max(1, (srcHeight * scale).roundToInt()),
        )
    }

    /**
     * Validates, decodes, scales to `<= 480x270`, and re-encodes as WebP q85.
     * Throws [IllegalArgumentException] on any unsupported format, oversized payload, or pixel bomb.
     */
    fun normalizeToWebp(rawBytes: ByteArray): ByteArray {
        require(rawBytes.size <= ThumbnailRules.MAX_BYTES) { "Thumbnail exceeds 512 KiB." }
        val format = detectFormat(rawBytes)
            ?: throw IllegalArgumentException("Unsupported or animated image format. Use static PNG, JPEG, or WebP.")

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
        require(validatePreDecodeBounds(bounds.outWidth, bounds.outHeight)) {
            "Thumbnail dimensions exceed 1920x1080 or image is unreadable."
        }

        val rgb565 = prefersRgb565(rawBytes, format)
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = computeSampleSize(bounds.outWidth, bounds.outHeight)
            inPreferredConfig = if (rgb565) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, decodeOpts)
            ?: throw IllegalArgumentException("Could not decode thumbnail image.")

        val target = computeTargetDimensions(decoded.width, decoded.height)
        val finalBitmap = if (decoded.width != target.width || decoded.height != target.height) {
            val scaled = Bitmap.createScaledBitmap(decoded, target.width, target.height, true)
            if (scaled !== decoded) decoded.recycle()
            scaled
        } else {
            decoded
        }

        return try {
            val out = ByteArrayOutputStream()
            val compressFormat = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Bitmap.CompressFormat.WEBP_LOSSY
            } else {
                @Suppress("DEPRECATION")
                Bitmap.CompressFormat.WEBP
            }
            require(finalBitmap.compress(compressFormat, WEBP_QUALITY, out)) {
                "Could not encode thumbnail."
            }
            val encoded = out.toByteArray()
            require(encoded.isNotEmpty() && encoded.size <= ThumbnailRules.MAX_BYTES) {
                "Normalized thumbnail exceeds 512 KiB."
            }
            encoded
        } finally {
            finalBitmap.recycle()
        }
    }

    /** Decodes an already-normalized cached WebP file into a display [Bitmap]. */
    fun decodeCachedWebp(bytes: ByteArray): Bitmap? {
        if (bytes.isEmpty() || bytes.size > ThumbnailRules.MAX_BYTES) return null
        val format = detectFormat(bytes) ?: return null
        val opts = BitmapFactory.Options().apply {
            inPreferredConfig = if (prefersRgb565(bytes, format)) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
        }
        return runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) }.getOrNull()
    }

    private const val WEBP_QUALITY = 85

    private fun hasPngActlChunk(bytes: ByteArray): Boolean {
        var offset = 8
        while (offset + 12 <= bytes.size) {
            val len = readIntBE(bytes, offset)
            if (len < 0 || offset + 12L + len.toLong() > bytes.size.toLong()) return true
            if (chunkTypeEquals(bytes, offset + 4, 'a', 'c', 'T', 'L')) return true
            if (chunkTypeEquals(bytes, offset + 4, 'I', 'D', 'A', 'T')) return false
            offset += 12 + len
        }
        return false
    }

    private fun isAnimatedWebp(bytes: ByteArray): Boolean {
        if (bytes.size < 21) return false
        if (chunkTypeEquals(bytes, 12, 'V', 'P', '8', 'X')) {
            val flags = bytes[20].toInt() and 0xFF
            return (flags and 0x02) != 0
        }
        return false
    }

    private fun matchesPrefix(bytes: ByteArray, prefix: ByteArray): Boolean {
        if (bytes.size < prefix.size) return false
        for (i in prefix.indices) {
            if (bytes[i] != prefix[i]) return false
        }
        return true
    }

    private fun chunkTypeEquals(bytes: ByteArray, offset: Int, c0: Char, c1: Char, c2: Char, c3: Char): Boolean =
        offset + 4 <= bytes.size &&
            bytes[offset] == c0.code.toByte() &&
            bytes[offset + 1] == c1.code.toByte() &&
            bytes[offset + 2] == c2.code.toByte() &&
            bytes[offset + 3] == c3.code.toByte()

    private fun readIntBE(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)
}
