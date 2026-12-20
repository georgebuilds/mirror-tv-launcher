package com.georgebuilds.tvhome.pilot

import com.georgebuilds.tvhome.core.profilesync.CredentialKind
import com.georgebuilds.tvhome.core.profilesync.GitHubSource
import com.georgebuilds.tvhome.core.profilesync.GitLabSource
import com.georgebuilds.tvhome.core.profilesync.HttpAuth
import com.georgebuilds.tvhome.core.profilesync.HttpSource
import com.georgebuilds.tvhome.core.profilesync.SyncError
import com.georgebuilds.tvhome.core.profilesync.SyncSecret
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock

class ProfileSyncCoordinatorHelperTest {
    @Test fun disconnectWaitCancelsAgainWhileAPullHoldsTheLockAndTakesItOnceFree() {
        val lock = ReentrantLock()
        val held = CountDownLatch(1)
        val release = CountDownLatch(1)
        // A pull that took the lock after disconnect's first cancel: it lets go only once cancelled again.
        val pull = Thread {
            lock.lock()
            try {
                held.countDown()
                release.await(10, TimeUnit.SECONDS)
            } finally {
                lock.unlock()
            }
        }.apply { start() }
        assertTrue(held.await(5, TimeUnit.SECONDS))
        val recancels = AtomicInteger(0)
        val taken = ProfileSyncCoordinator.lockRecancelling(lock, timeoutMs = 5_000L, sliceMs = 20L) {
            if (recancels.incrementAndGet() == 3) release.countDown()
        }
        assertTrue(taken)
        assertTrue(lock.isHeldByCurrentThread)
        assertEquals(3, recancels.get())
        lock.unlock()
        pull.join(5_000L)

        // A free lock is taken at once without cancelling anything.
        assertTrue(ProfileSyncCoordinator.lockRecancelling(lock, 1_000L, 20L) { fail("Nothing to cancel") })
        lock.unlock()

        // A pull that never lets go: the wait gives up at the deadline, after cancelling on every slice.
        val stuck = Thread { lock.lock() }.apply { start(); join(5_000L) }
        val clock = AtomicLong(0L)
        val slices = AtomicInteger(0)
        assertFalse(
            ProfileSyncCoordinator.lockRecancelling(lock, timeoutMs = 50L, sliceMs = 10L, nowMs = { clock.get() }) {
                slices.incrementAndGet()
                clock.addAndGet(10L)
            },
        )
        assertEquals(5, slices.get())
        assertFalse(stuck.isAlive)
    }

    @Test fun requiresLocalNetworkPermissionOnlyForPrivateHttpSources() {
        assertFalse(ProfileSyncCoordinator.requiresLocalNetworkPermission(GitHubSource("o", "r", "main", "p.json")))
        assertFalse(ProfileSyncCoordinator.requiresLocalNetworkPermission(GitLabSource(project = "g/p", ref = "main", path = "p.json")))
        assertFalse(ProfileSyncCoordinator.requiresLocalNetworkPermission(HttpSource("https://example.test/p.json")))
        assertFalse(ProfileSyncCoordinator.requiresLocalNetworkPermission(HttpSource("https://192.168.0.201:8789/p.json")))
        assertFalse(ProfileSyncCoordinator.requiresLocalNetworkPermission(HttpSource("http://127.0.0.1:8789/p.json")))
        assertTrue(ProfileSyncCoordinator.requiresLocalNetworkPermission(HttpSource("http://192.168.0.201:8789/p.json", HttpAuth.None)))
        assertTrue(ProfileSyncCoordinator.requiresLocalNetworkPermission(HttpSource("http://10.0.2.2:8080/p.json", HttpAuth.None)))
        assertTrue(ProfileSyncCoordinator.requiresLocalNetworkPermission(HttpSource("http://172.16.1.5/p.json", HttpAuth.None)))
    }

