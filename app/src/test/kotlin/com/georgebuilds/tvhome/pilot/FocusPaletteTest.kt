package com.georgebuilds.tvhome.pilot

import com.georgebuilds.tvhome.core.HomeColorMode
import com.georgebuilds.tvhome.core.HomeTheme
import com.georgebuilds.tvhome.core.ThemeBackdrop
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import org.junit.Assert.assertTrue
import org.junit.Test

class FocusPaletteTest {
    @Test fun fillAndRingContrastOnTileAndTintedCanvas() {
        for (theme in HomeTheme.entries) {
            for (mode in HomeColorMode.entries) {
                val palette = HomePalette.of(theme, mode)
                val backdrop = ThemeBackdrop.of(theme, mode, palette.ring)
                val tint = when (backdrop) {
                    is ThemeBackdrop.Glow -> backdrop.tint
                    is ThemeBackdrop.Band -> backdrop.tint
                    is ThemeBackdrop.Edge -> 0
                }
                val canvas = composite(tint, palette.background)
                val variant = "${theme.label} ${mode.label}"
                assertTrue("$variant focus label", contrast(palette.accentText, palette.focusFill) >= 4.5)
                for (surface in listOf(palette.background, palette.surface, canvas)) {
                    assertTrue("$variant ring against ${surface.toUInt().toString(16)}", contrast(palette.ring, surface) >= 3.0)
                }
            }
        }
    }

    private fun composite(tint: Int, base: Int): Int {
        val alpha = (tint ushr 24) / 255.0
        return CHANNELS.fold(0) { color, shift ->
            val value = channel(tint, shift) * alpha + channel(base, shift) * (1 - alpha)
            color or (value.toInt() shl shift)
        }
    }

    private fun channel(color: Int, shift: Int): Int = (color ushr shift) and 255

    private fun contrast(a: Int, b: Int): Double {
        val first = luminance(a)
        val second = luminance(b)
        return (max(first, second) + .05) / (min(first, second) + .05)
    }

    private fun luminance(color: Int): Double =
        CHANNELS.zip(listOf(.2126, .7152, .0722)).sumOf { (shift, weight) ->
            val c = channel(color, shift) / 255.0
            weight * (if (c <= .04045) c / 12.92 else ((c + .055) / 1.055).pow(2.4))
        }

    private companion object {
        val CHANNELS = listOf(16, 8, 0)
    }
}
