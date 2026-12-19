package com.georgebuilds.tvhome.core

enum class TileCornerRadius(
    val value: String,
    val label: String,
    val outerDp: Int,
    val innerDp: Int,
    val iconPlateDp: Int,
    val pillDp: Int,
    val surfaceDp: Int,
) {
    SHARP("sharp", "Sharp", outerDp = 0, innerDp = 0, iconPlateDp = 0, pillDp = 0, surfaceDp = 0),
    SUBTLE("subtle", "Subtle", outerDp = 4, innerDp = 2, iconPlateDp = 6, pillDp = 2, surfaceDp = 4),
    ROUNDED("rounded", "Rounded", outerDp = 8, innerDp = 5, iconPlateDp = 14, pillDp = 4, surfaceDp = 8),
    SOFT("soft", "Soft", outerDp = 14, innerDp = 10, iconPlateDp = 18, pillDp = 6, surfaceDp = 10),
    LARGE("large", "Large", outerDp = 20, innerDp = 15, iconPlateDp = 22, pillDp = 8, surfaceDp = 12),
    ;

    fun step(delta: Int): TileCornerRadius = entries[Math.floorMod(ordinal + delta, entries.size)]

    companion object {
        fun of(value: String): TileCornerRadius? = entries.firstOrNull { it.value == value }
    }
}

enum class TileShadow(
    val value: String,
    val label: String,
    val restDp: Int,
    val focusDp: Int,
) {
    NONE("none", "None", restDp = 0, focusDp = 0),
    SUBTLE("subtle", "Subtle", restDp = 2, focusDp = 6),
    MEDIUM("medium", "Medium", restDp = 4, focusDp = 10),
    DEEP("deep", "Deep", restDp = 8, focusDp = 16),
    ;

    fun step(delta: Int): TileShadow = entries[Math.floorMod(ordinal + delta, entries.size)]

    companion object {
        fun of(value: String): TileShadow? = entries.firstOrNull { it.value == value }
    }
}

enum class HomeFont(
    val value: String,
    val label: String,
) {
    SYSTEM("system", "System"),
    ATKINSON("atkinson", "Atkinson"),
    INTER("inter", "Inter"),
    LITERATA("literata", "Literata"),
    PLEX_MONO("plex-mono", "IBM Plex Mono"),
    ;

    fun step(delta: Int): HomeFont = entries[Math.floorMod(ordinal + delta, entries.size)]

    companion object {
        fun of(value: String): HomeFont? = entries.firstOrNull { it.value == value }
    }
}

data class TileAppearance(
    val radius: TileCornerRadius = TileCornerRadius.ROUNDED,
    val shadow: TileShadow = TileShadow.NONE,
    val showLabels: Boolean = true,
) {
    val isDefault: Boolean get() = this == DEFAULT

    companion object {
        val DEFAULT = TileAppearance()
    }
}
