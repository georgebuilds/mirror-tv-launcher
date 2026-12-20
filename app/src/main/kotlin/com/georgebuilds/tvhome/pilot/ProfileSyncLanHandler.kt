package com.georgebuilds.tvhome.pilot

import com.georgebuilds.tvhome.core.FleetProfile
import com.georgebuilds.tvhome.core.LanTransferHtml
import com.georgebuilds.tvhome.core.ProfileImport
import com.georgebuilds.tvhome.core.ProfileKey
import com.georgebuilds.tvhome.core.profilesync.GitBlob
import com.georgebuilds.tvhome.core.profilesync.GitHubSource
import com.georgebuilds.tvhome.core.profilesync.GitLabSource
import com.georgebuilds.tvhome.core.profilesync.HttpAuth
import com.georgebuilds.tvhome.core.profilesync.HttpSource
import com.georgebuilds.tvhome.core.profilesync.ProfileSyncReconciler
import com.georgebuilds.tvhome.core.profilesync.ProviderStep
import com.georgebuilds.tvhome.core.profilesync.SyncError
import com.georgebuilds.tvhome.core.profilesync.SyncSchedule
import com.georgebuilds.tvhome.core.profilesync.SyncSeal
import com.georgebuilds.tvhome.core.profilesync.SyncSecret
import com.georgebuilds.tvhome.core.profilesync.SyncSource
import com.georgebuilds.tvhome.core.profilesync.SyncSourceKind
import com.georgebuilds.tvhome.core.profilesync.SyncSourceRules
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayInputStream

internal enum class LanCredentialAction {
    KEEP,
    REPLACE,
    CLEAR,
}

/**
 * Validated Profile Sync configuration sent from the phone editor, held strictly in memory until
 * the TV owner presses Apply or Cancel in the on-TV trust-approval Preview.
 */
internal class PendingProfileSyncSave(
    val enabled: Boolean,
    val mode: ProfileSyncMode,
    val intervalMinutes: Int,
    val source: SyncSource,
    val credentialAction: LanCredentialAction,
    val secret: SyncSecret?,
    val hasTvName: Boolean,
    val tvName: String?,
) {
    fun copySecret(): SyncSecret? = secret?.let { SyncSecret(it.reveal().toCharArray()) }

    fun wipe() {
        secret?.wipe()
    }
}

internal data class SyncTestDiff(
    val changes: List<String>,
    val unavailable: Int,
)

internal enum class SyncConnectOutcome {
    SAVED,
    CHANGED,
    FAILED,
    KEYSTORE_FAILED,
}

/**
 * Coordinates the atomic TV-side commit of a phone-submitted Profile Sync connection, deferring
 * destructive [SecretBox] clears until config and [LayoutStore] writes succeed and rolling back
 * replaced credentials on compare-and-set mismatch or write failure.
 */
