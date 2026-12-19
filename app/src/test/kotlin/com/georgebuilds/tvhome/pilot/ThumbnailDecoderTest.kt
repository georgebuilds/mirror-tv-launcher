package com.georgebuilds.tvhome.pilot

import com.georgebuilds.tvhome.core.ThumbnailRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class ThumbnailDecoderTest {
    private fun pngWithChunks(colorType: Int, extraChunkType: String? = null): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        // IHDR: length 13
        out.write(byteArrayOf(0, 0, 0, 13))
        out.write("IHDR".toByteArray(Charsets.US_ASCII))
        val ihdr = ByteArray(13)
        ihdr[3] = 10 // width = 10
        ihdr[7] = 10 // height = 10
        ihdr[8] = 8  // bit depth = 8
        ihdr[9] = colorType.toByte()
        out.write(ihdr)
        out.write(ByteArray(4)) // crc
        if (extraChunkType != null) {
            out.write(byteArrayOf(0, 0, 0, 4))
            out.write(extraChunkType.toByteArray(Charsets.US_ASCII))
            out.write(ByteArray(4)) // payload
            out.write(ByteArray(4)) // crc
        }
        // IDAT
        out.write(byteArrayOf(0, 0, 0, 1))
        out.write("IDAT".toByteArray(Charsets.US_ASCII))
        out.write(byteArrayOf(0))
        out.write(ByteArray(4))
        return out.toByteArray()
    }

    private fun webpWithChunk(fourCc: String, vp8xFlags: Int = 0): ByteArray {
        val out = ByteArray(30)
        "RIFF".toByteArray().copyInto(out, 0)
        "WEBP".toByteArray().copyInto(out, 8)
        fourCc.toByteArray().copyInto(out, 12)
        if (fourCc == "VP8X") out[20] = vp8xFlags.toByte()
        return out
    }

    @Test fun detectsStaticPngJpegWebpAndRejectsAnimatedAndDisallowedFormats() {
        val rgbPng = pngWithChunks(colorType = 2)
        val rgbaPng = pngWithChunks(colorType = 6)
        val trnsPng = pngWithChunks(colorType = 3, extraChunkType = "tRNS")
        val apng = pngWithChunks(colorType = 6, extraChunkType = "acTL")
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()) + ByteArray(20)
        val vp8Webp = webpWithChunk("VP8 ")
        val vp8lWebp = webpWithChunk("VP8L")
        val vp8xAlphaStatic = webpWithChunk("VP8X", vp8xFlags = 0x10)
        val vp8xAnimated = webpWithChunk("VP8X", vp8xFlags = 0x02)
        val gif = "GIF89a1234567890".toByteArray()
        val svg = "<svg xmlns='http://www.w3.org/2000/svg'></svg>".toByteArray()
        val bmp = "BM00000000000000".toByteArray()
        val heif = byteArrayOf(0, 0, 0, 24) + "ftypheic00000000".toByteArray()

        assertEquals(ThumbnailDecoder.ImageFormat.PNG, ThumbnailDecoder.detectFormat(rgbPng))
        assertEquals(ThumbnailDecoder.ImageFormat.PNG, ThumbnailDecoder.detectFormat(rgbaPng))
        assertEquals(ThumbnailDecoder.ImageFormat.PNG, ThumbnailDecoder.detectFormat(trnsPng))
        assertNull(ThumbnailDecoder.detectFormat(apng))

        assertEquals(ThumbnailDecoder.ImageFormat.JPEG, ThumbnailDecoder.detectFormat(jpeg))
        assertEquals(ThumbnailDecoder.ImageFormat.WEBP, ThumbnailDecoder.detectFormat(vp8Webp))
        assertEquals(ThumbnailDecoder.ImageFormat.WEBP, ThumbnailDecoder.detectFormat(vp8lWebp))
        assertEquals(ThumbnailDecoder.ImageFormat.WEBP, ThumbnailDecoder.detectFormat(vp8xAlphaStatic))
        assertNull(ThumbnailDecoder.detectFormat(vp8xAnimated))

        assertNull(ThumbnailDecoder.detectFormat(gif))
        assertNull(ThumbnailDecoder.detectFormat(svg))
        assertNull(ThumbnailDecoder.detectFormat(bmp))
        assertNull(ThumbnailDecoder.detectFormat(heif))
        assertNull(ThumbnailDecoder.detectFormat(ByteArray(4)))
        assertNull(ThumbnailDecoder.detectFormat(ByteArray(ThumbnailRules.MAX_BYTES + 1)))

        // RGB_565 vs ARGB_8888 preference.
        assertTrue(ThumbnailDecoder.prefersRgb565(jpeg, ThumbnailDecoder.ImageFormat.JPEG))
        assertTrue(ThumbnailDecoder.prefersRgb565(rgbPng, ThumbnailDecoder.ImageFormat.PNG))
        assertFalse(ThumbnailDecoder.prefersRgb565(rgbaPng, ThumbnailDecoder.ImageFormat.PNG))
        assertFalse(ThumbnailDecoder.prefersRgb565(trnsPng, ThumbnailDecoder.ImageFormat.PNG))
        assertTrue(ThumbnailDecoder.prefersRgb565(vp8Webp, ThumbnailDecoder.ImageFormat.WEBP))
        assertFalse(ThumbnailDecoder.prefersRgb565(vp8lWebp, ThumbnailDecoder.ImageFormat.WEBP))
        assertFalse(ThumbnailDecoder.prefersRgb565(vp8xAlphaStatic, ThumbnailDecoder.ImageFormat.WEBP))
    }

    @Test fun enforcesSizeCapBoundsAndTargetScaling() {
        assertEquals(10, ThumbnailDecoder.readCappedBytes(ByteArrayInputStream(ByteArray(10))).size)
        assertThrows(IllegalArgumentException::class.java) {
            ThumbnailDecoder.readCappedBytes(ByteArrayInputStream(ByteArray(0)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            ThumbnailDecoder.readCappedBytes(ByteArrayInputStream(ByteArray(ThumbnailRules.MAX_BYTES + 1)))
        }

        assertTrue(ThumbnailDecoder.validatePreDecodeBounds(1920, 1080))
        assertFalse(ThumbnailDecoder.validatePreDecodeBounds(1921, 1080))
        assertFalse(ThumbnailDecoder.validatePreDecodeBounds(1920, 1081))
        assertFalse(ThumbnailDecoder.validatePreDecodeBounds(0, 100))
        assertFalse(ThumbnailDecoder.validatePreDecodeBounds(100, -1))

        assertEquals(1, ThumbnailDecoder.computeSampleSize(480, 270))
        assertEquals(2, ThumbnailDecoder.computeSampleSize(960, 540))
        assertEquals(4, ThumbnailDecoder.computeSampleSize(1920, 1080))

        assertEquals(ThumbnailDecoder.Dimensions(320, 180), ThumbnailDecoder.computeTargetDimensions(320, 180))
        assertEquals(ThumbnailDecoder.Dimensions(480, 270), ThumbnailDecoder.computeTargetDimensions(1920, 1080))
        assertEquals(ThumbnailDecoder.Dimensions(270, 270), ThumbnailDecoder.computeTargetDimensions(1000, 1000))
    }
}
