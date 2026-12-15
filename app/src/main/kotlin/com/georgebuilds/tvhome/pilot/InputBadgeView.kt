package com.georgebuilds.tvhome.pilot

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.georgebuilds.tvhome.core.TvInputBadge
import com.georgebuilds.tvhome.core.TvInputBadgeKind

/** Resolution-independent Canvas vector badge for hardware TV inputs. */
@android.annotation.SuppressLint("ViewConstructor")
internal class InputBadgeView(
    context: Context,
    private val badge: TvInputBadge,
    private val style: Style,
    palette: HomePalette,
) : LinearLayout(context) {
    enum class Style { GRID, LIST, ALL_APPS }

    @android.annotation.SuppressLint("ViewConstructor")
    private class PortVectorView(
        context: Context,
        private val kind: TvInputBadgeKind,
    ) : View(context) {
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val path = Path()
        private val rect = RectF()

        fun setColor(color: Int) {
            if (strokePaint.color != color) {
                strokePaint.color = color
                fillPaint.color = color
                invalidate()
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val sx = w / 48f
            val sy = h / 26f
            val stroke = (2.6f * minOf(sx, sy)).coerceAtLeast(1.5f)
            strokePaint.strokeWidth = stroke
            path.reset()

            when (kind) {
                TvInputBadgeKind.HDMI -> {
                    path.moveTo(5f * sx, 4f * sy)
                    path.lineTo(43f * sx, 4f * sy)
                    path.lineTo(43f * sx, 15f * sy)
                    path.lineTo(37f * sx, 22f * sy)
                    path.lineTo(11f * sx, 22f * sy)
                    path.lineTo(5f * sx, 15f * sy)
                    path.close()
                    canvas.drawPath(path, strokePaint)
                    rect.set(13f * sx, 10f * sy, 35f * sx, 13.2f * sy)
                    val r = 1.2f * minOf(sx, sy)
                    canvas.drawRoundRect(rect, r, r, fillPaint)
                }
                TvInputBadgeKind.TUNER -> {
                    path.moveTo(16f * sx, 4f * sy)
                    path.lineTo(24f * sx, 11f * sy)
                    path.lineTo(32f * sx, 4f * sy)
                    canvas.drawPath(path, strokePaint)
                    rect.set(10f * sx, 11f * sy, 38f * sx, 23f * sy)
                    val r = 2.5f * minOf(sx, sy)
                    canvas.drawRoundRect(rect, r, r, strokePaint)
                    canvas.drawCircle(32f * sx, 17f * sy, 1.8f * minOf(sx, sy), fillPaint)
                }
                TvInputBadgeKind.DISPLAY_PORT -> {
                    path.moveTo(6f * sx, 5f * sy)
                    path.lineTo(42f * sx, 5f * sy)
                    path.lineTo(42f * sx, 21f * sy)
                    path.lineTo(12f * sx, 21f * sy)
                    path.lineTo(6f * sx, 15f * sy)
                    path.close()
                    canvas.drawPath(path, strokePaint)
                    rect.set(14f * sx, 11f * sy, 34f * sx, 14f * sy)
                    val r = 1.0f * minOf(sx, sy)
                    canvas.drawRoundRect(rect, r, r, fillPaint)
                }
                TvInputBadgeKind.AV -> {
                    val radius = 5f * minOf(sx, sy)
                    canvas.drawCircle(13f * sx, 13f * sy, radius, strokePaint)
                    canvas.drawCircle(24f * sx, 13f * sy, radius, strokePaint)
                    canvas.drawCircle(35f * sx, 13f * sy, radius, strokePaint)
                }
            }
        }
    }

    private val vectorView = PortVectorView(context, badge.kind)
    private val chipView: TextView?

    private fun dp(value: Int) = (value * resources.displayMetrics.density + .5f).toInt()

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS

        val (iconW, iconH) = when (style) {
            Style.GRID -> 44 to 24
            Style.LIST -> 24 to 14
            Style.ALL_APPS -> 28 to 16
        }
        addView(vectorView, LayoutParams(dp(iconW), dp(iconH)))

        chipView = when (style) {
            Style.GRID -> TextView(context).apply {
                text = badge.code
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                fontFeatureSettings = "tnum"
                maxLines = 1
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(2), dp(8), dp(2))
            }.also { chip ->
                addView(
                    chip,
                    LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                        topMargin = dp(6)
                    },
                )
            }
            Style.LIST -> TextView(context).apply {
                text = badge.code
                textSize = 10f
                setTypeface(null, Typeface.BOLD)
                fontFeatureSettings = "tnum"
                maxLines = 1
                gravity = Gravity.CENTER
            }.also { chip ->
                addView(
                    chip,
                    LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                        topMargin = dp(2)
                    },
                )
            }
            Style.ALL_APPS -> null
        }

        updateStyle(selected = false, palette = palette)
    }

    fun updateStyle(selected: Boolean, palette: HomePalette) {
        vectorView.setColor(if (selected) palette.ring else palette.text)
        when (style) {
            Style.GRID -> chipView?.apply {
                setTextColor(palette.text)
                background = GradientDrawable().apply {
                    cornerRadius = dp(4).toFloat()
                    setColor(palette.surface)
                    setStroke(dp(1), if (selected) palette.ring else palette.border)
                }
            }
            Style.LIST -> chipView?.setTextColor(palette.text)
            Style.ALL_APPS -> Unit
        }
    }
}
