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

enum class HomeEmptyState {
    NONE,
    NO_APPS_INSTALLED,
    ALL_APPS_HIDDEN;

    companion object {
        fun of(installedCount: Int, visibleCount: Int): HomeEmptyState = when {
            installedCount <= 0 -> NO_APPS_INSTALLED
            visibleCount <= 0 -> ALL_APPS_HIDDEN
            else -> NONE
        }
    }
}

data class HomeProfile(
    val order: List<String> = emptyList(),
    val appearance: HomeAppearance = HomeAppearance(),
    val panels: List<HookPanel> = emptyList(),
    val hidden: Set<String> = emptySet(),
    val shown: Set<String> = emptySet(),
    val labels: Map<String, String> = emptyMap(),
    val ambient: AmbientConfig = AmbientConfig.DEFAULT,
) {
    fun isVisible(id: String, defaultHidden: Boolean = false): Boolean = when {
        id in hidden -> false
        defaultHidden -> id in shown
        else -> true
    }

    fun visibleIds(
        orderedInstalledIds: List<String>,
        defaultHiddenIds: Set<String> = emptySet(),
    ): List<String> = orderedInstalledIds.filter { isVisible(it, it in defaultHiddenIds) }

    fun toggleHidden(id: String): Set<String> =
        if (id in hidden) hidden - id else hidden + id

    fun toggleVisibility(id: String, defaultHidden: Boolean): HomeProfile = when {
        defaultHidden -> {
            if (isVisible(id, defaultHidden = true)) copy(hidden = hidden - id, shown = shown - id)
            else copy(hidden = hidden - id, shown = shown + id)
        }
        else -> {
            if (isVisible(id, defaultHidden = false)) copy(hidden = hidden + id, shown = shown - id)
            else copy(hidden = hidden - id, shown = shown - id)
        }
    }

    fun displayLabel(id: String, defaultLabel: String): String =
        labels[id] ?: defaultLabel

    /**
     * The sequence the TV shows: the saved order, then the installed items that it does not name.
     * [installedIds] come in the order the TV shows them.
     */
    fun effectiveOrder(installedIds: List<String>): List<String> {
        val named = order.toHashSet()
        return order + installedIds.filterNot(named::contains)
    }

    /**
     * Whether [proposed] changes the order. A proposal that only writes down the sequence the TV
     * already shows does not, so a phone send that moves nothing is not reported as a move.
     */
    fun changesOrder(proposed: HomeProfile, installedIds: List<String>): Boolean =
        proposed.order != order && proposed.order != effectiveOrder(installedIds)
}

data class ProfileImport(
    val order: List<String>,
    val appearance: HomeAppearance?,
    val panels: List<HookPanel> = emptyList(),
    val hidden: List<String> = emptyList(),
    val shown: List<String> = emptyList(),
    val labels: Map<String, String> = emptyMap(),
    val ambient: AmbientConfig = AmbientConfig.DEFAULT,
) {
    fun propose(active: HomeProfile, installedIds: List<String>): HomeProfile {
        return HomeProfile(
            order = mergeOrder(active, installedIds),
            appearance = appearance ?: HomeAppearance(
                theme = active.appearance.theme,
                colorMode = active.appearance.colorMode,
                layout = active.appearance.layout,
            ),
            panels = panels,
            hidden = if (appearance == null) emptySet() else hidden.toSet(),
            shown = if (appearance == null) emptySet() else shown.toSet(),
            labels = if (appearance == null) emptyMap() else labels,
            ambient = if (appearance == null) AmbientConfig.DEFAULT else ambient,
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
