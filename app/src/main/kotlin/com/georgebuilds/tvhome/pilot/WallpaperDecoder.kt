package com.georgebuilds.tvhome.pilot

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.os.Build
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.math.roundToInt

internal data class WallpaperBitmap(val bitmap: Bitmap, val orientation: Int = 1)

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

    fun decode(encoded: ByteArray): WallpaperBitmap? {
        val (bytes, orientation) = WallpaperEncoding.inspect(encoded) ?: return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IOException("Wallpaper bounds are unavailable.")
        if (!acceptsDimensions(bounds.outWidth, bounds.outHeight)) return null
        val quarterTurn = orientation >= 5
        val width = if (quarterTurn) bounds.outHeight else bounds.outWidth
        val height = if (quarterTurn) bounds.outWidth else bounds.outHeight
        val srgb = ColorSpace.get(ColorSpace.Named.SRGB)
        val decoded = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val (targetWidth, targetHeight) = targetSize(width, height)
            try {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
                    require(info.size.width == bounds.outWidth && info.size.height == bounds.outHeight)
                    if (quarterTurn) decoder.setTargetSize(targetHeight, targetWidth)
                    else decoder.setTargetSize(targetWidth, targetHeight)
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.setTargetColorSpace(srgb)
                }
            } catch (error: ImageDecoder.DecodeException) {
                if (error.error == ImageDecoder.DecodeException.SOURCE_MALFORMED_DATA ||
                    error.error == ImageDecoder.DecodeException.SOURCE_INCOMPLETE
                ) return null
                throw error
            }
        } else {
            var sample = 1
            while ((width + sample - 1) / sample > MAX_WIDTH || (height + sample - 1) / sample > MAX_HEIGHT) {
                sample *= 2
            }
            val options = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inPreferredColorSpace = srgb
            }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        } ?: throw IOException("Wallpaper pixels are unavailable.")
        val uprightWidth = if (quarterTurn) decoded.height else decoded.width
        val uprightHeight = if (quarterTurn) decoded.width else decoded.height
        if (uprightWidth !in 1..MAX_WIDTH || uprightHeight !in 1..MAX_HEIGHT) {
            decoded.recycle()
            return null
        }
        return WallpaperBitmap(decoded, orientation)
    }
}
