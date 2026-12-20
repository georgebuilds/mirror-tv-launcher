package com.georgebuilds.tvhome.pilot

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.georgebuilds.tvhome.core.DeviceIdentity
import com.georgebuilds.tvhome.core.FleetDocument
import com.georgebuilds.tvhome.core.LanTransferHtml
import com.georgebuilds.tvhome.core.ProfileImport
import com.georgebuilds.tvhome.core.profilesync.GitBlob
import com.georgebuilds.tvhome.core.profilesync.ProviderStep
import com.georgebuilds.tvhome.core.profilesync.SyncSchedule
import com.georgebuilds.tvhome.core.profilesync.Validators
import java.io.ByteArrayInputStream
import java.util.Date
import java.util.concurrent.Executors

internal data class SyncConnectVersion(val connection: Long, val staged: Long, val credential: Long = 0L)

internal data class SyncConnectBaseline(
    val version: SyncConnectVersion,
    val config: ProfileSyncConfig,
    val staged: StagedRemote?,
)

/** Menu choices shared by rendering and actions. */
internal object ProfileSyncMenuActions {
    fun canSync(config: ProfileSyncConfig): Boolean = config.isConfigured && config.disconnectKeepChanges == null

    fun nextMode(config: ProfileSyncConfig): ProfileSyncMode =
        if (config.mode == ProfileSyncMode.AUTO) ProfileSyncMode.REVIEW else ProfileSyncMode.AUTO

    fun nextInterval(minutes: Int, delta: Int): Int {
        val intervals = SyncSchedule.INTERVAL_MINUTES
        val current = intervals.indexOf(minutes).takeIf { it >= 0 }
            ?: intervals.indexOf(SyncSchedule.DEFAULT_INTERVAL_MINUTES)
        return intervals[Math.floorMod(current + delta, intervals.size)]
    }
}

