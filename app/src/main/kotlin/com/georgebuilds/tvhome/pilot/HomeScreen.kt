package com.georgebuilds.tvhome.pilot

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Toast
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import com.georgebuilds.tvhome.core.AmbientConfig
import com.georgebuilds.tvhome.core.AmbientController
import com.georgebuilds.tvhome.core.AmbientDrift
import com.georgebuilds.tvhome.core.AmbientGuards
import com.georgebuilds.tvhome.core.AmbientState
import com.georgebuilds.tvhome.core.AppearanceSchedule
import com.georgebuilds.tvhome.core.FocusAnchor
import com.georgebuilds.tvhome.core.HomeAppearance
import com.georgebuilds.tvhome.core.HomeDirection
import com.georgebuilds.tvhome.core.HomeEmptyState
import com.georgebuilds.tvhome.core.HomeNavigation
import com.georgebuilds.tvhome.core.HomePageLayout
import com.georgebuilds.tvhome.core.HomeProfile
import com.georgebuilds.tvhome.core.HomeResolution
import com.georgebuilds.tvhome.core.HomeRoleState
import com.georgebuilds.tvhome.core.HomeSection
import com.georgebuilds.tvhome.core.HomeSections
import com.georgebuilds.tvhome.core.HomeSetupCard
import com.georgebuilds.tvhome.core.HomeSetupDecision
import com.georgebuilds.tvhome.core.HomeSetupInput
import com.georgebuilds.tvhome.core.HomeTheme
import com.georgebuilds.tvhome.core.HookPanel
import com.georgebuilds.tvhome.core.KeyAction
import com.georgebuilds.tvhome.core.KeyDisposition
import com.georgebuilds.tvhome.core.NativeSetupTarget
import com.georgebuilds.tvhome.core.ResolvedKeys
import com.georgebuilds.tvhome.core.ScheduleEvaluation
import com.georgebuilds.tvhome.core.ThumbnailRules
import com.georgebuilds.tvhome.core.ThumbnailSource
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.function.IntConsumer

class HomeScreen : Activity() {
    internal interface AmbientClock {
        fun elapsedRealtimeMs(): Long
        fun currentTimeMillis(): Long
    }

    internal interface AmbientScheduler {
        fun postDelayed(runnable: Runnable, delayMs: Long)
        fun removeCallbacks(runnable: Runnable)
    }

    private enum class ExternalAction {
        NONE,
        ROLE_REQUEST,
        HOME_SETTINGS,
        ALTERNATE_SETTINGS,
        DEVICE_SETTINGS,
        ALL_APPS,
        PROFILE,
    }

    private data class RefreshPayload(
        val scope: LayoutStore.PanelScope,
        val installed: List<Target>,
        val keys: ResolvedKeys,
        val hasInputs: Boolean,
        val homeSnapshot: HomeSnapshot,
        val alternateSnapshot: AlternateRouteSnapshot,
        val hideHomeSetup: Boolean,
        val syncRailHint: String?,
        val syncSourceIdentity: String?,
        val hasMissingThumbnails: Boolean,
        val wallpaperSelection: WallpaperSelection?,
        val wallpaperImage: WallpaperCache.Image?,
        val canFetchWallpaper: Boolean,
    )

    private lateinit var home: HomeView
    private lateinit var ambientView: AmbientGlanceView
    private val store by lazy { LayoutStore(this) }
    private val setupPrefs by lazy { HomeSetupPrefs(this) }
    private val syncCoordinator by lazy { ProfileSyncCoordinator.get(this) }
    private val thumbCache by lazy { ThumbnailCache.get(this) }
    private val wallpaperCache by lazy { WallpaperCache.get(this) }
    private val io = Executors.newSingleThreadExecutor()
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val ambientController = AmbientController()
    internal var ambientClock: AmbientClock = object : AmbientClock {
        override fun elapsedRealtimeMs(): Long = SystemClock.elapsedRealtime()
        override fun currentTimeMillis(): Long = System.currentTimeMillis()
    }
    internal var ambientScheduler: AmbientScheduler = object : AmbientScheduler {
        override fun postDelayed(runnable: Runnable, delayMs: Long) {
            mainHandler.postDelayed(runnable, delayMs)
        }

        override fun removeCallbacks(runnable: Runnable) {
            mainHandler.removeCallbacks(runnable)
        }
    }
    internal val isAmbientResting: Boolean get() = ambientController.isResting
    internal val ambientState: AmbientState get() = ambientController.state
    internal val ambientOverlay: AmbientGlanceView get() = ambientView
    private var pending: Future<*>? = null
    private var generation = 0
    private var resumed = false
    private var installedApps = emptyList<Target>()
    /** How the profile's keys, including `pkg:` targets, map onto [installedApps]. */
    private var installedKeys = ResolvedKeys.NONE
    private var apps = emptyList<Target>()
    internal val installedComponentIds get() = installedApps.map { it.key }
    internal val visibleComponentIds get() = apps.map { it.key }
    internal var homeSnapshotProvider: () -> HomeSnapshot = { probeHomeSnapshot() }
    internal var alternateSnapshotProvider: () -> AlternateRouteSnapshot = { readAlternateRoute(this) }
    internal var tvInputDataSource: TvInputDataSource = defaultTvInputDataSource(this)
        set(value) {
            field = value
            if (resumed && !isDestroyed) bindTvInputObserver()
        }
    private var panelSession: HomePanels? = null
    private var lastPanelScope: LayoutStore.PanelScope? = null
    private val latestPanels = mutableMapOf<String, PanelContent?>()
    private var pendingManualAmbientRest = false
    private var ambientRenderedBlackout: Boolean? = null
    private var timeReceiverRegistered = false
    private var active = HomeProfile()
    private var activeSyncSourceId: String? = null
    private data class WallpaperBinding(val selection: WallpaperSelection, val image: WallpaperCache.Image)
    private var wallpaperBinding: WallpaperBinding? = null
    internal var decodeWallpaper: (ByteArray) -> WallpaperBitmap? = WallpaperDecoder::decode
    internal fun homeWorkerBarrier() = io.submit {}
    private var boundWallpaper: WallpaperCache.Image? = null
    private var wallpaperDecoding = false
    private var requestedMissingWallpaper: WallpaperSelection? = null
    private var pageLayout = HomePageLayout<Target>(emptyList(), emptyList(), emptyMap())
    private var movingSections: List<HomeSection>? = null
    private var applyStartFocusOnNextRefresh = false
    private var pendingScheduleRefresh = false
    private var lastScheduleWindowId: String? = null
    private var hasHardwareInputs = false
    private var anchor = FocusAnchor(SETTINGS_KEY, 0)
    private var cardOrigin = FocusAnchor(SETTINGS_KEY, 0)
    private var lastAppAnchor = FocusAnchor(null, 0)
    private var page = 0
    private var message: Int? = R.string.home_loading
    private var beforeMove: List<Target>? = null
    private var saving = false
    private var press: Int? = null
    private var pressTarget: String? = null
    private var held = false
    private var unregisterBack: (() -> Unit)? = null
    private var unregisterAlternateObserver: (() -> Unit)? = null
    private var unregisterTvInputs: (() -> Unit)? = null
    private var unregisterSyncListener: (() -> Unit)? = null
    private var profileSyncHint: String? = null

    private val syncListener = object : ProfileSyncCoordinator.Listener {
        override fun onSyncStateChanged() {
            wallpaperBinding = null
            if (resumed && beforeMove == null && !saving && !isDestroyed) {
                refresh()
            }
        }

        override fun onRemoteAutoApplied(providerLabel: String) {
            if (resumed && !isDestroyed) {
                Toast.makeText(
                    applicationContext,
                    getString(R.string.home_sync_updated_toast, providerLabel),
                    Toast.LENGTH_LONG,
                ).show()
                if (beforeMove == null && !saving) refresh()
            }
        }
    }

