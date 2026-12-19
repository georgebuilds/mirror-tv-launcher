package com.georgebuilds.tvhome.core

enum class NewAppVisibility(val value: String) { SHOW("show"), HIDE("hide") }

enum class NewAppPosition(val value: String) { END("end"), START("start") }

/**
 * How Home treats installed apps that the profile does not name. The default matches v3: TV apps
 * show, standard apps stay in All apps, and unnamed apps follow the saved order.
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

object ProfileVersion {
    const val V3 = 3
    const val V4 = 4

    /**
     * The lowest file version that can hold [profile]: 4 when it uses a `pkg:` target or a
     * non-default [NewAppsPolicy], and 3 otherwise, so v3 profiles keep exporting as v3.
     */
    fun lowest(profile: HomeProfile): Int = when {
        !profile.newApps.isDefault -> V4
        profile.allKeys.any(TargetId::isPackageTarget) -> V4
        else -> V3
    }

    /**
     * The lowest file version that can hold [doc]: 4 when `$schema`, non-empty `meta`,
     * non-empty `devices`, a `pkg:` target, or a non-default [NewAppsPolicy] is present;
     * 3 otherwise so v3 documents round-trip byte-identically.
     */
    fun lowest(doc: FleetDocument): Int = when {
        doc.hasFleetFields -> V4
        else -> lowest(doc.base)
    }
}
