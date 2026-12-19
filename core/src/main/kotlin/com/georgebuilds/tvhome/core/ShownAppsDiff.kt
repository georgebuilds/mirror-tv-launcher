package com.georgebuilds.tvhome.core

/** The shown-list change between two profiles, compared on resolved components like [HiddenAppsDiff]. */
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
            keys: ResolvedKeys = ResolvedKeys.NONE,
        ): ShownAppsDiff {
            val sets = ResolvedSetDiff.compute(currentShown, proposedShown, installedIds, importedShownOrder, keys)
            return ShownAppsDiff(
                changed = sets.changed,
                newlyShownInstalled = sets.addedInstalled,
                newlyShownUnavailable = sets.addedUnavailable,
                newlyHiddenInstalled = sets.removedInstalled,
                newlyHiddenUnavailable = sets.removedUnavailable,
                unavailableShown = sets.unavailable,
            )
        }
    }
}
