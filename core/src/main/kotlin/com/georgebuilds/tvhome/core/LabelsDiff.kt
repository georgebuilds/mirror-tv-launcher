package com.georgebuilds.tvhome.core

data class LabelChange(
    val key: String,
    val before: String?,
    val after: String?,
    val available: Boolean,
)

data class LabelsDiff(
    val changed: Boolean,
    val added: List<LabelChange>,
    val updated: List<LabelChange>,
    val removed: List<LabelChange>,
    val unavailableLabels: List<String>,
) {
    companion object {
        fun compute(
            currentLabels: Map<String, String>,
            proposedLabels: Map<String, String>,
            availableIds: Set<String>,
        ): LabelsDiff {
            val allKeys = (currentLabels.keys + proposedLabels.keys).sorted()
            val added = mutableListOf<LabelChange>()
            val updated = mutableListOf<LabelChange>()
            val removed = mutableListOf<LabelChange>()
            for (key in allKeys) {
                val before = currentLabels[key]
                val after = proposedLabels[key]
                if (before == after) continue
                val change = LabelChange(key, before, after, key in availableIds)
                when {
                    before == null -> added += change
                    after == null -> removed += change
                    else -> updated += change
                }
            }
            val unavailable = proposedLabels.keys.filter { it !in availableIds }.sorted()
            return LabelsDiff(
                changed = currentLabels != proposedLabels,
                added = added,
                updated = updated,
                removed = removed,
                unavailableLabels = unavailable,
            )
        }
    }
}