/** Owns one uncommitted Connect request. The screen owns the dialog and its input. */
internal class ProfileSyncMenuController(
    private val context: Context,
    private val coordinator: ProfileSyncCoordinator,
    private val configStore: ProfileSyncConfigStore,
    private val secretBox: SecretBox,
) {
    private val network = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    var current: ConnectRequest? = null
        private set

    class ConnectRequest(
        val pending: PendingProfileSyncSave,
        private val openingVersion: SyncConnectVersion,
    ) {
        @Volatile var baseline: SyncConnectBaseline? = null
            private set
        val version get() = baseline?.version ?: openingVersion
        val cancellation = OkHttpSyncTransport.CancellationHandle()
        private var committing = false

        @Synchronized
        fun copyReplacementSecret() = if (cancellation.isCancelled) null else pending.copySecret()

        @Synchronized
        fun beginCommit(): Boolean {
            if (cancellation.isCancelled || committing) return false
            committing = true
            return true
        }

        fun captureBaseline(initial: SyncConnectBaseline): Boolean {
            if (initial.version != openingVersion || cancellation.isCancelled) return false
            baseline = initial
            return true
        }

        fun allowRetry(next: SyncConnectBaseline) {
            val previous = baseline ?: return
            val versionAfterOwnAttempt = previous.version.copy(connection = previous.version.connection + 1)
            if (next == previous.copy(version = versionAfterOwnAttempt)) baseline = next
        }

        @Synchronized
        fun endCommit() {
            committing = false
            if (cancellation.isCancelled) pending.wipe()
        }

        @Synchronized
        fun cancel() {
            cancellation.cancel()
            if (!committing) pending.wipe()
        }
    }

    class ConnectPreview(
        val request: ConnectRequest,
        val imported: ProfileImport? = null,
        val fingerprint: String? = null,
        val validators: Validators? = null,
        val error: String? = null,
    )

    fun saveConfig(
        expected: ProfileSyncConfig,
        next: ProfileSyncConfig,
        version: Long,
        beforeSave: () -> Boolean = { true },
    ): Boolean = coordinator.changeConfiguration(version) {
        configStore.load() == expected && beforeSave() && configStore.save(next)
    } == true

    fun start(
        pending: PendingProfileSyncSave,
        complete: (ConnectRequest, Result<ConnectPreview>) -> Unit,
    ): ConnectRequest {
        cancel()
        val request = ConnectRequest(pending, coordinator.connectPreviewVersion())
        current = request
        network.execute {
            if (request.cancellation.isCancelled) return@execute
            val preview = runCatching {
                val baseline = coordinator.connectPreviewBaseline()
                check(request.captureBaseline(baseline))
                fetch(request, baseline.config)
            }
            main.post {
                if (current === request) complete(request, preview)
            }
        }
        return request
    }

    fun isCurrent(request: ConnectRequest): Boolean =
        current === request && request.version == coordinator.connectPreviewVersion()

    fun commit(
        request: ConnectRequest,
        layoutMatches: () -> Boolean,
        save: () -> SyncConnectOutcome,
    ): SyncConnectOutcome? {
        val baseline = request.baseline ?: return null
        var claimed = false
        var layoutChanged = false
        return try {
            val result = coordinator.changeConfiguration(baseline.version.connection, canCommit = claim@{
                if (baseline != coordinator.connectPreviewBaseline()) return@claim false
                layoutChanged = !layoutMatches()
                claimed = !layoutChanged && request.beginCommit()
                claimed
            }) {
                save().also { outcome ->
                    if (outcome == SyncConnectOutcome.CHANGED || outcome == SyncConnectOutcome.FAILED) {
                        request.allowRetry(coordinator.connectPreviewBaseline())
                    }
                }
            }
            if (layoutChanged) SyncConnectOutcome.CHANGED else result
        } finally {
            if (claimed) request.endCommit()
        }
    }

    fun cancel() {
        val request = current
        current = null
        request?.cancel()
    }

    fun close() {
        cancel()
        network.shutdownNow()
    }

    private fun fetch(request: ConnectRequest, existing: ProfileSyncConfig): ConnectPreview {
        val pending = request.pending
        val fetchSecret = when (pending.credentialAction) {
            LanCredentialAction.REPLACE -> request.copyReplacementSecret()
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
            coordinator.fetchOnce(pending.source, fetchSecret, cancellation = request.cancellation)
        } finally {
            fetchSecret?.wipe()
        }
        return when (step) {
            is ProviderStep.Fetched -> {
                val fingerprint = step.validators.blobId ?: GitBlob.sha1(step.bytes)
                try {
                    val imported = LayoutProfile.read(ByteArrayInputStream(step.bytes))
                    ConnectPreview(request, imported, fingerprint, step.validators.copy(blobId = fingerprint))
                } catch (error: Exception) {
                    ConnectPreview(request, error = LanTransferHtml.sanitizeError(error.message))
                }
            }
            is ProviderStep.Failed -> ConnectPreview(request, error = ProfileSyncLanHandler.friendlyErrorOf(step.error))
            is ProviderStep.NotModified -> ConnectPreview(request)
            is ProviderStep.Request -> ConnectPreview(request, error = "Too many requests.")
        }
    }

    fun loadBundle(): Pair<SyncUiSnapshot, FleetDocument?> {
        val syncSnapshot = coordinator.readSnapshot()
        val stagedDoc = if (syncSnapshot.staged != null && syncSnapshot.hasStagedFile) {
            coordinator.readStagedImport()?.toFleetDocument()
        } else {
            null
        }
        return syncSnapshot to stagedDoc
    }

    private fun formatRelativeAge(timestampMs: Long, now: Long): String {
        val elapsedMs = (now - timestampMs).coerceAtLeast(0L)
        val minutes = elapsedMs / SyncSchedule.MINUTE_MS
        return when {
            minutes < 1L -> context.getString(R.string.profile_sync_just_now)
            minutes < 60L -> context.getString(R.string.profile_sync_min_ago, minutes.toInt())
            minutes < 24L * 60L -> context.getString(R.string.profile_sync_hours_ago, (minutes / 60L).toInt())
            else -> context.getString(R.string.profile_sync_days_ago, (minutes / (24L * 60L)).toInt())
        }
    }

    fun formatStatus(
        sync: SyncUiSnapshot,
        doc: FleetDocument,
        identity: DeviceIdentity,
    ): String {
        if (sync.config.disconnectKeepChanges != null) {
            return context.getString(R.string.profile_sync_disconnect_failed)
        }
        if (!sync.config.isConfigured) {
            return context.getString(R.string.profile_sync_status_off)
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
            context.getString(R.string.profile_sync_status_paused)
        } else {
            when (sync.status.state) {
                SyncStatusState.DISABLED -> context.getString(R.string.profile_sync_status_off)
                SyncStatusState.CHECKING -> context.getString(R.string.profile_sync_status_checking)
                SyncStatusState.UP_TO_DATE -> buildString {
                    append(context.getString(R.string.profile_sync_status_up_to_date))
                    if (sync.status.at > 0L) {
                        append(" · ")
                        append(context.getString(R.string.profile_sync_checked_ago, formatRelativeAge(sync.status.at, now)))
                    }
                }
                SyncStatusState.STAGED -> context.getString(R.string.profile_sync_status_staged)
                SyncStatusState.DIVERGED -> context.getString(R.string.profile_sync_status_diverged)
                SyncStatusState.OFFLINE -> when {
                    sync.status.errorCode == SyncErrorCode.RATE_LIMITED && sync.status.nextAttemptAt != null -> {
                        val time = android.text.format.DateFormat.getTimeFormat(context)
                            .format(Date(sync.status.nextAttemptAt))
                        context.getString(R.string.profile_sync_status_rate_limited, time)
                    }
                    sync.status.lastSuccessAt != null -> {
                        context.getString(
                            R.string.profile_sync_status_offline_last,
                            formatRelativeAge(sync.status.lastSuccessAt, now),
                        )
                    }
                    else -> context.getString(R.string.profile_sync_status_offline)
                }
                SyncStatusState.INVALID -> when {
                    sync.status.errorCode == SyncErrorCode.TOO_LARGE -> context.getString(R.string.profile_sync_status_too_large)
                    !sync.invalidReason.isNullOrBlank() -> context.getString(
                        R.string.profile_sync_status_invalid_reason,
                        sync.invalidReason,
                    )
                    else -> context.getString(R.string.profile_sync_status_invalid)
                }
                SyncStatusState.NEEDS_ACTION -> when (sync.status.errorCode) {
                    SyncErrorCode.AUTH_401, SyncErrorCode.AUTH_403 -> context.getString(R.string.profile_sync_status_auth)
                    SyncErrorCode.NOT_FOUND -> context.getString(R.string.profile_sync_status_not_found)
                    SyncErrorCode.REDIRECTED -> context.getString(R.string.profile_sync_status_redirected)
                    SyncErrorCode.NEEDS_CREDENTIAL -> context.getString(R.string.profile_sync_status_needs_credential)
                    SyncErrorCode.PERMISSION_DENIED -> context.getString(R.string.profile_sync_status_permission)
                    else -> context.getString(R.string.profile_sync_status_attention)
                }
            }
        }
        return if (parts.isEmpty()) stateLine else "${parts.joinToString(" · ")} · $stateLine"
    }
}
