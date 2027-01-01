package com.georgebuilds.tvhome.pilot

import android.content.Context
import android.os.Looper
import com.georgebuilds.tvhome.core.AmbientConfig
import com.georgebuilds.tvhome.core.DeviceIdentity
import com.georgebuilds.tvhome.core.FleetDocument
import com.georgebuilds.tvhome.core.FleetProfile
import com.georgebuilds.tvhome.core.HomeAppearance
import com.georgebuilds.tvhome.core.HomeProfile
import com.georgebuilds.tvhome.core.HomeSection
import com.georgebuilds.tvhome.core.ProfileKey
import com.georgebuilds.tvhome.core.ProfilePatch
import com.georgebuilds.tvhome.core.ScreenRestPatch
import com.georgebuilds.tvhome.core.profilesync.StageReason
import com.georgebuilds.tvhome.core.profilesync.SyncLedger
import com.georgebuilds.tvhome.core.profilesync.Validators
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal enum class SyncStatusState(val value: String) {
    DISABLED("disabled"),
    CHECKING("checking"),
    UP_TO_DATE("up_to_date"),
    STAGED("staged"),
    DIVERGED("diverged"),
    OFFLINE("offline"),
    INVALID("invalid"),
    NEEDS_ACTION("needs_action"),
    ;

    companion object {
        fun of(value: String?): SyncStatusState? = entries.firstOrNull { it.value == value }
    }
}

internal enum class SyncErrorCode(val value: String) {
    OFFLINE("offline"),
    TIMEOUT("timeout"),
    AUTH_401("auth_401"),
    AUTH_403("auth_403"),
    NOT_FOUND("not_found"),
    RATE_LIMITED("rate_limited"),
    TOO_LARGE("too_large"),
    REDIRECTED("redirected"),
    SERVER("server"),
    INVALID("invalid"),
    NEEDS_CREDENTIAL("needs_credential"),
    PERMISSION_DENIED("permission_denied"),
    ;

    companion object {
        fun of(value: String?): SyncErrorCode? = entries.firstOrNull { it.value == value }
    }
}

internal data class AppliedRemote(
    val fingerprint: String,
    val at: Long,
    val sourceIdentity: String,
)

/**
 * Persisted Profile Sync status summary. Holds enums, timestamps, and short blob refs only;
 * never stores server error bodies or tokens.
 */
internal data class ProfileSyncStatus(
    val state: SyncStatusState = SyncStatusState.DISABLED,
    val at: Long = 0L,
    val lastSuccessAt: Long? = null,
    val errorCode: SyncErrorCode? = null,
    val nextAttemptAt: Long? = null,
    val fingerprintShort: String? = null,
)

internal data class StagedRemote(
    val fingerprint: String,
    val fetchedAt: Long,
    val reason: StageReason,
    val conflicts: Set<ProfileKey>,
    val conflictingItemKeys: Set<String> = emptySet(),
    val sourceIdentity: String,
)