internal object SyncConnectCommitter {
    fun commit(
        pending: PendingProfileSyncSave,
        previousConfig: ProfileSyncConfig,
        oldTvName: String?,
        nowMs: Long,
        readSecret: (String) -> SecretBox.ReadResult,
        saveSecret: (String, SyncSecret) -> SecretBox.SaveResult,
        clearSecret: () -> Unit,
        saveConfig: (ProfileSyncConfig) -> Boolean,
        setTvName: (String?) -> Boolean,
        applyLayout: (nextTvName: String?, tvNameChanged: Boolean) -> LayoutStore.Result,
        hasFetchedProfile: Boolean,
        onCommitSucceeded: () -> Unit,
    ): SyncConnectOutcome {
        val nextTvName = if (pending.hasTvName) pending.tvName else oldTvName
        val tvNameChanged = nextTvName != oldTvName
        val previousScope = previousConfig.source?.credentialScope()
        var previousSecret: SyncSecret? = null
        var secretWritten = false
        var shouldClearSecretOnSuccess = false
        val nextCred: StoredCredentialMeta

        try {
            when (pending.credentialAction) {
                LanCredentialAction.REPLACE -> {
                    val secret = pending.secret ?: return SyncConnectOutcome.KEYSTORE_FAILED
                    if (previousConfig.credential.state == StoredCredentialState.STORED && previousScope != null) {
                        previousSecret = (readSecret(previousScope) as? SecretBox.ReadResult.Found)?.secret
                    }
                    when (saveSecret(pending.source.credentialScope(), secret)) {
                        is SecretBox.SaveResult.Saved -> {
                            secretWritten = true
                            nextCred = StoredCredentialMeta.stored(secret, nowMs)
                        }
                        SecretBox.SaveResult.KeyUnavailable, SecretBox.SaveResult.WriteFailed -> {
                            return SyncConnectOutcome.KEYSTORE_FAILED
                        }
                    }
                }
                LanCredentialAction.CLEAR -> {
                    shouldClearSecretOnSuccess = true
                    nextCred = StoredCredentialMeta.none()
                }
                LanCredentialAction.KEEP -> {
                    val sameScope = previousConfig.credential.state == StoredCredentialState.STORED &&
                        previousScope == pending.source.credentialScope()
                    if (!sameScope) return SyncConnectOutcome.CHANGED
                    nextCred = previousConfig.credential
                }
            }

            fun rollbackSecret() {
                if (!secretWritten) return
                val prior = previousSecret
                if (prior != null && previousScope != null) {
                    saveSecret(previousScope, prior)
                } else {
                    clearSecret()
                }
            }

            val nextConfig = ProfileSyncConfig(
                enabled = pending.enabled,
                mode = pending.mode,
                intervalMinutes = pending.intervalMinutes,
                source = pending.source,
                credential = nextCred,
            )
            if (!saveConfig(nextConfig)) {
                rollbackSecret()
                return SyncConnectOutcome.FAILED
            }

            if (hasFetchedProfile && tvNameChanged && !setTvName(nextTvName)) {
                saveConfig(previousConfig)
                rollbackSecret()
                return SyncConnectOutcome.FAILED
            }

            val layoutResult = applyLayout(nextTvName, tvNameChanged)
            if (layoutResult != LayoutStore.Result.SAVED) {
                if (hasFetchedProfile && tvNameChanged) setTvName(oldTvName)
                saveConfig(previousConfig)
                rollbackSecret()
                return if (layoutResult == LayoutStore.Result.CHANGED) {
                    SyncConnectOutcome.CHANGED
                } else {
                    SyncConnectOutcome.FAILED
                }
            }

            if (shouldClearSecretOnSuccess) {
                clearSecret()
            }
            onCommitSucceeded()
            return SyncConnectOutcome.SAVED
        } finally {
            previousSecret?.wipe()
        }
    }
}

/**
 * Handles the `/t/<token>/profile-sync*` LAN API endpoints for the phone editor.
 *
 * Responses never echo submitted secrets or raw server error bodies.
 */
