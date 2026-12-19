package com.georgebuilds.tvhome.core

/**
 * The hidden-list change between two profiles. Membership is compared on resolved components
 * through [ResolvedKeys], so moving between a component key and its `pkg:` target is not a hide or
 * show; the lists still name the keys the profiles use.
 */
data class HiddenAppsDiff(
    val changed: Boolean,
    val newlyHiddenInstalled: List<String>,
    val newlyHiddenUnavailable: List<String>,
    val newlyShownInstalled: List<String>,
    val newlyShownUnavailable: List<String>,
    val unavailableHidden: List<String>,
) {
    companion object {
        fun compute(
            currentHidden: Set<String>,
            proposedHidden: Set<String>,
            installedIds: Set<String>,
            importedHiddenOrder: List<String> = emptyList(),
            keys: ResolvedKeys = ResolvedKeys.NONE,
        ): HiddenAppsDiff {
            val sets = ResolvedSetDiff.compute(currentHidden, proposedHidden, installedIds, importedHiddenOrder, keys)
            return HiddenAppsDiff(
                changed = sets.changed,
                newlyHiddenInstalled = sets.addedInstalled,
                newlyHiddenUnavailable = sets.addedUnavailable,
                newlyShownInstalled = sets.removedInstalled,
                newlyShownUnavailable = sets.removedUnavailable,
                unavailableHidden = sets.unavailable,
            )
        }
    }
}

/** A set of target keys compared on the components they resolve to. */
internal data class ResolvedSetDiff(
    val changed: Boolean,
    val addedInstalled: List<String>,
    val addedUnavailable: List<String>,
    val removedInstalled: List<String>,
    val removedUnavailable: List<String>,
    val unavailable: List<String>,
) {
    companion object {
        fun compute(
            current: Set<String>,
            proposed: Set<String>,
            installedIds: Set<String>,
            importedOrder: List<String>,
            keys: ResolvedKeys,
        ): ResolvedSetDiff {
            val rank = importedOrder.withIndex().associate { it.value to it.index }
            val proposedOrdered = proposed.sortedWith(
                compareBy<String> { rank[it] ?: Int.MAX_VALUE }.thenBy { it },
            )
            val currentComponents = current.mapTo(hashSetOf(), keys::canonical)
            val proposedComponents = proposed.mapTo(hashSetOf(), keys::canonical)
            fun installed(key: String) = keys.canonical(key) in installedIds
            val added = proposedOrdered.filter { keys.canonical(it) !in currentComponents }
            val removed = current.filter { keys.canonical(it) !in proposedComponents }.sorted()
            return ResolvedSetDiff(
                changed = currentComponents != proposedComponents,
                addedInstalled = added.filter(::installed),
                addedUnavailable = added.filterNot(::installed),
                removedInstalled = removed.filter(::installed),
                removedUnavailable = removed.filterNot(::installed),
                unavailable = proposedOrdered.filterNot(::installed),
            )
        }
    }
}
