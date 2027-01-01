package com.georgebuilds.tvhome.pilot

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import kotlin.math.roundToInt

internal class WallpaperBackdrop(
    val image: WallpaperBitmap,
    val base: Int,
    val dimPercent: Int,
) : Drawable() {
    val bitmap: Bitmap get() = image.bitmap
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val scrim = Paint().apply {
        color = base
        alpha = (255 * dimPercent / 100f).roundToInt()
    }
    private val destination = RectF()

    override fun onBoundsChange(bounds: Rect) {
        val quarterTurn = image.orientation >= 5
        val width = if (quarterTurn) bitmap.height else bitmap.width
        val height = if (quarterTurn) bitmap.width else bitmap.height
        val scale = maxOf(bounds.width().toFloat() / width, bounds.height().toFloat() / height)
        val halfWidth = bitmap.width * scale / 2
        val halfHeight = bitmap.height * scale / 2
        destination.set(
            -halfWidth, -halfHeight, halfWidth, halfHeight,
        )
    }

    override fun draw(canvas: Canvas) {
        canvas.save()
        canvas.clipRect(bounds)
        canvas.drawColor(base)
        canvas.save()
        canvas.translate(bounds.exactCenterX(), bounds.exactCenterY())
        when (image.orientation) {
            3 -> canvas.rotate(180f)
            5, 6, 7 -> canvas.rotate(90f)
            8 -> canvas.rotate(270f)
        }
        when (image.orientation) {
            2, 7 -> canvas.scale(-1f, 1f)
            4, 5 -> canvas.scale(1f, -1f)
        }
        canvas.drawBitmap(bitmap, null, destination, paint)
        canvas.restore()
        canvas.drawRect(bounds, scrim)
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
    @Deprecated("Drawable opacity is a legacy API")
    override fun getOpacity(): Int = PixelFormat.OPAQUE
}
