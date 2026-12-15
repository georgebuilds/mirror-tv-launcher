package com.georgebuilds.tvhome.pilot

internal data class HomeSetupCardContent(
    val title: String,
    val lines: List<String>,
    val primaryLabel: String,
    val skipLabel: String,
    val politeAnnouncement: Boolean = false,
)

internal data class AlternateRouteSnapshot(
    val supported: Boolean = false,
    val previouslyBound: Boolean = false,
    val enabled: Boolean = false,
    val bound: Boolean = false,
)

internal data class DistributionMenuAction(
    val id: String,
    val label: String,
    val onActivate: () -> Unit,
    val viewId: Int = android.view.View.NO_ID,
)

internal data class DistributionMenuSection(
    val actions: List<DistributionMenuAction> = emptyList(),
    val note: String? = null,
)
