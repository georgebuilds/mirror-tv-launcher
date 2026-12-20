package com.georgebuilds.tvhome.pilot

import com.georgebuilds.tvhome.core.profilesync.HttpSource
import com.georgebuilds.tvhome.core.profilesync.SyncSchedule
import com.georgebuilds.tvhome.core.profilesync.SyncSecret
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileSyncMenuControllerTest {
    private val source = HttpSource("https://example.test/layout.json")
    private val config = ProfileSyncConfig(source = source)

    @Test fun menuDecisionsKeepPausedAndReviewConfigurationsAvailableAndWrapIntervals() {
        assertFalse(ProfileSyncMenuActions.canSync(ProfileSyncConfig()))
        assertFalse(ProfileSyncMenuActions.canSync(config.copy(disconnectKeepChanges = true)))
        assertTrue(ProfileSyncMenuActions.canSync(config.copy(enabled = false)))
        assertEquals(ProfileSyncMode.REVIEW, ProfileSyncMenuActions.nextMode(config.copy(mode = ProfileSyncMode.AUTO)))
        assertEquals(ProfileSyncMode.AUTO, ProfileSyncMenuActions.nextMode(config.copy(mode = ProfileSyncMode.REVIEW)))

        val intervals = SyncSchedule.INTERVAL_MINUTES
        assertEquals(intervals.last(), ProfileSyncMenuActions.nextInterval(intervals.first(), -1))
        assertEquals(intervals.first(), ProfileSyncMenuActions.nextInterval(intervals.last(), 1))
        assertEquals(ProfileSyncMenuActions.nextInterval(SyncSchedule.DEFAULT_INTERVAL_MINUTES, 1),
            ProfileSyncMenuActions.nextInterval(-1, 1))
    }

    @Test fun cancellationBeforeApprovalWipesSecretAndPreventsTheCommit() {
        val chars = "fixture".toCharArray()
        val request = request(chars)
        val fetchSecret = checkNotNull(request.copyReplacementSecret())
        request.cancel()
        assertFalse(request.beginCommit())
        assertTrue(chars.all { it == '\u0000' })
        assertEquals("fixture", fetchSecret.reveal())
        fetchSecret.wipe()
    }

    @Test fun cancellationDuringAnAuthorizedTransactionWipesSecretOnCompletion() {
        val chars = "fixture".toCharArray()
        val request = request(chars)
        assertTrue(request.beginCommit())
        request.cancel()
        assertFalse(request.beginCommit())
        assertEquals("fixture", String(chars))
        request.endCommit()
        assertTrue(chars.all { it == '\u0000' })
    }

    @Test fun retryCanAdvanceOnlyAcrossTheRequestsOwnUnchangedConnection() {
        val request = request(charArrayOf())
        val opening = checkNotNull(request.baseline)
        request.allowRetry(opening.copy(version = SyncConnectVersion(2, 0), config = config.copy(enabled = true)))
        request.allowRetry(opening.copy(version = SyncConnectVersion(3, 0)))
        request.allowRetry(opening.copy(version = SyncConnectVersion(2, 1)))
        request.allowRetry(opening.copy(version = SyncConnectVersion(2, 0, credential = 1)))
        assertEquals(opening, request.baseline)
        val retry = opening.copy(version = SyncConnectVersion(2, 0))
        request.allowRetry(retry)
        assertEquals(retry, request.baseline)
    }

    private fun request(chars: CharArray) = ProfileSyncMenuController.ConnectRequest(
        PendingProfileSyncSave(
            true, ProfileSyncMode.REVIEW, 0, source, LanCredentialAction.REPLACE, SyncSecret(chars), false, null,
        ),
        SyncConnectVersion(1, 0),
    ).apply { check(captureBaseline(SyncConnectBaseline(version, config, staged = null))) }
}
