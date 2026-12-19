package com.georgebuilds.tvhome.pilot

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.georgebuilds.tvhome.core.AllAppsColumn
import com.georgebuilds.tvhome.core.AllAppsFocus
import com.georgebuilds.tvhome.core.AllAppsNavigation
import com.georgebuilds.tvhome.core.AppKind
import com.georgebuilds.tvhome.core.FocusAnchor
import com.georgebuilds.tvhome.core.HomeDirection
import com.georgebuilds.tvhome.core.HomeProfile
import com.georgebuilds.tvhome.core.ProfileVersion
import com.georgebuilds.tvhome.core.ResolvedKeys
import com.georgebuilds.tvhome.core.SessionUndo
import java.util.concurrent.Executors
import java.util.concurrent.Future

class AllAppsScreen : Activity() {
    private data class RowBinding(
        val app: Target,
        val rowView: LinearLayout,
        val appCard: LinearLayout,
        val appInner: LinearLayout,
        val artView: View,
        val badgeView: InputBadgeView?,
        val appLabel: TextView,
        val subtitleView: TextView?,
        val standardBadge: TextView,
        val newBadge: TextView,
        val toggleCard: LinearLayout,
        val pillView: TextView,
        val infoCard: LinearLayout,
        val infoButton: TextView,
    )

    private data class RefreshPayload(
        val state: LayoutStore.State,
        val catalog: CatalogSnapshot,
    )

    private val store by lazy { LayoutStore(this) }
    private val io = Executors.newSingleThreadExecutor()
    private var pending: Future<*>? = null
    private var generation = 0
    private var resumed = false
    private var busy = false
    private var rebuilding = false

    private lateinit var root: LinearLayout
    private lateinit var titleView: TextView
    private lateinit var summaryView: TextView
    private lateinit var statusView: TextView
    private lateinit var scrollView: ScrollView
    private lateinit var listContainer: LinearLayout
    private lateinit var counterView: TextView

    private var currentProfile = HomeProfile()
    private var currentUndo: HomeProfile? = null
    private var activeVersion = ProfileVersion.V3
    private var sessionStart: HomeProfile? = null
    private var sessionStartSlot: LayoutStore.StoredSlot? = null
    private var sessionUndo: HomeProfile? = null
    private var sessionUndoEntry: LayoutStore.UndoEntry? = null
    private var apps = emptyList<Target>()
    /** How the profile's keys, including `pkg:` targets, map onto [apps]. Only the catalog matters. */
    private var appKeys = ResolvedKeys.NONE
    private var inputCount = 0
    private var appCount = 0
    private val rows = mutableListOf<RowBinding>()
    internal var tvInputDataSource: TvInputDataSource = defaultTvInputDataSource(this)
        set(value) {
            field = value
            if (resumed && !isFinishing && !isDestroyed) bindTvInputObserver()
        }
    private var unregisterTvInputs: (() -> Unit)? = null
    private var focusAnchor = FocusAnchor(null, 0)
    private var focus: AllAppsFocus? = null
    private var preferredColumn = AllAppsColumn.APP
    private var pressCode: Int? = null
    private var pressKey: String? = null
    private var pressColumn: AllAppsColumn? = null
    private var hasAnnouncement = false

    internal val currentFocus: AllAppsFocus? get() = focus
    internal val displayedComponentIds: List<String> get() = apps.map { it.key }
    internal val isBusy: Boolean get() = busy
    internal var completedRefreshCount = 0
        private set

