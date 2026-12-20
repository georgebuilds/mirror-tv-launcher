package com.georgebuilds.tvhome.core

import java.time.ZonedDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class ThemeDefaultsTest {
    @Test fun eachPresetOwnsItsStylesAndTreatmentInBothModes() {
        val expected = mapOf(
            HomeTheme.LUMEN to Triple(HomeFont.INTER, TileCornerRadius.ROUNDED, TileShadow.NONE),
            HomeTheme.HEARTH to Triple(HomeFont.LITERATA, TileCornerRadius.SOFT, TileShadow.SUBTLE),
            HomeTheme.GLADE to Triple(HomeFont.ATKINSON, TileCornerRadius.LARGE, TileShadow.NONE),
            HomeTheme.FILAMENT to Triple(HomeFont.INTER, TileCornerRadius.SHARP, TileShadow.NONE),
        )
        for (mode in HomeColorMode.entries) {
            for ((theme, style) in expected) {
                val appearance = HomeAppearance(theme, mode)
                assertEquals(style, Triple(appearance.effectiveFont, appearance.effectiveCorners, appearance.effectiveShadow))
                val backdrop = ThemeBackdrop.of(theme, mode, 0xFFAABBCC.toInt())
                when (theme) {
                    HomeTheme.LUMEN -> assertEquals(.78f, assertIs<ThemeBackdrop.Glow>(backdrop).x)
                    HomeTheme.HEARTH -> assertEquals(.16f, assertIs<ThemeBackdrop.Glow>(backdrop).x)
                    HomeTheme.GLADE -> assertEquals(.31f, assertIs<ThemeBackdrop.Band>(backdrop).peak)
                    HomeTheme.FILAMENT -> {
                        val edge = assertIs<ThemeBackdrop.Edge>(backdrop)
                        assertEquals(2, edge.heightDp)
                        assertEquals(if (mode == HomeColorMode.DARK) 0xFF00E5FF.toInt() else 0xFF007F8C.toInt(), edge.blue)
                    }
                }
            }
        }
    }

    @Test fun scheduledThemeResolvesAfterDeviceAndLocalStyles() {
        val base = HomeProfile(
            appearance = HomeAppearance(font = HomeFont.SYSTEM, tiles = TileAppearance(shadow = TileShadow.NONE)),
            schedule = listOf(ScheduleWindow("day", fromMinutes = 360, toMinutes = 1080, set =
                SchedulePatch(theme = HomeTheme.HEARTH, colorMode = HomeColorMode.LIGHT))),
        )
        val doc = FleetDocument(base = base, devices = listOf(DeviceOverlay(
            "den", DeviceMatch(tvName = "den"),
            ProfilePatch(theme = HomeTheme.GLADE, tileRadius = TileCornerRadius.ROUNDED),
        )))
        val device = FleetProfile.resolve(doc, DeviceIdentity("den", "fixture"))
        val local = FleetProfile.apply(device, ProfilePatch(tileRadius = TileCornerRadius.THEME_DEFAULT))
        val during = ZonedDateTime.parse("2026-12-19T09:00:00Z")
        val scheduled = AppearanceSchedule.evaluate(local, during).appearance(local.appearance)
        assertEquals(HomeTheme.HEARTH, scheduled.theme)
        assertEquals(HomeColorMode.LIGHT, scheduled.colorMode)
        assertEquals(HomeFont.SYSTEM, scheduled.effectiveFont)
        assertEquals(TileShadow.NONE, scheduled.effectiveShadow)
        assertEquals(TileCornerRadius.SOFT, scheduled.effectiveCorners)
        val after = AppearanceSchedule.evaluate(local, during.plusHours(10)).appearance(local.appearance)
        assertEquals(TileCornerRadius.LARGE, after.effectiveCorners)
        assertEquals(TileCornerRadius.ROUNDED, device.appearance.effectiveCorners)
        assertEquals(TileCornerRadius.THEME_DEFAULT, local.appearance.tiles.radius)
        assertEquals(ProfilePatch(tileRadius = TileCornerRadius.THEME_DEFAULT), FleetProfile.prune(
            ProfilePatch(tileRadius = TileCornerRadius.THEME_DEFAULT), device,
        ))
    }
}
