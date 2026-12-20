package com.georgebuilds.tvhome.core

/** Positions are fractions of the canvas. Radial size is relative to its width. */
sealed interface ThemeBackdrop {
    data class Glow(val x: Float, val y: Float, val radius: Float, val tint: Int) : ThemeBackdrop

    data class Band(val start: Float, val peak: Float, val end: Float, val tint: Int) : ThemeBackdrop

    data class Edge(val pink: Int, val blue: Int, val heightDp: Int = 2) : ThemeBackdrop

    companion object {
        fun of(theme: HomeTheme, mode: HomeColorMode, ring: Int): ThemeBackdrop {
            val dark = mode == HomeColorMode.DARK
            fun tint(lightAlpha: Int, darkAlpha: Int): Int =
                (ring and 0xFFFFFF) or ((if (dark) darkAlpha else lightAlpha) shl 24)
            return when (theme) {
                HomeTheme.LUMEN -> Glow(.78f, .01f, .58f, tint(20, 38))
                HomeTheme.HEARTH -> Glow(.16f, .06f, .56f, tint(26, 41))
                HomeTheme.GLADE -> Band(.01f, .31f, .66f, tint(18, 26))
                HomeTheme.FILAMENT -> Edge(ring, if (dark) 0xFF00E5FF.toInt() else 0xFF007F8C.toInt())
            }
        }
    }
}
