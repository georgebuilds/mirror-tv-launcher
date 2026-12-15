package com.georgebuilds.tvhome.pilot

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import com.georgebuilds.tvhome.core.QrMatrix

internal class QrCodeView(context: Context) : View(context) {
    private val platePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }
    private val modulePaint = Paint().apply {
        color = Color.BLACK
        style = Paint.Style.FILL
        isAntiAlias = false
    }
    private val plateRect = RectF()
    private val cornerRadiusPx = 12f * context.resources.displayMetrics.density

    var matrix: QrMatrix? = null
        set(value) {
            field = value
            invalidate()
        }

    init {
        isFocusable = false
        isFocusableInTouchMode = false
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val defaultSide = (240f * resources.displayMetrics.density + 0.5f).toInt()
        val width = resolveSize(defaultSide, widthMeasureSpec)
        val height = resolveSize(defaultSide, heightMeasureSpec)
        val side = minOf(width, height).coerceAtLeast(1)
        setMeasuredDimension(side, side)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return

        plateRect.set(0f, 0f, w.toFloat(), h.toFloat())
        canvas.drawRoundRect(plateRect, cornerRadiusPx, cornerRadiusPx, platePaint)

        val qr = matrix ?: return
        val totalModules = qr.size + QUIET_ZONE_MODULES * 2
        val modulePx = minOf(w, h) / totalModules
        if (modulePx < 1) return

        val qrPx = qr.size * modulePx
        val left = (w - qrPx) / 2
        val top = (h - qrPx) / 2

        for (y in 0 until qr.size) {
            val py = (top + y * modulePx).toFloat()
            val pyBottom = (top + (y + 1) * modulePx).toFloat()
            for (x in 0 until qr.size) {
                if (qr.get(x, y)) {
                    val px = (left + x * modulePx).toFloat()
                    canvas.drawRect(px, py, px + modulePx, pyBottom, modulePaint)
                }
            }
        }
    }

    companion object {
        const val QUIET_ZONE_MODULES = 4
    }
}
