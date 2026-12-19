package com.georgebuilds.tvhome.core

enum class NewAppVisibility(val value: String) { SHOW("show"), HIDE("hide") }

enum class NewAppPosition(val value: String) { END("end"), START("start") }

/**
 * How Home treats installed apps that the profile does not name. By default TV apps show,
 * standard apps stay in All apps, and unnamed apps follow the saved order.
 */
data class NewAppsPolicy(
    val tv: NewAppVisibility = NewAppVisibility.SHOW,
    val standard: NewAppVisibility = NewAppVisibility.HIDE,
    val position: NewAppPosition = NewAppPosition.END,
) {
    val isDefault: Boolean get() = this == NewAppsPolicy()

    val summaryLabel: String get() = "TV ${tv.value}, standard ${standard.value}, ${position.value}"

    fun hidesByDefault(kind: AppKind): Boolean = when (kind) {
        AppKind.LEANBACK -> tv == NewAppVisibility.HIDE
        AppKind.STANDARD -> standard == NewAppVisibility.HIDE
    }
}
