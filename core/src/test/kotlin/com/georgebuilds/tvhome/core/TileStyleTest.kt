package com.georgebuilds.tvhome.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TileStyleTest {
    @Test fun cornerRadiusTokensLookupStepAndSpecs() {
        assertEquals(TileCornerRadius.SHARP, TileCornerRadius.of("sharp"))
        assertEquals(TileCornerRadius.SUBTLE, TileCornerRadius.of("subtle"))
        assertEquals(TileCornerRadius.ROUNDED, TileCornerRadius.of("rounded"))
        assertEquals(TileCornerRadius.SOFT, TileCornerRadius.of("soft"))
        assertEquals(TileCornerRadius.LARGE, TileCornerRadius.of("large"))
        assertNull(TileCornerRadius.of("huge"))

        assertEquals(TileCornerRadius.SOFT, TileCornerRadius.ROUNDED.step(1))
        assertEquals(TileCornerRadius.THEME_DEFAULT, TileCornerRadius.LARGE.step(1))
        assertEquals(TileCornerRadius.LARGE, TileCornerRadius.THEME_DEFAULT.step(-1))

        assertEquals(listOf(0, 0, 0, 0, 0), with(TileCornerRadius.SHARP) { listOf(outerDp, innerDp, iconPlateDp, pillDp, surfaceDp) })
        assertEquals(listOf(8, 5, 14, 4, 8), with(TileCornerRadius.ROUNDED) { listOf(outerDp, innerDp, iconPlateDp, pillDp, surfaceDp) })
        assertEquals(listOf(20, 15, 22, 8, 12), with(TileCornerRadius.LARGE) { listOf(outerDp, innerDp, iconPlateDp, pillDp, surfaceDp) })
        assertEquals("Rounded", TileCornerRadius.ROUNDED.label)
    }

    @Test fun shadowTokensLookupStepAndSpecs() {
        assertEquals(TileShadow.NONE, TileShadow.of("none"))
        assertEquals(TileShadow.SUBTLE, TileShadow.of("subtle"))
        assertEquals(TileShadow.MEDIUM, TileShadow.of("medium"))
        assertEquals(TileShadow.DEEP, TileShadow.of("deep"))
        assertNull(TileShadow.of("extreme"))

        assertEquals(TileShadow.SUBTLE, TileShadow.NONE.step(1))
        assertEquals(TileShadow.THEME_DEFAULT, TileShadow.DEEP.step(1))
        assertEquals(TileShadow.DEEP, TileShadow.THEME_DEFAULT.step(-1))

        assertEquals(0 to 0, TileShadow.NONE.restDp to TileShadow.NONE.focusDp)
        assertEquals(2 to 6, TileShadow.SUBTLE.restDp to TileShadow.SUBTLE.focusDp)
        assertEquals(4 to 10, TileShadow.MEDIUM.restDp to TileShadow.MEDIUM.focusDp)
        assertEquals(8 to 16, TileShadow.DEEP.restDp to TileShadow.DEEP.focusDp)
        assertEquals("Subtle", TileShadow.SUBTLE.label)
    }

    @Test fun fontTokensAndTileAppearanceDefaults() {
        for (font in HomeFont.entries.drop(1)) {
            assertEquals(font, HomeFont.of(font.value))
            assertTrue(font.label.isNotEmpty())
        }
        assertNull(HomeFont.of("comic-sans"))
        assertEquals(HomeFont.ATKINSON, HomeFont.SYSTEM.step(1))
        assertEquals(HomeFont.THEME_DEFAULT, HomeFont.PLEX_MONO.step(1))
        assertEquals(HomeFont.PLEX_MONO, HomeFont.THEME_DEFAULT.step(-1))

        assertTrue(TileAppearance.DEFAULT.isDefault)
        assertEquals(TileCornerRadius.THEME_DEFAULT, TileAppearance.DEFAULT.radius)
        assertEquals(TileShadow.THEME_DEFAULT, TileAppearance.DEFAULT.shadow)
        assertTrue(TileAppearance.DEFAULT.showLabels)
        assertFalse(TileAppearance(shadow = TileShadow.SUBTLE).isDefault)
        assertFalse(TileAppearance(radius = TileCornerRadius.SOFT).isDefault)
        assertFalse(TileAppearance(showLabels = false).isDefault)
    }
}
