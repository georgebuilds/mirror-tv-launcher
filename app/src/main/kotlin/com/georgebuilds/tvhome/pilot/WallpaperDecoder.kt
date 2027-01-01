package com.georgebuilds.tvhome.pilot

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.os.Build
import java.nio.ByteBuffer
import kotlin.math.roundToInt

internal object WallpaperDecoder {
    const val MAX_BYTES = 4 * 1024 * 1024
    private const val MAX_SOURCE_WIDTH = 3840
    private const val MAX_SOURCE_HEIGHT = 2160
    private const val MAX_WIDTH = 1920
    private const val MAX_HEIGHT = 1080

    fun acceptsDimensions(width: Int, height: Int): Boolean =
        width in 1..MAX_SOURCE_WIDTH && height in 1..MAX_SOURCE_HEIGHT

    fun targetSize(width: Int, height: Int): Pair<Int, Int> {
        val scale = minOf(1.0, MAX_WIDTH.toDouble() / width, MAX_HEIGHT.toDouble() / height)
        return (width * scale).roundToInt().coerceAtLeast(1) to (height * scale).roundToInt().coerceAtLeast(1)
    }

    fun decode(bytes: ByteArray): Bitmap? {
        ThumbnailDecoder.detectFormat(bytes, MAX_BYTES) ?: return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (!acceptsDimensions(bounds.outWidth, bounds.outHeight)) return null
        val srgb = ColorSpace.get(ColorSpace.Named.SRGB)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
                require(acceptsDimensions(info.size.width, info.size.height))
                val (width, height) = targetSize(info.size.width, info.size.height)
                decoder.setTargetSize(width, height)
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetColorSpace(srgb)
            }
        } else {
            val options = BitmapFactory.Options().apply {
                inSampleSize = if (bounds.outWidth > MAX_WIDTH || bounds.outHeight > MAX_HEIGHT) 2 else 1
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inPreferredColorSpace = srgb
            }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        }
    }
}