internal class ProfileSyncLanHandler(
    private val readSnapshot: () -> SyncUiSnapshot,
    private val readProtection: () -> SecretBox.ProtectionLevel,
    private val readSecret: (String) -> SecretBox.ReadResult,
    private val readLayoutState: () -> LayoutStore.State,
    private val fetchRemote: (SyncSource, SyncSecret?) -> ProviderStep,
    private val evaluateDiff: (ProfileImport, String?) -> SyncTestDiff,
    private val triggerSyncNow: () -> SyncUiSnapshot,
    private val performDisconnect: (Boolean) -> Boolean,
    private val hasLocalNetworkPermission: () -> Boolean,
    private val allowDebugLoopback: Boolean,
) {
    fun buildStateJson(): String {
        val snap = readSnapshot()
        val state = readLayoutState()
        val matched = FleetProfile.match(state.activeSlot.document, state.identity)
        val unsyncedKeys = ProfileKey.entries
            .filter { it in state.activeSlot.override.keys }
            .map(ProfileSyncReconciler::keyLabel)
        val overlaySnippet = ProfileSyncReconciler.overlaySnippetJson(
            state.activeSlot.document,
            state.identity,
            state.activeSlot.override,
        )
        val protection = if (snap.config.credential.state == StoredCredentialState.STORED) {
            readProtection().value
        } else {
            SecretBox.ProtectionLevel.UNKNOWN.value
        }
        return JSONObject().apply {
            put("configured", snap.config.isConfigured)
            put("enabled", snap.config.enabled)
            put("mode", snap.config.mode.value)
            put("intervalMinutes", snap.config.intervalMinutes)
            put("source", snap.config.source?.let(::encodeSource) ?: JSONObject.NULL)
            put(
                "credential",
                JSONObject().apply {
                    put("state", snap.config.credential.state.value)
                    put("kind", snap.config.credential.kind?.value ?: JSONObject.NULL)
                    put("savedAt", snap.config.credential.savedAt ?: JSONObject.NULL)
                    put("protection", protection)
                },
            )
            put(
                "status",
                JSONObject().apply {
                    put("state", snap.status.state.value)
                    put("at", snap.status.at)
                    put("lastSuccessAt", snap.status.lastSuccessAt ?: JSONObject.NULL)
                    put("fingerprintShort", snap.status.fingerprintShort ?: JSONObject.NULL)
                    put("error", snap.status.errorCode?.value ?: JSONObject.NULL)
                },
            )
            put(
                "thisTv",
                JSONObject().apply {
                    put("tvName", state.identity.tvName ?: JSONObject.NULL)
                    put("deviceCodename", state.identity.deviceCodename)
                    put("matchedOverlay", matched?.id ?: JSONObject.NULL)
                },
            )
            put("unsyncedKeys", JSONArray(unsyncedKeys))
            put("overlaySnippet", overlaySnippet ?: JSONObject.NULL)
            put("sealing", true)
        }.toString()
    }

    fun handleTest(body: ByteArray, sealKey: ByteArray): String {
        val obj = parseObject(body)
        requireOnlyKeys(obj, TEST_KEYS)
        val source = parseSource(obj.opt("source"))
        val (hasTvName, tvName) = parseOptionalTvName(obj)
        val (action, unsealed) = parseCredential(obj.opt("credential"), sealKey, allowClear = false)

        val currentConfig = readSnapshot().config
        var activeSecret: SyncSecret? = unsealed
        try {
            if (currentConfig.disconnectKeepChanges != null) {
                return testFailureJson(0, "Finish disconnecting Profile Sync first.")
            }
            if (action == LanCredentialAction.KEEP) {
                val scope = source.credentialScope()
                val sameScope = currentConfig.credential.state == StoredCredentialState.STORED &&
                    currentConfig.source?.credentialScope() == scope
                if (!sameScope) {
                    return testFailureJson(0, "Saved token does not match this source. Enter a token.")
                }
                when (val read = readSecret(scope)) {
                    is SecretBox.ReadResult.Found -> activeSecret = read.secret
                    SecretBox.ReadResult.NeedsReentry, SecretBox.ReadResult.Absent -> {
                        return testFailureJson(0, "Saved token could not be read. Re-enter it on your phone.")
                    }
                }
            }
            val violation = SyncSourceRules.check(
                source = source,
                credentialed = activeSecret != null,
                allowDebugLoopback = allowDebugLoopback,
            )
            if (violation != null) {
                throw IllegalArgumentException(violation)
            }
            if (source is HttpSource && source.auth != HttpAuth.None && activeSecret == null) {
                throw IllegalArgumentException("A read-only access token is required for this auth mode.")
            }
            if (ProfileSyncCoordinator.requiresLocalNetworkPermission(source) && !hasLocalNetworkPermission()) {
                return testFailureJson(0, "Local network permission is required on the TV for a private LAN source.")
            }

            val step = fetchRemote(source, activeSecret)
            return when (step) {
                is ProviderStep.Fetched -> {
                    val fpShort = GitBlob.short(step.validators.blobId ?: GitBlob.sha1(step.bytes))
                    val imported = try {
                        LayoutProfile.read(ByteArrayInputStream(step.bytes))
                    } catch (error: Exception) {
                        return testFailureJson(
                            http = 200,
                            error = LanTransferHtml.sanitizeError(error.message),
                            fingerprintShort = fpShort,
                            bytes = step.bytes.size,
                        )
                    }
                    val targetTvName = if (hasTvName) tvName else readLayoutState().identity.tvName
                    val diff = evaluateDiff(imported, targetTvName)
                    JSONObject().apply {
                        put("ok", true)
                        put("http", 200)
                        put("error", JSONObject.NULL)
                        put("fingerprintShort", fpShort)
                        put("bytes", step.bytes.size)
                        put("changes", JSONArray(diff.changes))
                        put("unavailable", diff.unavailable)
                    }.toString()
                }
                is ProviderStep.NotModified -> JSONObject().apply {
                    put("ok", true)
                    put("http", 304)
                    put("error", JSONObject.NULL)
                    put("fingerprintShort", step.validators.blobId?.let(GitBlob::short) ?: JSONObject.NULL)
                    put("bytes", 0)
                    put("changes", JSONArray())
                    put("unavailable", 0)
                }.toString()
                is ProviderStep.Failed -> testFailureJson(httpCodeOf(step.error), friendlyErrorOf(step.error))
                is ProviderStep.Request -> testFailureJson(0, "Too many requests.")
            }
        } finally {
            activeSecret?.wipe()
        }
    }

    fun parseSave(body: ByteArray, sealKey: ByteArray): PendingProfileSyncSave {
        val obj = parseObject(body)
        requireOnlyKeys(obj, SAVE_KEYS)
        val enabled = if (obj.has("enabled")) {
            obj.opt("enabled") as? Boolean ?: throw IllegalArgumentException("Invalid enabled flag.")
        } else {
            true
        }
        val modeRaw = obj.opt("mode") as? String ?: throw IllegalArgumentException("Missing sync mode.")
        val mode = ProfileSyncMode.of(modeRaw) ?: throw IllegalArgumentException("Invalid sync mode.")
        val intervalRaw = obj.opt("intervalMinutes")
        val interval = (intervalRaw as? Int) ?: throw IllegalArgumentException("Invalid sync interval.")
        if (interval !in SyncSchedule.INTERVAL_MINUTES) {
            throw IllegalArgumentException("Unsupported sync interval.")
        }
        val source = parseSource(obj.opt("source"))
        val (hasTvName, tvName) = parseOptionalTvName(obj)
        val (action, secret) = parseCredential(obj.opt("credential"), sealKey, allowClear = true)
        try {
            val currentConfig = readSnapshot().config
            require(currentConfig.disconnectKeepChanges == null) { "Finish disconnecting Profile Sync first." }
            if (action == LanCredentialAction.KEEP) {
                val sameScope = currentConfig.credential.state == StoredCredentialState.STORED &&
                    currentConfig.source?.credentialScope() == source.credentialScope()
                if (!sameScope) {
                    throw IllegalArgumentException("Saved token does not match this source. Enter a new token or remove it.")
                }
            }
            val willHaveCredential = when (action) {
                LanCredentialAction.REPLACE -> secret != null
                LanCredentialAction.CLEAR -> false
                LanCredentialAction.KEEP -> true
            }
            if (source is HttpSource && source.auth != HttpAuth.None && !willHaveCredential) {
                throw IllegalArgumentException("A read-only access token is required for this auth mode.")
            }
            val violation = SyncSourceRules.check(
                source = source,
                credentialed = willHaveCredential,
                allowDebugLoopback = allowDebugLoopback,
            )
            if (violation != null) {
                throw IllegalArgumentException(violation)
            }
            return PendingProfileSyncSave(
                enabled = enabled,
                mode = mode,
                intervalMinutes = interval,
                source = source,
                credentialAction = action,
                secret = secret,
                hasTvName = hasTvName,
                tvName = tvName,
            )
        } catch (error: Exception) {
            secret?.wipe()
            throw error
        }
    }

    fun handleSyncNow(body: ByteArray): String {
        val trimmed = body.toString(Charsets.UTF_8).trim()
        if (trimmed.isNotEmpty()) {
            val obj = parseObject(body)
            requireOnlyKeys(obj, emptySet())
        }
        val config = readSnapshot().config
        if (config.disconnectKeepChanges != null) {
            throw IllegalArgumentException("Finish disconnecting Profile Sync before checking for updates.")
        }
        if (!config.isConfigured) {
            throw IllegalArgumentException("Profile Sync is not configured.")
        }
        val snap = triggerSyncNow()
        return JSONObject().apply {
            put("state", snap.status.state.value)
            put("fingerprintShort", snap.status.fingerprintShort ?: JSONObject.NULL)
            put("error", snap.status.errorCode?.value ?: JSONObject.NULL)
        }.toString()
    }

    fun handleDisconnect(body: ByteArray): String {
        val trimmed = body.toString(Charsets.UTF_8).trim()
        val keepChanges = if (trimmed.isEmpty()) {
            true
        } else {
            val obj = parseObject(body)
            requireOnlyKeys(obj, DISCONNECT_KEYS)
            if (obj.has("keepChanges")) {
                obj.opt("keepChanges") as? Boolean ?: throw IllegalArgumentException("Invalid keepChanges flag.")
            } else {
                true
            }
        }
        check(performDisconnect(keepChanges)) { "Could not finish disconnecting Profile Sync." }
        return JSONObject()
            .put("ok", true)
            .put("state", SyncStatusState.DISABLED.value)
            .toString()
    }

    private fun parseObject(body: ByteArray): JSONObject {
        val text = body.toString(Charsets.UTF_8).trim()
        if (text.isEmpty() || text[0] != '{') {
            throw IllegalArgumentException("Expected a JSON object.")
        }
        return try {
            JSONObject(text)
        } catch (_: JSONException) {
            throw IllegalArgumentException("Malformed JSON body.")
        }
    }

    private fun requireOnlyKeys(obj: JSONObject, allowed: Set<String>) {
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (key !in allowed) {
                throw IllegalArgumentException("Unexpected field.")
            }
        }
    }

    private fun parseOptionalTvName(obj: JSONObject): Pair<Boolean, String?> {
        if (!obj.has("tvName")) return false to null
        if (obj.isNull("tvName")) return true to null
        val raw = obj.opt("tvName") as? String ?: throw IllegalArgumentException("Invalid This TV name.")
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return true to null
        if (!FleetProfile.isValidDeviceId(trimmed)) {
            throw IllegalArgumentException("This TV name must be 1 to 32 lowercase letters, numbers, or hyphens.")
        }
        return true to trimmed
    }

    private fun parseSource(raw: Any?): SyncSource {
        val obj = raw as? JSONObject ?: throw IllegalArgumentException("Missing sync source.")
        val kindRaw = obj.opt("kind") as? String ?: throw IllegalArgumentException("Missing source kind.")
        val kind = SyncSourceKind.of(kindRaw) ?: throw IllegalArgumentException("Unsupported source kind.")
        return when (kind) {
            SyncSourceKind.GITHUB -> {
                requireOnlyKeys(obj, GITHUB_SOURCE_KEYS)
                GitHubSource(
                    owner = requiredString(obj, "owner"),
                    repo = requiredString(obj, "repo"),
                    ref = requiredString(obj, "ref"),
                    path = requiredString(obj, "path"),
                )
            }
            SyncSourceKind.GITLAB -> {
                requireOnlyKeys(obj, GITLAB_SOURCE_KEYS)
                val baseUrl = if (!obj.has("baseUrl") || obj.isNull("baseUrl")) {
                    GitLabSource.DEFAULT_BASE_URL
                } else {
                    requiredString(obj, "baseUrl")
                }
                GitLabSource(
                    baseUrl = baseUrl,
                    project = requiredString(obj, "project"),
                    ref = requiredString(obj, "ref"),
                    path = requiredString(obj, "path"),
                )
            }
            SyncSourceKind.HTTP -> {
                requireOnlyKeys(obj, HTTP_SOURCE_KEYS)
                val url = requiredString(obj, "url")
                val auth = if (!obj.has("auth") || obj.isNull("auth")) {
                    HttpAuth.None
                } else {
                    parseHttpAuth(obj.opt("auth"))
                }
                HttpSource(url = url, auth = auth)
            }
        }
    }

    private fun parseHttpAuth(raw: Any?): HttpAuth {
        val obj = raw as? JSONObject ?: throw IllegalArgumentException("Invalid HTTP authentication.")
        val type = obj.opt("type") as? String ?: throw IllegalArgumentException("Missing auth type.")
        return when (type) {
            "none" -> {
                requireOnlyKeys(obj, AUTH_TYPE_ONLY_KEYS)
                HttpAuth.None
            }
            "bearer" -> {
                requireOnlyKeys(obj, AUTH_TYPE_ONLY_KEYS)
                HttpAuth.Bearer
            }
            "header" -> {
                requireOnlyKeys(obj, AUTH_HEADER_KEYS)
                val name = requiredString(obj, "name")
                if (!SyncSourceRules.isAllowedHeaderName(name)) {
                    throw IllegalArgumentException("Use a different header name.")
                }
                HttpAuth.Header(name)
            }
            else -> throw IllegalArgumentException("Unsupported auth type.")
        }
    }

    private fun parseCredential(
        raw: Any?,
        sealKey: ByteArray,
        allowClear: Boolean,
    ): Pair<LanCredentialAction, SyncSecret?> {
        if (raw == null || raw === JSONObject.NULL) {
            return LanCredentialAction.CLEAR to null
        }
        val obj = raw as? JSONObject ?: throw IllegalArgumentException("Invalid credential field.")
        requireOnlyKeys(obj, CREDENTIAL_KEYS)
        val action = obj.opt("action") as? String ?: throw IllegalArgumentException("Missing credential action.")
        return when (action) {
            "none" -> {
                if (obj.has("sealed") && !obj.isNull("sealed")) {
                    throw IllegalArgumentException("Unexpected sealed token.")
                }
                LanCredentialAction.CLEAR to null
            }
            "clear" -> {
                if (!allowClear) throw IllegalArgumentException("Invalid credential action.")
                if (obj.has("sealed") && !obj.isNull("sealed")) {
                    throw IllegalArgumentException("Unexpected sealed token.")
                }
                LanCredentialAction.CLEAR to null
            }
            "keep" -> {
                if (obj.has("sealed") && !obj.isNull("sealed")) {
                    throw IllegalArgumentException("Unexpected sealed token.")
                }
                LanCredentialAction.KEEP to null
            }
            "replace" -> {
                val sealed = obj.opt("sealed") as? String
                    ?: throw IllegalArgumentException("Scan the QR code on the TV to send a sealed token.")
                val secret = SyncSeal.unsealSecret(sealKey, sealed)
                    ?: throw IllegalArgumentException("Could not unseal token. Rescan the QR code on the TV.")
                if (!secret.isHeaderSafe()) {
                    secret.wipe()
                    throw IllegalArgumentException("Token contains unsupported characters or is too long.")
                }
                LanCredentialAction.REPLACE to secret
            }
            else -> throw IllegalArgumentException("Invalid credential action.")
        }
    }

    private fun requiredString(obj: JSONObject, key: String): String {
        val raw = obj.opt(key) as? String ?: throw IllegalArgumentException("Missing $key.")
        return raw.trim().takeIf { it.isNotEmpty() } ?: throw IllegalArgumentException("Missing $key.")
    }

    private fun encodeSource(source: SyncSource): JSONObject = when (source) {
        is GitHubSource -> JSONObject()
            .put("kind", SyncSourceKind.GITHUB.value)
            .put("owner", source.owner)
            .put("repo", source.repo)
            .put("ref", source.ref)
            .put("path", source.path)
        is GitLabSource -> JSONObject()
            .put("kind", SyncSourceKind.GITLAB.value)
            .put("baseUrl", source.baseUrl)
            .put("project", source.project)
            .put("ref", source.ref)
            .put("path", source.path)
        is HttpSource -> JSONObject()
            .put("kind", SyncSourceKind.HTTP.value)
            .put("url", source.url)
            .put("auth", encodeHttpAuth(source.auth))
    }

    private fun encodeHttpAuth(auth: HttpAuth): JSONObject = when (auth) {
        HttpAuth.None -> JSONObject().put("type", "none")
        HttpAuth.Bearer -> JSONObject().put("type", "bearer")
        is HttpAuth.Header -> JSONObject().put("type", "header").put("name", auth.name)
    }

    private fun testFailureJson(
        http: Int,
        error: String,
        fingerprintShort: String? = null,
        bytes: Int = 0,
    ): String = JSONObject().apply {
        put("ok", false)
        put("http", http)
        put("error", LanTransferHtml.sanitizeError(error))
        put("fingerprintShort", fingerprintShort ?: JSONObject.NULL)
        put("bytes", bytes)
        put("changes", JSONArray())
        put("unavailable", 0)
    }.toString()

    internal companion object {
        private val TEST_KEYS = setOf("source", "credential", "tvName")
        private val SAVE_KEYS = setOf("enabled", "mode", "intervalMinutes", "source", "credential", "tvName")
        private val DISCONNECT_KEYS = setOf("keepChanges")
        private val GITHUB_SOURCE_KEYS = setOf("kind", "owner", "repo", "ref", "path")
        private val GITLAB_SOURCE_KEYS = setOf("kind", "baseUrl", "project", "ref", "path")
        private val HTTP_SOURCE_KEYS = setOf("kind", "url", "auth")
        private val AUTH_TYPE_ONLY_KEYS = setOf("type")
        private val AUTH_HEADER_KEYS = setOf("type", "name")
        private val CREDENTIAL_KEYS = setOf("action", "sealed")

        internal fun httpCodeOf(error: SyncError): Int = when (error) {
            is SyncError.Auth -> error.code
            SyncError.NotFound -> 404
            is SyncError.RateLimited -> 429
            is SyncError.Redirected -> error.code
            is SyncError.Server -> error.code
            SyncError.Offline, SyncError.Timeout, SyncError.TooLarge, is SyncError.Invalid, SyncError.NeedsCredential -> 0
        }

        internal fun friendlyErrorOf(error: SyncError): String = when (error) {
            SyncError.Offline -> "Could not reach the remote host."
            SyncError.Timeout -> "Connection timed out."
            is SyncError.Auth -> if (error.code == 401) {
                "Token rejected (HTTP 401)."
            } else {
                "Access forbidden (HTTP ${error.code}). Check token permissions."
            }
            SyncError.NotFound -> "Remote file not found (HTTP 404). Check the path or token."
            is SyncError.RateLimited -> "Rate limited by remote host. Try again later."
            SyncError.TooLarge -> "Remote file exceeds the 512 KiB limit."
            is SyncError.Redirected -> "Remote source redirected (HTTP ${error.code}). Use the final URL."
            is SyncError.Server -> "Remote server error (HTTP ${error.code})."
            is SyncError.Invalid -> LanTransferHtml.sanitizeError(error.reason)
            SyncError.NeedsCredential -> "Saved token could not be read. Re-enter it on your phone."
        }
    }
}
