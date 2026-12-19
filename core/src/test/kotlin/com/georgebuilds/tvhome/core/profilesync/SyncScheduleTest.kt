package com.georgebuilds.tvhome.core.profilesync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SyncScheduleTest {
    private val now = 10_000_000L
    private val minute = SyncSchedule.MINUTE_MS

    @Test
    fun intervalsAreClosedWithAFifteenMinuteDefault() {
        assertEquals(listOf(0, 5, 15, 30, 60), SyncSchedule.INTERVAL_MINUTES)
        for (m in SyncSchedule.INTERVAL_MINUTES) {
            assertTrue(SyncSchedule.isAllowedInterval(m))
            assertEquals(m, SyncSchedule.interval(m))
        }
        for (m in listOf(-1, 1, 10, 61)) {
            assertFalse(SyncSchedule.isAllowedInterval(m))
            assertEquals(15, SyncSchedule.interval(m))
        }
        assertEquals(now + 15 * minute, SyncSchedule.nextTickMs(15, now))
        assertEquals(now + 15 * minute, SyncSchedule.nextTickMs(7, now))
        assertNull(SyncSchedule.nextTickMs(0, now))
    }

    @Test
    fun resumeIsDebouncedForTwoMinutes() {
        assertTrue(SyncSchedule.shouldPullOnResume(null, now, inFlight = false))
        assertFalse(SyncSchedule.shouldPullOnResume(null, now, inFlight = true))
        assertFalse(SyncSchedule.shouldPullOnResume(now - 2 * minute + 1, now, false))
        assertTrue(SyncSchedule.shouldPullOnResume(now - 2 * minute, now, false))
        assertTrue(SyncSchedule.shouldPullOnResume(now + 1, now, false))
    }

    @Test
    fun manualSyncHasATenSecondFloor() {
        assertTrue(SyncSchedule.shouldPullManually(null, now, inFlight = false))
        assertFalse(SyncSchedule.shouldPullManually(now - 9_999, now, false))
        assertTrue(SyncSchedule.shouldPullManually(now - 10_000, now, false))
        assertFalse(SyncSchedule.shouldPullManually(now - 60_000, now, inFlight = true))
    }

    @Test
    fun wakeLadderWaitsForWifiThenRetriesTwice() {
        assertEquals(10_000L, SyncSchedule.wakeDelayMs(0))
        assertEquals(30_000L, SyncSchedule.wakeDelayMs(1))
        assertEquals(90_000L, SyncSchedule.wakeDelayMs(2))
        assertNull(SyncSchedule.wakeDelayMs(3))
        assertNull(SyncSchedule.wakeDelayMs(-1))
    }

    @Test
    fun ladderClimbsToAnHourWithTwentyPercentJitter() {
        val expected = listOf(1, 2, 4, 8, 16, 32, 60, 60, 60)
        for ((i, minutes) in expected.withIndex()) {
            assertEquals(minutes * minute, SyncBackoff.ladderMs(i + 1, 0.5))
        }
        assertEquals(minute, SyncBackoff.ladderMs(0, 0.5))
        assertEquals((0.8 * minute).toLong(), SyncBackoff.ladderMs(1, 0.0))
        assertEquals((0.8 * minute).toLong(), SyncBackoff.ladderMs(1, -3.0))
        assertEquals((1.2 * minute).toLong(), SyncBackoff.ladderMs(1, 1.0))
        assertEquals((1.2 * minute).toLong(), SyncBackoff.ladderMs(1, 7.0))
        assertEquals((60 * 1.1 * minute).toLong(), SyncBackoff.ladderMs(20, 0.75))
    }

    @Test
    fun failuresPickTheirOwnWait() {
        fun after(error: SyncError, interval: Int = 15, failures: Int = 1) =
            SyncBackoff.afterFailure(error, failures, interval, now, 0.5)
        assertEquals(now + minute, after(SyncError.Offline))
        assertEquals(now + 2 * minute, after(SyncError.Timeout, failures = 2))
        assertEquals(now + 60 * minute, after(SyncError.Server(503), failures = 9))
        assertEquals(now + 5 * minute, after(SyncError.RateLimited(now + 5 * minute)))
        assertEquals(now, after(SyncError.RateLimited(now - 1)))
        assertEquals(now + 60 * minute, after(SyncError.Auth(401)))
        assertEquals(now + 20 * minute, after(SyncError.NotFound, interval = 5))
        assertEquals(now + 60 * minute, after(SyncError.Redirected(301), interval = 0))
        assertEquals(now + 240 * minute, after(SyncError.Auth(403), interval = 60))
        assertEquals(now + 30 * minute, after(SyncError.Invalid("Unknown theme."), interval = 30))
        assertNull(after(SyncError.Invalid("Unknown theme."), interval = 0))
        assertEquals(now + 15 * minute, after(SyncError.TooLarge))
        assertNull(after(SyncError.NeedsCredential))
        assertEquals(now + 15 * minute, SyncBackoff.afterSuccess(15, now))
        assertEquals(now + 15 * minute, SyncBackoff.afterSuccess(3, now))
        assertNull(SyncBackoff.afterSuccess(0, now))
    }
}
