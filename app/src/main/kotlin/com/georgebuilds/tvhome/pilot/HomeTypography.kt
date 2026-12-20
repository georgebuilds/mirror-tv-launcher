package com.georgebuilds.tvhome.pilot

import android.content.Context
import android.graphics.Typeface
import android.widget.TextView
import com.georgebuilds.tvhome.core.HomeFont
import java.util.EnumMap

/**
 * Lazy-cached Typeface loader for [HomeFont].
 *
 * Uses the authentic static SIL OFL 1.1 font pairs bundled in `res/font/`. Tabular numerals
 * (`tnum`) are preserved in the bundled font files and applied on clocks and counters.
 */
internal object HomeTypography {
    private data class PairFaces(val regular: Typeface, val bold: Typeface)

    private val lock = Any()
    private val cache = EnumMap<HomeFont, PairFaces>(HomeFont::class.java)

    fun regular(context: Context, font: HomeFont): Typeface = load(context, font).regular

    fun bold(context: Context, font: HomeFont): Typeface = load(context, font).bold

    fun applyTo(
        view: TextView,
        font: HomeFont,
        bold: Boolean = false,
        tabularNumerals: Boolean = false,
    ) {
        view.typeface = if (bold) bold(view.context, font) else regular(view.context, font)
        view.fontFeatureSettings = if (tabularNumerals) "tnum" else null
    }

    private fun load(context: Context, font: HomeFont): PairFaces {
        if (font == HomeFont.SYSTEM) {
            return PairFaces(Typeface.DEFAULT, Typeface.DEFAULT_BOLD)
        }
        synchronized(lock) {
            cache[font]?.let { return it }
            val appCtx = context.applicationContext
            val pair = when (font) {
                HomeFont.SYSTEM -> PairFaces(Typeface.DEFAULT, Typeface.DEFAULT_BOLD)
                HomeFont.THEME_DEFAULT -> error("Resolve the theme font before loading a face.")
                HomeFont.ATKINSON -> loadResPair(appCtx, R.font.atkinson_regular, R.font.atkinson_bold)
                HomeFont.INTER -> loadResPair(appCtx, R.font.inter_regular, R.font.inter_bold)
                HomeFont.LITERATA -> loadResPair(appCtx, R.font.literata_regular, R.font.literata_bold)
                HomeFont.PLEX_MONO -> loadResPair(appCtx, R.font.plex_mono_regular, R.font.plex_mono_bold)
            }
            cache[font] = pair
            return pair
        }
    }

    private fun loadResPair(context: Context, regularRes: Int, boldRes: Int): PairFaces {
        val reg = runCatching { context.resources.getFont(regularRes) }.getOrNull() ?: Typeface.DEFAULT
        val bold = runCatching { context.resources.getFont(boldRes) }.getOrNull() ?: Typeface.DEFAULT_BOLD
        return PairFaces(reg, bold)
    }
}
