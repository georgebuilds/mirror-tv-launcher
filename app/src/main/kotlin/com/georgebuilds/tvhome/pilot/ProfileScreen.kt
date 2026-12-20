package com.georgebuilds.tvhome.pilot

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.TextUtils
import android.util.AtomicFile
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.georgebuilds.tvhome.core.AmbientConfig
import com.georgebuilds.tvhome.core.AppKind
import com.georgebuilds.tvhome.core.AppearanceSchedule
import com.georgebuilds.tvhome.core.DeviceIdentity
import com.georgebuilds.tvhome.core.EditorCarried
import com.georgebuilds.tvhome.core.EditorEntry
import com.georgebuilds.tvhome.core.EditorEntryKind
import com.georgebuilds.tvhome.core.EditorModel
import com.georgebuilds.tvhome.core.FleetDocument
import com.georgebuilds.tvhome.core.FleetProfile
import com.georgebuilds.tvhome.core.HomeAppearance
import com.georgebuilds.tvhome.core.HomeColorMode
import com.georgebuilds.tvhome.core.HomeDirection
import com.georgebuilds.tvhome.core.HomeFont
import com.georgebuilds.tvhome.core.HomeNavigation
import com.georgebuilds.tvhome.core.HomeProfile
import com.georgebuilds.tvhome.core.HomeResolution
import com.georgebuilds.tvhome.core.HomeRoleState
import com.georgebuilds.tvhome.core.HomeSections
import com.georgebuilds.tvhome.core.HomeTheme
import com.georgebuilds.tvhome.core.LanTransferHtml
import com.georgebuilds.tvhome.core.NativeSetupTarget
import com.georgebuilds.tvhome.core.ProfileComparison
import com.georgebuilds.tvhome.core.ProfileImport
import com.georgebuilds.tvhome.core.ProfilePatch
import com.georgebuilds.tvhome.core.ProfileProposal
import com.georgebuilds.tvhome.core.ResolvedKeys
import com.georgebuilds.tvhome.core.SessionUndo
import com.georgebuilds.tvhome.core.TargetId
import com.georgebuilds.tvhome.core.ThumbnailRules
import com.georgebuilds.tvhome.core.ThumbnailSource
import com.georgebuilds.tvhome.core.TileCornerRadius
import com.georgebuilds.tvhome.core.TileShadow
import com.georgebuilds.tvhome.core.WebThemeTokens
import com.georgebuilds.tvhome.core.profilesync.ConflictChoice
import com.georgebuilds.tvhome.core.profilesync.GitBlob
import com.georgebuilds.tvhome.core.profilesync.ProfileSyncReconciler
import com.georgebuilds.tvhome.core.profilesync.ProviderStep
import com.georgebuilds.tvhome.core.profilesync.StageReason
import com.georgebuilds.tvhome.core.profilesync.SyncBackoff
import com.georgebuilds.tvhome.core.profilesync.SyncSchedule
import com.georgebuilds.tvhome.core.profilesync.Validators
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.time.ZonedDateTime
import java.util.Date
import java.util.concurrent.Executors

class ProfileScreen : Activity() {
    private val store by lazy { LayoutStore(this) }
    private val syncConfigStore by lazy { ProfileSyncConfigStore(this) }
    private val secretBox by lazy { SecretBox(this) }
    private val identityPrefs by lazy { DeviceIdentityPrefs(this) }
    private val syncCoordinator by lazy { ProfileSyncCoordinator.get(this) }
    private val io = Executors.newSingleThreadExecutor()
    private lateinit var root: LinearLayout
    private lateinit var titleView: TextView
    private lateinit var status: TextView
    private lateinit var menuContainer: LinearLayout
    private val rows = linkedMapOf<String, RowBinding>()
    private var focusedRowId = ROW_THEME
    private var rebuilding = false
    private var busy = false
    private var currentProfile = HomeProfile()
    private var currentUndo: HomeProfile? = null
    private var currentDocument = FleetDocument()
    private var currentOverride = ProfilePatch.EMPTY
    private var currentIdentity = DeviceIdentity(null, Build.DEVICE.orEmpty())
    private var currentHomeSnapshot = HomeSnapshot(HomeResolution.Unknown, HomeRoleState.UNAVAILABLE, false)
    private var currentSync = SyncUiSnapshot(ProfileSyncConfig(), ProfileSyncStatus(), null, false, null, null)
    private var currentStagedDocument: FleetDocument? = null
    private var sessionStart: HomeProfile? = null
    private var sessionStartSlot: LayoutStore.StoredSlot? = null
    private var sessionUndo: HomeProfile? = null
    private var sessionUndoEntry: LayoutStore.UndoEntry? = null
    private var reviewDialog: AlertDialog? = null
    private var inlineSeeOnHomeButton: Button? = null
    private var tvNameDialog: AlertDialog? = null
    private var syncActionDialog: AlertDialog? = null
    private var homeDialog: Dialog? = null
    private var lanTransferDialog: LanTransferDialog? = null
    private var pendingStatusMessage: String? = null
    private var pendingLanImport: ReviewTarget.Import? = null
    private var pendingLanSyncSave: PendingProfileSyncSave? = null
    private var activePendingSyncSave: PendingProfileSyncSave? = null
    private var pendingLanTransferTab: String? = null
    /** Phone edits that were previewed and not applied. Kept in memory until this screen closes. */
    private var phoneDraft: PhoneDraft? = null
    private var unregisterAlternateObserver: (() -> Unit)? = null
    private var unregisterSyncListener: (() -> Unit)? = null
    private var syncStatusView: TextView? = null
    internal var tvInputDataSource: TvInputDataSource = defaultTvInputDataSource(this)
    internal val statusText: String get() = status.text.toString()
    internal val syncStatusText: String get() = syncStatusView?.text?.toString().orEmpty()
    internal val isBusy: Boolean get() = busy
    internal val isReviewShowing: Boolean get() = reviewDialog?.isShowing == true
    internal val activeReviewDialog: AlertDialog? get() = reviewDialog
    internal val activeHomePreviewDialog: Dialog? get() = homeDialog
    internal val activeSyncActionDialog: AlertDialog? get() = syncActionDialog
    internal val activeLanTransferDialog: LanTransferDialog? get() = lanTransferDialog
    internal val focusedRowKey: String get() = focusedRowId
    internal val focusedRowLabel: String? get() = rows[focusedRowId]?.label?.text?.toString()
    internal val menuRowLabels: List<String> get() = rows.values.map { it.label.text.toString() }
    internal val menuRowCards: List<Pair<String, LinearLayout>> get() = rows.values.map { it.label.text.toString() to it.card }
    internal val currentTvName: String? get() = currentIdentity.tvName
    internal val keptPhoneDraftJson: String? get() = phoneDraft?.json
    private val debugTransfer get() = applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0

    private val syncListener = object : ProfileSyncCoordinator.Listener {
        override fun onSyncStateChanged() {
            if (!isFinishing && !isDestroyed && !busy &&
                lanTransferDialog == null && reviewDialog == null &&
                syncActionDialog == null && tvNameDialog == null
            ) {
                refreshStateQuietly()
            }
        }
    }

    private sealed interface ReviewTarget {
        data class Import(
            val imported: ProfileImport,
            val fromEditor: Boolean = false,
            val openingEditor: PhoneEditorBaseline? = null,
        ) : ReviewTarget
        data object Reset : ReviewTarget
        data class TvNameChange(val newTvName: String?) : ReviewTarget
        data class SyncStaged(
            val review: ProfileSyncCoordinator.StagedReview,
            val sourceLabel: String,
            val providerName: String,
        ) : ReviewTarget {
            val staged get() = review.staged
            val imported get() = review.imported
        }
        data class SyncConnect(
            val pending: PendingProfileSyncSave,
            val connectionVersion: Long,
            val fetchedImport: ProfileImport?,
            val fetchedFingerprint: String?,
            val fetchedValidators: Validators?,
            val fetchError: String?,
        ) : ReviewTarget
    }

    private data class RowBinding(
        val id: String,
        val card: LinearLayout,
        val inner: LinearLayout,
        val label: TextView,
        val value: TextView?,
    )

    internal data class PhoneEditorBaseline(val layout: LayoutStore.State, val entries: List<EditorEntry>) {
        fun matches(current: LayoutStore.State, catalog: List<EditorEntry>): Boolean =
            layout.matchesLayout(current.activeSlot, current.identity) && entries == catalog
    }

    internal data class PhoneEditorSession(val baseline: PhoneEditorBaseline, val model: EditorModel)

    private data class PhoneDraft(val baseline: PhoneEditorBaseline, val json: String)

    private data class Proposal(
        val comparison: ProfileComparison,
        val after: List<Target>,
        val installed: List<Target>,
        val proposal: ProfileProposal,
        val fleetHeader: List<String>,
        val phoneLayoutChanged: Boolean,
        val currentTvName: String?,
        val unchangedSummary: String,
    ) {
        val current get() = comparison.current
        val proposed get() = proposal.profile
        val proposedDocument get() = proposal.document
        val phonePatch get() = proposal.phonePatch
        val keys get() = comparison.keys
        private val text = ProfileReviewText(comparison)
        val pageCount get() = comparison.pageCount

        fun description(page: Int): String = text.description(page, fleetHeader, unchangedSummary)

        fun matches(other: Proposal): Boolean =
            comparison.matches(other.comparison) &&
                proposedDocument == other.proposedDocument &&
                phonePatch == other.phonePatch &&
                fleetHeader == other.fleetHeader &&
                currentTvName == other.currentTvName &&
                unchangedSummary == other.unchangedSummary
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density + .5f).toInt()

