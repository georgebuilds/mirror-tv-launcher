package com.georgebuilds.tvhome.pilot

import com.georgebuilds.tvhome.core.HomeProfile
import com.georgebuilds.tvhome.core.HomeSections
import com.georgebuilds.tvhome.core.ProfileCatalogItem
import com.georgebuilds.tvhome.core.ProfileComparison
import com.georgebuilds.tvhome.core.ProfileProposal
import com.georgebuilds.tvhome.core.ResolvedKeys

internal data class ComparedProfileLayout(val comparison: ProfileComparison, val after: List<Target>)

internal fun compareProfiles(
    current: HomeProfile,
    proposal: ProfileProposal,
    catalog: List<Target>,
    orderedBefore: List<Target>,
    currentKeys: ResolvedKeys,
): ComparedProfileLayout {
    val proposed = proposal.profile
    val proposedKeys = proposed.resolvedKeys(catalog)
    val orderedAfter = catalog.relabelFor(proposed, proposedKeys).orderedBy(proposed, proposedKeys)
    val before = orderedBefore.visibleHomeItems(current, currentKeys)
    val after = orderedAfter.visibleHomeItems(proposed, proposedKeys)
    val comparison = ProfileComparison(
        current, proposed, before.map(Target::reviewItem), after.map(Target::reviewItem),
        orderedBefore.map(Target::reviewItem), proposedKeys, proposal.reviewOrder,
    )
    return ComparedProfileLayout(comparison, after)
}

private fun List<Target>.visibleHomeItems(profile: HomeProfile, keys: ResolvedKeys): List<Target> =
    HomeSections.buildPages(profile, filter { profile.isOnHome(it, keys) }, Target::key, keys).visibleItems

internal fun Target.reviewItem(): ProfileCatalogItem =
    ProfileCatalogItem(key, label, defaultLabel, appKind.takeIf { kind == TargetKind.APP })