    private var lastHomeSnapshot: HomeSnapshot? = null
    private var lastAlternateSnapshot = AlternateRouteSnapshot()
    private var hideHomeSetup = false
    private var dismissedThisVisit = false
    private var nativeSelectionAccepted = false
    private var nativeSettingsInconclusive = false
    private var roleLaunchFailed = false
    private var homeSettingsLaunchFailed = false
    private var alternateSettingsLaunchFailed = false
    private var alternateTimedOut = false
    private var manualPromptRequested = false
    private var pendingAction = ExternalAction.NONE
    private var pendingHomeSettingsReturnCheck = false
    private var skipMutationSeq = 0L
    private var alternateEventSeq = 0L
    private var setupCard: HomeSetupCard = HomeSetupCard.None
    internal val activeSetupCard get() = setupCard
    internal val hasActivePanelSession: Boolean get() = panelSession != null
    internal val isMovingMode: Boolean get() = beforeMove != null
    internal var completedRefreshCount = 0
        private set

    private val beginMove = Runnable {
        val selected = apps.getOrNull(home.focusedIndex) ?: return@Runnable
        if (selected.key == pressTarget && beforeMove == null && !saving) {
            held = true
            beforeMove = apps
            movingSections = active.sections.takeIf { it.isNotEmpty() }
            syncCoordinator.setHomeMoveActive(true)
            syncAmbientIdleTimer()
            syncBackHandler()
            show(home.focusedIndex)
        }
    }

    private val waitingTimeout = Runnable {
        if (!resumed || isDestroyed) return@Runnable
        if (setupCard == HomeSetupCard.AlternateWaiting && !alternateTimedOut) {
            alternateTimedOut = true
            updateSetupCardOnly()
        }
    }

    private val ambientIdleRunnable = Runnable {
        if (!resumed || isDestroyed) return@Runnable
        if (ambientController.onIdleTimeout(effectiveScreenRest(), currentAmbientGuards(), ambientClock.elapsedRealtimeMs())) {
            enterAmbientUi()
        }
    }

    private val scheduleTransitionRunnable = Runnable {
        if (!resumed || isDestroyed) return@Runnable
        if (beforeMove != null || saving) {
            pendingScheduleRefresh = true
            return@Runnable
        }
        applyScheduleTransitionIfNeeded()
    }

    private val ambientMinuteRunnable = Runnable {
        if (!resumed || isDestroyed || !ambientController.isResting) return@Runnable
        if (ambientController.onMinuteTick(ambientClock.elapsedRealtimeMs())) {
            val eval = currentScheduleEvaluation()
            if (eval.activeWindow?.id != lastScheduleWindowId) {
                lastScheduleWindowId = eval.activeWindow?.id
                reRenderAmbientInPlace()
            } else {
                ambientView.updateClockAndDrift(ambientClock.currentTimeMillis(), ambientController.state.drift)
            }
            syncKeepScreenOn()
            scheduleNextAmbientMinute()
            syncScheduleTimer()
        }
    }

    private val ambientKeepScreenOnExpiryRunnable = Runnable {
        if (!resumed || isDestroyed || !ambientController.isResting) return@Runnable
        if (ambientController.onKeepScreenOnTimeout(ambientClock.elapsedRealtimeMs())) {
            syncKeepScreenOn()
        }
    }

    private val ambientBlackoutHintRunnable = Runnable {
        if (!resumed || isDestroyed || !ambientController.isResting) return@Runnable
        if (ambientController.dismissBlackoutHint()) {
            ambientView.hideBlackoutHint()
        }
    }