    private fun cardDrawable(fill: Int, strokeWidth: Int, strokeColor: Int, radius: Int = 8) = GradientDrawable().apply {
        cornerRadius = dp(radius).toFloat()
        setColor(fill)
        if (strokeWidth > 0) setStroke(dp(strokeWidth), strokeColor)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val screen = resources.displayMetrics
        val insetX = (screen.widthPixels * .05).toInt()
        val insetY = (screen.heightPixels * .05).toInt()

        titleView = TextView(this).apply {
            textSize = 30f
            setTypeface(null, Typeface.BOLD)
            text = getString(R.string.layout_profile)
        }
        status = TextView(this).apply {
            textSize = 15f
            text = getString(R.string.profile_idle_hint)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        menuContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            isFocusable = false
            isFocusableInTouchMode = false
            addView(menuContainer)
        }
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(insetX, insetY, insetX, insetY)
            addView(titleView)
            addView(status, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(4)
                bottomMargin = dp(8)
            })
            addView(scroll, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f,
            ))
        }
        setContentView(root)
        renderMenu()
    }

    override fun onStart() {
        super.onStart()
        unregisterAlternateObserver?.invoke()
        unregisterAlternateObserver = observeAlternateRoute {
            if (!isFinishing && !isDestroyed && !busy && lanTransferDialog == null) renderMenu()
        }
    }

    override fun onResume() {
        super.onResume()
        syncCoordinator.setProfileScreenResumed(true)
        unregisterSyncListener?.invoke()
        unregisterSyncListener = syncCoordinator.addListener(syncListener)
        syncCoordinator.scheduleDebugSeedCheck()
        if (!busy && lanTransferDialog == null) runIo("Reading profiles…", {
            Triple(store.state(), probeHomeSnapshot(), loadSyncBundle())
        }) { (state, snapshot, syncBundle) ->
            syncSession(state)
            currentHomeSnapshot = snapshot
            currentSync = syncBundle.first
            currentStagedDocument = syncBundle.second
            renderMenu()
            val pending = pendingStatusMessage
            pendingStatusMessage = null
            if (pending != null) {
                status.text = pending
            } else {
                status.setText(R.string.profile_idle_hint)
            }
        }
    }

    override fun onPause() {
        unregisterSyncListener?.invoke()
        unregisterSyncListener = null
        syncCoordinator.setProfileScreenResumed(false)
        super.onPause()
    }

    override fun onStop() {
        stopLanTransfer()
        unregisterAlternateObserver?.invoke()
        unregisterAlternateObserver = null
        super.onStop()
    }

    private fun loadSyncBundle(): Pair<SyncUiSnapshot, FleetDocument?> {
        val syncSnapshot = syncCoordinator.readSnapshot()
        val stagedDoc = if (syncSnapshot.staged != null && syncSnapshot.hasStagedFile) {
            syncCoordinator.readStagedImport()?.toFleetDocument()
        } else {
            null
        }
        return syncSnapshot to stagedDoc
    }

    private fun refreshStateQuietly() {
        if (busy || isFinishing || isDestroyed) return
        io.execute {
            val result = runCatching {
                Triple(store.state(), probeHomeSnapshot(), loadSyncBundle())
            }
            runOnUiThread {
                if (isFinishing || isDestroyed || busy) return@runOnUiThread
                result.onSuccess { (state, snapshot, syncBundle) ->
                    syncSession(state)
                    currentHomeSnapshot = snapshot
                    currentSync = syncBundle.first
                    currentStagedDocument = syncBundle.second
                    renderMenu()
                    if (status.text == getString(R.string.profile_sync_status_checking) &&
                        currentSync.status.state != SyncStatusState.CHECKING
                    ) {
                        status.setText(R.string.profile_idle_hint)
                    }
                }
            }
        }
    }

    private fun syncSession(state: LayoutStore.State) {
        if (sessionStart == null ||
            state.active != currentProfile ||
            state.undo != currentUndo ||
            state.identity != currentIdentity
        ) {
            sessionStart = state.active
            sessionStartSlot = state.activeSlot
            sessionUndo = state.undo
            sessionUndoEntry = state.undoEntry
        }
        currentProfile = state.active
        currentUndo = state.undo
        currentDocument = state.activeSlot.document
        currentOverride = state.activeSlot.override
        currentIdentity = state.identity
    }

    private fun addSectionHeader(label: String, palette: HomePalette, topSpacing: Int) {
        menuContainer.addView(TextView(this).apply {
            text = label
            textSize = 13f
            HomeTypography.applyTo(this, menuAppearance.effectiveFont, bold = true)
            setTextColor(palette.secondaryText)
            isFocusable = false
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            topMargin = dp(topSpacing)
            bottomMargin = dp(4)
        })
    }

    private fun addMenuRow(
        id: String,
        label: String,
        valueText: String? = null,
        onActivate: () -> Unit,
        onStep: ((Int) -> Unit)? = null,
        viewId: Int = View.NO_ID,
    ) {
        val labelView = TextView(this).apply {
            text = label
            textSize = 18f
            HomeTypography.applyTo(this, menuAppearance.effectiveFont, bold = true)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL
        }
        val valueView = valueText?.let { value ->
            TextView(this).apply {
                text = value
                textSize = 16f
                HomeTypography.applyTo(this, menuAppearance.effectiveFont, bold = true)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                maxWidth = (resources.displayMetrics.widthPixels * 0.52f).toInt()
                gravity = Gravity.CENTER
                setPadding(dp(12), dp(4), dp(12), dp(4))
            }
        }
        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(5), dp(14), dp(5))
            addView(labelView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            if (valueView != null) {
                addView(valueView, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { marginStart = dp(12) })
            }
        }
        val card = LinearLayout(this).apply {
            if (viewId != View.NO_ID) this.id = viewId
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(4), dp(4), dp(4), dp(4))
            isFocusable = true
            isFocusableInTouchMode = true
            isClickable = true
            contentDescription = if (valueText != null) "$label: $valueText" else label
            addView(inner, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ))
            setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus && !rebuilding) {
                    focusedRowId = id
                    decorateRows()
                }
            }
            setOnClickListener {
                requestFocus()
                if (!busy) onActivate()
            }
            if (onStep != null) {
                setOnKeyListener { _, keyCode, event ->
                    when (keyCode) {
                        KeyEvent.KEYCODE_DPAD_LEFT -> {
                            if (event.action == KeyEvent.ACTION_DOWN && !busy) onStep(-1)
                            true
                        }
                        KeyEvent.KEYCODE_DPAD_RIGHT -> {
                            if (event.action == KeyEvent.ACTION_DOWN && !busy) onStep(1)
                            true
                        }
                        else -> false
                    }
                }
            }
        }
        rows[id] = RowBinding(id, card, inner, labelView, valueView)
        menuContainer.addView(card, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { bottomMargin = dp(4) })
    }

    private var menuAppearance = HomeAppearance.DEFAULT

    private fun decorateRows() {
        val palette = HomePalette.of(menuAppearance)
        rows.forEach { (id, binding) ->
            val selected = id == focusedRowId
            binding.label.isSelected = selected
            binding.value?.isSelected = false
            binding.card.background = if (selected) {
                cardDrawable(palette.surface, strokeWidth = 3, strokeColor = palette.ring)
            } else {
                cardDrawable(palette.surface, strokeWidth = 1, strokeColor = palette.border)
            }
            binding.inner.background = if (selected) {
                cardDrawable(palette.focusFill, strokeWidth = 0, strokeColor = Color.TRANSPARENT, radius = 5)
            } else {
                null
            }
            binding.label.setTextColor(if (selected) palette.accentText else palette.text)
            binding.value?.apply {
                background = cardDrawable(
                    fill = if (selected) palette.surface else palette.art,
                    strokeWidth = 1,
                    strokeColor = palette.border,
                    radius = 6,
                )
                setTextColor(palette.text)
            }
        }
    }

    private fun renderMenu() {
        rebuilding = true
        val scheduleEval = AppearanceSchedule.evaluate(currentProfile, ZonedDateTime.now())
        menuAppearance = scheduleEval.appearance(currentProfile.appearance)
        val palette = HomePalette.of(menuAppearance)
        HomeBackdrop.applyTo(root, menuAppearance, palette, strength = .7f)
        HomeTypography.applyTo(titleView, menuAppearance.effectiveFont, bold = true)
        HomeTypography.applyTo(status, menuAppearance.effectiveFont, bold = false)
        titleView.setTextColor(palette.text)
        status.setTextColor(palette.secondaryText)

        menuContainer.removeAllViews()
        rows.clear()

        addMenuRow(ROW_LAN_TRANSFER, getString(R.string.profile_lan_transfer), onActivate = { openLanTransfer(null) })

        val activeWin = scheduleEval.activeWindow
        val untilText = activeWin?.toText

        addSectionHeader("APPEARANCE", palette, topSpacing = 6)
        addMenuRow(
            id = ROW_THEME,
            label = "Theme",
            valueText = if (activeWin?.set?.theme != null && untilText != null) {
                getString(R.string.profile_scheduled_suffix, activeWin.set.theme!!.label, untilText)
            } else {
                currentProfile.appearance.theme.label
            },
            onActivate = { stepTheme(1) },
            onStep = ::stepTheme,
        )
        addMenuRow(
            id = ROW_MODE,
            label = "Mode",
            valueText = if (activeWin?.set?.colorMode != null && untilText != null) {
                getString(R.string.profile_scheduled_suffix, activeWin.set.colorMode!!.label, untilText)
            } else {
                currentProfile.appearance.colorMode.label
            },
            onActivate = ::toggleMode,
            onStep = { toggleMode() },
        )
        addMenuRow(
            id = ROW_FONT,
            label = getString(R.string.profile_font),
            valueText = styleLabel(currentProfile.appearance.font.label, currentProfile.appearance.font == HomeFont.THEME_DEFAULT, menuAppearance.effectiveFont.label),
            onActivate = { stepFont(1) },
            onStep = ::stepFont,
            viewId = R.id.profile_font,
        )
        addMenuRow(
            id = ROW_TILE_RADIUS,
            label = getString(R.string.profile_tile_corners),
            valueText = styleLabel(currentProfile.appearance.tiles.radius.label, currentProfile.appearance.tiles.radius == TileCornerRadius.THEME_DEFAULT, menuAppearance.effectiveCorners.label),
            onActivate = { stepTileRadius(1) },
            onStep = ::stepTileRadius,
            viewId = R.id.profile_tile_corners,
        )
        addMenuRow(
            id = ROW_TILE_SHADOW,
            label = getString(R.string.profile_tile_shadow),
            valueText = styleLabel(currentProfile.appearance.tiles.shadow.label, currentProfile.appearance.tiles.shadow == TileShadow.THEME_DEFAULT, menuAppearance.effectiveShadow.label),
            onActivate = { stepTileShadow(1) },
            onStep = ::stepTileShadow,
            viewId = R.id.profile_tile_shadow,
        )
        addMenuRow(
            id = ROW_TILE_LABELS,
            label = getString(R.string.profile_tile_labels),
            valueText = getString(
                if (currentProfile.appearance.tiles.showLabels) R.string.profile_tile_labels_show
                else R.string.profile_tile_labels_hide,
            ),
            onActivate = ::toggleTileLabels,
            onStep = { toggleTileLabels() },
            viewId = R.id.profile_tile_labels,
        )
        if (scheduleEval.clockUnset) {
            menuContainer.addView(TextView(this).apply {
                text = getString(R.string.profile_schedule_paused_clock)
                textSize = 14f
                setTextColor(palette.warning)
                isFocusable = false
            }, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(2)
                bottomMargin = dp(4)
            })
        }

        val scheduledRest = activeWin?.set?.screenRest
        val effectiveRest = scheduledRest?.applyTo(currentProfile.screenRest) ?: currentProfile.screenRest
        addSectionHeader(getString(R.string.profile_ambient_section), palette, topSpacing = 6)
        addMenuRow(
            id = ROW_REST_NOW,
            label = getString(R.string.profile_rest_now),
            onActivate = ::restScreenNow,
            viewId = R.id.profile_rest_now,
        )
        addMenuRow(
            id = ROW_AMBIENT_TIMER,
            label = getString(R.string.profile_ambient_timer),
            valueText = if (scheduledRest?.idleMinutes != null && untilText != null) {
                getString(R.string.profile_scheduled_suffix, effectiveRest.timerLabel, untilText)
            } else {
                currentProfile.screenRest.timerLabel
            },
            onActivate = { stepAmbientTimer(1) },
            onStep = ::stepAmbientTimer,
            viewId = R.id.profile_ambient_timer,
        )
        addMenuRow(
            id = ROW_AMBIENT_DISPLAY,
            label = getString(R.string.profile_ambient_display),
            valueText = if ((scheduledRest?.showClock != null || scheduledRest?.showPanels != null) && untilText != null) {
                getString(R.string.profile_scheduled_suffix, effectiveRest.displayLabel, untilText)
            } else {
                currentProfile.screenRest.displayLabel
            },
            onActivate = { stepAmbientDisplay(1) },
            onStep = ::stepAmbientDisplay,
            viewId = R.id.profile_ambient_display,
        )

        addSectionHeader("PROFILE FILE", palette, topSpacing = 6)
        if (debugTransfer) {
            addMenuRow(ROW_EXPORT_TRANSFER, "Export transfer file", onActivate = { export(null) })
            addMenuRow(ROW_PREVIEW_TRANSFER, "Preview transfer file", onActivate = { load(null) })
        }
        addMenuRow(ROW_EXPORT_PICKER, "Export with file picker", onActivate = { pick(true) })
        addMenuRow(ROW_PREVIEW_PICKER, "Preview with file picker", onActivate = { pick(false) })
        if (currentUndo != null) {
            addMenuRow(ROW_UNDO, "Undo last change", onActivate = ::undoChange)
        }
        addMenuRow(ROW_RESET, "Reset to default layout", onActivate = { review(ReviewTarget.Reset) })

        addSectionHeader(getString(R.string.profile_this_tv_section), palette, topSpacing = 6)
        addMenuRow(
            id = ROW_THIS_TV_NAME,
            label = getString(R.string.profile_this_tv_name),
            valueText = currentIdentity.tvName ?: getString(R.string.profile_this_tv_unset),
            onActivate = ::openTvNamePicker,
            viewId = R.id.profile_this_tv_name,
        )
        FleetProfile.statusLine(currentDocument, currentIdentity)?.let { fleetNote ->
            menuContainer.addView(TextView(this).apply {
                text = fleetNote
                textSize = 14f
                setTextColor(palette.secondaryText)
                isFocusable = false
            }, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(4)
                bottomMargin = dp(8)
            })
        }

        addSectionHeader(getString(R.string.profile_sync_section), palette, topSpacing = 6)
        addMenuRow(
            id = ROW_SYNC_SOURCE,
            label = getString(R.string.profile_sync_source),
            valueText = currentSync.config.source?.label() ?: getString(R.string.profile_sync_not_set),
            onActivate = { openLanTransfer(initialTab = "sync") },
            viewId = R.id.profile_sync_source,
        )
        val syncLine = TextView(this).apply {
            id = R.id.profile_sync_status
            text = formatSyncStatus(currentSync, currentDocument, currentIdentity)
            textSize = 14f
            setTextColor(palette.secondaryText)
            isFocusable = false
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        syncStatusView = syncLine
        menuContainer.addView(syncLine, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            topMargin = dp(2)
            bottomMargin = dp(6)
        })
        if (currentSync.config.isConfigured && currentSync.config.disconnectKeepChanges == null) {
            addMenuRow(
                id = ROW_SYNC_NOW,
                label = getString(R.string.profile_sync_now),
                onActivate = ::triggerSyncNow,
                viewId = R.id.profile_sync_now,
            )
            if (currentSync.staged != null && currentSync.hasStagedFile) {
                addMenuRow(
                    id = ROW_SYNC_REVIEW,
                    label = getString(R.string.profile_sync_review),
                    onActivate = ::openStagedReview,
                    viewId = R.id.profile_sync_review,
                )
            }
        }
        if (!currentOverride.isEmpty && currentSync.config.disconnectKeepChanges == null) {
            addMenuRow(
                id = ROW_SYNC_UNSYNCED,
                label = getString(R.string.profile_sync_unsynced),
                valueText = "${currentOverride.keys.size} (${ProfileSyncReconciler.summarizeKeys(currentOverride.keys)})",
                onActivate = ::openUnsyncedChangesDialog,
                viewId = R.id.profile_sync_unsynced,
            )
        }
        if (currentSync.config.isConfigured && currentSync.config.disconnectKeepChanges == null) {
            addMenuRow(
                id = ROW_SYNC_MODE,
                label = getString(R.string.profile_sync_mode),
                valueText = if (currentSync.config.mode == ProfileSyncMode.AUTO) {
                    getString(R.string.profile_sync_mode_auto)
                } else {
                    getString(R.string.profile_sync_mode_review)
                },
                onActivate = ::toggleSyncMode,
                onStep = { toggleSyncMode() },
                viewId = R.id.profile_sync_mode,
            )
            addMenuRow(
                id = ROW_SYNC_INTERVAL,
                label = getString(R.string.profile_sync_interval),
                valueText = formatSyncInterval(currentSync.config.intervalMinutes),
                onActivate = { stepSyncInterval(1) },
                onStep = ::stepSyncInterval,
                viewId = R.id.profile_sync_interval,
            )
            addMenuRow(
                id = ROW_SYNC_PAUSE,
                label = getString(R.string.profile_sync_pause),
                valueText = if (currentSync.config.enabled) {
                    getString(R.string.profile_sync_pause_off)
                } else {
                    getString(R.string.profile_sync_pause_on)
                },
                onActivate = ::togglePauseSync,
                onStep = { togglePauseSync() },
                viewId = R.id.profile_sync_pause,
            )
        }
        if (currentSync.config.isConfigured || currentSync.config.disconnectKeepChanges != null) {
            addMenuRow(
                id = ROW_SYNC_DISCONNECT,
                label = getString(if (currentSync.config.disconnectKeepChanges != null) {
                    R.string.profile_sync_disconnect_retry
                } else R.string.profile_sync_disconnect),
                onActivate = ::confirmDisconnectSync,
                viewId = R.id.profile_sync_disconnect,
            )
        }

        addSectionHeader(getString(R.string.profile_home_section), palette, topSpacing = 6)
        val defaultHomeValue = when {
            currentHomeSnapshot.resolution is HomeResolution.Mirror -> getString(R.string.profile_default_home_mirror)
            currentHomeSnapshot.roleState == HomeRoleState.HELD -> getString(R.string.profile_default_home_role)
            else -> getString(R.string.profile_default_home_unset)
        }
        addMenuRow(
            id = ROW_DEFAULT_HOME,
            label = getString(R.string.profile_default_home),
            valueText = defaultHomeValue,
            onActivate = ::openDefaultHomeSetup,
        )
        val distribution = distributionMenuSection(this, ::reopenHomeSetupOnHome)
        for (action in distribution.actions) {
            addMenuRow(action.id, action.label, onActivate = action.onActivate, viewId = action.viewId)
        }
        distribution.note?.let { noteText ->
            menuContainer.addView(TextView(this).apply {
                text = noteText
                textSize = 14f
                setTextColor(palette.secondaryText)
                isFocusable = false
            }, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(4)
                bottomMargin = dp(8)
            })
        }

        if (focusedRowId !in rows) focusedRowId = ROW_THEME
        decorateRows()
        rows[focusedRowId]?.card?.requestFocus()
        rebuilding = false
    }

    private fun scheduledOverrideNotice(isOverridden: (com.georgebuilds.tvhome.core.SchedulePatch) -> Boolean): String? {
        val eval = AppearanceSchedule.evaluate(currentProfile, ZonedDateTime.now())
        val win = eval.activeWindow ?: return null
        return if (isOverridden(win.set)) getString(R.string.profile_schedule_override_notice, win.toText) else null
    }

    private fun stepTheme(delta: Int) {
        val nextTheme = currentProfile.appearance.theme.step(delta)
        val nextAppearance = currentProfile.appearance.copy(theme = nextTheme)
        val note = scheduledOverrideNotice { it.theme != null }
        commitAppearance(nextAppearance, listOfNotNull("Theme set to ${nextTheme.label}.", note).joinToString(" "))
    }

    private fun toggleMode() {
        val nextMode = currentProfile.appearance.colorMode.toggled()
        val nextAppearance = currentProfile.appearance.copy(colorMode = nextMode)
        val note = scheduledOverrideNotice { it.colorMode != null }
        commitAppearance(nextAppearance, listOfNotNull("Mode set to ${nextMode.label}.", note).joinToString(" "))
    }

    private fun styleLabel(label: String, inherited: Boolean, effective: String): String =
        if (inherited) "$label ($effective)" else label

    private fun stepFont(delta: Int) {
        val nextFont = currentProfile.appearance.font.step(delta)
        val nextAppearance = currentProfile.appearance.copy(font = nextFont)
        commitAppearance(nextAppearance, "Font set to ${nextFont.label}.")
    }

    private fun stepTileRadius(delta: Int) {
        val nextRadius = currentProfile.appearance.tiles.radius.step(delta)
        val nextAppearance = currentProfile.appearance.copy(tiles = currentProfile.appearance.tiles.copy(radius = nextRadius))
        commitAppearance(nextAppearance, "Tile corners set to ${nextRadius.label}.")
    }

    private fun stepTileShadow(delta: Int) {
        val nextShadow = currentProfile.appearance.tiles.shadow.step(delta)
        val nextAppearance = currentProfile.appearance.copy(tiles = currentProfile.appearance.tiles.copy(shadow = nextShadow))
        commitAppearance(nextAppearance, "Tile shadow set to ${nextShadow.label}.")
    }

    private fun toggleTileLabels() {
        val nextShow = !currentProfile.appearance.tiles.showLabels
        val nextAppearance = currentProfile.appearance.copy(tiles = currentProfile.appearance.tiles.copy(showLabels = nextShow))
        val label = if (nextShow) "Show" else "Hide"
        commitAppearance(nextAppearance, "Tile labels set to $label.")
    }

    private fun restScreenNow() {
        val result = Intent()
            .putExtra(EXTRA_ENTER_AMBIENT_REST, true)
            .putExtra(EXTRA_AMBIENT_THEME, currentProfile.appearance.theme.value)
            .putExtra(EXTRA_AMBIENT_IDLE_MINUTES, currentProfile.screenRest.idleMinutes)
            .putExtra(EXTRA_AMBIENT_SHOW_CLOCK, currentProfile.screenRest.showClock)
            .putExtra(EXTRA_AMBIENT_SHOW_PANELS, currentProfile.screenRest.showPanels)
        setResult(RESULT_OK, result)
        finish()
    }

    private fun stepAmbientTimer(delta: Int) {
        val nextAmbient = currentProfile.screenRest.stepIdleMinutes(delta)
        val note = scheduledOverrideNotice { it.screenRest?.idleMinutes != null }
        val base = getString(R.string.profile_ambient_timer_announcement, nextAmbient.timerLabel)
        commitAmbient(nextAmbient, listOfNotNull(base, note).joinToString(" "))
    }

    private fun stepAmbientDisplay(delta: Int) {
        val nextAmbient = currentProfile.screenRest.stepDisplay(delta)
        val note = scheduledOverrideNotice { it.screenRest?.showClock != null || it.screenRest?.showPanels != null }
        val base = getString(R.string.profile_ambient_display_announcement, nextAmbient.displayLabel)
        commitAmbient(nextAmbient, listOfNotNull(base, note).joinToString(" "))
    }

    private fun openTvNamePicker() {
        if (busy || isFinishing || isDestroyed) return
        tvNameDialog?.dismiss()
        val stagedDoc = pendingLanImport?.imported?.toFleetDocument() ?: currentStagedDocument
        val names = buildList {
            addAll(FleetProfile.tvNameChoices(currentDocument, stagedDoc))
            val activeName = currentIdentity.tvName
            if (activeName != null && activeName !in this) add(0, activeName)
        }
        val unsetLabel = getString(R.string.profile_this_tv_unset)
        val options: List<String?> = names + null
        val labels = options.map { it ?: unsetLabel }.toTypedArray()
        val checkedIndex = options.indexOf(currentIdentity.tvName).coerceAtLeast(0)
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.profile_this_tv_picker_title)
            .setSingleChoiceItems(labels, checkedIndex) { dlg, which ->
                dlg.dismiss()
                val chosen = options[which]
                if (chosen != currentIdentity.tvName) {
                    review(ReviewTarget.TvNameChange(chosen))
                }
            }
            .setNegativeButton("Cancel", null)
            .create()
        tvNameDialog = dialog
        dialog.setOnDismissListener {
            tvNameDialog = null
            if (!isFinishing && !isDestroyed && !busy && reviewDialog == null) {
                rows[focusedRowId]?.card?.requestFocus()
            }
        }
        dialog.show()
    }

    private fun statusWithSaveTarget(baseMessage: String, state: LayoutStore.State): String {
        if (currentSync.config.enabled && !state.activeSlot.override.isEmpty) {
            return "$baseMessage ${getString(R.string.profile_sync_saved_unsynced)}"
        }
        val doc = state.activeSlot.document
        return if (doc.hasFleetFields) "$baseMessage ${FleetProfile.saveTargetLabel(doc, state.identity)}."
        else baseMessage
    }

    private fun formatSyncInterval(minutes: Int): String =
        if (minutes == 0) getString(R.string.profile_sync_interval_wake)
        else getString(R.string.profile_sync_interval_minutes, minutes)

    private fun formatRelativeAge(timestampMs: Long, now: Long): String {
        val elapsedMs = (now - timestampMs).coerceAtLeast(0L)
        val minutes = elapsedMs / SyncSchedule.MINUTE_MS
        return when {
            minutes < 1L -> getString(R.string.profile_sync_just_now)
            minutes < 60L -> getString(R.string.profile_sync_min_ago, minutes.toInt())
            minutes < 24L * 60L -> getString(R.string.profile_sync_hours_ago, (minutes / 60L).toInt())
            else -> getString(R.string.profile_sync_days_ago, (minutes / (24L * 60L)).toInt())
        }
    }

    private fun formatSyncStatus(
        sync: SyncUiSnapshot,
        doc: FleetDocument,
        identity: DeviceIdentity,
    ): String {
        if (sync.config.disconnectKeepChanges != null) {
            return getString(R.string.profile_sync_disconnect_failed)
        }
        if (!sync.config.isConfigured) {
            return getString(R.string.profile_sync_status_off)
        }
        val now = System.currentTimeMillis()
        val parts = mutableListOf<String>()
        val name = doc.meta?.name
        val rev = doc.meta?.revision
        val shortBlob = sync.status.fingerprintShort ?: sync.applied?.fingerprint?.let(GitBlob::short)
        when {
            name != null && rev != null -> parts += "Profile: $name · revision $rev"
            name != null -> parts += "Profile: $name"
            rev != null -> parts += "revision $rev"
        }
        if (shortBlob != null) {
            parts += "blob $shortBlob"
        }
        if (identity.tvName != null) {
            parts += "This TV: ${identity.tvName}"
        }

        val stateLine = if (!sync.config.enabled) {
            getString(R.string.profile_sync_status_paused)
        } else {
            when (sync.status.state) {
                SyncStatusState.DISABLED -> getString(R.string.profile_sync_status_off)
                SyncStatusState.CHECKING -> getString(R.string.profile_sync_status_checking)
                SyncStatusState.UP_TO_DATE -> buildString {
                    append(getString(R.string.profile_sync_status_up_to_date))
                    if (sync.status.at > 0L) {
                        append(" · ")
                        append(getString(R.string.profile_sync_checked_ago, formatRelativeAge(sync.status.at, now)))
                    }
                }
                SyncStatusState.STAGED -> getString(R.string.profile_sync_status_staged)
                SyncStatusState.DIVERGED -> getString(R.string.profile_sync_status_diverged)
                SyncStatusState.OFFLINE -> when {
                    sync.status.errorCode == SyncErrorCode.RATE_LIMITED && sync.status.nextAttemptAt != null -> {
                        val time = android.text.format.DateFormat.getTimeFormat(this)
                            .format(Date(sync.status.nextAttemptAt))
                        getString(R.string.profile_sync_status_rate_limited, time)
                    }
                    sync.status.lastSuccessAt != null -> {
                        getString(
                            R.string.profile_sync_status_offline_last,
                            formatRelativeAge(sync.status.lastSuccessAt, now),
                        )
                    }
                    else -> getString(R.string.profile_sync_status_offline)
                }
                SyncStatusState.INVALID -> when {
                    sync.status.errorCode == SyncErrorCode.TOO_LARGE -> getString(R.string.profile_sync_status_too_large)
                    !sync.invalidReason.isNullOrBlank() -> getString(
                        R.string.profile_sync_status_invalid_reason,
                        sync.invalidReason,
                    )
                    else -> getString(R.string.profile_sync_status_invalid)
                }
                SyncStatusState.NEEDS_ACTION -> when (sync.status.errorCode) {
                    SyncErrorCode.AUTH_401, SyncErrorCode.AUTH_403 -> getString(R.string.profile_sync_status_auth)
                    SyncErrorCode.NOT_FOUND -> getString(R.string.profile_sync_status_not_found)
                    SyncErrorCode.REDIRECTED -> getString(R.string.profile_sync_status_redirected)
                    SyncErrorCode.NEEDS_CREDENTIAL -> getString(R.string.profile_sync_status_needs_credential)
                    SyncErrorCode.PERMISSION_DENIED -> getString(R.string.profile_sync_status_permission)
                    else -> getString(R.string.profile_sync_status_attention)
                }
            }
        }
        return if (parts.isEmpty()) stateLine else "${parts.joinToString(" · ")} · $stateLine"
    }

    private fun triggerSyncNow() {
        if (currentSync.config.disconnectKeepChanges != null) return
        val source = currentSync.config.source ?: return
        if (ProfileSyncCoordinator.requiresLocalNetworkPermission(source) &&
            Build.VERSION.SDK_INT >= 37 &&
            checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.ACCESS_LOCAL_NETWORK), REQ_LOCAL_NETWORK_SYNC)
            return
        }
        val started = syncCoordinator.syncNow()
        if (started) {
            status.setText(R.string.profile_sync_status_checking)
        } else {
            status.setText(R.string.profile_sync_floor_wait)
        }
    }

    private fun openStagedReview() {
        val staged = currentSync.staged ?: return
        val source = currentSync.config.source ?: return
        runIo("Preparing preview…", {
            val review = syncCoordinator.readStagedReview(staged)
                ?: throw IOException(getString(R.string.profile_sync_staged_missing))
            val target = ReviewTarget.SyncStaged(
                review = review,
                sourceLabel = source.label(),
                providerName = ProfileSyncCoordinator.providerShortName(source),
            )
            target to proposal(target)
        }) { (target, candidate) ->
            showReview(target, candidate)
        }
    }

    private fun openUnsyncedChangesDialog() {
        if (busy || isFinishing || isDestroyed || currentOverride.isEmpty) return
        syncActionDialog?.dismiss()
        val summary = ProfileSyncReconciler.summarizeKeys(currentOverride.keys)
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.profile_sync_unsynced_title)
            .setMessage(getString(R.string.profile_sync_unsynced_body, summary))
            .setNegativeButton("Cancel", null)
            .setNeutralButton(R.string.profile_sync_copy_overlay) { _, _ ->
                openLanTransfer(initialTab = "sync")
            }
            .setPositiveButton(R.string.profile_sync_discard_changes) { _, _ ->
                discardLocalOverrides()
            }
            .create()
        syncActionDialog = dialog
        dialog.setOnDismissListener {
            syncActionDialog = null
            if (!isFinishing && !isDestroyed && !busy && reviewDialog == null && lanTransferDialog == null) {
                rows[focusedRowId]?.card?.requestFocus()
            }
        }
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus()
    }

    private fun discardLocalOverrides() = runIo("Discarding unsynced changes…", {
        val result = store.discardOverrides()
        Triple(result, store.state(), loadSyncBundle())
    }) { (result, state, syncBundle) ->
        syncSession(state)
        currentSync = syncBundle.first
        currentStagedDocument = syncBundle.second
        renderMenu()
        status.text = if (result == LayoutStore.Result.SAVED) {
            getString(R.string.profile_sync_discarded)
        } else {
            "Profile error: Could not discard local changes."
        }
    }

    private fun toggleSyncMode() {
        val config = currentSync.config
        if (!config.isConfigured) return
        val nextMode = if (config.mode == ProfileSyncMode.AUTO) ProfileSyncMode.REVIEW else ProfileSyncMode.AUTO
        val nextConfig = config.copy(mode = nextMode)
        val version = syncCoordinator.connectionVersion()
        runIo("Saving sync mode…", {
            val saved = syncCoordinator.changeConfiguration(version) {
                syncConfigStore.load() == config && syncConfigStore.save(nextConfig)
            } == true
            saved to loadSyncBundle()
        }) { (saved, syncBundle) ->
            currentSync = syncBundle.first
            currentStagedDocument = syncBundle.second
            renderMenu()
            if (!saved) {
                status.setText(R.string.profile_sync_settings_retry)
                return@runIo
            }
            val modeLabel = if (nextMode == ProfileSyncMode.AUTO) {
                getString(R.string.profile_sync_mode_auto)
            } else {
                getString(R.string.profile_sync_mode_review)
            }
            status.text = "Sync mode set to $modeLabel."
        }
    }

    private fun stepSyncInterval(delta: Int) {
        val config = currentSync.config
        if (!config.isConfigured) return
        val intervals = SyncSchedule.INTERVAL_MINUTES
        val currentIdx = intervals.indexOf(config.intervalMinutes).takeIf { it >= 0 } ?: intervals.indexOf(SyncSchedule.DEFAULT_INTERVAL_MINUTES)
        val nextInterval = intervals[Math.floorMod(currentIdx + delta, intervals.size)]
        val nextConfig = config.copy(intervalMinutes = nextInterval)
        val version = syncCoordinator.connectionVersion()
        runIo("Saving sync interval…", {
            val saved = syncCoordinator.changeConfiguration(version) {
                syncConfigStore.load() == config && syncConfigStore.save(nextConfig)
            } == true
            saved to loadSyncBundle()
        }) { (saved, syncBundle) ->
            currentSync = syncBundle.first
            currentStagedDocument = syncBundle.second
            renderMenu()
            if (!saved) {
                status.setText(R.string.profile_sync_settings_retry)
                return@runIo
            }
            status.text = "Check every set to ${formatSyncInterval(nextInterval)}."
        }
    }

    private fun togglePauseSync() {
        val config = currentSync.config
        if (!config.isConfigured) return
        if (config.enabled && !currentOverride.isEmpty) {
            syncActionDialog?.dismiss()
            val summary = ProfileSyncReconciler.summarizeKeys(currentOverride.keys)
            val dialog = AlertDialog.Builder(this)
                .setTitle(R.string.profile_sync_pause_dirty_title)
                .setMessage(getString(R.string.profile_sync_pause_dirty_body, summary))
                .setNegativeButton("Cancel", null)
                .setNeutralButton(R.string.profile_sync_discard_them) { _, _ ->
                    applyPauseToggle(enabled = false, keepOverrides = false)
                }
                .setPositiveButton(R.string.profile_sync_keep_changes) { _, _ ->
                    applyPauseToggle(enabled = false, keepOverrides = true)
                }
                .create()
            syncActionDialog = dialog
            dialog.setOnDismissListener {
                syncActionDialog = null
                if (!isFinishing && !isDestroyed && !busy) {
                    rows[focusedRowId]?.card?.requestFocus()
                }
            }
            dialog.show()
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus()
            return
        }
        applyPauseToggle(enabled = !config.enabled, keepOverrides = true)
    }

    private fun applyPauseToggle(enabled: Boolean, keepOverrides: Boolean) {
        val config = currentSync.config
        if (!config.isConfigured) return
        val version = syncCoordinator.connectionVersion()
        runIo(if (enabled) "Resuming Profile Sync…" else "Pausing Profile Sync…", {
            val saved = syncCoordinator.changeConfiguration(version) {
                syncConfigStore.load() == config &&
                    (enabled || store.resolveSyncDisable(keepChanges = keepOverrides, clearLedger = false)) &&
                    syncConfigStore.save(config.copy(enabled = enabled))
            } == true
            Triple(saved, store.state(), loadSyncBundle())
        }) { (saved, state, syncBundle) ->
            syncSession(state)
            currentSync = syncBundle.first
            currentStagedDocument = syncBundle.second
            renderMenu()
            status.text = when {
                !saved -> getString(R.string.profile_sync_settings_retry)
                enabled -> "Profile Sync resumed."
                else -> "Profile Sync paused."
            }
        }
    }

    private fun confirmDisconnectSync() {
        if (busy || isFinishing || isDestroyed) return
        val version = syncCoordinator.connectionVersion()
        currentSync.config.disconnectKeepChanges?.let {
            performDisconnectSync(keepOverrides = it, version = version)
            return
        }
        if (!currentSync.config.isConfigured) return
        syncActionDialog?.dismiss()
        val builder = AlertDialog.Builder(this)
            .setTitle(R.string.profile_sync_disconnect_title)
            .setNegativeButton("Cancel", null)
        if (!currentOverride.isEmpty) {
            val summary = ProfileSyncReconciler.summarizeKeys(currentOverride.keys)
            builder
                .setMessage(getString(R.string.profile_sync_disconnect_dirty_body, summary))
                .setNeutralButton(R.string.profile_sync_disconnect_discard) { _, _ ->
                    performDisconnectSync(keepOverrides = false, version = version)
                }
                .setPositiveButton(R.string.profile_sync_disconnect_keep) { _, _ ->
                    performDisconnectSync(keepOverrides = true, version = version)
                }
        } else {
            builder
                .setMessage(R.string.profile_sync_disconnect_body)
                .setPositiveButton(R.string.profile_sync_disconnect) { _, _ ->
                    performDisconnectSync(keepOverrides = true, version = version)
                }
        }
        val dialog = builder.create()
        syncActionDialog = dialog
        dialog.setOnDismissListener {
            syncActionDialog = null
            if (!isFinishing && !isDestroyed && !busy) {
                rows[focusedRowId]?.card?.requestFocus()
            }
        }
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus()
    }

    private fun performDisconnectSync(keepOverrides: Boolean, version: Long) = runIo("Disconnecting Profile Sync…", {
        val cleared = syncCoordinator.disconnect(keepOverrides = keepOverrides, expectedVersion = version)
        Triple(cleared, store.state(), loadSyncBundle())
    }) { (cleared, state, syncBundle) ->
        syncSession(state)
        currentSync = syncBundle.first
        currentStagedDocument = syncBundle.second
        focusedRowId = if (cleared) ROW_SYNC_SOURCE else ROW_SYNC_DISCONNECT
        renderMenu()
        status.setText(if (cleared) R.string.profile_sync_disconnected else R.string.profile_sync_disconnect_failed)
    }

    private fun commitAmbient(nextAmbient: AmbientConfig, announcement: String) {
        if (busy) return
        val expected = currentProfile
        val start = sessionStart ?: expected
        val startSlot = sessionStartSlot
        val nextProfile = expected.copy(screenRest = nextAmbient)
        val undoTarget = SessionUndo.undoTarget(start, sessionUndo, nextProfile)
        val undoEntry = when {
            nextProfile == start -> sessionUndoEntry
            startSlot != null -> LayoutStore.UndoEntry(startSlot)
            else -> undoTarget?.let { LayoutStore.UndoEntry(LayoutStore.StoredSlot(FleetDocument(base = it))) }
        }
        busy = true
        io.execute {
            val result = runCatching {
                val saveResult = if (nextProfile == start && startSlot != null) {
                    store.saveSlot(expected, startSlot, sessionUndoEntry)
                } else {
                    store.saveAmbientWithUndo(expected, nextAmbient, undoEntry)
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
                            currentDocument = latest.activeSlot.document
                            currentOverride = latest.activeSlot.override
                            currentIdentity = latest.identity
                            renderMenu()
                            status.text = statusWithSaveTarget(announcement, latest)
                        }
                        LayoutStore.Result.CHANGED -> {
                            sessionStart = latest.active
                            sessionStartSlot = latest.activeSlot
                            sessionUndo = latest.undo
                            sessionUndoEntry = latest.undoEntry
                            currentProfile = latest.active
                            currentUndo = latest.undo
                            currentDocument = latest.activeSlot.document
                            currentOverride = latest.activeSlot.override
                            currentIdentity = latest.identity
                            renderMenu()
                            status.text = "Profile changed elsewhere. Updated view."
                        }
                        LayoutStore.Result.FAILED -> {
                            status.setText(R.string.profile_ambient_save_error)
                        }
                    }
                }.onFailure {
                    status.text = "Profile error: ${it.localizedMessage ?: "Could not save screen rest setting."}"
                }
                drainPendingLanImport()
            }
        }
    }

    private fun commitAppearance(nextAppearance: HomeAppearance, announcement: String) {
        if (busy) return
        val expected = currentProfile
        val start = sessionStart ?: expected
        val startSlot = sessionStartSlot
        val nextProfile = expected.copy(appearance = nextAppearance)
        val undoTarget = SessionUndo.undoTarget(start, sessionUndo, nextProfile)
        val undoEntry = when {
            nextProfile == start -> sessionUndoEntry
            startSlot != null -> LayoutStore.UndoEntry(startSlot)
            else -> undoTarget?.let { LayoutStore.UndoEntry(LayoutStore.StoredSlot(FleetDocument(base = it))) }
        }
        busy = true
        io.execute {
            val result = runCatching {
                val saveResult = if (nextProfile == start && startSlot != null) {
                    store.saveSlot(expected, startSlot, sessionUndoEntry)
                } else {
                    store.saveAppearanceWithUndo(expected, nextAppearance, undoEntry)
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
                            currentDocument = latest.activeSlot.document
                            currentOverride = latest.activeSlot.override
                            currentIdentity = latest.identity
                            renderMenu()
                            status.text = statusWithSaveTarget(announcement, latest)
                        }
                        LayoutStore.Result.CHANGED -> {
                            sessionStart = latest.active
                            sessionStartSlot = latest.activeSlot
                            sessionUndo = latest.undo
                            sessionUndoEntry = latest.undoEntry
                            currentProfile = latest.active
                            currentUndo = latest.undo
                            currentDocument = latest.activeSlot.document
                            currentOverride = latest.activeSlot.override
                            currentIdentity = latest.identity
                            renderMenu()
                            status.text = "Profile changed elsewhere. Updated view."
                        }
                        LayoutStore.Result.FAILED -> {
                            status.text = "Profile error: Could not save appearance."
                        }
                    }
                }.onFailure {
                    status.text = "Profile error: ${it.localizedMessage ?: "Could not save appearance."}"
                }
                drainPendingLanImport()
            }
        }
    }

    private fun openDefaultHomeSetup() {
        val result = when {
            currentHomeSnapshot.roleState == HomeRoleState.UNHELD ->
                NativeHomeLauncher.launch(this, NativeSetupTarget.ROLE_REQUEST, REQ_ROLE_HOME, REQ_HOME_SETTINGS)
            currentHomeSnapshot.homeSettingsAvailable ->
                NativeHomeLauncher.launch(this, NativeSetupTarget.HOME_SETTINGS, REQ_ROLE_HOME, REQ_HOME_SETTINGS)
            else -> NativeHomeLauncher.LaunchResult.FAILED_HOME_SETTINGS
        }
        if (result == NativeHomeLauncher.LaunchResult.FAILED_BOTH ||
            result == NativeHomeLauncher.LaunchResult.FAILED_HOME_SETTINGS) {
            status.setText(R.string.profile_default_home_guidance)
            NativeHomeLauncher.launchDeviceSettings(this)
        }
    }

    private fun reopenHomeSetupOnHome() {
        setResult(RESULT_OK, Intent().putExtra(EXTRA_REOPEN_HOME_SETUP, true))
        finish()
    }

    private fun undoChange() = runIo("Restoring layout…", {
        val restored = store.undo()
        restored to if (restored) null else store.state()
    }) { (restored, state) ->
        if (restored) {
            finish()
        } else {
            state?.let {
                syncSession(it)
                renderMenu()
            }
            status.text = "Could not restore the previous layout."
        }
    }

    private fun pick(export: Boolean) {
        val action = if (export) Intent.ACTION_CREATE_DOCUMENT else Intent.ACTION_OPEN_DOCUMENT
        val intent = Intent(action).addCategory(Intent.CATEGORY_OPENABLE)
        intent.type = if (export) "application/json" else "*/*"
        if (export) intent.putExtra(Intent.EXTRA_TITLE, "mirror-layout.json")
        try {
            startActivityForResult(intent, if (export) 1 else 2)
        } catch (_: ActivityNotFoundException) {
            pickerUnavailable()
        } catch (_: SecurityException) {
            pickerUnavailable()
        }
    }

    private fun pickerUnavailable() {
        status.setText(R.string.profile_picker_unavailable)
    }

    private fun openLanTransfer(initialTab: String? = null) {
        pendingLanTransferTab = initialTab
        if (Build.VERSION.SDK_INT >= 37 &&
            checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.ACCESS_LOCAL_NETWORK), REQ_LOCAL_NETWORK_TRANSFER)
            return
        }
        launchLanTransferDialog(initialTab)
    }

    private fun launchLanTransferDialog(initialTab: String? = null) {
        if (isFinishing || isDestroyed || busy) return
        stopLanTransfer()
        val syncHandler = createProfileSyncLanHandler()
        val openingEditor = beginPhoneEditorSession()
        val dialog = LanTransferDialog(
            activity = this,
            appearance = currentProfile.appearance,
            enableDebugLoopbackBridge = debugTransfer,
            io = io,
            exportProfile = ::exportCurrentProfileBytes,
            parseProfile = { bytes -> LayoutProfile.read(ByteArrayInputStream(bytes)) },
            editorModel = { openingEditor.value.model },
            onProfileReceived = { imported, fromEditor ->
                lanTransferDialog = null
                syncCoordinator.setPhoneEditorListening(false)
                if (!isFinishing && !isDestroyed) {
                    handleLanProfileReceived(imported, fromEditor, openingEditor.takeIf { it.isInitialized() }?.value?.baseline)
                }
            },
            onClosed = { handoff ->
                lanTransferDialog = null
                syncCoordinator.setPhoneEditorListening(false)
                if (!handoff && !isFinishing && !isDestroyed && !busy) {
                    refreshStateQuietly()
                    rows[focusedRowId]?.card?.requestFocus()
                }
            },
            initialTab = initialTab,
            profileSyncHandler = syncHandler,
            onProfileSyncReceived = { pending ->
                lanTransferDialog = null
                syncCoordinator.setPhoneEditorListening(false)
                if (isFinishing || isDestroyed) {
                    pending.wipe()
                } else {
                    handleLanProfileSyncReceived(pending)
                }
            },
            uploadThumbnail = { bytes ->
                val webp = ThumbnailDecoder.normalizeToWebp(bytes)
                val state = runCatching { store.state() }.getOrNull()
                val pinnedLocalIds = buildSet {
                    state?.active?.thumbnails?.values?.forEach { spec ->
                        (ThumbnailRules.parseSource(spec.source) as? ThumbnailSource.LocalAsset)?.let { add(it.id) }
                    }
                    state?.undo?.thumbnails?.values?.forEach { spec ->
                        (ThumbnailRules.parseSource(spec.source) as? ThumbnailSource.LocalAsset)?.let { add(it.id) }
                    }
                }
                ThumbnailCache.get(this).putLocal(webp, pinnedLocalIds)
            },
            readThumbnail = { id ->
                ThumbnailCache.get(this).readLocal(id)
            },
        )
        lanTransferDialog = dialog
        syncCoordinator.setPhoneEditorListening(true)
        dialog.show()
    }

    private fun createProfileSyncLanHandler(): ProfileSyncLanHandler = ProfileSyncLanHandler(
        readSnapshot = { syncCoordinator.readSnapshot() },
        readProtection = { secretBox.protectionLevel() },
        readSecret = { scope -> secretBox.read(scope) },
        readLayoutState = { store.state() },
        fetchRemote = { source, secret -> syncCoordinator.fetchOnce(source, secret) },
        evaluateDiff = ::evaluateSyncTestDiff,
        triggerSyncNow = { syncCoordinator.syncNowForPhone() },
        performDisconnect = { keepChanges -> syncCoordinator.disconnect(keepOverrides = keepChanges) },
        hasLocalNetworkPermission = {
            Build.VERSION.SDK_INT < 37 ||
                checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED
        },
        allowDebugLoopback = debugTransfer,
    )

    private fun evaluateSyncTestDiff(imported: ProfileImport, tvName: String?): SyncTestDiff {
        val state = store.state()
        val current = state.active
        val testIdentity = state.identity.copy(tvName = tvName)
        val catalog = readCatalog(current, artwork = false, inputSource = tvInputDataSource).all
        val keys = current.resolvedKeys(catalog)
        val orderedBefore = catalog.orderedBy(current, keys)
        // The phone tests the requested identity with all local overrides still in effect.
        val proposal = ProfileProposal.remote(
            imported, state.activeSlot.document, testIdentity, state.activeSlot.override,
            orderedBefore.map { it.key }, catalog.catalogEntries(),
        )
        val comparison = compareProfiles(current, proposal, catalog, orderedBefore, keys).comparison
        return SyncTestDiff(ProfileReviewText(comparison).changeLines(), comparison.unavailableCount)
    }

    private fun stopLanTransfer() {
        lanTransferDialog?.stopAndDismiss()
        lanTransferDialog = null
        syncCoordinator.setPhoneEditorListening(false)
    }

    internal fun handleLanProfileReceived(
        imported: ProfileImport,
        fromEditor: Boolean = false,
        openingEditor: PhoneEditorBaseline? = null,
    ) {
        val target = ReviewTarget.Import(imported, fromEditor, openingEditor.takeIf { fromEditor })
        if (busy) {
            pendingLanImport = target
        } else {
            review(target)
        }
    }

    internal fun handleLanProfileSyncReceived(pending: PendingProfileSyncSave) {
        if (busy) {
            pendingLanSyncSave?.wipe()
            pendingLanSyncSave = pending
            return
        }
        prepareSyncConnectPreview(pending)
    }

    private fun prepareSyncConnectPreview(pending: PendingProfileSyncSave) {
        activePendingSyncSave?.takeIf { it !== pending }?.wipe()
        activePendingSyncSave = pending
        runIo("Checking sync source…", {
            val version = syncCoordinator.connectionVersion()
            val existing = syncConfigStore.load()
            val fetchSecret = when (pending.credentialAction) {
                LanCredentialAction.REPLACE -> pending.copySecret()
                LanCredentialAction.CLEAR -> null
                LanCredentialAction.KEEP -> {
                    val scope = pending.source.credentialScope()
                    if (existing.credential.state == StoredCredentialState.STORED &&
                        existing.source?.credentialScope() == scope
                    ) {
                        (secretBox.read(scope) as? SecretBox.ReadResult.Found)?.secret
                    } else {
                        null
                    }
                }
            }
            val step = try {
                syncCoordinator.fetchOnce(pending.source, fetchSecret)
            } finally {
                fetchSecret?.wipe()
            }
            val target = when (step) {
                is ProviderStep.Fetched -> {
                    val fingerprint = step.validators.blobId ?: GitBlob.sha1(step.bytes)
                    try {
                        val imported = LayoutProfile.read(ByteArrayInputStream(step.bytes))
                        ReviewTarget.SyncConnect(
                            pending = pending,
                            connectionVersion = version,
                            fetchedImport = imported,
                            fetchedFingerprint = fingerprint,
                            fetchedValidators = step.validators.copy(blobId = fingerprint),
                            fetchError = null,
                        )
                    } catch (error: Exception) {
                        ReviewTarget.SyncConnect(
                            pending = pending,
                            connectionVersion = version,
                            fetchedImport = null,
                            fetchedFingerprint = null,
                            fetchedValidators = null,
                            fetchError = LanTransferHtml.sanitizeError(error.message),
                        )
                    }
                }
                is ProviderStep.Failed -> ReviewTarget.SyncConnect(
                    pending = pending,
                    connectionVersion = version,
                    fetchedImport = null,
                    fetchedFingerprint = null,
                    fetchedValidators = null,
                    fetchError = ProfileSyncLanHandler.friendlyErrorOf(step.error),
                )
                is ProviderStep.NotModified -> ReviewTarget.SyncConnect(
                    pending = pending,
                    connectionVersion = version,
                    fetchedImport = null,
                    fetchedFingerprint = null,
                    fetchedValidators = null,
                    fetchError = null,
                )
                is ProviderStep.Request -> ReviewTarget.SyncConnect(
                    pending = pending,
                    connectionVersion = version,
                    fetchedImport = null,
                    fetchedFingerprint = null,
                    fetchedValidators = null,
                    fetchError = "Too many requests.",
                )
            }
            target to proposal(target)
        }) { (target, candidate) ->
            showReview(target, candidate)
        }
    }

    private fun drainPendingLanImport() {
        if (busy || isFinishing || isDestroyed) return
        val queuedSync = pendingLanSyncSave
        if (queuedSync != null) {
            pendingLanSyncSave = null
            prepareSyncConnectPreview(queuedSync)
            return
        }
        val queued = pendingLanImport ?: return
        pendingLanImport = null
        review(queued)
    }

    private fun exportCurrentProfileBytes(): ByteArray {
        val doc = store.activeDocument()
        return if (doc.hasFleetFields) {
            LayoutProfile.encode(doc)
        } else {
            transferBytes(doc.base, installedTargets(doc.base))
        }
    }

    private fun installedTargets(profile: HomeProfile): List<Target> =
        readCatalog(profile, artwork = false, inputSource = tvInputDataSource).all.orderedBy(profile)

    private fun transferBytes(profile: HomeProfile, installed: List<Target>): ByteArray {
        if (profile.sections.isNotEmpty()) {
            return LayoutProfile.encode(profile)
        }
        val keys = profile.resolvedKeys(installed)
        return LayoutProfile.encode(profile.copy(order = profile.effectiveOrder(installed.map { it.key }, keys)))
    }

    /** One opening model per transfer, including reloads and phones joining the same session. */
    internal fun beginPhoneEditorSession(): Lazy<PhoneEditorSession> {
        val carried = phoneDraft
        return lazy {
            val layout = store.state()
            val installed = installedTargets(layout.active)
            val baseline = PhoneEditorBaseline(layout, editorEntries(installed))
            val recoveredDraft = carried?.let {
                if (it.baseline.matches(layout, baseline.entries)) {
                    EditorCarried(it.json, tvChanged = false)
                } else {
                    runOnUiThread { if (phoneDraft === it) phoneDraft = null }
                    EditorCarried(null, tvChanged = true)
                }
            }
            PhoneEditorSession(
                baseline,
                EditorModel(
                    entries = baseline.entries,
                    baseJson = transferBytes(layout.active, installed).toString(Charsets.UTF_8),
                    palettes = editorPalettes(),
                    carried = recoveredDraft,
                ),
            )
        }
    }

    private fun editorEntries(installed: List<Target>): List<EditorEntry> = installed.map { target ->
        EditorEntry(
            id = target.key,
            name = target.label,
            tvName = target.defaultLabel,
            kind = when {
                target.kind == TargetKind.TV_INPUT -> EditorEntryKind.INPUT
                target.isStandardApp -> EditorEntryKind.STANDARD
                else -> EditorEntryKind.APP
            },
            badge = target.inputBadge?.code,
        )
    }

    private fun editorPalettes(): Map<String, WebThemeTokens> = buildMap {
        for (theme in HomeTheme.entries) {
            for (mode in HomeColorMode.entries) {
                val appearance = HomeAppearance(theme = theme, colorMode = mode)
                put("${theme.value}-${mode.value}", HomePalette.of(appearance).toWebThemeTokens(appearance))
            }
        }
    }

    @Deprecated("Platform activity result callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        handlePickerResult(requestCode, resultCode, data)
    }

    internal fun handlePickerResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == REQ_ROLE_HOME || requestCode == REQ_HOME_SETTINGS) {
            return
        }
        val uri = data?.data ?: return
        if (resultCode != RESULT_OK) return
        if (uri.scheme != "content") {
            val message = "Select a document from a local file provider."
            pendingStatusMessage = message
            status.text = message
            return
        }
        if (requestCode == 1) export(uri) else if (requestCode == 2) load(uri)
    }

    private fun <T> runIo(message: String, action: () -> T, done: (T) -> Unit) {
        if (busy) return
        busy = true
        status.text = message
        io.execute {
            val result = runCatching(action)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                busy = false
                result.onSuccess(done).onFailure {
                    status.text = "Profile error: ${it.localizedMessage ?: "Could not read or write the file."}"
                }
                drainPendingLanImport()
            }
        }
    }

    private fun export(uri: Uri?) = runIo("Exporting profile…", {
        val bytes = exportCurrentProfileBytes()
        if (uri == null) {
            val file = AtomicFile(File(filesDir, "layout-export.json"))
            val stream = file.startWrite()
            try {
                stream.write(bytes)
                file.finishWrite(stream)
            } catch (e: IOException) {
                file.failWrite(stream)
                throw e
            }
        } else {
            val stream = contentResolver.openOutputStream(uri, "wt") ?: throw IOException("Cannot open document.")
            stream.use { it.write(bytes) }
        }
    }) {
        status.text = if (uri == null) "Exported layout-export.json" else "Exported layout profile"
    }

    private fun load(uri: Uri?) = runIo("Reading profile…", {
        val stream = if (uri == null) File(filesDir, "layout-import.json").inputStream()
            else contentResolver.openInputStream(uri) ?: throw IOException("Cannot open document.")
        val imported = stream.use(LayoutProfile::read)
        val target = ReviewTarget.Import(imported)
        target to proposal(target)
    }) { (target, candidate) -> showReview(target, candidate) }

    private fun review(target: ReviewTarget) = runIo("Preparing preview…", { proposal(target) }) {
        showReview(target, it)
    }

    private fun proposal(target: ReviewTarget): Proposal {
        val state = store.state()
        val current = state.active
        val currentDoc = state.activeSlot.document
        val currentId = state.identity
        val catalog = readCatalog(current, artwork = true, inputSource = tvInputDataSource).all
        // A `pkg:` key resolves the same way in either profile; only the installed catalog matters.
        val keys = current.resolvedKeys(catalog)
        val orderedBefore = catalog.orderedBy(current, keys)
        val installedIds = orderedBefore.map { it.key }
        val proposal: ProfileProposal
        val fleetHeader: List<String>
        when (target) {
            is ReviewTarget.Import -> {
                proposal = ProfileProposal.localImport(target.imported, target.fromEditor, current, currentId, installedIds, keys)
                fleetHeader = if (proposal.phonePatch != null) {
                    FleetProfile.phoneEditReviewHeader(
                        currentDoc,
                        currentId,
                        syncActive = syncConfigStore.load().enabled,
                    )
                } else {
                    FleetProfile.reviewHeader(currentDoc, proposal.document, currentId)
                }
            }
            ReviewTarget.Reset -> {
                val document = FleetDocument()
                proposal = ProfileProposal(document, document.base)
                fleetHeader = emptyList()
            }
            is ReviewTarget.TvNameChange -> {
                val nextIdentity = currentId.copy(tvName = target.newTvName)
                proposal = ProfileProposal(currentDoc, state.activeSlot.effective(nextIdentity))
                val oldLabel = currentId.tvName ?: getString(R.string.profile_this_tv_unset)
                val newLabel = target.newTvName ?: getString(R.string.profile_this_tv_unset)
                fleetHeader = listOf("This TV name: $oldLabel -> $newLabel") +
                    FleetProfile.reviewHeader(currentDoc, currentDoc, nextIdentity)
            }
            is ReviewTarget.SyncStaged -> {
                val nonConflicting = ProfileSyncReconciler.dropKeys(
                    state.activeSlot.override,
                    target.staged.conflicts,
                    target.staged.conflictingItemKeys,
                )
                proposal = ProfileProposal.remote(
                    target.imported, currentDoc, currentId, nonConflicting, installedIds, catalog.catalogEntries(),
                )
                fleetHeader = buildList {
                    addAll(
                        ProfileSyncReconciler.reviewHeader(
                            providerLabel = target.providerName,
                            fingerprint = target.staged.fingerprint,
                            currentDoc = currentDoc,
                            proposedDoc = proposal.document,
                            identity = currentId,
                        ),
                    )
                    if (target.staged.conflicts.isNotEmpty()) {
                        add(
                            getString(
                                R.string.profile_sync_conflicts_note,
                                ProfileSyncReconciler.summarizeKeys(target.staged.conflicts),
                            ),
                        )
                    }
                    when (target.staged.reason) {
                        StageReason.FIRST_SYNC -> add(getString(R.string.profile_sync_stage_first_sync, target.sourceLabel))
                        StageReason.EMPTY_HOME -> add(getString(R.string.profile_sync_stage_empty_home))
                        StageReason.PANEL_SOURCES_CHANGED -> add(getString(R.string.profile_sync_stage_panels))
                        StageReason.THUMBNAIL_SOURCES_CHANGED -> add(getString(R.string.profile_sync_stage_thumbnails))
                        StageReason.CONFLICTING_OVERRIDES, StageReason.REVIEW_MODE -> Unit
                    }
                }
            }
            is ReviewTarget.SyncConnect -> {
                val nextTvName = if (target.pending.hasTvName) target.pending.tvName else currentId.tvName
                val nextIdentity = currentId.copy(tvName = nextTvName)
                val oldLabel = currentId.tvName ?: getString(R.string.profile_this_tv_unset)
                val newLabel = nextTvName ?: getString(R.string.profile_this_tv_unset)
                if (target.fetchedImport != null && target.fetchedFingerprint != null) {
                    proposal = ProfileProposal.remote(
                        target.fetchedImport, currentDoc, nextIdentity, state.activeSlot.override,
                        installedIds, catalog.catalogEntries(),
                    )
                    fleetHeader = buildList {
                        add(getString(R.string.profile_sync_connect_prompt, target.pending.source.label()))
                        if (nextTvName != currentId.tvName) {
                            add("This TV name: $oldLabel -> $newLabel")
                        }
                        addAll(
                            ProfileSyncReconciler.reviewHeader(
                                providerLabel = ProfileSyncCoordinator.providerShortName(target.pending.source),
                                fingerprint = target.fetchedFingerprint,
                                currentDoc = currentDoc,
                                proposedDoc = proposal.document,
                                identity = nextIdentity,
                            ),
                        )
                    }
                } else {
                    proposal = ProfileProposal(currentDoc, state.activeSlot.effective(nextIdentity))
                    fleetHeader = buildList {
                        add(getString(R.string.profile_sync_connect_prompt, target.pending.source.label()))
                        if (nextTvName != currentId.tvName) {
                            add("This TV name: $oldLabel -> $newLabel")
                        }
                        target.fetchError?.let {
                            add(getString(R.string.profile_sync_connect_fetch_failed, it))
                        }
                    }
                }
            }
        }
        val (comparison, afterVisible) = compareProfiles(current, proposal, catalog, orderedBefore, keys)
        return Proposal(
            comparison = comparison,
            after = afterVisible,
            installed = orderedBefore,
            proposal = proposal,
            fleetHeader = fleetHeader,
            phoneLayoutChanged = target is ReviewTarget.Import && target.fromEditor &&
                target.openingEditor?.matches(state, editorEntries(orderedBefore)) != true,
            currentTvName = currentId.tvName,
            unchangedSummary = if (target is ReviewTarget.TvNameChange) {
                "This TV name change does not alter the current TV layout."
            } else {
                "This file matches the current TV layout."
            },
        )
    }

    private fun showReview(
        target: ReviewTarget,
        candidate: Proposal,
        changed: Boolean = false,
        saveFailed: Boolean = false,
    ) {
        if (candidate.phoneLayoutChanged) {
            phoneDraft = null
            focusedRowId = ROW_LAN_TRANSFER
            status.setText(R.string.profile_phone_layout_changed)
            refreshStateQuietly()
            return
        }
        status.setText(R.string.profile_idle_hint)
        val fromPhone = isFromPhone(target)
        val openingEditor = (target as? ReviewTarget.Import)?.openingEditor
        val stagedTarget = target as? ReviewTarget.SyncStaged
        val connectTarget = target as? ReviewTarget.SyncConnect
        val hasConflicts = stagedTarget != null && stagedTarget.staged.conflicts.isNotEmpty()
        val builder = AlertDialog.Builder(this)
            .setTitle(when {
                saveFailed -> "Could not save. Review and retry."
                changed -> "Apps or profile changed. Review again."
                connectTarget != null -> getString(R.string.profile_sync_connect_title)
                else -> "Preview layout"
            })
            .setView(reviewBody(candidate, fromPhone, includeInlineHomePreview = hasConflicts))
        if (stagedTarget != null && hasConflicts) {
            builder
                .setNegativeButton(R.string.profile_sync_choice_not_now) { _, _ ->
                    applyStagedChoice(stagedTarget, candidate, ConflictChoice.NOT_NOW)
                }
                .setNeutralButton(R.string.profile_sync_choice_keep_mine) { _, _ ->
                    applyStagedChoice(stagedTarget, candidate, ConflictChoice.KEEP_MY_CHANGES)
                }
                .setPositiveButton(R.string.profile_sync_choice_use_repo) { _, _ ->
                    applyStagedChoice(stagedTarget, candidate, ConflictChoice.USE_REPO_VERSION)
                }
        } else if (stagedTarget != null) {
            builder
                .setNegativeButton(R.string.profile_sync_choice_not_now) { _, _ ->
                    applyStagedChoice(stagedTarget, candidate, ConflictChoice.NOT_NOW)
                }
                .setNeutralButton("See on Home", null)
                .setPositiveButton("Apply") { _, _ ->
                    applyStagedChoice(stagedTarget, candidate, ConflictChoice.USE_REPO_VERSION)
                }
        } else if (connectTarget != null) {
            builder
                .setNegativeButton("Cancel") { _, _ -> cancelSyncConnect(connectTarget) }
                .setOnCancelListener { cancelSyncConnect(connectTarget) }
                .setNeutralButton("See on Home", null)
                .setPositiveButton("Apply") { _, _ -> applySyncConnect(connectTarget, candidate) }
        } else {
            builder
                .setNegativeButton("Cancel") { _, _ -> openingEditor?.let { keepPhoneDraft(it, candidate) } }
                .setOnCancelListener { openingEditor?.let { keepPhoneDraft(it, candidate) } }
                .setNeutralButton("See on Home", null)
                .setPositiveButton("Apply") { _, _ -> apply(target, candidate) }
        }
        val dialog = builder.create()
        reviewDialog = dialog
        syncCoordinator.setPreviewOpen(true)
        dialog.setOnDismissListener {
            reviewDialog = null
            inlineSeeOnHomeButton = null
            syncCoordinator.setPreviewOpen(false)
            if (!isFinishing && !isDestroyed && !busy) {
                rows[focusedRowId]?.card?.requestFocus()
            }
        }
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus()
        if (!hasConflicts) {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { showHome(candidate) }
        }
    }

    private fun isFromPhone(target: ReviewTarget): Boolean =
        target is ReviewTarget.Import && target.fromEditor

    private fun keepPhoneDraft(baseline: PhoneEditorBaseline, candidate: Proposal) {
        // Keep the whole document the phone sent, fleet fields included, for the next editor session.
        phoneDraft = PhoneDraft(baseline, LayoutProfile.encode(candidate.proposedDocument).toString(Charsets.UTF_8))
        focusedRowId = ROW_LAN_TRANSFER
        status.setText(R.string.profile_phone_edits_kept)
        decorateRows()
    }

    private fun reviewBody(
        candidate: Proposal,
        fromPhone: Boolean,
        includeInlineHomePreview: Boolean = false,
    ): LinearLayout {
        val message = TextView(this).apply {
            textSize = 16f
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val scroll = ScrollView(this).apply { addView(message) }
        val padding = dp(24)
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, 0, padding, 0)
        }
        if (fromPhone) {
            body.addView(TextView(this).apply {
                setText(R.string.profile_review_from_phone)
                textSize = 16f
                setTypeface(null, Typeface.BOLD)
                setPadding(0, 0, 0, dp(8))
            })
        }
        inlineSeeOnHomeButton = null
        if (includeInlineHomePreview) {
            val previewButton = Button(this).apply {
                text = "See on Home"
                setOnClickListener { showHome(candidate) }
            }
            inlineSeeOnHomeButton = previewButton
            body.addView(
                previewButton,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = dp(6) },
            )
        }
        if (candidate.pageCount == 1) {
            message.text = candidate.description(0)
            body.addView(scroll)
            return body
        }

        val paging = LinearLayout(this)
        val previous = Button(this).apply { text = "Previous page" }
        val next = Button(this).apply { text = "Next page" }
        var page = 0
        fun showPage() {
            message.text = getString(R.string.home_pages, page + 1, candidate.pageCount) +
                "\n" + candidate.description(page)
            scroll.scrollTo(0, 0)
            previous.isEnabled = page > 0
            next.isEnabled = page < candidate.pageCount - 1
            if (page == 0 && previous.hasFocus()) next.requestFocus()
            if (page == candidate.pageCount - 1 && next.hasFocus()) previous.requestFocus()
        }
        previous.setOnClickListener { page--; showPage() }
        next.setOnClickListener { page++; showPage() }
        paging.addView(previous)
        paging.addView(next)
        body.addView(paging)
        body.addView(scroll)
        showPage()
        return body
    }

    private fun apply(target: ReviewTarget, candidate: Proposal) = runIo("Saving profile…", {
        val latest = proposal(target)
        val result = if (latest.phoneLayoutChanged || !candidate.matches(latest)) {
            LayoutStore.Result.CHANGED
        } else {
            when (target) {
                is ReviewTarget.Import -> latest.phonePatch?.let {
                    store.applyPatch(latest.current, it, expectedLayout = target.openingEditor?.layout)
                } ?: store.applyDocument(latest.current, latest.proposedDocument, expectedLayout = target.openingEditor?.layout)
                ReviewTarget.Reset -> store.applyDocument(latest.current, FleetDocument())
                is ReviewTarget.TvNameChange -> store.applyTvName(latest.current, latest.currentTvName, target.newTvName)
                is ReviewTarget.SyncStaged, is ReviewTarget.SyncConnect -> LayoutStore.Result.FAILED
            }
        }
        Triple(result, latest, store.state())
    }) { (result, latest, state) ->
        when (result) {
            LayoutStore.Result.SAVED -> {
                if (isFromPhone(target)) {
                    phoneDraft = null
                    // The application context keeps the message up after this screen closes onto Home.
                    Toast.makeText(applicationContext, R.string.profile_applied_from_phone, Toast.LENGTH_LONG).show()
                }
                if (latest.proposed.usesLocalNetwork() && android.os.Build.VERSION.SDK_INT >= 37 &&
                    checkSelfPermission(android.Manifest.permission.ACCESS_LOCAL_NETWORK) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    syncSession(state)
                    renderMenu()
                    requestPermissions(arrayOf(android.Manifest.permission.ACCESS_LOCAL_NETWORK), 37)
                } else finish()
            }
            LayoutStore.Result.CHANGED -> {
                syncSession(state)
                renderMenu()
                reviewAfterChange(target, latest)
            }
            LayoutStore.Result.FAILED -> {
                syncSession(state)
                renderMenu()
                showReview(target, latest, saveFailed = true)
            }
        }
    }

    private fun applyStagedChoice(
        target: ReviewTarget.SyncStaged,
        candidate: Proposal,
        choice: ConflictChoice,
    ) = runIo(
        if (choice == ConflictChoice.NOT_NOW) "Skipping update…" else "Applying synced profile…",
        {
            val latest = proposal(target)
            val result = if (!candidate.matches(latest)) {
                LayoutStore.Result.CHANGED
            } else {
                syncCoordinator.applyStagedChoice(
                    expectedActiveSlot = target.review.activeSlot,
                    review = target.review,
                    remoteDoc = latest.proposedDocument,
                    choice = choice,
                )
            }
            Triple(result, latest, store.state() to loadSyncBundle())
        },
    ) { (result, latest, stateAndSync) ->
        val (state, syncBundle) = stateAndSync
        syncSession(state)
        currentSync = syncBundle.first
        currentStagedDocument = syncBundle.second
        when (result) {
            LayoutStore.Result.SAVED -> {
                if (choice == ConflictChoice.NOT_NOW) {
                    focusedRowId = ROW_SYNC_NOW
                    renderMenu()
                    status.setText(R.string.profile_sync_dismissed)
                } else if (state.active.usesLocalNetwork() && Build.VERSION.SDK_INT >= 37 &&
                    checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED
                ) {
                    renderMenu()
                    requestPermissions(arrayOf(Manifest.permission.ACCESS_LOCAL_NETWORK), 37)
                } else {
                    finish()
                }
            }
            LayoutStore.Result.CHANGED -> {
                renderMenu()
                status.setText(R.string.profile_sync_staged_changed)
            }
            LayoutStore.Result.FAILED -> {
                renderMenu()
                showReview(target, latest, saveFailed = true)
            }
        }
    }

    private fun cancelSyncConnect(target: ReviewTarget.SyncConnect) {
        target.pending.wipe()
        if (activePendingSyncSave === target.pending) activePendingSyncSave = null
        status.setText(R.string.profile_sync_connect_cancelled)
    }

    private fun applySyncConnect(target: ReviewTarget.SyncConnect, candidate: Proposal) = runIo("Connecting Profile Sync…", {
        val latest = proposal(target)
        if (!candidate.matches(latest)) {
            return@runIo Triple(SyncConnectOutcome.CHANGED, latest, store.state() to loadSyncBundle())
        }
        val outcome = syncCoordinator.changeConfiguration(target.connectionVersion) {
            val pending = target.pending
            val now = System.currentTimeMillis()
            val previousConfig = syncConfigStore.load()
            val stateBefore = store.state()
            val oldTvName = stateBefore.identity.tvName
            val fetchedFingerprint = target.fetchedFingerprint
            val hasFetched = target.fetchedImport != null && fetchedFingerprint != null

            SyncConnectCommitter.commit(
                pending = pending,
                previousConfig = previousConfig,
                oldTvName = oldTvName,
                nowMs = now,
                readSecret = secretBox::read,
                saveSecret = secretBox::save,
                clearSecret = secretBox::clear,
                saveConfig = syncConfigStore::save,
                setTvName = identityPrefs::setTvName,
                hasFetchedProfile = hasFetched,
                applyLayout = { nextTvName, tvNameChanged ->
                    if (hasFetched && fetchedFingerprint != null) {
                        val nextIdentity = stateBefore.identity.copy(tvName = nextTvName)
                        val remoteResolved = FleetProfile.resolve(latest.proposedDocument, nextIdentity)
                        val nextOverride = FleetProfile.prune(stateBefore.activeSlot.override, remoteResolved)
                        val nextTick = SyncBackoff.afterSuccess(pending.intervalMinutes, now)
                        val appliedStatus = ProfileSyncStatus(
                            state = if (pending.enabled) SyncStatusState.UP_TO_DATE else SyncStatusState.DISABLED,
                            at = now,
                            lastSuccessAt = now,
                            nextAttemptAt = nextTick,
                            fingerprintShort = GitBlob.short(fetchedFingerprint),
                        )
                        store.applyRemote(
                            expectedActiveSlot = stateBefore.activeSlot,
                            remoteDoc = latest.proposedDocument,
                            nextOverride = nextOverride,
                            ledger = AppliedRemote(
                                fingerprint = fetchedFingerprint,
                                at = now,
                                sourceIdentity = pending.source.identity(),
                            ),
                            status = appliedStatus,
                            clearStaged = true,
                            restoreTvName = tvNameChanged,
                            previousTvName = oldTvName,
                        )
                    } else {
                        if (tvNameChanged) {
                            store.applyTvName(latest.current, oldTvName, nextTvName)
                        } else {
                            LayoutStore.Result.SAVED
                        }
                    }
                },
                onCommitSucceeded = {
                    if (hasFetched && fetchedFingerprint != null) {
                        store.saveValidators(
                            pending.source.identity(),
                            target.fetchedValidators ?: Validators(blobId = fetchedFingerprint),
                        )
                        syncConfigStore.clearStaged()
                    } else {
                        syncConfigStore.clearStaged()
                        store.clearSyncLedger()
                        store.saveSyncStatus(
                            ProfileSyncStatus(
                                state = if (pending.enabled) SyncStatusState.OFFLINE else SyncStatusState.DISABLED,
                                at = now,
                            ),
                        )
                    }
                },
            )
        }
        Triple(outcome, latest, store.state() to loadSyncBundle())
    }) { (outcome, latest, stateAndSync) ->
        val (state, syncBundle) = stateAndSync
        syncSession(state)
        currentSync = syncBundle.first
        currentStagedDocument = syncBundle.second
        when (outcome) {
            null -> {
                target.pending.wipe()
                if (activePendingSyncSave === target.pending) activePendingSyncSave = null
                renderMenu()
                status.setText(R.string.profile_sync_settings_retry)
            }
            SyncConnectOutcome.SAVED -> {
                target.pending.wipe()
                if (activePendingSyncSave === target.pending) activePendingSyncSave = null
                val needsLanPerm = Build.VERSION.SDK_INT >= 37 &&
                    checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED &&
                    (state.active.usesLocalNetwork() || ProfileSyncCoordinator.requiresLocalNetworkPermission(target.pending.source))
                if (target.fetchedImport != null) {
                    Toast.makeText(applicationContext, R.string.profile_sync_connect_applied, Toast.LENGTH_LONG).show()
                    if (needsLanPerm) {
                        renderMenu()
                        requestPermissions(arrayOf(Manifest.permission.ACCESS_LOCAL_NETWORK), 37)
                    } else {
                        finish()
                    }
                } else {
                    focusedRowId = ROW_SYNC_SOURCE
                    renderMenu()
                    status.text = getString(R.string.profile_sync_connect_saved_offline, target.pending.source.label())
                    if (needsLanPerm) {
                        requestPermissions(arrayOf(Manifest.permission.ACCESS_LOCAL_NETWORK), REQ_LOCAL_NETWORK_SYNC)
                    }
                }
            }
            SyncConnectOutcome.KEYSTORE_FAILED -> {
                target.pending.wipe()
                if (activePendingSyncSave === target.pending) activePendingSyncSave = null
                renderMenu()
                status.setText(R.string.profile_sync_token_keystore_failed)
            }
            SyncConnectOutcome.CHANGED -> {
                renderMenu()
                reviewAfterChange(target, latest)
            }
            SyncConnectOutcome.FAILED -> {
                renderMenu()
                showReview(target, latest, saveFailed = true)
            }
        }
    }

    private fun reviewAfterChange(target: ReviewTarget, previous: Proposal) =
        runIo("Refreshing preview…", { proposal(target) }) { current ->
            showReview(target, if (previous.matches(current)) previous else current, changed = true)
        }

    private fun showHome(candidate: Proposal) {
        val dialog = Dialog(this, android.R.style.Theme_Material_NoActionBar)
        val home = HomeView(this)
        val proposed = candidate.proposed
        val appearance = AppearanceSchedule.evaluate(proposed, ZonedDateTime.now()).appearance(proposed.appearance)
        val pageLayout = HomeSections.buildPages(candidate.proposed, candidate.after, Target::key, candidate.keys)
        val orderedAfter = pageLayout.visibleItems
        val nav = HomeNavigation(pageLayout.pages, appearance.layout, appearance.railPosition)
        val installedCount = candidate.installed.size
        val hiddenInstalledCount = candidate.installed.count {
            !candidate.proposed.isDefaultHidden(it) &&
                !candidate.proposed.isVisible(it.key, defaultHidden = false, keys = candidate.keys)
        }
        val thumbCache = ThumbnailCache.get(this)
        val syncSourceId = currentSync.config.source?.identity()
        var lastApp = 0
        var page = 0
        fun show(index: Int) {
            if (index >= 0) page = HomeSections.pageIndexOf(pageLayout.pages, index)
            val currentPage = pageLayout.pages.getOrNull(page)
            val pageApps = if (currentPage != null) {
                orderedAfter.subList(currentPage.startIndex, currentPage.endIndexExclusive.coerceAtMost(orderedAfter.size))
            } else {
                emptyList()
            }
            val sectionShowLabels = currentPage?.sectionShowLabels
            home.show(
                apps = orderedAfter,
                appearance = appearance,
                page = page,
                selected = index,
                isMoving = false,
                message = "Preview only. Press Back to return to review.",
                preview = true,
                panels = candidate.proposed.panels,
                installedCount = installedCount,
                hiddenInstalledCount = hiddenInstalledCount,
                header = candidate.proposed.header,
                isTransientMessage = true,
                pageTitle = currentPage?.headerText,
                pageApps = pageApps,
                pageStartIndex = currentPage?.startIndex ?: 0,
                totalPagesOverride = pageLayout.pages.size.coerceAtLeast(1),
                showLabelFor = { target -> candidate.proposed.effectiveShowLabel(target.key, sectionShowLabels, candidate.keys) },
                thumbnailFor = { target -> candidate.proposed.effectiveThumbnail(target.key, candidate.keys) },
                thumbnailCache = thumbCache,
                syncSourceIdentity = syncSourceId,
            )
        }
        val initialFocus = when {
            orderedAfter.isNotEmpty() -> HomeSections.resolveStartFocus(
                candidate.proposed.startFocus,
                orderedAfter.map { it.key },
                pageLayout.pages,
                candidate.keys,
            ) ?: 0
            installedCount > 0 -> HomeNavigation.ALL_APPS
            else -> HomeNavigation.SETTINGS
        }
        show(initialFocus)
        dialog.setContentView(home)
        dialog.setOnKeyListener { _, key, event ->
            val direction = when (key) {
                KeyEvent.KEYCODE_DPAD_LEFT -> HomeDirection.LEFT
                KeyEvent.KEYCODE_DPAD_RIGHT -> HomeDirection.RIGHT
                KeyEvent.KEYCODE_DPAD_UP -> HomeDirection.UP
                KeyEvent.KEYCODE_DPAD_DOWN -> HomeDirection.DOWN
                else -> null
            }
            if (direction == null) false
            else {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    val to = nav.step(home.focusedIndex, lastApp, direction)
                    if (to >= 0) lastApp = to
                    if (to >= 0 && HomeSections.pageIndexOf(pageLayout.pages, to) != page) show(to)
                    else home.select(to)
                }
                true
            }
        }
        dialog.setOnDismissListener {
            homeDialog = null
            val returnTarget = inlineSeeOnHomeButton ?: reviewDialog?.getButton(AlertDialog.BUTTON_NEUTRAL)
            returnTarget?.requestFocus()
        }
        homeDialog = dialog
        dialog.show()
        dialog.window?.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        when (requestCode) {
            37 -> finish()
            REQ_LOCAL_NETWORK_TRANSFER -> {
                val tab = pendingLanTransferTab
                pendingLanTransferTab = null
                if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
                    launchLanTransferDialog(tab)
                } else {
                    val deniedMessage = getString(R.string.lan_transfer_permission_denied)
                    pendingStatusMessage = deniedMessage
                    focusedRowId = ROW_LAN_TRANSFER
                    status.text = deniedMessage
                    decorateRows()
                    rows[ROW_LAN_TRANSFER]?.card?.requestFocus()
                }
            }
            REQ_LOCAL_NETWORK_SYNC -> {
                if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
                    triggerSyncNow()
                } else {
                    val deniedMessage = getString(R.string.profile_sync_permission_denied)
                    pendingStatusMessage = deniedMessage
                    focusedRowId = ROW_SYNC_NOW
                    status.text = deniedMessage
                    decorateRows()
                    rows[ROW_SYNC_NOW]?.card?.requestFocus()
                }
            }
        }
    }

    override fun onDestroy() {
        stopLanTransfer()
        activePendingSyncSave?.wipe()
        activePendingSyncSave = null
        pendingLanSyncSave?.wipe()
        pendingLanSyncSave = null
        unregisterSyncListener?.invoke()
        unregisterSyncListener = null
        syncCoordinator.setProfileScreenResumed(false)
        syncCoordinator.setPreviewOpen(false)
        unregisterAlternateObserver?.invoke()
        unregisterAlternateObserver = null
        homeDialog?.dismiss()
        tvNameDialog?.dismiss()
        syncActionDialog?.dismiss()
        reviewDialog?.dismiss()
        inlineSeeOnHomeButton = null
        io.shutdown()
        super.onDestroy()
    }

    internal companion object {
        const val EXTRA_REOPEN_HOME_SETUP = "reopen_home_setup"
        const val EXTRA_ENTER_AMBIENT_REST = "enter_ambient_rest"
        const val EXTRA_AMBIENT_THEME = "ambient_theme"
        const val EXTRA_AMBIENT_IDLE_MINUTES = "ambient_idle_minutes"
        const val EXTRA_AMBIENT_SHOW_CLOCK = "ambient_show_clock"
        const val EXTRA_AMBIENT_SHOW_PANELS = "ambient_show_panels"
        private const val REQ_LOCAL_NETWORK_TRANSFER = 38
        private const val REQ_LOCAL_NETWORK_SYNC = 39
        private const val REQ_ROLE_HOME = 101
        private const val REQ_HOME_SETTINGS = 102
        private const val ROW_THEME = "theme"
        private const val ROW_MODE = "mode"
        private const val ROW_FONT = "font"
        private const val ROW_TILE_RADIUS = "tile_radius"
        private const val ROW_TILE_SHADOW = "tile_shadow"
        private const val ROW_TILE_LABELS = "tile_labels"
        private const val ROW_REST_NOW = "rest_now"
        private const val ROW_AMBIENT_TIMER = "ambient_timer"
        private const val ROW_AMBIENT_DISPLAY = "ambient_display"
        private const val ROW_EXPORT_TRANSFER = "export_transfer"
        private const val ROW_PREVIEW_TRANSFER = "preview_transfer"
        private const val ROW_LAN_TRANSFER = "lan_transfer"
        private const val ROW_EXPORT_PICKER = "export_picker"
        private const val ROW_PREVIEW_PICKER = "preview_picker"
        private const val ROW_UNDO = "undo"
        private const val ROW_RESET = "reset"
        private const val ROW_THIS_TV_NAME = "this_tv_name"
        private const val ROW_SYNC_SOURCE = "sync_source"
        private const val ROW_SYNC_NOW = "sync_now"
        private const val ROW_SYNC_REVIEW = "sync_review"
        private const val ROW_SYNC_UNSYNCED = "sync_unsynced"
        private const val ROW_SYNC_MODE = "sync_mode"
        private const val ROW_SYNC_INTERVAL = "sync_interval"
        private const val ROW_SYNC_PAUSE = "sync_pause"
        private const val ROW_SYNC_DISCONNECT = "sync_disconnect"
        private const val ROW_DEFAULT_HOME = "default_home"
    }
}

internal fun HomeProfile.usesLocalNetwork(): Boolean =
    panels.isNotEmpty() || thumbnails.values.any { ThumbnailRules.isLanThumbnailUrl(it.source) }
