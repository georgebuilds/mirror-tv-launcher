package com.georgebuilds.tvhome.pilot

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.georgebuilds.tvhome.core.HomeAppearance
import com.georgebuilds.tvhome.core.HomeLayout
import com.georgebuilds.tvhome.core.HomeNavigation
import com.georgebuilds.tvhome.core.HomeTheme
import com.georgebuilds.tvhome.core.HookPanel
import com.georgebuilds.tvhome.core.RailPosition
import java.util.function.IntConsumer

/** One TV surface for Home and the read-only profile preview. */
internal class HomeView(context: Context) : LinearLayout(context) {
    private data class Palette(val background: Int, val surface: Int, val art: Int, val text: Int, val ring: Int)
    private data class Tile(val view: View, val label: TextView)

    private class BannerFrame(context: Context) : FrameLayout(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val width = minOf(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec) * 16 / 9)
            super.onMeasure(
                MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(width * 9 / 16, MeasureSpec.EXACTLY),
            )
        }
    }

    private val title = text(30f, bold = true)
    private val hint = text(15f)
    private val body = LinearLayout(context)
    private val controlRail = LinearLayout(context).apply { orientation = VERTICAL }
    private val appArea = LinearLayout(context).apply { orientation = VERTICAL }
    private val panelRow = LinearLayout(context)
    private val panelBodies = mutableMapOf<String, LinearLayout>()
    private val panelContent = mutableMapOf<String, PanelContent?>()
    private val counter = text(15f).apply { gravity = Gravity.END }
    private val tiles = mutableMapOf<Int, Tile>()
    private var palette = palette(HomeTheme.SPRUCE_NIGHT)
    private var focus = HomeNavigation.SETTINGS
    private var moving = false
    private var rebuilding = false
    var onFocus = IntConsumer {}
    var onActivate = IntConsumer {}
    val focusedIndex get() = focus

    init {
        orientation = VERTICAL
        addView(title)
        addView(hint)
        body.layoutDirection = View.LAYOUT_DIRECTION_LTR
        addView(panelRow)
        addView(body, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(12) })
        addView(counter)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density + .5f).toInt()

    private fun text(size: Float, bold: Boolean = false) = TextView(context).apply {
        textSize = size
        if (bold) setTypeface(null, Typeface.BOLD)
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun palette(theme: HomeTheme) = when (theme) {
        HomeTheme.SPRUCE_NIGHT -> Palette(0xff0e1c18.toInt(), 0xff20352e.toInt(), 0xff2d4b40.toInt(), 0xfff5f7ed.toInt(), 0xffe2ffd8.toInt())
        HomeTheme.WARM_PAPER -> Palette(0xfff3ecdc.toInt(), 0xffe5d8bc.toInt(), 0xffd8c8a6.toInt(), 0xff261e15.toInt(), 0xff312116.toInt())
    }

    private fun surface(fill: Int, selected: Boolean = false) = GradientDrawable().apply {
        cornerRadius = dp(8).toFloat()
        setColor(fill)
        if (selected) {
            if (moving) setStroke(dp(3), palette.ring, dp(7).toFloat(), dp(4).toFloat())
            else setStroke(dp(3), palette.ring)
        }
    }

    private fun art(target: Target, compact: Boolean): View = FrameLayout(context).apply {
        val surface = if (compact) FrameLayout(context) else BannerFrame(context)
        val size = if (compact) LayoutParams.MATCH_PARENT else LayoutParams.WRAP_CONTENT
        addView(surface, FrameLayout.LayoutParams(size, size, Gravity.CENTER))
        surface.setBackgroundColor(palette.art)
        val drawable: Drawable? = if (compact) null else target.banner ?: target.icon
        if (drawable == null) {
            surface.addView(text(if (compact) 20f else 26f, bold = true).apply {
                text = target.label.split(Regex("\\s+")).filter(String::isNotBlank)
                    .take(2).mapNotNull { it.firstOrNull()?.uppercase() }.joinToString("")
                setTextColor(palette.text)
                gravity = Gravity.CENTER
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        } else {
            val isBanner = target.banner != null
            val drawableSize = if (isBanner) LayoutParams.MATCH_PARENT else dp(46)
            surface.addView(ImageView(context).apply {
                setImageDrawable(drawable)
                scaleType = if (isBanner) ImageView.ScaleType.CENTER_CROP else ImageView.ScaleType.FIT_CENTER
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }, FrameLayout.LayoutParams(drawableSize, drawableSize, Gravity.CENTER))
        }
    }

    private fun addTile(index: Int, label: String, target: Target?, compact: Boolean): View {
        val control = target == null
        val labelView = text(if (control) 16f else 18f, bold = true).apply {
            text = label
            maxLines = 2
            if (!compact && !control) minLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(8), dp(4), dp(8), dp(4))
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val card = LinearLayout(context).apply {
            orientation = if (compact) HORIZONTAL else VERTICAL
            setPadding(dp(5), dp(5), dp(5), dp(5))
            isFocusable = true
            isFocusableInTouchMode = true
            isClickable = true
            contentDescription = label
            if (target != null) {
                val artParams = if (compact) LayoutParams(dp(52), LayoutParams.MATCH_PARENT)
                    else LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)
                addView(art(target, compact), artParams)
            }
            addView(labelView, if (compact) LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)
                else LayoutParams(LayoutParams.MATCH_PARENT, if (control) dp(45) else LayoutParams.WRAP_CONTENT))
            setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus && !rebuilding) {
                    focus = index
                    onFocus.accept(index)
                    decorate()
                }
            }
            setOnClickListener {
                requestFocus()
                onActivate.accept(index)
            }
        }
        tiles[index] = Tile(card, labelView)
        return card
    }

    private fun decorate() {
        tiles.forEach { (index, tile) ->
            val selected = index == focus
            tile.view.background = surface(palette.surface, selected)
            tile.label.setTextColor(if (selected) palette.background else palette.text)
            tile.label.setBackgroundColor(if (selected) palette.ring else palette.surface)
        }
    }

    fun clearPanels() {
        panelContent.clear()
        panelBodies.values.forEach { it.removeAllViews() }
    }

    fun updatePanel(panel: HookPanel, content: PanelContent?) {
        panelContent[panel.id] = content
        panelBodies[panel.id]?.let { renderItems(it, content) }
    }

    private fun panelLabel(value: String, size: Float = 16f, bold: Boolean = false) = text(size, bold).apply {
        text = value
        setTextColor(palette.text)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    private fun renderItems(body: LinearLayout, content: PanelContent?) {
        body.removeAllViews()
        if (content == null) {
            body.addView(panelLabel("Unavailable"))
            return
        }
        if (content.stale) {
            val time = android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(content.saved))
            body.addView(panelLabel("Cached · $time"))
        }
        if (content.items.isEmpty()) body.addView(panelLabel("No items"))
        for (item in content.items) {
            when (item) {
                is PanelItem.Agenda -> body.addView(LinearLayout(context).apply {
                    addView(panelLabel(item.time, bold = true))
                    addView(panelLabel(item.title), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginStart = dp(8)
                        marginEnd = dp(8)
                    })
                    addView(panelLabel(item.status))
                })
                is PanelItem.Chip -> {
                    val mark = when (item.tone) {
                        "attention" -> "  !"
                        "good" -> "  ✓"
                        else -> ""
                    }
                    body.addView(panelLabel("${item.label}   ${item.value}$mark").apply {
                        background = surface(palette.art)
                        setPadding(dp(8), 0, dp(8), 0)
                    }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(2) })
                }
            }
        }
    }

    private fun showPanels(panels: List<HookPanel>, preview: Boolean) {
        panelRow.removeAllViews()
        panelBodies.clear()
        for (panel in panels) {
            val body = LinearLayout(context).apply { orientation = VERTICAL }
            panelBodies[panel.id] = body
            if (preview) body.addView(panelLabel("Preview · ${panel.template.value}"))
            else renderItems(body, panelContent[panel.id])
            panelRow.addView(LinearLayout(context).apply {
                orientation = VERTICAL
                background = surface(palette.surface)
                setPadding(dp(10), dp(4), dp(10), dp(4))
                addView(panelLabel(panel.title, 18f, bold = true))
                addView(body)
            }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(5) })
        }
    }

    fun show(
        apps: List<Target>,
        appearance: HomeAppearance,
        page: Int,
        selected: Int,
        isMoving: Boolean,
        message: String,
        preview: Boolean = false,
        panels: List<HookPanel> = emptyList(),
    ) {
        rebuilding = true
        focus = selected
        moving = isMoving
        palette = palette(appearance.theme)
        val screen = resources.displayMetrics
        val insetX = (screen.widthPixels * .05).toInt()
        val insetY = (screen.heightPixels * .05).toInt()
        setPadding(insetX, insetY, insetX, insetY)
        setBackgroundColor(palette.background)
        title.text = if (preview) context.getString(R.string.home_preview) else context.getString(R.string.app_name)
        hint.text = message
        counter.text = if (apps.isEmpty()) "" else context.getString(
            R.string.home_pages, page + 1, (apps.size + HomeNavigation.PAGE_SIZE - 1) / HomeNavigation.PAGE_SIZE,
        )
        listOf(title, hint, counter).forEach { it.setTextColor(palette.text) }
        showPanels(panels, preview)
        body.removeAllViews()
        val left = appearance.railPosition == RailPosition.LEFT
        val railParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
            if (left) rightMargin = dp(22) else leftMargin = dp(22)
        }
        if (left) body.addView(controlRail, railParams)
        body.addView(appArea, LayoutParams(0, LayoutParams.MATCH_PARENT, 3f))
        if (!left) body.addView(controlRail, railParams)
        tiles.clear()
        controlRail.removeAllViews()
        appArea.removeAllViews()
        controlRail.addView(
            addTile(HomeNavigation.SETTINGS, context.getString(R.string.device_settings), null, false),
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) },
        )
        controlRail.addView(addTile(HomeNavigation.PROFILE, context.getString(R.string.layout_profile), null, false))
        val columns = appearance.layout.columns
        val compact = appearance.layout == HomeLayout.LIST
        val first = page * HomeNavigation.PAGE_SIZE
        for (offset in 0 until HomeNavigation.PAGE_SIZE step columns) {
            val row = LinearLayout(context)
            for (col in 0 until columns) {
                val index = first + offset + col
                val app = apps.getOrNull(index)
                val view = if (app == null) View(context) else addTile(index, app.label, app, compact)
                row.addView(view, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
                    if (col < columns - 1) marginEnd = dp(12)
                })
            }
            appArea.addView(row, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply {
                if (offset + columns < HomeNavigation.PAGE_SIZE) bottomMargin = dp(if (compact) 5 else 12)
            })
        }
        tiles[focus]?.view?.requestFocus()
        decorate()
        rebuilding = false
    }

    fun select(index: Int) {
        focus = index
        tiles[index]?.view?.requestFocus()
        decorate()
    }
}
