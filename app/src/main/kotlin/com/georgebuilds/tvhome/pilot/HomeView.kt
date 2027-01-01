package com.georgebuilds.tvhome.pilot

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.georgebuilds.tvhome.core.HomeAppearance
import com.georgebuilds.tvhome.core.HomeColorMode
import com.georgebuilds.tvhome.core.HomeEmptyState
import com.georgebuilds.tvhome.core.HomeHeader
import com.georgebuilds.tvhome.core.HomeLayout
import com.georgebuilds.tvhome.core.HomeNavigation
import com.georgebuilds.tvhome.core.HomeSetupSpace
import com.georgebuilds.tvhome.core.HomeTheme
import com.georgebuilds.tvhome.core.HookPanel
import com.georgebuilds.tvhome.core.PanelPlacement
import com.georgebuilds.tvhome.core.RailPosition
import com.georgebuilds.tvhome.core.ThumbnailFit
import com.georgebuilds.tvhome.core.ThumbnailSpec
import java.util.function.IntConsumer

/** One TV surface for Home and the read-only profile preview. */
internal class HomeView(context: Context) : LinearLayout(context) {
    private data class Tile(
        val view: View,
        val labelBox: View,
        val label: TextView,
        val subtitle: TextView?,
        val badgeView: InputBadgeView?,
        val fill: Int,
        val isAppTile: Boolean = false,
        val labelHidden: Boolean = false,
        val displayLabel: String = "",
    )

