package com.georgebuilds.tvhome.core

data class LabelChange(
    val key: String,
    val before: String?,
    val after: String?,
    val available: Boolean,
)

/**
 * The custom-label change between two profiles. Labels are compared per resolved component, with
 * an exact key's label winning over its `pkg:` target's, so moving a label between the two keys of
 * one app is not a change. Each change names the proposed key, or the current key for a removal.
 */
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
            keys: ResolvedKeys = ResolvedKeys.NONE,
        ): LabelsDiff {
            val current = effective(currentLabels, keys)
            val proposed = effective(proposedLabels, keys)
            fun keyOf(component: String) = (proposed[component] ?: current.getValue(component)).first
            val components = (current.keys + proposed.keys).sortedBy(::keyOf)
            val added = mutableListOf<LabelChange>()
            val updated = mutableListOf<LabelChange>()
            val removed = mutableListOf<LabelChange>()
            for (component in components) {
                val before = current[component]?.second
                val after = proposed[component]?.second
                if (before == after) continue
                val change = LabelChange(keyOf(component), before, after, component in availableIds)
                when {
                    before == null -> added += change
                    after == null -> removed += change
                    else -> updated += change
                }
            }
            val unavailable = proposedLabels.keys.filter { keys.canonical(it) !in availableIds }.sorted()
            return LabelsDiff(
                changed = current.mapValues { it.value.second } != proposed.mapValues { it.value.second },
                added = added,
                updated = updated,
                removed = removed,
                unavailableLabels = unavailable,
            )
        }

        /** Component to (key, label), with exact keys placed before `pkg:` keys so they win. */
        private fun effective(labels: Map<String, String>, keys: ResolvedKeys): Map<String, Pair<String, String>> {
            val out = hashMapOf<String, Pair<String, String>>()
            for ((key, label) in labels.entries.sortedBy { TargetId.isPackageTarget(it.key) }) {
                out.putIfAbsent(keys.canonical(key), key to label)
            }
            return out
        }
    }
}