    @Test fun mapsAllSyncErrorsAndProviderShortNames() {
        assertEquals("GitHub", ProfileSyncCoordinator.providerShortName(GitHubSource("o", "r", "main", "p.json")))
        assertEquals("GitLab", ProfileSyncCoordinator.providerShortName(GitLabSource(project = "g/p", ref = "main", path = "p.json")))
        assertEquals("URL", ProfileSyncCoordinator.providerShortName(HttpSource("https://example.test/p.json")))

        assertEquals(SyncStatusState.OFFLINE to SyncErrorCode.OFFLINE, ProfileSyncCoordinator.mapError(SyncError.Offline))
        assertEquals(SyncStatusState.OFFLINE to SyncErrorCode.TIMEOUT, ProfileSyncCoordinator.mapError(SyncError.Timeout))
        assertEquals(SyncStatusState.OFFLINE to SyncErrorCode.SERVER, ProfileSyncCoordinator.mapError(SyncError.Server(503)))
        assertEquals(SyncStatusState.OFFLINE to SyncErrorCode.RATE_LIMITED, ProfileSyncCoordinator.mapError(SyncError.RateLimited(1_000L)))
        assertEquals(SyncStatusState.NEEDS_ACTION to SyncErrorCode.AUTH_401, ProfileSyncCoordinator.mapError(SyncError.Auth(401)))
        assertEquals(SyncStatusState.NEEDS_ACTION to SyncErrorCode.AUTH_403, ProfileSyncCoordinator.mapError(SyncError.Auth(403)))
        assertEquals(SyncStatusState.NEEDS_ACTION to SyncErrorCode.NOT_FOUND, ProfileSyncCoordinator.mapError(SyncError.NotFound))
        assertEquals(SyncStatusState.NEEDS_ACTION to SyncErrorCode.REDIRECTED, ProfileSyncCoordinator.mapError(SyncError.Redirected(301)))
        assertEquals(SyncStatusState.NEEDS_ACTION to SyncErrorCode.NEEDS_CREDENTIAL, ProfileSyncCoordinator.mapError(SyncError.NeedsCredential))
        assertEquals(SyncStatusState.INVALID to SyncErrorCode.TOO_LARGE, ProfileSyncCoordinator.mapError(SyncError.TooLarge))
        assertEquals(SyncStatusState.INVALID to SyncErrorCode.INVALID, ProfileSyncCoordinator.mapError(SyncError.Invalid("Unknown theme.")))

        for (state in SyncStatusState.entries) {
            assertEquals(state, SyncStatusState.of(state.value))
        }
        assertNull(SyncStatusState.of("bogus"))
        assertNull(SyncStatusState.of(null))

        for (code in SyncErrorCode.entries) {
            assertEquals(code, SyncErrorCode.of(code.value))
        }
        assertNull(SyncErrorCode.of("bogus"))
        assertNull(SyncErrorCode.of(null))
    }

    @Test fun thumbnailPrefetchAuthGatesSourceAndSecretWhenSyncIsPaused() {
        val gh = GitHubSource("o", "r", "main", "fleet.json")
        val pausedConfig = ProfileSyncConfig(
            enabled = false,
            source = gh,
            credential = StoredCredentialMeta(StoredCredentialState.STORED, CredentialKind.GITHUB_FINE_GRAINED, 1L),
        )
        var secretReads = 0
        val reader: (String) -> SecretBox.ReadResult = {
            secretReads++
            SecretBox.ReadResult.Found(SyncSecret("ghp_test".toCharArray()))
        }

        // Paused + background (manual = false): MUST NOT read SecretBox or expose SyncSource.
        val (pausedSrc, pausedSecret) = ProfileSyncCoordinator.resolveThumbnailPrefetchAuth(
            config = pausedConfig,
            manual = false,
            readSecret = reader,
        )
        assertNull(pausedSrc)
        assertNull(pausedSecret)
        assertEquals(0, secretReads)

        // Paused + manual Sync now (manual = true): allowed to revalidate thumbnails with source & secret.
        val (manualSrc, manualSecret) = ProfileSyncCoordinator.resolveThumbnailPrefetchAuth(
            config = pausedConfig,
            manual = true,
            readSecret = reader,
        )
        assertEquals(gh, manualSrc)
        assertEquals(1, secretReads)
        assertEquals("ghp_test", manualSecret?.reveal())
        manualSecret?.wipe()

        // Enabled + background: allowed.
        val enabledConfig = pausedConfig.copy(enabled = true)
        val (enabledSrc, enabledSecret) = ProfileSyncCoordinator.resolveThumbnailPrefetchAuth(
            config = enabledConfig,
            manual = false,
            readSecret = reader,
        )
        assertEquals(gh, enabledSrc)
        assertEquals(2, secretReads)
        assertEquals("ghp_test", enabledSecret?.reveal())
        enabledSecret?.wipe()

        // Enabled without stored credential: returns source without reading SecretBox.
        val unauthConfig = enabledConfig.copy(credential = StoredCredentialMeta.none())
        val (unauthSrc, unauthSecret) = ProfileSyncCoordinator.resolveThumbnailPrefetchAuth(
            config = unauthConfig,
            manual = false,
            readSecret = reader,
        )
        assertEquals(gh, unauthSrc)
        assertNull(unauthSecret)
        assertEquals(2, secretReads)
    }
}
