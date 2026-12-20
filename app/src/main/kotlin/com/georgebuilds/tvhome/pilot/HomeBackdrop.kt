package com.georgebuilds.tvhome.pilot

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.View
import com.georgebuilds.tvhome.core.HomeAppearance
import com.georgebuilds.tvhome.core.ThemeBackdrop

/** The gradient is built on bounds changes only. Focus updates never touch this drawable. */
internal class HomeBackdrop private constructor(
    private val base: Int,
    private val treatment: ThemeBackdrop,
    private val density: Float,
    private val strength: Float,
) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val basePaint = Paint().apply { color = base }
    private var bottom = 0f

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        if (bounds.isEmpty) {
            paint.shader = null
            return
        }
        val left = bounds.left.toFloat()
        val top = bounds.top.toFloat()
        val width = bounds.width().toFloat()
        val height = bounds.height().toFloat()
        bottom = bounds.bottom.toFloat()
        paint.shader = when (val spec = treatment) {
            is ThemeBackdrop.Glow -> RadialGradient(
                left + width * spec.x, top + height * spec.y, width * spec.radius,
                tint(spec.tint), spec.tint and 0xFFFFFF, Shader.TileMode.CLAMP,
            )
            is ThemeBackdrop.Band -> LinearGradient(
                left, top + height * spec.start, left, top + height * spec.end,
                intArrayOf(spec.tint and 0xFFFFFF, tint(spec.tint), spec.tint and 0xFFFFFF),
                floatArrayOf(0f, (spec.peak - spec.start) / (spec.end - spec.start), 1f), Shader.TileMode.CLAMP,
            )
            is ThemeBackdrop.Edge -> {
                bottom = top + spec.heightDp * density
                LinearGradient(
                    left, top, left + width, top,
                    intArrayOf(spec.pink and 0xFFFFFF, tint(spec.pink), tint(spec.blue), spec.blue and 0xFFFFFF),
                    floatArrayOf(0f, .24f, .76f, 1f), Shader.TileMode.CLAMP,
                )
            }
        }
    }

    private fun tint(color: Int): Int = (color and 0xFFFFFF) or (((color ushr 24) * strength).toInt() shl 24)

    override fun draw(canvas: Canvas) {
        canvas.drawRect(bounds, basePaint)
        if (paint.shader != null) {
            canvas.drawRect(bounds.left.toFloat(), bounds.top.toFloat(), bounds.right.toFloat(), bottom, paint)
        }
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
        basePaint.alpha = alpha
    }
    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        basePaint.colorFilter = colorFilter
    }
    @Deprecated("Drawable opacity is a legacy API")
    override fun getOpacity(): Int = PixelFormat.OPAQUE

    companion object {
        fun applyTo(view: View, appearance: HomeAppearance, palette: HomePalette, strength: Float = 1f) {
            val treatment = ThemeBackdrop.of(appearance.theme, appearance.colorMode, palette.ring)
            val current = view.background as? HomeBackdrop
            if (current?.base == palette.background && current.treatment == treatment && current.strength == strength) return
            view.background = HomeBackdrop(palette.background, treatment, view.resources.displayMetrics.density, strength)
        }
    }
}