    private class BannerFrame(context: Context) : FrameLayout(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val width = minOf(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec) * 16 / 9)
            super.onMeasure(
                MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(width * 9 / 16, MeasureSpec.EXACTLY),
            )
        }
    }

    /** Fit whole feed rows, reserving the last line for a count when space runs out. */
    private inner class RailItems : LinearLayout(context) {
        private val overflow = panelLabel("", size = 13f, color = cardSecondaryText)

        init { orientation = VERTICAL }

        fun finishRows() { addView(overflow) }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            if (overflow.parent === this) {
                val width = MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.EXACTLY)
                val natural = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
                val available = MeasureSpec.getSize(heightMeasureSpec)
                overflow.measure(width, natural)
                var used = 0
                var fitWithCount = 0
                val rows = childCount - 1
                for (index in 0 until rows) {
                    val row = getChildAt(index)
                    row.measure(width, natural)
                    val params = row.layoutParams as LayoutParams
                    used += row.measuredHeight + params.topMargin + params.bottomMargin
                    if (used + overflow.measuredHeight <= available) fitWithCount++
                }
                val visible = if (used <= available) rows else fitWithCount
                for (index in 0 until rows) {
                    getChildAt(index).visibility = if (index < visible) VISIBLE else GONE
                }
                overflow.visibility = if (visible < rows) VISIBLE else GONE
                if (visible < rows) {
                    val label = context.getString(R.string.panel_more, rows - visible)
                    if (overflow.text != label) overflow.text = label
                }
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }

    private var palette = HomePalette.of(HomeTheme.LUMEN, HomeColorMode.DARK)
    private var cardSecondaryText = palette.secondaryText
    internal var currentAppearance = HomeAppearance()
        private set
    private var currentHeader = HomeHeader.DEFAULT
    private var currentPreview = false
    private var currentBaseMessage = ""
    private var currentIsTransientMessage = false
    private var currentSetupContent: HomeSetupCardContent? = null
    private var currentSetupDeferrable = true
    private var currentLayout = HomeLayout.GRID
    private var currentPanelCount = 0
    private var setupDeferred = false
    private var focus = HomeNavigation.SETTINGS
    private var moving = false
    private var rebuilding = false
    private var thumbBindGen = 0
    private var wallpaperBitmap: WallpaperBitmap? = null

    private val title = text(30f, bold = true)
    private val hint = text(15f)
    private val headerPanel = LinearLayout(context).apply {
        orientation = VERTICAL
        addView(title, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(hint, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }
    private val sectionHeader = text(14f, bold = true).apply {
        id = R.id.home_section_header
        visibility = GONE
        isFocusable = false
    }
    private val setupCard = LinearLayout(context).apply {
        id = R.id.home_setup_card
        orientation = VERTICAL
        visibility = GONE
        isFocusable = false
    }
    private val body = LinearLayout(context).apply {
        clipChildren = false
        clipToPadding = false
    }
    private val controlRail = LinearLayout(context).apply {
        orientation = VERTICAL
        clipChildren = false
        clipToPadding = false
    }
    private val appArea = LinearLayout(context).apply {
        orientation = VERTICAL
        clipChildren = false
        clipToPadding = false
    }
    private val panelRow = LinearLayout(context)
    private val panelBodies = mutableMapOf<String, LinearLayout>()
    private val panelContent = mutableMapOf<String, PanelContent?>()
    private val counter = text(15f).apply { gravity = Gravity.END }
    private val ambientWakeAnnouncer = TextView(context).apply {
        setTextColor(Color.TRANSPARENT)
        textSize = 1f
        text = ""
        isFocusable = false
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }
    private val tiles = mutableMapOf<Int, Tile>()
    var onFocus = IntConsumer {}
    var onActivate = IntConsumer {}
    var onSetupDeferred: (() -> Unit)? = null
    val focusedIndex get() = focus
    val isSetupCardVisible get() = currentSetupContent != null && !setupDeferred && setupCard.visibility == VISIBLE

    init {
        orientation = VERTICAL
        clipChildren = false
        clipToPadding = false
        addView(headerPanel, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(setupCard, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        body.layoutDirection = View.LAYOUT_DIRECTION_LTR
        addView(panelRow)
        addView(body, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(12) })
        addView(counter)
        addView(ambientWakeAnnouncer, LayoutParams(1, 1))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (currentSetupContent != null && currentSetupDeferrable &&
            MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.UNSPECIFIED) {
            val availableWidth = (MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight).coerceAtLeast(0)
            val widthSpec = MeasureSpec.makeMeasureSpec(availableWidth, MeasureSpec.AT_MOST)
            val exactWidthSpec = MeasureSpec.makeMeasureSpec(availableWidth, MeasureSpec.EXACTLY)
            val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            headerPanel.measure(if (background is WallpaperBackdrop) widthSpec else exactWidthSpec, unspecified)
            setupCard.measure(exactWidthSpec, unspecified)
            panelRow.measure(exactWidthSpec, unspecified)
            counter.measure(widthSpec, unspecified)
            val availableHeight = (MeasureSpec.getSize(heightMeasureSpec) - paddingTop - paddingBottom).coerceAtLeast(0)
            val headerHeight = if (headerPanel.visibility == GONE) 0 else headerPanel.measuredHeight
            val headerAndFooter = headerHeight + counter.measuredHeight + dp(12)
            val cardHeight = setupCard.measuredHeight + dp(8)
            val topPanelsHeight = if (panelRow.childCount > 0) panelRow.measuredHeight else 0
            val fits = HomeSetupSpace.fits(
                availableHeightPx = availableHeight,
                headerAndFooterPx = headerAndFooter,
                cardPx = cardHeight,
                topPanelsPx = topPanelsHeight,
                panelCount = currentPanelCount,
                layout = currentLayout,
                density = resources.displayMetrics.density,
                fontScale = resources.configuration.fontScale,
            )
            val desiredVisibility = if (fits) VISIBLE else GONE
            if (setupCard.visibility != desiredVisibility) {
                setupCard.visibility = desiredVisibility
            }
            if (!fits) {
                if (!setupDeferred) {
                    setupDeferred = true
                    post { onSetupDeferred?.invoke() }
                }
            } else {
                setupDeferred = false
            }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density + .5f).toInt()

    private fun text(size: Float, bold: Boolean = false) = TextView(context).apply {
        textSize = size
        HomeTypography.applyTo(this, currentAppearance.effectiveFont, bold = bold)
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun surface(
        fill: Int,
        selected: Boolean = false,
        stroke: Int = palette.border,
        radiusDp: Int = 8,
    ) = GradientDrawable().apply {
        cornerRadius = dp(radiusDp).toFloat()
        setColor(fill)
        if (selected) {
            if (moving) setStroke(dp(3), palette.ring, dp(7).toFloat(), dp(4).toFloat())
            else setStroke(dp(3), palette.ring)
        } else if (stroke != Color.TRANSPARENT) {
            setStroke(dp(1), stroke)
        }
    }

    private val solidCards get() = currentAppearance.cardOpacityPercent == HomeAppearance.DEFAULT_CARD_OPACITY_PERCENT

    private fun cardSurface(fill: Int, selected: Boolean = false, radiusDp: Int = 8): GradientDrawable {
        val percent = currentAppearance.cardOpacityPercent
        val alpha = (percent * 255 + 50) / 100
        val color = (fill and 0xFFFFFF) or (alpha shl 24)
        return surface(color, selected, if (solidCards) palette.border else Color.TRANSPARENT, radiusDp)
    }

    private fun artSurface(fill: Int, radiusDp: Int) = GradientDrawable().apply {
        cornerRadius = dp(radiusDp).toFloat()
        setColor(fill)
        setStroke(dp(1), palette.border)
    }

    private fun pillBackground(fill: Int, radiusDp: Int = 4) = GradientDrawable().apply {
        cornerRadius = dp(radiusDp).toFloat()
        setColor(fill)
    }

    fun setWallpaper(bitmap: WallpaperBitmap?) {
        if (bitmap === wallpaperBitmap) return
        wallpaperBitmap = bitmap
        updateBackdrop()
        decorate()
    }

    private fun updateBackdrop() {
        val bitmap = wallpaperBitmap
        val wallpaper = currentAppearance.wallpaper
        val visible = bitmap != null && wallpaper != null
        val previous = background
        if (bitmap != null && wallpaper != null) {
            val current = background as? WallpaperBackdrop
            if (current?.image !== bitmap || current.base != palette.background || current.dimPercent != wallpaper.dimPercent) {
                background = WallpaperBackdrop(bitmap, palette.background, wallpaper.dimPercent)
            }
        } else {
            HomeBackdrop.applyTo(this, currentAppearance, palette)
        }
        if (!visible && previous !is WallpaperBackdrop) return
        headerPanel.background = if (visible) {
            pillBackground(palette.background, currentAppearance.effectiveCorners.outerDp)
        } else null
        val headerInset = if (visible) dp(8) else 0
        headerPanel.setPadding(headerInset, headerInset, headerInset, headerInset)
        (headerPanel.layoutParams as LayoutParams).apply {
            width = if (visible) LayoutParams.WRAP_CONTENT else LayoutParams.MATCH_PARENT
        }.also { headerPanel.layoutParams = it }
        for (label in listOf(sectionHeader, counter)) {
            // Keep the text on a theme surface even when dimming is set to zero.
            label.background = if (visible) pillBackground(palette.background) else null
            label.setPadding(if (visible) dp(8) else 0, 0, if (visible) dp(8) else 0, 0)
            val params = label.layoutParams as? LayoutParams ?: continue
            if (label !== sectionHeader) {
                params.width = if (visible) LayoutParams.WRAP_CONTENT else LayoutParams.MATCH_PARENT
                params.gravity = if (label === counter && visible) Gravity.END else Gravity.START
                label.layoutParams = params
            }
        }
    }

    private fun art(
        target: Target,
        compact: Boolean,
        innerRadiusDp: Int,
        thumbnailSpec: ThumbnailSpec?,
        thumbnailCache: ThumbnailCache?,
        syncSourceIdentity: String?,
    ): Pair<View, InputBadgeView?> {
        var badgeView: InputBadgeView? = null
        val frame = FrameLayout(context).apply {
            val container = if (compact) FrameLayout(context) else BannerFrame(context)
            val size = if (compact) LayoutParams.MATCH_PARENT else LayoutParams.WRAP_CONTENT
            addView(container, FrameLayout.LayoutParams(size, size, Gravity.CENTER))
            container.clipToOutline = true

            val fallbackView = FrameLayout(context).apply {
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            }
            if (target.kind == TargetKind.TV_INPUT && target.inputBadge != null) {
                container.background = artSurface(palette.art, radiusDp = innerRadiusDp)
                val style = if (compact) InputBadgeView.Style.LIST else InputBadgeView.Style.GRID
                badgeView = InputBadgeView(context, target.inputBadge, style, palette)
                fallbackView.addView(
                    badgeView,
                    FrameLayout.LayoutParams(
                        LayoutParams.MATCH_PARENT,
                        LayoutParams.MATCH_PARENT,
                        Gravity.CENTER,
                    ),
                )
            } else if (compact) {
                val useIconPlate = target.banner == null && target.icon != null
                container.background = artSurface(if (useIconPlate) palette.surface3 else palette.art, radiusDp = innerRadiusDp)
                if (useIconPlate) {
                    container.id = R.id.home_icon_plate
                    fallbackView.addView(ImageView(context).apply {
                        setImageDrawable(target.icon)
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                    }, FrameLayout.LayoutParams(dp(32), dp(32), Gravity.CENTER))
                } else {
                    fallbackView.addView(text(20f, bold = true).apply {
                        text = target.label.split(Regex("\\s+")).filter(String::isNotBlank)
                            .take(2).mapNotNull { it.firstOrNull()?.uppercase() }.joinToString("")
                        setTextColor(palette.text)
                        gravity = Gravity.CENTER
                        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                    }, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
                }
            } else {
                container.background = artSurface(palette.art, radiusDp = innerRadiusDp)
                when {
                    target.banner != null -> {
                        fallbackView.addView(ImageView(context).apply {
                            setImageDrawable(target.banner)
                            scaleType = ImageView.ScaleType.CENTER_CROP
                            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                        }, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
                    }
                    target.icon != null -> {
                        val plate = FrameLayout(context).apply {
                            id = R.id.home_icon_plate
                            background = artSurface(palette.surface3, radiusDp = minOf(14, maxOf(4, innerRadiusDp + 4)))
                            clipToOutline = true
                            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                            addView(ImageView(context).apply {
                                setImageDrawable(target.icon)
                                scaleType = ImageView.ScaleType.FIT_CENTER
                                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                            }, FrameLayout.LayoutParams(dp(40), dp(40), Gravity.CENTER))
                        }
                        fallbackView.addView(plate, FrameLayout.LayoutParams(dp(58), dp(58), Gravity.CENTER))
                    }
                    else -> {
                        fallbackView.addView(text(26f, bold = true).apply {
                            text = target.label.split(Regex("\\s+")).filter(String::isNotBlank)
                                .take(2).mapNotNull { it.firstOrNull()?.uppercase() }.joinToString("")
                            setTextColor(palette.text)
                            gravity = Gravity.CENTER
                            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                        }, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
                    }
                }
            }
            container.addView(fallbackView, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

            if (thumbnailSpec != null && thumbnailCache != null) {
                val cacheKey = ThumbnailCache.cacheKeyFor(thumbnailSpec.source, syncSourceIdentity)
                val customImg = ImageView(context).apply {
                    scaleType = if (thumbnailSpec.fit == ThumbnailFit.CONTAIN) {
                        val pad = dp(8)
                        setPadding(pad, pad, pad, pad)
                        ImageView.ScaleType.FIT_CENTER
                    } else {
                        ImageView.ScaleType.CENTER_CROP
                    }
                    visibility = GONE
                    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                val bgColor = thumbnailSpec.background?.let { runCatching { Color.parseColor(it) }.getOrNull() }
                fun applyBitmap(bmp: Bitmap) {
                    customImg.setImageBitmap(bmp)
                    customImg.visibility = VISIBLE
                    fallbackView.visibility = GONE
                    if (bgColor != null) {
                        container.background = artSurface(bgColor, radiusDp = innerRadiusDp)
                    }
                }
                container.addView(customImg, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
                val mem = thumbnailCache.getMemoryBitmap(cacheKey)
                if (mem != null && !mem.isRecycled) {
                    applyBitmap(mem)
                } else {
                    val expectedGen = thumbBindGen
                    thumbnailCache.loadAsync(cacheKey) { loaded ->
                        if (loaded != null && !loaded.isRecycled && thumbBindGen == expectedGen) {
                            applyBitmap(loaded)
                        }
                    }
                }
            }
        }
        return frame to badgeView
    }

    private fun addTile(
        index: Int,
        label: String,
        target: Target?,
        compact: Boolean,
        compactRail: Boolean = false,
        railHint: String? = null,
        showLabel: Boolean = true,
        thumbnailSpec: ThumbnailSpec? = null,
        thumbnailCache: ThumbnailCache? = null,
        syncSourceIdentity: String? = null,
    ): View {
        val control = target == null
        val hideGridLabel = !control && !compact && !showLabel
        val showSubtitle = !hideGridLabel && target != null && target.kind == TargetKind.TV_INPUT && target.hasCustomLabel
        val hasRailHint = control && !railHint.isNullOrEmpty()
        val innerRadiusDp = if (control) 5 else currentAppearance.effectiveCorners.innerDp
        val labelView = text(if (control) 16f else 18f, bold = true).apply {
            text = label
            maxLines = when {
                compact || showSubtitle || hasRailHint -> 1
                else -> 2
            }
            if (control && !hasRailHint) {
                minHeight = dp(if (compactRail) 38 else 45)
                setPadding(dp(8), dp(4), dp(8), dp(4))
            }
            ellipsize = TextUtils.TruncateAt.END
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val subtitleView = when {
            showSubtitle -> text(13f).apply {
                text = target.defaultLabel
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            hasRailHint -> text(12f).apply {
                id = R.id.home_profile_sync_hint
                text = railHint
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            else -> null
        }
        val labelBox: View = if (control && subtitleView == null) {
            labelView
        } else if (control) {
            LinearLayout(context).apply {
                orientation = VERTICAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(if (compactRail) 38 else 45)
                setPadding(dp(8), dp(4), dp(8), dp(4))
                addView(labelView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
                addView(
                    subtitleView,
                    LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                        topMargin = dp(2)
                    },
                )
            }
        } else if (compact) {
            LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8), dp(4), dp(8), dp(4))
                addView(labelView, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
                if (subtitleView != null) {
                    addView(
                        subtitleView,
                        LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                            marginStart = dp(8)
                        },
                    )
                }
            }
        } else {
            LinearLayout(context).apply {
                orientation = VERTICAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(52)
                setPadding(dp(8), dp(4), dp(8), dp(4))
                addView(labelView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
                if (subtitleView != null) {
                    addView(
                        subtitleView,
                        LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                            topMargin = dp(2)
                        },
                    )
                }
                if (hideGridLabel) visibility = GONE
            }
        }
        var badgeView: InputBadgeView? = null
        val card = LinearLayout(context).apply {
            orientation = if (compact) HORIZONTAL else VERTICAL
            setPadding(dp(5), dp(5), dp(5), dp(5))
            isFocusable = true
            isFocusableInTouchMode = true
            isClickable = true
            contentDescription = if (hasRailHint) "$label, $railHint" else label
            if (target != null) {
                val (artView, createdBadge) = art(
                    target = target,
                    compact = compact,
                    innerRadiusDp = innerRadiusDp,
                    thumbnailSpec = thumbnailSpec,
                    thumbnailCache = thumbnailCache,
                    syncSourceIdentity = syncSourceIdentity,
                )
                badgeView = createdBadge
                val artParams = if (compact) LayoutParams(dp(52), LayoutParams.MATCH_PARENT)
                    else LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)
                addView(artView, artParams)
            }
            addView(
                labelBox,
                if (compact) LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)
                else LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
            )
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
        tiles[index] = Tile(
            view = card,
            labelBox = labelBox,
            label = labelView,
            subtitle = subtitleView,
            badgeView = badgeView,
            fill = palette.surface,
            isAppTile = !control,
            labelHidden = hideGridLabel,
            displayLabel = label,
        )
        return card
    }

    private fun addSetupAction(index: Int, viewId: Int, label: String): View {
        val labelView = text(16f, bold = true).apply {
            text = label
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(10), dp(4), dp(10), dp(4))
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val button = LinearLayout(context).apply {
            id = viewId
            orientation = HORIZONTAL
            setPadding(dp(4), dp(4), dp(4), dp(4))
            isFocusable = true
            isFocusableInTouchMode = true
            isClickable = true
            contentDescription = label
            addView(labelView, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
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
        tiles[index] = Tile(button, labelView, labelView, null, null, palette.art)
        return button
    }

    private fun renderSetupCard(content: HomeSetupCardContent?, deferrable: Boolean) {
        setupCard.removeAllViews()
        currentSetupContent = content
        currentSetupDeferrable = deferrable
        setupDeferred = false
        if (content == null) {
            setupCard.visibility = GONE
            return
        }
        setupCard.background = cardSurface(palette.surface)
        setupCard.setPadding(dp(12), dp(8), dp(12), dp(8))
        setupCard.addView(text(18f, bold = true).apply {
            text = content.title
            setTextColor(palette.text)
            if (content.politeAnnouncement) {
                accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
            }
        })
        for (line in content.lines) {
            setupCard.addView(
                text(15f).apply {
                    text = line
                    setTextColor(cardSecondaryText)
                },
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(2) },
            )
        }
        val actions = LinearLayout(context).apply {
            orientation = HORIZONTAL
            addView(
                addSetupAction(HomeNavigation.SETUP_PRIMARY, R.id.home_setup_primary, content.primaryLabel),
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(8) },
            )
            addView(
                addSetupAction(HomeNavigation.SETUP_SKIP, R.id.home_setup_skip, content.skipLabel),
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT),
            )
        }
        setupCard.addView(actions, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        val preDeferred = deferrable && currentPanelCount >= 2
        val targetVisibility = if (preDeferred) GONE else VISIBLE
        if (setupCard.visibility != targetVisibility) {
            setupCard.visibility = targetVisibility
        }
        if (preDeferred) {
            setupDeferred = true
            post { onSetupDeferred?.invoke() }
        }
    }

    private fun updateHintForFocus() {
        val focusedTile = tiles[focus]
        when {
            (!currentIsTransientMessage || currentPreview) &&
                focusedTile != null && focusedTile.labelHidden && focusedTile.displayLabel.isNotEmpty() -> {
                val readout = context.getString(R.string.home_focused_tile_readout, focusedTile.displayLabel)
                hint.text = if (currentPreview) "$readout · $currentBaseMessage" else readout
                hint.visibility = VISIBLE
            }
            currentPreview || currentIsTransientMessage -> {
                hint.text = if (currentPreview && currentHeader.showSubtitle && currentHeader.subtitle != null) {
                    "${currentHeader.subtitle} · $currentBaseMessage"
                } else {
                    currentBaseMessage
                }
                hint.visibility = VISIBLE
            }
            currentHeader.showSubtitle -> {
                hint.text = currentHeader.subtitle ?: currentBaseMessage
                hint.visibility = VISIBLE
            }
            else -> {
                hint.text = ""
                hint.visibility = GONE
            }
        }
        headerPanel.visibility = if (title.visibility == VISIBLE || hint.visibility == VISIBLE) VISIBLE else GONE
    }

    private fun decorate() {
        val tileRadius = currentAppearance.effectiveCorners
        val tileShadow = currentAppearance.effectiveShadow
        val isDark = currentAppearance.colorMode == HomeColorMode.DARK
        tiles.forEach { (index, tile) ->
            val selected = index == focus
            val outerDp = if (tile.isAppTile) tileRadius.outerDp else 8
            val innerDp = if (tile.isAppTile) tileRadius.innerDp else 4
            val tileSurface = cardSurface(tile.fill, selected, outerDp)
            tile.view.background = if (selected && (!solidCards || background is WallpaperBackdrop)) {
                val edge = dp(2)
                val backing = if (solidCards) pillBackground(palette.background, outerDp) else {
                    // Pair the focus ring with a contrasting edge while leaving its center clear.
                    pillBackground(Color.TRANSPARENT, outerDp).apply { setStroke(edge, palette.background) }
                }
                LayerDrawable(arrayOf(backing, tileSurface)).apply {
                    setLayerInset(1, edge, edge, edge, edge)
                }
            } else {
                tileSurface
            }
            if (tile.isAppTile) {
                val elevDp = if (selected) tileShadow.focusDp else tileShadow.restDp
                // Platform elevation draws a shadow behind the whole outline, including the fill.
                tile.view.elevation = if (solidCards) dp(elevDp).toFloat() else 0f
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    val shadowTint = when {
                        selected && isDark -> palette.ring
                        isDark -> Color.BLACK
                        else -> palette.border
                    }
                    tile.view.outlineSpotShadowColor = shadowTint
                    tile.view.outlineAmbientShadowColor = shadowTint
                }
            }
            tile.label.setTextColor(if (selected) palette.accentText else palette.text)
            if (tile.labelBox === tile.label) {
                when {
                    selected -> tile.label.setBackgroundColor(palette.focusFill)
                    solidCards -> tile.label.setBackgroundColor(tile.fill)
                    else -> tile.label.background = null
                }
            } else {
                tile.labelBox.background = if (selected) pillBackground(palette.focusFill, radiusDp = innerDp) else null
            }
            tile.subtitle?.apply {
                if (selected) {
                    textSize = 12f
                    HomeTypography.applyTo(this, currentAppearance.effectiveFont, bold = true)
                    setTextColor(palette.text)
                    background = pillBackground(palette.surface, radiusDp = 4)
                    setPadding(dp(6), dp(1), dp(6), dp(1))
                } else {
                    textSize = 13f
                    HomeTypography.applyTo(this, currentAppearance.effectiveFont, bold = false)
                    setTextColor(cardSecondaryText)
                    background = null
                    setPadding(0, 0, 0, 0)
                }
            }
            tile.badgeView?.updateStyle(selected, palette)
        }
        updateHintForFocus()
    }

    fun clearPanels() {
        panelContent.clear()
        panelBodies.values.forEach { it.removeAllViews() }
    }

    fun updatePanel(panel: HookPanel, content: PanelContent?) {
        panelContent[panel.id] = content
        panelBodies[panel.id]?.let { renderItems(it, content) }
    }

    private fun panelLabel(value: String, size: Float = 16f, bold: Boolean = false, color: Int = palette.text) = text(size, bold).apply {
        text = value
        setTextColor(color)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    private fun renderItems(body: LinearLayout, content: PanelContent?) {
        body.removeAllViews()
        val inRail = body is RailItems
        val itemSize = if (inRail) 14f else 16f
        val subSize = if (inRail) 13f else 16f
        if (content == null) {
            body.addView(panelLabel("Unavailable", size = itemSize, color = cardSecondaryText))
            return
        }
        if (content.stale) {
            val time = android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(content.saved))
            body.addView(panelLabel("Cached · $time", size = subSize, color = cardSecondaryText))
        }
        if (content.items.isEmpty()) body.addView(panelLabel("No items", size = itemSize, color = cardSecondaryText))
        for (item in content.items) {
            when (item) {
                is PanelItem.Agenda -> if (inRail) {
                    body.addView(LinearLayout(context).apply {
                        orientation = VERTICAL
                        addView(panelLabel(item.title, size = itemSize, bold = true))
                        addView(panelLabel("${item.time} · ${item.status}", size = subSize, color = cardSecondaryText))
                    })
                } else body.addView(LinearLayout(context).apply {
                    addView(panelLabel(item.time, bold = true))
                    addView(panelLabel(item.title), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginStart = dp(8)
                        marginEnd = dp(8)
                    })
                    addView(panelLabel(item.status, color = cardSecondaryText))
                })
                is PanelItem.Chip -> {
                    val mark = when (item.tone) {
                        "attention" -> "  !"
                        "good" -> "  ✓"
                        else -> ""
                    }
                    val chipStroke = when (item.tone) {
                        "attention" -> palette.warning
                        "good" -> palette.success
                        else -> palette.border
                    }
                    body.addView(panelLabel("${item.label}   ${item.value}$mark", size = itemSize).apply {
                        background = surface(palette.art, stroke = chipStroke)
                        setPadding(dp(8), 0, dp(8), 0)
                    }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(2) })
                }
            }
        }
        if (body is RailItems) body.finishRows()
    }

    private fun showPanels(panels: List<HookPanel>, preview: Boolean, inRail: Boolean) {
        val parent = if (inRail) controlRail else panelRow
        panelBodies.clear()
        for (panel in panels) {
            val body = if (inRail) RailItems() else LinearLayout(context).apply { orientation = VERTICAL }
            panelBodies[panel.id] = body
            if (preview) body.addView(panelLabel("Preview · ${panel.template.value}", size = if (inRail) 14f else 16f))
            else renderItems(body, panelContent[panel.id])
            val params = if (inRail) LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(6) }
                else LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(5) }
            parent.addView(LinearLayout(context).apply {
                descendantFocusability = FOCUS_BLOCK_DESCENDANTS
                isFocusable = false
                orientation = VERTICAL
                background = cardSurface(palette.surface)
                setPadding(dp(10), dp(4), dp(10), dp(4))
                addView(panelLabel(panel.title, if (inRail) 16f else 18f, bold = true))
                if (inRail) addView(body, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)) else addView(body)
            }, params)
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
        setupContent: HomeSetupCardContent? = null,
        setupDeferrable: Boolean = true,
        installedCount: Int = apps.size,
        hiddenInstalledCount: Int = 0,
        profileSyncHint: String? = null,
        header: HomeHeader = HomeHeader.DEFAULT,
        isTransientMessage: Boolean = false,
        pageTitle: String? = null,
        pageApps: List<Target>? = null,
        pageStartIndex: Int = page * HomeNavigation.PAGE_SIZE,
        totalPagesOverride: Int? = null,
        showLabelFor: (Target) -> Boolean = { appearance.tiles.showLabels },
        thumbnailFor: (Target) -> ThumbnailSpec? = { null },
        thumbnailCache: ThumbnailCache? = null,
        syncSourceIdentity: String? = null,
    ) {
        rebuilding = true
        thumbBindGen++
        focus = selected
        moving = isMoving
        currentAppearance = appearance
        currentHeader = header
        currentPreview = preview
        currentBaseMessage = message
        currentIsTransientMessage = isTransientMessage
        currentLayout = appearance.layout
        palette = HomePalette.of(appearance)
        // Bring secondary ink closer to primary as more of the backdrop reaches the text.
        val percent = appearance.cardOpacityPercent
        fun strongerInk(component: (Int) -> Int): Int =
            (component(palette.secondaryText) * percent + component(palette.text) * (100 - percent) + 50) / 100
        cardSecondaryText = Color.rgb(strongerInk(Color::red), strongerInk(Color::green), strongerInk(Color::blue))
        val screen = resources.displayMetrics
        val insetX = (screen.widthPixels * .05).toInt()
        val insetY = (screen.heightPixels * .05).toInt()
        setPadding(insetX, insetY, insetX, insetY)
        updateBackdrop()

        HomeTypography.applyTo(title, appearance.effectiveFont, bold = true)
        HomeTypography.applyTo(hint, appearance.effectiveFont, bold = false)
        HomeTypography.applyTo(sectionHeader, appearance.effectiveFont, bold = true)
        HomeTypography.applyTo(counter, appearance.effectiveFont, bold = false, tabularNumerals = true)

        title.text = header.title ?: context.getString(R.string.app_name)
        title.visibility = if (header.showTitle) VISIBLE else GONE
        val totalPages = totalPagesOverride ?: ((apps.size + HomeNavigation.PAGE_SIZE - 1) / HomeNavigation.PAGE_SIZE)
        counter.text = when {
            apps.isEmpty() -> ""
            hiddenInstalledCount > 0 -> context.getString(
                R.string.home_pages_with_hidden,
                page + 1,
                totalPages,
                hiddenInstalledCount,
            )
            else -> context.getString(R.string.home_pages, page + 1, totalPages)
        }
        title.setTextColor(palette.text)
        hint.setTextColor(palette.secondaryText)
        sectionHeader.setTextColor(palette.secondaryText)
        counter.setTextColor(palette.secondaryText)
        panelRow.removeAllViews()
        val inRail = appearance.panelPlacement == PanelPlacement.RAIL && panels.isNotEmpty()
        currentPanelCount = panels.size
        body.removeAllViews()
        val left = appearance.railPosition == RailPosition.LEFT
        val railParams = LayoutParams(0, LayoutParams.MATCH_PARENT, if (inRail) 1.6f else 1f).apply {
            if (left) rightMargin = dp(22) else leftMargin = dp(22)
        }
        if (left) body.addView(controlRail, railParams)
        body.addView(appArea, LayoutParams(0, LayoutParams.MATCH_PARENT, 3f))
        if (!left) body.addView(controlRail, railParams)
        tiles.clear()
        val visibleSetup = if (preview || isMoving) null else setupContent
        renderSetupCard(visibleSetup, setupDeferrable)
        controlRail.removeAllViews()
        appArea.removeAllViews()
        val railGap = dp(if (inRail) 6 else 8)
        controlRail.addView(
            addTile(HomeNavigation.SETTINGS, context.getString(R.string.device_settings), null, false, compactRail = inRail),
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = railGap },
        )
        controlRail.addView(
            addTile(HomeNavigation.ALL_APPS, context.getString(R.string.all_apps), null, false, compactRail = inRail),
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = railGap },
        )
        controlRail.addView(
            addTile(
                HomeNavigation.PROFILE,
                context.getString(R.string.layout_profile),
                null,
                false,
                compactRail = inRail,
                railHint = if (preview) null else profileSyncHint,
            ),
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
        )
        showPanels(panels, preview, inRail)
        if (HomeEmptyState.of(installedCount, apps.size) == HomeEmptyState.ALL_APPS_HIDDEN) {
            appArea.gravity = Gravity.CENTER
            val card = LinearLayout(context).apply {
                id = R.id.home_all_hidden_card
                orientation = VERTICAL
                isFocusable = false
                descendantFocusability = FOCUS_BLOCK_DESCENDANTS
                background = cardSurface(palette.surface)
                setPadding(dp(24), dp(20), dp(24), dp(20))
                addView(text(18f, bold = true).apply {
                    text = context.getString(R.string.home_all_hidden_title)
                    setTextColor(palette.text)
                })
                addView(
                    text(15f).apply {
                        text = if (installedCount == 1) {
                            context.getString(R.string.home_all_hidden_body_one)
                        } else {
                            context.getString(R.string.home_all_hidden_body_many, installedCount)
                        }
                        setTextColor(cardSecondaryText)
                    },
                    LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) },
                )
            }
            val cardWidth = minOf((screen.widthPixels * 0.50).toInt(), dp(460))
            appArea.addView(card, LayoutParams(cardWidth, LayoutParams.WRAP_CONTENT))
        } else {
            appArea.gravity = Gravity.TOP
            if (!pageTitle.isNullOrEmpty()) {
                sectionHeader.text = pageTitle
                sectionHeader.visibility = VISIBLE
                appArea.addView(
                    sectionHeader,
                    LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = dp(6)
                    },
                )
            } else {
                sectionHeader.visibility = GONE
            }
            val columns = appearance.layout.columns
            val compact = appearance.layout == HomeLayout.LIST
            val visibleSlice = pageApps ?: apps.drop(pageStartIndex).take(HomeNavigation.PAGE_SIZE)
            for (offset in 0 until HomeNavigation.PAGE_SIZE step columns) {
                val row = LinearLayout(context).apply {
                    clipChildren = false
                    clipToPadding = false
                }
                for (col in 0 until columns) {
                    val localIdx = offset + col
                    val globalIdx = pageStartIndex + localIdx
                    val app = visibleSlice.getOrNull(localIdx)
                    val view = if (app == null) {
                        View(context)
                    } else {
                        addTile(
                            index = globalIdx,
                            label = app.label,
                            target = app,
                            compact = compact,
                            showLabel = showLabelFor(app),
                            thumbnailSpec = thumbnailFor(app),
                            thumbnailCache = thumbnailCache,
                            syncSourceIdentity = syncSourceIdentity,
                        )
                    }
                    row.addView(view, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
                        if (col < columns - 1) marginEnd = dp(12)
                    })
                }
                appArea.addView(row, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply {
                    if (offset + columns < HomeNavigation.PAGE_SIZE) bottomMargin = dp(if (compact) 5 else 12)
                })
            }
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

    fun announceAmbientWake(message: CharSequence) {
        ambientWakeAnnouncer.text = ""
        ambientWakeAnnouncer.text = message
    }

    fun clearAmbientWakeAnnouncement() {
        ambientWakeAnnouncer.text = ""
    }
}
