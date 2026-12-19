package com.georgebuilds.tvhome.pilot

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.PowerManager
import com.georgebuilds.tvhome.core.DeviceIdentity
import com.georgebuilds.tvhome.core.FleetDocument
import com.georgebuilds.tvhome.core.FleetProfile
import com.georgebuilds.tvhome.core.HomeEmptyState
import com.georgebuilds.tvhome.core.HomeProfile
import com.georgebuilds.tvhome.core.LanTransferHtml
import com.georgebuilds.tvhome.core.PrivateIpv4
import com.georgebuilds.tvhome.core.ProfileImport
import com.georgebuilds.tvhome.core.ProfilePatch
import com.georgebuilds.tvhome.core.profilesync.ConflictChoice
import com.georgebuilds.tvhome.core.profilesync.ConflictResolution
import com.georgebuilds.tvhome.core.profilesync.GitBlob
import com.georgebuilds.tvhome.core.profilesync.GitHubSource
import com.georgebuilds.tvhome.core.profilesync.GitLabSource
import com.georgebuilds.tvhome.core.profilesync.HttpAuth
import com.georgebuilds.tvhome.core.profilesync.HttpSource
import com.georgebuilds.tvhome.core.profilesync.ProfileSyncReconciler
import com.georgebuilds.tvhome.core.profilesync.ProviderStep
import com.georgebuilds.tvhome.core.profilesync.ReconcileDecision
import com.georgebuilds.tvhome.core.profilesync.SyncBackoff
import com.georgebuilds.tvhome.core.profilesync.SyncEngine
import com.georgebuilds.tvhome.core.profilesync.SyncError
import com.georgebuilds.tvhome.core.profilesync.SyncHolds
import com.georgebuilds.tvhome.core.profilesync.SyncHttp
import com.georgebuilds.tvhome.core.profilesync.SyncSchedule
import com.georgebuilds.tvhome.core.profilesync.SyncSecret
import com.georgebuilds.tvhome.core.profilesync.SyncSource
import com.georgebuilds.tvhome.core.profilesync.SyncSourceKind
import com.georgebuilds.tvhome.core.profilesync.Validators
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList

internal data class SyncUiSnapshot(
    val config: ProfileSyncConfig,
    val status: ProfileSyncStatus,
    val staged: StagedRemote?,
    val hasStagedFile: Boolean,
    val invalidReason: String?,
    val applied: AppliedRemote?,
)

/**
 * Lazy process-scoped coordinator for pull-based Profile Sync.
 *
 * Drives wake, Home-resume, interactive-only periodic ticks, and manual Sync now pulls on a
 * single background thread without WorkManager, wake locks, foreground services, or extra
 * permissions. Strict validation via [LayoutProfile.read] always runs before reconciliation, and
 * active on-TV UI holds defer automatic updates until the user finishes interacting.
 */