    private val timeChanges = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!resumed || isDestroyed) return
            if (active.schedule.isNotEmpty()) {
                if (beforeMove != null || saving) {
                    pendingScheduleRefresh = true
                } else {
                    applyScheduleTransitionIfNeeded()
                }
            }
            if (ambientController.isResting) {
                ambientView.updateClockAndDrift(ambientClock.currentTimeMillis(), ambientController.state.drift)
                if (ambientRenderedBlackout == false) {
                    ambientScheduler.removeCallbacks(ambientMinuteRunnable)
                    scheduleNextAmbientMinute()
                }
            }
        }
    }

    private val packageChanges = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (beforeMove == null && !saving) refresh()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyStartFocusOnNextRefresh = savedInstanceState == null
        anchor = FocusAnchor(
            savedInstanceState?.getString(STATE_TARGET) ?: SETTINGS_KEY,
            savedInstanceState?.getInt(STATE_POSITION) ?: 0,
        )
        cardOrigin = FocusAnchor(
            savedInstanceState?.getString(STATE_CARD_ORIGIN_KEY) ?: SETTINGS_KEY,
            savedInstanceState?.getInt(STATE_CARD_ORIGIN_POS) ?: 0,
        )
        lastAppAnchor = FocusAnchor(
            savedInstanceState?.getString(STATE_LAST_APP_KEY),
            savedInstanceState?.getInt(STATE_LAST_APP_POS, savedInstanceState.getInt(STATE_LAST_APP, 0)) ?: 0,
        )
        dismissedThisVisit = savedInstanceState?.getBoolean(STATE_DISMISSED) ?: false
        nativeSelectionAccepted = savedInstanceState?.getBoolean(STATE_NATIVE_ACCEPTED) ?: false
        nativeSettingsInconclusive = savedInstanceState?.getBoolean(STATE_NATIVE_INCONCLUSIVE) ?: false
        roleLaunchFailed = savedInstanceState?.getBoolean(STATE_ROLE_FAILED) ?: false
        homeSettingsLaunchFailed = savedInstanceState?.getBoolean(STATE_HOME_SETTINGS_FAILED) ?: false
        alternateSettingsLaunchFailed = savedInstanceState?.getBoolean(STATE_ALT_SETTINGS_FAILED) ?: false
        manualPromptRequested = savedInstanceState?.getBoolean(STATE_MANUAL_PROMPT) ?: false
        pendingHomeSettingsReturnCheck = savedInstanceState?.getBoolean(STATE_PENDING_HOME_SETTINGS_RETURN) ?: false
        pendingAction = savedInstanceState?.getString(STATE_PENDING_ACTION)
            ?.let { name -> ExternalAction.entries.firstOrNull { it.name == name } }
            ?: ExternalAction.NONE

        home = HomeView(this).apply {
            onFocus = IntConsumer { index ->
                remember(index)
                syncBackHandler()
            }
            onActivate = IntConsumer { index -> if (beforeMove == null && !saving) activate(index) }
            onSetupDeferred = {
                if (!isDestroyed && isSetupCardIndex(focusedIndex)) {
                    val restored = restoreCardOrigin()
                    remember(restored)
                    select(restored)
                    syncBackHandler()
                }
            }
        }
        setContentView(home)
        ambientView = AmbientGlanceView(this)
        addContentView(
            ambientView,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        show(HomeNavigation.SETTINGS)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == Intent.ACTION_MAIN && intent.hasCategory(Intent.CATEGORY_HOME)) {
            applyStartFocusOnNextRefresh = true
        }
        ambientController.clearSwallowedInput()
        if (ambientController.wake()) {
            exitAmbientUi(announce = true)
        } else {
            syncAmbientIdleTimer()
        }
        if (resumed && beforeMove == null && !saving) refresh()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        thumbCache.onTrimMemory(level)
    }

    override fun onStart() {
        super.onStart()
        unregisterAlternateObserver?.invoke()
        unregisterAlternateObserver = observeAlternateRoute(::onAlternateRouteBindingChanged)
    }

    internal fun onAlternateRouteBindingChanged(bound: Boolean) {
        if (isDestroyed) return
        alternateEventSeq++
        lastAlternateSnapshot = lastAlternateSnapshot.copy(
            bound = bound,
            previouslyBound = lastAlternateSnapshot.previouslyBound || bound,
        )
        if (bound) alternateTimedOut = false
        if (resumed && beforeMove == null && !saving) {
            updateSetupCardOnly()
        }
    }

    private fun isSetupCardIndex(index: Int): Boolean =
        index == HomeNavigation.SETUP_PRIMARY || index == HomeNavigation.SETUP_SKIP

    private fun keyAt(index: Int): String? = when (index) {
        HomeNavigation.SETUP_PRIMARY -> SETUP_PRIMARY_KEY
        HomeNavigation.SETUP_SKIP -> SETUP_SKIP_KEY
        HomeNavigation.SETTINGS -> SETTINGS_KEY
        HomeNavigation.ALL_APPS -> ALL_APPS_KEY
        HomeNavigation.PROFILE -> PROFILE_KEY
        else -> apps.getOrNull(index)?.key
    }

    private fun restoreCardOrigin(): Int = when (cardOrigin.key) {
        SETTINGS_KEY -> HomeNavigation.SETTINGS
        ALL_APPS_KEY -> HomeNavigation.ALL_APPS
        PROFILE_KEY -> HomeNavigation.PROFILE
        else -> apps.indexOfFirst { it.key == cardOrigin.key }.takeIf { it >= 0 }
            ?: if (installedApps.isNotEmpty() && apps.isEmpty()) HomeNavigation.ALL_APPS else HomeNavigation.SETTINGS
    }

    private fun restore(): Int = when (anchor.key) {
        SETUP_PRIMARY_KEY -> if (cardContent(setupCard) != null && beforeMove == null) {
            HomeNavigation.SETUP_PRIMARY
        } else {
            restoreCardOrigin()
        }
        SETUP_SKIP_KEY -> if (cardContent(setupCard) != null && beforeMove == null) {
            HomeNavigation.SETUP_SKIP
        } else {
            restoreCardOrigin()
        }
        SETTINGS_KEY -> HomeNavigation.SETTINGS
        ALL_APPS_KEY -> HomeNavigation.ALL_APPS
        PROFILE_KEY -> HomeNavigation.PROFILE
        else -> anchor.restore(apps.map { it.key })
            ?: if (installedApps.isNotEmpty()) HomeNavigation.ALL_APPS else HomeNavigation.SETTINGS
    }

    private fun resolvedLastApp(): Int = lastAppAnchor.restore(apps.map { it.key }) ?: 0

    private fun remember(index: Int) {
        val key = keyAt(index) ?: return
        if (index >= 0) lastAppAnchor = FocusAnchor(key, index)
        anchor = FocusAnchor(key, if (index >= 0) index else lastAppAnchor.position)
    }

    private fun computeSetupCard(): HomeSetupCard {
        val snapshot = lastHomeSnapshot ?: return HomeSetupCard.None
        return HomeSetupDecision.decide(
            HomeSetupInput(
                resolution = snapshot.resolution,
                roleState = snapshot.roleState,
                homeSettingsAvailable = snapshot.homeSettingsAvailable,
                hideHomeSetup = hideHomeSetup,
                dismissedThisVisit = dismissedThisVisit,
                nativeSelectionAccepted = nativeSelectionAccepted,
                nativeSettingsInconclusive = nativeSettingsInconclusive,
                roleLaunchFailed = roleLaunchFailed,
                homeSettingsLaunchFailed = homeSettingsLaunchFailed,
                supportsAlternateRoute = lastAlternateSnapshot.supported,
                alternatePreviouslyBound = lastAlternateSnapshot.previouslyBound,
                alternateEnabled = lastAlternateSnapshot.enabled,
                alternateBound = lastAlternateSnapshot.bound,
                alternateTimedOut = alternateTimedOut,
                alternateSettingsLaunchFailed = alternateSettingsLaunchFailed,
                manualPromptRequested = manualPromptRequested,
                insufficientVerticalSpace = false,
            ),
        )
    }

    private fun cardContent(card: HomeSetupCard): HomeSetupCardContent? = when (card) {
        HomeSetupCard.None -> null
        is HomeSetupCard.NativeSelection -> HomeSetupCardContent(
            title = getString(R.string.home_setup_native_title),
            lines = listOf(getString(R.string.home_setup_native_body)),
            primaryLabel = getString(R.string.home_setup_native_action),
            skipLabel = getString(R.string.home_setup_skip),
        )
        HomeSetupCard.DeviceSettingsFallback -> HomeSetupCardContent(
            title = getString(R.string.home_setup_missing_title),
            lines = listOf(getString(R.string.home_setup_missing_body)),
            primaryLabel = getString(R.string.device_settings),
            skipLabel = getString(R.string.home_setup_skip),
            politeAnnouncement = true,
        )
        else -> alternateCardContent(this, card)
    }

    private fun syncWaitingTimer() {
        home.removeCallbacks(waitingTimeout)
        if (resumed && !isDestroyed && setupCard == HomeSetupCard.AlternateWaiting && !alternateTimedOut) {
            home.postDelayed(waitingTimeout, WAITING_TIMEOUT_MS)
        }
    }

    private fun updateSetupCardOnly() {
        val previous = setupCard
        val next = computeSetupCard()
        if (next != HomeSetupCard.AlternateWaiting && next != HomeSetupCard.AlternateWaitingTimedOut) {
            alternateTimedOut = false
        }
        setupCard = next
        if (next != previous) {
            val target = restore()
            if (isSetupCardIndex(home.focusedIndex) && !isSetupCardIndex(target)) {
                remember(target)
            }
            show(target)
        }
        syncWaitingTimer()
        syncBackHandler()
    }

    private fun currentScheduleEvaluation(): ScheduleEvaluation =
        AppearanceSchedule.evaluate(
            active,
            ZonedDateTime.ofInstant(Instant.ofEpochMilli(ambientClock.currentTimeMillis()), ZoneId.systemDefault()),
        )

    private fun effectiveAppearance(): HomeAppearance = currentScheduleEvaluation().appearance(active.appearance)

    private fun effectiveScreenRest(): AmbientConfig = currentScheduleEvaluation().effectiveScreenRest

    private fun syncScheduleTimer() {
        ambientScheduler.removeCallbacks(scheduleTransitionRunnable)
        if (!resumed || isDestroyed || active.schedule.isEmpty()) return
        val nowMs = ambientClock.currentTimeMillis()
        val eval = currentScheduleEvaluation()
        lastScheduleWindowId = eval.activeWindow?.id
        val nextMs = AppearanceSchedule.delayUntilNextTransitionMs(eval, nowMs) ?: return
        ambientScheduler.postDelayed(scheduleTransitionRunnable, nextMs)
    }

    private fun syncTimeReceiver() {
        if (resumed && !isDestroyed && (active.schedule.isNotEmpty() || ambientController.isResting)) {
            registerTimeReceiver()
        } else {
            unregisterTimeReceiver()
        }
    }

    private fun applyScheduleTransitionIfNeeded() {
        val eval = currentScheduleEvaluation()
        lastScheduleWindowId = eval.activeWindow?.id
        if (ambientController.isResting) {
            reRenderAmbientInPlace()
        } else {
            show(home.focusedIndex)
            syncAmbientIdleTimer()
        }
        syncScheduleTimer()
    }

    private fun rebuildPages(profileForPages: HomeProfile, visibleTargets: List<Target>) {
        pageLayout = HomeSections.buildPages(profileForPages, visibleTargets, Target::key, installedKeys)
        apps = pageLayout.visibleItems
    }

    private fun show(index: Int) {
        val totalPages = pageLayout.pages.size.coerceAtLeast(1)
        page = if (index >= 0) {
            HomeSections.pageIndexOf(pageLayout.pages, index)
        } else {
            page.coerceIn(0, totalPages - 1)
        }
        val currentPage = pageLayout.pages.getOrNull(page)
        val pageApps = if (currentPage != null) {
            apps.subList(currentPage.startIndex, currentPage.endIndexExclusive.coerceAtMost(apps.size))
        } else {
            emptyList()
        }
        val isTransient = saving || beforeMove != null || message != null
        val hint = when {
            saving -> getString(R.string.home_saving)
            beforeMove != null -> getString(R.string.home_moving, apps.getOrNull(index)?.label.orEmpty())
            message != null -> getString(checkNotNull(message))
            hasHardwareInputs -> getString(R.string.home_remote_hint_with_inputs)
            else -> getString(R.string.home_remote_hint)
        }
        val content = if (beforeMove != null) null else cardContent(setupCard)
        val effectiveIndex = if (content == null && isSetupCardIndex(index)) restoreCardOrigin() else index
        val appearance = effectiveAppearance()
        val sectionShowLabels = currentPage?.sectionShowLabels
        home.show(
            apps = apps,
            appearance = appearance,
            page = page,
            selected = effectiveIndex,
            isMoving = beforeMove != null,
            message = hint,
            panels = active.panels,
            setupContent = content,
            setupDeferrable = !manualPromptRequested,
            installedCount = installedApps.size,
            hiddenInstalledCount = installedApps.count {
                !active.isDefaultHidden(it) && !active.isVisible(it.key, defaultHidden = false, keys = installedKeys)
            },
            profileSyncHint = profileSyncHint,
            header = active.header,
            isTransientMessage = isTransient,
            pageTitle = currentPage?.headerText,
            pageApps = pageApps,
            pageStartIndex = currentPage?.startIndex ?: 0,
            totalPagesOverride = totalPages,
            showLabelFor = { target -> active.effectiveShowLabel(target.key, sectionShowLabels, installedKeys) },
            thumbnailFor = { target -> active.effectiveThumbnail(target.key, installedKeys) },
            thumbnailCache = thumbCache,
            syncSourceIdentity = activeSyncSourceId,
        )
        syncBackHandler()
    }

    private fun moveFocus(direction: HomeDirection) {
        val appearance = effectiveAppearance()
        val nav = HomeNavigation(pageLayout.pages, appearance.layout, appearance.railPosition)
        val from = home.focusedIndex
        val hasCard = beforeMove == null && home.isSetupCardVisible
        val to = if (beforeMove != null) {
            nav.move(from, direction)
        } else {
            nav.step(from, resolvedLastApp(), direction, hasSetupCard = hasCard, cardOrigin = restoreCardOrigin())
        }
        if (from == to) return
        val isMove = beforeMove != null
        val landed = if (isMove) {
            val step = applyHomeMoveStep(
                active = active,
                apps = apps,
                pageLayout = pageLayout,
                movingSections = movingSections,
                installedKeys = installedKeys,
                from = from,
                to = to,
                keyOf = Target::key,
            )
            movingSections = step.movingSections
            pageLayout = step.pageLayout
            apps = step.pageLayout.visibleItems
            step.landedIndex
        } else {
            to
        }
        if (!isSetupCardIndex(from) && isSetupCardIndex(landed)) {
            cardOrigin = FocusAnchor(keyAt(from) ?: SETTINGS_KEY, resolvedLastApp())
        }
        remember(landed)
        val targetPage = if (landed >= 0) HomeSections.pageIndexOf(pageLayout.pages, landed) else page
        if (isMove || (landed >= 0 && targetPage != page)) show(landed)
        else {
            home.select(landed)
            syncBackHandler()
        }
    }

    private fun currentAmbientGuards(): AmbientGuards = AmbientGuards(
        resumed = resumed,
        isMoving = beforeMove != null,
        isSaving = saving,
        isPreview = false,
    )

    internal fun syncAmbientIdleTimer() {
        ambientScheduler.removeCallbacks(ambientIdleRunnable)
        val delay = ambientController.nextIdleDelayMs(effectiveScreenRest(), currentAmbientGuards())
        if (delay != null) {
            ambientScheduler.postDelayed(ambientIdleRunnable, delay)
        }
    }

    internal fun enterAmbientManual(): Boolean {
        val entered = ambientController.enterManual(
            config = effectiveScreenRest(),
            hasPanels = active.panels.isNotEmpty(),
            guards = currentAmbientGuards(),
            nowElapsedMs = ambientClock.elapsedRealtimeMs(),
        )
        if (entered) enterAmbientUi()
        return entered
    }

    private fun enterAmbientUi() {
        cancelAllAmbientCallbacks()
        clearPress()
        home.visibility = View.INVISIBLE
        wallpaperBinding = wallpaperBinding?.copy()
        bindWallpaper()
        home.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        val rest = effectiveScreenRest()
        val appearance = effectiveAppearance()
        if (!rest.showPanels) {
            pausePanelsOnly()
        }
        val effectiveBlackout = rest.isEffectiveBlackout(active.panels.isNotEmpty())
        ambientRenderedBlackout = effectiveBlackout
        ambientView.visibility = View.VISIBLE
        ambientView.render(
            theme = appearance.theme,
            config = rest,
            state = ambientController.state,
            nowWallMs = ambientClock.currentTimeMillis(),
            panels = active.panels,
            panelContents = latestPanels,
            announce = true,
            font = appearance.effectiveFont,
        )
        ambientView.requestFocus()
        syncTimeReceiver()
        syncKeepScreenOn()
        syncBackHandler()
        if (!effectiveBlackout) {
            scheduleNextAmbientMinute()
        } else if (ambientController.state.keepScreenOn) {
            scheduleKeepScreenOnExpiry()
        }
        if (ambientController.state.showBlackoutHint) {
            ambientScheduler.postDelayed(ambientBlackoutHintRunnable, AmbientController.BLACKOUT_HINT_MS)
        }
    }

    private fun reRenderAmbientInPlace() {
        if (!ambientController.isResting || !::ambientView.isInitialized) return
        val rest = effectiveScreenRest()
        val appearance = effectiveAppearance()
        if (!rest.showPanels) {
            pausePanelsOnly()
        }
        val effectiveBlackout = rest.isEffectiveBlackout(active.panels.isNotEmpty())
        ambientView.render(
            theme = appearance.theme,
            config = rest,
            state = ambientController.state,
            nowWallMs = ambientClock.currentTimeMillis(),
            panels = active.panels,
            panelContents = latestPanels,
            announce = false,
            font = appearance.effectiveFont,
        )
        if (effectiveBlackout != ambientRenderedBlackout) {
            ambientRenderedBlackout = effectiveBlackout
            ambientScheduler.removeCallbacks(ambientMinuteRunnable)
            ambientScheduler.removeCallbacks(ambientKeepScreenOnExpiryRunnable)
            if (!effectiveBlackout) {
                scheduleNextAmbientMinute()
            } else if (ambientController.state.keepScreenOn) {
                scheduleKeepScreenOnExpiry()
            }
        }
        syncKeepScreenOn()
        ambientView.requestFocus()
    }

    private fun exitAmbientUi(announce: Boolean) {
        cancelAllAmbientCallbacks()
        ambientRenderedBlackout = null
        syncTimeReceiver()
        val target = restore()
        if (::home.isInitialized) {
            home.visibility = View.VISIBLE
            home.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
            if (home.currentAppearance == effectiveAppearance()) home.select(target) else show(target)
            bindWallpaper()
            if (announce) {
                home.announceAmbientWake(getString(R.string.ambient_woke_announcement))
            }
        }
        if (::ambientView.isInitialized) {
            ambientView.hide()
        }
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        syncBackHandler()
        if (resumed && panelSession == null) {
            lastPanelScope?.let(::bindPanels)
        }
        syncAmbientIdleTimer()
        syncScheduleTimer()
    }

    private fun scheduleNextAmbientMinute() {
        ambientScheduler.removeCallbacks(ambientMinuteRunnable)
        val delay = AmbientDrift.msUntilNextMinute(ambientClock.currentTimeMillis())
        ambientScheduler.postDelayed(ambientMinuteRunnable, delay)
    }

    private fun scheduleKeepScreenOnExpiry() {
        ambientScheduler.removeCallbacks(ambientKeepScreenOnExpiryRunnable)
        val elapsed = (ambientClock.elapsedRealtimeMs() - ambientController.state.enteredElapsedMs).coerceAtLeast(0L)
        val remaining = (AmbientController.MAX_KEEP_SCREEN_ON_MS - elapsed).coerceAtLeast(0L)
        ambientScheduler.postDelayed(ambientKeepScreenOnExpiryRunnable, remaining)
    }

    private fun syncKeepScreenOn() {
        if (ambientController.isResting && ambientController.state.keepScreenOn) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun cancelAllAmbientCallbacks() {
        ambientScheduler.removeCallbacks(ambientIdleRunnable)
        ambientScheduler.removeCallbacks(ambientMinuteRunnable)
        ambientScheduler.removeCallbacks(ambientKeepScreenOnExpiryRunnable)
        ambientScheduler.removeCallbacks(ambientBlackoutHintRunnable)
        ambientScheduler.removeCallbacks(scheduleTransitionRunnable)
    }

    private fun registerTimeReceiver() {
        if (timeReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(timeChanges, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(timeChanges, filter)
        }
        timeReceiverRegistered = true
    }

    private fun unregisterTimeReceiver() {
        if (!timeReceiverRegistered) return
        timeReceiverRegistered = false
        runCatching { unregisterReceiver(timeChanges) }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val action = when (event.action) {
            KeyEvent.ACTION_DOWN -> KeyAction.DOWN
            KeyEvent.ACTION_UP -> KeyAction.UP
            else -> KeyAction.OTHER
        }
        when (ambientController.onKeyEvent(event.keyCode, action, event.repeatCount)) {
            KeyDisposition.PASS_THROUGH_SYSTEM -> return super.dispatchKeyEvent(event)
            KeyDisposition.WAKE_AND_CONSUME -> {
                exitAmbientUi(announce = true)
                return true
            }
            KeyDisposition.CONSUME -> {
                if (event.keyCode == KeyEvent.KEYCODE_BACK && action == KeyAction.UP) {
                    home.post { if (!isDestroyed) syncBackHandler() }
                }
                return true
            }
            KeyDisposition.PASS_TO_HOME -> {
                if (action == KeyAction.DOWN) {
                    syncBackHandler()
                    syncAmbientIdleTimer()
                }
            }
        }
        val code = event.keyCode
        if (code == KeyEvent.KEYCODE_INFO || code == KeyEvent.KEYCODE_MENU) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 && !saving && beforeMove == null) {
                openFocusedAppInfo()
            }
            return true
        }
        if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER ||
            code == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 && press == null && !saving) {
                press = code
                pressTarget = keyAt(home.focusedIndex)
                held = false
                if (beforeMove == null && home.focusedIndex >= 0) {
                    home.postDelayed(beginMove, ViewConfiguration.getLongPressTimeout().toLong())
                }
            } else if (event.action == KeyEvent.ACTION_UP && press == code) {
                val selected = home.focusedIndex
                val tap = !event.isCanceled && !held && keyAt(selected) == pressTarget
                clearPress()
                if (tap && beforeMove != null) finishMove(save = true)
                else if (tap) activate(selected)
            }
            return true
        }
        val direction = homeDpadDirection(code)
        if (direction == null) return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_DOWN && !saving) {
            if (beforeMove == null || event.repeatCount == 0) moveFocus(direction)
        }
        return true
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val isDown = ev.actionMasked == MotionEvent.ACTION_DOWN
        val isUpOrCancel = ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL
        when (ambientController.onTouchWake(isDown, isUpOrCancel)) {
            KeyDisposition.WAKE_AND_CONSUME -> {
                exitAmbientUi(announce = true)
                return true
            }
            KeyDisposition.CONSUME -> return true
            KeyDisposition.PASS_TO_HOME, KeyDisposition.PASS_THROUGH_SYSTEM -> {
                if (isDown) syncAmbientIdleTimer()
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun clearPress() {
        home.removeCallbacks(beginMove)
        press = null
        pressTarget = null
        held = false
    }

    private fun openFocusedAppInfo() {
        val index = home.focusedIndex
        if (index < 0) return
        val target = apps.getOrNull(index) ?: return
        clearPress()
        remember(index)
        val pkg = target.appInfoPackageName
        if (pkg == null || !NativeHomeLauncher.launchAppInfo(this, pkg)) {
            Toast.makeText(this, R.string.app_info_unavailable, Toast.LENGTH_SHORT).show()
        }
    }

    private fun syncBackHandler() {
        if (Build.VERSION.SDK_INT < 33 || !::home.isInitialized) return
        val needsCustomBack = ambientController.isResting ||
            ambientController.isSwallowingKey(KeyEvent.KEYCODE_BACK) ||
            beforeMove != null ||
            isSetupCardIndex(home.focusedIndex)
        if (needsCustomBack && unregisterBack == null) {
            registerBackCallback()
        } else if (!needsCustomBack && unregisterBack != null) {
            unregisterBack?.invoke()
            unregisterBack = null
        }
    }

    @android.annotation.TargetApi(33)
    private fun registerBackCallback() {
        val callback = OnBackInvokedCallback {
            when {
                ambientController.wake() -> exitAmbientUi(announce = true)
                ambientController.isSwallowingKey(KeyEvent.KEYCODE_BACK) -> {
                    ambientController.clearSwallowedInput()
                    syncBackHandler()
                }
                beforeMove != null -> finishMove(save = false)
                isSetupCardIndex(home.focusedIndex) -> dismissSetupCardForVisit()
            }
        }
        onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback)
        unregisterBack = { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(callback) }
    }

    private fun dismissSetupCardForVisit() {
        dismissedThisVisit = true
        manualPromptRequested = false
        setupCard = HomeSetupCard.None
        home.removeCallbacks(waitingTimeout)
        val restored = restoreCardOrigin()
        remember(restored)
        show(restored)
    }

    private fun finishMove(save: Boolean) {
        val previous = beforeMove ?: return
        val nextSections = movingSections
        beforeMove = null
        movingSections = null
        syncCoordinator.setHomeMoveActive(false)
        clearPress()
        val sectionsChanged = nextSections != null && nextSections != active.sections
        val flatChanged = nextSections == null && apps != previous
        if (!save || (!sectionsChanged && !flatChanged)) {
            rebuildPages(active, previous)
            show(restore())
            syncAmbientIdleTimer()
            if (pendingScheduleRefresh) {
                pendingScheduleRefresh = false
                applyScheduleTransitionIfNeeded()
            }
            if (resumed) refresh()
            return
        }
        saving = true
        syncAmbientIdleTimer()
        show(restore())
        val expected = active
        val result = if (nextSections != null) {
            expected.copy(order = emptyList(), sections = nextSections)
        } else {
            expected.copy(order = expected.reorderVisible(apps.map { it.key }, installedKeys))
        }
        io.execute {
            val applied = runCatching {
                if (nextSections != null) store.saveSections(expected, nextSections)
                else store.saveOrder(expected, result.order)
            }.getOrDefault(LayoutStore.Result.FAILED)
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                saving = false
                if (applied == LayoutStore.Result.SAVED) active = result
                else {
                    rebuildPages(active, previous)
                    Toast.makeText(this, R.string.home_save_error, Toast.LENGTH_LONG).show()
                }
                show(restore())
                syncAmbientIdleTimer()
                if (pendingScheduleRefresh) {
                    pendingScheduleRefresh = false
                    applyScheduleTransitionIfNeeded()
                }
                if (resumed) refresh()
            }
        }
    }

    @android.annotation.SuppressLint("GestureBackNavigation")
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        when {
            ambientController.wake() -> exitAmbientUi(announce = true)
            ambientController.isSwallowingKey(KeyEvent.KEYCODE_BACK) -> {
                ambientController.clearSwallowedInput()
                syncBackHandler()
            }
            beforeMove != null -> finishMove(save = false)
            isSetupCardIndex(home.focusedIndex) -> dismissSetupCardForVisit()
            else -> super.onBackPressed()
        }
    }

    private fun activate(index: Int) {
        when (index) {
            HomeNavigation.SETUP_PRIMARY -> activateSetupPrimary()
            HomeNavigation.SETUP_SKIP -> skipSetupPermanently()
            HomeNavigation.ALL_APPS -> {
                if (pendingAction != ExternalAction.NONE) return
                remember(index)
                try {
                    pendingAction = ExternalAction.ALL_APPS
                    @Suppress("DEPRECATION")
                    startActivityForResult(Intent(this, AllAppsScreen::class.java), REQ_ALL_APPS)
                } catch (_: ActivityNotFoundException) {
                    pendingAction = ExternalAction.NONE
                    unavailable()
                } catch (_: SecurityException) {
                    pendingAction = ExternalAction.NONE
                    unavailable()
                }
            }
            HomeNavigation.PROFILE -> {
                if (pendingAction != ExternalAction.NONE) return
                remember(index)
                try {
                    pendingAction = ExternalAction.PROFILE
                    @Suppress("DEPRECATION")
                    startActivityForResult(Intent(this, ProfileScreen::class.java), REQ_PROFILE)
                } catch (_: ActivityNotFoundException) {
                    pendingAction = ExternalAction.NONE
                    unavailable()
                } catch (_: SecurityException) {
                    pendingAction = ExternalAction.NONE
                    unavailable()
                }
            }
            HomeNavigation.SETTINGS -> {
                remember(index)
                if (!NativeHomeLauncher.launchDeviceSettings(this)) unavailable()
            }
            else -> {
                remember(index)
                val target = apps.getOrNull(index) ?: return
                try {
                    startActivity(target.intent)
                } catch (_: ActivityNotFoundException) {
                    unavailable(target.kind)
                } catch (_: SecurityException) {
                    unavailable(target.kind)
                }
            }
        }
    }

    private fun activateSetupPrimary() {
        if (pendingAction != ExternalAction.NONE) return
        remember(HomeNavigation.SETUP_PRIMARY)
        when (val card = setupCard) {
            is HomeSetupCard.NativeSelection -> {
                when (NativeHomeLauncher.launch(this, card.target, REQ_ROLE_HOME, REQ_HOME_SETTINGS)) {
                    NativeHomeLauncher.LaunchResult.LAUNCHED_ROLE -> {
                        pendingAction = ExternalAction.ROLE_REQUEST
                    }
                    NativeHomeLauncher.LaunchResult.LAUNCHED_HOME_SETTINGS -> {
                        if (card.target == NativeSetupTarget.ROLE_REQUEST) roleLaunchFailed = true
                        pendingAction = ExternalAction.HOME_SETTINGS
                    }
                    NativeHomeLauncher.LaunchResult.FAILED_BOTH -> {
                        roleLaunchFailed = true
                        homeSettingsLaunchFailed = true
                        pendingAction = ExternalAction.NONE
                        updateSetupCardOnly()
                    }
                    NativeHomeLauncher.LaunchResult.FAILED_HOME_SETTINGS -> {
                        homeSettingsLaunchFailed = true
                        pendingAction = ExternalAction.NONE
                        updateSetupCardOnly()
                    }
                }
            }
            is HomeSetupCard.AlternateTest,
            HomeSetupCard.AlternateWaiting,
            HomeSetupCard.AlternateWaitingTimedOut,
            -> {
                alternateTimedOut = false
                if (launchAlternateSettings(this)) {
                    pendingAction = ExternalAction.ALTERNATE_SETTINGS
                } else {
                    alternateSettingsLaunchFailed = true
                    updateSetupCardOnly()
                }
            }
            HomeSetupCard.DeviceSettingsFallback,
            HomeSetupCard.AlternateSettingsUnavailable,
            -> {
                if (NativeHomeLauncher.launchDeviceSettings(this)) {
                    pendingAction = ExternalAction.DEVICE_SETTINGS
                } else {
                    unavailable()
                }
            }
            HomeSetupCard.None -> Unit
        }
    }

    private fun skipSetupPermanently() {
        skipMutationSeq++
        setupPrefs.setHidden(true)
        hideHomeSetup = true
        manualPromptRequested = false
        dismissedThisVisit = false
        setupCard = HomeSetupCard.None
        home.removeCallbacks(waitingTimeout)
        val restored = restoreCardOrigin()
        remember(restored)
        show(restored)
    }

    @Deprecated("Platform activity result callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            REQ_ROLE_HOME -> {
                pendingAction = ExternalAction.NONE
                if (resultCode == RESULT_OK) {
                    nativeSelectionAccepted = true
                } else {
                    dismissedThisVisit = true
                    manualPromptRequested = false
                }
                if (resumed && beforeMove == null && !saving) refresh()
            }
            REQ_HOME_SETTINGS -> {
                pendingAction = ExternalAction.NONE
                pendingHomeSettingsReturnCheck = true
                if (resumed && beforeMove == null && !saving) refresh()
            }
            REQ_ALL_APPS -> {
                pendingAction = ExternalAction.NONE
                if (resumed && beforeMove == null && !saving) refresh()
            }
            REQ_PROFILE -> {
                pendingAction = ExternalAction.NONE
                if (resultCode == RESULT_OK && data?.getBooleanExtra(ProfileScreen.EXTRA_REOPEN_HOME_SETUP, false) == true) {
                    manualPromptRequested = true
                    dismissedThisVisit = false
                    nativeSettingsInconclusive = false
                    roleLaunchFailed = false
                    homeSettingsLaunchFailed = false
                    alternateSettingsLaunchFailed = false
                    alternateTimedOut = false
                }
                if (resultCode == RESULT_OK && data?.getBooleanExtra(ProfileScreen.EXTRA_ENTER_AMBIENT_REST, false) == true) {
                    val returnedTheme = data.getStringExtra(ProfileScreen.EXTRA_AMBIENT_THEME)
                        ?.let { value -> HomeTheme.entries.firstOrNull { it.value == value } }
                    val returnedIdle = data.getIntExtra(ProfileScreen.EXTRA_AMBIENT_IDLE_MINUTES, active.screenRest.idleMinutes)
                        .takeIf(AmbientConfig::isAllowedIdleMinutes) ?: active.screenRest.idleMinutes
                    val returnedClock = data.getBooleanExtra(ProfileScreen.EXTRA_AMBIENT_SHOW_CLOCK, active.screenRest.showClock)
                    val returnedPanels = data.getBooleanExtra(ProfileScreen.EXTRA_AMBIENT_SHOW_PANELS, active.screenRest.showPanels)
                    active = active.copy(
                        appearance = if (returnedTheme != null) active.appearance.copy(theme = returnedTheme) else active.appearance,
                        screenRest = AmbientConfig(
                            idleMinutes = returnedIdle,
                            showClock = returnedClock,
                            showPanels = returnedPanels,
                        ),
                    )
                    pendingManualAmbientRest = true
                    if (resumed && beforeMove == null && !saving) {
                        pendingManualAmbientRest = false
                        enterAmbientManual()
                    }
                }
                if (resumed && beforeMove == null && !saving) refresh()
            }
        }
    }

    private fun unavailable(kind: TargetKind = TargetKind.APP) {
        val messageRes = if (kind == TargetKind.TV_INPUT) R.string.input_unavailable else R.string.unavailable
        Toast.makeText(this, messageRes, Toast.LENGTH_SHORT).show()
        refresh()
    }

    private fun bindTvInputObserver() {
        unregisterTvInputs?.invoke()
        unregisterTvInputs = tvInputDataSource.observe(this) {
            if (resumed && beforeMove == null && !saving && !isDestroyed) refresh()
        }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        requestedMissingWallpaper = null
        if (pendingAction == ExternalAction.HOME_SETTINGS) {
            pendingAction = ExternalAction.NONE
            pendingHomeSettingsReturnCheck = true
        } else if (pendingAction != ExternalAction.NONE) {
            pendingAction = ExternalAction.NONE
        }
        val packageFilter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(packageChanges, packageFilter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(packageChanges, packageFilter)
        }
        bindTvInputObserver()
        unregisterSyncListener?.invoke()
        unregisterSyncListener = syncCoordinator.addListener(syncListener)
        syncCoordinator.onHomeResumed()
        if (pendingManualAmbientRest) {
            pendingManualAmbientRest = false
            enterAmbientManual()
        }
        if (!saving) refresh()
    }

    internal fun refresh() {
        wallpaperBinding = null
        pending?.cancel(true)
        val request = ++generation
        val skipSeqAtStart = skipMutationSeq
        val alternateSeqAtStart = alternateEventSeq
        pending = io.submit {
            val result = runCatching {
                val storedHidden = setupPrefs.isHidden()
                val (scope, syncSnapshot, wallpaperSelection) = syncCoordinator.readHomeProfile()
                val catalog = readCatalog(scope.profile, artwork = true, inputSource = tvInputDataSource)
                val keys = scope.profile.resolvedKeys(catalog.all)
                val installed = catalog.all.orderedBy(scope.profile, keys)
                val homeSnapshot = homeSnapshotProvider()
                val alternateSnapshot = alternateSnapshotProvider()
                val railHint = when {
                    !syncSnapshot.config.isConfigured -> null
                    syncSnapshot.staged != null && syncSnapshot.hasStagedFile -> getString(R.string.home_rail_sync_staged)
                    syncSnapshot.status.state == SyncStatusState.NEEDS_ACTION ||
                        syncSnapshot.status.state == SyncStatusState.INVALID -> getString(R.string.home_rail_sync_attention)
                    else -> null
                }
                val syncSourceIdentity = syncSnapshot.config.source?.identity()
                val hasMissingThumbnails = hasMissingRemoteThumbnails(
                    profile = scope.profile,
                    syncSourceIdentity = syncSourceIdentity,
                    syncEnabled = syncSnapshot.config.enabled,
                    cache = thumbCache,
                )
                val wallpaperImage = wallpaperSelection?.key?.let { wallpaperCache.image(it) }
                RefreshPayload(
                    scope = scope,
                    installed = installed,
                    keys = keys,
                    hasInputs = catalog.inputs.isNotEmpty(),
                    homeSnapshot = homeSnapshot,
                    alternateSnapshot = alternateSnapshot,
                    hideHomeSetup = storedHidden,
                    syncRailHint = railHint,
                    syncSourceIdentity = syncSourceIdentity,
                    hasMissingThumbnails = hasMissingThumbnails,
                    wallpaperSelection = wallpaperSelection,
                    wallpaperImage = wallpaperImage,
                    canFetchWallpaper = syncSnapshot.config.enabled,
                )
            }
            runOnUiThread {
                if (request != generation || !resumed || beforeMove != null || saving || isDestroyed) return@runOnUiThread
                result.onSuccess { payload ->
                    active = payload.scope.profile
                    activeSyncSourceId = payload.syncSourceIdentity
                    val selection = payload.wallpaperSelection
                    val image = payload.wallpaperImage
                    wallpaperBinding = if (selection != null && image != null) WallpaperBinding(selection, image) else null
                    bindWallpaper()
                    if (selection != null && image == null && payload.canFetchWallpaper) {
                        requestMissingWallpaper(selection)
                    }
                    profileSyncHint = payload.syncRailHint
                    bindPanels(payload.scope)
                    installedApps = payload.installed
                    installedKeys = payload.keys
                    hasHardwareInputs = payload.hasInputs
                    val visible = payload.installed.filter { active.isOnHome(it, installedKeys) }
                    rebuildPages(active, visible)
                    if (applyStartFocusOnNextRefresh) {
                        applyStartFocusOnNextRefresh = false
                        val startIdx = HomeSections.resolveStartFocus(
                            active.startFocus,
                            apps.map { it.key },
                            pageLayout.pages,
                            installedKeys,
                        )
                        if (startIdx != null) remember(startIdx)
                    }
                    if (payload.hasMissingThumbnails) {
                        syncCoordinator.prefetchThumbnailsForCurrentState()
                    }
                    message = when (HomeEmptyState.of(installedApps.size, apps.size)) {
                        HomeEmptyState.NO_APPS_INSTALLED -> R.string.home_empty
                        HomeEmptyState.ALL_APPS_HIDDEN -> R.string.home_all_hidden_hint
                        HomeEmptyState.NONE -> null
                    }
                    hideHomeSetup = if (skipMutationSeq != skipSeqAtStart) hideHomeSetup else payload.hideHomeSetup
                    lastHomeSnapshot = payload.homeSnapshot
                    val mergedAlternate = if (alternateEventSeq != alternateSeqAtStart) {
                        payload.alternateSnapshot.copy(
                            bound = lastAlternateSnapshot.bound,
                            previouslyBound = payload.alternateSnapshot.previouslyBound || lastAlternateSnapshot.previouslyBound,
                        )
                    } else {
                        payload.alternateSnapshot
                    }
                    lastAlternateSnapshot = mergedAlternate
                    if (pendingHomeSettingsReturnCheck) {
                        pendingHomeSettingsReturnCheck = false
                        if (payload.homeSnapshot.resolution !is HomeResolution.Mirror) {
                            nativeSettingsInconclusive = true
                            manualPromptRequested = false
                        }
                    }
                    if (!mergedAlternate.enabled || mergedAlternate.bound) {
                        alternateTimedOut = false
                    }
                    setupCard = computeSetupCard()
                    if (cardContent(setupCard) == null &&
                        (anchor.key == SETUP_PRIMARY_KEY || anchor.key == SETUP_SKIP_KEY || isSetupCardIndex(home.focusedIndex))) {
                        remember(restoreCardOrigin())
                    }
                }.onFailure { message = R.string.home_refresh_error }
                show(restore())
                syncTimeReceiver()
                syncScheduleTimer()
                if (ambientController.isResting) {
                    reRenderAmbientInPlace()
                } else {
                    syncAmbientIdleTimer()
                }
                syncWaitingTimer()
                completedRefreshCount++
            }
        }
    }

    private fun requestMissingWallpaper(selection: WallpaperSelection) {
        if (requestedMissingWallpaper == selection) return
        requestedMissingWallpaper = selection
        syncCoordinator.prefetchMissingWallpaper(selection)
    }

    private fun bindWallpaper() {
        val requested = wallpaperBinding.takeIf { resumed && !isDestroyed && !ambientController.isResting }
        if (requested?.image == boundWallpaper) return
        boundWallpaper = null
        home.setWallpaper(null)
        if (requested == null || wallpaperDecoding) return

        // Only one result can allocate pixels or await delivery at a time.
        wallpaperDecoding = true
        io.execute {
            val bitmap = runCatching {
                wallpaperCache.load(requested.image, discard = { it.bitmap.recycle() }, decode = decodeWallpaper)
            }.getOrNull()
            val missing = bitmap == null && wallpaperCache.image(requested.selection.key) == null
            runOnUiThread {
                wallpaperDecoding = false
                if (resumed && !isDestroyed && !ambientController.isResting && requested === wallpaperBinding &&
                    syncCoordinator.isWallpaperLifetimeCurrent(requested.selection)
                ) {
                    boundWallpaper = requested.image
                    home.setWallpaper(bitmap)
                    if (missing) requestMissingWallpaper(requested.selection)
                } else {
                    bitmap?.bitmap?.recycle()
                    if (wallpaperBinding === requested) wallpaperBinding = null
                    if (!isDestroyed && wallpaperBinding != null) bindWallpaper()
                }
            }
        }
    }

    internal fun onPanelUpdated(panel: HookPanel, content: PanelContent?) {
        latestPanels[panel.id] = content
        home.updatePanel(panel, content)
        if (ambientController.isResting && effectiveScreenRest().showPanels) {
            ambientView.updatePanel(panel, content)
        }
    }

    private fun pausePanelsOnly() {
        panelSession?.close()
        panelSession = null
    }

    private fun bindPanels(scope: LayoutStore.PanelScope) {
        val scopeChanged = lastPanelScope != scope
        lastPanelScope = scope
        if (ambientController.isResting && !effectiveScreenRest().showPanels) {
            if (scopeChanged) {
                stopPanels()
            } else {
                pausePanelsOnly()
            }
            return
        }
        if (panelSession?.scope == scope) return
        stopPanels()
        if (scope.profile.panels.isEmpty()) return
        if (Build.VERSION.SDK_INT >= 37 && checkSelfPermission(android.Manifest.permission.ACCESS_LOCAL_NETWORK)
            != android.content.pm.PackageManager.PERMISSION_GRANTED) return
        panelSession = HomePanels(scope, store, ::onPanelUpdated).also { it.start() }
    }

    private fun stopPanels() {
        panelSession?.close()
        panelSession = null
        latestPanels.clear()
        home.clearPanels()
        if (::ambientView.isInitialized) ambientView.clearPanels()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus && ::home.isInitialized) {
            clearPress()
            ambientController.clearSwallowedInput()
            syncBackHandler()
        }
    }

    override fun onPause() {
        wallpaperBinding = null
        resumed = false
        if (::home.isInitialized) {
            home.removeCallbacks(waitingTimeout)
            home.clearAmbientWakeAnnouncement()
        }
        cancelAllAmbientCallbacks()
        unregisterTimeReceiver()
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (ambientController.wake()) {
            exitAmbientUi(announce = false)
        }
        ambientController.clearSwallowedInput()
        stopPanels()
        unregisterSyncListener?.invoke()
        unregisterSyncListener = null
        syncCoordinator.setHomeMoveActive(false)
        unregisterTvInputs?.invoke()
        unregisterTvInputs = null
        unregisterReceiver(packageChanges)
        ++generation
        pending?.cancel(true)
        finishMove(save = false)
        clearPress()
        super.onPause()
    }

    override fun onStop() {
        bindWallpaper()
        cancelAllAmbientCallbacks()
        unregisterTimeReceiver()
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        unregisterAlternateObserver?.invoke()
        unregisterAlternateObserver = null
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_TARGET, anchor.key)
        outState.putInt(STATE_POSITION, anchor.position)
        outState.putString(STATE_LAST_APP_KEY, lastAppAnchor.key)
        outState.putInt(STATE_LAST_APP_POS, lastAppAnchor.position)
        outState.putInt(STATE_LAST_APP, lastAppAnchor.position)
        outState.putString(STATE_CARD_ORIGIN_KEY, cardOrigin.key)
        outState.putInt(STATE_CARD_ORIGIN_POS, cardOrigin.position)
        outState.putBoolean(STATE_DISMISSED, dismissedThisVisit)
        outState.putBoolean(STATE_NATIVE_ACCEPTED, nativeSelectionAccepted)
        outState.putBoolean(STATE_NATIVE_INCONCLUSIVE, nativeSettingsInconclusive)
        outState.putBoolean(STATE_ROLE_FAILED, roleLaunchFailed)
        outState.putBoolean(STATE_HOME_SETTINGS_FAILED, homeSettingsLaunchFailed)
        outState.putBoolean(STATE_ALT_SETTINGS_FAILED, alternateSettingsLaunchFailed)
        outState.putBoolean(STATE_MANUAL_PROMPT, manualPromptRequested)
        outState.putBoolean(STATE_PENDING_HOME_SETTINGS_RETURN, pendingHomeSettingsReturnCheck)
        outState.putString(STATE_PENDING_ACTION, pendingAction.name)
    }

    override fun onDestroy() {
        cancelAllAmbientCallbacks()
        unregisterTimeReceiver()
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        unregisterTvInputs?.invoke()
        unregisterTvInputs = null
        unregisterSyncListener?.invoke()
        unregisterSyncListener = null
        syncCoordinator.setHomeMoveActive(false)
        unregisterAlternateObserver?.invoke()
        unregisterAlternateObserver = null
        unregisterBack?.invoke()
        unregisterBack = null
        pending?.cancel(true)
        io.shutdown()
        super.onDestroy()
    }

    private companion object {
        const val SETTINGS_KEY = "settings"
        const val ALL_APPS_KEY = "all_apps"
        const val PROFILE_KEY = "profile"
        const val SETUP_PRIMARY_KEY = "setup_primary"
        const val SETUP_SKIP_KEY = "setup_skip"

        const val REQ_ROLE_HOME = 101
        const val REQ_HOME_SETTINGS = 102
        const val REQ_PROFILE = 103
        const val REQ_ALL_APPS = 104

        const val WAITING_TIMEOUT_MS = 5000L

        const val STATE_TARGET = "target"
        const val STATE_POSITION = "position"
        const val STATE_LAST_APP = "lastApp"
        const val STATE_LAST_APP_KEY = "lastAppKey"
        const val STATE_LAST_APP_POS = "lastAppPosition"
        const val STATE_CARD_ORIGIN_KEY = "cardOriginKey"
        const val STATE_CARD_ORIGIN_POS = "cardOriginPosition"
        const val STATE_DISMISSED = "dismissedThisVisit"
        const val STATE_NATIVE_ACCEPTED = "nativeSelectionAccepted"
        const val STATE_NATIVE_INCONCLUSIVE = "nativeSettingsInconclusive"
        const val STATE_ROLE_FAILED = "roleLaunchFailed"
        const val STATE_HOME_SETTINGS_FAILED = "homeSettingsLaunchFailed"
        const val STATE_ALT_SETTINGS_FAILED = "alternateSettingsLaunchFailed"
        const val STATE_MANUAL_PROMPT = "manualPromptRequested"
        const val STATE_PENDING_HOME_SETTINGS_RETURN = "pendingHomeSettingsReturnCheck"
        const val STATE_PENDING_ACTION = "pendingAction"
    }
}

