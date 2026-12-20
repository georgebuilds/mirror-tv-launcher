package com.georgebuilds.tvhome.core

import java.time.LocalTime
import java.time.ZonedDateTime
import java.util.Locale

enum class ScheduleDay(val value: String, val isoDayOfWeek: Int) {
    MON("mon", 1),
    TUE("tue", 2),
    WED("wed", 3),
    THU("thu", 4),
    FRI("fri", 5),
    SAT("sat", 6),
    SUN("sun", 7),
    ;

    companion object {
        val ALL: Set<ScheduleDay> = entries.toSet()

        fun of(value: String): ScheduleDay? = entries.firstOrNull { it.value == value }

        fun fromIsoDayOfWeek(iso: Int): ScheduleDay = entries[iso - 1]
    }
}

data class ScreenRestPatch(
    val idleMinutes: Int? = null,
    val showClock: Boolean? = null,
    val showPanels: Boolean? = null,
) {
    init {
        require(idleMinutes == null || AmbientConfig.isAllowedIdleMinutes(idleMinutes)) {
            "Unsupported screenRest idleMinutes: $idleMinutes"
        }
    }

    val isEmpty: Boolean get() = idleMinutes == null && showClock == null && showPanels == null

    fun applyTo(base: AmbientConfig): AmbientConfig = AmbientConfig(
        idleMinutes = idleMinutes ?: base.idleMinutes,
        showClock = showClock ?: base.showClock,
        showPanels = showPanels ?: base.showPanels,
    )

    fun mergeWith(delta: ScreenRestPatch): ScreenRestPatch = ScreenRestPatch(
        idleMinutes = delta.idleMinutes ?: idleMinutes,
        showClock = delta.showClock ?: showClock,
        showPanels = delta.showPanels ?: showPanels,
    )

    fun pruneAgainst(remote: AmbientConfig): ScreenRestPatch? {
        val pruned = ScreenRestPatch(
            idleMinutes = idleMinutes?.takeIf { it != remote.idleMinutes },
            showClock = showClock?.takeIf { it != remote.showClock },
            showPanels = showPanels?.takeIf { it != remote.showPanels },
        )
        return pruned.takeUnless { it.isEmpty }
    }

    companion object {
        fun fromConfig(config: AmbientConfig): ScreenRestPatch = ScreenRestPatch(
            idleMinutes = config.idleMinutes,
            showClock = config.showClock,
            showPanels = config.showPanels,
        )
    }
}

data class SchedulePatch(
    val theme: HomeTheme? = null,
    val colorMode: HomeColorMode? = null,
    val screenRest: ScreenRestPatch? = null,
) {
    val isEmpty: Boolean
        get() = theme == null && colorMode == null && (screenRest == null || screenRest.isEmpty)
}

data class ScheduleWindow(
    val id: String,
    val days: Set<ScheduleDay> = ScheduleDay.ALL,
    val fromMinutes: Int,
    val toMinutes: Int,
    val set: SchedulePatch,
) {
    init {
        require(FleetProfile.isValidDeviceId(id)) { "Invalid schedule window ID." }
        require(days.isNotEmpty()) { "Schedule window requires at least one day." }
        require(fromMinutes in 0 until AppearanceSchedule.MINUTES_PER_DAY) { "Invalid schedule from time." }
        require(toMinutes in 0 until AppearanceSchedule.MINUTES_PER_DAY) { "Invalid schedule to time." }
        require(fromMinutes != toMinutes) { "Schedule window from and to times must differ." }
        require(!set.isEmpty) { "Schedule window requires at least one setting." }
    }

    val fromText: String get() = AppearanceSchedule.formatTime(fromMinutes)

    val toText: String get() = AppearanceSchedule.formatTime(toMinutes)

    val durationMinutes: Int
        get() = if (toMinutes > fromMinutes) {
            toMinutes - fromMinutes
        } else {
            (AppearanceSchedule.MINUTES_PER_DAY - fromMinutes) + toMinutes
        }

    fun containsSlot(weeklySlot: Int): Boolean {
        for (day in days) {
            val start = (day.isoDayOfWeek - 1) * AppearanceSchedule.MINUTES_PER_DAY + fromMinutes
            val delta = Math.floorMod(weeklySlot - start, AppearanceSchedule.MINUTES_PER_WEEK)
            if (delta < durationMinutes) return true
        }
        return false
    }
}

data class ScheduleEvaluation(
    val activeWindow: ScheduleWindow?,
    val effectiveTheme: HomeTheme,
    val effectiveColorMode: HomeColorMode,
    val effectiveScreenRest: AmbientConfig,
    val clockUnset: Boolean,
    val nextTransitionAtMillis: Long?,
) {
    fun appearance(base: HomeAppearance): HomeAppearance =
        base.copy(theme = effectiveTheme, colorMode = effectiveColorMode)

    val overridesTheme: Boolean get() = activeWindow?.set?.theme != null
    val overridesColorMode: Boolean get() = activeWindow?.set?.colorMode != null
    val overridesScreenRest: Boolean get() = activeWindow?.set?.screenRest != null
    val activeUntilText: String? get() = activeWindow?.toText
}

object AppearanceSchedule {
    const val MAX_WINDOWS = 6
    const val MIN_VALID_YEAR = 2026
    const val MINUTES_PER_DAY = 1440
    const val MINUTES_PER_WEEK = 7 * MINUTES_PER_DAY

