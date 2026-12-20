package com.georgebuilds.tvhome.pilot

import android.content.Context
import android.system.ErrnoException
import android.system.Os
import com.georgebuilds.tvhome.core.profilesync.CredentialKind
import com.georgebuilds.tvhome.core.profilesync.GitHubSource
import com.georgebuilds.tvhome.core.profilesync.GitLabSource
import com.georgebuilds.tvhome.core.profilesync.HttpAuth
import com.georgebuilds.tvhome.core.profilesync.HttpSource
import com.georgebuilds.tvhome.core.profilesync.ProfileSyncMode as CoreProfileSyncMode
import com.georgebuilds.tvhome.core.profilesync.SyncHttp
import com.georgebuilds.tvhome.core.profilesync.SyncRedaction
import com.georgebuilds.tvhome.core.profilesync.SyncSchedule
import com.georgebuilds.tvhome.core.profilesync.SyncSecret
import com.georgebuilds.tvhome.core.profilesync.SyncSource
import com.georgebuilds.tvhome.core.profilesync.SyncSourceKind
import com.georgebuilds.tvhome.core.profilesync.SyncSourceRules
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal typealias ProfileSyncMode = CoreProfileSyncMode

internal enum class StoredCredentialState(val value: String) {
    NONE("none"),
    STORED("stored"),
    NEEDS_REENTRY("needs_reentry"),
    ;

    companion object {
        fun of(value: String?): StoredCredentialState? = entries.firstOrNull { it.value == value }
    }
}

/**
 * Credential status metadata persisted beside sync config. Never holds token characters.
 */
internal data class StoredCredentialMeta(
    val state: StoredCredentialState = StoredCredentialState.NONE,
    val kind: CredentialKind? = null,
    val savedAt: Long? = null,
) {
    companion object {
        fun none() = StoredCredentialMeta()

        fun stored(secret: SyncSecret, savedAtMs: Long) = StoredCredentialMeta(
            state = StoredCredentialState.STORED,
            kind = SyncRedaction.credentialKind(secret),
            savedAt = savedAtMs,
        )

        fun needsReentry(previous: StoredCredentialMeta) = StoredCredentialMeta(
            state = StoredCredentialState.NEEDS_REENTRY,
            kind = previous.kind,
            savedAt = previous.savedAt,
        )
    }
}

internal data class ProfileSyncConfig(
    val enabled: Boolean = false,
    val mode: ProfileSyncMode = ProfileSyncMode.AUTO,
    val intervalMinutes: Int = SyncSchedule.DEFAULT_INTERVAL_MINUTES,
    val source: SyncSource? = null,
    val credential: StoredCredentialMeta = StoredCredentialMeta.none(),
    val disconnectKeepChanges: Boolean? = null,
    val disconnectId: String? = null,
) {
    val isConfigured: Boolean get() = source != null
}

internal interface SyncPrefsStorage {
    fun getString(key: String): String?
    fun putString(key: String, value: String): Boolean
    fun remove(key: String): Boolean
}

private class SharedPreferencesSyncStorage(context: Context) : SyncPrefsStorage {
    private val prefs by lazy {
        context.applicationContext.getSharedPreferences(ProfileSyncConfigStore.PREFS_NAME, Context.MODE_PRIVATE)
    }

    override fun getString(key: String): String? = prefs.getString(key, null)

    override fun putString(key: String, value: String): Boolean =
        runCatching { prefs.edit().putString(key, value).commit() }.getOrDefault(false)

    override fun remove(key: String): Boolean =
        runCatching { prefs.edit().remove(key).commit() }.getOrDefault(false)
}

/**
 * Device-local non-secret Profile Sync configuration store (SharedPreferences `"sync"`)
 * and staged remote profile file manager (`noBackupFilesDir/sync/staged.json`).
 */