internal class ProfileSyncCoordinator internal constructor(
    context: Context,
    private val configStore: ProfileSyncConfigStore = ProfileSyncConfigStore(context),
    private val secretBox: SecretBox = SecretBox(context),
    private val layoutStore: LayoutStore = LayoutStore(context),
    private val identityPrefs: DeviceIdentityPrefs = DeviceIdentityPrefs(context),
    private val transport: OkHttpSyncTransport = OkHttpSyncTransport(),
    private val catalogReader: (HomeProfile) -> List<Target> = { profile ->
        context.applicationContext.readCatalog(profile, artwork = false).all
    },
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val randomDouble: () -> Double = { Math.random() },
    private val isInteractive: () -> Boolean = {
        val pm = context.applicationContext.getSystemService(PowerManager::class.java)
        pm?.isInteractive ?: true
    },
    private val hasLocalNetworkPermission: () -> Boolean = {
        Build.VERSION.SDK_INT < 37 ||
            context.applicationContext.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) ==
            PackageManager.PERMISSION_GRANTED
    },
    private val allowDebugLoopback: Boolean = isDebuggable(context),
    private val userAgent: String = SyncHttp.userAgent(readVersionName(context)),
    registerScreenReceiver: Boolean = true,
    private val thumbnailCache: ThumbnailCache? = null,
) {
    interface Listener {
        fun onSyncStateChanged() {}
        fun onRemoteAutoApplied(providerLabel: String) {}
    }

    internal enum class PullOutcome {
        SKIPPED,
        UP_TO_DATE,
        AUTO_APPLIED,
        STAGED,
        DEFERRED,
        DIVERGED,
        INVALID,
        OFFLINE,
        NEEDS_ACTION,
        CANCELLED,
    }

    private data class DeferredFetch(
        val sourceIdentity: String,
        val bytes: ByteArray,
        val fingerprint: String,
        val fetchedAt: Long,
    )

    private val appContext = context.applicationContext
    private val resolvedThumbCache by lazy { thumbnailCache ?: ThumbnailCache.get(appContext) }
    private val thumbnailFetcher by lazy {
        ThumbnailFetcher(
            cache = resolvedThumbCache,
            transport = transport.asTransport(),
            userAgent = userAgent,
            allowDebugLoopback = allowDebugLoopback,
        )
    }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val workerThread = HandlerThread("mirror-profile-sync").apply { start() }
    private val syncHandler = Handler(workerThread.looper)
    private val listeners = CopyOnWriteArrayList<Listener>()

    private val stateLock = Any()
    private val seedLock = Any()
    private var holds = SyncHolds()
    private var inFlight = false
    private var lastAttemptStartMs: Long? = null
    private var lastManualMs: Long? = null
    private var consecutiveFailures = 0
    private var wakeAttemptIndex = 0
    private var activeCancellation: OkHttpSyncTransport.CancellationHandle? = null
    private var cancelledByScreenOff = false
    private var deferredFetch: DeferredFetch? = null
    @Volatile private var lastInvalidReason: String? = null
    private var screenReceiverRegistered = false

    private val periodicRunnable = Runnable {
        if (!isInteractive()) return@Runnable
        executePull(manual = false, fromWake = false)
    }

    private val wakeRunnable = Runnable {
        if (!isInteractive()) return@Runnable
        executePull(manual = false, fromWake = true)
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_ON -> onScreenOn()
                Intent.ACTION_SCREEN_OFF -> onScreenOff()
            }
        }
    }

    init {
        if (registerScreenReceiver) {
            registerScreenEvents()
        }
    }

    private fun registerScreenEvents() {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        val registered = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                appContext.registerReceiver(screenReceiver, filter)
            }
            true
        }.getOrDefault(false)
        screenReceiverRegistered = registered
    }

    fun addListener(listener: Listener): () -> Unit {
        listeners.add(listener)
        return { listeners.remove(listener) }
    }

    fun setProfileScreenResumed(resumed: Boolean) = updateHolds { it.copy(profileScreenResumed = resumed) }

    fun setPreviewOpen(open: Boolean) = updateHolds { it.copy(previewOpen = open) }

    fun setPhoneEditorListening(listening: Boolean) = updateHolds { it.copy(phoneEditorListening = listening) }

    fun setHomeMoveActive(active: Boolean) = updateHolds { it.copy(homeMoveActive = active) }

    private fun updateHolds(transform: (SyncHolds) -> SyncHolds) {
        val shouldReplay = synchronized(stateLock) {
            val before = holds
            holds = transform(before)
            before.any && !holds.any && deferredFetch != null
        }
        if (shouldReplay) {
            syncHandler.post { replayDeferredBlocking() }
        }
    }

    fun scheduleDebugSeedCheck() {
        if (!isDebuggable(appContext)) return
        syncHandler.post { consumeDebugSeedIfPresent() }
    }

    fun onHomeResumed() {
        syncHandler.post {
            val seededPull = consumeDebugSeedIfPresent()
            if (seededPull) return@post
            val config = configStore.load()
            if (!config.enabled || config.source == null) {
                cancelTimersLocked()
                return@post
            }
            if (replayDeferredBlocking()) {
                return@post
            }
            if (!isInteractive()) return@post
            val shouldPull = synchronized(stateLock) {
                SyncSchedule.shouldPullOnResume(lastAttemptStartMs, nowMs(), inFlight)
            }
            if (shouldPull) {
                executePull(manual = false, fromWake = false)
            } else {
                ensurePeriodicScheduled(config)
            }
        }
    }

    fun syncNow(bypassFloor: Boolean = false): Boolean {
        val allowed = synchronized(stateLock) {
            bypassFloor || SyncSchedule.shouldPullManually(lastManualMs, nowMs(), inFlight)
        }
        if (!allowed) return false
        syncHandler.post {
            executePull(manual = true, fromWake = false, bypassManualFloor = bypassFloor)
        }
        return true
    }

    internal fun syncNowForPhone(): SyncUiSnapshot {
        val latch = java.util.concurrent.CountDownLatch(1)
        var snapshot: SyncUiSnapshot? = null
        syncHandler.post {
            try {
                executePull(
                    manual = true,
                    fromWake = false,
                    bypassManualFloor = false,
                    ignorePhoneEditorHold = true,
                )
                snapshot = readSnapshot()
            } finally {
                latch.countDown()
            }
        }
        latch.await(20L, java.util.concurrent.TimeUnit.SECONDS)
        return snapshot ?: readSnapshot()
    }

    internal fun fetchOnce(
        source: SyncSource,
        secret: com.georgebuilds.tvhome.core.profilesync.SyncSecret?,
        validators: Validators = Validators(),
    ): ProviderStep {
        val handle = OkHttpSyncTransport.CancellationHandle()
        return SyncEngine.run(
            source = source,
            validators = validators,
            secret = secret,
            transport = transport.asTransport(handle),
            nowMs = nowMs(),
            userAgent = userAgent,
            allowDebugLoopback = allowDebugLoopback,
        )
    }

    fun onConfigChanged() {
        syncHandler.post {
            val config = configStore.load()
            if (!config.enabled || config.source == null) {
                cancelInFlightAndTimers(markScreenOff = false)
                synchronized(stateLock) {
                    deferredFetch = null
                    consecutiveFailures = 0
                }
                if (config.source == null) {
                    lastInvalidReason = null
                    layoutStore.saveSyncStatus(ProfileSyncStatus(state = SyncStatusState.DISABLED, at = nowMs()))
                }
                notifyStateChanged()
                return@post
            }
            if (isInteractive()) {
                ensurePeriodicScheduled(config)
            }
            notifyStateChanged()
        }
    }

    /**
     * Cancels in-flight pulls and timers, clears Keystore credentials, clears `"sync"` config and
     * `staged.json`, resolves any local overrides per [keepOverrides], and wipes `sync/` ledger keys.
     */
    fun disconnect(keepOverrides: Boolean): Boolean {
        cancelInFlightAndTimers(markScreenOff = false)
        synchronized(stateLock) {
            deferredFetch = null
            consecutiveFailures = 0
            wakeAttemptIndex = 0
            lastAttemptStartMs = null
            lastManualMs = null
        }
        lastInvalidReason = null
        secretBox.clear()
        val configCleared = configStore.clear()
        val layoutCleared = layoutStore.resolveSyncDisable(keepChanges = keepOverrides, clearLedger = true)
        notifyStateChanged()
        return configCleared && layoutCleared
    }

    fun readSnapshot(): SyncUiSnapshot {
        val config = configStore.load()
        val status = layoutStore.syncStatus()
        val staged = layoutStore.stagedRemote()?.takeIf { config.source?.identity() == it.sourceIdentity }
        val hasFile = staged != null && configStore.hasStaged()
        val applied = layoutStore.appliedRemote()?.takeIf { config.source?.identity() == it.sourceIdentity }
        return SyncUiSnapshot(
            config = config,
            status = status,
            staged = if (hasFile) staged else null,
            hasStagedFile = hasFile,
            invalidReason = if (status.state == SyncStatusState.INVALID) lastInvalidReason else null,
            applied = applied,
        )
    }

    fun readStagedImport(): ProfileImport? {
        val bytes = configStore.readStaged() ?: return null
        return runCatching { LayoutProfile.read(ByteArrayInputStream(bytes)) }.getOrNull()
    }

    fun clearStagedFileOnly() {
        configStore.clearStaged()
    }

    fun applyStagedChoice(
        expectedActiveSlot: LayoutStore.StoredSlot,
        staged: StagedRemote,
        remoteDoc: FleetDocument,
        choice: ConflictChoice,
    ): LayoutStore.Result {
        val now = nowMs()
        val identity = identityPrefs.identity()
        val config = configStore.load()
        val nextTick = SyncBackoff.afterSuccess(config.intervalMinutes, now)
        val resolution = ProfileSyncReconciler.resolveConflictChoice(
            choice = choice,
            currentOverride = expectedActiveSlot.override,
            remoteDoc = remoteDoc,
            identity = identity,
            conflictingKeys = staged.conflicts,
            conflictingItemKeys = staged.conflictingItemKeys,
            remoteFingerprint = staged.fingerprint,
        )
        return when (resolution) {
            is ConflictResolution.Dismiss -> {
                val prev = layoutStore.syncStatus()
                val ok = layoutStore.recordDismissed(
                    fingerprint = resolution.dismissedFingerprint,
                    status = ProfileSyncStatus(
                        state = SyncStatusState.DIVERGED,
                        at = now,
                        lastSuccessAt = prev.lastSuccessAt ?: now,
                        nextAttemptAt = nextTick,
                        fingerprintShort = GitBlob.short(resolution.dismissedFingerprint),
                    ),
                )
                if (ok) {
                    configStore.clearStaged()
                    scheduleNextAttempt(config, nextTick, now)
                    notifyStateChanged()
                    LayoutStore.Result.SAVED
                } else {
                    LayoutStore.Result.FAILED
                }
            }
            is ConflictResolution.Apply -> {
                val appliedStatus = ProfileSyncStatus(
                    state = SyncStatusState.UP_TO_DATE,
                    at = now,
                    lastSuccessAt = now,
                    nextAttemptAt = nextTick,
                    fingerprintShort = GitBlob.short(staged.fingerprint),
                )
                val result = layoutStore.applyRemote(
                    expectedActiveSlot = expectedActiveSlot,
                    remoteDoc = remoteDoc,
                    nextOverride = resolution.nextOverride,
                    ledger = AppliedRemote(
                        fingerprint = staged.fingerprint,
                        at = now,
                        sourceIdentity = staged.sourceIdentity,
                    ),
                    status = appliedStatus,
                    clearStaged = true,
                )
                if (result == LayoutStore.Result.SAVED) {
                    configStore.clearStaged()
                    lastInvalidReason = null
                    synchronized(stateLock) {
                        deferredFetch = null
                        consecutiveFailures = 0
                    }
                    scheduleNextAttempt(config, nextTick, now)
                    prefetchThumbnailsForActive(config, manual = true)
                    notifyStateChanged()
                }
                result
            }
        }
    }

    internal fun onScreenOn() {
        syncHandler.post {
            val config = configStore.load()
            if (!config.enabled || config.source == null) return@post
            synchronized(stateLock) {
                wakeAttemptIndex = 0
                cancelledByScreenOff = false
            }
            syncHandler.removeCallbacks(wakeRunnable)
            val delay = SyncSchedule.wakeDelayMs(0) ?: return@post
            syncHandler.postDelayed(wakeRunnable, delay)
        }
    }

    internal fun onScreenOff() {
        cancelInFlightAndTimers(markScreenOff = true)
    }

    private fun cancelInFlightAndTimers(markScreenOff: Boolean) {
        val handle = synchronized(stateLock) {
            if (markScreenOff) cancelledByScreenOff = true
            activeCancellation
        }
        cancelTimersLocked()
        handle?.cancel()
        transport.cancelAll()
    }

    private fun cancelTimersLocked() {
        syncHandler.removeCallbacks(periodicRunnable)
        syncHandler.removeCallbacks(wakeRunnable)
    }

    internal fun pullOnceBlocking(
        manual: Boolean = true,
        fromWake: Boolean = false,
        bypassManualFloor: Boolean = true,
    ): PullOutcome = executePull(manual = manual, fromWake = fromWake, bypassManualFloor = bypassManualFloor)

    internal fun replayDeferredBlocking(): Boolean {
        val pending = synchronized(stateLock) {
            if (holds.any) return false
            deferredFetch
        } ?: return false
        val config = configStore.load()
        val source = config.source ?: run {
            synchronized(stateLock) { deferredFetch = null }
            return false
        }
        if (!config.enabled || source.identity() != pending.sourceIdentity) {
            synchronized(stateLock) { deferredFetch = null }
            return false
        }
        val imported = runCatching {
            LayoutProfile.read(ByteArrayInputStream(pending.bytes))
        }.getOrNull() ?: run {
            synchronized(stateLock) { deferredFetch = null }
            return false
        }
        val outcome = reconcileFetched(
            config = config,
            source = source,
            bytes = pending.bytes,
            imported = imported,
            fingerprint = pending.fingerprint,
            now = nowMs(),
            prevStatus = layoutStore.syncStatus(),
            ignoreProfileScreenHold = false,
        )
        return outcome != PullOutcome.DEFERRED
    }

    private fun executePull(
        manual: Boolean,
        fromWake: Boolean,
        bypassManualFloor: Boolean = false,
        ignorePhoneEditorHold: Boolean = false,
    ): PullOutcome {
        val config = configStore.load()
        val source = config.source ?: return PullOutcome.SKIPPED
        if (!manual && !config.enabled) return PullOutcome.SKIPPED

        val now = nowMs()
        val handle: OkHttpSyncTransport.CancellationHandle
        synchronized(stateLock) {
            if (inFlight) return PullOutcome.SKIPPED
            if (manual && !bypassManualFloor && !SyncSchedule.shouldPullManually(lastManualMs, now, false)) {
                return PullOutcome.SKIPPED
            }
            inFlight = true
            lastAttemptStartMs = now
            if (manual) lastManualMs = now
            cancelledByScreenOff = false
            handle = OkHttpSyncTransport.CancellationHandle()
            activeCancellation = handle
        }

        try {
            if (requiresLocalNetworkPermission(source) && !hasLocalNetworkPermission()) {
                val prev = layoutStore.syncStatus()
                layoutStore.saveSyncStatus(
                    ProfileSyncStatus(
                        state = SyncStatusState.NEEDS_ACTION,
                        at = now,
                        lastSuccessAt = prev.lastSuccessAt,
                        errorCode = SyncErrorCode.PERMISSION_DENIED,
                        fingerprintShort = prev.fingerprintShort,
                    ),
                )
                notifyStateChanged()
                return PullOutcome.NEEDS_ACTION
            }

            val secret = resolveSecret(config, source, now)
            if (secret is SecretLookup.NeedsReentry) {
                return PullOutcome.NEEDS_ACTION
            }
            val activeSecret = (secret as SecretLookup.Ready).secret

            val prevStatus = layoutStore.syncStatus()
            layoutStore.saveSyncStatus(
                prevStatus.copy(
                    state = SyncStatusState.CHECKING,
                    at = now,
                ),
            )
            notifyStateChanged()

            val validators = if (manual) Validators() else layoutStore.validators(source.identity())
            val step = try {
                SyncEngine.run(
                    source = source,
                    validators = validators,
                    secret = activeSecret,
                    transport = transport.asTransport(handle),
                    nowMs = now,
                    userAgent = userAgent,
                    allowDebugLoopback = allowDebugLoopback,
                )
            } finally {
                activeSecret?.wipe()
            }

            if (synchronized(stateLock) { cancelledByScreenOff }) {
                layoutStore.saveSyncStatus(prevStatus)
                return PullOutcome.CANCELLED
            }

            return when (step) {
                is ProviderStep.NotModified -> handleNotModified(config, source, step.validators, prevStatus, nowMs())
                is ProviderStep.Failed -> handleFailed(config, step.error, prevStatus, nowMs(), fromWake)
                is ProviderStep.Fetched -> handleFetched(
                    config, source, step, prevStatus, nowMs(), manual, ignorePhoneEditorHold,
                )
                is ProviderStep.Request -> handleFailed(
                    config,
                    SyncError.Invalid("Too many requests."),
                    prevStatus,
                    nowMs(),
                    fromWake,
                )
            }
        } finally {
            synchronized(stateLock) {
                inFlight = false
                if (activeCancellation === handle) activeCancellation = null
            }
        }
    }

    private sealed interface SecretLookup {
        data class Ready(val secret: com.georgebuilds.tvhome.core.profilesync.SyncSecret?) : SecretLookup
        data object NeedsReentry : SecretLookup
    }

    private fun resolveSecret(config: ProfileSyncConfig, source: SyncSource, now: Long): SecretLookup {
        val requiresAuth = source is HttpSource && source.auth != HttpAuth.None
        if (config.credential.state == StoredCredentialState.NEEDS_REENTRY) {
            recordNeedsCredential(now)
            return SecretLookup.NeedsReentry
        }
        if (config.credential.state == StoredCredentialState.STORED || requiresAuth) {
            return when (val read = secretBox.read(source.credentialScope())) {
                is SecretBox.ReadResult.Found -> SecretLookup.Ready(read.secret)
                SecretBox.ReadResult.NeedsReentry -> {
                    configStore.save(config.copy(credential = StoredCredentialMeta.needsReentry(config.credential)))
                    recordNeedsCredential(now)
                    SecretLookup.NeedsReentry
                }
                SecretBox.ReadResult.Absent -> {
                    if (requiresAuth) {
                        recordNeedsCredential(now)
                        SecretLookup.NeedsReentry
                    } else {
                        SecretLookup.Ready(null)
                    }
                }
            }
        }
        return SecretLookup.Ready(null)
    }

    private fun recordNeedsCredential(now: Long) {
        val prev = layoutStore.syncStatus()
        layoutStore.saveSyncStatus(
            ProfileSyncStatus(
                state = SyncStatusState.NEEDS_ACTION,
                at = now,
                lastSuccessAt = prev.lastSuccessAt,
                errorCode = SyncErrorCode.NEEDS_CREDENTIAL,
                fingerprintShort = prev.fingerprintShort,
            ),
        )
        notifyStateChanged()
    }

    private fun handleNotModified(
        config: ProfileSyncConfig,
        source: SyncSource,
        nextValidators: Validators,
        prevStatus: ProfileSyncStatus,
        now: Long,
    ): PullOutcome {
        val staged = layoutStore.stagedRemote()?.takeIf { it.sourceIdentity == source.identity() && configStore.hasStaged() }
        val ledger = layoutStore.syncLedger()
        val sameAppliedBlob = ledger.sourceIdentity == source.identity() &&
            ledger.appliedFingerprint != null &&
            nextValidators.blobId == ledger.appliedFingerprint
        val invalidUnapplied = prevStatus.state == SyncStatusState.INVALID && !sameAppliedBlob
        if (!invalidUnapplied) {
            layoutStore.saveValidators(source.identity(), nextValidators)
            synchronized(stateLock) {
                consecutiveFailures = 0
                wakeAttemptIndex = 0
            }
        }
        val nextTick = SyncBackoff.afterSuccess(config.intervalMinutes, now)
        val shortFp = (nextValidators.blobId ?: ledger.appliedFingerprint)?.let(GitBlob::short) ?: prevStatus.fingerprintShort
        val state = when {
            invalidUnapplied -> SyncStatusState.INVALID
            staged != null -> SyncStatusState.STAGED
            ledger.sourceIdentity == source.identity() &&
                ledger.dismissedFingerprint != null &&
                ledger.dismissedFingerprint != ledger.appliedFingerprint &&
                (nextValidators.blobId == null || nextValidators.blobId == ledger.dismissedFingerprint) ->
                SyncStatusState.DIVERGED
            else -> SyncStatusState.UP_TO_DATE
        }
        layoutStore.saveSyncStatus(
            ProfileSyncStatus(
                state = state,
                at = now,
                lastSuccessAt = if (invalidUnapplied) prevStatus.lastSuccessAt else now,
                errorCode = if (invalidUnapplied) prevStatus.errorCode ?: SyncErrorCode.INVALID else null,
                nextAttemptAt = nextTick,
                fingerprintShort = shortFp,
            ),
        )
        scheduleNextAttempt(config, nextTick, now)
        notifyStateChanged()
        return when (state) {
            SyncStatusState.INVALID -> PullOutcome.INVALID
            SyncStatusState.STAGED -> PullOutcome.STAGED
            SyncStatusState.DIVERGED -> PullOutcome.DIVERGED
            else -> PullOutcome.UP_TO_DATE
        }
    }

    private fun handleFailed(
        config: ProfileSyncConfig,
        error: SyncError,
        prevStatus: ProfileSyncStatus,
        now: Long,
        fromWake: Boolean,
    ): PullOutcome {
        val failures = synchronized(stateLock) { ++consecutiveFailures }
        val (statusState, errorCode) = mapError(error)
        if (error is SyncError.Invalid) {
            lastInvalidReason = LanTransferHtml.sanitizeError(error.reason)
        }
        val wakeRetryDelay = if (fromWake && (error == SyncError.Offline || error == SyncError.Timeout)) {
            synchronized(stateLock) {
                SyncSchedule.wakeDelayMs(++wakeAttemptIndex)
            }
        } else {
            null
        }
        val nextAt = if (wakeRetryDelay != null) {
            now + wakeRetryDelay
        } else {
            SyncBackoff.afterFailure(error, failures, config.intervalMinutes, now, randomDouble())
        }
        layoutStore.saveSyncStatus(
            ProfileSyncStatus(
                state = statusState,
                at = now,
                lastSuccessAt = prevStatus.lastSuccessAt,
                errorCode = errorCode,
                nextAttemptAt = nextAt,
                fingerprintShort = prevStatus.fingerprintShort,
            ),
        )
        if (wakeRetryDelay != null && isInteractive() && config.enabled) {
            syncHandler.removeCallbacks(wakeRunnable)
            syncHandler.postDelayed(wakeRunnable, wakeRetryDelay)
        } else {
            scheduleNextAttempt(config, nextAt, now)
        }
        notifyStateChanged()
        return when (statusState) {
            SyncStatusState.INVALID -> PullOutcome.INVALID
            SyncStatusState.NEEDS_ACTION -> PullOutcome.NEEDS_ACTION
            else -> PullOutcome.OFFLINE
        }
    }

    private fun handleFetched(
        config: ProfileSyncConfig,
        source: SyncSource,
        fetched: ProviderStep.Fetched,
        prevStatus: ProfileSyncStatus,
        now: Long,
        manual: Boolean,
        ignorePhoneEditorHold: Boolean = false,
    ): PullOutcome {
        val fingerprint = fetched.validators.blobId ?: GitBlob.sha1(fetched.bytes)
        val validatorsWithBlob = fetched.validators.copy(blobId = fingerprint)

        val imported = try {
            LayoutProfile.read(ByteArrayInputStream(fetched.bytes))
        } catch (error: Exception) {
            val sanitized = LanTransferHtml.sanitizeError(error.message)
            lastInvalidReason = sanitized
            val failures = synchronized(stateLock) { ++consecutiveFailures }
            val nextAt = SyncBackoff.afterFailure(
                SyncError.Invalid(sanitized),
                failures,
                config.intervalMinutes,
                now,
                randomDouble(),
            )
            layoutStore.saveSyncStatus(
                ProfileSyncStatus(
                    state = SyncStatusState.INVALID,
                    at = now,
                    lastSuccessAt = prevStatus.lastSuccessAt,
                    errorCode = SyncErrorCode.INVALID,
                    nextAttemptAt = nextAt,
                    fingerprintShort = GitBlob.short(fingerprint),
                ),
            )
            scheduleNextAttempt(config, nextAt, now)
            notifyStateChanged()
            return PullOutcome.INVALID
        }

        layoutStore.saveValidators(source.identity(), validatorsWithBlob)
        lastInvalidReason = null
        synchronized(stateLock) {
            consecutiveFailures = 0
            wakeAttemptIndex = 0
        }
        return reconcileFetched(
            config = config,
            source = source,
            bytes = fetched.bytes,
            imported = imported,
            fingerprint = fingerprint,
            now = now,
            prevStatus = prevStatus,
            ignoreProfileScreenHold = manual,
            ignorePhoneEditorHold = ignorePhoneEditorHold,
            manual = manual,
        )
    }

    private fun reconcileFetched(
        config: ProfileSyncConfig,
        source: SyncSource,
        bytes: ByteArray,
        imported: ProfileImport,
        fingerprint: String,
        now: Long,
        prevStatus: ProfileSyncStatus,
        ignoreProfileScreenHold: Boolean,
        ignorePhoneEditorHold: Boolean = false,
        manual: Boolean = false,
    ): PullOutcome {
        val nextTick = SyncBackoff.afterSuccess(config.intervalMinutes, now)
        val shortFp = GitBlob.short(fingerprint)
        for (attempt in 0 until 2) {
            val state = layoutStore.state()
            val ledger = layoutStore.syncLedger()
            val currentResolved = FleetProfile.resolve(state.activeSlot.document, state.identity)
            val catalog = catalogReader(state.active)
            val installedIds = catalog.map { it.key }
            val currentKeys = currentResolved.resolvedKeys(catalog)
            val remoteDoc = imported.proposeDocument(currentResolved, installedIds, currentKeys)
            val remoteResolved = FleetProfile.resolve(remoteDoc, state.identity)
            val candidateOverride = FleetProfile.prune(state.activeSlot.override, remoteResolved)
            val candidateEffective = FleetProfile.apply(remoteResolved, candidateOverride)
            val candidateKeys = candidateEffective.resolvedKeys(catalog)
            val visibleCount = catalog.count { candidateEffective.isOnHome(it, candidateKeys) }
            val emptyHome = HomeEmptyState.of(catalog.size, visibleCount) == HomeEmptyState.ALL_APPS_HIDDEN
            val panelSourcesChanged = ProfileSyncReconciler.panelSourcesChanged(state.active, candidateEffective)
            val thumbnailSourcesChanged = ProfileSyncReconciler.thumbnailSourcesChanged(state.active, candidateEffective)
            val activeHolds = synchronized(stateLock) {
                holds.copy(
                    profileScreenResumed = if (ignoreProfileScreenHold) false else holds.profileScreenResumed,
                    phoneEditorListening = if (ignorePhoneEditorHold) false else holds.phoneEditorListening,
                )
            }

            when (
                val decision = ProfileSyncReconciler.decide(
                    mode = config.mode,
                    ledger = ledger,
                    currentDoc = state.activeSlot.document,
                    currentOverride = state.activeSlot.override,
                    remoteDoc = remoteDoc,
                    remoteFingerprint = fingerprint,
                    identity = state.identity,
                    emptyHome = emptyHome,
                    panelSourcesChanged = panelSourcesChanged,
                    holds = activeHolds,
                    sourceIdentity = source.identity(),
                    thumbnailSourcesChanged = thumbnailSourcesChanged,
                )
            ) {
                ReconcileDecision.Noop -> {
                    synchronized(stateLock) { deferredFetch = null }
                    val isDismissed = ledger.sourceIdentity == source.identity() &&
                        ledger.dismissedFingerprint == fingerprint &&
                        ledger.appliedFingerprint != fingerprint
                    val nextState = if (isDismissed) SyncStatusState.DIVERGED else SyncStatusState.UP_TO_DATE
                    val nextStatus = ProfileSyncStatus(
                        state = nextState,
                        at = now,
                        lastSuccessAt = now,
                        nextAttemptAt = nextTick,
                        fingerprintShort = shortFp,
                    )
                    if (!isDismissed) {
                        configStore.clearStaged()
                        layoutStore.clearStagedRemote(nextStatus)
                    } else {
                        layoutStore.saveSyncStatus(nextStatus)
                    }
                    scheduleNextAttempt(config, nextTick, now)
                    if (manual) {
                        prefetchThumbnailsForActive(config, manual = true)
                    }
                    notifyStateChanged()
                    return if (isDismissed) PullOutcome.DIVERGED else PullOutcome.UP_TO_DATE
                }
                ReconcileDecision.Defer -> {
                    synchronized(stateLock) {
                        deferredFetch = DeferredFetch(source.identity(), bytes, fingerprint, now)
                    }
                    layoutStore.saveSyncStatus(prevStatus)
                    notifyStateChanged()
                    return PullOutcome.DEFERRED
                }
                is ReconcileDecision.AutoApply -> {
                    val appliedStatus = ProfileSyncStatus(
                        state = SyncStatusState.UP_TO_DATE,
                        at = now,
                        lastSuccessAt = now,
                        nextAttemptAt = nextTick,
                        fingerprintShort = shortFp,
                    )
                    val applied = layoutStore.applyRemote(
                        expectedActiveSlot = state.activeSlot,
                        remoteDoc = remoteDoc,
                        nextOverride = decision.prunedOverride,
                        ledger = AppliedRemote(
                            fingerprint = fingerprint,
                            at = now,
                            sourceIdentity = source.identity(),
                        ),
                        status = appliedStatus,
                        clearStaged = true,
                    )
                    when (applied) {
                        LayoutStore.Result.SAVED -> {
                            synchronized(stateLock) { deferredFetch = null }
                            configStore.clearStaged()
                            scheduleNextAttempt(config, nextTick, now)
                            prefetchThumbnailsForActive(config, manual = manual)
                            notifyStateChanged()
                            notifyRemoteAutoApplied(providerShortName(source))
                            return PullOutcome.AUTO_APPLIED
                        }
                        LayoutStore.Result.CHANGED -> continue
                        LayoutStore.Result.FAILED -> {
                            scheduleNextAttempt(config, nextTick, now)
                            notifyStateChanged()
                            return PullOutcome.OFFLINE
                        }
                    }
                }
                is ReconcileDecision.Stage -> {
                    synchronized(stateLock) { deferredFetch = null }
                    if (!configStore.writeStaged(bytes)) {
                        notifyStateChanged()
                        return PullOutcome.OFFLINE
                    }
                    val staged = StagedRemote(
                        fingerprint = fingerprint,
                        fetchedAt = now,
                        reason = decision.reason,
                        conflicts = decision.conflictingKeys,
                        conflictingItemKeys = decision.conflictingItemKeys,
                        sourceIdentity = source.identity(),
                    )
                    val stagedStatus = ProfileSyncStatus(
                        state = SyncStatusState.STAGED,
                        at = now,
                        lastSuccessAt = now,
                        nextAttemptAt = nextTick,
                        fingerprintShort = shortFp,
                    )
                    layoutStore.saveStagedRemote(staged, stagedStatus)
                    scheduleNextAttempt(config, nextTick, now)
                    notifyStateChanged()
                    return PullOutcome.STAGED
                }
            }
        }
        // Lost compare-and-set twice concurrently; defer until next tick or hold clear.
        synchronized(stateLock) {
            deferredFetch = DeferredFetch(source.identity(), bytes, fingerprint, now)
        }
        return PullOutcome.DEFERRED
    }

    fun prefetchThumbnailsForCurrentState() {
        syncHandler.post {
            prefetchThumbnailsForActive(configStore.load(), manual = false)
        }
    }

    private fun prefetchThumbnailsForActive(config: ProfileSyncConfig, manual: Boolean = false) {
        val state = runCatching { layoutStore.state() }.getOrNull() ?: return
        if (state.active.thumbnails.isEmpty()) return
        val (source, secretCopy) = resolveThumbnailPrefetchAuth(config, manual, secretBox::read)
        thumbnailFetcher.prefetchAsync(
            profile = state.active,
            undoProfile = state.undo,
            syncSource = source,
            secretCopy = secretCopy,
            onAnyUpdated = ::notifyStateChanged,
            cacheSyncId = config.source?.identity(),
        )
    }

    private fun ensurePeriodicScheduled(config: ProfileSyncConfig) {
        val now = nowMs()
        scheduleNextAttempt(config, SyncSchedule.nextTickMs(config.intervalMinutes, now), now)
    }

    private fun scheduleNextAttempt(config: ProfileSyncConfig, nextAtMs: Long?, now: Long) {
        syncHandler.removeCallbacks(periodicRunnable)
        if (nextAtMs == null || !config.enabled || config.source == null || !isInteractive()) return
        val delay = (nextAtMs - now).coerceAtLeast(1_000L)
        syncHandler.postDelayed(periodicRunnable, delay)
    }

    private fun notifyStateChanged() {
        mainHandler.post {
            for (listener in listeners) {
                listener.onSyncStateChanged()
            }
        }
    }

    private fun notifyRemoteAutoApplied(providerLabel: String) {
        mainHandler.post {
            for (listener in listeners) {
                listener.onRemoteAutoApplied(providerLabel)
            }
        }
    }

    /**
     * Debug-only seed file hook (`files/debug-sync-seed.json`) for emulator and instrumentation
     * journeys. Strictly inactive in release builds (`FLAG_DEBUGGABLE == 0`).
     */
    internal fun consumeDebugSeedIfPresent(): Boolean {
        if (!isDebuggable(appContext)) return false
        val pullNow = synchronized(seedLock) {
            val seedFile = File(appContext.filesDir, DEBUG_SEED_FILE)
            if (!seedFile.isFile) return false
            val raw = runCatching { seedFile.readText(Charsets.UTF_8) }.getOrNull()
            seedFile.delete()
            if (raw.isNullOrBlank()) return false
            val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return false
            if (obj.optBoolean("disconnect", false)) {
                disconnect(keepOverrides = obj.optBoolean("keepOverrides", true))
                return true
            }
            if (obj.has("tvName")) {
                val nextTvName = if (obj.isNull("tvName")) null else obj.optString("tvName", "").takeIf { it.isNotEmpty() }
                if (nextTvName == null || FleetProfile.isValidDeviceId(nextTvName)) {
                    identityPrefs.setTvName(nextTvName)
                }
            }
            val sourceObj = obj.optJSONObject("source")
            val source = sourceObj?.let(::parseSeedSource)
            if (source != null) {
                val mode = ProfileSyncMode.of(obj.optString("mode", "auto")) ?: ProfileSyncMode.AUTO
                val interval = SyncSchedule.interval(obj.optInt("intervalMinutes", SyncSchedule.DEFAULT_INTERVAL_MINUTES))
                val enabled = obj.optBoolean("enabled", true)
                configStore.save(
                    ProfileSyncConfig(
                        enabled = enabled,
                        mode = mode,
                        intervalMinutes = interval,
                        source = source,
                    ),
                )
                if (obj.optBoolean("clearLedger", false)) {
                    configStore.clearStaged()
                    layoutStore.clearSyncLedger()
                }
                notifyStateChanged()
            }
            obj.optBoolean("pullNow", false)
        }
        if (pullNow) {
            executePull(manual = true, fromWake = false, bypassManualFloor = true)
            return true
        }
        return false
    }

    private fun parseSeedSource(obj: JSONObject): SyncSource? = when (SyncSourceKind.of(obj.optString("kind", ""))) {
        SyncSourceKind.GITHUB -> {
            val owner = obj.optString("owner", "")
            val repo = obj.optString("repo", "")
            val ref = obj.optString("ref", "main")
            val path = obj.optString("path", "")
            if (owner.isEmpty() || repo.isEmpty() || path.isEmpty()) null else GitHubSource(owner, repo, ref, path)
        }
        SyncSourceKind.GITLAB -> {
            val baseUrl = obj.optString("baseUrl", GitLabSource.DEFAULT_BASE_URL)
            val project = obj.optString("project", "")
            val ref = obj.optString("ref", "main")
            val path = obj.optString("path", "")
            if (project.isEmpty() || path.isEmpty()) null else GitLabSource(baseUrl, project, ref, path)
        }
        SyncSourceKind.HTTP -> {
            val url = obj.optString("url", "")
            if (url.isEmpty()) null else HttpSource(url, HttpAuth.None)
        }
        null -> null
    }

    internal fun shutdown() {
        cancelInFlightAndTimers(markScreenOff = false)
        if (screenReceiverRegistered) {
            screenReceiverRegistered = false
            runCatching { appContext.unregisterReceiver(screenReceiver) }
        }
        workerThread.quitSafely()
    }

    internal companion object {
        const val DEBUG_SEED_FILE = "debug-sync-seed.json"

        @Volatile private var instance: ProfileSyncCoordinator? = null

        fun get(context: Context): ProfileSyncCoordinator =
            instance ?: synchronized(this) {
                instance ?: ProfileSyncCoordinator(context.applicationContext).also { instance = it }
            }

        internal fun isDebuggable(context: Context): Boolean =
            (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

        internal fun readVersionName(context: Context): String = runCatching {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            info.versionName?.takeIf { it.isNotBlank() } ?: "dev"
        }.getOrDefault("dev")

        internal fun resolveThumbnailPrefetchAuth(
            config: ProfileSyncConfig,
            manual: Boolean,
            readSecret: (String) -> SecretBox.ReadResult,
        ): Pair<SyncSource?, SyncSecret?> {
            val source = if (config.enabled || manual) config.source else null
            val secretCopy = if (source != null && config.credential.state == StoredCredentialState.STORED) {
                (readSecret(source.credentialScope()) as? SecretBox.ReadResult.Found)?.secret
            } else {
                null
            }
            return source to secretCopy
        }

        internal fun requiresLocalNetworkPermission(source: SyncSource): Boolean {
            if (source !is HttpSource) return false
            val uri = runCatching { URI(source.url) }.getOrNull() ?: return false
            if (!uri.scheme.equals("http", ignoreCase = true)) return false
            val host = uri.host ?: return false
            return PrivateIpv4.isRfc1918(host)
        }

        internal fun providerShortName(source: SyncSource): String = when (source) {
            is GitHubSource -> "GitHub"
            is GitLabSource -> "GitLab"
            is HttpSource -> "URL"
        }

        internal fun mapError(error: SyncError): Pair<SyncStatusState, SyncErrorCode> = when (error) {
            SyncError.Offline -> SyncStatusState.OFFLINE to SyncErrorCode.OFFLINE
            SyncError.Timeout -> SyncStatusState.OFFLINE to SyncErrorCode.TIMEOUT
            is SyncError.Server -> SyncStatusState.OFFLINE to SyncErrorCode.SERVER
            is SyncError.RateLimited -> SyncStatusState.OFFLINE to SyncErrorCode.RATE_LIMITED
            is SyncError.Auth -> SyncStatusState.NEEDS_ACTION to if (error.code == 401) {
                SyncErrorCode.AUTH_401
            } else {
                SyncErrorCode.AUTH_403
            }
            SyncError.NotFound -> SyncStatusState.NEEDS_ACTION to SyncErrorCode.NOT_FOUND
            is SyncError.Redirected -> SyncStatusState.NEEDS_ACTION to SyncErrorCode.REDIRECTED
            SyncError.NeedsCredential -> SyncStatusState.NEEDS_ACTION to SyncErrorCode.NEEDS_CREDENTIAL
            SyncError.TooLarge -> SyncStatusState.INVALID to SyncErrorCode.TOO_LARGE
            is SyncError.Invalid -> SyncStatusState.INVALID to SyncErrorCode.INVALID
        }
    }
}
