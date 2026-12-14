package com.georgebuilds.tvhome.core

enum class HomeTheme(val value: String) {
    SPRUCE_NIGHT("spruce-night"),
    WARM_PAPER("warm-paper"),
}

enum class HomeLayout(val value: String, val columns: Int) {
    GRID("grid", 3),
    LIST("list", 1),
}

enum class RailPosition(val value: String) { LEFT("left"), RIGHT("right") }
enum class PanelPlacement(val value: String) { TOP("top"), RAIL("rail") }
enum class PanelTemplate(val value: String) { AGENDA("agenda"), CHIPS("chips") }

data class HookPanel(
    val id: String,
    val title: String,
    val template: PanelTemplate,
    val source: String,
    val refreshSeconds: Int,
)

data class HomeAppearance(
    val theme: HomeTheme = HomeTheme.SPRUCE_NIGHT,
    val layout: HomeLayout = HomeLayout.GRID,
    val railPosition: RailPosition = RailPosition.LEFT,
    val panelPlacement: PanelPlacement = PanelPlacement.TOP,
)

data class HomeProfile(
    val order: List<String> = emptyList(),
    val appearance: HomeAppearance = HomeAppearance(),
    val panels: List<HookPanel> = emptyList(),
)

data class ProfileImport(val order: List<String>, val appearance: HomeAppearance?, val panels: List<HookPanel> = emptyList()) {
    fun propose(active: HomeProfile, installedIds: List<String>): HomeProfile {
        return HomeProfile(mergeOrder(active, installedIds), appearance ?: HomeAppearance(active.appearance.theme, active.appearance.layout), panels)
    }

    fun mergeOrder(active: HomeProfile, installedIds: List<String>): List<String> {
        val installed = installedIds.toHashSet()
        val requested = if (appearance == null) order.filter { it in installed } else order
        val requestedSet = requested.toHashSet()
        val visible = requested + installedIds.filterNot { it in requestedSet }
        val ordered = visible.iterator()
        val saved = visible.toHashSet()
        return active.order.map { if (it in saved) ordered.next() else it } +
            ordered.asSequence().toList()
    }
}
