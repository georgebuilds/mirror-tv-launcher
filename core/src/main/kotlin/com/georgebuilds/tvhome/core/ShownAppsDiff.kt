package com.georgebuilds.tvhome.core

data class ShownAppsDiff(
    val changed: Boolean,
    val newlyShownInstalled: List<String>,
    val newlyShownUnavailable: List<String>,
    val newlyHiddenInstalled: List<String>,
    val newlyHiddenUnavailable: List<String>,
    val unavailableShown: List<String>,
) {
    companion object {
        fun compute(
            currentShown: Set<String>,
            proposedShown: Set<String>,
            installedIds: Set<String>,
            importedShownOrder: List<String> = emptyList(),
        ): ShownAppsDiff {
            val rank = importedShownOrder.withIndex().associate { it.value to it.index }
            val proposedOrdered = proposedShown.sortedWith(
                compareBy<String> { rank[it] ?: Int.MAX_VALUE }.thenBy { it },
            )
            val newlyShown = proposedOrdered.filter { it !in currentShown }
            val newlyHidden = (currentShown - proposedShown).sorted()
            return ShownAppsDiff(
                changed = currentShown != proposedShown,
                newlyShownInstalled = newlyShown.filter { it in installedIds },
                newlyShownUnavailable = newlyShown.filter { it !in installedIds },
                newlyHiddenInstalled = newlyHidden.filter { it in installedIds },
                newlyHiddenUnavailable = newlyHidden.filter { it !in installedIds },
                unavailableShown = proposedOrdered.filter { it !in installedIds },
            )
        }
    }
}
