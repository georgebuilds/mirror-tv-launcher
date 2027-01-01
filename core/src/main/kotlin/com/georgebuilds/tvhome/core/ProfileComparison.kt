package com.georgebuilds.tvhome.core

/** Catalog data used by review. A null [appKind] denotes a TV input. */
data class ProfileCatalogItem(
    val key: String,
    val label: String,
    val defaultLabel: String,
    val appKind: AppKind?,
) {
    fun isDefaultHidden(profile: HomeProfile): Boolean = appKind?.let(profile::defaultHidden) == true
}

enum class ProfileAppearanceField(private val valueOf: (HomeAppearance) -> Any?) {
    THEME({ it.theme }),
    MODE({ it.colorMode }),
    LAYOUT({ it.layout }),
    RAIL({ it.railPosition }),
    PANELS({ it.panelPlacement }),
    FONT({ it.font }),
    TILE_CORNERS({ it.tiles.radius }),
    TILE_SHADOW({ it.tiles.shadow }),
    TILE_LABELS({ it.tiles.showLabels }),
    WALLPAPER({ it.wallpaper }),
    CARD_OPACITY({ it.cardOpacityPercent });

    internal fun changed(current: HomeAppearance, proposed: HomeAppearance): Boolean =
        valueOf(current) != valueOf(proposed)
}

enum class ProfileOrderChange { SECTIONS, FLAT, ORDER }

enum class ProfilePanelChange { ADDED, UPDATED }

sealed interface PreviousHomePosition {
    data object Hidden : PreviousHomePosition
    data object StandardApp : PreviousHomePosition
    data object NewApp : PreviousHomePosition
    data class Rank(val number: Int) : PreviousHomePosition
}

data class ProfileReviewPosition(
    val item: ProfileCatalogItem,
    val rank: Int,
    val duplicateLabel: Boolean,
    val previous: PreviousHomePosition?,
)

data class ProfileReviewPage(
    val positions: List<ProfileReviewPosition>,
    val unavailableTargets: List<String>,
    val unavailableHidden: List<String>,
    val unavailableShown: List<String>,
    val unavailableLabels: List<String>,
)

data class ProfileReviewName(val label: String, val duplicate: Boolean = false)

/**
 * Compares effective profiles using the catalog and visible Home order prepared for each.
 * The caller supplies display labels and collation. The comparison uses stored appearance
 * and schedule values, so a clock or a currently active window does not affect review.
 */
