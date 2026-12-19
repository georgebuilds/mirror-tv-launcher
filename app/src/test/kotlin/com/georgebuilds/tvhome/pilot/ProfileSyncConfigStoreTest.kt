package com.georgebuilds.tvhome.pilot

import com.georgebuilds.tvhome.core.profilesync.CredentialKind
import com.georgebuilds.tvhome.core.profilesync.GitHubSource
import com.georgebuilds.tvhome.core.profilesync.GitLabSource
import com.georgebuilds.tvhome.core.profilesync.HttpAuth
import com.georgebuilds.tvhome.core.profilesync.HttpSource
import com.georgebuilds.tvhome.core.profilesync.SyncHttp
import com.georgebuilds.tvhome.core.profilesync.SyncSchedule
import com.georgebuilds.tvhome.core.profilesync.SyncSecret
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ProfileSyncConfigStoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private class InMemorySyncPrefsStorage : SyncPrefsStorage {
        val values = linkedMapOf<String, String>()
        override fun getString(key: String): String? = values[key]
        override fun putString(key: String, value: String): Boolean {
            values[key] = value
            return true
        }
        override fun remove(key: String): Boolean {
            values.remove(key)
            return true
        }
    }

    private fun newStore(
        storage: InMemorySyncPrefsStorage = InMemorySyncPrefsStorage(),
        stagedFile: File = File(File(tempFolder.root, "sync"), "staged.json"),
    ) = ProfileSyncConfigStore(storage, stagedFile)

    @Test fun roundTripsGitHubGitLabAndHttpConfigurations() {
        val storage = InMemorySyncPrefsStorage()
        val store = newStore(storage)

        assertEquals(ProfileSyncConfig(), store.load())

        val github = ProfileSyncConfig(
            enabled = true,
            mode = ProfileSyncMode.AUTO,
            intervalMinutes = 15,
            source = GitHubSource("georgebuilds", "home-config", "main", "tvs/office.json"),
            credential = StoredCredentialMeta(
                state = StoredCredentialState.STORED,
                kind = CredentialKind.GITHUB_FINE_GRAINED,
                savedAt = 1_734_567_890_000L,
            ),
        )
        assertTrue(store.save(github))
        assertEquals(github, store.load())

        val rawJson = JSONObject(requireNotNull(storage.values[ProfileSyncConfigStore.KEY_CONFIG]))
        assertEquals(1, rawJson.getInt("v"))
        assertEquals(true, rawJson.getBoolean("enabled"))
        assertEquals("auto", rawJson.getString("mode"))
        assertEquals(15, rawJson.getInt("intervalMinutes"))
        assertEquals("github", rawJson.getJSONObject("source").getString("kind"))
        assertEquals("stored", rawJson.getJSONObject("credential").getString("state"))
        assertEquals("github_fine_grained", rawJson.getJSONObject("credential").getString("kind"))
        assertEquals(1_734_567_890_000L, rawJson.getJSONObject("credential").getLong("savedAt"))

        val gitlab = ProfileSyncConfig(
            enabled = true,
            mode = ProfileSyncMode.REVIEW,
            intervalMinutes = 0,
            source = GitLabSource("https://git.example.com", "family/tv", "prod", "fleet.json"),
            credential = StoredCredentialMeta(
                state = StoredCredentialState.NEEDS_REENTRY,
                kind = CredentialKind.GITLAB_PERSONAL,
                savedAt = 1_734_567_891_000L,
            ),
        )
        assertTrue(store.save(gitlab))
        assertEquals(gitlab, store.load())

        for (auth in listOf(HttpAuth.None, HttpAuth.Bearer, HttpAuth.Header("X-Mirror-Token"))) {
            val http = ProfileSyncConfig(
                enabled = false,
                mode = ProfileSyncMode.AUTO,
                intervalMinutes = 60,
                source = HttpSource("https://config.example.com/tv.json", auth),
                credential = if (auth == HttpAuth.None) {
                    StoredCredentialMeta.none()
                } else {
                    StoredCredentialMeta(StoredCredentialState.STORED, CredentialKind.OTHER, 1_734_567_892_000L)
                },
            )
            assertTrue(store.save(http))
            assertEquals(http, store.load())
        }
    }

    @Test fun serializedConfigNeverContainsAnyTokenCharacters() {
        val storage = InMemorySyncPrefsStorage()
        val store = newStore(storage)
        val secretBody = "SENTINEL_9x4K7m2P_NEVER_SERIALIZE"
        val samples = listOf(
            "github_pat_$secretBody" to CredentialKind.GITHUB_FINE_GRAINED,
            "ghp_$secretBody" to CredentialKind.GITHUB_CLASSIC,
            "glpat-$secretBody" to CredentialKind.GITLAB_PERSONAL,
            "opaque_$secretBody" to CredentialKind.OTHER,
        )
        for ((token, expectedKind) in samples) {
            val secret = SyncSecret(token.toCharArray())
            val meta = StoredCredentialMeta.stored(secret, 1_734_567_890_000L)
            assertEquals(expectedKind, meta.kind)
            val config = ProfileSyncConfig(
                enabled = true,
                source = GitHubSource("georgebuilds", "home-config", "main", "tvs/office.json"),
                credential = meta,
            )
            assertTrue(store.save(config))
            val serialized = requireNotNull(storage.values[ProfileSyncConfigStore.KEY_CONFIG])
            assertFalse("Token leaked into serialized sync config", serialized.contains(token))
            assertFalse("Secret body leaked into serialized sync config", serialized.contains(secretBody))
            assertFalse("Raw token prefix leaked into serialized sync config", serialized.contains("github_pat_"))
            assertFalse("Raw token prefix leaked into serialized sync config", serialized.contains("ghp_"))
            assertFalse("Raw token prefix leaked into serialized sync config", serialized.contains("glpat-"))
            secret.wipe()
        }
    }

    @Test fun handlesCorruptPayloadAndNormalizesUnsupportedValuesGracefully() {
        val storage = InMemorySyncPrefsStorage()
        val store = newStore(storage)

        val corruptPayloads = listOf(
            "",
            "{not valid json",
            "[]",
            """{"v":2,"enabled":true}""",
            """{"v":"1","enabled":true}""",
            """{"enabled":true}""",
            """{"v":1,"source":"not-an-object"}""",
            """{"v":1,"source":{"kind":"dropbox"}}""",
            """{"v":1,"source":{"kind":"github","owner":"a"}}""",
            """{"v":1,"source":{"kind":"gitlab","project":"a/b","ref":"main"}}""",
            """{"v":1,"source":{"kind":"http","url":"https://example.com/a.json","auth":"bearer"}}""",
            """{"v":1,"source":{"kind":"http","url":"https://example.com/a.json","auth":{"type":"header","name":"Host"}}}""",
            """{"v":1,"source":{"kind":"http","url":"https://example.com/a.json","auth":{"type":"header","name":"If-None-Match"}}}""",
            """{"v":1,"source":{"kind":"http","url":"https://example.com/a.json","auth":{"type":"unknown"}}}""",
        )
        for (raw in corruptPayloads) {
            storage.values[ProfileSyncConfigStore.KEY_CONFIG] = raw
            assertEquals("Expected safe default for: $raw", ProfileSyncConfig(), store.load())
        }

        // Unsupported mode, interval, unknown credential kind, negative savedAt, and omitted GitLab baseUrl degrade safely.
        storage.values[ProfileSyncConfigStore.KEY_CONFIG] =
            """{"v":1,"enabled":true,"mode":"future","intervalMinutes":999,"source":{"kind":"gitlab","project":"a/b","ref":"main","path":"tv.json"},"credential":{"state":"stored","kind":"future_pat","savedAt":-5}}"""
        val degraded = store.load()
        assertTrue(degraded.enabled)
        assertEquals(ProfileSyncMode.AUTO, degraded.mode)
        assertEquals(SyncSchedule.DEFAULT_INTERVAL_MINUTES, degraded.intervalMinutes)
        assertEquals(
            GitLabSource(GitLabSource.DEFAULT_BASE_URL, "a/b", "main", "tv.json"),
            degraded.source,
        )
        assertEquals(StoredCredentialState.STORED, degraded.credential.state)
        assertEquals(CredentialKind.OTHER, degraded.credential.kind)
        assertNull(degraded.credential.savedAt)

        // Enabling without a source normalizes to disabled; NONE credential strips stray metadata.
        assertTrue(
            store.save(
                ProfileSyncConfig(
                    enabled = true,
                    intervalMinutes = 7,
                    source = null,
                    credential = StoredCredentialMeta(StoredCredentialState.NONE, CredentialKind.GITHUB_CLASSIC, 123L),
                ),
            ),
        )
        val normalized = store.load()
        assertFalse(normalized.enabled)
        assertEquals(SyncSchedule.DEFAULT_INTERVAL_MINUTES, normalized.intervalMinutes)
        assertEquals(StoredCredentialMeta.none(), normalized.credential)
    }

    @Test fun stagedFileWritesAtomicallyEnforces512KiBCapAndClears() {
        val storage = InMemorySyncPrefsStorage()
        val stagedFile = File(File(tempFolder.root, "sync"), "staged.json")
        val store = newStore(storage, stagedFile)

        assertFalse(store.hasStaged())
        assertNull(store.readStaged())

        val initial = """{"version":3,"order":["a/b"]}""".toByteArray(Charsets.UTF_8)
        assertTrue(store.writeStaged(initial))
        assertTrue(store.hasStaged())
        assertArrayEquals(initial, store.readStaged())
        assertFalse(File(stagedFile.parentFile, "staged.json.tmp").exists())

        // Exact 512 KiB succeeds
        val exactCap = ByteArray(SyncHttp.MAX_BYTES) { 'z'.code.toByte() }
        assertTrue(store.writeStaged(exactCap))
        assertArrayEquals(exactCap, store.readStaged())

        // Oversize write (> 512 KiB) is rejected without clobbering existing staged file
        val overCap = ByteArray(SyncHttp.MAX_BYTES + 1) { 'x'.code.toByte() }
        assertFalse(store.writeStaged(overCap))
        assertArrayEquals(exactCap, store.readStaged())

        // clearStaged removes staged file
        assertTrue(store.clearStaged())
        assertFalse(store.hasStaged())
        assertNull(store.readStaged())

        // External oversized file is rejected on read
        stagedFile.parentFile?.mkdirs()
        stagedFile.writeBytes(overCap)
        assertNull(store.readStaged())

        // clear() wipes both config and staged file
        assertTrue(
            store.save(
                ProfileSyncConfig(
                    enabled = true,
                    source = GitHubSource("georgebuilds", "home-config", "main", "tvs/office.json"),
                ),
            ),
        )
        assertNotNull(storage.values[ProfileSyncConfigStore.KEY_CONFIG])
        assertTrue(store.clear())
        assertNull(storage.values[ProfileSyncConfigStore.KEY_CONFIG])
        assertFalse(store.hasStaged())
        assertEquals(ProfileSyncConfig(), store.load())
    }
}
