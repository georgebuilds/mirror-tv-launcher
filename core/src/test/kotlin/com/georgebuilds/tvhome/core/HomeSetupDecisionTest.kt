package com.georgebuilds.tvhome.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HomeSetupDecisionTest {
    private val mirror = "com.georgebuilds.tvhome.pilot/com.georgebuilds.tvhome.pilot.HomeScreen"
    private val oem = "com.example.oem/com.example.oem.HomeActivity"
    private val standard = "com.example.launcher/com.example.launcher.HomeActivity"

    @Test fun classifyResolutionHandlesMirrorOtherUnknownAndPriorities() {
        val candidates = listOf(
            HomeCandidate(oem, priority = 2, label = "  TV Home  "),
            HomeCandidate(standard, priority = 0, label = "   "),
            HomeCandidate(mirror, priority = 0, label = "Mirror"),
        )
        assertEquals(
            HomeResolution.Mirror,
            HomeResolution.classify(mirror, mirror, resolvedIsResolverOrChooser = false, candidates = candidates),
        )
        assertEquals(
            HomeResolution.Other(oem, "TV Home", higherPriorityThanMirror = true),
            HomeResolution.classify(mirror, oem, resolvedIsResolverOrChooser = false, candidates = candidates),
        )
        assertEquals(
            HomeResolution.Other(standard, null, higherPriorityThanMirror = false),
            HomeResolution.classify(mirror, standard, resolvedIsResolverOrChooser = false, candidates = candidates),
        )
        // Null, resolver/chooser, query error, or match outside candidates all classify as Unknown.
        assertEquals(
            HomeResolution.Unknown,
            HomeResolution.classify(mirror, null, resolvedIsResolverOrChooser = false, candidates = candidates),
        )
        assertEquals(
            HomeResolution.Unknown,
            HomeResolution.classify(mirror, oem, resolvedIsResolverOrChooser = true, candidates = candidates),
        )
        assertEquals(
            HomeResolution.Unknown,
            HomeResolution.classify(mirror, oem, resolvedIsResolverOrChooser = false, candidates = candidates, queryFailed = true),
        )
        assertEquals(
            HomeResolution.Unknown,
            HomeResolution.classify(mirror, "com.other/.Absent", resolvedIsResolverOrChooser = false, candidates = candidates),
        )
        // Equal positive priority or negative priority does not trigger OEM higher-priority hint.
        val equalPositive = listOf(
            HomeCandidate(oem, priority = 2),
            HomeCandidate(mirror, priority = 2),
        )
        assertEquals(
            HomeResolution.Other(oem, null, higherPriorityThanMirror = false),
            HomeResolution.classify(mirror, oem, resolvedIsResolverOrChooser = false, candidates = equalPositive),
        )
        // Mirror absent from candidates defaults Mirror priority to 0.
        assertEquals(
            HomeResolution.Other(oem, null, higherPriorityThanMirror = true),
            HomeResolution.classify(mirror, oem, resolvedIsResolverOrChooser = false, candidates = listOf(HomeCandidate(oem, 1))),
        )
        assertEquals(
            HomeResolution.Other(oem, null, higherPriorityThanMirror = false),
            HomeResolution.classify(mirror, oem, resolvedIsResolverOrChooser = false, candidates = listOf(HomeCandidate(oem, -1))),
        )
    }

    @Test fun mirrorWinnerOrBoundAlternateAlwaysSuppressesSetup() {
        assertEquals(
            HomeSetupCard.None,
            HomeSetupDecision.decide(
                HomeSetupInput(
                    resolution = HomeResolution.Mirror,
                    roleState = HomeRoleState.UNAVAILABLE,
                    supportsAlternateRoute = true,
                    manualPromptRequested = true,
                ),
            ),
        )
        assertEquals(
            HomeSetupCard.None,
            HomeSetupDecision.decide(
                HomeSetupInput(
                    resolution = HomeResolution.Other(oem, "TV Home", higherPriorityThanMirror = true),
                    supportsAlternateRoute = true,
                    alternateEnabled = true,
                    alternateBound = true,
                    manualPromptRequested = true,
                ),
            ),
        )
        // Play ignores alternateBound flag completely.
        assertEquals(
            HomeSetupCard.NativeSelection(NativeSetupTarget.ROLE_REQUEST),
            HomeSetupDecision.decide(
                HomeSetupInput(
                    resolution = HomeResolution.Other(oem, "TV Home", higherPriorityThanMirror = true),
                    roleState = HomeRoleState.UNHELD,
                    supportsAlternateRoute = false,
                    alternateBound = true,
                ),
            ),
        )
    }

    @Test fun skipDismissalInconclusiveAndSpaceControlAutomaticPresentation() {
        val base = HomeSetupInput(
            resolution = HomeResolution.Other(standard, null, higherPriorityThanMirror = false),
            roleState = HomeRoleState.UNHELD,
            homeSettingsAvailable = true,
        )
        assertEquals(HomeSetupCard.None, HomeSetupDecision.decide(base.copy(hideHomeSetup = true)))
        assertEquals(HomeSetupCard.None, HomeSetupDecision.decide(base.copy(dismissedThisVisit = true)))
        assertEquals(HomeSetupCard.None, HomeSetupDecision.decide(base.copy(nativeSettingsInconclusive = true)))
        assertEquals(HomeSetupCard.None, HomeSetupDecision.decide(base.copy(insufficientVerticalSpace = true)))
        // Dismissal during a visit still suppresses manual prompt until cleared.
        assertEquals(
            HomeSetupCard.None,
            HomeSetupDecision.decide(base.copy(dismissedThisVisit = true, manualPromptRequested = true)),
        )
        // Explicit manual reopen bypasses persisted Skip, inconclusive deferral, and space deferral.
        assertEquals(
            HomeSetupCard.NativeSelection(NativeSetupTarget.ROLE_REQUEST),
            HomeSetupDecision.decide(
                base.copy(
                    hideHomeSetup = true,
                    nativeSettingsInconclusive = true,
                    insufficientVerticalSpace = true,
                    manualPromptRequested = true,
                ),
            ),
        )
    }

    @Test fun nativeSelectionAndFallbacksOnPlayAndStandardCompetingHome() {
        val competing = HomeResolution.Other(standard, "Standard Home", higherPriorityThanMirror = false)
        // API 29+ with available unheld role prefers role request.
        assertEquals(
            HomeSetupCard.NativeSelection(NativeSetupTarget.ROLE_REQUEST),
            HomeSetupDecision.decide(
                HomeSetupInput(
                    resolution = competing,
                    roleState = HomeRoleState.UNHELD,
                    homeSettingsAvailable = true,
                    supportsAlternateRoute = true,
                ),
            ),
        )
        // Unknown resolution with unheld role uses role request on both flavors.
        assertEquals(
            HomeSetupCard.NativeSelection(NativeSetupTarget.ROLE_REQUEST),
            HomeSetupDecision.decide(
                HomeSetupInput(
                    resolution = HomeResolution.Unknown,
                    roleState = HomeRoleState.UNHELD,
                    supportsAlternateRoute = true,
                ),
            ),
        )
        // API 26-28 or unavailable role falls back to HOME_SETTINGS.
        assertEquals(
            HomeSetupCard.NativeSelection(NativeSetupTarget.HOME_SETTINGS),
            HomeSetupDecision.decide(
                HomeSetupInput(
                    resolution = competing,
                    roleState = HomeRoleState.UNAVAILABLE,
                    homeSettingsAvailable = true,
                    supportsAlternateRoute = true,
                ),
            ),
        )
        // Failed role launch falls back to HOME_SETTINGS if available.
        assertEquals(
            HomeSetupCard.NativeSelection(NativeSetupTarget.HOME_SETTINGS),
            HomeSetupDecision.decide(
                HomeSetupInput(
                    resolution = competing,
                    roleState = HomeRoleState.UNHELD,
                    homeSettingsAvailable = true,
                    roleLaunchFailed = true,
                ),
            ),
        )
        // Both role and HOME_SETTINGS launch failures fall back to Device settings on both flavors.
        assertEquals(
            HomeSetupCard.DeviceSettingsFallback,
            HomeSetupDecision.decide(
                HomeSetupInput(
                    resolution = competing,
                    roleState = HomeRoleState.UNHELD,
                    homeSettingsAvailable = true,
                    roleLaunchFailed = true,
                    homeSettingsLaunchFailed = true,
                    supportsAlternateRoute = true,
                ),
            ),
        )
        assertEquals(
            HomeSetupCard.DeviceSettingsFallback,
            HomeSetupDecision.decide(
                HomeSetupInput(
                    resolution = competing,
                    roleState = HomeRoleState.UNAVAILABLE,
                    homeSettingsAvailable = true,
                    homeSettingsLaunchFailed = true,
                    supportsAlternateRoute = true,
                ),
            ),
        )
        // Play with no selector ends at Device settings fallback even on higher-priority OEM.
        assertEquals(
            HomeSetupCard.DeviceSettingsFallback,
            HomeSetupDecision.decide(
                HomeSetupInput(
                    resolution = HomeResolution.Other(oem, "TV Home", higherPriorityThanMirror = true),
                    roleState = HomeRoleState.UNAVAILABLE,
                    homeSettingsAvailable = false,
                    supportsAlternateRoute = false,
                ),
            ),
        )
        // Play never asks for role again when held, offers HOME_SETTINGS if available, else Device settings.
        assertEquals(
            HomeSetupCard.NativeSelection(NativeSetupTarget.HOME_SETTINGS),
            HomeSetupDecision.decide(
                HomeSetupInput(
                    resolution = HomeResolution.Other(oem, "TV Home", higherPriorityThanMirror = true),
                    roleState = HomeRoleState.HELD,
                    homeSettingsAvailable = true,
                    supportsAlternateRoute = false,
                ),
            ),
        )
        // Failed HOME_SETTINGS alone does not block an unheld role request.
        assertEquals(
            HomeSetupCard.NativeSelection(NativeSetupTarget.ROLE_REQUEST),
            HomeSetupDecision.decide(
                HomeSetupInput(
                    resolution = competing,
                    roleState = HomeRoleState.UNHELD,
                    homeSettingsAvailable = true,
                    homeSettingsLaunchFailed = true,
                ),
            ),
        )
        // Accepted native selection with unknown resolution still tries HOME_SETTINGS on FOSS when available.
        assertEquals(
            HomeSetupCard.NativeSelection(NativeSetupTarget.HOME_SETTINGS),
            HomeSetupDecision.decide(
                HomeSetupInput(
                    resolution = HomeResolution.Unknown,
                    roleState = HomeRoleState.UNHELD,
                    homeSettingsAvailable = true,
                    nativeSelectionAccepted = true,
                    supportsAlternateRoute = true,
                ),
            ),
        )
        // Play after accepted native selection that did not change winner avoids looping role request.
        assertEquals(
            HomeSetupCard.NativeSelection(NativeSetupTarget.HOME_SETTINGS),
            HomeSetupDecision.decide(
                HomeSetupInput(
                    resolution = competing,
                    roleState = HomeRoleState.UNHELD,
                    homeSettingsAvailable = true,
                    nativeSelectionAccepted = true,
                    supportsAlternateRoute = false,
                ),
            ),
        )
    }

    @Test fun heldRoleWithUnknownResolutionStaysQuietAutomatically() {
        assertEquals(
            HomeSetupCard.None,
            HomeSetupDecision.decide(
                HomeSetupInput(
                    resolution = HomeResolution.Unknown,
                    roleState = HomeRoleState.HELD,
                    homeSettingsAvailable = true,
                    supportsAlternateRoute = false,
                ),
            ),
        )
        assertEquals(
            HomeSetupCard.None,
            HomeSetupDecision.decide(
                HomeSetupInput(
                    resolution = HomeResolution.Unknown,
                    roleState = HomeRoleState.HELD,
                    homeSettingsAvailable = true,
                    supportsAlternateRoute = true,
                ),
            ),
        )
        // Manual reopen still offers a path when role is held and resolution is unknown.
        assertEquals(
            HomeSetupCard.NativeSelection(NativeSetupTarget.HOME_SETTINGS),
            HomeSetupDecision.decide(
                HomeSetupInput(
                    resolution = HomeResolution.Unknown,
                    roleState = HomeRoleState.HELD,
                    homeSettingsAvailable = true,
                    supportsAlternateRoute = false,
                    manualPromptRequested = true,
                ),
            ),
        )
        assertEquals(
            HomeSetupCard.DeviceSettingsFallback,
            HomeSetupDecision.decide(
                HomeSetupInput(
                    resolution = HomeResolution.Unknown,
                    roleState = HomeRoleState.HELD,
                    homeSettingsAvailable = false,
                    supportsAlternateRoute = false,
                    manualPromptRequested = true,
                ),
            ),
        )
        assertEquals(
            HomeSetupCard.AlternateTest(null),
            HomeSetupDecision.decide(
                HomeSetupInput(
                    resolution = HomeResolution.Unknown,
                    roleState = HomeRoleState.HELD,
                    supportsAlternateRoute = true,
                    manualPromptRequested = true,
                ),
            ),
        )
    }

    @Test fun alternateRouteHandlesOemWaitingTimeoutRevocationAndSettingsFailure() {
        val oemWinner = HomeResolution.Other(oem, "Google TV", higherPriorityThanMirror = true)
        val normalWinner = HomeResolution.Other(standard, null, higherPriorityThanMirror = false)

        // Concrete higher-priority OEM launcher offers physical test card on FOSS.
        assertEquals(
            HomeSetupCard.AlternateTest("Google TV"),
            HomeSetupDecision.decide(
                HomeSetupInput(
                    resolution = oemWinner,
                    roleState = HomeRoleState.UNHELD,
                    homeSettingsAvailable = true,
                    supportsAlternateRoute = true,
                ),
            ),
        )
        // Held role + concrete other winner triggers test card even when priority is equal.
        assertEquals(
            HomeSetupCard.AlternateTest(null),
            HomeSetupDecision.decide(
                HomeSetupInput(
                    resolution = normalWinner,
                    roleState = HomeRoleState.HELD,
                    homeSettingsAvailable = true,
                    supportsAlternateRoute = true,
                ),
            ),
        )
        // Accepted native selection still resolving elsewhere triggers test card.
        assertEquals(
            HomeSetupCard.AlternateTest(null),
            HomeSetupDecision.decide(
                HomeSetupInput(
                    resolution = normalWinner,
                    roleState = HomeRoleState.UNHELD,
                    homeSettingsAvailable = true,
                    nativeSelectionAccepted = true,
                    supportsAlternateRoute = true,
                ),
            ),
        )
        // No usable native selector triggers test card on FOSS.
        assertEquals(
            HomeSetupCard.AlternateTest(null),
            HomeSetupDecision.decide(
                HomeSetupInput(
                    resolution = HomeResolution.Unknown,
                    roleState = HomeRoleState.UNAVAILABLE,
                    homeSettingsAvailable = false,
                    supportsAlternateRoute = true,
                ),
            ),
        )
        // Enabled but unbound shows waiting, then timed-out, then settings unavailable if launch failed.
        assertEquals(
            HomeSetupCard.AlternateWaiting,
            HomeSetupDecision.decide(
                HomeSetupInput(
                    resolution = oemWinner,
                    supportsAlternateRoute = true,
                    alternateEnabled = true,
                ),
            ),
        )
        assertEquals(
            HomeSetupCard.AlternateWaitingTimedOut,
            HomeSetupDecision.decide(
                HomeSetupInput(
                    resolution = oemWinner,
                    supportsAlternateRoute = true,
                    alternateEnabled = true,
                    alternateTimedOut = true,
                ),
            ),
        )
        assertEquals(
            HomeSetupCard.AlternateSettingsUnavailable,
            HomeSetupDecision.decide(
                HomeSetupInput(
                    resolution = oemWinner,
                    supportsAlternateRoute = true,
                    alternateEnabled = true,
                    alternateSettingsLaunchFailed = true,
                ),
            ),
        )
        assertEquals(
            HomeSetupCard.AlternateSettingsUnavailable,
            HomeSetupDecision.decide(
                HomeSetupInput(
                    resolution = oemWinner,
                    supportsAlternateRoute = true,
                    alternateSettingsLaunchFailed = true,
                ),
            ),
        )
        // Previously bound (then disabled/revoked) retires automatic reminders.
        assertEquals(
            HomeSetupCard.None,
            HomeSetupDecision.decide(
                HomeSetupInput(
                    resolution = oemWinner,
                    supportsAlternateRoute = true,
                    alternatePreviouslyBound = true,
                ),
            ),
        )
        // Manual reopen on FOSS opens the test card even after revocation or failed native launch.
        assertEquals(
            HomeSetupCard.AlternateTest("Google TV"),
            HomeSetupDecision.decide(
                HomeSetupInput(
                    resolution = oemWinner,
                    supportsAlternateRoute = true,
                    alternatePreviouslyBound = true,
                    roleLaunchFailed = true,
                    homeSettingsLaunchFailed = true,
                    manualPromptRequested = true,
                ),
            ),
        )
        assertEquals(
            HomeSetupCard.AlternateTest(null),
            HomeSetupDecision.decide(
                HomeSetupInput(
                    resolution = normalWinner,
                    roleState = HomeRoleState.UNHELD,
                    homeSettingsAvailable = true,
                    supportsAlternateRoute = true,
                    manualPromptRequested = true,
                ),
            ),
        )
        // Play ignores alternateEnabled / alternatePreviouslyBound completely.
        assertEquals(
            HomeSetupCard.NativeSelection(NativeSetupTarget.ROLE_REQUEST),
            HomeSetupDecision.decide(
                HomeSetupInput(
                    resolution = normalWinner,
                    roleState = HomeRoleState.UNHELD,
                    supportsAlternateRoute = false,
                    alternateEnabled = true,
                    alternatePreviouslyBound = true,
                ),
            ),
        )
    }

    @Test fun setupSpaceDefersForTwoPanelsOrEnlargedText() {
        // Standard 960x540dp (density 2 -> 1080px, 5% vertical overscan -> 972px available).
        assertTrue(
            HomeSetupSpace.fits(
                availableHeightPx = 972,
                headerAndFooterPx = 192,
                cardPx = 220,
                topPanelsPx = 0,
                panelCount = 0,
                layout = HomeLayout.GRID,
                density = 2f,
                fontScale = 1f,
            ),
        )
        assertTrue(
            HomeSetupSpace.fits(
                availableHeightPx = 972,
                headerAndFooterPx = 192,
                cardPx = 220,
                topPanelsPx = 0,
                panelCount = 1,
                layout = HomeLayout.LIST,
                density = 2f,
                fontScale = 0.85f,
            ),
        )
        // Two panels (top-row or rail-stacked) always defer automatic setup card.
        assertFalse(
            HomeSetupSpace.fits(
                availableHeightPx = 972,
                headerAndFooterPx = 192,
                cardPx = 220,
                topPanelsPx = 0,
                panelCount = 2,
                layout = HomeLayout.GRID,
                density = 2f,
                fontScale = 1f,
            ),
        )
        // Enlarged text squeezing body below usable height defers.
        assertFalse(
            HomeSetupSpace.fits(
                availableHeightPx = 972,
                headerAndFooterPx = 280,
                cardPx = 320,
                topPanelsPx = 0,
                panelCount = 0,
                layout = HomeLayout.GRID,
                density = 2f,
                fontScale = 1.5f,
            ),
        )
    }
}