class ProfileComparison(
    val current: HomeProfile,
    val proposed: HomeProfile,
    before: List<ProfileCatalogItem>,
    after: List<ProfileCatalogItem>,
    installed: List<ProfileCatalogItem>,
    val keys: ResolvedKeys,
    order: ProfileReviewOrder,
) {
    private val installedIds = installed.map { it.key }
    private val installedSet = installedIds.toHashSet()
    val unavailable = order.targets.distinct().filter { keys.canonical(it) !in installedSet }
    val hidden = HiddenAppsDiff.compute(current.hidden, proposed.hidden, installedSet, order.hidden, keys)
    val shown = ShownAppsDiff.compute(current.shown, proposed.shown, installedSet, order.shown, keys)
    val labels = LabelsDiff.compute(current.labels, proposed.labels, installedSet, keys)
    val items = ItemsDiff.compute(current.items, proposed.items, installedSet, keys)
    val unavailableCount =
        unavailable.size + hidden.unavailableHidden.size + shown.unavailableShown.size + labels.unavailableLabels.size

    val appearanceChanges = ProfileAppearanceField.entries.filter { it.changed(current.appearance, proposed.appearance) }

    private val currentPanels = current.panels.associateBy { it.id }
    private val proposedPanels = proposed.panels.associateBy { it.id }
    private val panelReviews = proposed.panels.map { panel ->
        val prior = currentPanels[panel.id]
        val change = when {
            prior == null -> ProfilePanelChange.ADDED
            prior != panel -> ProfilePanelChange.UPDATED
            else -> null
        }
        panel to change
    }
    val changedPanels = panelReviews.mapNotNull { (panel, change) -> change?.let { panel to it } }
    val unchangedPanels = panelReviews.filter { it.second == null }.map { it.first }
    val removedPanels = current.panels.filter { it.id !in proposedPanels }
    val removesAllPanels = removedPanels.isNotEmpty() && proposed.panels.isEmpty()
    val panelOrderChanged = changedPanels.isEmpty() && removedPanels.isEmpty() && current.panels != proposed.panels

    val orderChange = when {
        current.sections != proposed.sections ->
            if (proposed.sections.isEmpty()) ProfileOrderChange.FLAT else ProfileOrderChange.SECTIONS
        current.changesOrder(proposed, installedIds, keys) -> ProfileOrderChange.ORDER
        else -> null
    }
    val startFocusChanged = current.startFocus != proposed.startFocus
    val headerChanged = current.header != proposed.header
    val screenRestChanged = current.screenRest != proposed.screenRest
    val scheduleChanged = current.schedule != proposed.schedule

    private val previousRanks = before.mapIndexed { index, item -> item.key to index + 1 }.toMap()
    val newAppsHomeImpact: Map<AppKind, Int> = buildMap {
        if (current.newApps.tv != proposed.newApps.tv) {
            put(AppKind.LEANBACK, newAppsHomeImpact(installed, AppKind.LEANBACK, proposed.newApps.tv))
        }
        if (current.newApps.standard != proposed.newApps.standard) {
            put(AppKind.STANDARD, newAppsHomeImpact(installed, AppKind.STANDARD, proposed.newApps.standard))
        }
    }

    private fun newAppsHomeImpact(
        installed: List<ProfileCatalogItem>,
        kind: AppKind,
        visibility: NewAppVisibility,
    ): Int {
        val affected = installed.count { item ->
            item.appKind == kind && if (visibility == NewAppVisibility.HIDE) {
                item.key in previousRanks &&
                    !proposed.isVisible(item.key, item.isDefaultHidden(proposed), keys) &&
                    !keys.matches(proposed.hidden, item.key)
            } else {
                item.key !in previousRanks &&
                    proposed.isVisible(item.key, item.isDefaultHidden(proposed), keys) &&
                    !keys.matches(proposed.shown, item.key)
            }
        }
        return if (visibility == NewAppVisibility.HIDE) -affected else affected
    }

    private val currentNames = reviewNames(installed, ProfileCatalogItem::label)
    private val defaultNames = reviewNames(installed, ProfileCatalogItem::defaultLabel)

    private fun reviewNames(
        installed: List<ProfileCatalogItem>,
        labelOf: (ProfileCatalogItem) -> String,
    ): Map<String, ProfileReviewName> {
        val duplicates = installed.groupingBy(labelOf).eachCount()
        return installed.associate { item ->
            val label = labelOf(item)
            item.key to ProfileReviewName(label, duplicates.getValue(label) != 1)
        }
    }

    fun currentName(key: String): ProfileReviewName = currentNames[keys.canonical(key)] ?: ProfileReviewName(key)
    fun defaultName(key: String): ProfileReviewName = defaultNames[keys.canonical(key)] ?: ProfileReviewName(key)

    private val proposedDuplicates = installed
        .map { proposed.displayLabel(it.key, it.defaultLabel, keys) }
        .groupingBy { it }
        .eachCount()

    private val positions = after.mapIndexed { index, item ->
        val rank = index + 1
        val previousRank = previousRanks[item.key]
        val previous = when {
            previousRank == null -> when {
                keys.matches(current.hidden, item.key) -> PreviousHomePosition.Hidden
                item.isDefaultHidden(current) ->
                    if (item.appKind == AppKind.STANDARD) PreviousHomePosition.StandardApp else PreviousHomePosition.NewApp
                else -> null
            }
            previousRank != rank -> PreviousHomePosition.Rank(previousRank)
            else -> null
        }
        ProfileReviewPosition(item, rank, proposedDuplicates.getOrDefault(item.label, 0) != 1, previous)
    }
    val installedCount = installed.size
    val emptyState = HomeEmptyState.of(installedCount, after.size)
    val pageCount = ((positions.size + unavailableCount - 1).coerceAtLeast(0) / HomeNavigation.PAGE_SIZE) + 1

    val matchedPackages = keys.shadowed.toHashSet().let { shadowed ->
        keys.keyToComponent.filterKeys { TargetId.isPackageTarget(it) && it !in shadowed }
    }

    fun page(index: Int): ProfileReviewPage {
        val first = index * HomeNavigation.PAGE_SIZE
        val end = first + HomeNavigation.PAGE_SIZE
        var offset = 0
        fun <T> slice(items: List<T>): List<T> {
            val pageItems = items.subList((first - offset).coerceIn(0, items.size), (end - offset).coerceIn(0, items.size))
            offset += items.size
            return pageItems
        }
        return ProfileReviewPage(
            slice(positions),
            slice(unavailable),
            slice(hidden.unavailableHidden),
            slice(shown.unavailableShown),
            slice(labels.unavailableLabels),
        )
    }

    private data class Preview(
        val current: HomeProfile,
        val proposed: HomeProfile,
        val keys: ResolvedKeys,
        val unavailable: List<String>,
        val unavailableHidden: List<String>,
        val unavailableShown: List<String>,
        val unavailableLabels: List<String>,
        val installed: List<Pair<String, String>>,
        val before: List<Pair<String, String>>,
        val after: List<Pair<String, String>>,
    )

    // Review freshness has historically depended on target keys and displayed labels.
    private val preview = Preview(
        current, proposed, keys, unavailable, hidden.unavailableHidden, shown.unavailableShown,
        labels.unavailableLabels, installed.map { it.key to it.label }, before.map { it.key to it.label },
        after.map { it.key to it.label },
    )

    fun matches(other: ProfileComparison): Boolean = preview == other.preview
}
