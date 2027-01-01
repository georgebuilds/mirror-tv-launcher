package com.georgebuilds.tvhome.pilot

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32

/** Check complete containers before handing them to a platform decoder that can accept partial input. */
internal object WallpaperEncoding {
    private data class Exif(val start: Int, val end: Int, val pngChunk: Int? = null)
    data class Input(val bytes: ByteArray, val orientation: Int)

    fun inspect(bytes: ByteArray): Input? {
        val format = ThumbnailDecoder.detectFormat(bytes, WallpaperDecoder.MAX_BYTES) ?: return null
        val metadata = mutableListOf<Exif>()
        val complete = when (format) {
            ThumbnailDecoder.ImageFormat.JPEG -> jpeg(bytes, metadata)
            ThumbnailDecoder.ImageFormat.PNG -> chunks(bytes, metadata, png = true)
            ThumbnailDecoder.ImageFormat.WEBP -> chunks(bytes, metadata, png = false)
        }
        if (!complete || metadata.size > 1) return null
        val exif = metadata.singleOrNull() ?: return Input(bytes, 1)
        return normalizeExif(bytes, exif)
    }

    private fun jpeg(bytes: ByteArray, metadata: MutableList<Exif>): Boolean {
        var index = 2
        var scanning = false
        var hasScan = false
        while (index < bytes.size) {
            if (bytes.u8(index++) != 0xff) {
                if (scanning) continue
                return false
            }
            while (index < bytes.size && bytes.u8(index) == 0xff) index++
            if (index == bytes.size) return false
            when (val marker = bytes.u8(index++)) {
                0, in 0xd0..0xd7 -> if (!scanning) return false
                0xd9 -> return hasScan
                else -> {
                    if (index + 2 > bytes.size) return false
                    val length = (bytes.u8(index) shl 8) or bytes.u8(index + 1)
                    if (length < 2 || index + length > bytes.size) return false
                    val end = index + length
                    val start = index + 2
                    if (marker == 0xe1 && length >= 8 && bytes.tag(start, "Exif\u0000\u0000")) {
                        metadata += Exif(start + 6, end)
                    }
                    scanning = marker == 0xda
                    hasScan = hasScan || scanning
                    index = end
                }
            }
        }
        return false
    }

    private fun chunks(bytes: ByteArray, metadata: MutableList<Exif>, png: Boolean): Boolean {
        val words = ByteBuffer.wrap(bytes).order(if (png) ByteOrder.BIG_ENDIAN else ByteOrder.LITTLE_ENDIAN)
        val limit = if (png) bytes.size.toLong() else words.getInt(4).toLong() + 8
        if (limit !in 12L..bytes.size.toLong()) return false
        var index = if (png) 8 else 12
        while (index + 8 <= limit) {
            val length = words.getInt(if (png) index else index + 4)
            val start = index + 8
            val end = start.toLong() + length
            val next = end + if (png) 4 else length % 2
            if (length < 0 || next > limit) return false
            if (png) {
                val crc = CRC32().apply { update(bytes, index + 4, length + 4) }
                if (crc.value.toInt() != words.getInt(end.toInt())) return false
                if (bytes.tag(index + 4, "IEND")) return length == 0
                if (bytes.tag(index + 4, "eXIf")) metadata += Exif(start, end.toInt(), index + 4)
            } else if (bytes.tag(index, "EXIF")) {
                val tiff = if (length >= 6 && bytes.tag(start, "Exif\u0000\u0000")) start + 6 else start
                metadata += Exif(tiff, end.toInt())
            }
            index = next.toInt()
        }
        return !png && index.toLong() == limit
    }

    // The display applies orientation itself so every platform sees the same raw decoder dimensions.
    private fun normalizeExif(bytes: ByteArray, exif: Exif): Input {
        val tiff = ByteBuffer.wrap(bytes, exif.start, exif.end - exif.start).slice()
        if (tiff.limit() < 8) return Input(bytes, 1)
        tiff.order(when (tiff.getShort(0).toInt()) {
            0x4949 -> ByteOrder.LITTLE_ENDIAN
            0x4d4d -> ByteOrder.BIG_ENDIAN
            else -> return Input(bytes, 1)
        })
        if (tiff.getShort(2).toInt() != 42) return Input(bytes, 1)
        val ifd = tiff.getInt(4)
        if (ifd !in 8..tiff.limit() - 2) return Input(bytes, 1)
        val entries = tiff.getShort(ifd).toInt() and 0xffff
        for (i in 0 until entries) {
            val entry = ifd + 2 + 12 * i
            if (entry > tiff.limit() - 12) break
            if (tiff.getShort(entry).toInt() != 0x112 ||
                tiff.getShort(entry + 2).toInt() != 3 || tiff.getInt(entry + 4) != 1
            ) continue
            val orientation = tiff.getShort(entry + 8).toInt()
            if (orientation !in 2..8) break
            val normalized = bytes.copyOf()
            ByteBuffer.wrap(normalized).order(tiff.order()).putShort(exif.start + entry + 8, 1)
            exif.pngChunk?.let { chunk ->
                val crc = CRC32().apply { update(normalized, chunk, exif.end - chunk) }
                ByteBuffer.wrap(normalized).putInt(exif.end, crc.value.toInt())
            }
            return Input(normalized, orientation)
        }
        return Input(bytes, 1)
    }

    private fun ByteArray.u8(index: Int): Int = this[index].toInt() and 0xff
    private fun ByteArray.tag(index: Int, tag: String): Boolean =
        tag.indices.all { u8(index + it) == tag[it].code }
}
