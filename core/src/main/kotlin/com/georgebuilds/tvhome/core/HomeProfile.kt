package com.georgebuilds.tvhome.core

enum class HomeTheme(val value: String, val label: String) {
    LUMEN("lumen", "Lumen"),
    HEARTH("hearth", "Hearth"),
    GLADE("glade", "Glade"),
    FILAMENT("filament", "Filament");

    fun step(delta: Int): HomeTheme = entries[Math.floorMod(ordinal + delta, entries.size)]
}

enum class HomeColorMode(val value: String, val label: String) {
    DARK("dark", "Dark"),
    LIGHT("light", "Light");

    fun toggled(): HomeColorMode = if (this == DARK) LIGHT else DARK
}

enum class HomeLayout(val value: String, val columns: Int, val label: String) {
    GRID("grid", 3, "Grid"),
    LIST("list", 1, "List"),
}

enum class RailPosition(val value: String, val label: String) {
    LEFT("left", "Left"),
    RIGHT("right", "Right"),
}

enum class PanelPlacement(val value: String, val label: String) {
    TOP("top", "Top"),
    RAIL("rail", "In rail"),
}

enum class PanelTemplate(val value: String) { AGENDA("agenda"), CHIPS("chips") }

data class HookPanel(
    val id: String,
    val title: String,
    val template: PanelTemplate,
    val source: String,
    val refreshSeconds: Int,
)

data class HomeAppearance(
    val theme: HomeTheme = HomeTheme.LUMEN,
    val colorMode: HomeColorMode = HomeColorMode.DARK,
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
        return HomeProfile(
            mergeOrder(active, installedIds),
            appearance ?: HomeAppearance(
                theme = active.appearance.theme,
                colorMode = active.appearance.colorMode,
                layout = active.appearance.layout,
            ),
            panels,
        )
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