internal class ProfileSyncConfigStore internal constructor(
    private val storage: SyncPrefsStorage,
    private val stagedFile: File,
) {
    constructor(context: Context) : this(
        storage = SharedPreferencesSyncStorage(context),
        stagedFile = File(File(context.applicationContext.noBackupFilesDir, SYNC_DIR), STAGED_FILE),
    )

    fun load(): ProfileSyncConfig = synchronized(lock) {
        val raw = storage.getString(KEY_CONFIG) ?: return@synchronized ProfileSyncConfig()
        decode(raw)
    }

    fun save(config: ProfileSyncConfig): Boolean = synchronized(lock) {
        val previous = storage.getString(KEY_CONFIG)
        val normalized = normalize(config)
        if (storage.putString(KEY_CONFIG, encode(normalized))) return@synchronized true
        if (previous == null) storage.remove(KEY_CONFIG) else storage.putString(KEY_CONFIG, previous)
        false
    }

    fun clear(): Boolean = synchronized(lock) {
        if (!clearStagedLocked()) return@synchronized false
        val previous = storage.getString(KEY_CONFIG)
        if (storage.remove(KEY_CONFIG)) return@synchronized true
        if (previous != null) storage.putString(KEY_CONFIG, previous)
        false
    }

    fun hasStaged(): Boolean = synchronized(lock) { stagedFile.isFile }

    fun writeStaged(bytes: ByteArray): Boolean = synchronized(lock) {
        if (bytes.size > MAX_STAGED_BYTES) return@synchronized false
        val parent = stagedFile.parentFile ?: return@synchronized false
        if (!parent.exists() && !parent.mkdirs()) return@synchronized false
        chmodIfAvailable(parent, DIR_MODE)
        val tempFile = File(parent, "$STAGED_FILE.tmp")
        return@synchronized try {
            FileOutputStream(tempFile).use { out ->
                fchmodIfAvailable(out, FILE_MODE)
                out.write(bytes)
                out.flush()
                out.fd.sync()
            }
            moveAtomically(tempFile, stagedFile)
            chmodIfAvailable(stagedFile, FILE_MODE)
            true
        } catch (_: IOException) {
            tempFile.delete()
            false
        }
    }

    fun readStaged(): ByteArray? = synchronized(lock) {
        if (!stagedFile.isFile) return@synchronized null
        if (stagedFile.length() > MAX_STAGED_BYTES) return@synchronized null
        try {
            FileInputStream(stagedFile).use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                var total = 0
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > MAX_STAGED_BYTES) return@synchronized null
                    out.write(buffer, 0, read)
                }
                out.toByteArray()
            }
        } catch (_: IOException) {
            null
        }
    }

    fun clearStaged(): Boolean = synchronized(lock) { clearStagedLocked() }

    private fun clearStagedLocked(): Boolean {
        val tempFile = stagedFile.parentFile?.let { File(it, "$STAGED_FILE.tmp") }
        val tempCleared = tempFile == null || !tempFile.exists() || tempFile.delete()
        return tempCleared && (!stagedFile.exists() || stagedFile.delete())
    }

    private fun moveAtomically(source: File, target: File) {
        try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun chmodIfAvailable(file: File, mode: Int) {
        try {
            Os.chmod(file.path, mode)
        } catch (_: ErrnoException) {
        } catch (_: LinkageError) {
        } catch (_: RuntimeException) {
        }
    }

    private fun fchmodIfAvailable(stream: FileOutputStream, mode: Int) {
        try {
            Os.fchmod(stream.fd, mode)
        } catch (_: ErrnoException) {
        } catch (_: IOException) {
        } catch (_: LinkageError) {
        } catch (_: RuntimeException) {
        }
    }

    internal companion object {
        const val SCHEMA_VERSION = 1
        const val PREFS_NAME = "sync"
        const val KEY_CONFIG = "config_v1"
        const val SYNC_DIR = "sync"
        const val STAGED_FILE = "staged.json"
        const val MAX_STAGED_BYTES = SyncHttp.MAX_BYTES
        private const val DIR_MODE = 0b111_000_000 // 0700
        private const val FILE_MODE = 0b110_000_000 // 0600
        private val lock = Any()

        internal fun normalize(config: ProfileSyncConfig): ProfileSyncConfig {
            val source = config.source
            val credential = if (config.credential.state == StoredCredentialState.NONE) {
                StoredCredentialMeta.none()
            } else {
                config.credential.copy(savedAt = config.credential.savedAt?.takeIf { it >= 0L })
            }
            return ProfileSyncConfig(
                enabled = config.enabled && source != null,
                mode = config.mode,
                intervalMinutes = SyncSchedule.interval(config.intervalMinutes),
                source = source,
                credential = credential,
                disconnectKeepChanges = config.disconnectKeepChanges,
                disconnectId = config.disconnectId.takeIf { config.disconnectKeepChanges != null },
            )
        }

        internal fun encode(config: ProfileSyncConfig): String {
            val normalized = normalize(config)
            val root = JSONObject()
                .put("v", SCHEMA_VERSION)
                .put("enabled", normalized.enabled)
                .put("mode", normalized.mode.value)
                .put("intervalMinutes", normalized.intervalMinutes)
            normalized.source?.let { root.put("source", encodeSource(it)) }
            normalized.disconnectKeepChanges?.let { root.put("disconnectKeepChanges", it) }
            normalized.disconnectId?.let { root.put("disconnectId", it) }
            root.put("credential", encodeCredential(normalized.credential))
            return root.toString()
        }

        internal fun decode(raw: String): ProfileSyncConfig {
            val root = try {
                JSONObject(raw)
            } catch (_: JSONException) {
                return ProfileSyncConfig()
            }
            val version = root.opt("v")
            if (version !is Int || version != SCHEMA_VERSION) {
                return ProfileSyncConfig()
            }
            val mode = ProfileSyncMode.of(root.optString("mode", "")) ?: ProfileSyncMode.AUTO
            val interval = SyncSchedule.interval(root.optInt("intervalMinutes", SyncSchedule.DEFAULT_INTERVAL_MINUTES))
            val sourceObj = root.optJSONObject("source")
            val source = if (sourceObj != null) {
                decodeSource(sourceObj) ?: return ProfileSyncConfig()
            } else {
                if (root.has("source") && !root.isNull("source")) return ProfileSyncConfig()
                null
            }
            val enabled = root.optBoolean("enabled", false) && source != null
            val credential = decodeCredential(root.optJSONObject("credential"))
            return ProfileSyncConfig(
                enabled = enabled,
                mode = mode,
                intervalMinutes = interval,
                source = source,
                credential = credential,
                disconnectKeepChanges = root.opt("disconnectKeepChanges") as? Boolean,
                disconnectId = (root.opt("disconnectId") as? String)?.takeIf { it.isNotEmpty() },
            )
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

        private fun decodeSource(obj: JSONObject): SyncSource? {
            val kind = SyncSourceKind.of(obj.optString("kind", "")) ?: return null
            return when (kind) {
                SyncSourceKind.GITHUB -> {
                    val owner = requiredNonEmptyString(obj, "owner") ?: return null
                    val repo = requiredNonEmptyString(obj, "repo") ?: return null
                    val ref = requiredNonEmptyString(obj, "ref") ?: return null
                    val path = requiredNonEmptyString(obj, "path") ?: return null
                    GitHubSource(owner = owner, repo = repo, ref = ref, path = path)
                }
                SyncSourceKind.GITLAB -> {
                    val baseUrl = optionalString(obj, "baseUrl") ?: GitLabSource.DEFAULT_BASE_URL
                    val project = requiredNonEmptyString(obj, "project") ?: return null
                    val ref = requiredNonEmptyString(obj, "ref") ?: return null
                    val path = requiredNonEmptyString(obj, "path") ?: return null
                    GitLabSource(baseUrl = baseUrl, project = project, ref = ref, path = path)
                }
                SyncSourceKind.HTTP -> {
                    val url = requiredNonEmptyString(obj, "url") ?: return null
                    val auth = if (!obj.has("auth") || obj.isNull("auth")) {
                        HttpAuth.None
                    } else {
                        decodeHttpAuth(obj.optJSONObject("auth") ?: return null) ?: return null
                    }
                    HttpSource(url = url, auth = auth)
                }
            }
        }

        private fun decodeHttpAuth(obj: JSONObject?): HttpAuth? {
            if (obj == null) return HttpAuth.None
            return when (obj.optString("type", "")) {
                "none" -> HttpAuth.None
                "bearer" -> HttpAuth.Bearer
                "header" -> {
                    val name = requiredNonEmptyString(obj, "name") ?: return null
                    if (!SyncSourceRules.isAllowedHeaderName(name)) return null
                    HttpAuth.Header(name)
                }
                else -> null
            }
        }

        private fun encodeCredential(meta: StoredCredentialMeta): JSONObject = JSONObject().apply {
            put("state", meta.state.value)
            if (meta.state != StoredCredentialState.NONE) {
                meta.kind?.let { put("kind", it.value) }
                meta.savedAt?.let { put("savedAt", it) }
            }
        }

        private fun decodeCredential(obj: JSONObject?): StoredCredentialMeta {
            if (obj == null) return StoredCredentialMeta.none()
            val state = StoredCredentialState.of(obj.optString("state", "")) ?: return StoredCredentialMeta.none()
            if (state == StoredCredentialState.NONE) return StoredCredentialMeta.none()
            val kindRaw = optionalString(obj, "kind")
            val kind = kindRaw?.let { raw ->
                CredentialKind.entries.firstOrNull { it.value == raw } ?: CredentialKind.OTHER
            }
            val rawSaved = if (obj.has("savedAt") && !obj.isNull("savedAt")) obj.opt("savedAt") else null
            val savedAt = when (rawSaved) {
                is Long -> rawSaved
                is Int -> rawSaved.toLong()
                else -> null
            }?.takeIf { it >= 0L }
            return StoredCredentialMeta(state = state, kind = kind, savedAt = savedAt)
        }

        private fun requiredNonEmptyString(obj: JSONObject, key: String): String? {
            if (!obj.has(key) || obj.isNull(key)) return null
            val raw = obj.opt(key) as? String ?: return null
            return raw.takeIf { it.isNotEmpty() }
        }

        private fun optionalString(obj: JSONObject, key: String): String? {
            if (!obj.has(key) || obj.isNull(key)) return null
            val raw = obj.opt(key) as? String ?: return null
            return raw.takeIf { it.isNotEmpty() }
        }
    }
}
