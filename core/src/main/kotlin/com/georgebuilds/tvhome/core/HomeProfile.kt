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
    val newApps: NewAppsPolicy = NewAppsPolicy(),
) {
    /** Every target key the profile names, in order, hidden, shown and labels. */
    val allKeys: Set<String> get() = LinkedHashSet(order) + hidden + shown + labels.keys

    /** Whether an app of [kind] that the profile does not show stays off Home. */
    fun defaultHidden(kind: AppKind): Boolean = newApps.hidesByDefault(kind)

    /**
     * Whether [id] shows on Home. [hidden] wins; an item hidden by default shows only when
     * [shown] names it. [keys] lets a `pkg:` key stand for its installed component.
     */
    fun isVisible(id: String, defaultHidden: Boolean = false, keys: ResolvedKeys = ResolvedKeys.NONE): Boolean = when {
        keys.matches(hidden, id) -> false
        defaultHidden -> keys.matches(shown, id)
        else -> true
    }

    fun visibleIds(
        orderedInstalledIds: List<String>,
        defaultHiddenIds: Set<String> = emptySet(),
        keys: ResolvedKeys = ResolvedKeys.NONE,
    ): List<String> = orderedInstalledIds.filter { isVisible(it, it in defaultHiddenIds, keys) }

    fun toggleHidden(id: String): Set<String> =
        if (id in hidden) hidden - id else hidden + id

    /**
     * Whether [id] is hidden solely by [newApps] policy (default-hidden, not explicitly in
     * [hidden], and not promoted in [shown]).
     */
    fun isHiddenByNewAppsPolicy(
        id: String,
        defaultHidden: Boolean,
        keys: ResolvedKeys = ResolvedKeys.NONE,
    ): Boolean = defaultHidden && !keys.matches(hidden, id) && !keys.matches(shown, id)

    /**
     * Flips [id] on Home, dropping any key in [hidden] or [shown] that already stands for it
     * and writing back the preferred key style for [version].
     */
    fun toggleVisibility(
        id: String,
        defaultHidden: Boolean,
        keys: ResolvedKeys = ResolvedKeys.NONE,
        version: Int = ProfileVersion.V3,
    ): HomeProfile {
        val aliases = keys.aliases(id)
        val writeKey = TargetResolver.preferredKey(id, keys, version)
        val visible = isVisible(id, defaultHidden, keys)
        return when {
            defaultHidden && visible -> copy(hidden = hidden - aliases, shown = shown - aliases)
            defaultHidden -> copy(hidden = hidden - aliases, shown = shown + writeKey)
            visible -> copy(hidden = hidden + writeKey, shown = shown - aliases)
            else -> copy(hidden = hidden - aliases, shown = shown - aliases)
        }
    }

    /**
     * Places [visibleComponents] into their new visible slots in [order] while keeping hidden and
     * unavailable slots untouched and preserving each item's existing key style (or `pkg:` for
     * newly named items in v4 documents).
     */
    fun reorderVisible(
        visibleComponents: List<String>,
        keys: ResolvedKeys = ResolvedKeys.NONE,
        version: Int = ProfileVersion.V3,
    ): List<String> {
        val moving = visibleComponents.toHashSet()
        val movedKeys = visibleComponents.map { TargetResolver.preferredKey(it, keys, version) }.iterator()
        val filled = hashSetOf<String>()
        return order.mapNotNull { key ->
            val component = keys.canonical(key)
            when {
                component !in moving -> key
                filled.add(component) -> movedKeys.next()
                else -> null
            }
        } + movedKeys.asSequence().toList()
    }

    /** The label for [id]: its exact key's label, else its `pkg:` key's label, else [defaultLabel]. */
    fun displayLabel(id: String, defaultLabel: String, keys: ResolvedKeys = ResolvedKeys.NONE): String =
        labels[id] ?: keys.packageKeyFor(id)?.let(labels::get) ?: defaultLabel

    /**
     * The sequence the TV shows: the saved order with the installed items that it does not name
     * after it, or before it when [NewAppsPolicy.position] is [NewAppPosition.START].
     * [installedIds] come in the order the TV shows them.
     */
    fun effectiveOrder(installedIds: List<String>, keys: ResolvedKeys = ResolvedKeys.NONE): List<String> {
        val named = order.mapTo(hashSetOf(), keys::canonical)
        val unnamed = installedIds.filterNot(named::contains)
        return if (newApps.position == NewAppPosition.START) unnamed + order else order + unnamed
    }

    /**
     * The rank of each component in [order]. An exact key keeps its own slot, and a `pkg:` key
     * ranks its component only when no exact key names it.
     */
    fun orderRanks(keys: ResolvedKeys = ResolvedKeys.NONE): Map<String, Int> {
        val ranks = hashMapOf<String, Int>()
        for ((index, key) in order.withIndex()) {
            if (!TargetId.isPackageTarget(key)) ranks.putIfAbsent(key, index)
        }
        for ((index, key) in order.withIndex()) {
            if (TargetId.isPackageTarget(key)) ranks.putIfAbsent(keys.canonical(key), index)
        }
        return ranks
    }

    /** [items] in the order the TV shows them; items the order does not name go to the policy's end. */
    fun <T> arrange(items: List<T>, keyOf: (T) -> String, keys: ResolvedKeys = ResolvedKeys.NONE): List<T> {
        val ranks = orderRanks(keys)
        val unnamed = if (newApps.position == NewAppPosition.START) -1 else Int.MAX_VALUE
        return items.sortedBy { ranks[keyOf(it)] ?: unnamed }
    }

    /**
     * Whether [proposed] changes the order. A proposal that only writes down the sequence the TV
     * already shows does not, so a phone send that moves nothing is not reported as a move. A key
     * that changes between a component and its `pkg:` target is not a move either.
     */
    fun changesOrder(proposed: HomeProfile, installedIds: List<String>, keys: ResolvedKeys = ResolvedKeys.NONE): Boolean {
        val sent = proposed.order.map(keys::canonical)
        return sent != order.map(keys::canonical) &&
            sent != effectiveOrder(installedIds, keys).map(keys::canonical)
    }
}

