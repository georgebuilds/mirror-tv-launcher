package com.georgebuilds.tvhome.core

data class HomeWallpaper(val source: String, val dimPercent: Int = DEFAULT_DIM_PERCENT) {
    init {
        require(source.startsWith("assets/") && ThumbnailRules.parseSource(source) is ThumbnailSource.RepoAsset) {
            "Wallpaper must use a static image path under assets/."
        }
        require(dimPercent in 0..100) { "Wallpaper dimPercent must be between 0 and 100." }
    }

    internal fun toJson() = mapOf("source" to source, "dimPercent" to dimPercent)

    companion object {
        const val DEFAULT_DIM_PERCENT = 55
    }
}
