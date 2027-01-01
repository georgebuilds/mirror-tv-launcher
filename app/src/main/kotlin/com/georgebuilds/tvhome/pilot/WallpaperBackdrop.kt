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
    val bitmap: Bitmap,
    val base: Int,
    val dimPercent: Int,
) : Drawable() {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val scrim = Paint().apply {
        color = base
        alpha = (255 * dimPercent / 100f).roundToInt()
    }
    private val destination = RectF()

    override fun onBoundsChange(bounds: Rect) {
        val scale = maxOf(bounds.width().toFloat() / bitmap.width, bounds.height().toFloat() / bitmap.height)
        val halfWidth = bitmap.width * scale / 2
        val halfHeight = bitmap.height * scale / 2
        destination.set(
            bounds.exactCenterX() - halfWidth, bounds.exactCenterY() - halfHeight,
            bounds.exactCenterX() + halfWidth, bounds.exactCenterY() + halfHeight,
        )
    }

    override fun draw(canvas: Canvas) {
        canvas.save()
        canvas.clipRect(bounds)
        canvas.drawColor(base)
        canvas.drawBitmap(bitmap, null, destination, paint)
        canvas.drawRect(bounds, scrim)
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
    @Deprecated("Drawable opacity is a legacy API")
    override fun getOpacity(): Int = PixelFormat.OPAQUE
}