internal class LayoutStore(
    context: Context,
    private val identityPrefs: DeviceIdentityPrefs = DeviceIdentityPrefs(context),
    private val isSyncActive: () -> Boolean = { ProfileSyncConfigStore(context).load().enabled },
) {
    private val prefs by lazy { context.applicationContext.getSharedPreferences("layout", Context.MODE_PRIVATE) }
    private val syncConfig by lazy { ProfileSyncConfigStore(context) }

    data class StoredSlot(
        val document: FleetDocument,
        val override: ProfilePatch = ProfilePatch.EMPTY,
        val wallpaperSourceKey: String? = null,
    ) {
        fun effective(identity: DeviceIdentity): HomeProfile =
            FleetProfile.apply(FleetProfile.resolve(document, identity), override)

        fun standalone(identity: DeviceIdentity): StoredSlot =
            copy(document = FleetProfile.fold(document, identity, override), override = ProfilePatch.EMPTY)
    }

    data class UndoEntry(
        val slot: StoredSlot,
        val restoreTvName: Boolean = false,
        val previousTvName: String? = null,
    ) {
        fun effective(identity: DeviceIdentity): HomeProfile = slot.effective(restoredIdentity(identity))

        fun standalone(identity: DeviceIdentity): UndoEntry = copy(slot = slot.standalone(restoredIdentity(identity)))

        private fun restoredIdentity(identity: DeviceIdentity): DeviceIdentity =
            if (restoreTvName) identity.copy(tvName = previousTvName) else identity
    }

    internal data class Snapshot(val active: StoredSlot, val undo: UndoEntry?)

    private data class SyncCommitPatch(
        val applied: AppliedRemote? = null,
        val status: ProfileSyncStatus? = null,
        val clearDismissed: Boolean = false,
        val clearStaged: Boolean = false,
        val clearAllSync: Boolean = false,
        val resolvedDisconnect: String? = null,
    )

    data class State(
        val active: HomeProfile,
        val undo: HomeProfile?,
        val activeSlot: StoredSlot = StoredSlot(FleetDocument(base = active)),
        val undoEntry: UndoEntry? = undo?.let { UndoEntry(StoredSlot(FleetDocument(base = it))) },
        val identity: DeviceIdentity = DeviceIdentity(null, ""),
    ) {
        fun matchesLayout(slot: StoredSlot, device: DeviceIdentity): Boolean =
            activeSlot == slot && identity == device
    }

    enum class Result { SAVED, CHANGED, FAILED }

    internal companion object {
        const val PROFILE_V2 = "profiles_v2"
        const val PROFILE_V3 = "profiles_v3"
        const val PROFILE_V4 = "profiles_v4"
        const val KEY_SYNC_APPLIED = "sync/applied"
        const val KEY_SYNC_VALIDATORS = "sync/validators"
        const val KEY_SYNC_DISMISSED = "sync/dismissed"
        const val KEY_SYNC_STATUS = "sync/status"
        const val KEY_SYNC_STAGED = "sync/staged"
        private const val KEY_SYNC_RESOLVED_DISCONNECT = "sync/resolvedDisconnect"
        private val ALL_SYNC_KEYS = listOf(
            KEY_SYNC_APPLIED,
            KEY_SYNC_VALIDATORS,
            KEY_SYNC_DISMISSED,
            KEY_SYNC_STATUS,
            KEY_SYNC_STAGED,
            KEY_SYNC_RESOLVED_DISCONNECT,
        )
        private val lock = Any()

        internal fun slotJson(slot: StoredSlot): JSONObject = JSONObject()
            .put("document", LayoutProfile.document(slot.document))
            .put("override", LayoutProfile.patchDocument(slot.override))
            .put("wallpaperSourceKey", slot.wallpaperSourceKey)

        internal fun readSlot(obj: JSONObject): StoredSlot = StoredSlot(
            document = LayoutProfile.readStoredDocument(obj.getJSONObject("document")),
            override = obj.optJSONObject("override")?.let(LayoutProfile::readStoredPatch) ?: ProfilePatch.EMPTY,
            wallpaperSourceKey = obj.optString("wallpaperSourceKey", "").takeIf { !obj.isNull("wallpaperSourceKey") && it.isNotEmpty() },
        )

        internal fun undoJson(undo: UndoEntry): JSONObject = slotJson(undo.slot).apply {
            if (undo.restoreTvName) {
                put("restoreTvName", true)
                undo.previousTvName?.let { put("tvName", it) }
            }
        }

        internal fun readUndo(obj: JSONObject): UndoEntry {
            val restoreTvName = obj.optBoolean("restoreTvName", false)
            val previousTvName = if (restoreTvName && obj.has("tvName") && !obj.isNull("tvName")) {
                obj.getString("tvName").takeIf(FleetProfile::isValidDeviceId)
            } else {
                null
            }
            return UndoEntry(
                slot = readSlot(obj),
                restoreTvName = restoreTvName,
                previousTvName = previousTvName,
            )
        }

        internal fun decodeStoredRoot(doc: JSONObject): Snapshot? {
            val activeObj = doc.optJSONObject("active") ?: return null
            val activeSlot = runCatching { readSlot(activeObj) }.getOrNull() ?: return null
            val undoEntry = doc.optJSONObject("undo")?.let { undoObj ->
                runCatching { readUndo(undoObj) }.getOrNull()
            }
            return Snapshot(active = activeSlot, undo = undoEntry)
        }

        internal fun encodeSnapshot(snapshot: Snapshot): String =
            JSONObject().put("active", slotJson(snapshot.active)).apply {
                snapshot.undo?.let { put("undo", undoJson(it)) }
            }.toString()

        internal fun readOrMigrate(
            readKey: (String) -> String?,
            commitV4: (String) -> Boolean,
            removeLegacyKeys: () -> Boolean,
        ): Snapshot {
            val rawV4 = readKey(PROFILE_V4)
            if (rawV4 != null) {
                val parsed = runCatching { JSONObject(rawV4) }.getOrNull()
                val snapshot = parsed?.let(::decodeStoredRoot)
                if (snapshot != null) return snapshot
            }
            val rawV3 = readKey(PROFILE_V3)
            if (rawV3 != null) {
                val migrated = runCatching { LegacyV3StorageMigrator.migrateV3Root(rawV3) }.getOrNull()
                val snapshot = migrated?.let(::decodeStoredRoot)
                if (snapshot != null) {
                    val committed = runCatching { commitV4(encodeSnapshot(snapshot)) }.getOrDefault(false)
                    if (committed) {
                        runCatching { removeLegacyKeys() }
                    }
                    return snapshot
                }
            }
            val rawV2 = readKey(PROFILE_V2)
            if (rawV2 != null) {
                val migrated = runCatching { LegacyV3StorageMigrator.migrateV2Root(rawV2) }.getOrNull()
                val snapshot = migrated?.let(::decodeStoredRoot)
                if (snapshot != null) {
                    val committed = runCatching { commitV4(encodeSnapshot(snapshot)) }.getOrDefault(false)
                    if (committed) {
                        runCatching { removeLegacyKeys() }
                    }
                    return snapshot
                }
            }
            return Snapshot(
                active = StoredSlot(FleetDocument(base = HomeProfile())),
                undo = null,
            )
        }
    }

    private fun <T> transaction(block: () -> T): T {
        check(Looper.myLooper() != Looper.getMainLooper()) { "Read and write profiles on a background thread." }
        return synchronized(lock, block)
    }

    private fun read(): Snapshot = readOrMigrate(
        readKey = { key -> prefs.getString(key, null) },
        commitV4 = { payload ->
            prefs.edit()
                .putString(PROFILE_V4, payload)
                .remove(KEY_SYNC_STAGED)
                .remove(KEY_SYNC_VALIDATORS)
                .commit()
        },
        removeLegacyKeys = {
            prefs.edit()
                .remove(PROFILE_V3)
                .remove(PROFILE_V2)
                .commit()
        },
    )

    data class PanelScope(
        val profile: HomeProfile,
        val revision: String,
        val wallpaperSourceKey: String? = null,
    )
    data class CachedFeed(val saved: Long, val json: String)

    fun panelScope(): PanelScope = withPanelScope { it }

    fun <T> withPanelScope(block: (PanelScope) -> T): T = transaction {
        val identity = identityPrefs.identity()
        val slot = read().active
        block(PanelScope(
            profile = slot.effective(identity),
            revision = prefs.getString("revision", "").orEmpty(),
            wallpaperSourceKey = slot.wallpaperSourceKey,
        ))
    }

    fun cached(scope: PanelScope, id: String): CachedFeed? = transaction {
        if (scope.revision != prefs.getString("revision", null)) return@transaction null
        prefs.getString("panel/$id", null)?.let {
            val doc = JSONObject(it)
            CachedFeed(doc.getLong("saved"), doc.getString("json"))
        }
    }

    fun cache(scope: PanelScope, id: String, feed: CachedFeed) = transaction {
        if (scope.revision == prefs.getString("revision", null)) {
            val doc = JSONObject().put("saved", feed.saved).put("json", feed.json)
            prefs.edit().putString("panel/$id", doc.toString()).apply()
        }
    }

    private fun write(
        next: Snapshot,
        @Suppress("UNUSED_PARAMETER") identity: DeviceIdentity,
        syncPatch: SyncCommitPatch = SyncCommitPatch(),
    ): Boolean {
        val pendingDisconnect = syncConfig.load().disconnectId
        if (pendingDisconnect != null && syncPatch.resolvedDisconnect != pendingDisconnect &&
            prefs.getString(KEY_SYNC_RESOLVED_DISCONNECT, null) != pendingDisconnect
        ) return false
        val old = prefs.all.filterKeys {
            it == PROFILE_V4 ||
                it == "revision" ||
                it.startsWith("panel/") ||
                it.startsWith("sync/")
        }
        val v4Doc = JSONObject().put("active", slotJson(next.active))
        next.undo?.let { v4Doc.put("undo", undoJson(it)) }
        val editor = prefs.edit()
            .putString(PROFILE_V4, v4Doc.toString())
            .putString("revision", java.util.UUID.randomUUID().toString())
        old.keys.filter { it.startsWith("panel/") }.forEach(editor::remove)
        if (syncPatch.clearAllSync) {
            ALL_SYNC_KEYS.forEach(editor::remove)
        } else {
            syncPatch.applied?.let { editor.putString(KEY_SYNC_APPLIED, encodeApplied(it)) }
            syncPatch.status?.let { editor.putString(KEY_SYNC_STATUS, encodeStatus(it)) }
            if (syncPatch.clearDismissed) editor.remove(KEY_SYNC_DISMISSED)
            if (syncPatch.clearStaged) editor.remove(KEY_SYNC_STAGED)
        }
        syncPatch.resolvedDisconnect?.let { editor.putString(KEY_SYNC_RESOLVED_DISCONNECT, it) }
        if (runCatching { editor.commit() }.getOrDefault(false)) {
            return true
        }
        // SharedPreferences changes the process copy even if the disk write fails.
        runCatching {
            val rollback = prefs.edit().remove(PROFILE_V4).remove("revision")
            ALL_SYNC_KEYS.forEach(rollback::remove)
            old.forEach { (key, value) ->
                if (value is String) rollback.putString(key, value)
            }
            rollback.commit()
        }
        return false
    }

    private fun applyCouchEdit(current: StoredSlot, identity: DeviceIdentity, patch: ProfilePatch): StoredSlot {
        if (isSyncActive()) {
            val remoteEffective = FleetProfile.resolve(current.document, identity)
            val merged = FleetProfile.merge(current.override, patch)
            val pruned = FleetProfile.prune(merged, remoteEffective)
            return current.copy(override = pruned)
        }
        val combined = FleetProfile.merge(current.override, patch)
        val folded = FleetProfile.fold(current.document, identity, combined)
        return current.copy(document = folded, override = ProfilePatch.EMPTY)
    }

    private fun resolveUndoEntry(
        current: Snapshot,
        currentEffective: HomeProfile,
        identity: DeviceIdentity,
        undoTarget: HomeProfile?,
    ): UndoEntry? = when {
        undoTarget == null -> null
        undoTarget == currentEffective -> UndoEntry(current.active)
        current.undo != null && undoTarget == current.undo.effective(identity) -> current.undo
        else -> UndoEntry(StoredSlot(FleetDocument(base = undoTarget)))
    }

    fun state(): State = transaction {
        val current = read()
        val identity = identityPrefs.identity()
        State(
            active = current.active.effective(identity),
            undo = current.undo?.effective(identity),
            activeSlot = current.active,
            undoEntry = current.undo,
            identity = identity,
        )
    }

    fun active(): HomeProfile = transaction { read().active.effective(identityPrefs.identity()) }

    fun activeDocument(): FleetDocument = transaction {
        val current = read()
        val identity = identityPrefs.identity()
        FleetProfile.fold(current.active.document, identity, current.active.override)
    }

    fun undoSnapshot(): HomeProfile? = transaction { read().undo?.effective(identityPrefs.identity()) }
    fun canUndo(): Boolean = transaction { read().undo != null }

    fun apply(expected: HomeProfile, proposed: HomeProfile): Result =
        applyDocument(expected, FleetDocument(base = proposed))

    fun applyDocument(
        expected: HomeProfile,
        proposed: FleetDocument,
        override: ProfilePatch = ProfilePatch.EMPTY,
        expectedLayout: State? = null,
    ): Result = transaction {
        val current = read()
        val identity = identityPrefs.identity()
        val currentEffective = current.active.effective(identity)
        val nextSlot = StoredSlot(proposed, override)
        when {
            expected != currentEffective || expectedLayout?.matchesLayout(current.active, identity) == false -> Result.CHANGED
            nextSlot == current.active -> Result.SAVED
            write(Snapshot(nextSlot, UndoEntry(current.active)), identity) -> Result.SAVED
            else -> Result.FAILED
        }
    }

    /**
     * Applies [patch], an edit of this TV from the phone editor, the way couch edits are applied:
     * into `active.override` while Profile Sync is on, so `active.document` stays the synced file,
     * and otherwise folded into this TV's matched overlay or the base, keeping `$schema`, `meta`
     * and other TVs' overlays. Arms Undo with the prior slot.
     */
    fun applyPatch(expected: HomeProfile, patch: ProfilePatch, expectedLayout: State? = null): Result = transaction {
        val current = read()
        val identity = identityPrefs.identity()
        val currentEffective = current.active.effective(identity)
        if (expected != currentEffective || expectedLayout?.matchesLayout(current.active, identity) == false) {
            return@transaction Result.CHANGED
        }
        val nextSlot = if (patch.isEmpty) current.active else applyCouchEdit(current.active, identity, patch)
        when {
            nextSlot == current.active -> Result.SAVED
            write(Snapshot(nextSlot, UndoEntry(current.active)), identity) -> Result.SAVED
            else -> Result.FAILED
        }
    }

    /**
     * Atomically applies a synced remote [remoteDoc] and [nextOverride], sets Undo to the prior slot,
     * bumps the panel revision, records [ledger] at `sync/applied`, clears `sync/dismissed` and
     * optionally `sync/staged`, and updates `sync/status` in one `commit()`.
     */
    fun applyRemote(
        expectedActiveSlot: StoredSlot,
        remoteDoc: FleetDocument,
        nextOverride: ProfilePatch,
        ledger: AppliedRemote,
        status: ProfileSyncStatus? = null,
        clearStaged: Boolean = true,
        restoreTvName: Boolean = false,
        previousTvName: String? = null,
        expectedIdentity: DeviceIdentity? = null,
        wallpaperSourceKey: String? = null,
    ): Result = transaction {
        val current = read()
        val identity = identityPrefs.identity()
        if (current.active != expectedActiveSlot || (expectedIdentity != null && identity != expectedIdentity)) {
            return@transaction Result.CHANGED
        }
        val nextSlot = StoredSlot(remoteDoc, nextOverride, wallpaperSourceKey)
        val nextUndo = UndoEntry(
            slot = current.active,
            restoreTvName = restoreTvName,
            previousTvName = previousTvName,
        )
        val ok = write(
            next = Snapshot(nextSlot, nextUndo),
            identity = identity,
            syncPatch = SyncCommitPatch(
                applied = ledger,
                status = status,
                clearDismissed = true,
                clearStaged = clearStaged,
            ),
        )
        if (ok) Result.SAVED else Result.FAILED
    }

    /** Clears device-local overrides while keeping the synced document and arming Undo. */
    fun discardOverrides(): Result = transaction {
        val current = read()
        val identity = identityPrefs.identity()
        if (current.active.override.isEmpty) return@transaction Result.SAVED
        val nextSlot = current.active.copy(override = ProfilePatch.EMPTY)
        if (write(Snapshot(nextSlot, UndoEntry(current.active)), identity)) Result.SAVED else Result.FAILED
    }

    /**
     * Resolves any device-local overrides when pausing or disconnecting Profile Sync:
     * folds them into the document when [keepChanges] is true, or clears them when false,
     * arming Undo whenever the slot changes and clearing `sync/` ledger keys atomically when [clearLedger] is true.
     */
    fun resolveSyncDisable(keepChanges: Boolean, clearLedger: Boolean = false): Boolean = transaction {
        val current = read()
        val identity = identityPrefs.identity()
        if (!current.active.override.isEmpty) {
            val nextSlot = if (keepChanges) {
                StoredSlot(
                    document = FleetProfile.fold(current.active.document, identity, current.active.override),
                    override = ProfilePatch.EMPTY,
                    wallpaperSourceKey = current.active.wallpaperSourceKey,
                )
            } else {
                current.active.copy(override = ProfilePatch.EMPTY)
            }
            write(
                next = Snapshot(nextSlot, UndoEntry(current.active)),
                identity = identity,
                syncPatch = SyncCommitPatch(clearAllSync = clearLedger),
            )
        } else if (clearLedger) {
            clearSyncLedgerLocked()
        } else {
            true
        }
    }

    fun clearSyncLedger(): Boolean = transaction { clearSyncLedgerLocked() }

    // Record which disconnect has resolved its original overrides in the same write as the layout.
    // An edit accepted after that write belongs to the local layout even if config cleanup failed.
    fun finishSyncDisconnect(id: String, keepChanges: Boolean, clearConfig: () -> Boolean): Boolean = transaction {
        val resolved = prefs.getString(KEY_SYNC_RESOLVED_DISCONNECT, null) == id
        val current = read()
        val identity = identityPrefs.identity()
        val active = if (resolved || keepChanges) current.active.standalone(identity) else StoredSlot(current.active.document)
        val undo = if (!resolved && !current.active.override.isEmpty) UndoEntry(current.active) else current.undo
        val offlineUndo = undo?.standalone(identity)?.let { it.copy(slot = it.slot.copy(wallpaperSourceKey = null)) }
        val next = Snapshot(active.copy(wallpaperSourceKey = null), offlineUndo)
        if (!resolved || next != current) {
            if (!write(next, identity, SyncCommitPatch(clearAllSync = true, resolvedDisconnect = id))) {
                return@transaction false
            }
        }
        if (!clearConfig()) return@transaction false
        prefs.edit().remove(KEY_SYNC_RESOLVED_DISCONNECT).apply()
        true
    }

    private fun clearSyncLedgerLocked(): Boolean {
        val editor = prefs.edit()
        ALL_SYNC_KEYS.forEach(editor::remove)
        return runCatching { editor.commit() }.getOrDefault(false)
    }

    fun appliedRemote(): AppliedRemote? = transaction { readAppliedLocked() }

    fun syncLedger(): SyncLedger = transaction {
        val applied = readAppliedLocked()
        val dismissed = prefs.getString(KEY_SYNC_DISMISSED, null)?.takeIf { it.isNotEmpty() }
        SyncLedger(
            appliedFingerprint = applied?.fingerprint,
            dismissedFingerprint = dismissed,
            sourceIdentity = applied?.sourceIdentity,
        )
    }

    fun validators(sourceIdentity: String): Validators = transaction {
        val raw = prefs.getString(KEY_SYNC_VALIDATORS, null) ?: return@transaction Validators()
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return@transaction Validators()
        if (obj.optString("sourceIdentity", "") != sourceIdentity) return@transaction Validators()
        Validators(
            etag = optionalNonEmptyString(obj, "etag"),
            lastModified = optionalNonEmptyString(obj, "lastModified"),
            blobId = optionalNonEmptyString(obj, "blobId"),
        )
    }

    fun saveValidators(sourceIdentity: String, validators: Validators): Boolean = transaction {
        val obj = JSONObject().put("sourceIdentity", sourceIdentity)
        validators.etag?.takeIf { it.isNotEmpty() }?.let { obj.put("etag", it) }
        validators.lastModified?.takeIf { it.isNotEmpty() }?.let { obj.put("lastModified", it) }
        validators.blobId?.takeIf { it.isNotEmpty() }?.let { obj.put("blobId", it) }
        runCatching { prefs.edit().putString(KEY_SYNC_VALIDATORS, obj.toString()).commit() }.getOrDefault(false)
    }

    fun syncStatus(): ProfileSyncStatus = transaction {
        val raw = prefs.getString(KEY_SYNC_STATUS, null) ?: return@transaction ProfileSyncStatus()
        decodeStatus(raw)
    }

    fun saveSyncStatus(status: ProfileSyncStatus): Boolean = transaction {
        runCatching { prefs.edit().putString(KEY_SYNC_STATUS, encodeStatus(status)).commit() }.getOrDefault(false)
    }

    fun stagedRemote(): StagedRemote? = transaction {
        val raw = prefs.getString(KEY_SYNC_STAGED, null) ?: return@transaction null
        decodeStaged(raw)
    }

    fun saveStagedRemote(staged: StagedRemote, status: ProfileSyncStatus): Boolean = transaction {
        runCatching {
            prefs.edit()
                .putString(KEY_SYNC_STAGED, encodeStaged(staged))
                .putString(KEY_SYNC_STATUS, encodeStatus(status))
                .commit()
        }.getOrDefault(false)
    }

    fun clearStagedRemote(status: ProfileSyncStatus? = null): Boolean = transaction {
        val editor = prefs.edit().remove(KEY_SYNC_STAGED)
        status?.let { editor.putString(KEY_SYNC_STATUS, encodeStatus(it)) }
        runCatching { editor.commit() }.getOrDefault(false)
    }

    fun dismissStaged(
        fingerprint: String,
        expectedActiveSlot: StoredSlot,
        expectedIdentity: DeviceIdentity,
        status: ProfileSyncStatus,
    ): Result = transaction {
        if (read().active != expectedActiveSlot || identityPrefs.identity() != expectedIdentity) {
            return@transaction Result.CHANGED
        }
        val saved = runCatching {
            prefs.edit()
                .putString(KEY_SYNC_DISMISSED, fingerprint)
                .remove(KEY_SYNC_STAGED)
                .putString(KEY_SYNC_STATUS, encodeStatus(status))
                .commit()
        }.getOrDefault(false)
        if (saved) Result.SAVED else Result.FAILED
    }

    private fun readAppliedLocked(): AppliedRemote? {
        val raw = prefs.getString(KEY_SYNC_APPLIED, null) ?: return null
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        val fingerprint = optionalNonEmptyString(obj, "fingerprint") ?: return null
        val sourceIdentity = optionalNonEmptyString(obj, "sourceIdentity") ?: return null
        val at = obj.optLong("at", 0L).coerceAtLeast(0L)
        return AppliedRemote(fingerprint = fingerprint, at = at, sourceIdentity = sourceIdentity)
    }

    private fun encodeApplied(applied: AppliedRemote): String = JSONObject()
        .put("fingerprint", applied.fingerprint)
        .put("at", applied.at)
        .put("sourceIdentity", applied.sourceIdentity)
        .toString()

    private fun encodeStatus(status: ProfileSyncStatus): String = JSONObject().apply {
        put("state", status.state.value)
        put("at", status.at)
        status.lastSuccessAt?.let { put("lastSuccessAt", it) }
        status.errorCode?.let { put("errorCode", it.value) }
        status.nextAttemptAt?.let { put("nextAttemptAt", it) }
        status.fingerprintShort?.let { put("fingerprintShort", it) }
    }.toString()

    private fun decodeStatus(raw: String): ProfileSyncStatus {
        val obj = try {
            JSONObject(raw)
        } catch (_: JSONException) {
            return ProfileSyncStatus()
        }
        val state = SyncStatusState.of(optionalNonEmptyString(obj, "state")) ?: return ProfileSyncStatus()
        return ProfileSyncStatus(
            state = state,
            at = obj.optLong("at", 0L).coerceAtLeast(0L),
            lastSuccessAt = optionalPositiveLong(obj, "lastSuccessAt"),
            errorCode = SyncErrorCode.of(optionalNonEmptyString(obj, "errorCode")),
            nextAttemptAt = optionalPositiveLong(obj, "nextAttemptAt"),
            fingerprintShort = optionalNonEmptyString(obj, "fingerprintShort"),
        )
    }

    private fun encodeStaged(staged: StagedRemote): String = JSONObject().apply {
        put("fingerprint", staged.fingerprint)
        put("fetchedAt", staged.fetchedAt)
        put("reason", staged.reason.value)
        put("conflicts", JSONArray(ProfileKey.entries.filter { it in staged.conflicts }.map { it.name }))
        if (staged.conflictingItemKeys.isNotEmpty()) {
            put("conflictingItemKeys", JSONArray(staged.conflictingItemKeys.sorted()))
        }
        put("sourceIdentity", staged.sourceIdentity)
    }.toString()

    private fun decodeStaged(raw: String): StagedRemote? {
        val obj = try {
            JSONObject(raw)
        } catch (_: JSONException) {
            return null
        }
        val fingerprint = optionalNonEmptyString(obj, "fingerprint") ?: return null
        val reason = StageReason.of(optionalNonEmptyString(obj, "reason")) ?: return null
        val sourceIdentity = optionalNonEmptyString(obj, "sourceIdentity") ?: return null
        val conflicts = linkedSetOf<ProfileKey>()
        val conflictsArr = obj.optJSONArray("conflicts")
        if (conflictsArr != null) {
            for (i in 0 until conflictsArr.length()) {
                val name = conflictsArr.optString(i, "")
                ProfileKey.entries.firstOrNull { it.name == name }?.let(conflicts::add)
            }
        }
        val itemKeys = linkedSetOf<String>()
        val itemArr = obj.optJSONArray("conflictingItemKeys") ?: obj.optJSONArray("conflictingLabelKeys")
        if (itemArr != null) {
            for (i in 0 until itemArr.length()) {
                val key = itemArr.optString(i, "")
                if (key.isNotEmpty()) itemKeys.add(key)
            }
        }
        return StagedRemote(
            fingerprint = fingerprint,
            fetchedAt = obj.optLong("fetchedAt", 0L).coerceAtLeast(0L),
            reason = reason,
            conflicts = conflicts,
            conflictingItemKeys = itemKeys,
            sourceIdentity = sourceIdentity,
        )
    }

    private fun optionalNonEmptyString(obj: JSONObject, key: String): String? {
        if (!obj.has(key) || obj.isNull(key)) return null
        val value = obj.opt(key) as? String ?: return null
        return value.takeIf { it.isNotEmpty() }
    }

    private fun optionalPositiveLong(obj: JSONObject, key: String): Long? {
        if (!obj.has(key) || obj.isNull(key)) return null
        val value: Long? = when (val raw = obj.opt(key)) {
            is Long -> raw
            is Int -> raw.toLong()
            else -> null
        }
        return value?.takeIf { it > 0L }
    }

    fun applyTvName(
        expected: HomeProfile,
        expectedTvName: String?,
        newTvName: String?,
        expectedSlot: StoredSlot? = null,
        expectedIdentity: DeviceIdentity? = null,
    ): Result = transaction {
        require(newTvName == null || FleetProfile.isValidDeviceId(newTvName)) { "Invalid device tvName." }
        val current = read()
        val identity = identityPrefs.identity()
        val currentEffective = current.active.effective(identity)
        if (expected != currentEffective || expectedTvName != identity.tvName ||
            (expectedSlot != null && current.active != expectedSlot) ||
            (expectedIdentity != null && identity != expectedIdentity)
        ) {
            return@transaction Result.CHANGED
        }
        if (newTvName == expectedTvName) {
            return@transaction Result.SAVED
        }
        if (!identityPrefs.setTvName(newTvName)) {
            return@transaction Result.FAILED
        }
        val nextIdentity = identity.copy(tvName = newTvName)
        val nextSnapshot = Snapshot(
            active = current.active,
            undo = UndoEntry(
                slot = current.active,
                restoreTvName = true,
                previousTvName = expectedTvName,
            ),
        )
        if (write(nextSnapshot, nextIdentity)) {
            Result.SAVED
        } else {
            identityPrefs.setTvName(expectedTvName)
            Result.FAILED
        }
    }

    fun saveSlot(
        expected: HomeProfile,
        nextSlot: StoredSlot,
        nextUndo: UndoEntry?,
    ): Result = transaction {
        val current = read()
        val identity = identityPrefs.identity()
        val currentEffective = current.active.effective(identity)
        when {
            expected != currentEffective -> Result.CHANGED
            nextSlot == current.active && nextUndo == current.undo -> Result.SAVED
            write(Snapshot(nextSlot, nextUndo), identity) -> Result.SAVED
            else -> Result.FAILED
        }
    }

    fun saveOrder(expected: HomeProfile, order: List<String>): Result = transaction {
        val current = read()
        val identity = identityPrefs.identity()
        val currentEffective = current.active.effective(identity)
        when {
            expected != currentEffective -> Result.CHANGED
            order == currentEffective.order && currentEffective.sections.isEmpty() -> Result.SAVED
            else -> {
                val nextSlot = applyCouchEdit(current.active, identity, ProfilePatch(order = order))
                if (write(Snapshot(nextSlot, null), identity)) Result.SAVED else Result.FAILED
            }
        }
    }

    fun saveSections(expected: HomeProfile, sections: List<HomeSection>): Result = transaction {
        val current = read()
        val identity = identityPrefs.identity()
        val currentEffective = current.active.effective(identity)
        when {
            expected != currentEffective -> Result.CHANGED
            sections == currentEffective.sections -> Result.SAVED
            else -> {
                val nextSlot = applyCouchEdit(current.active, identity, ProfilePatch(sections = sections))
                if (write(Snapshot(nextSlot, null), identity)) Result.SAVED else Result.FAILED
            }
        }
    }

    fun saveAppearance(
        expected: HomeProfile,
        appearance: HomeAppearance,
        undoTarget: HomeProfile?,
    ): Result = transaction {
        val current = read()
        val identity = identityPrefs.identity()
        val currentEffective = current.active.effective(identity)
        if (expected != currentEffective) return@transaction Result.CHANGED
        val resolvedUndo = resolveUndoEntry(current, currentEffective, identity, undoTarget)
        saveAppearanceLocked(current, currentEffective, identity, appearance, resolvedUndo)
    }

    fun saveAppearanceWithUndo(
        expected: HomeProfile,
        appearance: HomeAppearance,
        undoEntry: UndoEntry?,
    ): Result = transaction {
        val current = read()
        val identity = identityPrefs.identity()
        val currentEffective = current.active.effective(identity)
        if (expected != currentEffective) return@transaction Result.CHANGED
        saveAppearanceLocked(current, currentEffective, identity, appearance, undoEntry)
    }

    private fun saveAppearanceLocked(
        current: Snapshot,
        currentEffective: HomeProfile,
        identity: DeviceIdentity,
        appearance: HomeAppearance,
        undoEntry: UndoEntry?,
    ): Result {
        val patch = ProfilePatch(
            theme = appearance.theme.takeIf { it != currentEffective.appearance.theme },
            colorMode = appearance.colorMode.takeIf { it != currentEffective.appearance.colorMode },
            layout = appearance.layout.takeIf { it != currentEffective.appearance.layout },
            railPosition = appearance.railPosition.takeIf { it != currentEffective.appearance.railPosition },
            panelPlacement = appearance.panelPlacement.takeIf { it != currentEffective.appearance.panelPlacement },
            font = appearance.font.takeIf { it != currentEffective.appearance.font },
            tileRadius = appearance.tiles.radius.takeIf { it != currentEffective.appearance.tiles.radius },
            tileShadow = appearance.tiles.shadow.takeIf { it != currentEffective.appearance.tiles.shadow },
            tileLabels = appearance.tiles.showLabels.takeIf { it != currentEffective.appearance.tiles.showLabels },
            cardOpacityPercent = appearance.cardOpacityPercent.takeIf { it != currentEffective.appearance.cardOpacityPercent },
        )
        val nextSlot = if (patch.isEmpty) current.active else applyCouchEdit(current.active, identity, patch)
        return when {
            nextSlot == current.active && undoEntry == current.undo -> Result.SAVED
            write(Snapshot(nextSlot, undoEntry), identity) -> Result.SAVED
            else -> Result.FAILED
        }
    }

    fun saveVisibility(
        expected: HomeProfile,
        hidden: Set<String>,
        shown: Set<String>,
        undoTarget: HomeProfile?,
    ): Result = transaction {
        val current = read()
        val identity = identityPrefs.identity()
        val currentEffective = current.active.effective(identity)
        if (expected != currentEffective) return@transaction Result.CHANGED
        val resolvedUndo = resolveUndoEntry(current, currentEffective, identity, undoTarget)
        saveVisibilityLocked(current, currentEffective, identity, hidden, shown, resolvedUndo)
    }

    fun saveVisibilityWithUndo(
        expected: HomeProfile,
        hidden: Set<String>,
        shown: Set<String>,
        undoEntry: UndoEntry?,
    ): Result = transaction {
        val current = read()
        val identity = identityPrefs.identity()
        val currentEffective = current.active.effective(identity)
        if (expected != currentEffective) return@transaction Result.CHANGED
        saveVisibilityLocked(current, currentEffective, identity, hidden, shown, undoEntry)
    }

    private fun saveVisibilityLocked(
        current: Snapshot,
        currentEffective: HomeProfile,
        identity: DeviceIdentity,
        hidden: Set<String>,
        shown: Set<String>,
        undoEntry: UndoEntry?,
    ): Result {
        val patch = ProfilePatch(
            hidden = hidden.takeIf { it != currentEffective.hidden },
            shown = shown.takeIf { it != currentEffective.shown },
        )
        val nextSlot = if (patch.isEmpty) current.active else applyCouchEdit(current.active, identity, patch)
        return when {
            nextSlot == current.active && undoEntry == current.undo -> Result.SAVED
            write(Snapshot(nextSlot, undoEntry), identity) -> Result.SAVED
            else -> Result.FAILED
        }
    }

    fun saveHidden(
        expected: HomeProfile,
        hidden: Set<String>,
        undoTarget: HomeProfile?,
    ): Result = saveVisibility(expected, hidden, expected.shown, undoTarget)

    fun saveAmbient(
        expected: HomeProfile,
        ambient: AmbientConfig,
        undoTarget: HomeProfile?,
    ): Result = transaction {
        val current = read()
        val identity = identityPrefs.identity()
        val currentEffective = current.active.effective(identity)
        if (expected != currentEffective) return@transaction Result.CHANGED
        val resolvedUndo = resolveUndoEntry(current, currentEffective, identity, undoTarget)
        saveAmbientLocked(current, currentEffective, identity, ambient, resolvedUndo)
    }

    fun saveAmbientWithUndo(
        expected: HomeProfile,
        ambient: AmbientConfig,
        undoEntry: UndoEntry?,
    ): Result = transaction {
        val current = read()
        val identity = identityPrefs.identity()
        val currentEffective = current.active.effective(identity)
        if (expected != currentEffective) return@transaction Result.CHANGED
        saveAmbientLocked(current, currentEffective, identity, ambient, undoEntry)
    }

    private fun saveAmbientLocked(
        current: Snapshot,
        currentEffective: HomeProfile,
        identity: DeviceIdentity,
        ambient: AmbientConfig,
        undoEntry: UndoEntry?,
    ): Result {
        val restPatch = ScreenRestPatch(
            idleMinutes = ambient.idleMinutes.takeIf { it != currentEffective.screenRest.idleMinutes },
            showClock = ambient.showClock.takeIf { it != currentEffective.screenRest.showClock },
            showPanels = ambient.showPanels.takeIf { it != currentEffective.screenRest.showPanels },
        )
        val nextSlot = if (restPatch.isEmpty) {
            current.active
        } else {
            applyCouchEdit(current.active, identity, ProfilePatch(screenRest = restPatch))
        }
        return when {
            nextSlot == current.active && undoEntry == current.undo -> Result.SAVED
            write(Snapshot(nextSlot, undoEntry), identity) -> Result.SAVED
            else -> Result.FAILED
        }
    }

    fun undo(): Boolean = transaction {
        val previous = read().undo ?: return@transaction false
        val currentIdentity = identityPrefs.identity()
        if (!previous.restoreTvName) {
            return@transaction write(Snapshot(previous.slot, null), currentIdentity)
        }
        val oldTvName = currentIdentity.tvName
        if (!identityPrefs.setTvName(previous.previousTvName)) {
            return@transaction false
        }
        val nextIdentity = currentIdentity.copy(tvName = previous.previousTvName)
        if (write(Snapshot(previous.slot, null), nextIdentity)) {
            true
        } else {
            identityPrefs.setTvName(oldTvName)
            false
        }
    }
}