data class ProfileImport(
    val order: List<String>,
    val appearance: HomeAppearance?,
    val panels: List<HookPanel> = emptyList(),
    val hidden: List<String> = emptyList(),
    val shown: List<String> = emptyList(),
    val labels: Map<String, String> = emptyMap(),
    val ambient: AmbientConfig = AmbientConfig.DEFAULT,
    val newApps: NewAppsPolicy = NewAppsPolicy(),
    val schemaUrl: String? = null,
    val meta: ProfileMeta? = null,
    val devices: List<DeviceOverlay> = emptyList(),
) {
    /** Every target key the file names. */
    val allKeys: Set<String> get() = LinkedHashSet(order) + hidden + shown + labels.keys

    val hasFleetFields: Boolean
        get() = schemaUrl != null || (meta != null && !meta.isEmpty) || devices.isNotEmpty()

    fun toFleetDocument(): FleetDocument = FleetDocument(
        schemaUrl = schemaUrl,
        meta = meta?.takeUnless { it.isEmpty },
        base = HomeProfile(
            order = order,
            appearance = appearance ?: HomeAppearance(),
            panels = panels,
            hidden = hidden.toSet(),
            shown = shown.toSet(),
            labels = labels,
            ambient = ambient,
            newApps = newApps,
        ),
        devices = devices,
    )

    fun proposeDocument(
        active: HomeProfile,
        installedIds: List<String>,
        keys: ResolvedKeys = ResolvedKeys.NONE,
    ): FleetDocument = if (hasFleetFields) {
        toFleetDocument()
    } else {
        FleetDocument(base = propose(active, installedIds, keys))
    }

    fun propose(active: HomeProfile, installedIds: List<String>, keys: ResolvedKeys = ResolvedKeys.NONE): HomeProfile {
        return HomeProfile(
            order = mergeOrder(active, installedIds, keys),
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
            newApps = if (appearance == null) NewAppsPolicy() else newApps,
        )
    }

    /**
     * The requested order merged into [active]'s slots. Installed items the file does not name join
     * after it, or before it when [NewAppsPolicy.position] is [NewAppPosition.START]. Through [keys]
     * a `pkg:` key and its component count as the same item, so one app never takes two slots.
     */
    fun mergeOrder(active: HomeProfile, installedIds: List<String>, keys: ResolvedKeys = ResolvedKeys.NONE): List<String> {
        val installed = installedIds.toHashSet()
        val requested = if (appearance == null) order.filter { it in installed } else order
        val requestedSet = requested.mapTo(hashSetOf(), keys::canonical)
        val unnamed = installedIds.filterNot { it in requestedSet }
        val visible = if (newApps.position == NewAppPosition.START) unnamed + requested else requested + unnamed
        val ordered = visible.iterator()
        val saved = visible.mapTo(hashSetOf(), keys::canonical)
        val filled = hashSetOf<String>()
        return active.order.mapNotNull { key ->
            val component = keys.canonical(key)
            when {
                component !in saved -> key
                filled.add(component) -> ordered.next()
                else -> null
            }
        } + ordered.asSequence().toList()
    }
}
