package com.georgebuilds.tvhome.pilot

import com.georgebuilds.tvhome.core.HomeProfile
import com.georgebuilds.tvhome.core.ProfileComparison
import com.georgebuilds.tvhome.core.ProfileReviewOrder
import com.georgebuilds.tvhome.core.ResolvedKeys

internal fun profileReviewText(
    current: HomeProfile,
    proposed: HomeProfile,
    before: List<Target>,
    after: List<Target>,
    unavailable: List<String>,
    installed: List<Target> = (before + after).distinctBy { it.key },
    keys: ResolvedKeys = proposed.resolvedKeys(installed),
    hiddenOrder: List<String> = emptyList(),
    shownOrder: List<String> = emptyList(),
    fleetHeader: List<String> = emptyList(),
    unchangedSummary: String = "This file matches the current TV layout.",
): ReviewDescription {
    val comparison = ProfileComparison(
        current, proposed, before.map(Target::reviewItem), after.map(Target::reviewItem), installed.map(Target::reviewItem),
        keys, ProfileReviewOrder(unavailable, hiddenOrder, shownOrder),
    )
    val text = ProfileReviewText(comparison)
    return ReviewDescription { page -> text.description(page, fleetHeader, unchangedSummary) }
}

internal fun interface ReviewDescription {
    fun description(page: Int): String
}
