package com.georgebuilds.tvhome.core.profilesync

/** How often and when a TV pulls. All times are milliseconds; nothing here reads a clock. */
object SyncSchedule {
    /** `0` means wake and resume only. */
    val INTERVAL_MINUTES = listOf(0, 5, 15, 30, 60)
    const val DEFAULT_INTERVAL_MINUTES = 15
    const val MINUTE_MS = 60_000L

    /** Home resume is ignored when an attempt started less than this long ago. */
    const val RESUME_DEBOUNCE_MS = 2 * MINUTE_MS

    /** Sync now bypasses the debounce but still ignores key repeat within this window. */
    const val MANUAL_FLOOR_MS = 10_000L

    /** After the screen turns on, wait for Wi-Fi to re-associate, then retry an offline pull at these delays. */
    val WAKE_DELAYS_MS = listOf(10_000L, 30_000L, 90_000L)

    fun isAllowedInterval(minutes: Int) = minutes in INTERVAL_MINUTES

    fun interval(minutes: Int) = if (isAllowedInterval(minutes)) minutes else DEFAULT_INTERVAL_MINUTES

    /** The next periodic tick after [fromMs], or null for wake-only. */
    fun nextTickMs(intervalMinutes: Int, fromMs: Long): Long? {
        val minutes = interval(intervalMinutes)
        return if (minutes == 0) null else fromMs + minutes * MINUTE_MS
    }

    /** Whether a Home resume should pull. A clock that moved backwards never blocks a pull. */
    fun shouldPullOnResume(lastAttemptStartMs: Long?, nowMs: Long, inFlight: Boolean) =
        !inFlight && elapsed(lastAttemptStartMs, nowMs, RESUME_DEBOUNCE_MS)

    /** Whether a manual Sync now should pull. */
    fun shouldPullManually(lastManualMs: Long?, nowMs: Long, inFlight: Boolean) =
        !inFlight && elapsed(lastManualMs, nowMs, MANUAL_FLOOR_MS)

    /**
     * The delay before wake attempt [index] (0 is the first pull after `SCREEN_ON`; 1 and 2 retry an offline
     * pull), or null once the ladder is spent and [SyncBackoff] takes over.
     */
    fun wakeDelayMs(index: Int): Long? = WAKE_DELAYS_MS.getOrNull(index)

    private fun elapsed(lastMs: Long?, nowMs: Long, windowMs: Long) =
        lastMs == null || nowMs < lastMs || nowMs - lastMs >= windowMs
}

/** When to try again after a pull. Callers reset the failure count after any 200 or 304. */
object SyncBackoff {
    /** Offline, Timeout and Server errors climb this ladder (minutes) and stay at the last rung. */
    val LADDER_MINUTES = listOf(1, 2, 4, 8, 16, 32, 60)
    const val JITTER = 0.2

    /** Auth, NotFound and Redirected wait this many intervals; at least [ACTION_MIN_MINUTES] when wake-only. */
    const val ACTION_INTERVAL_FACTOR = 4
    const val ACTION_MIN_MINUTES = 60

    /** The next periodic attempt after a 200 or 304, or null for wake-only. */
    fun afterSuccess(intervalMinutes: Int, nowMs: Long): Long? = SyncSchedule.nextTickMs(intervalMinutes, nowMs)

    /**
     * The next attempt after [error], or null to wait for the next wake, resume or user action.
     *
     * @param failures consecutive failures including this one (values below 1 count as 1).
     * @param random a uniform value in `[0, 1)` from an injected source; it spreads the ladder by ±[JITTER].
     */
    fun afterFailure(error: SyncError, failures: Int, intervalMinutes: Int, nowMs: Long, random: Double): Long? {
        val interval = SyncSchedule.interval(intervalMinutes)
        return when (error) {
            SyncError.Offline, SyncError.Timeout, is SyncError.Server -> nowMs + ladderMs(failures, random)
            is SyncError.RateLimited -> maxOf(error.untilMs, nowMs)
            is SyncError.Auth, SyncError.NotFound, is SyncError.Redirected -> {
                val minutes = if (interval == 0) ACTION_MIN_MINUTES else interval * ACTION_INTERVAL_FACTOR
                nowMs + minutes * SyncSchedule.MINUTE_MS
            }
            is SyncError.Invalid, SyncError.TooLarge -> SyncSchedule.nextTickMs(interval, nowMs)
            SyncError.NeedsCredential -> null
        }
    }

    /** The jittered ladder delay for the given consecutive failure count. */
    fun ladderMs(failures: Int, random: Double): Long {
        val rung = LADDER_MINUTES[(failures - 1).coerceIn(0, LADDER_MINUTES.lastIndex)]
        val factor = 1 + JITTER * (2 * random.coerceIn(0.0, 1.0) - 1)
        return (rung * SyncSchedule.MINUTE_MS * factor).toLong()
    }
}
