package com.georgebuilds.tvhome.core

import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AppearanceScheduleTest {
    @Test fun parsesFormatsAndValidatesScheduleConstructors() {
        assertEquals(0, AppearanceSchedule.parseTime("00:00"))
        assertEquals(420, AppearanceSchedule.parseTime("07:00"))
        assertEquals(1439, AppearanceSchedule.parseTime("23:59"))
        assertNull(AppearanceSchedule.parseTime("24:00"))
        assertNull(AppearanceSchedule.parseTime("7:00"))
        assertNull(AppearanceSchedule.parseTime("12:60"))
        assertNull(AppearanceSchedule.parseTime("noon"))
        assertEquals("07:05", AppearanceSchedule.formatTime(425))

        for (day in ScheduleDay.entries) {
            assertEquals(day, ScheduleDay.of(day.value))
            assertEquals(day, ScheduleDay.fromIsoDayOfWeek(day.isoDayOfWeek))
        }
        assertNull(ScheduleDay.of("funday"))

        assertFailsWith<IllegalArgumentException> { ScreenRestPatch(idleMinutes = 7) }
        val sr = ScreenRestPatch(idleMinutes = 5, showClock = false, showPanels = false)
        assertFalse(sr.isEmpty)
        assertFalse(ScreenRestPatch(showClock = false).isEmpty)
        assertFalse(ScreenRestPatch(showPanels = false).isEmpty)
        assertTrue(ScreenRestPatch().isEmpty)
        assertEquals(AmbientConfig(5, false, false), sr.applyTo(AmbientConfig.DEFAULT))
        assertEquals(AmbientConfig(10, true, false), ScreenRestPatch(showPanels = false).applyTo(AmbientConfig(10, true, true)))
        assertEquals(
            ScreenRestPatch(idleMinutes = 5, showClock = true, showPanels = false),
            ScreenRestPatch(idleMinutes = 5, showClock = false).mergeWith(ScreenRestPatch(showClock = true, showPanels = false)),
        )
        assertEquals(
            ScreenRestPatch(idleMinutes = 15, showClock = false, showPanels = true),
            ScreenRestPatch(idleMinutes = 5, showClock = false, showPanels = true).mergeWith(ScreenRestPatch(idleMinutes = 15)),
        )
        assertNull(ScreenRestPatch.fromConfig(AmbientConfig.DEFAULT).pruneAgainst(AmbientConfig.DEFAULT))
        assertNull(ScreenRestPatch().pruneAgainst(AmbientConfig.DEFAULT))
        assertEquals(
            ScreenRestPatch(idleMinutes = 10, showClock = false, showPanels = false),
            ScreenRestPatch(idleMinutes = 10, showClock = false, showPanels = false).pruneAgainst(AmbientConfig.DEFAULT),
        )
        assertEquals(
            ScheduleDay.ALL,
            ScheduleWindow(id = "def", fromMinutes = 60, toMinutes = 120, set = SchedulePatch(theme = HomeTheme.GLADE)).days,
        )

        assertTrue(SchedulePatch().isEmpty)
        assertTrue(SchedulePatch(screenRest = ScreenRestPatch()).isEmpty)
        assertFalse(SchedulePatch(theme = HomeTheme.GLADE).isEmpty)
        assertFalse(SchedulePatch(colorMode = HomeColorMode.LIGHT).isEmpty)
        assertFalse(SchedulePatch(screenRest = ScreenRestPatch(idleMinutes = 5)).isEmpty)

        assertFailsWith<IllegalArgumentException> { ScheduleWindow("Bad", ScheduleDay.ALL, 420, 1080, SchedulePatch(colorMode = HomeColorMode.LIGHT)) }
        assertFailsWith<IllegalArgumentException> { ScheduleWindow("day", emptySet(), 420, 1080, SchedulePatch(colorMode = HomeColorMode.LIGHT)) }
        assertFailsWith<IllegalArgumentException> { ScheduleWindow("day", ScheduleDay.ALL, -1, 1080, SchedulePatch(colorMode = HomeColorMode.LIGHT)) }
        assertFailsWith<IllegalArgumentException> { ScheduleWindow("day", ScheduleDay.ALL, 1440, 1080, SchedulePatch(colorMode = HomeColorMode.LIGHT)) }
        assertFailsWith<IllegalArgumentException> { ScheduleWindow("day", ScheduleDay.ALL, 420, -1, SchedulePatch(colorMode = HomeColorMode.LIGHT)) }
        assertFailsWith<IllegalArgumentException> { ScheduleWindow("day", ScheduleDay.ALL, 420, 1440, SchedulePatch(colorMode = HomeColorMode.LIGHT)) }
        assertFailsWith<IllegalArgumentException> { ScheduleWindow("day", ScheduleDay.ALL, 420, 420, SchedulePatch(colorMode = HomeColorMode.LIGHT)) }
        assertFailsWith<IllegalArgumentException> { ScheduleWindow("day", ScheduleDay.ALL, 420, 1080, SchedulePatch()) }
    }

    @Test fun weeklyRingDetectsOverlapsIncludingMidnightAndSundayMondayWraparound() {
        assertFalse(AppearanceSchedule.hasOverlap(emptyList()))

        val daytime = ScheduleWindow("daytime", ScheduleDay.ALL, 420, 1110, SchedulePatch(colorMode = HomeColorMode.LIGHT))
        val evening = ScheduleWindow("evening", ScheduleDay.ALL, 1110, 1380, SchedulePatch(theme = HomeTheme.HEARTH))
        val overnight = ScheduleWindow("overnight", ScheduleDay.ALL, 1380, 360, SchedulePatch(screenRest = ScreenRestPatch(idleMinutes = 5)))
        assertFalse(AppearanceSchedule.hasOverlap(listOf(daytime, evening, overnight)))
        assertEquals("07:00", daytime.fromText)
        assertEquals("18:30", daytime.toText)

        // Overlapping during the day.
        val overlapDay = ScheduleWindow("noon", setOf(ScheduleDay.WED), 720, 780, SchedulePatch(theme = HomeTheme.GLADE))
        assertTrue(AppearanceSchedule.hasOverlap(listOf(daytime, overlapDay)))

        // Sunday night wrapping into Monday morning overlaps Monday 01:00..05:00.
        val sunNight = ScheduleWindow("sun-night", setOf(ScheduleDay.SUN), 23 * 60, 4 * 60, SchedulePatch(theme = HomeTheme.FILAMENT))
        val monEarly = ScheduleWindow("mon-early", setOf(ScheduleDay.MON), 3 * 60, 6 * 60, SchedulePatch(theme = HomeTheme.GLADE))
        val monLater = ScheduleWindow("mon-later", setOf(ScheduleDay.MON), 4 * 60, 6 * 60, SchedulePatch(theme = HomeTheme.GLADE))
        assertTrue(AppearanceSchedule.hasOverlap(listOf(sunNight, monEarly)))
        assertFalse(AppearanceSchedule.hasOverlap(listOf(sunNight, monLater)))
    }

    @Test fun evaluatesBaseUnsetClockWraparoundAndDstTransitions() {
        val zone = ZoneId.of("America/Chicago")
        val daytime = ScheduleWindow("daytime", ScheduleDay.ALL, 7 * 60, 18 * 60 + 30, SchedulePatch(colorMode = HomeColorMode.LIGHT))
        val overnight = ScheduleWindow(
            "overnight",
            ScheduleDay.ALL,
            23 * 60,
            6 * 60,
            SchedulePatch(theme = HomeTheme.HEARTH, screenRest = ScreenRestPatch(idleMinutes = 5, showClock = false, showPanels = false)),
        )
        val profile = HomeProfile(
            appearance = HomeAppearance(theme = HomeTheme.LUMEN, colorMode = HomeColorMode.DARK),
            screenRest = AmbientConfig(idleMinutes = 15, showClock = true, showPanels = true),
            schedule = listOf(daytime, overnight),
        )

        // Empty schedule returns base values and null nextTransition.
        val noSched = AppearanceSchedule.evaluate(HomeProfile(), ZonedDateTime.of(2026, 12, 19, 12, 0, 0, 0, zone))
        assertNull(noSched.activeWindow)
        assertFalse(noSched.clockUnset)
        assertNull(noSched.nextTransitionAtMillis)
        assertNull(AppearanceSchedule.delayUntilNextTransitionMs(noSched, 0L))

        // Unset clock (< 2026) pauses schedule cleanly.
        val unset = AppearanceSchedule.evaluate(profile, ZonedDateTime.of(2020, 1, 1, 12, 0, 0, 0, zone))
        assertTrue(unset.clockUnset)
        assertNull(unset.activeWindow)
        assertEquals(HomeColorMode.DARK, unset.effectiveColorMode)

        // Daytime active at 10:00 -> overrides colorMode only; next transition at 18:30.
        val dayNow = ZonedDateTime.of(2026, 12, 19, 10, 0, 0, 0, zone)
        val dayEval = AppearanceSchedule.evaluate(profile, dayNow)
        assertEquals(daytime, dayEval.activeWindow)
        assertFalse(dayEval.overridesTheme)
        assertTrue(dayEval.overridesColorMode)
        assertFalse(dayEval.overridesScreenRest)
        assertEquals("18:30", dayEval.activeUntilText)
        assertEquals(HomeTheme.LUMEN, dayEval.effectiveTheme)
        assertEquals(HomeColorMode.LIGHT, dayEval.effectiveColorMode)
        assertEquals(
            ZonedDateTime.of(2026, 12, 19, 18, 30, 0, 0, zone).toInstant().toEpochMilli(),
            dayEval.nextTransitionAtMillis,
        )
        assertEquals(8 * 3600_000L + 30 * 60_000L, AppearanceSchedule.delayUntilNextTransitionMs(dayEval, dayNow.toInstant().toEpochMilli()))

        // Overnight active after midnight (02:00) -> overrides theme and screenRest; next transition at 06:00.
        val nightNow = ZonedDateTime.of(2026, 12, 20, 2, 0, 0, 0, zone)
        val nightEval = AppearanceSchedule.evaluate(profile, nightNow)
        assertEquals(overnight, nightEval.activeWindow)
        assertTrue(nightEval.overridesTheme)
        assertFalse(nightEval.overridesColorMode)
        assertTrue(nightEval.overridesScreenRest)
        assertEquals("06:00", nightEval.activeUntilText)
        assertEquals(HomeTheme.HEARTH, nightEval.effectiveTheme)
        assertEquals(AmbientConfig(5, false, false), nightEval.effectiveScreenRest)

        // Gap between windows (20:00) -> base values apply; next transition at 23:00.
        val gapNow = ZonedDateTime.of(2026, 12, 19, 20, 0, 0, 0, zone)
        val gapEval = AppearanceSchedule.evaluate(profile, gapNow)
        assertNull(gapEval.activeWindow)
        assertFalse(gapEval.overridesTheme)
        assertFalse(gapEval.overridesColorMode)
        assertFalse(gapEval.overridesScreenRest)
        assertNull(gapEval.activeUntilText)

        // Wraparound window restricted to Sunday tests prevDateDay both in and out of window.days.
        val sunWrap = ScheduleWindow("sun-wrap", setOf(ScheduleDay.SUN), 23 * 60, 2 * 60, SchedulePatch(theme = HomeTheme.FILAMENT))
        val wedEval = AppearanceSchedule.evaluate(HomeProfile(schedule = listOf(sunWrap)), ZonedDateTime.of(2026, 12, 16, 12, 0, 0, 0, zone))
        assertNotNull(wedEval.nextTransitionAtMillis)
        assertEquals(HomeTheme.LUMEN, gapEval.effectiveTheme)
        assertEquals(HomeColorMode.DARK, gapEval.effectiveColorMode)
        assertEquals(
            ZonedDateTime.of(2026, 12, 19, 23, 0, 0, 0, zone).toInstant().toEpochMilli(),
            gapEval.nextTransitionAtMillis,
        )

        // DST fall-back overlap (America/Chicago 2026-11-01 01:00..02:00 occurs twice) and spring-forward (2026-03-08 02:30).
        val dstWindow = ScheduleWindow("dst", setOf(ScheduleDay.SUN), 1 * 60 + 30, 3 * 60, SchedulePatch(theme = HomeTheme.GLADE))
        val dstProfile = HomeProfile(schedule = listOf(dstWindow))
        val fallBackFirst = ZonedDateTime.of(2026, 11, 1, 1, 35, 0, 0, zone) // CDT (-05:00)
        val fallBackEval = AppearanceSchedule.evaluate(dstProfile, fallBackFirst)
        assertNotNull(fallBackEval.nextTransitionAtMillis)
        assertTrue(fallBackEval.nextTransitionAtMillis > fallBackFirst.toInstant().toEpochMilli())

        val springBefore = ZonedDateTime.of(2026, 3, 8, 1, 0, 0, 0, zone)
        val springWindow = ScheduleWindow("spring", setOf(ScheduleDay.SUN), 2 * 60 + 30, 4 * 60, SchedulePatch(theme = HomeTheme.GLADE))
        val springEval = AppearanceSchedule.evaluate(HomeProfile(schedule = listOf(springWindow)), springBefore)
        assertNotNull(springEval.nextTransitionAtMillis)
        assertTrue(springEval.nextTransitionAtMillis > springBefore.toInstant().toEpochMilli())

        // Delay clamps minimum to 1000ms.
        assertEquals(1_000L, AppearanceSchedule.delayUntilNextTransitionMs(gapEval, gapEval.nextTransitionAtMillis!! + 500L))
    }
}
