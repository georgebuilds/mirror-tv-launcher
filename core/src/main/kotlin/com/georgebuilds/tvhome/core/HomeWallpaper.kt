package com.georgebuilds.tvhome.core

data class HomeWallpaper(val source: String, val dimPercent: Int = DEFAULT_DIM_PERCENT) {
    init {
        require(source.startsWith("assets/") && ThumbnailRules.parseSource(source) is ThumbnailSource.RepoAsset) {
            "Wallpaper must use a static image path under assets/."
        }
        require(dimPercent in 0..100) { "Wallpaper dimPercent must be between 0 and 100." }
    }

    internal fun toJson() = mapOf("source" to source, "dimPercent" to dimPercent)

    fun suggestsHigherCardContrast(cardOpacityPercent: Int): Boolean =
        cardOpacityPercent < cardOpacityGuidance.first { (dimming, _) -> dimPercent >= dimming }.second

    companion object {
        const val DEFAULT_DIM_PERCENT = 55

        // Minimum dimming and recommended minimum opacity, ordered from most dimmed to least.
        // The TV contrast matrix samples the lower end of each dimming band.
        internal val cardOpacityGuidance = listOf(70 to 0, 55 to 40, 25 to 90, 0 to 100)
    }
}
