package com.georgebuilds.tvhome.core

data class HomeCandidate(
    val component: String,
    val priority: Int,
    val label: String? = null,
)

sealed interface HomeResolution {
    data object Mirror : HomeResolution

    data class Other(
        val component: String,
        val label: String?,
        val higherPriorityThanMirror: Boolean,
    ) : HomeResolution

    data object Unknown : HomeResolution

    companion object {
        fun classify(
            mirrorComponent: String,
            resolvedComponent: String?,
            resolvedIsResolverOrChooser: Boolean,
            candidates: List<HomeCandidate>,
            queryFailed: Boolean = false,
        ): HomeResolution {
            if (queryFailed || resolvedIsResolverOrChooser || resolvedComponent == null) return Unknown
            val winner = candidates.firstOrNull { it.component == resolvedComponent } ?: return Unknown
            if (winner.component == mirrorComponent) return Mirror
            val mirrorPriority = candidates.firstOrNull { it.component == mirrorComponent }?.priority ?: 0
            val higherPriority = winner.priority > 0 && winner.priority > mirrorPriority
            val cleanLabel = winner.label?.trim()?.takeIf { it.isNotEmpty() }
            return Other(winner.component, cleanLabel, higherPriority)
        }
    }
}

enum class HomeRoleState { UNAVAILABLE, UNHELD, HELD }

enum class NativeSetupTarget { ROLE_REQUEST, HOME_SETTINGS }

sealed interface HomeSetupCard {
    data object None : HomeSetupCard
    data class NativeSelection(val target: NativeSetupTarget) : HomeSetupCard
    data object DeviceSettingsFallback : HomeSetupCard
    data class AlternateTest(val otherHomeLabel: String?) : HomeSetupCard
    data object AlternateWaiting : HomeSetupCard
    data object AlternateWaitingTimedOut : HomeSetupCard
    data object AlternateSettingsUnavailable : HomeSetupCard
}

data class HomeSetupInput(
    val resolution: HomeResolution,
    val roleState: HomeRoleState = HomeRoleState.UNAVAILABLE,
    val homeSettingsAvailable: Boolean = false,
    val hideHomeSetup: Boolean = false,
    val dismissedThisVisit: Boolean = false,
    val nativeSelectionAccepted: Boolean = false,
    val nativeSettingsInconclusive: Boolean = false,
    val roleLaunchFailed: Boolean = false,
    val homeSettingsLaunchFailed: Boolean = false,
    val supportsAlternateRoute: Boolean = false,
    val alternatePreviouslyBound: Boolean = false,
    val alternateEnabled: Boolean = false,
    val alternateBound: Boolean = false,
    val alternateTimedOut: Boolean = false,
    val alternateSettingsLaunchFailed: Boolean = false,
    val manualPromptRequested: Boolean = false,
    val insufficientVerticalSpace: Boolean = false,
)

object HomeSetupDecision {
    fun decide(input: HomeSetupInput): HomeSetupCard {
        if (input.resolution is HomeResolution.Mirror) return HomeSetupCard.None
        if (input.supportsAlternateRoute && input.alternateBound) return HomeSetupCard.None
        if (input.dismissedThisVisit) return HomeSetupCard.None

        val automatic = !input.manualPromptRequested
        if (automatic) {
            if (input.hideHomeSetup) return HomeSetupCard.None
            if (input.nativeSettingsInconclusive) return HomeSetupCard.None
            if (input.insufficientVerticalSpace) return HomeSetupCard.None
        }

        if (input.supportsAlternateRoute && input.alternateEnabled) {
            return when {
                input.alternateSettingsLaunchFailed -> HomeSetupCard.AlternateSettingsUnavailable
                input.alternateTimedOut -> HomeSetupCard.AlternateWaitingTimedOut
                else -> HomeSetupCard.AlternateWaiting
            }
        }

        if (automatic && input.supportsAlternateRoute && input.alternatePreviouslyBound) {
            return HomeSetupCard.None
        }

        val canLaunchRole = input.roleState == HomeRoleState.UNHELD &&
            !input.roleLaunchFailed &&
            !input.nativeSelectionAccepted
        val canLaunchHomeSettings = input.homeSettingsAvailable && !input.homeSettingsLaunchFailed

        if (input.roleState == HomeRoleState.HELD && input.resolution is HomeResolution.Unknown) {
            if (automatic) return HomeSetupCard.None
            return if (input.supportsAlternateRoute) {
                alternateCard(input, null)
            } else if (canLaunchHomeSettings) {
                HomeSetupCard.NativeSelection(NativeSetupTarget.HOME_SETTINGS)
            } else {
                HomeSetupCard.DeviceSettingsFallback
            }
        }

        val nativeLaunchExhausted = (input.roleLaunchFailed || input.homeSettingsLaunchFailed) &&
            !canLaunchRole && !canLaunchHomeSettings
        if (nativeLaunchExhausted && !input.manualPromptRequested) {
            return HomeSetupCard.DeviceSettingsFallback
        }

        val other = input.resolution as? HomeResolution.Other
        if (input.supportsAlternateRoute) {
            val useAlternate = input.manualPromptRequested ||
                (other != null && other.higherPriorityThanMirror) ||
                input.roleState == HomeRoleState.HELD ||
                (input.nativeSelectionAccepted && other != null) ||
                (!canLaunchRole && !canLaunchHomeSettings)
            if (useAlternate) return alternateCard(input, other?.label)
        }

        return when {
            canLaunchRole -> HomeSetupCard.NativeSelection(NativeSetupTarget.ROLE_REQUEST)
            canLaunchHomeSettings -> HomeSetupCard.NativeSelection(NativeSetupTarget.HOME_SETTINGS)
            else -> HomeSetupCard.DeviceSettingsFallback
        }
    }

    private fun alternateCard(input: HomeSetupInput, otherLabel: String?): HomeSetupCard =
        if (input.alternateSettingsLaunchFailed) {
            HomeSetupCard.AlternateSettingsUnavailable
        } else {
            HomeSetupCard.AlternateTest(otherLabel)
        }
}

object HomeSetupSpace {
    fun fits(
        availableHeightPx: Int,
        headerAndFooterPx: Int,
        cardPx: Int,
        topPanelsPx: Int,
        topPanelCount: Int,
        layout: HomeLayout,
        density: Float,
        fontScale: Float,
    ): Boolean {
        if (topPanelCount >= 2) return false
        val scale = if (fontScale > 1f) fontScale else 1f
        val minBodyDp = (if (layout == HomeLayout.LIST) 220f else 190f) * scale
        val remainingPx = availableHeightPx - headerAndFooterPx - cardPx - topPanelsPx
        return remainingPx >= (minBodyDp * density).toInt()
    }
}
