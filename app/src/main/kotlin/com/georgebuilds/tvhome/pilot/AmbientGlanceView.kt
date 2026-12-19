package com.georgebuilds.tvhome.pilot

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.text.format.DateFormat
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.georgebuilds.tvhome.core.AmbientConfig
import com.georgebuilds.tvhome.core.AmbientDrift
import com.georgebuilds.tvhome.core.AmbientState
import com.georgebuilds.tvhome.core.DriftOffset
import com.georgebuilds.tvhome.core.HomeFont
import com.georgebuilds.tvhome.core.HomeTheme
import com.georgebuilds.tvhome.core.HookPanel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal class AmbientGlanceView(context: Context) : FrameLayout(context) {
    private data class PanelCardViews(
        val meta: TextView,
        val body: LinearLayout,
    )

    private var palette = HomePalette.ambientOf(HomeTheme.LUMEN)
    private var currentFont = HomeFont.SYSTEM
    private var showingClock = false
    private var showingPanels = false
    private val panelCards = mutableMapOf<String, PanelCardViews>()

    private val stage = LinearLayout(context).apply {
        id = R.id.ambient_stage
        gravity = Gravity.CENTER
        isFocusable = false
        descendantFocusability = FOCUS_BLOCK_DESCENDANTS
    }

    private val accentBar = View(context).apply {
        isFocusable = false
    }

    private val clockView = TextView(context).apply {
        id = R.id.ambient_clock
        typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        fontFeatureSettings = "tnum"
        maxLines = 1
        includeFontPadding = false
        isFocusable = false
    }

    private val dateView = TextView(context).apply {
        id = R.id.ambient_date
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        isFocusable = false
    }

    private val clockBlock = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        isFocusable = false
        addView(accentBar, LinearLayout.LayoutParams(dp(36), dp(3)).apply { bottomMargin = dp(14) })
        addView(clockView, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(dateView, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(10)
        })
    }

    private val panelsColumn = LinearLayout(context).apply {
        id = R.id.ambient_panels
        orientation = LinearLayout.VERTICAL
        isFocusable = false
    }

    private val blackoutHint = TextView(context).apply {
        id = R.id.ambient_blackout_hint
        textSize = 14f
        gravity = Gravity.CENTER
        text = context.getString(R.string.ambient_blackout_hint)
        visibility = GONE
        isFocusable = false
    }

    private val announcer = TextView(context).apply {
        setTextColor(Color.TRANSPARENT)
        textSize = 1f
        text = ""
        isFocusable = false
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    init {
        id = R.id.ambient_overlay
        visibility = GONE
        setBackgroundColor(Color.BLACK)
        isFocusable = true
        isFocusableInTouchMode = true
        descendantFocusability = FOCUS_BLOCK_DESCENDANTS
        contentDescription = context.getString(R.string.ambient_overlay_description)

        val screen = resources.displayMetrics
        val driftMargin = dp(AmbientDrift.MAX_OFFSET_DP)
        val padX = (screen.widthPixels * 0.05).toInt() + driftMargin
        val padY = (screen.heightPixels * 0.05).toInt() + driftMargin
        setPadding(padX, padY, padX, padY)

        addView(stage, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER))
        addView(blackoutHint, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        addView(announcer, LayoutParams(1, 1, Gravity.TOP or Gravity.START))
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

    private fun borderDrawable(strokeColor: Int, radiusDp: Int): GradientDrawable = GradientDrawable().apply {
        cornerRadius = dp(radiusDp).toFloat()
        setColor(palette.background)
        setStroke(dp(1), strokeColor)
    }

    fun render(
        theme: HomeTheme,
        config: AmbientConfig,
        state: AmbientState,
        nowWallMs: Long,
        panels: List<HookPanel>,
        panelContents: Map<String, PanelContent?>,
        announce: Boolean = false,
        font: HomeFont = HomeFont.SYSTEM,
    ) {
        palette = HomePalette.ambientOf(theme)
        currentFont = font
        setBackgroundColor(palette.background)

        showingClock = config.showClock
        showingPanels = config.showPanels && panels.isNotEmpty()
        val effectiveBlackout = !showingClock && !showingPanels

        accentBar.background = GradientDrawable().apply {
            cornerRadius = dp(2).toFloat()
            setColor(palette.accent)
        }
        if (font == HomeFont.SYSTEM) {
            clockView.typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            clockView.fontFeatureSettings = "tnum"
            dateView.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            dateView.fontFeatureSettings = null
            blackoutHint.typeface = Typeface.DEFAULT
        } else {
            HomeTypography.applyTo(clockView, font, bold = false, tabularNumerals = true)
            HomeTypography.applyTo(dateView, font, bold = true)
            HomeTypography.applyTo(blackoutHint, font, bold = false)
        }
        clockView.setTextColor(palette.clock)
        dateView.setTextColor(palette.date)
        blackoutHint.setTextColor(palette.meta)

        stage.removeAllViews()
        panelsColumn.removeAllViews()
        panelCards.clear()

        if (effectiveBlackout) {
            stage.visibility = GONE
        } else {
            stage.visibility = VISIBLE
            val split = showingClock && showingPanels
            stage.orientation = if (split) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            stage.gravity = Gravity.CENTER

            if (showingClock) {
                clockBlock.gravity = if (split) Gravity.START else Gravity.CENTER_HORIZONTAL
                clockView.textSize = if (split) 84f else 96f
                dateView.textSize = if (split) 20f else 22f
                val clockParams = if (split) {
                    LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.02f).apply { marginEnd = dp(36) }
                } else {
                    LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
                }
                stage.addView(clockBlock, clockParams)
            }

            if (showingPanels) {
                for ((index, panel) in panels.withIndex()) {
                    val card = buildPanelCard(panel, panelContents[panel.id])
                    val params = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                        if (index > 0) topMargin = dp(12)
                    }
                    panelsColumn.addView(card, params)
                }
                val screenWidth = resources.displayMetrics.widthPixels
                val soloWidth = minOf((screenWidth * 0.54).toInt(), dp(560))
                val panelsParams = if (split) {
                    LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
                } else {
                    LinearLayout.LayoutParams(soloWidth, LayoutParams.WRAP_CONTENT)
                }
                stage.addView(panelsColumn, panelsParams)
            }
        }

        blackoutHint.visibility = if (state.showBlackoutHint) VISIBLE else GONE
        updateClockAndDrift(nowWallMs, state.drift)

        if (announce) {
            announcer.text = ""
            announcer.text = context.getString(R.string.ambient_entered_announcement)
        }
    }

    fun updateClockAndDrift(nowWallMs: Long, drift: DriftOffset) {
        if (showingClock) {
            val date = Date(nowWallMs)
            clockView.text = DateFormat.getTimeFormat(context).format(date)
            val locale = Locale.getDefault()
            val pattern = DateFormat.getBestDateTimePattern(locale, "EEEEMMMd")
            dateView.text = SimpleDateFormat(pattern, locale).format(date)
        }
        val density = resources.displayMetrics.density
        stage.translationX = drift.xDp * density
        stage.translationY = drift.yDp * density
    }

    fun updatePanel(panel: HookPanel, content: PanelContent?) {
        val views = panelCards[panel.id] ?: return
        renderPanelBody(views, content)
    }

    fun hideBlackoutHint() {
        blackoutHint.visibility = GONE
    }

    fun clearPanels() {
        panelCards.clear()
        panelsColumn.removeAllViews()
    }

    fun hide() {
        visibility = GONE
        blackoutHint.visibility = GONE
        announcer.text = ""
    }

    private fun buildPanelCard(panel: HookPanel, content: PanelContent?): LinearLayout {
        val title = TextView(context).apply {
            text = panel.title
            textSize = 16f
            setTypeface(null, Typeface.BOLD)
            setTextColor(palette.panelText)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            isFocusable = false
        }
        val meta = TextView(context).apply {
            textSize = 13f
            setTextColor(palette.meta)
            maxLines = 1
            visibility = GONE
            isFocusable = false
        }
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isFocusable = false
            addView(title, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(meta, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(10)
            })
        }
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            isFocusable = false
        }
        val views = PanelCardViews(meta, body)
        panelCards[panel.id] = views
        renderPanelBody(views, content)

        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = borderDrawable(palette.border, radiusDp = 8)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            isFocusable = false
            descendantFocusability = FOCUS_BLOCK_DESCENDANTS
            addView(header, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            addView(body, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8)
            })
        }
    }

    private fun renderPanelBody(views: PanelCardViews, content: PanelContent?) {
        views.body.removeAllViews()
        if (content == null) {
            views.meta.visibility = GONE
            views.body.addView(dimText("Unavailable", size = 15f, color = palette.meta))
            return
        }
        if (content.stale) {
            val formatted = DateFormat.getTimeFormat(context).format(Date(content.saved))
            views.meta.text = "Cached · $formatted"
            views.meta.visibility = VISIBLE
        } else {
            views.meta.visibility = GONE
        }
        if (content.items.isEmpty()) {
            views.body.addView(dimText("No items", size = 15f, color = palette.meta))
            return
        }
        for ((index, item) in content.items.withIndex()) {
            val rowView: View = when (item) {
                is PanelItem.Agenda -> LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    isFocusable = false
                    addView(dimText(item.time, size = 15f, color = palette.accent, bold = true).apply {
                        fontFeatureSettings = "tnum"
                    })
                    addView(
                        dimText(item.title, size = 15f, color = palette.panelText),
                        LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                            marginStart = dp(10)
                            marginEnd = dp(10)
                        },
                    )
                    addView(dimText(item.status, size = 14f, color = palette.meta))
                }
                is PanelItem.Chip -> {
                    val strokeColor = when (item.tone) {
                        "good" -> palette.good
                        "attention" -> palette.warning
                        else -> palette.border
                    }
                    val markText = when (item.tone) {
                        "good" -> "✓"
                        "attention" -> "!"
                        else -> null
                    }
                    val markColor = when (item.tone) {
                        "good" -> palette.good
                        "attention" -> palette.warning
                        else -> palette.meta
                    }
                    LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        background = borderDrawable(strokeColor, radiusDp = 6)
                        setPadding(dp(10), dp(4), dp(10), dp(4))
                        isFocusable = false
                        addView(dimText(item.label, size = 14f, color = palette.meta))
                        addView(
                            dimText(item.value, size = 14f, color = palette.panelText, bold = true),
                            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                                marginStart = dp(8)
                            },
                        )
                        if (markText != null) {
                            addView(
                                dimText(markText, size = 14f, color = markColor, bold = true),
                                LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                                    marginStart = dp(6)
                                },
                            )
                        }
                    }
                }
            }
            val rowParams = if (item is PanelItem.Chip) {
                LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
            } else {
                LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            }.apply {
                if (index > 0) topMargin = dp(6)
            }
            views.body.addView(rowView, rowParams)
        }
    }

    private fun dimText(value: String, size: Float, color: Int, bold: Boolean = false): TextView = TextView(context).apply {
        text = value
        textSize = size
        setTextColor(color)
        HomeTypography.applyTo(this, currentFont, bold = bold)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        isFocusable = false
    }
}