    private val packageChanges = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!busy) refresh()
        }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density + .5f).toInt()

    private fun cardDrawable(fill: Int, strokeWidth: Int, strokeColor: Int, radius: Int = 8) = GradientDrawable().apply {
        cornerRadius = dp(radius).toFloat()
        setColor(fill)
        if (strokeWidth > 0) setStroke(dp(strokeWidth), strokeColor)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        focusAnchor = FocusAnchor(
            savedInstanceState?.getString(STATE_FOCUSED_KEY),
            savedInstanceState?.getInt(STATE_FOCUSED_INDEX, 0) ?: 0,
        )
        preferredColumn = savedInstanceState?.getString(STATE_FOCUSED_COLUMN)
            ?.let { name -> AllAppsColumn.entries.firstOrNull { it.name == name } }
            ?: AllAppsColumn.APP

        val screen = resources.displayMetrics
        val insetX = (screen.widthPixels * .05).toInt()
        val insetY = (screen.heightPixels * .05).toInt()

        titleView = TextView(this).apply {
            textSize = 30f
            setTypeface(null, Typeface.BOLD)
            text = getString(R.string.all_apps)
        }
        summaryView = TextView(this).apply {
            id = R.id.all_apps_summary
            textSize = 15f
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(titleView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(summaryView, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { marginStart = dp(12) })
        }
        statusView = TextView(this).apply {
            id = R.id.all_apps_status
            textSize = 15f
            text = getString(R.string.home_loading)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        listContainer = LinearLayout(this).apply {
            id = R.id.all_apps_list
            orientation = LinearLayout.VERTICAL
        }
        scrollView = ScrollView(this).apply {
            isFillViewport = true
            isFocusable = false
            isFocusableInTouchMode = false
            addView(listContainer, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ))
        }
        counterView = TextView(this).apply {
            id = R.id.all_apps_counter
            textSize = 15f
            gravity = Gravity.END
        }
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(insetX, insetY, insetX, insetY)
            addView(headerRow, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ))
            addView(statusView, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(4)
                bottomMargin = dp(12)
            })
            addView(scrollView, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f,
            ))
            addView(counterView, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(6) })
        }
        setContentView(root)
        applyPaletteChrome()
    }

    private fun bindTvInputObserver() {
        unregisterTvInputs?.invoke()
        unregisterTvInputs = tvInputDataSource.observe(this) {
            if (resumed && !busy && !isFinishing && !isDestroyed) refresh()
        }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        hasAnnouncement = false
        registerReceiver(packageChanges, IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        })
        bindTvInputObserver()
        if (!busy) refresh()
    }

    override fun onPause() {
        resumed = false
        clearPress()
        unregisterTvInputs?.invoke()
        unregisterTvInputs = null
        unregisterReceiver(packageChanges)
        ++generation
        pending?.cancel(true)
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) clearPress()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val current = focus
        val key = current?.let { apps.getOrNull(it.index)?.key } ?: focusAnchor.key
        val index = current?.index ?: focusAnchor.position
        val column = current?.column ?: preferredColumn
        outState.putString(STATE_FOCUSED_KEY, key)
        outState.putInt(STATE_FOCUSED_INDEX, index)
        outState.putString(STATE_FOCUSED_COLUMN, column.name)
    }

    override fun onDestroy() {
        unregisterTvInputs?.invoke()
        unregisterTvInputs = null
        pending?.cancel(true)
        io.shutdown()
        super.onDestroy()
    }

    private fun syncSession(state: LayoutStore.State) {
        if (sessionStart == null || state.active != currentProfile || state.undo != currentUndo) {
            sessionStart = state.active
            sessionStartSlot = state.activeSlot
            sessionUndo = state.undo
            sessionUndoEntry = state.undoEntry
        }
        currentProfile = state.active
        currentUndo = state.undo
        activeVersion = ProfileVersion.lowest(state.activeSlot.document)
    }

    internal fun refresh() {
        pending?.cancel(true)
        val request = ++generation
        pending = io.submit {
            val result = runCatching {
                val state = store.state()
                RefreshPayload(state, readCatalog(state.active, artwork = true, inputSource = tvInputDataSource))
            }
            runOnUiThread {
                if (request != generation || !resumed || busy || isFinishing || isDestroyed) return@runOnUiThread
                result.onSuccess { payload ->
                    syncSession(payload.state)
                    inputCount = payload.catalog.inputs.size
                    appCount = payload.catalog.apps.size
                    apps = payload.catalog.allAppsOrder
                    appKeys = payload.state.active.resolvedKeys(apps)
                    renderAll()
                    if (!hasAnnouncement) {
                        statusView.setText(if (apps.isEmpty()) R.string.home_empty else R.string.all_apps_hint)
                    }
                }.onFailure {
                    statusView.setText(R.string.home_refresh_error)
                }
                completedRefreshCount++
            }
        }
    }

    private fun applyPaletteChrome() {
        val palette = HomePalette.of(currentProfile.appearance)
        root.setBackgroundColor(palette.background)
        titleView.setTextColor(palette.text)
        summaryView.setTextColor(palette.secondaryText)
        statusView.setTextColor(palette.secondaryText)
        counterView.setTextColor(palette.secondaryText)
    }

    private fun rowHasAppInfo(index: Int): Boolean =
        apps.getOrNull(index)?.appInfoPackageName != null

    private fun updateSummary() {
        val onHomeCount = apps.count { currentProfile.isOnHome(it, appKeys) }
        val hiddenCount = apps.size - onHomeCount
        summaryView.text = when {
            apps.isEmpty() -> "0 apps"
            inputCount == 0 && hiddenCount == 0 -> getString(R.string.all_apps_summary_all_on_home, appCount)
            inputCount == 0 -> getString(R.string.all_apps_summary, appCount, hiddenCount)
            appCount == 0 && hiddenCount == 0 -> getString(R.string.all_apps_summary_inputs_only_all_on_home, inputCount)
            appCount == 0 -> getString(R.string.all_apps_summary_inputs_only, inputCount, hiddenCount)
            hiddenCount == 0 -> getString(R.string.all_apps_summary_with_inputs_all_on_home, appCount, inputCount)
            else -> getString(R.string.all_apps_summary_with_inputs, appCount, inputCount, hiddenCount)
        }
    }

    private fun updateCounter() {
        val current = focus
        counterView.text = if (current == null || apps.isEmpty()) {
            ""
        } else {
            getString(R.string.all_apps_counter, current.index + 1, apps.size)
        }
    }

    private fun buildArtView(app: Target, palette: HomePalette): Pair<View, InputBadgeView?> {
        val isTvInput = app.kind == TargetKind.TV_INPUT && app.inputBadge != null
        val useIconPlate = !isTvInput && app.banner == null && app.icon != null
        val frame = FrameLayout(this).apply {
            background = cardDrawable(
                fill = if (useIconPlate) palette.surface3 else palette.art,
                strokeWidth = 1,
                strokeColor = palette.border,
                radius = 4,
            )
            clipToOutline = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        if (isTvInput) {
            val badgeView = InputBadgeView(this, checkNotNull(app.inputBadge), InputBadgeView.Style.ALL_APPS, palette)
            frame.addView(
                badgeView,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    Gravity.CENTER,
                ),
            )
            return frame to badgeView
        }
        when {
            app.banner != null -> {
                frame.addView(ImageView(this).apply {
                    setImageDrawable(app.banner)
                    scaleType = ImageView.ScaleType.CENTER_CROP
                }, FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                ))
            }
            app.icon != null -> {
                frame.addView(ImageView(this).apply {
                    setImageDrawable(app.icon)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                }, FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER))
            }
            else -> {
                frame.addView(TextView(this).apply {
                    textSize = 15f
                    setTypeface(null, Typeface.BOLD)
                    text = app.label.split(Regex("\\s+")).filter(String::isNotBlank)
                        .take(2).mapNotNull { it.firstOrNull()?.uppercase() }.joinToString("")
                    setTextColor(palette.text)
                    gravity = Gravity.CENTER
                }, FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                ))
            }
        }
        return frame to null
    }

    private fun addSectionHeader(labelRes: Int, palette: HomePalette, topSpacing: Int) {
        listContainer.addView(
            TextView(this).apply {
                text = getString(labelRes)
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                setTextColor(palette.secondaryText)
                isFocusable = false
            },
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(topSpacing)
                bottomMargin = dp(4)
            },
        )
    }

    private fun renderAll() {
        rebuilding = true
        applyPaletteChrome()
        updateSummary()
        listContainer.removeAllViews()
        rows.clear()

        val palette = HomePalette.of(currentProfile.appearance)
        if (apps.isEmpty()) {
            focus = null
            listContainer.gravity = Gravity.CENTER
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                isFocusable = false
                background = cardDrawable(palette.surface, strokeWidth = 1, strokeColor = palette.border)
                setPadding(dp(24), dp(20), dp(24), dp(20))
                addView(TextView(this@AllAppsScreen).apply {
                    textSize = 18f
                    setTypeface(null, Typeface.BOLD)
                    text = getString(R.string.all_apps_empty_title)
                    setTextColor(palette.text)
                })
                addView(TextView(this@AllAppsScreen).apply {
                    textSize = 15f
                    text = getString(R.string.all_apps_empty_body)
                    setTextColor(palette.secondaryText)
                }, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(6) })
            }
            val cardWidth = minOf((resources.displayMetrics.widthPixels * 0.50).toInt(), dp(460))
            listContainer.addView(card, LinearLayout.LayoutParams(cardWidth, LinearLayout.LayoutParams.WRAP_CONTENT))
            updateCounter()
            rebuilding = false
            return
        }

        listContainer.gravity = Gravity.TOP
        val restored = AllAppsNavigation.restore(focusAnchor, preferredColumn, apps.map { it.key }, ::rowHasAppInfo)
        focus = restored
        if (restored != null) {
            focusAnchor = FocusAnchor(apps[restored.index].key, restored.index)
            preferredColumn = restored.column
        }

        val toggleMinWidth = dp(164)
        val infoMinWidth = dp(128)
        val appInfoLabel = getString(R.string.all_apps_app_info)
        val standardBadgeLabel = getString(R.string.all_apps_standard_badge)
        val newBadgeLabel = getString(R.string.all_apps_new_badge)
        apps.forEachIndexed { index, app ->
            if (inputCount > 0 && index == 0) {
                addSectionHeader(R.string.all_apps_section_inputs, palette, topSpacing = 0)
            } else if (inputCount > 0 && appCount > 0 && index == inputCount) {
                addSectionHeader(R.string.all_apps_section_apps, palette, topSpacing = 8)
            }
            val (artView, badgeView) = buildArtView(app, palette)
            val appLabel = TextView(this).apply {
                text = app.label
                textSize = 17f
                setTypeface(null, Typeface.BOLD)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER_VERTICAL
            }
            val isStandardApp = app.kind == TargetKind.APP && app.appKind == AppKind.STANDARD
            val standardBadge = TextView(this).apply {
                text = standardBadgeLabel
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                maxLines = 1
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(2), dp(8), dp(2))
                visibility = if (isStandardApp) View.VISIBLE else View.GONE
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            val newBadge = TextView(this).apply {
                text = newBadgeLabel
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                maxLines = 1
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(2), dp(8), dp(2))
                visibility = View.GONE
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            val subtitleView = if (app.hasCustomLabel) {
                TextView(this).apply {
                    text = app.defaultLabel
                    textSize = 13f
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    gravity = Gravity.CENTER_VERTICAL
                }
            } else null
            val appInner = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8), dp(5), dp(8), dp(5))
                addView(artView, LinearLayout.LayoutParams(dp(48), dp(34)).apply { marginEnd = dp(10) })
                addView(appLabel, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                if (subtitleView != null) {
                    addView(
                        subtitleView,
                        LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                        ).apply { marginStart = dp(10) },
                    )
                }
                addView(standardBadge, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { marginStart = dp(8) })
                addView(newBadge, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { marginStart = dp(8) })
            }
            val appCard = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(dp(4), dp(4), dp(4), dp(4))
                isFocusable = true
                isFocusableInTouchMode = true
                isClickable = true
                contentDescription = app.label
                addView(appInner, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ))
                setOnFocusChangeListener { _, hasFocus ->
                    if (hasFocus && !rebuilding) {
                        setFocusState(AllAppsFocus(index, AllAppsColumn.APP))
                    }
                }
                setOnClickListener {
                    setFocusState(AllAppsFocus(index, AllAppsColumn.APP))
                    requestFocus()
                    launchApp(app)
                }
            }

            val pillView = TextView(this).apply {
                textSize = 15f
                setTypeface(null, Typeface.BOLD)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER
                minHeight = dp(38)
                setPadding(dp(12), dp(6), dp(12), dp(6))
            }
            val toggleCard = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                setPadding(dp(4), dp(4), dp(4), dp(4))
                isFocusable = true
                isFocusableInTouchMode = true
                isClickable = true
                minimumWidth = toggleMinWidth
                addView(pillView, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.MATCH_PARENT,
                ))
                setOnFocusChangeListener { _, hasFocus ->
                    if (hasFocus && !rebuilding) {
                        setFocusState(AllAppsFocus(index, AllAppsColumn.VISIBILITY))
                    }
                }
                setOnClickListener {
                    setFocusState(AllAppsFocus(index, AllAppsColumn.VISIBILITY))
                    requestFocus()
                    toggleVisibility(app)
                }
            }

            val infoButton = TextView(this).apply {
                text = appInfoLabel
                textSize = 15f
                setTypeface(null, Typeface.BOLD)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER
                minHeight = dp(38)
                setPadding(dp(12), dp(6), dp(12), dp(6))
            }
            val hasAppInfo = app.appInfoPackageName != null
            val infoCard = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                setPadding(dp(4), dp(4), dp(4), dp(4))
                minimumWidth = infoMinWidth
                visibility = if (hasAppInfo) View.VISIBLE else View.INVISIBLE
                isFocusable = hasAppInfo
                isFocusableInTouchMode = hasAppInfo
                isClickable = hasAppInfo
                contentDescription = "${app.label}: $appInfoLabel"
                addView(infoButton, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.MATCH_PARENT,
                ))
                if (hasAppInfo) {
                    setOnFocusChangeListener { _, hasFocus ->
                        if (hasFocus && !rebuilding) {
                            setFocusState(AllAppsFocus(index, AllAppsColumn.APP_INFO))
                        }
                    }
                    setOnClickListener {
                        setFocusState(AllAppsFocus(index, AllAppsColumn.APP_INFO))
                        requestFocus()
                        openAppInfo(app, preserveColumn = AllAppsColumn.APP_INFO)
                    }
                }
            }

            val rowView = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(appCard, LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f,
                ).apply { marginEnd = dp(10) })
                addView(toggleCard, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.MATCH_PARENT,
                ).apply { marginEnd = dp(10) })
                addView(infoCard, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.MATCH_PARENT,
                ))
            }

            rows += RowBinding(
                app = app,
                rowView = rowView,
                appCard = appCard,
                appInner = appInner,
                artView = artView,
                badgeView = badgeView,
                appLabel = appLabel,
                subtitleView = subtitleView,
                standardBadge = standardBadge,
                newBadge = newBadge,
                toggleCard = toggleCard,
                pillView = pillView,
                infoCard = infoCard,
                infoButton = infoButton,
            )
            listContainer.addView(rowView, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(6) })
        }

        decorateRows()
        updateCounter()
        focus?.let { current ->
            focusView(current)?.requestFocus()
            ensureRowVisible(current.index)
        }
        rebuilding = false
    }

    private fun focusView(target: AllAppsFocus): View? {
        val row = rows.getOrNull(target.index) ?: return null
        return when (target.column) {
            AllAppsColumn.APP -> row.appCard
            AllAppsColumn.VISIBILITY -> row.toggleCard
            AllAppsColumn.APP_INFO -> row.infoCard
        }
    }

    private fun setFocusState(target: AllAppsFocus) {
        focus = target
        preferredColumn = target.column
        apps.getOrNull(target.index)?.let { app ->
            focusAnchor = FocusAnchor(app.key, target.index)
        }
        decorateRows()
        updateCounter()
        ensureRowVisible(target.index)
    }

    private fun ensureRowVisible(index: Int) {
        val row = rows.getOrNull(index)?.rowView ?: return
        scrollView.post {
            val viewHeight = scrollView.height
            if (viewHeight <= 0) return@post
            val margin = dp(24)
            val top = row.top
            val bottom = row.bottom
            val currentY = scrollView.scrollY
            when {
                top - margin < currentY -> scrollView.smoothScrollTo(0, (top - margin).coerceAtLeast(0))
                bottom + margin > currentY + viewHeight -> scrollView.smoothScrollTo(0, bottom + margin - viewHeight)
            }
        }
    }

    private fun decorateRows() {
        val palette = HomePalette.of(currentProfile.appearance)
        val onHomeText = getString(R.string.all_apps_on_home)
        val hiddenText = getString(R.string.all_apps_hidden)
        val standardBadgeDesc = getString(R.string.all_apps_standard_badge_desc)
        val newBadgeDesc = getString(R.string.all_apps_new_badge_desc)
        val activeFocus = focus

        rows.forEachIndexed { index, binding ->
            val isHidden = !currentProfile.isOnHome(binding.app, appKeys)
            val isStandardApp = binding.app.kind == TargetKind.APP && binding.app.appKind == AppKind.STANDARD
            val isNewPolicyHidden = binding.app.kind == TargetKind.APP &&
                binding.app.appKind == AppKind.LEANBACK &&
                currentProfile.isHiddenByNewAppsPolicy(
                    id = binding.app.key,
                    defaultHidden = currentProfile.isDefaultHidden(binding.app),
                    keys = appKeys,
                )
            val appSelected = activeFocus != null && activeFocus.index == index && activeFocus.column == AllAppsColumn.APP
            val toggleSelected = activeFocus != null && activeFocus.index == index && activeFocus.column == AllAppsColumn.VISIBILITY
            val infoSelected = activeFocus != null && activeFocus.index == index && activeFocus.column == AllAppsColumn.APP_INFO

            binding.appCard.isSelected = appSelected
            binding.appCard.background = if (appSelected) {
                cardDrawable(palette.surface, strokeWidth = 3, strokeColor = palette.ring)
            } else {
                cardDrawable(palette.surface, strokeWidth = 1, strokeColor = palette.border)
            }
            binding.appInner.background = if (appSelected) {
                cardDrawable(palette.ring, strokeWidth = 0, strokeColor = Color.TRANSPARENT, radius = 5)
            } else {
                null
            }
            binding.artView.alpha = if (isHidden && !appSelected) 0.6f else 1f
            binding.badgeView?.updateStyle(appSelected, palette)
            binding.appLabel.setTextColor(
                when {
                    appSelected -> palette.accentText
                    isHidden -> palette.secondaryText
                    else -> palette.text
                },
            )
            binding.standardBadge.background = if (appSelected) {
                cardDrawable(palette.surface, strokeWidth = 1, strokeColor = palette.border, radius = 4)
            } else {
                cardDrawable(palette.art, strokeWidth = 1, strokeColor = palette.border, radius = 4)
            }
            binding.standardBadge.setTextColor(if (appSelected) palette.text else palette.secondaryText)
            binding.newBadge.visibility = if (isNewPolicyHidden) View.VISIBLE else View.GONE
            binding.newBadge.background = if (appSelected) {
                cardDrawable(palette.surface, strokeWidth = 1, strokeColor = palette.border, radius = 4)
            } else {
                cardDrawable(palette.art, strokeWidth = 1, strokeColor = palette.warning, radius = 4)
            }
            binding.newBadge.setTextColor(palette.text)
            binding.appCard.contentDescription = when {
                isStandardApp -> "${binding.app.label} · $standardBadgeDesc"
                isNewPolicyHidden -> "${binding.app.label} · $newBadgeDesc"
                else -> binding.app.label
            }
            binding.subtitleView?.apply {
                if (appSelected) {
                    textSize = 12f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(palette.text)
                    background = cardDrawable(palette.surface, strokeWidth = 0, strokeColor = Color.TRANSPARENT, radius = 4)
                    setPadding(dp(6), dp(2), dp(6), dp(2))
                } else {
                    textSize = 13f
                    setTypeface(null, Typeface.NORMAL)
                    setTextColor(palette.secondaryText)
                    background = null
                    setPadding(0, 0, 0, 0)
                }
            }

            val pillLabel = if (isHidden) hiddenText else onHomeText
            binding.pillView.text = pillLabel
            binding.toggleCard.contentDescription = "${binding.app.label}: $pillLabel"
            binding.toggleCard.isSelected = toggleSelected
            binding.toggleCard.background = if (toggleSelected) {
                cardDrawable(palette.surface, strokeWidth = 3, strokeColor = palette.ring)
            } else {
                cardDrawable(palette.surface, strokeWidth = 1, strokeColor = palette.border)
            }
            binding.pillView.background = when {
                toggleSelected -> cardDrawable(palette.ring, strokeWidth = 0, strokeColor = Color.TRANSPARENT, radius = 5)
                isHidden -> cardDrawable(palette.surface, strokeWidth = 1, strokeColor = palette.border, radius = 5)
                else -> cardDrawable(palette.art, strokeWidth = 1, strokeColor = palette.success, radius = 5)
            }
            binding.pillView.setTextColor(
                when {
                    toggleSelected -> palette.accentText
                    isHidden -> palette.secondaryText
                    else -> palette.text
                },
            )

            binding.infoCard.isSelected = infoSelected
            binding.infoCard.background = if (infoSelected) {
                cardDrawable(palette.surface, strokeWidth = 3, strokeColor = palette.ring)
            } else {
                cardDrawable(palette.surface, strokeWidth = 1, strokeColor = palette.border)
            }
            binding.infoButton.background = if (infoSelected) {
                cardDrawable(palette.ring, strokeWidth = 0, strokeColor = Color.TRANSPARENT, radius = 5)
            } else {
                cardDrawable(palette.art, strokeWidth = 1, strokeColor = palette.border, radius = 5)
            }
            binding.infoButton.setTextColor(if (infoSelected) palette.accentText else palette.secondaryText)
        }
    }

    private fun clearPress() {
        pressCode = null
        pressKey = null
        pressColumn = null
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        if (code == KeyEvent.KEYCODE_INFO || code == KeyEvent.KEYCODE_MENU) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 && !busy) {
                val current = focus
                val app = current?.let { apps.getOrNull(it.index) }
                if (current != null && app != null) {
                    openAppInfo(app, preserveColumn = current.column)
                }
            }
            return true
        }
        if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER ||
            code == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            val current = focus
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 && pressCode == null && !busy && current != null) {
                pressCode = code
                pressKey = apps.getOrNull(current.index)?.key
                pressColumn = current.column
            } else if (event.action == KeyEvent.ACTION_UP && pressCode == code) {
                val tap = !event.isCanceled && current != null &&
                    apps.getOrNull(current.index)?.key == pressKey &&
                    current.column == pressColumn
                clearPress()
                if (tap) {
                    val app = apps.getOrNull(current.index) ?: return true
                    when (current.column) {
                        AllAppsColumn.APP -> launchApp(app)
                        AllAppsColumn.VISIBILITY -> toggleVisibility(app)
                        AllAppsColumn.APP_INFO -> openAppInfo(app, preserveColumn = AllAppsColumn.APP_INFO)
                    }
                }
            }
            return true
        }
        val direction = when (code) {
            KeyEvent.KEYCODE_DPAD_LEFT -> HomeDirection.LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> HomeDirection.RIGHT
            KeyEvent.KEYCODE_DPAD_UP -> HomeDirection.UP
            KeyEvent.KEYCODE_DPAD_DOWN -> HomeDirection.DOWN
            else -> null
        }
        if (direction == null) return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_DOWN && !busy) {
            val current = focus ?: return true
            val next = AllAppsNavigation.step(current, direction, apps.size, ::rowHasAppInfo)
            if (next != current) {
                setFocusState(next)
                focusView(next)?.requestFocus()
            }
        }
        return true
    }

    private fun openAppInfo(app: Target, preserveColumn: AllAppsColumn) {
        if (busy) return
        val index = apps.indexOfFirst { it.key == app.key }
        if (index >= 0) {
            focus = AllAppsFocus(index, preserveColumn)
            preferredColumn = preserveColumn
            focusAnchor = FocusAnchor(app.key, index)
        }
        val pkg = app.appInfoPackageName
        if (pkg == null || !NativeHomeLauncher.launchAppInfo(this, pkg)) {
            hasAnnouncement = true
            statusView.text = getString(R.string.app_info_unavailable)
        }
    }

    private fun launchApp(app: Target) {
        if (busy) return
        val index = apps.indexOfFirst { it.key == app.key }
        if (index >= 0) {
            focus = AllAppsFocus(index, AllAppsColumn.APP)
            preferredColumn = AllAppsColumn.APP
            focusAnchor = FocusAnchor(app.key, index)
        }
        val unavailableRes = if (app.kind == TargetKind.TV_INPUT) R.string.input_unavailable else R.string.unavailable
        try {
            startActivity(app.intent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, unavailableRes, Toast.LENGTH_SHORT).show()
            refresh()
        } catch (_: SecurityException) {
            Toast.makeText(this, unavailableRes, Toast.LENGTH_SHORT).show()
            refresh()
        }
    }

    private fun toggleVisibility(app: Target) {
        if (busy) return
        val expected = currentProfile
        val start = sessionStart ?: expected
        val startSlot = sessionStartSlot
        val nextProfile = expected.toggleVisibility(
            id = app.key,
            defaultHidden = expected.isDefaultHidden(app),
            keys = appKeys,
            version = activeVersion,
        )
        val undoTarget = SessionUndo.undoTarget(start, sessionUndo, nextProfile)
        val returningToStart = nextProfile == start && startSlot != null
        val undoEntry = when {
            nextProfile == start -> sessionUndoEntry
            startSlot != null -> LayoutStore.UndoEntry(startSlot)
            else -> undoTarget?.let { LayoutStore.UndoEntry(LayoutStore.StoredSlot(com.georgebuilds.tvhome.core.FleetDocument(base = it))) }
        }
        val nowHidden = !nextProfile.isOnHome(app, appKeys)
        busy = true
        io.execute {
            val result = runCatching {
                val saveResult = if (returningToStart && startSlot != null) {
                    store.saveSlot(expected, startSlot, sessionUndoEntry)
                } else {
                    store.saveVisibilityWithUndo(expected, nextProfile.hidden, nextProfile.shown, undoEntry)
                }
                saveResult to store.state()
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                busy = false
                result.onSuccess { (saveResult, latest) ->
                    when (saveResult) {
                        LayoutStore.Result.SAVED -> {
                            currentProfile = latest.active
                            currentUndo = latest.undo
                            activeVersion = ProfileVersion.lowest(latest.activeSlot.document)
                            appKeys = currentProfile.resolvedKeys(apps, sessionStart?.allKeys.orEmpty())
                            updateSummary()
                            decorateRows()
                            hasAnnouncement = true
                            statusView.text = getString(
                                if (nowHidden) R.string.all_apps_hidden_announcement else R.string.all_apps_shown_announcement,
                                app.label,
                            )
                        }
                        LayoutStore.Result.CHANGED -> {
                            sessionStart = latest.active
                            sessionStartSlot = latest.activeSlot
                            sessionUndo = latest.undo
                            sessionUndoEntry = latest.undoEntry
                            currentProfile = latest.active
                            currentUndo = latest.undo
                            activeVersion = ProfileVersion.lowest(latest.activeSlot.document)
                            appKeys = currentProfile.resolvedKeys(apps)
                            renderAll()
                            hasAnnouncement = true
                            statusView.text = getString(R.string.all_apps_changed_elsewhere)
                        }
                        LayoutStore.Result.FAILED -> {
                            hasAnnouncement = true
                            statusView.text = getString(R.string.all_apps_save_error)
                        }
                    }
                }.onFailure {
                    hasAnnouncement = true
                    statusView.text = getString(R.string.all_apps_save_error)
                }
            }
        }
    }

    private companion object {
        const val STATE_FOCUSED_KEY = "focusedKey"
        const val STATE_FOCUSED_INDEX = "focusedIndex"
        const val STATE_FOCUSED_COLUMN = "focusedColumn"
    }
}
