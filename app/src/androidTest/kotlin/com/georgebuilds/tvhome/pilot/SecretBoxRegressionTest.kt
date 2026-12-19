package com.georgebuilds.tvhome.pilot

import android.content.Context
import android.content.ContextWrapper
import android.system.Os
import androidx.test.platform.app.InstrumentationRegistry
import com.georgebuilds.tvhome.core.HomeAppearance
import com.georgebuilds.tvhome.core.HomeColorMode
import com.georgebuilds.tvhome.core.HomeLayout
import com.georgebuilds.tvhome.core.HomeProfile
import com.georgebuilds.tvhome.core.HomeTheme
import com.georgebuilds.tvhome.core.profilesync.CredentialKind
import com.georgebuilds.tvhome.core.profilesync.GitHubSource
import com.georgebuilds.tvhome.core.profilesync.HttpCall
import com.georgebuilds.tvhome.core.profilesync.SyncSecret
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.KeyStore
import java.util.UUID

class SecretBoxRegressionTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun withIsolatedSecretBox(test: (SecretBox, File, String) -> Unit) {
        val id = UUID.randomUUID().toString()
        val dir = File(context.noBackupFilesDir, "sync-test-$id")
        val alias = "mirror.sync.test.$id"
        val box = SecretBox(dir, alias)
        try {
            test(box, dir, alias)
        } finally {
            box.clear()
            dir.deleteRecursively()
        }
    }

    private fun keyStoreContains(alias: String): Boolean {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return ks.containsAlias(alias)
    }

    private fun deleteKeyStoreAlias(alias: String) {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (ks.containsAlias(alias)) {
            ks.deleteEntry(alias)
        }
    }

    @Test fun roundTripsSecretReportsProtectionAndEnforcesPrivatePermissions() = withIsolatedSecretBox { box, dir, alias ->
        val source = GitHubSource("georgebuilds", "home-config", "main", "tvs/office.json")
        val scope = source.credentialScope()
        val tokenValue = "github_pat_11AAABBBCCC_testSecretRoundTrip"

        assertEquals(SecretBox.ReadResult.Absent, box.read(scope))
        assertEquals(SecretBox.ProtectionLevel.UNKNOWN, box.protectionLevel())

        val secret = SyncSecret(tokenValue.toCharArray())
        val saveResult = box.save(scope, secret)
        secret.wipe()

        assertTrue("Expected Saved, got $saveResult", saveResult is SecretBox.SaveResult.Saved)
        val protection = (saveResult as SecretBox.SaveResult.Saved).protection
        assertTrue(
            "Expected HARDWARE or SOFTWARE protection level on Android Keystore, got $protection",
            protection == SecretBox.ProtectionLevel.HARDWARE || protection == SecretBox.ProtectionLevel.SOFTWARE,
        )
        assertEquals(protection, box.protectionLevel())
        assertTrue(box.hasBlob())
        assertTrue(keyStoreContains(alias))

        val blobFile = File(dir, SecretBox.CREDENTIAL_FILE)
        val rawBlob = blobFile.readBytes()
        assertEquals(SecretBox.FORMAT_VERSION, rawBlob[0])
        assertFalse("Ciphertext blob must not contain plaintext token", rawBlob.toString(Charsets.ISO_8859_1).contains(tokenValue))
        val mode = Os.stat(blobFile.path).st_mode and 0x1FF
        assertEquals("Expected 0600 permissions on credential.bin", 0b110_000_000, mode)

        val readResult = box.read(scope)
        assertTrue("Expected Found, got $readResult", readResult is SecretBox.ReadResult.Found)
        val loaded = (readResult as SecretBox.ReadResult.Found).secret
        try {
            assertEquals(tokenValue, loaded.reveal())
            assertEquals("SyncSecret(***)", loaded.toString())
        } finally {
            loaded.wipe()
        }

        // Re-saving uses a fresh random IV and produces different ciphertext bytes.
        val secretAgain = SyncSecret(tokenValue.toCharArray())
        val saveAgain = box.save(scope, secretAgain)
        secretAgain.wipe()
        assertTrue(saveAgain is SecretBox.SaveResult.Saved)
        val secondBlob = blobFile.readBytes()
        assertNotEquals(rawBlob.contentToString(), secondBlob.contentToString())

        val readAgain = box.read(scope)
        assertTrue(readAgain is SecretBox.ReadResult.Found)
        val loadedAgain = (readAgain as SecretBox.ReadResult.Found).secret
        try {
            assertEquals(tokenValue, loadedAgain.reveal())
        } finally {
            loadedAgain.wipe()
        }
    }

    @Test fun aadMismatchDeletesBlobAndAliasAndReturnsNeedsReentry() = withIsolatedSecretBox { box, _, alias ->
        val originalScope = GitHubSource("georgebuilds", "home-config", "main", "tvs/office.json").credentialScope()
        val otherScope = GitHubSource("otherowner", "other-repo", "main", "tvs/office.json").credentialScope()
        assertNotEquals(originalScope, otherScope)

        val secret = SyncSecret("github_pat_aad_bound_secret".toCharArray())
        assertTrue(box.save(originalScope, secret) is SecretBox.SaveResult.Saved)
        secret.wipe()

        assertEquals(SecretBox.ReadResult.NeedsReentry, box.read(otherScope))
        assertFalse("Blob should be deleted after AAD mismatch", box.hasBlob())
        assertFalse("Key alias should be deleted after AAD mismatch", keyStoreContains(alias))
        assertEquals(SecretBox.ReadResult.Absent, box.read(originalScope))
    }

    @Test fun keyAliasDeletionTriggersNeedsReentryAndCleansBlob() = withIsolatedSecretBox { box, _, alias ->
        val scope = GitHubSource("georgebuilds", "home-config", "main", "tvs/office.json").credentialScope()
        val secret = SyncSecret("github_pat_alias_deleted_secret".toCharArray())
        assertTrue(box.save(scope, secret) is SecretBox.SaveResult.Saved)
        secret.wipe()

        deleteKeyStoreAlias(alias)
        assertFalse(keyStoreContains(alias))
        assertTrue(box.hasBlob())

        assertEquals(SecretBox.ReadResult.NeedsReentry, box.read(scope))
        assertFalse("Orphaned blob should be deleted on NeedsReentry", box.hasBlob())
    }

    @Test fun corruptBlobTriggersNeedsReentryAndRemovesBlobAndAlias() = withIsolatedSecretBox { box, dir, alias ->
        val scope = GitHubSource("georgebuilds", "home-config", "main", "tvs/office.json").credentialScope()
        val secret = SyncSecret("github_pat_corrupt_test_secret".toCharArray())
        assertTrue(box.save(scope, secret) is SecretBox.SaveResult.Saved)
        secret.wipe()

        val blobFile = File(dir, SecretBox.CREDENTIAL_FILE)
        val tampered = blobFile.readBytes()
        tampered[tampered.lastIndex] = (tampered.last().toInt() xor 0xFF).toByte()
        blobFile.writeBytes(tampered)

        assertEquals(SecretBox.ReadResult.NeedsReentry, box.read(scope))
        assertFalse(box.hasBlob())
        assertFalse(keyStoreContains(alias))

        // Wrong version byte also cleans up and returns NeedsReentry.
        val secret2 = SyncSecret("github_pat_corrupt_version_secret".toCharArray())
        assertTrue(box.save(scope, secret2) is SecretBox.SaveResult.Saved)
        secret2.wipe()
        val badVersion = blobFile.readBytes()
        badVersion[0] = 0x02
        blobFile.writeBytes(badVersion)

        assertEquals(SecretBox.ReadResult.NeedsReentry, box.read(scope))
        assertFalse(box.hasBlob())
        assertFalse(keyStoreContains(alias))
    }

    @Test fun clearRemovesBlobAndKeyAlias() = withIsolatedSecretBox { box, _, alias ->
        val scope = GitHubSource("georgebuilds", "home-config", "main", "tvs/office.json").credentialScope()
        val secret = SyncSecret("github_pat_clear_test_secret".toCharArray())
        assertTrue(box.save(scope, secret) is SecretBox.SaveResult.Saved)
        secret.wipe()

        assertTrue(box.hasBlob())
        assertTrue(keyStoreContains(alias))

        box.clear()

        assertFalse(box.hasBlob())
        assertFalse(keyStoreContains(alias))
        assertEquals(SecretBox.ReadResult.Absent, box.read(scope))
        assertEquals(SecretBox.ProtectionLevel.UNKNOWN, box.protectionLevel())
    }

    @Test fun zeroLeakSentinelNeverAppearsInConfigStoreLayoutStoreOrExportedProfile() {
        val id = UUID.randomUUID().toString()
        val syncPrefsName = "test-sync-$id"
        val layoutPrefsName = "test-layout-$id"
        val syncPrefs = context.getSharedPreferences(syncPrefsName, Context.MODE_PRIVATE)
        val layoutPrefs = context.getSharedPreferences(layoutPrefsName, Context.MODE_PRIVATE)
        val noBackupSubdir = File(context.noBackupFilesDir, "sync-sentinel-$id")
        val alias = "mirror.sync.sentinel.$id"

        val scopedContext = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String, mode: Int) = when (name) {
                ProfileSyncConfigStore.PREFS_NAME -> syncPrefs
                "layout" -> layoutPrefs
                else -> super.getSharedPreferences(name, mode)
            }
            override fun getNoBackupFilesDir(): File = noBackupSubdir
        }

        val syncPrefsFile = File(context.applicationInfo.dataDir, "shared_prefs/$syncPrefsName.xml")
        val layoutPrefsFile = File(context.applicationInfo.dataDir, "shared_prefs/$layoutPrefsName.xml")
        val secretBox = SecretBox(File(noBackupSubdir, SecretBox.SYNC_DIR), alias)
        val configStore = ProfileSyncConfigStore(scopedContext)
        val layoutStore = LayoutStore(scopedContext)

        val sentinelBody = "ZERO_LEAK_SENTINEL_9x4K7m2P8Q"
        val sentinelToken = "github_pat_$sentinelBody"
        val source = GitHubSource("georgebuilds", "home-config", "main", "tvs/office.json")

        try {
            val secret = SyncSecret(sentinelToken.toCharArray())
            val saveSecretResult = secretBox.save(source.credentialScope(), secret)
            assertTrue(saveSecretResult is SecretBox.SaveResult.Saved)

            val config = ProfileSyncConfig(
                enabled = true,
                mode = ProfileSyncMode.AUTO,
                intervalMinutes = 15,
                source = source,
                credential = StoredCredentialMeta.stored(secret, 1_734_567_890_000L),
            )
            assertTrue(configStore.save(config))
            assertEquals(config, configStore.load())
            assertEquals(CredentialKind.GITHUB_FINE_GRAINED, configStore.load().credential.kind)

            val profile = HomeProfile(
                order = listOf("example.tv/example.tv.First", "example.tv/example.tv.Second"),
                appearance = HomeAppearance(HomeTheme.HEARTH, HomeColorMode.LIGHT, HomeLayout.LIST),
                hidden = setOf("example.tv/example.tv.Second"),
            )
            assertEquals(LayoutStore.Result.SAVED, layoutStore.apply(HomeProfile(), profile))

            val exportedDoc = LayoutProfile.document(layoutStore.active()).toString()
            val exportedBytes = LayoutProfile.encode(layoutStore.active()).toString(Charsets.UTF_8)
            assertTrue(configStore.writeStaged(LayoutProfile.encode(profile)))
            val stagedBytes = requireNotNull(configStore.readStaged()).toString(Charsets.UTF_8)

            val surfaces = listOf(
                "LayoutProfile.document" to exportedDoc,
                "LayoutProfile.encode" to exportedBytes,
                "staged.json" to stagedBytes,
                "sync prefs map" to syncPrefs.all.toString(),
                "layout prefs map" to layoutPrefs.all.toString(),
                "SyncSecret.toString" to secret.toString(),
                "HttpCall.toString" to HttpCall(
                    "GET",
                    "https://api.github.com/repos/georgebuilds/home-config/contents/tvs/office.json?ref=main",
                    listOf("Authorization" to "Bearer $sentinelToken"),
                ).toString(),
                "SyncSource.label" to source.label(),
                "SyncSource.identity" to source.identity(),
                "SyncSource.credentialScope" to source.credentialScope(),
            )
            for ((name, text) in surfaces) {
                assertFalse("$name leaked sentinel token", text.contains(sentinelToken))
                assertFalse("$name leaked sentinel body", text.contains(sentinelBody))
            }

            if (syncPrefsFile.isFile) {
                val xml = syncPrefsFile.readText(Charsets.UTF_8)
                assertFalse("sync.xml leaked sentinel token", xml.contains(sentinelToken))
                assertFalse("sync.xml leaked sentinel body", xml.contains(sentinelBody))
                assertTrue("sync.xml should record credential kind", xml.contains("github_fine_grained"))
            }
            if (layoutPrefsFile.isFile) {
                val xml = layoutPrefsFile.readText(Charsets.UTF_8)
                assertFalse("layout.xml leaked sentinel token", xml.contains(sentinelToken))
                assertFalse("layout.xml leaked sentinel body", xml.contains(sentinelBody))
            }
            val credentialBin = File(File(noBackupSubdir, SecretBox.SYNC_DIR), SecretBox.CREDENTIAL_FILE)
            assertTrue(credentialBin.isFile)
            val rawBin = credentialBin.readBytes().toString(Charsets.ISO_8859_1)
            assertFalse("credential.bin leaked plaintext sentinel", rawBin.contains(sentinelBody))

            secret.wipe()
        } finally {
            secretBox.clear()
            configStore.clear()
            noBackupSubdir.deleteRecursively()
            syncPrefsFile.delete()
            File(syncPrefsFile.path + ".bak").delete()
            layoutPrefsFile.delete()
            File(layoutPrefsFile.path + ".bak").delete()
            context.deleteSharedPreferences(syncPrefsName)
            context.deleteSharedPreferences(layoutPrefsName)
        }
    }
}
