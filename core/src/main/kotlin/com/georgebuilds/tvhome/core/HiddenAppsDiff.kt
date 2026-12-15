package com.georgebuilds.tvhome.core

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
        ): HiddenAppsDiff {
            val rank = importedHiddenOrder.withIndex().associate { it.value to it.index }
            val proposedOrdered = proposedHidden.sortedWith(
                compareBy<String> { rank[it] ?: Int.MAX_VALUE }.thenBy { it },
            )
            val newlyHidden = proposedOrdered.filter { it !in currentHidden }
            val newlyShown = (currentHidden - proposedHidden).sorted()
            return HiddenAppsDiff(
                changed = currentHidden != proposedHidden,
                newlyHiddenInstalled = newlyHidden.filter { it in installedIds },
                newlyHiddenUnavailable = newlyHidden.filter { it !in installedIds },
                newlyShownInstalled = newlyShown.filter { it in installedIds },
                newlyShownUnavailable = newlyShown.filter { it !in installedIds },
                unavailableHidden = proposedOrdered.filter { it !in installedIds },
            )
        }
    }
}
