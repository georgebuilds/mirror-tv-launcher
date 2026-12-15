package com.georgebuilds.tvhome.core

enum class AppKind(val defaultHiddenOnHome: Boolean) {
    LEANBACK(defaultHiddenOnHome = false),
    STANDARD(defaultHiddenOnHome = true),
}

data class CatalogCandidate(
    val componentKey: String,
    val packageName: String,
    val exported: Boolean,
    val enabled: Boolean,
)

data class ResolvedCatalogEntry(
    val componentKey: String,
    val kind: AppKind,
)

object CatalogResolver {
    fun resolve(
        selfPackage: String,
        leanbackCandidates: List<CatalogCandidate>,
        launcherCandidates: List<CatalogCandidate>,
    ): List<ResolvedCatalogEntry> {
        val eligibleLeanback = leanbackCandidates.filter { isEligible(selfPackage, it) }
        val leanbackPackages = eligibleLeanback.mapTo(hashSetOf()) { it.packageName }

        val result = mutableListOf<ResolvedCatalogEntry>()
        val seenKeys = hashSetOf<String>()

        for (entry in eligibleLeanback) {
            if (seenKeys.add(entry.componentKey)) {
                result += ResolvedCatalogEntry(entry.componentKey, AppKind.LEANBACK)
            }
        }
        for (entry in launcherCandidates) {
            if (isEligible(selfPackage, entry) &&
                entry.packageName !in leanbackPackages &&
                seenKeys.add(entry.componentKey)
            ) {
                result += ResolvedCatalogEntry(entry.componentKey, AppKind.STANDARD)
            }
        }
        return result
    }

    private fun isEligible(selfPackage: String, candidate: CatalogCandidate): Boolean =
        candidate.packageName != selfPackage && candidate.exported && candidate.enabled
}
