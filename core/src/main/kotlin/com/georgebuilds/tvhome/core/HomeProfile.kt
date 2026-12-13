package com.georgebuilds.tvhome.core

enum class HomeTheme(val value: String) {
    SPRUCE_NIGHT("spruce-night"),
    WARM_PAPER("warm-paper"),
}

enum class HomeLayout(val value: String, val columns: Int) {
    GRID("grid", 3),
    LIST("list", 1),
}

data class HomeAppearance(
    val theme: HomeTheme = HomeTheme.SPRUCE_NIGHT,
    val layout: HomeLayout = HomeLayout.GRID,
)

data class HomeProfile(
    val order: List<String> = emptyList(),
    val appearance: HomeAppearance = HomeAppearance(),
)

data class ProfileImport(val order: List<String>, val appearance: HomeAppearance?) {
    fun propose(active: HomeProfile, installedIds: List<String>): HomeProfile {
        val installed = installedIds.toHashSet()
        val requested = if (appearance == null) order.filter { it in installed } else order
        val requestedSet = requested.toHashSet()
        val visible = requested + installedIds.filterNot { it in requestedSet }
        val ordered = visible.iterator()
        val saved = visible.toHashSet()
        val merged = active.order.map { if (it in saved) ordered.next() else it } +
            ordered.asSequence().toList()
        return HomeProfile(merged, appearance ?: active.appearance)
    }
}