    private val TIME_REGEX = Regex("^([01][0-9]|2[0-3]):([0-5][0-9])$")

    fun parseTime(raw: String): Int? {
        val match = TIME_REGEX.matchEntire(raw) ?: return null
        val hour = match.groupValues[1].toInt()
        val minute = match.groupValues[2].toInt()
        return hour * 60 + minute
    }

    fun formatTime(minutes: Int): String {
        val hour = minutes / 60
        val minute = minutes % 60
        return String.format(Locale.US, "%02d:%02d", hour, minute)
    }

    /**
     * Checks whether any two windows overlap on the 7-day weekly minute ring (`0..10079`),
     * handling midnight wraparound and Sunday-to-Monday wraparound.
     */
    fun hasOverlap(windows: List<ScheduleWindow>): Boolean {
        if (windows.isEmpty()) return false
        val occupied = BooleanArray(MINUTES_PER_WEEK)
        for (window in windows) {
            val duration = window.durationMinutes
            for (day in window.days) {
                val start = (day.isoDayOfWeek - 1) * MINUTES_PER_DAY + window.fromMinutes
                for (offset in 0 until duration) {
                    val slot = (start + offset) % MINUTES_PER_WEEK
                    if (occupied[slot]) return true
                    occupied[slot] = true
                }
            }
        }
        return false
    }

    fun activeWindowAt(windows: List<ScheduleWindow>, day: ScheduleDay, minuteOfDay: Int): ScheduleWindow? {
        val slot = (day.isoDayOfWeek - 1) * MINUTES_PER_DAY + minuteOfDay
        return windows.firstOrNull { it.containsSlot(slot) }
    }

    fun evaluate(profile: HomeProfile, now: ZonedDateTime): ScheduleEvaluation {
        if (profile.schedule.isEmpty()) {
            return ScheduleEvaluation(
                activeWindow = null,
                effectiveTheme = profile.appearance.theme,
                effectiveColorMode = profile.appearance.colorMode,
                effectiveScreenRest = profile.screenRest,
                clockUnset = false,
                nextTransitionAtMillis = null,
            )
        }
        if (now.year < MIN_VALID_YEAR) {
            return ScheduleEvaluation(
                activeWindow = null,
                effectiveTheme = profile.appearance.theme,
                effectiveColorMode = profile.appearance.colorMode,
                effectiveScreenRest = profile.screenRest,
                clockUnset = true,
                nextTransitionAtMillis = null,
            )
        }
        val day = ScheduleDay.fromIsoDayOfWeek(now.dayOfWeek.value)
        val minute = now.hour * 60 + now.minute
        val active = activeWindowAt(profile.schedule, day, minute)
        val effectiveTheme = active?.set?.theme ?: profile.appearance.theme
        val effectiveColorMode = active?.set?.colorMode ?: profile.appearance.colorMode
        val effectiveScreenRest = active?.set?.screenRest?.applyTo(profile.screenRest) ?: profile.screenRest
        val nextAt = nextTransitionMillis(profile.schedule, now)
        return ScheduleEvaluation(
            activeWindow = active,
            effectiveTheme = effectiveTheme,
            effectiveColorMode = effectiveColorMode,
            effectiveScreenRest = effectiveScreenRest,
            clockUnset = false,
            nextTransitionAtMillis = nextAt,
        )
    }

    fun delayUntilNextTransitionMs(evaluation: ScheduleEvaluation, nowMillis: Long): Long? {
        val next = evaluation.nextTransitionAtMillis ?: return null
        return (next - nowMillis).coerceAtLeast(1_000L)
    }

    private fun nextTransitionMillis(windows: List<ScheduleWindow>, now: ZonedDateTime): Long? {
        val nowMillis = now.toInstant().toEpochMilli()
        val zone = now.zone
        val today = now.toLocalDate()
        var earliest: Long? = null

        fun consider(candidate: ZonedDateTime) {
            val ms = candidate.toInstant().toEpochMilli()
            if (ms > nowMillis && (earliest == null || ms < earliest!!)) {
                earliest = ms
            }
        }

        for (dayOffset in 0L..7L) {
            val date = today.plusDays(dayOffset)
            val dateDay = ScheduleDay.fromIsoDayOfWeek(date.dayOfWeek.value)
            val prevDateDay = ScheduleDay.fromIsoDayOfWeek(date.minusDays(1).dayOfWeek.value)
            for (window in windows) {
                val boundaryMinutes = mutableListOf<Int>()
                if (dateDay in window.days) {
                    boundaryMinutes += window.fromMinutes
                    if (window.toMinutes > window.fromMinutes) {
                        boundaryMinutes += window.toMinutes
                    }
                }
                if (window.toMinutes < window.fromMinutes && prevDateDay in window.days) {
                    boundaryMinutes += window.toMinutes
                }
                for (mins in boundaryMinutes) {
                    val localTime = LocalTime.of(mins / 60, mins % 60)
                    val zdt = ZonedDateTime.of(date, localTime, zone)
                    consider(zdt)
                    val later = zdt.withLaterOffsetAtOverlap()
                    if (later != zdt) consider(later)
                }
            }
        }
        return earliest
    }
}
