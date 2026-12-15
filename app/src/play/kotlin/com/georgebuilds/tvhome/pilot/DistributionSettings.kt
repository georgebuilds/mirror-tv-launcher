package com.georgebuilds.tvhome.pilot

import android.app.Activity
import android.content.Context
import com.georgebuilds.tvhome.core.HomeSetupCard

internal fun readAlternateRoute(context: Context): AlternateRouteSnapshot = AlternateRouteSnapshot()

internal fun observeAlternateRoute(listener: (Boolean) -> Unit): () -> Unit = {}

internal fun alternateCardContent(context: Context, card: HomeSetupCard): HomeSetupCardContent? = null

internal fun launchAlternateSettings(activity: Activity): Boolean = false

internal fun distributionMenuSection(
    activity: Activity,
    reopenHomeSetup: () -> Unit,
): DistributionMenuSection = DistributionMenuSection()
