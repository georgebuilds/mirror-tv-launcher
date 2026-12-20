package com.georgebuilds.tvhome.pilot

import com.georgebuilds.tvhome.core.HomeAppearance
import com.georgebuilds.tvhome.core.HomeColorMode
import com.georgebuilds.tvhome.core.HomeTheme

internal data class AmbientPalette(
    val background: Int,
    val clock: Int,
    val date: Int,
    val panelText: Int,
    val meta: Int,
    val accent: Int,
    val border: Int,
    val good: Int,
    val warning: Int,
)

internal data class HomePalette(
    val background: Int,
    val surface: Int,
    val art: Int,
    val surface3: Int,
    val border: Int,
    val text: Int,
    val secondaryText: Int,
    val tertiaryText: Int,
    val ring: Int,
    val accentDeep: Int,
    val accentText: Int,
    val success: Int,
    val warning: Int,
    val danger: Int,
    val focusFill: Int = ring,
) {
    val surfaceElevated: Int get() = art
    val accent: Int get() = ring
    val attention: Int get() = warning

    companion object {
        private val LUMEN_DARK = HomePalette(
            background = 0xFF0B0F1A.toInt(),
            surface = 0xFF141A2A.toInt(),
            art = 0xFF1F2640.toInt(),
            surface3 = 0xFF2A334A.toInt(),
            border = 0xFF1F2640.toInt(),
            text = 0xFFE4E8F2.toInt(),
            secondaryText = 0xFF8A93A8.toInt(),
            tertiaryText = 0xFF5A6478.toInt(),
            ring = 0xFF9DB2DC.toInt(),
            accentDeep = 0xFFB5C5E5.toInt(),
            accentText = 0xFF0B0F1A.toInt(),
            success = 0xFF88B595.toInt(),
            warning = 0xFFDCB073.toInt(),
            danger = 0xFFD17869.toInt(),
        )

        private val LUMEN_LIGHT = HomePalette(
            background = 0xFFF2F4F8.toInt(),
            surface = 0xFFE6EBF2.toInt(),
            art = 0xFFFFFFFF.toInt(),
            surface3 = 0xFFD8DEE8.toInt(),
            border = 0xFFD8DEE8.toInt(),
            text = 0xFF0E1422.toInt(),
            secondaryText = 0xFF5A6478.toInt(),
            tertiaryText = 0xFF8A93A8.toInt(),
            ring = 0xFF5B72A8.toInt(),
            accentDeep = 0xFF2C3E66.toInt(),
            focusFill = 0xFF2C3E66.toInt(),
            accentText = 0xFFF2F4F8.toInt(),
            success = 0xFF5A8A6F.toInt(),
            warning = 0xFFB89055.toInt(),
            danger = 0xFFA85547.toInt(),
        )

        private val HEARTH_DARK = HomePalette(
            background = 0xFF131110.toInt(),
            surface = 0xFF1B1815.toInt(),
            art = 0xFF221E1A.toInt(),
            surface3 = 0xFF2A2520.toInt(),
            border = 0xFF2D2722.toInt(),
            text = 0xFFF2EBE0.toInt(),
            secondaryText = 0xFFB8AFA1.toInt(),
            tertiaryText = 0xFF6F665B.toInt(),
            ring = 0xFFE8956F.toInt(),
            accentDeep = 0xFFC77750.toInt(),
            accentText = 0xFF1F1A14.toInt(),
            success = 0xFF92C47A.toInt(),
            warning = 0xFFE5B86E.toInt(),
            danger = 0xFFD67869.toInt(),
        )

        private val HEARTH_LIGHT = HomePalette(
            background = 0xFFFAF6EF.toInt(),
            surface = 0xFFF2ECE0.toInt(),
            art = 0xFFFFFFFF.toInt(),
            surface3 = 0xFFE9E1D2.toInt(),
            border = 0xFFE0D6C5.toInt(),
            text = 0xFF1F1A14.toInt(),
            secondaryText = 0xFF5C5246.toInt(),
            tertiaryText = 0xFF9A8E7E.toInt(),
            ring = 0xFFC26241.toInt(),
            accentDeep = 0xFFA24E32.toInt(),
            focusFill = 0xFFA24E32.toInt(),
            accentText = 0xFFFAF6EF.toInt(),
            success = 0xFF6F9A56.toInt(),
            warning = 0xFFC09244.toInt(),
            danger = 0xFFB85947.toInt(),
        )

        private val GLADE_DARK = HomePalette(
            background = 0xFF0F1612.toInt(),
            surface = 0xFF18211B.toInt(),
            art = 0xFF243029.toInt(),
            surface3 = 0xFF2F3D34.toInt(),
            border = 0xFF243029.toInt(),
            text = 0xFFE0E8DC.toInt(),
            secondaryText = 0xFF92A292.toInt(),
            tertiaryText = 0xFF6A776A.toInt(),
            ring = 0xFF88AC8E.toInt(),
            accentDeep = 0xFF6F9676.toInt(),
            accentText = 0xFF0F1612.toInt(),
            success = 0xFF88AC8E.toInt(),
            warning = 0xFFC58455.toInt(),
            danger = 0xFFD17869.toInt(),
        )

        private val GLADE_LIGHT = HomePalette(
            background = 0xFFF4F2EC.toInt(),
            surface = 0xFFEAE8DD.toInt(),
            art = 0xFFFBFAF6.toInt(),
            surface3 = 0xFFDDDCC9.toInt(),
            border = 0xFFD5DCC8.toInt(),
            text = 0xFF1A2418.toInt(),
            secondaryText = 0xFF5A6A56.toInt(),
            tertiaryText = 0xFF88947D.toInt(),
            ring = 0xFF4A6B4F.toInt(),
            accentDeep = 0xFF355238.toInt(),
            accentText = 0xFFF4F2EC.toInt(),
            success = 0xFF4A6B4F.toInt(),
            warning = 0xFFA06840.toInt(),
            danger = 0xFFA85547.toInt(),
        )

        private val FILAMENT_DARK = HomePalette(
            background = 0xFF07070A.toInt(),
            surface = 0xFF0E0E14.toInt(),
            art = 0xFF1E1E2A.toInt(),
            surface3 = 0xFF2A2A38.toInt(),
            border = 0xFF1E1E2A.toInt(),
            text = 0xFFF4F4F6.toInt(),
            secondaryText = 0xFF8A8A98.toInt(),
            tertiaryText = 0xFF5A5A68.toInt(),
            ring = 0xFFFF3D8B.toInt(),
            accentDeep = 0xFFE02575.toInt(),
            accentText = 0xFF07070A.toInt(),
            success = 0xFF00E5A5.toInt(),
            warning = 0xFFFFB800.toInt(),
            danger = 0xFFFF4565.toInt(),
        )

        private val FILAMENT_LIGHT = HomePalette(
            background = 0xFFF4F4F6.toInt(),
            surface = 0xFFE8E8EC.toInt(),
            art = 0xFFFFFFFF.toInt(),
            surface3 = 0xFFD8D8E0.toInt(),
            border = 0xFFD8D8E0.toInt(),
            text = 0xFF0A0A0F.toInt(),
            secondaryText = 0xFF5C5C68.toInt(),
            tertiaryText = 0xFF9090A0.toInt(),
            ring = 0xFFC8175E.toInt(),
            accentDeep = 0xFF9A124A.toInt(),
            accentText = 0xFFF4F4F6.toInt(),
            success = 0xFF007F8C.toInt(),
            warning = 0xFFC8851A.toInt(),
            danger = 0xFFD43545.toInt(),
        )

        private val AMBIENT_LUMEN = AmbientPalette(
            background = 0xFF000000.toInt(),
            clock = 0xFF9AA4BA.toInt(),
            date = 0xFF7B859C.toInt(),
            panelText = 0xFF8D97AE.toInt(),
            meta = 0xFF768096.toInt(),
            accent = 0xFF6F83AA.toInt(),
            border = 0xFF1D2436.toInt(),
            good = 0xFF668C72.toInt(),
            warning = 0xFFB08B58.toInt(),
        )

        private val AMBIENT_HEARTH = AmbientPalette(
            background = 0xFF000000.toInt(),
            clock = 0xFFB5AA9C.toInt(),
            date = 0xFF8F8578.toInt(),
            panelText = 0xFFA3998C.toInt(),
            meta = 0xFF877D71.toInt(),
            accent = 0xFFB87456.toInt(),
            border = 0xFF2A241E.toInt(),
            good = 0xFF6E965C.toInt(),
            warning = 0xFFB89154.toInt(),
        )

        private val AMBIENT_GLADE = AmbientPalette(
            background = 0xFF000000.toInt(),
            clock = 0xFF99AA9B.toInt(),
            date = 0xFF7A8C7D.toInt(),
            panelText = 0xFF8B9C8E.toInt(),
            meta = 0xFF748577.toInt(),
            accent = 0xFF688A6E.toInt(),
            border = 0xFF1E2922.toInt(),
            good = 0xFF688A6E.toInt(),
            warning = 0xFFA8724B.toInt(),
        )

        private val AMBIENT_FILAMENT = AmbientPalette(
            background = 0xFF000000.toInt(),
            clock = 0xFFA6A6B4.toInt(),
            date = 0xFF848494.toInt(),
            panelText = 0xFF9696A6.toInt(),
            meta = 0xFF7B7B8C.toInt(),
            accent = 0xFFCC5588.toInt(),
            border = 0xFF23202E.toInt(),
            good = 0xFF3C9E82.toInt(),
            warning = 0xFFB88C30.toInt(),
        )

        fun of(appearance: HomeAppearance): HomePalette = of(appearance.theme, appearance.colorMode)

        fun of(theme: HomeTheme, colorMode: HomeColorMode): HomePalette = when (theme) {
            HomeTheme.LUMEN -> if (colorMode == HomeColorMode.DARK) LUMEN_DARK else LUMEN_LIGHT
            HomeTheme.HEARTH -> if (colorMode == HomeColorMode.DARK) HEARTH_DARK else HEARTH_LIGHT
            HomeTheme.GLADE -> if (colorMode == HomeColorMode.DARK) GLADE_DARK else GLADE_LIGHT
            HomeTheme.FILAMENT -> if (colorMode == HomeColorMode.DARK) FILAMENT_DARK else FILAMENT_LIGHT
        }

        fun ambientOf(theme: HomeTheme): AmbientPalette = when (theme) {
            HomeTheme.LUMEN -> AMBIENT_LUMEN
            HomeTheme.HEARTH -> AMBIENT_HEARTH
            HomeTheme.GLADE -> AMBIENT_GLADE
            HomeTheme.FILAMENT -> AMBIENT_FILAMENT
        }
    }
}