internal data class HomeMoveStepResult<T>(
    val pageLayout: HomePageLayout<T>,
    val movingSections: List<HomeSection>?,
    val landedIndex: Int,
)

internal fun <T> applyHomeMoveStep(
    active: HomeProfile,
    apps: List<T>,
    pageLayout: HomePageLayout<T>,
    movingSections: List<HomeSection>?,
    installedKeys: ResolvedKeys,
    from: Int,
    to: Int,
    keyOf: (T) -> String,
): HomeMoveStepResult<T> {
    val movedKey = apps.getOrNull(from)?.let(keyOf)
    val nextSections: List<HomeSection>?
    val nextLayout: HomePageLayout<T>
    if (movingSections != null) {
        val movedSections = HomeSections.moveVisibleItem(
            sections = movingSections,
            visibleKeys = apps.map(keyOf),
            pages = pageLayout.pages,
            fromIndex = from,
            toIndex = to,
            keys = installedKeys,
        )
        nextSections = movedSections
        nextLayout = HomeSections.buildPages(
            active.copy(order = emptyList(), sections = movedSections),
            apps,
            keyOf,
            installedKeys,
        )
    } else {
        val reordered = apps.toMutableList().apply { add(to, removeAt(from)) }
        nextSections = null
        nextLayout = HomePageLayout(reordered, HomeSections.flatPages(reordered.size), emptyMap())
    }
    val nextVisible = nextLayout.visibleItems
    val landed = if (movedKey != null) {
        nextVisible.indexOfFirst { keyOf(it) == movedKey }.takeIf { it >= 0 }
            ?: if (nextVisible.isEmpty()) to else to.coerceIn(0, nextVisible.lastIndex)
    } else {
        to
    }
    return HomeMoveStepResult(nextLayout, nextSections, landed)
}

internal fun hasMissingRemoteThumbnails(
    profile: HomeProfile,
    syncSourceIdentity: String?,
    syncEnabled: Boolean,
    cache: ThumbnailCache,
): Boolean {
    if (profile.thumbnails.isEmpty()) return false
    return profile.thumbnails.values.any { spec ->
        val parsed = ThumbnailRules.parseSource(spec.source) ?: return@any false
        when (parsed) {
            is ThumbnailSource.LocalAsset -> false
            is ThumbnailSource.RepoAsset -> {
                if (!syncEnabled || syncSourceIdentity == null) return@any false
                !cache.hasCachedFile(ThumbnailCache.cacheKeyFor(spec.source, syncSourceIdentity))
            }
            is ThumbnailSource.LanUrl -> {
                !cache.hasCachedFile(ThumbnailCache.cacheKeyFor(spec.source, syncSourceIdentity))
            }
        }
    }
}
